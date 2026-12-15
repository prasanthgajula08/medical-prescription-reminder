package com.rxpulse.app.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.PrescriptionRecord
import com.rxpulse.app.ui.components.PillTag
import com.rxpulse.app.ui.components.medicationFormIcon
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrescriptionsScreen(
    medications: List<Medication>,
    prescriptions: List<PrescriptionRecord>,
    onToggleMedicationActive: (String) -> Unit,
    onEditMedication: (Medication) -> Unit,
    onDeleteMedication: (String) -> Unit,
    onDeletePrescription: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedSection by remember { mutableIntStateOf(0) }
    var inspectingPrescription by remember { mutableStateOf<PrescriptionRecord?>(null) }
    var deletingPrescription by remember { mutableStateOf<PrescriptionRecord?>(null) }
    val todayEpochDay = LocalDate.now().toEpochDay()

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(key = "section_toggle") {
            val sections = listOf("Medications (${medications.size})", "Prescriptions (${prescriptions.size})")
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                sections.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = selectedSection == idx,
                        onClick = { selectedSection = idx },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = sections.size)
                    ) {
                        Text(label)
                    }
                }
            }
        }

        if (selectedSection == 0) {
            if (medications.isEmpty()) {
                item(key = "empty_meds") {
                    EmptyVaultCard(
                        title = "No medications added yet",
                        subtitle = "Scan a prescription from the Scan tab or tap the + button to add a medication manually."
                    )
                }
            } else {
                items(medications, key = { it.id }) { med ->
                    MedicationVaultCard(
                        med = med,
                        todayEpochDay = todayEpochDay,
                        onToggleActive = { onToggleMedicationActive(med.id) },
                        onEdit = { onEditMedication(med) },
                        onDelete = { onDeleteMedication(med.id) }
                    )
                }
            }
        } else {
            if (prescriptions.isEmpty()) {
                item(key = "empty_rx") {
                    EmptyVaultCard(
                        title = "No scanned prescriptions yet",
                        subtitle = "Uploaded prescription images and PDFs are archived securely on-device here so you can inspect them anytime."
                    )
                }
            } else {
                items(prescriptions, key = { it.id }) { rx ->
                    val linkedCount = medications.count { it.prescriptionId == rx.id }
                    PrescriptionArchiveCard(
                        record = rx,
                        linkedMedCount = linkedCount,
                        onInspect = { inspectingPrescription = rx },
                        onDelete = { deletingPrescription = rx }
                    )
                }
            }
        }
    }

    if (inspectingPrescription != null) {
        val rx = inspectingPrescription!!
        val bitmap = remember(rx.imagePath) {
            rx.imagePath?.let { path ->
                val f = File(path)
                if (f.exists()) runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() else null
            }
        }
        val linkedMeds = medications.filter { it.prescriptionId == rx.id }
        AlertDialog(
            onDismissRequest = { inspectingPrescription = null },
            title = { Text(rx.title, style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "Prescription scan",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp)
                                .clip(RoundedCornerShape(16.dp))
                        )
                    }
                    if (rx.doctorName.isNotBlank()) {
                        Text("Doctor: ${rx.doctorName}", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (rx.clinicName.isNotBlank()) {
                        Text("Clinic: ${rx.clinicName}", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (rx.prescribedDateText.isNotBlank()) {
                        Text("Date: ${rx.prescribedDateText}", style = MaterialTheme.typography.bodyMedium)
                    }
                    PillTag(text = "Processed with ${rx.engineUsed}")
                    if (linkedMeds.isNotEmpty()) {
                        Text("Medications:", style = MaterialTheme.typography.titleSmall)
                        linkedMeds.forEach { m ->
                            Text(
                                text = "• ${m.name} ${m.dosage} (${m.frequencyLabel})",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    if (rx.rawExtractedText.isNotBlank()) {
                        Text("Extracted text:", style = MaterialTheme.typography.titleSmall)
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = rx.rawExtractedText,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { inspectingPrescription = null }) { Text("Close") }
            }
        )
    }

    if (deletingPrescription != null) {
        val rx = deletingPrescription!!
        AlertDialog(
            onDismissRequest = { deletingPrescription = null },
            title = { Text("Delete prescription?") },
            text = { Text("Remove \"${rx.title}\" from your archive. Do you also want to delete its linked medication reminders?") },
            confirmButton = {
                TextButton(onClick = {
                    onDeletePrescription(rx.id, true)
                    deletingPrescription = null
                }) { Text("Delete Rx & Meds") }
            },
            dismissButton = {
                TextButton(onClick = {
                    onDeletePrescription(rx.id, false)
                    deletingPrescription = null
                }) { Text("Keep Meds") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MedicationVaultCard(
    med: Medication,
    todayEpochDay: Long,
    onToggleActive: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val remaining = med.remainingDays(todayEpochDay)
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (med.isActive) {
                MaterialTheme.colorScheme.surfaceContainerLow
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f)
            }
        ),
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
                    color = if (med.isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (med.isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        medicationFormIcon(med.form),
                        contentDescription = null,
                        modifier = Modifier.padding(10.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = med.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = listOfNotNull(
                            med.dosage.takeIf { it.isNotBlank() },
                            med.form.label,
                            med.frequencyLabel
                        ).joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = med.isActive,
                    onCheckedChange = { onToggleActive() }
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (med.isAsNeeded) {
                    PillTag(text = "As needed (PRN)")
                } else {
                    med.times.sorted().forEach { time ->
                        PillTag(
                            text = time.formatted12h(),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
                if (med.mealTiming != MealTiming.ANYTIME) {
                    PillTag(text = med.mealTiming.label)
                }
                if (remaining != null) {
                    PillTag(
                        text = if (remaining == 0) "Course finished" else "$remaining day${if (remaining == 1) "" else "s"} left",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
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

            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth()
            ) {
                TextButton(onClick = onEdit) {
                    Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Edit")
                }
                TextButton(onClick = onDelete) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Delete")
                }
            }
        }
    }
}

@Composable
private fun PrescriptionArchiveCard(
    record: PrescriptionRecord,
    linkedMedCount: Int,
    onInspect: () -> Unit,
    onDelete: () -> Unit
) {
    val thumb = remember(record.imagePath) {
        record.imagePath?.let { path ->
            val f = File(path)
            if (f.exists()) runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() else null
        }
    }
    val savedDate = remember(record.createdAtEpochMs) {
        Instant.ofEpochMilli(record.createdAtEpochMs)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault()))
    }

    Card(
        onClick = onInspect,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = "Prescription thumbnail",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(60.dp)
                        .clip(RoundedCornerShape(14.dp))
                )
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.size(60.dp)
                ) {
                    Icon(
                        Icons.Outlined.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(text = record.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "$linkedMedCount medication${if (linkedMedCount == 1) "" else "s"} • Saved $savedDate",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                PillTag(text = record.engineUsed)
            }

            IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete prescription")
            }
        }
    }
}

@Composable
private fun EmptyVaultCard(title: String, subtitle: String) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(20.dp)
        ) {
            Icon(
                Icons.Outlined.Schedule,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
