package com.rxpulse.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rxpulse.app.model.DraftMedication
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.ScanEngineMode
import com.rxpulse.app.model.VerificationStatus
import com.rxpulse.app.ui.components.MedicationEditorDialog
import com.rxpulse.app.ui.components.PillTag
import com.rxpulse.app.ui.components.RxTimePickerDialog
import com.rxpulse.app.ui.components.VerificationBadge
import com.rxpulse.app.ui.components.medicationFormIcon
import com.rxpulse.app.ui.components.rememberThumbnailBitmap
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScanScreen(
    isScanning: Boolean,
    scanningMessage: String,
    scanError: String?,
    draft: ParsedPrescriptionDraft?,
    pendingStripFrontPaths: List<String>,
    pendingStripBackPaths: List<String>,
    hasGeminiKey: Boolean,
    scanEngineMode: ScanEngineMode,
    onTakePhoto: () -> Unit,
    onPickImage: () -> Unit,
    onPickPdf: () -> Unit,
    onParseRawText: (String) -> Unit,
    onLoadSample: () -> Unit,
    onCaptureStripFront: () -> Unit,
    onPickStripFront: () -> Unit,
    onCaptureStripBack: () -> Unit,
    onPickStripBack: () -> Unit,
    onRemoveStripPhoto: (Boolean, String) -> Unit,
    onRunStripVerification: () -> Unit,
    onShareForPharmacistCheck: (DraftMedication) -> Unit,
    onUpdateDraft: (ParsedPrescriptionDraft) -> Unit,
    onClearDraft: () -> Unit,
    onConfirmSaveDraft: (ParsedPrescriptionDraft) -> Unit,
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showPasteDialog by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var editingDraftMed by remember { mutableStateOf<DraftMedication?>(null) }
    var addingNewDraftMed by remember { mutableStateOf(false) }
    var timePickerTargetId by remember { mutableStateOf<String?>(null) }
    var showRawTextEditor by remember { mutableStateOf(false) }

    if (isScanning) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp)
        ) {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(28.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(44.dp))
                    Text(
                        text = scanningMessage.ifBlank { "Reading prescription..." },
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = if (hasGeminiKey && scanEngineMode == ScanEngineMode.AUTO_AI_PREFERRED) {
                            "Cross-checking handwriting, medicine strip salts, dosages, and daily schedules with Gemini AI Vision"
                        } else {
                            "Extracting text offline with On-Device ML Kit OCR & clinical Rx parser"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        return
    }

    if (draft == null) {
        // Upload / Scan Hub (India-first 2-step flow)
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = modifier.fillMaxSize()
        ) {
            item(key = "intro") {
                Card(
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(20.dp)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PillTag(
                                text = if (hasGeminiKey && scanEngineMode == ScanEngineMode.AUTO_AI_PREFERRED) {
                                    "Gemini AI Vision + Offline OCR"
                                } else {
                                    "On-Device Offline OCR"
                                }
                            )
                            PillTag(
                                text = "No pharmacy bill needed",
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        Text(
                            text = "2-Step Prescription & Strip Check",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            TwoStepRow(
                                stepNumber = "1",
                                title = "Snap or upload the prescription",
                                description = "Extracts brand names, 1-0-1 / BD / TDS timings, meal rules, alternate-day schedules, and course length."
                            )
                            TwoStepRow(
                                stepNumber = "2",
                                title = "Snap front & back of your medicine strips",
                                description = "Auto-verifies exact drug salt & strength from your strips, tubes, or bottles — catches substitutions and mismatches."
                            )
                        }
                    }
                }
            }

            if (!scanError.isNullOrBlank()) {
                item(key = "error") {
                    ErrorBanner(message = scanError)
                }
            }

            item(key = "primary_actions") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    UploadSourceTile(
                        title = "Take Photo",
                        subtitle = "Camera capture",
                        icon = Icons.Outlined.CameraAlt,
                        highlighted = true,
                        onClick = onTakePhoto,
                        modifier = Modifier.weight(1f)
                    )
                    UploadSourceTile(
                        title = "Upload Image",
                        subtitle = "Gallery photo",
                        icon = Icons.Outlined.Image,
                        highlighted = false,
                        onClick = onPickImage,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item(key = "secondary_actions") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    UploadSourceTile(
                        title = "Upload PDF",
                        subtitle = "Digital Rx PDF",
                        icon = Icons.Outlined.PictureAsPdf,
                        highlighted = false,
                        onClick = onPickPdf,
                        modifier = Modifier.weight(1f)
                    )
                    UploadSourceTile(
                        title = "Paste Rx Text",
                        subtitle = "Typed notes",
                        icon = Icons.Outlined.TextFields,
                        highlighted = false,
                        onClick = { showPasteDialog = true },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item(key = "sample_card") {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "Want to see it in action?",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Run a realistic multi-drug prescription through the parser right now.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        FilledTonalButton(onClick = onLoadSample) {
                            Icon(Icons.Outlined.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Sample")
                        }
                    }
                }
            }

            item(key = "tips") {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Text(
                            text = "Tips for best accuracy",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "• Keep the prescription flat in bright light when photographing.\n• In Step 2, lay strips/tubes on a table and take 1 front + 1 back photo — even cut strips work!\n• Understands 1-0-1, 1-1-1, OD, BD/BID, TDS/TID, HS, alternate days, before/after food, and course lengths.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    } else {
        // Review & Verify Extracted Prescription
        val previewBitmap = rememberThumbnailBitmap(draft.imagePath, maxDimPx = 640)

        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = modifier.fillMaxSize()
        ) {
            item(key = "review_header") {
                Card(
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                PillTag(text = draft.engineUsed)
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "Review & Verify Prescription",
                                    style = MaterialTheme.typography.titleLarge
                                )
                            }
                            TextButton(onClick = onClearDraft) {
                                Text("Scan another")
                            }
                        }

                        if (draft.clinicalContext.isNotBlank()) {
                            PillTag(
                                text = "Context: ${draft.clinicalContext}",
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }

                        if (previewBitmap != null) {
                            Image(
                                bitmap = previewBitmap,
                                contentDescription = "Scanned prescription preview",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(150.dp)
                                    .clip(RoundedCornerShape(18.dp))
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = draft.doctorName,
                                onValueChange = { onUpdateDraft(draft.copy(doctorName = it)) },
                                label = { Text("Doctor") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = draft.prescribedDateText,
                                onValueChange = { onUpdateDraft(draft.copy(prescribedDateText = it)) },
                                label = { Text("Date") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(0.85f)
                            )
                        }

                        if (draft.rawExtractedText.isNotBlank()) {
                            OutlinedButton(
                                onClick = { showRawTextEditor = !showRawTextEditor },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Outlined.TextFields, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (showRawTextEditor) "Hide Extracted Text" else "Inspect / Edit Raw OCR Text")
                            }
                        }

                        if (showRawTextEditor) {
                            var editableRaw by remember(draft.rawExtractedText) { mutableStateOf(draft.rawExtractedText) }
                            OutlinedTextField(
                                value = editableRaw,
                                onValueChange = { editableRaw = it },
                                label = { Text("Raw prescription text") },
                                minLines = 4,
                                maxLines = 8,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                            FilledTonalButton(
                                onClick = { onParseRawText(editableRaw) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Re-parse Edited Text")
                            }
                        }
                    }
                }
            }

            if (!scanError.isNullOrBlank()) {
                item(key = "review_error") {
                    ErrorBanner(message = scanError)
                }
            }

            if (draft.medications.isEmpty() && (!hasGeminiKey || scanEngineMode == ScanEngineMode.ON_DEVICE_ONLY) && draft.imagePath != null) {
                item(key = "handwritten_ai_callout") {
                    Card(
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = "Handwritten prescription detected?",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                            Text(
                                text = "On-device offline OCR reads printed text (medicine strips, pharmacy bills, printed Rx) but cannot read handwritten doctor scripts. Enable Gemini AI Vision in Settings to decode handwritten prescriptions automatically.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.9f)
                            )
                            Button(
                                onClick = onOpenSettings,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Open AI Vision Settings")
                            }
                        }
                    }
                }
            }

            // Step 2: Strip Verification Triangulation Card
            item(key = "strip_verification_card") {
                StripVerificationCard(
                    pendingStripFrontPaths = pendingStripFrontPaths,
                    pendingStripBackPaths = pendingStripBackPaths,
                    unverifiedCount = draft.unverifiedCount,
                    onCaptureStripFront = onCaptureStripFront,
                    onPickStripFront = onPickStripFront,
                    onCaptureStripBack = onCaptureStripBack,
                    onPickStripBack = onPickStripBack,
                    onRemoveStripPhoto = onRemoveStripPhoto,
                    onRunStripVerification = onRunStripVerification
                )
            }

            // Safety Alerts Banner (duplicate salts, strength mismatch, etc.)
            if (draft.safetyAlerts.isNotEmpty()) {
                item(key = "safety_alerts") {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = "Safety Alerts (${draft.safetyAlerts.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            draft.safetyAlerts.forEach { alert ->
                                Text(
                                    text = "• $alert",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }

            if (draft.warnings.isNotEmpty()) {
                item(key = "warnings") {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(14.dp)
                        ) {
                            draft.warnings.forEach { warn ->
                                Text(
                                    text = "• $warn",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }
                }
            }

            item(key = "meds_title") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Detected Medications (${draft.medications.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    OutlinedButton(onClick = { addingNewDraftMed = true }) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add med")
                    }
                }
            }

            items(draft.medications, key = { it.tempId }) { med ->
                DraftMedicationCard(
                    med = med,
                    onEdit = { editingDraftMed = med },
                    onDelete = {
                        onUpdateDraft(draft.copy(medications = draft.medications.filterNot { it.tempId == med.tempId }))
                    },
                    onAddTime = { timePickerTargetId = med.tempId },
                    onRemoveTime = { timeToRemove ->
                        if (med.times.size > 1) {
                            val updated = draft.medications.map {
                                if (it.tempId == med.tempId) it.copy(times = it.times.filterNot { t -> t == timeToRemove })
                                else it
                            }
                            onUpdateDraft(draft.copy(medications = updated))
                        }
                    },
                    onShareForPharmacistCheck = { onShareForPharmacistCheck(med) }
                )
            }

            item(key = "confirm_cta") {
                val hasUnverified = draft.unverifiedCount > 0
                Button(
                    enabled = draft.medications.isNotEmpty(),
                    onClick = { onConfirmSaveDraft(draft) },
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                ) {
                    Icon(
                        if (hasUnverified) Icons.Outlined.Schedule else Icons.Outlined.Verified,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (hasUnverified) {
                            "Save & Remind Me to Verify (${draft.unverifiedCount} unverified)"
                        } else {
                            "Save & Schedule Verified Reminders (${draft.medications.size})"
                        },
                        style = MaterialTheme.typography.titleSmall
                    )
                }
            }
        }
    }

    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            title = { Text("Paste Prescription Text") },
            text = {
                OutlinedTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it },
                    label = { Text("Prescription lines") },
                    placeholder = { Text("e.g. Tab. Amoxicillin 500mg 1-1-1 After food x 5 days") },
                    minLines = 5,
                    maxLines = 10,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = pasteText.isNotBlank(),
                    onClick = {
                        showPasteDialog = false
                        onParseRawText(pasteText)
                    }
                ) { Text("Extract Medications") }
            },
            dismissButton = {
                TextButton(onClick = { showPasteDialog = false }) { Text("Cancel") }
            }
        )
    }

    val targetDraft = draft
    if (editingDraftMed != null && targetDraft != null) {
        val current = editingDraftMed!!
        MedicationEditorDialog(
            initialMedication = Medication(
                id = current.tempId,
                name = current.name,
                prescribedName = current.prescribedName,
                dispensedBrandName = current.dispensedBrandName,
                genericComposition = current.genericComposition,
                dosage = current.dosage,
                form = current.form,
                times = current.times,
                intervalDays = current.intervalDays,
                mealTiming = current.mealTiming,
                bodyAreaOrRoute = current.bodyAreaOrRoute,
                frequencyLabel = current.frequencyLabel,
                totalQuantity = current.totalQuantity,
                durationDays = current.durationDays,
                startDateEpochDay = LocalDate.now().toEpochDay(),
                instructions = current.instructions,
                isAsNeeded = current.isAsNeeded,
                verificationStatus = current.verificationStatus,
                verificationNote = current.verificationNote,
                safetyWarnings = current.safetyWarnings,
                stripImagePath = current.stripImagePath
            ),
            onDismiss = { editingDraftMed = null },
            onSave = { edited ->
                val updatedList = targetDraft.medications.map {
                    if (it.tempId == current.tempId) {
                        it.copy(
                            name = edited.name,
                            genericComposition = edited.genericComposition,
                            dosage = edited.dosage,
                            form = edited.form,
                            times = edited.times,
                            intervalDays = edited.intervalDays,
                            mealTiming = edited.mealTiming,
                            bodyAreaOrRoute = edited.bodyAreaOrRoute,
                            frequencyLabel = edited.frequencyLabel,
                            totalQuantity = edited.totalQuantity,
                            durationDays = edited.durationDays,
                            instructions = edited.instructions,
                            isAsNeeded = edited.isAsNeeded,
                            confidenceNote = ""
                        )
                    } else it
                }
                onUpdateDraft(targetDraft.copy(medications = updatedList))
                editingDraftMed = null
            }
        )
    }

    if (addingNewDraftMed && targetDraft != null) {
        MedicationEditorDialog(
            initialMedication = null,
            onDismiss = { addingNewDraftMed = false },
            onSave = { added ->
                val newItem = DraftMedication(
                    name = added.name,
                    genericComposition = added.genericComposition,
                    dosage = added.dosage,
                    form = added.form,
                    times = added.times,
                    intervalDays = added.intervalDays,
                    mealTiming = added.mealTiming,
                    bodyAreaOrRoute = added.bodyAreaOrRoute,
                    frequencyLabel = added.frequencyLabel,
                    totalQuantity = added.totalQuantity,
                    durationDays = added.durationDays,
                    instructions = added.instructions,
                    isAsNeeded = added.isAsNeeded,
                    verificationStatus = VerificationStatus.MANUAL
                )
                onUpdateDraft(targetDraft.copy(medications = targetDraft.medications + newItem))
                addingNewDraftMed = false
            }
        )
    }

    if (timePickerTargetId != null && targetDraft != null) {
        RxTimePickerDialog(
            initialTime = ReminderTime(20, 0),
            onDismiss = { timePickerTargetId = null },
            onConfirm = { picked ->
                val updatedList = targetDraft.medications.map {
                    if (it.tempId == timePickerTargetId) {
                        it.copy(
                            times = (it.times + picked).distinct().sorted(),
                            isAsNeeded = false
                        )
                    } else it
                }
                onUpdateDraft(targetDraft.copy(medications = updatedList))
                timePickerTargetId = null
            }
        )
    }
}

