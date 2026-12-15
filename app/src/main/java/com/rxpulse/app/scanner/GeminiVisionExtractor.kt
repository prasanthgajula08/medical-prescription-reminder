package com.rxpulse.app.scanner

import android.graphics.Bitmap
import android.util.Base64
import com.rxpulse.app.model.DraftMedication
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.TimeSlotPreferences
import com.rxpulse.app.model.VerificationStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

class GeminiVisionExtractor(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(75, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        const val DEFAULT_MODEL = "gemini-4-hydrogen"
        val FALLBACK_MODELS = listOf(
            "gemini-4-hydrogen",
            "gemini-3.8-flash",
            "gemini-3.6-flash",
            "gemini-3.5-flash-lite",
            "gemini-2.5-flash-lite"
        )
    }

    suspend fun testConnection(apiKey: String, preferredModel: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanKey = apiKey.trim()
            require(cleanKey.isNotBlank()) { "Please enter your Gemini API key first" }
            val candidates = buildCandidateModels(preferredModel)
            val testPayload = buildJsonObject {
                put(
                    "contents",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("parts", buildJsonArray { add(buildJsonObject { put("text", "Reply with OK") }) })
                            }
                        )
                    }
                )
            }.toString()

            var lastError = "No working Gemini model found"
            for (candidate in candidates) {
                val (code, body) = executeGenerateContent(candidate, cleanKey, testPayload)
                if (code in 200..299) {
                    return@runCatching candidate
                }
                lastError = "HTTP $code ($candidate): ${extractApiErrorMessage(body)}"
                if (code != 404) {
                    throw IllegalStateException(lastError)
                }
            }

            val discovered = discoverAvailableGenerateModels(cleanKey)
            for (candidate in discovered) {
                if (candidate in candidates) continue
                val (code, body) = executeGenerateContent(candidate, cleanKey, testPayload)
                if (code in 200..299) {
                    return@runCatching candidate
                }
                lastError = "HTTP $code ($candidate): ${extractApiErrorMessage(body)}"
            }
            throw IllegalStateException(lastError)
        }
    }

    suspend fun extractFromImages(
        prescriptionBitmaps: List<Bitmap>,
        stripFrontBitmaps: List<Bitmap> = emptyList(),
        stripBackBitmaps: List<Bitmap> = emptyList(),
        existingDraft: ParsedPrescriptionDraft? = null,
        apiKey: String,
        modelName: String,
        timeSlots: TimeSlotPreferences,
        savedPrescriptionPath: String?,
        savedFrontPaths: List<String> = emptyList(),
        savedBackPaths: List<String> = emptyList()
    ): Result<ParsedPrescriptionDraft> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanKey = apiKey.trim()
            require(cleanKey.isNotBlank()) { "Gemini API key is empty" }
            require(
                prescriptionBitmaps.isNotEmpty() ||
                    stripFrontBitmaps.isNotEmpty() ||
                    stripBackBitmaps.isNotEmpty()
            ) { "At least one prescription or medicine strip image is required" }

            val requestedModel = normalizeModelName(modelName).ifBlank { DEFAULT_MODEL }
            val hasStripPhotos = stripFrontBitmaps.isNotEmpty() || stripBackBitmaps.isNotEmpty()

            val prompt = buildTriangulationPrompt(
                slots = timeSlots,
                hasPrescriptionPhotos = prescriptionBitmaps.isNotEmpty(),
                hasStripPhotos = hasStripPhotos,
                existingDraft = existingDraft
            )

            val parts = buildJsonArray {
                add(buildJsonObject { put("text", prompt) })

                if (prescriptionBitmaps.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put(
                                "text",
                                "IMAGE GROUP 1 — Doctor's Prescription (${prescriptionBitmaps.take(3).size} page(s), handwritten or printed):"
                            )
                        }
                    )
                    prescriptionBitmaps.take(3).forEach { bmp ->
                        add(inlineJpegPart(bmp))
                    }
                }

                if (stripFrontBitmaps.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put(
                                "text",
                                "IMAGE GROUP 2 — Dispensed Medicine Strip FRONTS (${stripFrontBitmaps.take(6).size} photo(s) showing brand names, logos, or cut strips):"
                            )
                        }
                    )
                    stripFrontBitmaps.take(6).forEach { bmp ->
                        add(inlineJpegPart(bmp))
                    }
                }

                if (stripBackBitmaps.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put(
                                "text",
                                "IMAGE GROUP 3 — Dispensed Medicine Strip BACKS / Foil (${stripBackBitmaps.take(6).size} photo(s) showing generic active salt composition and mg/% strengths):"
                            )
                        }
                    )
                    stripBackBitmaps.take(6).forEach { bmp ->
                        add(inlineJpegPart(bmp))
                    }
                }
            }

            val payload = buildJsonObject {
                put(
                    "contents",
                    buildJsonArray {
                        add(buildJsonObject { put("parts", parts) })
                    }
                )
                put(
                    "generationConfig",
                    buildJsonObject {
                        put("temperature", 0.1)
                        put("responseMimeType", "application/json")
                    }
                )
            }

            val payloadStr = payload.toString()
            val candidates = buildCandidateModels(requestedModel)
            var lastError = "Gemini API request failed"

            for (candidate in candidates) {
                val (code, bodyStr) = executeGenerateContent(candidate, cleanKey, payloadStr)
                if (code in 200..299) {
                    return@runCatching parseGeminiResponse(
                        rawApiResponse = bodyStr,
                        modelName = candidate,
                        timeSlots = timeSlots,
                        savedImagePath = savedPrescriptionPath ?: existingDraft?.imagePath,
                        savedFrontPaths = savedFrontPaths,
                        savedBackPaths = savedBackPaths,
                        hasStripPhotos = hasStripPhotos,
                        existingDraft = existingDraft
                    )
                }
                lastError = "Gemini API HTTP $code ($candidate): ${extractApiErrorMessage(bodyStr)}"
                if (code != 404) {
                    throw IllegalStateException(lastError)
                }
            }

            // Auto-discover active generateContent models on this API key if all static candidates returned 404
            val discovered = discoverAvailableGenerateModels(cleanKey)
            for (candidate in discovered) {
                if (candidate in candidates) continue
                val (code, bodyStr) = executeGenerateContent(candidate, cleanKey, payloadStr)
                if (code in 200..299) {
                    return@runCatching parseGeminiResponse(
                        rawApiResponse = bodyStr,
                        modelName = candidate,
                        timeSlots = timeSlots,
                        savedImagePath = savedPrescriptionPath ?: existingDraft?.imagePath,
                        savedFrontPaths = savedFrontPaths,
                        savedBackPaths = savedBackPaths,
                        hasStripPhotos = hasStripPhotos,
                        existingDraft = existingDraft
                    )
                }
                lastError = "Gemini API HTTP $code ($candidate): ${extractApiErrorMessage(bodyStr)}"
                if (code != 404) {
                    throw IllegalStateException(lastError)
                }
            }

            throw IllegalStateException(lastError)
        }
    }

    private fun normalizeModelName(raw: String): String {
        return raw.trim()
            .removePrefix("models/")
            .removePrefix("publishers/google/models/")
            .trim()
    }

    private fun buildCandidateModels(requested: String): List<String> {
        val clean = normalizeModelName(requested)
        return buildList {
            if (clean.isNotBlank() && clean != "gemini-2.5-flash") {
                add(clean)
            }
            addAll(FALLBACK_MODELS)
            if (clean == "gemini-2.5-flash") {
                add(clean)
            }
        }.distinct()
    }

    private fun executeGenerateContent(model: String, apiKey: String, payloadStr: String): Pair<Int, String> {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(payloadStr.toRequestBody("application/json".toMediaType()))
            .build()

        return httpClient.newCall(request).execute().use { response ->
            response.code to response.body?.string().orEmpty()
        }
    }

    private fun discoverAvailableGenerateModels(apiKey: String): List<String> {
        return runCatching {
            val request = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=50")
                .header("x-goog-api-key", apiKey)
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching emptyList()
                val raw = response.body?.string().orEmpty()
                val models = json.parseToJsonElement(raw).jsonObject["models"]?.jsonArray
                    ?: return@runCatching emptyList()

                models.mapNotNull { elem ->
                    val obj = elem.jsonObject
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/")?.trim().orEmpty()
                    val methods = obj["supportedGenerationMethods"]?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        .orEmpty()
                    val lower = name.lowercase(Locale.US)
                    if (
                        name.startsWith("gemini-") &&
                        "generateContent" in methods &&
                        !lower.contains("tts") &&
                        !lower.contains("embedding") &&
                        !lower.contains("image") &&
                        !lower.contains("audio") &&
                        !lower.contains("robotics") &&
                        !lower.contains("live")
                    ) {
                        name
                    } else {
                        null
                    }
                }.sortedWith(
                    compareByDescending<String> {
                        when {
                            it.contains("hydrogen") -> 5
                            it.contains("flash") && !it.contains("lite") -> 4
                            it.contains("flash-lite") -> 3
                            it.contains("gemini-4") -> 2
                            else -> 1
                        }
                    }.thenByDescending { it }
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun extractApiErrorMessage(rawBody: String): String {
        return runCatching {
            val errObj = json.parseToJsonElement(rawBody).jsonObject["error"]?.jsonObject
            errObj?.get("message")?.jsonPrimitive?.contentOrNull?.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: rawBody.take(160)
    }

    internal fun parseGeminiResponse(
        rawApiResponse: String,
        modelName: String,
        timeSlots: TimeSlotPreferences,
        savedImagePath: String?,
        savedFrontPaths: List<String> = emptyList(),
        savedBackPaths: List<String> = emptyList(),
        hasStripPhotos: Boolean = savedFrontPaths.isNotEmpty() || savedBackPaths.isNotEmpty(),
        existingDraft: ParsedPrescriptionDraft? = null
    ): ParsedPrescriptionDraft {
        val root = json.parseToJsonElement(rawApiResponse).jsonObject
        val partsArray = root["candidates"]?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray
        val text = (
            partsArray?.lastOrNull { elem ->
                val obj = elem.jsonObject
                obj["thought"]?.jsonPrimitive?.booleanOrNull != true &&
                    !obj["text"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()
            } ?: partsArray?.firstOrNull()
        )?.jsonObject
            ?.get("text")?.jsonPrimitive?.contentOrNull
            ?.trim()
            .orEmpty()

        val cleanedJson = text
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val obj = json.parseToJsonElement(cleanedJson).jsonObject
        val doctorName = obj["doctorName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { existingDraft?.doctorName.orEmpty() }
        val clinicName = obj["clinicName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { existingDraft?.clinicName.orEmpty() }
        val clinicalContext = obj["clinicalContext"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { existingDraft?.clinicalContext.orEmpty() }
        val dateText = obj["prescribedDate"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { existingDraft?.prescribedDateText.orEmpty() }
        val rawTranscription = obj["rawText"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { existingDraft?.rawExtractedText.orEmpty() }

        val topLevelSafetyAlerts = obj["safetyAlerts"]?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() } }
            .orEmpty()

        val primaryStripPhoto = savedFrontPaths.firstOrNull { it.isNotBlank() }
            ?: savedBackPaths.firstOrNull { it.isNotBlank() }

        val medsArray: JsonArray = obj["medications"]?.jsonArray ?: JsonArray(emptyList())
        val drafts = medsArray.mapNotNull { elem ->
            parseMedicationObject(
                obj = elem.jsonObject,
                slots = timeSlots,
                hasStripPhotos = hasStripPhotos,
                primaryStripPhoto = primaryStripPhoto
            )
        }

        val mergedFrontPaths = ((existingDraft?.stripFrontPaths.orEmpty()) + savedFrontPaths)
            .filter { it.isNotBlank() }
            .distinct()
        val mergedBackPaths = ((existingDraft?.stripBackPaths.orEmpty()) + savedBackPaths)
            .filter { it.isNotBlank() }
            .distinct()

        val deterministicSafetyAlerts = PrescriptionParser.detectDuplicateSaltsAndMathWarnings(drafts)
        val mergedSafetyAlerts = (topLevelSafetyAlerts + deterministicSafetyAlerts)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val warnings = buildList {
            if (drafts.isEmpty()) {
                add("AI vision could not find clear medication lines in these images. Try brighter, sharper photos or add meds manually.")
            }
        }

        val engineLabel = if (hasStripPhotos) {
            "Gemini AI Triangulation ($modelName)"
        } else {
            "Gemini AI Vision ($modelName)"
        }

        return ParsedPrescriptionDraft(
            doctorName = doctorName,
            clinicName = clinicName,
            clinicalContext = clinicalContext,
            prescribedDateText = dateText,
            rawExtractedText = rawTranscription,
            engineUsed = engineLabel,
            imagePath = savedImagePath ?: existingDraft?.imagePath,
            stripFrontPaths = mergedFrontPaths,
            stripBackPaths = mergedBackPaths,
            medications = drafts,
            warnings = warnings,
            safetyAlerts = mergedSafetyAlerts
        )
    }

    private fun parseMedicationObject(
        obj: JsonObject,
        slots: TimeSlotPreferences,
        hasStripPhotos: Boolean,
        primaryStripPhoto: String?
    ): DraftMedication? {
        val rawName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val prescribedName = obj["prescribedName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { rawName }
        val name = rawName.ifBlank { prescribedName }
        if (name.isBlank()) return null

        val dispensedBrandName = obj["dispensedBrandName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val genericComposition = obj["genericComposition"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawDosage = obj["dosage"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val dosage = rawDosage.ifBlank {
            PrescriptionParser.extractDosageSummaryFromComposition(genericComposition)
        }

        val formStr = obj["form"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase(Locale.US).orEmpty()
        val form = MedicationForm.entries.firstOrNull { it.name == formStr } ?: MedicationForm.TABLET

        val mealStr = obj["mealTiming"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase(Locale.US).orEmpty()
        val mealTiming = MealTiming.entries.firstOrNull { it.name == mealStr } ?: MealTiming.ANYTIME

        val bodyAreaOrRoute = obj["bodyAreaOrRoute"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val isAsNeeded = obj["isAsNeeded"]?.jsonPrimitive?.booleanOrNull == true
        val intervalDays = (obj["intervalDays"]?.jsonPrimitive?.intOrNull ?: 1).coerceIn(1, 30)

        val frequencyLabel = obj["frequencyLabel"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.ifBlank { null }
            ?: if (isAsNeeded) "As needed (PRN)" else "Once daily"

        val totalQuantity = obj["totalQuantity"]?.jsonPrimitive?.intOrNull?.takeIf { it in 1..1000 }
        val rawDurationDays = obj["durationDays"]?.jsonPrimitive?.intOrNull?.takeIf { it in 1..365 }
        val instructions = obj["instructions"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        val times = obj["times24h"]?.jsonArray?.mapNotNull { t ->
            parseTime24h(t.jsonPrimitive.contentOrNull.orEmpty())
        }?.distinct()?.sorted().orEmpty()

        val finalTimes = when {
            isAsNeeded -> emptyList()
            times.isNotEmpty() -> times
            else -> listOf(slots.morning())
        }

        // Deterministic safety net: compute duration from quantity if Gemini omitted durationDays
        val finalDurationDays = if (rawDurationDays != null) {
            rawDurationDays
        } else if (!isAsNeeded && totalQuantity != null && finalTimes.isNotEmpty()) {
            val doseDays = ceil(totalQuantity.toDouble() / finalTimes.size.toDouble()).toInt().coerceAtLeast(1)
            (doseDays * intervalDays).coerceIn(1, 365)
        } else {
            null
        }

        val rawStatusStr = obj["verificationStatus"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase(Locale.US).orEmpty()
        val parsedStatus = VerificationStatus.entries.firstOrNull { it.name == rawStatusStr }
        val verificationNote = obj["verificationNote"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawSafetyWarnings = obj["safetyWarnings"]?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() } }
            ?.distinct()
            .orEmpty()

        // Hard safety guard: never auto-verify loose/unboxed unprinted pills or items with blank salt when status wasn't explicitly set
        val looksLikeLooseUnboxed = listOf(name, verificationNote, instructions)
            .joinToString(" ")
            .lowercase(Locale.US)
            .let { text ->
                text.contains("loose pill") || text.contains("loose capsule") ||
                    text.contains("unboxed") || text.contains("no blister") || text.contains("without strip")
            }

        val verificationStatus = when {
            looksLikeLooseUnboxed && parsedStatus != VerificationStatus.MISMATCH_ALERT ->
                VerificationStatus.NEEDS_STRIP_PHOTO
            parsedStatus != null -> parsedStatus
            !hasStripPhotos -> VerificationStatus.NEEDS_STRIP_PHOTO
            dispensedBrandName.isNotBlank() && genericComposition.isNotBlank() -> VerificationStatus.VERIFIED_EXACT
            else -> VerificationStatus.NEEDS_STRIP_PHOTO
        }

        // Deterministic safety guard: high-dose weekly drugs (Vit D3 60,000 IU / Fluconazole 150 mg / Alendronate 70 mg)
        // must NEVER silently default to daily when frequency is missing or unconfirmed.
        val highDoseWeeklyCheck = PrescriptionParser.isHighDoseWeeklyDrug(
            name = "$name $prescribedName $dispensedBrandName",
            composition = genericComposition,
            dosage = dosage
        )
        val explicitDailyMention = frequencyLabel.lowercase(Locale.US).contains("daily") &&
            !frequencyLabel.lowercase(Locale.US).contains("weekly") &&
            obj["intervalDays"]?.jsonPrimitive?.intOrNull != null
        val safeIntervalDays = if (highDoseWeeklyCheck && intervalDays == 1 && !explicitDailyMention) 7 else intervalDays
        val safeFrequencyLabel = if (highDoseWeeklyCheck && safeIntervalDays == 7 && !frequencyLabel.lowercase(Locale.US).contains("week")) {
            "Once weekly (confirm with doctor)"
        } else {
            frequencyLabel
        }
        val safetyWarnings = buildList {
            addAll(rawSafetyWarnings)
            if (highDoseWeeklyCheck && safeIntervalDays == 7 && rawSafetyWarnings.none { it.contains("weekly", ignoreCase = true) }) {
                add("High-dose weekly medication — confirm ONCE-WEEKLY dosing (never take daily unless specifically directed by your doctor).")
            }
            if (verificationStatus == VerificationStatus.VERIFIED_SUBSTITUTE &&
                PrescriptionParser.isNarrowTherapeuticIndexDrug("$name $genericComposition") &&
                rawSafetyWarnings.none { it.contains("brand", ignoreCase = true) }
            ) {
                add("Narrow therapeutic index drug — maintain consistent brand and confirm any brand switch with your doctor/lab monitoring.")
            }
        }.distinct()

        val finalTimesAfterGuard = when {
            looksLikeLooseUnboxed && verificationStatus == VerificationStatus.NEEDS_STRIP_PHOTO -> emptyList()
            else -> finalTimes
        }

        val attachedStripPath = if (
            hasStripPhotos &&
            primaryStripPhoto != null &&
            verificationStatus != VerificationStatus.NEEDS_STRIP_PHOTO &&
            verificationStatus != VerificationStatus.MANUAL
        ) {
            primaryStripPhoto
        } else {
            null
        }

        return DraftMedication(
            name = name,
            prescribedName = prescribedName,
            dispensedBrandName = dispensedBrandName,
            genericComposition = genericComposition,
            dosage = dosage,
            form = form,
            times = finalTimesAfterGuard,
            intervalDays = safeIntervalDays,
            mealTiming = mealTiming,
            bodyAreaOrRoute = bodyAreaOrRoute,
            frequencyLabel = safeFrequencyLabel,
            totalQuantity = totalQuantity,
            durationDays = finalDurationDays,
            instructions = instructions,
            isAsNeeded = isAsNeeded,
            verificationStatus = verificationStatus,
            verificationNote = verificationNote,
            safetyWarnings = safetyWarnings,
            stripImagePath = attachedStripPath
        )
    }

    private fun inlineJpegPart(bitmap: Bitmap): JsonObject {
        val jpegBytes = compressForApi(bitmap)
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        return buildJsonObject {
            put(
                "inline_data",
                buildJsonObject {
                    put("mime_type", "image/jpeg")
                    put("data", b64)
                }
            )
        }
    }

    private fun parseTime24h(raw: String): ReminderTime? {
        val parts = raw.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return ReminderTime(h, m)
    }

    private fun compressForApi(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
        return out.toByteArray()
    }

    private fun buildTriangulationPrompt(
        slots: TimeSlotPreferences,
        hasPrescriptionPhotos: Boolean,
        hasStripPhotos: Boolean,
        existingDraft: ParsedPrescriptionDraft?
    ): String {
        val existingDraftContext = if (existingDraft != null && existingDraft.medications.isNotEmpty()) {
            val medsSummary = existingDraft.medications.joinToString("\n") { m ->
                val qty = m.totalQuantity?.let { "qty=$it" } ?: "qty=null"
                val dur = m.durationDays?.let { "durationDays=$it" } ?: "durationDays=null"
                val times = m.times.joinToString(",") { it.formatted24h() }
                val area = m.bodyAreaOrRoute.takeIf { it.isNotBlank() }?.let { ", area='$it'" } ?: ""
                "  - prescribedName='${m.prescribedName.ifBlank { m.name }}', name='${m.name}', dosage='${m.dosage}', form=${m.form.name}, times=[$times], intervalDays=${m.intervalDays}, meal=${m.mealTiming.name}, $qty, $dur$area, status=${m.verificationStatus.name}"
            }
            """
            EXISTING PARSED DRAFT TO TRIANGULATE & VERIFY:
            - Doctor: ${existingDraft.doctorName.ifBlank { "unknown" }}
            - Clinic: ${existingDraft.clinicName.ifBlank { "unknown" }}
            - Clinical Context: ${existingDraft.clinicalContext.ifBlank { "unknown" }}
            - Medications:
            $medsSummary
            Preserve accurate schedules/durations from the existing draft while triangulating each medication against the newly provided medicine strip photos (updating dispensedBrandName, genericComposition, dosage if clarified, verificationStatus, verificationNote, and safetyWarnings).
            """.trimIndent()
        } else {
            ""
        }

        val modeGuidance = when {
            hasPrescriptionPhotos && hasStripPhotos ->
                "You are given BOTH the doctor's prescription AND photos of the dispensed medicine strips (front and/or back). Triangulate them together!"
            hasStripPhotos ->
                "You are given photos of the dispensed medicine strips (front and/or back) along with the existing prescription draft. Verify every medication against the strips."
            else ->
                "You are given ONLY the doctor's prescription (no medicine strip photos yet). Be honest about handwritten uncertainty."
        }

        return """
            You are an India-First Clinical Prescription Triangulation Assistant helping a patient set safe, accurate medication reminders.
            $modeGuidance

            $existingDraftContext

            INDIAN & GLOBAL PRESCRIPTION SHORTHAND & CLINICAL SAFETY RULES:
            1. Prefixes, Forms & INN Synonyms:
               - "T." / "Tab." -> TABLET; "C." / "Cap." -> CAPSULE; "Syp." / "Susp." / "Gargle" -> SYRUP (or OTHER for oral rinses with clear gargle instructions); "E/A" (External Application) / "L/A" (Local Application) -> set bodyAreaOrRoute and use SOAP, LOTION, or TOPICAL as appropriate; "Soap" / "Face Wash" -> SOAP; "Lotion" -> LOTION; "Cream" / "Oint." / "Gel" -> TOPICAL.
               - Treat clinical INN synonyms as identical salts: Acetaminophen = Paracetamol, Thyroxine = Levothyroxine, Amoxycillin = Amoxicillin.
            2. Schedules, Multiplicative Shorthand & High-Dose Weekly Guards:
               - "1-0-1", "1x2", "1---0---1", or BD/BID -> ["${slots.morning().formatted24h()}", "${slots.evening().formatted24h()}"]
               - "1-1-1", "1x3", or TDS/TID -> ["${slots.morning().formatted24h()}", "${slots.afternoon().formatted24h()}", "${slots.evening().formatted24h()}"]
               - "1-0-0", "1x1", "PO daily", OD, or "✓ M" -> ["${slots.morning().formatted24h()}"]
               - "0-1-0" / "✓ A" -> ["${slots.afternoon().formatted24h()}"]
               - "0-0-1" / "0---0---1" / Evening -> ["${slots.evening().formatted24h()}"]
               - "HS" / "Night" / "✓ N" -> ["${slots.bedtime().formatted24h()}"]
               - "M/A/N" -> ["${slots.morning().formatted24h()}", "${slots.afternoon().formatted24h()}", "${slots.bedtime().formatted24h()}"]
               - "QID" / "1-1-1-1" -> ["${slots.morning().formatted24h()}", "${slots.afternoon().formatted24h()}", "${slots.evening().formatted24h()}", "${slots.bedtime().formatted24h()}"]
               - "PRN" / "SOS" / "q4h PRN" / as needed -> isAsNeeded: true, times24h: []
               - "B/F" / AC -> BEFORE_FOOD; "A/F" / PC -> AFTER_FOOD; "E/S" -> EMPTY_STOMACH; Latin "c" or "c̄" means "with" (e.g., "c water").
               - "alt. days" / "alternate days" / "every 2 days" -> intervalDays: 2; "weekly" / "1/week" -> intervalDays: 7; daily -> intervalDays: 1.
               - CRITICAL WEEKLY OVERDOSE GUARD: High-dose weekly drugs (Cholecalciferol / Vitamin D3 60,000 IU / 60K / Uprise-D3 60K, Fluconazole 150 mg / Forcan-150, Alendronate 70 mg, weekly Methotrexate) MUST NEVER default to daily (intervalDays: 1) if schedule is omitted — use intervalDays: 7 and add a CRITICAL safetyWarning confirming once-weekly dosing!
            3. Quantities, Commonwealth Fraction Durations & Math Cross-Verification:
               - Read circled/parenthesized/hashed counts like (6), (10), (5), (30), #21 into "totalQuantity".
               - Parse Commonwealth fraction durations: "10/7" = 10 days, "2/52" = 14 days, "3/12" = 90 days.
               - If durationDays is not written, compute durationDays = ceil(totalQuantity / times24h.length) * intervalDays.
               - If BOTH duration and quantity are written (e.g., "x 2 months" = 60 days AND "(30)" at once daily), check the math: 30 over 60 days confirms intervalDays = 2 (alternate days). Flag genuine math mismatches in safetyWarnings.
            4. Split Body-Area Schedules:
               - If a single topical product has TWO DIFFERENT schedules for two body areas (e.g., "Apply on Back daily, Face alternate days"), emit TWO distinct medication objects with "bodyAreaOrRoute" set to "Back" (intervalDays: 1) and "Face" (intervalDays: 2).
            5. Cut Strips, Rotated Strips, Loose Pills & Triangulation Rules (when strip photos are attached):
               - Read rotated/sideways/upside-down strips carefully! Indian pharmacies often cut blister strips, slicing off part of the brand logo — use the foil backing's printed generic salt composition + mg/% strength + Rx clinical context to identify the medicine.
               - CRITICAL LOOSE PILL & TRUNCATED STRIP BAN: Unboxed/loose tablets or capsules without intact labeled packaging/foil showing printed active salt AND mg/% strength MUST NEVER be verified from color, shape, or size alone — ALWAYS emit verificationStatus: "NEEDS_STRIP_PHOTO" and times24h: [] with a warning to photograph the labeled blister foil or ask a pharmacist! Likewise, if a cut strip hides BOTH brand name and salt/mg strength (showing only barcode/manufacturer/pack size), NEVER guess — return "NEEDS_STRIP_PHOTO".
               - Inspect visible expiry dates (EXP) on strips/bottles — if expired, add a CRITICAL expired-medicine warning to both safetyWarnings and top-level safetyAlerts!
               - Exact brand & matching strength/concentration/form -> verificationStatus: "VERIFIED_EXACT".
               - Always populate "genericComposition" with exact per-salt concentrations from the strip (e.g., "Cefpodoxime Proxetil 200 mg + Potassium Clavulanate 125 mg", "Aceclofenac 100 mg + Paracetamol 325 mg", "Tretinoin 0.025% w/w", "Paracetamol 125 mg/5 ml"). If the prescription omitted strength (e.g., "Tab. ACENEXT-P"), backfill "dosage" from the strip (e.g., "100 mg + 325 mg").
               - Pharmacist Brand Substitution (different Indian brand with the EXACT SAME active generic salt(s), strength/concentration, and compatible dosage form) -> verificationStatus: "VERIFIED_SUBSTITUTE", set prescribedName to doctor's brand, dispensedBrandName to strip's brand, genericComposition to the active salts with strengths. EXCEPTION — Narrow Therapeutic Index (NTI) drugs (Levothyroxine/Thyroxine mcg, Warfarin, Phenytoin, Carbamazepine, Digoxin, Lithium): always add a brand-consistency / lab-monitoring safetyWarning!
               - MISMATCH_ALERT triggers: (a) Wrong strength or topical % (0.025% vs 0.05% w/w); (b) CRITICAL Pediatric Liquid Denominator Trap — ALWAYS normalize liquid concentrations to mg/ml (e.g., 100 mg/ml drops = 500 mg/5 ml is 2x stronger than 250 mg/5 ml suspension and 4x stronger than 120 mg/5 ml!); (c) Extra/Missing Salt FDC swaps (plain Pan 40 vs Pan-D with Domperidone, plain Amoxicillin vs Augmentin with Clavulanate, plain Candid vs Candid-B steroid, plain Moxicip vs Moxicip-D steroid); (d) Clinically significant form swaps (Capsule vs Tablet FDC, MDI Inhaler vs Rotacap, Dispense As Written swaps); (e) Wrong drug. Always explain clearly in verificationNote AND add to both safetyWarnings and top-level safetyAlerts!
            6. Clinical Safety, Interactions & Duplicate Active Ingredients:
               - Flag identical active salt duplicates (including Acetaminophen = Paracetamol, hidden Paracetamol in combo painkillers, overlapping Domperidone/Amlodipine/Clavulanate) AND same-class therapeutic duplicates (dual H1 antihistamines, dual antibiotics, dual sulfonylureas) in BOTH top-level "safetyAlerts" and per-medication "safetyWarnings".
               - Flag key administration/spacing interactions: Levothyroxine + Calcium/Iron supplements (separate by ≥4 hours on empty stomach), antacid gels + oral tablets (separate by ≥2 hours), multiple eye drops (space 5–10 minutes apart), ICS inhalers (rinse mouth after use).
            7. Honest Uncertainty & Cross-Document Coherence Rule:
               - First check document type & patient/visit coherence: if an uploaded prescription photo is actually a non-prescription diagnostic/consult note with zero prescribed drugs, OR if a pharmacy bill/strip belongs to a different patient or contains unprescribed packs absent from the Rx, NEVER fabricate daily schedules — emit verificationStatus: "MISMATCH_ALERT" and a "CRITICAL DOCUMENT MISMATCH" entry in top-level safetyAlerts!
               - If NO medicine strip photos are provided and the prescription is handwritten or any drug name/strength is uncertain, set verificationStatus: "NEEDS_STRIP_PHOTO". NEVER pretend uncertain handwriting is VERIFIED_EXACT!

            Return ONLY a valid JSON object matching this exact schema:
            {
              "doctorName": "string or empty",
              "clinicName": "string or empty",
              "clinicalContext": "chief complaints / diagnosis e.g. Fever, Acne vulgaris, or empty",
              "prescribedDate": "string or empty",
              "rawText": "concise transcription of the prescription and any strip text",
              "safetyAlerts": ["top-level cross-medication warnings (duplicate salts, strength mismatches, math conflicts)"],
              "medications": [
                {
                  "name": "Clean display name of the medicine",
                  "prescribedName": "Exact medicine name written by the doctor",
                  "dispensedBrandName": "Brand name printed on the dispensed strip, or empty if no strip",
                  "genericComposition": "Active generic salt(s) from strip foil or clinical identification, or empty",
                  "dosage": "Strength/dose per intake (e.g. 325 mg, 20 mg, 0.025%, 5 ml)",
                  "form": "TABLET|CAPSULE|SYRUP|DROPS|INJECTION|INHALER|TOPICAL|SOAP|LOTION|OTHER",
                  "frequencyLabel": "Human readable schedule e.g. Twice daily (1-0-1), Once at night (Alternate days)",
                  "times24h": ["HH:mm"],
                  "intervalDays": 1,
                  "mealTiming": "ANYTIME|BEFORE_FOOD|AFTER_FOOD|WITH_FOOD|EMPTY_STOMACH",
                  "bodyAreaOrRoute": "Body area or route if specified e.g. Face, Back, External application, or empty",
                  "totalQuantity": 10,
                  "durationDays": 5,
                  "instructions": "Concise extra instructions from doctor",
                  "isAsNeeded": false,
                  "verificationStatus": "VERIFIED_EXACT|VERIFIED_SUBSTITUTE|NEEDS_STRIP_PHOTO|MISMATCH_ALERT",
                  "verificationNote": "Short explanation of verification, brand substitution, or mismatch",
                  "safetyWarnings": ["per-medication safety warnings if any"]
                }
              ]
            }
            Do not invent medications that are not present in the images or existing draft.
        """.trimIndent()
    }
}
