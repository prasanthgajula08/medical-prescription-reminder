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
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.WbTwilight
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.rxpulse.app.model.AdherenceSummary
import com.rxpulse.app.model.DayPeriod
import com.rxpulse.app.model.DoseStatus
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.ScheduledDoseItem
import com.rxpulse.app.model.VerificationStatus
import com.rxpulse.app.ui.components.AdherenceRing
import com.rxpulse.app.ui.components.PillTag
import com.rxpulse.app.ui.components.VerificationBadge
import com.rxpulse.app.ui.components.medicationFormIcon
import com.rxpulse.app.ui.components.rememberThumbnailBitmap
import com.rxpulse.app.ui.theme.DueAmberDark
import com.rxpulse.app.ui.theme.DueAmberLight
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
    onOpenVerifyMeds: () -> Unit,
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

        // Pending Strip Verification Banner
        if (summary.unverifiedMedicationCount > 0) {
            item(key = "pending_strip_verification") {
                val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                val amberAccent = if (isDark) DueAmberDark else DueAmberLight
                val bannerContainer = amberAccent.copy(alpha = if (isDark) 0.18f else 0.12f)
                val count = summary.unverifiedMedicationCount

                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = bannerContainer),
                    border = BorderStroke(1.dp, amberAccent.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                color = amberAccent.copy(alpha = 0.2f),
                                contentColor = amberAccent,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.PhotoCamera,
                                    contentDescription = null,
                                    modifier = Modifier.padding(9.dp)
                                )
                            }
                            Column(
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = if (count == 1) {
                                        "1 medication waiting for strip photo verification"
                                    } else {
                                        "$count medications waiting for strip photo verification"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Snap front & back of your medicine strips so RxPulse confirms the exact salt & strength.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        FilledTonalButton(
                            onClick = onOpenVerifyMeds,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(
                                Icons.Outlined.PhotoCamera,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Verify Strips")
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
                            text = "Snap a photo, pick a gallery image, or upload a PDF prescription, then snap your medicine strips to auto-verify exact salts, dosages, meal timings, and course lengths.",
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DoseTimelineCard(
    item: ScheduledDoseItem,
    onMarkTaken: () -> Unit,
    onMarkSkipped: () -> Unit,
    onUndo: () -> Unit
) {
    val isDone = item.status == DoseStatus.TAKEN
    val isSkipped = item.status == DoseStatus.SKIPPED
    val med = item.medication
    val stripThumb = rememberThumbnailBitmap(med.stripImagePath, maxDimPx = 160)
    val intervalBadge = med.intervalBadge()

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
            // 48dp leading visual: actual strip thumbnail (with checkmark overlay when taken) or form icon
            if (stripThumb != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                ) {
                    Image(
                        bitmap = stripThumb,
                        contentDescription = "${med.name} strip photo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (isDone) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.72f))
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = "Taken",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            } else {
                Surface(
                    color = if (isDone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = if (isDone) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (isDone) Icons.Outlined.Check else medicationFormIcon(med.form),
                        contentDescription = null,
                        modifier = Modifier.padding(11.dp)
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = item.time.formatted12h(),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    if (med.verificationStatus != VerificationStatus.MANUAL) {
                        VerificationBadge(status = med.verificationStatus)
                    }
                }

                Text(
                    text = med.name,
                    style = MaterialTheme.typography.titleMedium,
                    textDecoration = if (isDone || isSkipped) TextDecoration.LineThrough else TextDecoration.None
                )

                if (med.genericComposition.isNotBlank()) {
                    Text(
                        text = med.genericComposition,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                val metaLine = buildList {
                    if (med.dosage.isNotBlank()) add(med.dosage)
                    add(med.form.label)
                    if (item.status == DoseStatus.TAKEN) add("Taken")
                    if (item.status == DoseStatus.SKIPPED) add("Skipped")
                    if (item.status == DoseStatus.SNOOZED) add("Snoozed")
                }.joinToString(" • ")

                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val hasChips = med.mealTiming != MealTiming.ANYTIME ||
                    intervalBadge != null ||
                    med.bodyAreaOrRoute.isNotBlank()
                if (hasChips) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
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
                    }
                }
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