@Composable
private fun TwoStepRow(
    stepNumber: String,
    title: String,
    description: String
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = CircleShape,
            modifier = Modifier.size(24.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = stepNumber,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ErrorBanner(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(14.dp)
        ) {
            Icon(
                Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

@Composable
private fun StripVerificationCard(
    pendingStripFrontPaths: List<String>,
    pendingStripBackPaths: List<String>,
    unverifiedCount: Int,
    onCaptureStripFront: () -> Unit,
    onPickStripFront: () -> Unit,
    onCaptureStripBack: () -> Unit,
    onPickStripBack: () -> Unit,
    onRemoveStripPhoto: (Boolean, String) -> Unit,
    onRunStripVerification: () -> Unit
) {
    val hasAnyStripPhoto = pendingStripFrontPaths.isNotEmpty() || pendingStripBackPaths.isNotEmpty()

    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.Outlined.PhotoCamera,
                        contentDescription = null,
                        modifier = Modifier.padding(9.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Step 2: Verify with Medicine Strips (Front & Back)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (unverifiedCount > 0) {
                        Text(
                            text = "$unverifiedCount item${if (unverifiedCount == 1) "" else "s"} pending verification",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Text(
                text = "Lay your medicine strips/bottles on a table — snap 1 photo of the front and 1 photo of the back (even cut strips work!). No pharmacy bill needed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Front buttons
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                FilledTonalButton(
                    onClick = onCaptureStripFront,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Camera Front", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
                OutlinedButton(
                    onClick = onPickStripFront,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Gallery Front", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }

            if (pendingStripFrontPaths.isNotEmpty()) {
                StripThumbnailRow(
                    label = "Front (${pendingStripFrontPaths.size})",
                    paths = pendingStripFrontPaths,
                    onRemove = { path -> onRemoveStripPhoto(true, path) }
                )
            }

            // Back buttons
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                FilledTonalButton(
                    onClick = onCaptureStripBack,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Camera Back", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
                OutlinedButton(
                    onClick = onPickStripBack,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Gallery Back", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }

            if (pendingStripBackPaths.isNotEmpty()) {
                StripThumbnailRow(
                    label = "Back (${pendingStripBackPaths.size})",
                    paths = pendingStripBackPaths,
                    onRemove = { path -> onRemoveStripPhoto(false, path) }
                )
            }

            Button(
                enabled = hasAnyStripPhoto,
                onClick = onRunStripVerification,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Match & Verify Strips",
                    style = MaterialTheme.typography.titleSmall
                )
            }
        }
    }
}

@Composable
private fun StripThumbnailRow(
    label: String,
    paths: List<String>,
    onRemove: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(paths, key = { it }) { path ->
                val thumb = rememberThumbnailBitmap(path, maxDimPx = 192)
                Box(modifier = Modifier.size(70.dp)) {
                    if (thumb != null) {
                        Image(
                            bitmap = thumb,
                            contentDescription = "$label strip photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(14.dp))
                        )
                    } else {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Outlined.Image,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Surface(
                        onClick = { onRemove(path) },
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        shape = CircleShape,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(22.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = "Remove strip photo",
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UploadSourceTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
            contentColor = if (highlighted) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurface
            }
        ),
        modifier = modifier
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(18.dp)
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (highlighted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DraftMedicationCard(
    med: DraftMedication,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onAddTime: () -> Unit,
    onRemoveTime: (ReminderTime) -> Unit,
    onShareForPharmacistCheck: () -> Unit
) {
    val stripThumb = rememberThumbnailBitmap(med.stripImagePath, maxDimPx = 160)
    val intervalBadge = when (med.intervalDays.coerceIn(1, 30)) {
        1 -> null
        2 -> "Alternate days"
        7 -> "Weekly"
        else -> "Every ${med.intervalDays} days"
    }
    val hasBrandDiff = med.dispensedBrandName.isNotBlank() &&
        med.prescribedName.isNotBlank() &&
        !med.dispensedBrandName.equals(med.prescribedName, ignoreCase = true)

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(14.dp)
        ) {
            // Top verification badge + edit/delete actions
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                VerificationBadge(status = med.verificationStatus)
                Row {
                    IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.Edit, contentDescription = "Edit medication", modifier = Modifier.size(20.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remove medication", modifier = Modifier.size(20.dp))
                    }
                }
            }

            // Strip thumbnail or Form icon + Brand name & Generic salt
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (stripThumb != null) {
                    Image(
                        bitmap = stripThumb,
                        contentDescription = "${med.name} strip thumbnail",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    )
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            medicationFormIcon(med.form),
                            contentDescription = null,
                            modifier = Modifier.padding(11.dp)
                        )
                    }
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = med.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (med.genericComposition.isNotBlank()) {
                        Text(
                            text = med.genericComposition,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    val subtitle = buildList {
                        if (med.dosage.isNotBlank()) add(med.dosage)
                        add(med.form.label)
                        add(med.frequencyLabel)
                    }.joinToString(" • ")
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Substitute / different dispensed brand callout pill
            if (hasBrandDiff) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Doctor wrote: ${med.prescribedName} • Strip: ${med.dispensedBrandName}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            // Metadata chips: mealTiming, intervalDays, bodyAreaOrRoute, totalQuantity, durationDays
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (med.mealTiming != MealTiming.ANYTIME) {
                    PillTag(text = med.mealTiming.label)
                }
                if (intervalBadge != null) {
                    PillTag(
                        text = intervalBadge,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                if (med.bodyAreaOrRoute.isNotBlank()) {
                    PillTag(
                        text = med.bodyAreaOrRoute,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (med.totalQuantity != null && med.totalQuantity > 0) {
                    PillTag(
                        text = formatTotalQuantity(med.totalQuantity, med.form),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (med.durationDays != null) {
                    PillTag(
                        text = "${med.durationDays} days",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                } else {
                    PillTag(text = "Ongoing")
                }
            }

            if (med.isAsNeeded) {
                Text(
                    text = "As needed (PRN) — saved in your med list without fixed daily alarms.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    med.times.forEach { t ->
                        InputChip(
                            selected = true,
                            onClick = { onRemoveTime(t) },
                            label = { Text(t.formatted12h()) },
                            leadingIcon = {
                                Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            trailingIcon = if (med.times.size > 1) {
                                { Icon(Icons.Outlined.Close, contentDescription = "Remove", modifier = Modifier.size(14.dp)) }
                            } else null
                        )
                    }
                    InputChip(
                        selected = false,
                        onClick = onAddTime,
                        label = { Text("Add time") },
                        leadingIcon = {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    )
                }
            }

            if (med.instructions.isNotBlank()) {
                Text(
                    text = med.instructions,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (med.verificationNote.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = med.verificationNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            if (med.safetyWarnings.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(10.dp)
                    ) {
                        med.safetyWarnings.forEach { warning ->
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.WarningAmber,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(15.dp)
                                )
                                Text(
                                    text = warning,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }

            if (med.confidenceNote.isNotBlank()) {
                Text(
                    text = med.confidenceNote,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            if (med.verificationStatus == VerificationStatus.NEEDS_STRIP_PHOTO ||
                med.verificationStatus == VerificationStatus.MISMATCH_ALERT
            ) {
                FilledTonalButton(
                    onClick = onShareForPharmacistCheck,
                    colors = if (med.verificationStatus == VerificationStatus.MISMATCH_ALERT) {
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        )
                    } else {
                        ButtonDefaults.filledTonalButtonColors()
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Ask Pharmacist / Doctor", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

private fun formatTotalQuantity(qty: Int, form: MedicationForm): String {
    val unit = when (form) {
        MedicationForm.TABLET -> if (qty == 1) "tab" else "tabs"
        MedicationForm.CAPSULE -> if (qty == 1) "cap" else "caps"
        MedicationForm.SYRUP, MedicationForm.LOTION -> if (qty == 1) "bottle" else "bottles"
        MedicationForm.TOPICAL -> if (qty == 1) "tube" else "tubes"
        MedicationForm.SOAP -> if (qty == 1) "bar" else "bars"
        MedicationForm.INJECTION -> if (qty == 1) "vial" else "vials"
        MedicationForm.DROPS -> if (qty == 1) "bottle" else "bottles"
        MedicationForm.INHALER -> if (qty == 1) "inhaler" else "inhalers"
        MedicationForm.OTHER -> if (qty == 1) "unit" else "units"
    }
    return "$qty $unit"
}
