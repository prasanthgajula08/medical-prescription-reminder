package com.rxpulse.app.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rxpulse.app.model.DraftMedication
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.ScanEngineMode
import com.rxpulse.app.ui.components.MedicationEditorDialog
import com.rxpulse.app.ui.components.PillTag
import com.rxpulse.app.ui.components.RxTimePickerDialog
import com.rxpulse.app.ui.components.medicationFormIcon
import java.io.File
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScanScreen(
    isScanning: Boolean,
    scanError: String?,
    draft: ParsedPrescriptionDraft?,
    hasGeminiKey: Boolean,
    scanEngineMode: ScanEngineMode,
    onTakePhoto: () -> Unit,
    onPickImage: () -> Unit,
    onPickPdf: () -> Unit,
    onParseRawText: (String) -> Unit,
    onLoadSample: () -> Unit,
    onUpdateDraft: (ParsedPrescriptionDraft) -> Unit,
    onClearDraft: () -> Unit,
    onConfirmSaveDraft: (ParsedPrescriptionDraft) -> Unit,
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
                        text = "Reading prescription...",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = if (hasGeminiKey && scanEngineMode == ScanEngineMode.AUTO_AI_PREFERRED) {
                            "Analyzing handwriting, dosages, and daily schedules with Gemini AI Vision"
                        } else {
                            "Extracting text offline with On-Device ML Kit OCR & clinical Rx parser"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        return
    }

    if (draft == null) {
        // Upload / Scan Hub
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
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
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(20.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            PillTag(
                                text = if (hasGeminiKey && scanEngineMode == ScanEngineMode.AUTO_AI_PREFERRED) {
                                    "Gemini AI Vision + Offline OCR"
                                } else {
                                    "On-Device Offline OCR"
                                }
                            )
                        }
                        Text(
                            text = "Upload Medical Prescription",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Take a photo or upload a scanned prescription image/PDF. RxPulse extracts every medication, dosage, meal timing, and schedule to set up your reminders automatically.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!scanError.isNullOrBlank()) {
                item(key = "error") {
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
                                text = scanError,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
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
                                text = "Run a realistic 5-drug prescription through the parser right now.",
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
                            text = "• Keep the prescription flat in bright light when photographing.\n• Understands 1-0-1, 1-1-1, OD, BD/BID, TDS/TID, QID, HS, Q8H, PRN, before/after food, and course durations.\n• For handwritten doctor prescriptions, add an optional Gemini API key in Settings for AI Vision.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    } else {
        // Review & Confirm Extracted Prescription
        val previewBitmap = remember(draft.imagePath) {
            draft.imagePath?.let { path ->
                val f = File(path)
                if (f.exists()) runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() else null
            }
        }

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
                                    text = "Review Extracted Prescription",
                                    style = MaterialTheme.typography.titleLarge
                                )
                            }
                            TextButton(onClick = onClearDraft) {
                                Text("Scan another")
                            }
                        }

                        if (previewBitmap != null) {
                            Image(
                                bitmap = previewBitmap.asImageBitmap(),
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
                    }
                )
            }

            item(key = "confirm_cta") {
                Button(
                    enabled = draft.medications.isNotEmpty(),
                    onClick = { onConfirmSaveDraft(draft) },
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                ) {
                    Icon(Icons.Outlined.Check, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Save & Create Reminders (${draft.medications.size})",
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
                dosage = current.dosage,
                form = current.form,
                times = current.times,
                mealTiming = current.mealTiming,
                frequencyLabel = current.frequencyLabel,
                durationDays = current.durationDays,
                startDateEpochDay = LocalDate.now().toEpochDay(),
                instructions = current.instructions,
                isAsNeeded = current.isAsNeeded
            ),
            onDismiss = { editingDraftMed = null },
            onSave = { edited ->
                val updatedList = targetDraft.medications.map {
                    if (it.tempId == current.tempId) {
                        it.copy(
                            name = edited.name,
                            dosage = edited.dosage,
                            form = edited.form,
                            times = edited.times,
                            mealTiming = edited.mealTiming,
                            frequencyLabel = edited.frequencyLabel,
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
                    dosage = added.dosage,
                    form = added.form,
                    times = added.times,
                    mealTiming = added.mealTiming,
                    frequencyLabel = added.frequencyLabel,
                    durationDays = added.durationDays,
                    instructions = added.instructions,
                    isAsNeeded = added.isAsNeeded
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
    onRemoveTime: (ReminderTime) -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(
                        medicationFormIcon(med.form),
                        contentDescription = null,
                        modifier = Modifier.padding(9.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = med.name, style = MaterialTheme.typography.titleMedium)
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
                IconButton(onClick = onEdit) {
                    Icon(Icons.Outlined.Edit, contentDescription = "Edit medication")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remove medication")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (med.mealTiming != MealTiming.ANYTIME) {
                    PillTag(text = med.mealTiming.label)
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
            if (med.confidenceNote.isNotBlank()) {
                Text(
                    text = med.confidenceNote,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
        }
    }
}
