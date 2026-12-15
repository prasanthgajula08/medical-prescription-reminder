package com.rxpulse.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.WbTwilight
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.rxpulse.app.model.AdherenceSummary
import com.rxpulse.app.model.DayPeriod
import com.rxpulse.app.model.DoseStatus
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.ScheduledDoseItem
import com.rxpulse.app.ui.components.AdherenceRing
import com.rxpulse.app.ui.components.PillTag
import com.rxpulse.app.ui.components.medicationFormIcon
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun TodayScreen(
    schedule: List<ScheduledDoseItem>,
    summary: AdherenceSummary,
    hasNotificationPermission: Boolean,
    canScheduleExactAlarms: Boolean,
    onSetDoseStatus: (ScheduledDoseItem, DoseStatus) -> Unit,
    onOpenScanner: () -> Unit,
    onTrySamplePrescription: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestExactAlarmPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val todayLabel = LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.getDefault()))
    val grouped = DayPeriod.entries.mapNotNull { period ->
        val matching = schedule.filter { it.time.periodBucket() == period }
        if (matching.isEmpty()) null else period to matching
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        // Permission banner if notifications or exact alarms are missing
        if (!hasNotificationPermission || !canScheduleExactAlarms) {
            item(key = "perm_banner") {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Outlined.NotificationsOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Enable reliable dose alerts",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = "Allow notifications & exact alarms so RxPulse never misses a dose.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!hasNotificationPermission) {
                                Button(onClick = onRequestNotificationPermission) {
                                    Text("Allow Notifications")
                                }
                            }
                            if (!canScheduleExactAlarms) {
                                OutlinedButton(onClick = onRequestExactAlarmPermission) {
                                    Text("Exact Alarms")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Hero Adherence Card
        item(key = "hero") {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp)
                ) {
                    AdherenceRing(
                        progress = if (summary.totalToday == 0) 0f else summary.takenToday.toFloat() / summary.totalToday,
                        centerTitle = if (summary.totalToday == 0) "0" else "${summary.takenToday}/${summary.totalToday}",
                        centerSubtitle = if (summary.totalToday == 0) "doses" else "${summary.adherencePercent}%"
                    )

                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = todayLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = when {
                                summary.totalToday == 0 -> "Ready for your first Rx"
                                summary.pendingToday == 0 && summary.takenToday == summary.totalToday -> "All doses completed!"
                                summary.pendingToday == 0 -> "Schedule wrapped up"
                                else -> "${summary.pendingToday} dose${if (summary.pendingToday == 1) "" else "s"} left today"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )

                        val next = summary.nextDue
                        if (next != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.85f),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.Alarm,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Next: ${next.medication.name} at ${next.time.formatted12h()}",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1
                                    )
                                }
                            }
                        } else if (summary.totalToday > 0) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Great job staying on track today",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // Empty state CTA when no medications exist yet
        if (schedule.isEmpty()) {
            item(key = "empty") {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(20.dp)
                    ) {
                        Text(
                            text = "Upload a prescription to auto-create reminders",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Snap a photo, pick a gallery image, or upload a PDF prescription. RxPulse reads drug names, dosages, 1-0-1 / BD / TDS / HS schedules, meal timings, and course lengths automatically.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = onOpenScanner,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.DocumentScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Scan Rx")
                            }
                            FilledTonalButton(
                                onClick = onTrySamplePrescription,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.Science, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Try Sample")
                            }
                        }
                    }
                }
            }
        }

        // Grouped timeline by time-of-day
        grouped.forEach { (period, itemsInPeriod) ->
            item(key = "header_${period.name}") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 6.dp, start = 4.dp)
                ) {
                    val periodIcon = when (period) {
                        DayPeriod.MORNING -> Icons.Outlined.WbSunny
                        DayPeriod.AFTERNOON -> Icons.Outlined.WbSunny
                        DayPeriod.EVENING -> Icons.Outlined.WbTwilight
                        DayPeriod.BEDTIME -> Icons.Outlined.NightsStay
                    }
                    Icon(
                        periodIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = period.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            items(itemsInPeriod, key = { it.doseKey }) { item ->
                DoseTimelineCard(
                    item = item,
                    onMarkTaken = { onSetDoseStatus(item, DoseStatus.TAKEN) },
                    onMarkSkipped = { onSetDoseStatus(item, DoseStatus.SKIPPED) },
                    onUndo = { onSetDoseStatus(item, DoseStatus.PENDING) }
                )
            }
        }
    }
}

@Composable
private fun DoseTimelineCard(
    item: ScheduledDoseItem,
    onMarkTaken: () -> Unit,
    onMarkSkipped: () -> Unit,
    onUndo: () -> Unit
) {
    val isDone = item.status == DoseStatus.TAKEN
    val isSkipped = item.status == DoseStatus.SKIPPED

    val containerColor = when (item.status) {
        DoseStatus.TAKEN -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        DoseStatus.SKIPPED -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Surface(
                color = if (isDone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                contentColor = if (isDone) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.size(46.dp)
            ) {
                Icon(
                    imageVector = if (isDone) Icons.Outlined.Check else medicationFormIcon(item.medication.form),
                    contentDescription = null,
                    modifier = Modifier.padding(11.dp)
                )
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = item.time.formatted12h(),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (item.medication.mealTiming != MealTiming.ANYTIME) {
                        PillTag(text = item.medication.mealTiming.label)
                    }
                }

                Text(
                    text = item.medication.name,
                    style = MaterialTheme.typography.titleMedium,
                    textDecoration = if (isDone || isSkipped) TextDecoration.LineThrough else TextDecoration.None
                )

                val metaLine = buildList {
                    if (item.medication.dosage.isNotBlank()) add(item.medication.dosage)
                    add(item.medication.form.label)
                    if (item.status == DoseStatus.TAKEN) add("Taken")
                    if (item.status == DoseStatus.SKIPPED) add("Skipped")
                    if (item.status == DoseStatus.SNOOZED) add("Snoozed")
                }.joinToString(" • ")

                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (isDone || isSkipped) {
                FilledTonalIconButton(onClick = onUndo) {
                    Icon(Icons.Outlined.Replay, contentDescription = "Undo")
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalIconButton(
                        onClick = onMarkSkipped,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = "Skip dose")
                    }
                    FilledTonalIconButton(
                        onClick = onMarkTaken,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(Icons.Outlined.Check, contentDescription = "Mark taken")
                    }
                }
            }
        }
    }
}
