package com.rxpulse.app.scanner

import android.graphics.Bitmap
import android.util.Base64
import com.rxpulse.app.model.DraftMedication
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.TimeSlotPreferences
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

class GeminiVisionExtractor(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun extractFromImages(
        bitmaps: List<Bitmap>,
        apiKey: String,
        modelName: String,
        timeSlots: TimeSlotPreferences,
        savedImagePath: String?
    ): Result<ParsedPrescriptionDraft> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanKey = apiKey.trim()
            require(cleanKey.isNotBlank()) { "Gemini API key is empty" }
            val model = modelName.trim().ifBlank { "gemini-2.5-flash" }

            val prompt = buildPrompt(timeSlots)
            val parts = buildJsonArray {
                add(buildJsonObject { put("text", prompt) })
                bitmaps.take(3).forEach { bmp ->
                    val jpegBytes = compressForApi(bmp)
                    val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                    add(
                        buildJsonObject {
                            put(
                                "inline_data",
                                buildJsonObject {
                                    put("mime_type", "image/jpeg")
                                    put("data", b64)
                                }
                            )
                        }
                    )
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

            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", cleanKey)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException("Gemini API HTTP ${response.code}: ${bodyStr.take(180)}")
                }
                parseGeminiResponse(bodyStr, model, timeSlots, savedImagePath)
            }
        }
    }

    internal fun parseGeminiResponse(
        rawApiResponse: String,
        modelName: String,
        timeSlots: TimeSlotPreferences,
        savedImagePath: String?
    ): ParsedPrescriptionDraft {
        val root = json.parseToJsonElement(rawApiResponse).jsonObject
        val text = root["candidates"]?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray
            ?.firstOrNull()?.jsonObject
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
        val clinicName = obj["clinicName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val dateText = obj["prescribedDate"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawTranscription = obj["rawText"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        val medsArray: JsonArray = obj["medications"]?.jsonArray ?: JsonArray(emptyList())
        val drafts = medsArray.mapNotNull { elem ->
            parseMedicationObject(elem.jsonObject, timeSlots)
        }

        val warnings = buildList {
            if (drafts.isEmpty()) {
                add("AI vision could not find clear medication lines in this image. Try a brighter, sharper photo or add meds manually.")
            }
        }

        return ParsedPrescriptionDraft(
            doctorName = doctorName,
            clinicName = clinicName,
            prescribedDateText = dateText,
            rawExtractedText = rawTranscription,
            engineUsed = "Gemini AI Vision ($modelName)",
            imagePath = savedImagePath,
            medications = drafts,
            warnings = warnings
        )
    }

    private fun parseMedicationObject(
        obj: JsonObject,
        slots: TimeSlotPreferences
    ): DraftMedication? {
        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (name.isBlank()) return null

        val dosage = obj["dosage"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val formStr = obj["form"]?.jsonPrimitive?.contentOrNull?.uppercase(Locale.US).orEmpty()
        val form = MedicationForm.entries.firstOrNull { it.name == formStr } ?: MedicationForm.TABLET

        val mealStr = obj["mealTiming"]?.jsonPrimitive?.contentOrNull?.uppercase(Locale.US).orEmpty()
        val mealTiming = MealTiming.entries.firstOrNull { it.name == mealStr } ?: MealTiming.ANYTIME

        val isAsNeeded = obj["isAsNeeded"]?.jsonPrimitive?.booleanOrNull == true
        val frequencyLabel = obj["frequencyLabel"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.ifBlank { null }
            ?: if (isAsNeeded) "As needed (PRN)" else "Once daily"

        val durationDays = obj["durationDays"]?.jsonPrimitive?.intOrNull?.takeIf { it in 1..365 }
        val instructions = obj["instructions"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        val times = obj["times24h"]?.jsonArray?.mapNotNull { t ->
            parseTime24h(t.jsonPrimitive.contentOrNull.orEmpty())
        }?.distinct()?.sorted().orEmpty()

        val finalTimes = when {
            isAsNeeded -> emptyList()
            times.isNotEmpty() -> times
            else -> listOf(slots.morning())
        }

        return DraftMedication(
            name = name,
            dosage = dosage,
            form = form,
            times = finalTimes,
            mealTiming = mealTiming,
            frequencyLabel = frequencyLabel,
            durationDays = durationDays,
            instructions = instructions,
            isAsNeeded = isAsNeeded
        )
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

    private fun buildPrompt(slots: TimeSlotPreferences): String {
        return """
            You are a clinical prescription reader helping a patient set medication reminders.
            Carefully read the attached medical prescription image(s) (which may be printed or handwritten) and return ONLY a valid JSON object matching this exact schema:
            {
              "doctorName": "string or empty",
              "clinicName": "string or empty",
              "prescribedDate": "string or empty",
              "rawText": "short transcription of the prescription",
              "medications": [
                {
                  "name": "Medication name (e.g. Amoxicillin)",
                  "dosage": "Strength/dose per intake (e.g. 500 mg, 5 ml, 1 tablet)",
                  "form": "TABLET|CAPSULE|SYRUP|DROPS|INJECTION|INHALER|TOPICAL|OTHER",
                  "frequencyLabel": "Human readable schedule e.g. Twice daily (1-0-1), Once at bedtime (HS), Every 8 hours, As needed (PRN)",
                  "times24h": ["HH:mm", "..."],
                  "mealTiming": "ANYTIME|BEFORE_FOOD|AFTER_FOOD|WITH_FOOD|EMPTY_STOMACH",
                  "durationDays": integer or null if ongoing/not specified,
                  "instructions": "Concise extra instructions from the doctor",
                  "isAsNeeded": boolean
                }
              ]
            }
            Map doctor shorthand using the user's preferred daily slots:
            - Morning / OD / 1-0-0 -> "${slots.morning().formatted24h()}"
            - Afternoon / 0-1-0 -> "${slots.afternoon().formatted24h()}"
            - Evening / Dinner / 0-0-1 -> "${slots.evening().formatted24h()}"
            - Bedtime / HS / QHS -> "${slots.bedtime().formatted24h()}"
            - 1-0-1 or BD/BID -> ["${slots.morning().formatted24h()}", "${slots.evening().formatted24h()}"]
            - 1-1-1 or TDS/TID -> ["${slots.morning().formatted24h()}", "${slots.afternoon().formatted24h()}", "${slots.evening().formatted24h()}"]
            - QID / 1-1-1-1 -> ["${slots.morning().formatted24h()}", "${slots.afternoon().formatted24h()}", "${slots.evening().formatted24h()}", "${slots.bedtime().formatted24h()}"]
            - PRN / SOS / as needed -> isAsNeeded: true and times24h: []
            Do not invent medications that are not in the prescription.
        """.trimIndent()
    }
}
