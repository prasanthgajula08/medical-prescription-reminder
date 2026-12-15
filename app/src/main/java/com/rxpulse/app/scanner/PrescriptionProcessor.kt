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
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.ScanEngineMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

class PrescriptionProcessor(
    private val context: Context,
    private val geminiExtractor: GeminiVisionExtractor = GeminiVisionExtractor()
) {
    private val appContext = context.applicationContext

    suspend fun processImageUri(
        uri: Uri,
        settings: AppSettings
    ): Result<ParsedPrescriptionDraft> = withContext(Dispatchers.IO) {
        runCatching {
            val bitmap = decodeScaledBitmap(uri)
                ?: throw IllegalArgumentException("Could not decode the selected image.")
            val savedPath = persistPreviewImage(bitmap)
            extractFromBitmaps(listOf(bitmap), settings, savedPath)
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
            val savedPath = persistPreviewImage(pages.first())
            extractFromBitmaps(pages, settings, savedPath)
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
                bitmaps = bitmaps,
                apiKey = settings.geminiApiKey,
                modelName = settings.geminiModel,
                timeSlots = settings.timeSlots,
                savedImagePath = savedImagePath
            )
            if (aiResult.isSuccess) {
                return aiResult.getOrThrow()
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

    private fun persistPreviewImage(bitmap: Bitmap): String? {
        return runCatching {
            val dir = File(appContext.filesDir, "prescriptions").apply { mkdirs() }
            val file = File(dir, "rx_${System.currentTimeMillis()}.jpg")
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            file.absolutePath
        }.getOrNull()
    }
}
