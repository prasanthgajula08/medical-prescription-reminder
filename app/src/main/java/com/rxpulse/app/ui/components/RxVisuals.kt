package com.rxpulse.app.ui.components

import android.graphics.BitmapFactory
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CleanHands
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.LocalDrink
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.Vaccines
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.VerificationStatus
import com.rxpulse.app.ui.theme.DueAmberDark
import com.rxpulse.app.ui.theme.DueAmberLight
import com.rxpulse.app.ui.theme.TakenGreenDark
import com.rxpulse.app.ui.theme.TakenGreenLight
import java.io.File
import java.time.LocalDate

@Composable
fun AdherenceRing(
    progress: Float,
    centerTitle: String,
    centerSubtitle: String,
    size: Dp = 112.dp,
    strokeWidth: Dp = 11.dp,
    modifier: Modifier = Modifier
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing),
        label = "adherence_ring"
    )
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val activeColor = MaterialTheme.colorScheme.primary
    val accentDotColor = MaterialTheme.colorScheme.tertiary

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(size)
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val strokePx = strokeWidth.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)

            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )
            if (animatedProgress > 0.01f) {
                drawArc(
                    color = activeColor,
                    startAngle = -90f,
                    sweepAngle = 360f * animatedProgress,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            } else {
                drawArc(
                    color = accentDotColor.copy(alpha = 0.45f),
                    startAngle = -90f,
                    sweepAngle = 8f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = centerTitle,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = centerSubtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

fun medicationFormIcon(form: MedicationForm): ImageVector = when (form) {
    MedicationForm.TABLET -> Icons.Outlined.Medication
    MedicationForm.CAPSULE -> Icons.Outlined.Medication
    MedicationForm.SYRUP -> Icons.Outlined.LocalDrink
    MedicationForm.DROPS -> Icons.Outlined.WaterDrop
    MedicationForm.INJECTION -> Icons.Outlined.Vaccines
    MedicationForm.INHALER -> Icons.Outlined.Air
    MedicationForm.TOPICAL -> Icons.Outlined.Healing
    MedicationForm.SOAP -> Icons.Outlined.CleanHands
    MedicationForm.LOTION -> Icons.Outlined.Spa
    MedicationForm.OTHER -> Icons.Outlined.MedicalServices
}

@Composable
fun VerificationBadge(
    status: VerificationStatus,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    val containerColor: Color
    val contentColor: Color
    val icon: ImageVector

    when (status) {
        VerificationStatus.VERIFIED_EXACT -> {
            val green = if (isDark) TakenGreenDark else TakenGreenLight
            containerColor = green.copy(alpha = if (isDark) 0.20f else 0.14f)
            contentColor = green
            icon = Icons.Outlined.Verified
        }
        VerificationStatus.VERIFIED_SUBSTITUTE -> {
            containerColor = MaterialTheme.colorScheme.primaryContainer
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            icon = Icons.Outlined.CheckCircle
        }
        VerificationStatus.NEEDS_STRIP_PHOTO -> {
            val amber = if (isDark) DueAmberDark else DueAmberLight
            containerColor = amber.copy(alpha = if (isDark) 0.22f else 0.14f)
            contentColor = amber
            icon = Icons.Outlined.PhotoCamera
        }
        VerificationStatus.MISMATCH_ALERT -> {
            containerColor = MaterialTheme.colorScheme.errorContainer
            contentColor = MaterialTheme.colorScheme.onErrorContainer
            icon = Icons.Outlined.WarningAmber
        }
        VerificationStatus.MANUAL -> {
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            icon = Icons.Outlined.Edit
        }
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(50),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = status.badgeLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
fun rememberThumbnailBitmap(
    path: String?,
    maxDimPx: Int = 256
): ImageBitmap? {
    return remember(path, maxDimPx) {
        if (path.isNullOrBlank()) return@remember null
        val file = File(path)
        if (!file.exists()) return@remember null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) return@runCatching null

            var sampleSize = 1
            while ((width / sampleSize) > maxDimPx * 2 || (height / sampleSize) > maxDimPx * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)?.asImageBitmap()
        }.getOrNull()
    }
}

@Composable
fun PillTag(
    text: String,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    modifier: Modifier = Modifier
) {
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(50),
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RxTimePickerDialog(
    initialTime: ReminderTime,
    title: String = "Select reminder time",
    onDismiss: () -> Unit,
    onConfirm: (ReminderTime) -> Unit
) {
    val state = rememberTimePickerState(
        initialHour = initialTime.hour,
        initialMinute = initialTime.minute,
        is24Hour = false
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                TimePicker(state = state)
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(ReminderTime(state.hour, state.minute)) }) {
                Text("Set Time")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MedicationEditorDialog(
    initialMedication: Medication?,
    defaultTimes: List<ReminderTime> = listOf(ReminderTime(8, 0)),
    onDismiss: () -> Unit,
    onSave: (Medication) -> Unit
) {
    var name by remember { mutableStateOf(initialMedication?.name.orEmpty()) }
    var genericComposition by remember { mutableStateOf(initialMedication?.genericComposition.orEmpty()) }
    var dosage by remember { mutableStateOf(initialMedication?.dosage.orEmpty()) }
    var form by remember { mutableStateOf(initialMedication?.form ?: MedicationForm.TABLET) }
    var mealTiming by remember { mutableStateOf(initialMedication?.mealTiming ?: MealTiming.AFTER_FOOD) }
    var intervalDays by remember { mutableIntStateOf(initialMedication?.safeIntervalDays ?: 1) }
    var bodyAreaOrRoute by remember { mutableStateOf(initialMedication?.bodyAreaOrRoute.orEmpty()) }
    var totalQuantityText by remember { mutableStateOf(initialMedication?.totalQuantity?.toString().orEmpty()) }
    var times by remember { mutableStateOf(initialMedication?.times?.sorted() ?: defaultTimes) }
    var durationText by remember { mutableStateOf(initialMedication?.durationDays?.toString().orEmpty()) }
    var instructions by remember { mutableStateOf(initialMedication?.instructions.orEmpty()) }
    var isAsNeeded by remember { mutableStateOf(initialMedication?.isAsNeeded ?: false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val intervalOptions = listOf(
        1 to "Daily",
        2 to "Alternate days",
        3 to "Every 3 days",
        7 to "Weekly"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (initialMedication == null) "Add Medication" else "Edit Medication",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Medication name *") },
                    placeholder = { Text("e.g. Dolo 650, Augmentin") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = genericComposition,
                    onValueChange = { genericComposition = it },
                    label = { Text("Generic salt / composition") },
                    placeholder = { Text("e.g. Paracetamol 650 mg") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = dosage,
                    onValueChange = { dosage = it },
                    label = { Text("Strength / Dosage") },
                    placeholder = { Text("e.g. 500 mg, 5 ml, 1 tablet") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Form", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    MedicationForm.entries.forEach { item ->
                        FilterChip(
                            selected = form == item,
                            onClick = { form = item },
                            label = { Text(item.label) }
                        )
                    }
                }

                Text("Meal timing", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    MealTiming.entries.forEach { timing ->
                        FilterChip(
                            selected = mealTiming == timing,
                            onClick = { mealTiming = timing },
                            label = { Text(timing.label) }
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("As needed only (PRN / SOS)", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "No fixed daily alarms",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = isAsNeeded, onCheckedChange = { isAsNeeded = it })
                }

                if (!isAsNeeded) {
                    Text("Repeat interval", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        intervalOptions.forEach { (days, label) ->
                            FilterChip(
                                selected = intervalDays == days,
                                onClick = { intervalDays = days },
                                label = { Text(label) }
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Reminder times", style = MaterialTheme.typography.labelLarge)
                        OutlinedButton(onClick = { showTimePicker = true }) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add time")
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        times.forEach { time ->
                            InputChip(
                                selected = true,
                                onClick = {
                                    if (times.size > 1) {
                                        times = times.filterNot { it == time }
                                    }
                                },
                                label = { Text(time.formatted12h()) },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                trailingIcon = if (times.size > 1) {
                                    { Icon(Icons.Outlined.Close, contentDescription = "Remove", modifier = Modifier.size(14.dp)) }
                                } else null
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = bodyAreaOrRoute,
                    onValueChange = { bodyAreaOrRoute = it },
                    label = { Text("Body area / route") },
                    placeholder = { Text("e.g. Oral, Full face, Back") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = totalQuantityText,
                        onValueChange = { totalQuantityText = it.filter(Char::isDigit).take(4) },
                        label = { Text("Total qty") },
                        placeholder = { Text("e.g. 6, 10, 30") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = durationText,
                        onValueChange = { durationText = it.filter(Char::isDigit).take(3) },
                        label = { Text("Days") },
                        placeholder = { Text("e.g. 5, 7") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                }

                OutlinedTextField(
                    value = instructions,
                    onValueChange = { instructions = it },
                    label = { Text("Doctor notes / instructions") },
                    placeholder = { Text("e.g. Drink plenty of water") },
                    maxLines = 3,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && (isAsNeeded || times.isNotEmpty()),
                onClick = {
                    val duration = durationText.toIntOrNull()?.takeIf { it > 0 }
                    val quantity = totalQuantityText.toIntOrNull()?.takeIf { it > 0 }
                    val safeInterval = intervalDays.coerceIn(1, 30)
                    val baseFreq = when {
                        isAsNeeded -> "As needed (PRN)"
                        times.size == 1 -> "Once daily"
                        times.size == 2 -> "Twice daily"
                        else -> "${times.size} times daily"
                    }
                    val freq = if (isAsNeeded || safeInterval == 1) {
                        baseFreq
                    } else {
                        val intervalLabel = when (safeInterval) {
                            2 -> "Alternate days"
                            7 -> "Weekly"
                            else -> "Every $safeInterval days"
                        }
                        if (times.size == 1) intervalLabel else "${times.size}x • $intervalLabel"
                    }
                    val result = (initialMedication ?: Medication(
                        name = name.trim(),
                        startDateEpochDay = LocalDate.now().toEpochDay()
                    )).copy(
                        name = name.trim(),
                        genericComposition = genericComposition.trim(),
                        dosage = dosage.trim(),
                        form = form,
                        mealTiming = mealTiming,
                        intervalDays = safeInterval,
                        bodyAreaOrRoute = bodyAreaOrRoute.trim(),
                        totalQuantity = quantity,
                        times = if (isAsNeeded) emptyList() else times.distinct().sorted(),
                        frequencyLabel = freq,
                        durationDays = duration,
                        instructions = instructions.trim(),
                        isAsNeeded = isAsNeeded
                    )
                    onSave(result)
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )

    if (showTimePicker) {
        RxTimePickerDialog(
            initialTime = ReminderTime(20, 0),
            onDismiss = { showTimePicker = false },
            onConfirm = { picked ->
                times = (times + picked).distinct().sorted()
                showTimePicker = false
            }
        )
    }
}
