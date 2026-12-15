package com.rxpulse.app.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.rxpulse.app.model.AppSettings
import com.rxpulse.app.model.DraftMedication
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.PrescriptionRecord
import com.rxpulse.app.model.ScanEngineMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.max

class PrescriptionProcessor(
    private val context: Context,
    private val geminiExtractor: GeminiVisionExtractor = GeminiVisionExtractor()
) {
    private val appContext = context.applicationContext

    /**
     * Decodes a scaled, EXIF-oriented bitmap from [uri] and persists it as a JPEG inside
     * `filesDir/prescriptions/` for preview and later strip triangulation.
     */
    fun persistTempImage(uri: Uri, prefix: String = "strip"): String? {
        val bitmap = decodeScaledBitmap(uri) ?: return null
        return try {
            persistBitmap(bitmap, prefix)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    suspend fun processImageUri(
        uri: Uri,
        settings: AppSettings
    ): Result<ParsedPrescriptionDraft> = withContext(Dispatchers.IO) {
        runCatching {
            val bitmap = decodeScaledBitmap(uri)
                ?: throw IllegalArgumentException("Could not decode the selected image.")
            try {
                val savedPath = persistBitmap(bitmap, prefix = "rx")
                extractFromBitmaps(listOf(bitmap), settings, savedPath)
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    suspend fun processPdfUri(
        uri: Uri,
        settings: AppSettings
    ): Result<ParsedPrescriptionDraft> = withContext(Dispatchers.IO) {
        runCatching {
            val pages = renderPdfPages(uri, maxPages = 3)
            if (pages.isEmpty()) {
                throw IllegalArgumentException("This PDF has no readable pages.")
            }
            try {
                val savedPath = persistBitmap(pages.first(), prefix = "rx")
                extractFromBitmaps(pages, settings, savedPath)
            } finally {
                pages.forEach { bmp ->
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        }
    }

    fun processRawText(
        rawText: String,
        settings: AppSettings
    ): ParsedPrescriptionDraft {
        return PrescriptionParser.parse(
            rawText = rawText,
            timeSlots = settings.timeSlots,
            engineUsed = "Text Parser",
            imagePath = null
        )
    }

    /**
     * Triangulates an existing [ParsedPrescriptionDraft] (and its saved prescription photo, if any)
     * against newly captured front & back medicine strip photos.
     * Uses Gemini AI Triangulation when configured and enabled, with automatic on-device ML Kit OCR
     * + Indian salt triangulation fallback.
     */
    suspend fun verifyDraftWithStrips(
        draft: ParsedPrescriptionDraft,
        frontPaths: List<String>,
        backPaths: List<String>,
        settings: AppSettings
    ): Result<ParsedPrescriptionDraft> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanFrontPaths = frontPaths.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val cleanBackPaths = backPaths.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val mergedFrontPaths = (draft.stripFrontPaths + cleanFrontPaths).filter { it.isNotBlank() }.distinct()
            val mergedBackPaths = (draft.stripBackPaths + cleanBackPaths).filter { it.isNotBlank() }.distinct()

            val rxBitmaps = listOfNotNull(draft.imagePath?.takeIf { it.isNotBlank() }?.let { decodeFileBitmap(it) })
            val frontBitmaps = cleanFrontPaths.mapNotNull { decodeFileBitmap(it) }
            val backBitmaps = cleanBackPaths.mapNotNull { decodeFileBitmap(it) }

            try {
                if (frontBitmaps.isEmpty() && backBitmaps.isEmpty()) {
                    throw IllegalArgumentException("Please add at least one readable medicine strip photo to verify.")
                }

                val shouldTryGemini = settings.scanEngineMode == ScanEngineMode.AUTO_AI_PREFERRED &&
                    settings.geminiApiKey.isNotBlank()

                var fallbackWarning: String? = null
                if (shouldTryGemini) {
                    val aiResult = geminiExtractor.extractFromImages(
                        prescriptionBitmaps = rxBitmaps,
                        stripFrontBitmaps = frontBitmaps,
                        stripBackBitmaps = backBitmaps,
                        existingDraft = draft,
                        apiKey = settings.geminiApiKey,
                        modelName = settings.geminiModel,
                        timeSlots = settings.timeSlots,
                        savedPrescriptionPath = draft.imagePath,
                        savedFrontPaths = mergedFrontPaths,
                        savedBackPaths = mergedBackPaths
                    )
                    if (aiResult.isSuccess) {
                        val aiDraft = aiResult.getOrThrow()
                        val mergedAlerts = (aiDraft.safetyAlerts +
                            PrescriptionParser.detectDuplicateSaltsAndMathWarnings(aiDraft.medications))
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                            .distinct()
                        return@runCatching aiDraft.copy(
                            imagePath = aiDraft.imagePath ?: draft.imagePath,
                            stripFrontPaths = mergedFrontPaths,
                            stripBackPaths = mergedBackPaths,
                            safetyAlerts = mergedAlerts
                        )
                    } else {
                        fallbackWarning = "Gemini AI triangulation unavailable (${aiResult.exceptionOrNull()?.message?.take(60) ?: "error"}). Verified with on-device strip OCR instead."
                    }
                }

                val stripOcrText = runOnDeviceOcr(frontBitmaps + backBitmaps)
                val triangulated = PrescriptionParser.triangulateOfflineWithStripText(
                    draft = draft.copy(
                        stripFrontPaths = mergedFrontPaths,
                        stripBackPaths = mergedBackPaths
                    ),
                    stripOcrText = stripOcrText,
                    stripFrontPath = cleanFrontPaths.firstOrNull(),
                    stripBackPath = cleanBackPaths.firstOrNull()
                )

                val mergedAlerts = (triangulated.safetyAlerts +
                    PrescriptionParser.detectDuplicateSaltsAndMathWarnings(triangulated.medications))
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()

                val updatedWarnings = buildList {
                    if (fallbackWarning != null) add(fallbackWarning)
                    if (stripOcrText.isBlank()) {
                        add("Could not read printed text on the strip photo — try closer lighting on the shiny foil back.")
                    }
                    addAll(triangulated.warnings)
                }.distinct()

                triangulated.copy(
                    engineUsed = "On-Device Strip Triangulation",
                    warnings = updatedWarnings,
                    safetyAlerts = mergedAlerts
                )
            } finally {
                (rxBitmaps + frontBitmaps + backBitmaps).forEach { bmp ->
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        }
    }

    /**
     * Retroactively verifies already-saved [medications] (associated with an optional [prescription])
     * against front & back medicine strip photos, mapping verified fields back onto the original
     * Medication IDs and returning `(updatedMedications, safetyAlerts)`.
     */
    suspend fun verifySavedMedicationsWithStrips(
        prescription: PrescriptionRecord?,
        medications: List<Medication>,
        frontPaths: List<String>,
        backPaths: List<String>,
        settings: AppSettings
    ): Result<Pair<List<Medication>, List<String>>> = withContext(Dispatchers.IO) {
        runCatching {
            val tempDraft = ParsedPrescriptionDraft(
                doctorName = prescription?.doctorName.orEmpty(),
                clinicName = prescription?.clinicName.orEmpty(),
                clinicalContext = prescription?.clinicalContext.orEmpty(),
                prescribedDateText = prescription?.prescribedDateText.orEmpty(),
                rawExtractedText = prescription?.rawExtractedText.orEmpty(),
                engineUsed = prescription?.engineUsed ?: "Saved Medications",
                imagePath = prescription?.imagePath,
                stripFrontPaths = prescription?.stripFrontPaths.orEmpty(),
                stripBackPaths = prescription?.stripBackPaths.orEmpty(),
                medications = medications.map { med ->
                    DraftMedication(
                        tempId = med.id,
                        name = med.name,
                        prescribedName = med.prescribedName.ifBlank { med.name },
                        dispensedBrandName = med.dispensedBrandName,
                        genericComposition = med.genericComposition,
                        dosage = med.dosage,
                        form = med.form,
                        times = med.times,
                        intervalDays = med.intervalDays,
                        mealTiming = med.mealTiming,
                        bodyAreaOrRoute = med.bodyAreaOrRoute,
                        frequencyLabel = med.frequencyLabel,
                        totalQuantity = med.totalQuantity,
                        durationDays = med.durationDays,
                        instructions = med.instructions,
                        isAsNeeded = med.isAsNeeded,
                        verificationStatus = med.verificationStatus,
                        verificationNote = med.verificationNote,
                        safetyWarnings = med.safetyWarnings,
                        stripImagePath = med.stripImagePath
                    )
                }
            )

            val verifiedDraft = verifyDraftWithStrips(
                draft = tempDraft,
                frontPaths = frontPaths,
                backPaths = backPaths,
                settings = settings
            ).getOrThrow()

            val remainingCandidates = verifiedDraft.medications.toMutableList()
            val updatedMedications = medications.mapIndexed { idx, original ->
                val matched = claimBestDraftMatch(
                    original = original,
                    originalIndex = idx,
                    totalOriginals = medications.size,
                    candidates = remainingCandidates,
                    allVerified = verifiedDraft.medications
                )
                if (matched == null) {
                    original
                } else {
                    remainingCandidates.remove(matched)
                    original.copy(
                        name = matched.name.ifBlank { original.name },
                        prescribedName = matched.prescribedName.ifBlank {
                            original.prescribedName.ifBlank { original.name }
                        },
                        dispensedBrandName = matched.dispensedBrandName.ifBlank { original.dispensedBrandName },
                        genericComposition = matched.genericComposition.ifBlank { original.genericComposition },
                        dosage = matched.dosage.ifBlank { original.dosage },
                        verificationStatus = matched.verificationStatus,
                        verificationNote = matched.verificationNote,
                        safetyWarnings = matched.safetyWarnings,
                        stripImagePath = matched.stripImagePath ?: original.stripImagePath
                    )
                }
            }

            val finalDraftsForSafety = updatedMedications.map { med ->
                DraftMedication(
                    tempId = med.id,
                    name = med.name,
                    prescribedName = med.prescribedName,
                    dispensedBrandName = med.dispensedBrandName,
                    genericComposition = med.genericComposition,
                    dosage = med.dosage,
                    form = med.form,
                    times = med.times,
                    intervalDays = med.intervalDays,
                    mealTiming = med.mealTiming,
                    bodyAreaOrRoute = med.bodyAreaOrRoute,
                    frequencyLabel = med.frequencyLabel,
                    totalQuantity = med.totalQuantity,
                    durationDays = med.durationDays,
                    instructions = med.instructions,
                    isAsNeeded = med.isAsNeeded,
                    verificationStatus = med.verificationStatus,
                    verificationNote = med.verificationNote,
                    safetyWarnings = med.safetyWarnings,
                    stripImagePath = med.stripImagePath
                )
            }

            val safetyAlerts = (verifiedDraft.safetyAlerts +
                PrescriptionParser.detectDuplicateSaltsAndMathWarnings(finalDraftsForSafety))
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()

            updatedMedications to safetyAlerts
        }
    }

    private fun claimBestDraftMatch(
        original: Medication,
        originalIndex: Int,
        totalOriginals: Int,
        candidates: List<DraftMedication>,
        allVerified: List<DraftMedication>
    ): DraftMedication? {
        if (candidates.isEmpty()) return null

        // 1. Exact tempId match (offline triangulation keeps tempId == original.id)
        candidates.firstOrNull { it.tempId == original.id }?.let { return it }

        val origKey = normalizeNameKey(original.prescribedName.ifBlank { original.name })
        val origDisplayKey = normalizeNameKey(original.name)
        val origArea = original.bodyAreaOrRoute.trim().lowercase(Locale.US)

        // 2. Exact name + body area match (handles split topical schedules like Back vs Face)
        if (origArea.isNotBlank()) {
            candidates.firstOrNull { c ->
                val cArea = c.bodyAreaOrRoute.trim().lowercase(Locale.US)
                cArea == origArea && (
                    normalizeNameKey(c.prescribedName) == origKey ||
                        normalizeNameKey(c.name) == origKey ||
                        normalizeNameKey(c.name) == origDisplayKey
                    )
            }?.let { return it }
        }

        // 3. Exact normalized name / prescribedName match
        candidates.firstOrNull { c ->
            val cPrescribed = normalizeNameKey(c.prescribedName)
            val cName = normalizeNameKey(c.name)
            cPrescribed == origKey || cName == origKey || cName == origDisplayKey ||
                (origKey.length >= 4 && (cPrescribed.contains(origKey) || origKey.contains(cPrescribed)))
        }?.let { return it }

        // 4. Token overlap match (handles Gemini refining handwritten name spelling)
        val origTokens = original.prescribedName.ifBlank { original.name }
            .lowercase(Locale.US)
            .split(Regex("""[^a-z0-9]+"""))
            .filter { it.length >= 3 }
            .toSet()
        if (origTokens.isNotEmpty()) {
            val bestTokenMatch = candidates.maxByOrNull { c ->
                val cTokens = "${c.prescribedName} ${c.name} ${c.dispensedBrandName}"
                    .lowercase(Locale.US)
                    .split(Regex("""[^a-z0-9]+"""))
                    .filter { it.length >= 3 }
                    .toSet()
                origTokens.intersect(cTokens).size
            }
            if (bestTokenMatch != null) {
                val cTokens = "${bestTokenMatch.prescribedName} ${bestTokenMatch.name} ${bestTokenMatch.dispensedBrandName}"
                    .lowercase(Locale.US)
                    .split(Regex("""[^a-z0-9]+"""))
                    .filter { it.length >= 3 }
                    .toSet()
                if (origTokens.intersect(cTokens).isNotEmpty()) {
                    return bestTokenMatch
                }
            }
        }

        // 5. Positional fallback when Gemini returns the exact same number of meds in order
        if (allVerified.size == totalOriginals) {
            val positional = allVerified.getOrNull(originalIndex)
            if (positional != null && positional in candidates) {
                return positional
            }
        }

        return null
    }

    private fun normalizeNameKey(raw: String): String {
        return raw.lowercase(Locale.US).replace(Regex("""[^a-z0-9]"""), "")
    }

    private suspend fun extractFromBitmaps(
        bitmaps: List<Bitmap>,
        settings: AppSettings,
        savedImagePath: String?
    ): ParsedPrescriptionDraft {
        val shouldTryGemini = settings.scanEngineMode == ScanEngineMode.AUTO_AI_PREFERRED &&
            settings.geminiApiKey.isNotBlank()

        var fallbackWarning: String? = null
        if (shouldTryGemini) {
            val aiResult = geminiExtractor.extractFromImages(
                prescriptionBitmaps = bitmaps,
                apiKey = settings.geminiApiKey,
                modelName = settings.geminiModel,
                timeSlots = settings.timeSlots,
                savedPrescriptionPath = savedImagePath
            )
            if (aiResult.isSuccess) {
                val aiDraft = aiResult.getOrThrow()
                val mergedAlerts = (aiDraft.safetyAlerts +
                    PrescriptionParser.detectDuplicateSaltsAndMathWarnings(aiDraft.medications))
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                return aiDraft.copy(safetyAlerts = mergedAlerts)
            } else {
                fallbackWarning = "Gemini AI Vision unavailable (${aiResult.exceptionOrNull()?.message?.take(60) ?: "error"}). Used on-device OCR instead."
            }
        }

        val combinedText = runOnDeviceOcr(bitmaps)
        val parsed = PrescriptionParser.parse(
            rawText = combinedText,
            timeSlots = settings.timeSlots,
            engineUsed = "On-Device ML Kit OCR",
            imagePath = savedImagePath
        )

        return if (fallbackWarning != null) {
            parsed.copy(warnings = listOf(fallbackWarning) + parsed.warnings)
        } else {
            parsed
        }
    }

    private suspend fun runOnDeviceOcr(bitmaps: List<Bitmap>): String {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            val pagesText = bitmaps.map { bmp ->
                val image = InputImage.fromBitmap(bmp, 0)
                val visionText = recognizer.process(image).await()
                // Preserve natural top-to-bottom line ordering
                visionText.textBlocks
                    .sortedBy { it.boundingBox?.top ?: 0 }
                    .flatMap { block ->
                        block.lines
                            .sortedBy { it.boundingBox?.top ?: 0 }
                            .map { it.text.trim() }
                    }
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
            }
            pagesText.filter { it.isNotBlank() }.joinToString("\n\n")
        } finally {
            runCatching { recognizer.close() }
        }
    }

    private fun decodeFileBitmap(path: String, maxDim: Int = 1600): Bitmap? {
        val file = File(path)
        if (!file.exists() || !file.isFile) return null

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        val origW = boundsOpts.outWidth
        val origH = boundsOpts.outHeight
        if (origW <= 0 || origH <= 0) return null

        var sampleSize = 1
        while (max(origW / sampleSize, origH / sampleSize) > maxDim * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val rawBitmap = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null

        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        return applyScaleAndRotation(rawBitmap, orientation, maxDim)
    }

    private fun decodeScaledBitmap(uri: Uri, maxDim: Int = 1600): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
        val origW = boundsOpts.outWidth
        val origH = boundsOpts.outHeight
        if (origW <= 0 || origH <= 0) return null

        var sampleSize = 1
        while (max(origW / sampleSize, origH / sampleSize) > maxDim * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val rawBitmap = appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val orientation = runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { exifStream ->
                ExifInterface(exifStream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        return applyScaleAndRotation(rawBitmap, orientation, maxDim)
    }

    private fun applyScaleAndRotation(rawBitmap: Bitmap, orientation: Int, maxDim: Int): Bitmap {
        val rotation = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }

        val currentMax = max(rawBitmap.width, rawBitmap.height)
        val scale = if (currentMax > maxDim) maxDim.toFloat() / currentMax else 1f
        if (rotation == 0f && scale == 1f) return rawBitmap

        val matrix = Matrix().apply {
            if (scale < 1f) postScale(scale, scale)
            if (rotation != 0f) postRotate(rotation)
        }
        val transformed = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
        if (transformed != rawBitmap) {
            rawBitmap.recycle()
        }
        return transformed
    }

    private fun renderPdfPages(uri: Uri, maxPages: Int): List<Bitmap> {
        val pfd = appContext.contentResolver.openFileDescriptor(uri, "r") ?: return emptyList()
        return pfd.use { descriptor ->
            val renderer = PdfRenderer(descriptor)
            renderer.use { pdf ->
                val count = pdf.pageCount.coerceAtMost(maxPages)
                (0 until count).map { idx ->
                    pdf.openPage(idx).use { page ->
                        val targetWidth = 1400
                        val scale = targetWidth.toFloat() / page.width.coerceAtLeast(1)
                        val targetHeight = (page.height * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bmp)
                        canvas.drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }
    }

    private fun persistBitmap(bitmap: Bitmap, prefix: String): String? {
        return runCatching {
            val safePrefix = prefix.replace(Regex("""[^a-zA-Z0-9_-]"""), "").ifBlank { "img" }
            val dir = File(appContext.filesDir, "prescriptions").apply { mkdirs() }
            val unique = UUID.randomUUID().toString().take(6)
            val file = File(dir, "${safePrefix}_${System.currentTimeMillis()}_$unique.jpg")
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            file.absolutePath
        }.getOrNull()
    }
}
