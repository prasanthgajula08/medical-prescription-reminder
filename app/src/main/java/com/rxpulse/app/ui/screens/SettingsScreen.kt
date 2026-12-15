package com.rxpulse.app.ui.screens

import android.os.Build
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.rxpulse.app.scanner.GeminiVisionExtractor
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.rxpulse.app.BuildConfig
import com.rxpulse.app.model.AppSettings
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.ScanEngineMode
import com.rxpulse.app.model.ThemeMode
import com.rxpulse.app.ui.components.RxTimePickerDialog
import com.rxpulse.app.update.UpdateStatus

private enum class SlotEditorTarget { MORNING, AFTERNOON, EVENING, BEDTIME }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    hasNotificationPermission: Boolean,
    canScheduleExactAlarms: Boolean,
    updateStatus: UpdateStatus,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestExactAlarmPermission: () -> Unit,
    onSendTestReminder: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onInstallUpdate: () -> Unit,
    modifier: Modifier = Modifier
) {
    var repoText by remember(settings.updateRepoSlug) { mutableStateOf(settings.updateRepoSlug) }
    var apiKeyText by remember(settings.geminiApiKey) { mutableStateOf(settings.geminiApiKey) }
    var modelText by remember(settings.geminiModel) { mutableStateOf(settings.geminiModel) }
    var revealApiKey by remember { mutableStateOf(false) }
    var editingSlot by remember { mutableStateOf<SlotEditorTarget?>(null) }
    var isTestingApi by remember { mutableStateOf(false) }
    var apiTestMessage by remember { mutableStateOf<String?>(null) }
    var apiTestSuccess by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val geminiTester = remember { GeminiVisionExtractor() }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        // 1. Material You Appearance
        item(key = "appearance") {
            SettingsSectionCard(title = "Material You Appearance") {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SettingsSwitchRow(
                        title = "Dynamic wallpaper colors",
                        subtitle = "Adapt RxPulse accents and surfaces to your Pixel Material You palette",
                        checked = settings.useDynamicColor,
                        onCheckedChange = { enabled ->
                            onUpdateSettings { it.copy(useDynamicColor = enabled) }
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = "Theme mode", style = MaterialTheme.typography.titleSmall)
                    val modes = listOf(
                        ThemeMode.SYSTEM to "System",
                        ThemeMode.LIGHT to "Light",
                        ThemeMode.DARK to "Dark"
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        modes.forEachIndexed { index, (mode, label) ->
                            SegmentedButton(
                                selected = settings.themeMode == mode,
                                onClick = { onUpdateSettings { it.copy(themeMode = mode) } },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size)
                            ) {
                                Text(label)
                            }
                        }
                    }
                }
            }
        }

        // 2. Default Dose Schedule Time Slots
        item(key = "time_slots") {
            SettingsSectionCard(title = "Default Dose Schedule Slots") {
                Text(
                    text = "Used automatically when prescriptions specify 1-0-1, 1-1-1, OD, BD, TDS, or HS (bedtime).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SlotTimeRow("Morning (1-0-0 / OD)", settings.timeSlots.morning()) {
                    editingSlot = SlotEditorTarget.MORNING
                }
                SlotTimeRow("Afternoon (0-1-0)", settings.timeSlots.afternoon()) {
                    editingSlot = SlotEditorTarget.AFTERNOON
                }
                SlotTimeRow("Evening / Dinner (0-0-1)", settings.timeSlots.evening()) {
                    editingSlot = SlotEditorTarget.EVENING
                }
                SlotTimeRow("Bedtime (HS / QHS)", settings.timeSlots.bedtime()) {
                    editingSlot = SlotEditorTarget.BEDTIME
                }
            }
        }

        // 3. Prescription Reader Engine (Offline ML Kit + Optional Gemini AI Vision)
        item(key = "scanner_engine") {
            SettingsSectionCard(title = "Prescription Reader Engine") {
                val modes = listOf(
                    ScanEngineMode.AUTO_AI_PREFERRED to "AI + Offline",
                    ScanEngineMode.ON_DEVICE_ONLY to "Offline Only"
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { index, (mode, label) ->
                        SegmentedButton(
                            selected = settings.scanEngineMode == mode,
                            onClick = { onUpdateSettings { it.copy(scanEngineMode = mode) } },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size)
                        ) {
                            Text(label)
                        }
                    }
                }

                Text(
                    text = "Works offline out of the box with on-device ML Kit OCR. Add an optional Gemini API key below to also decode handwritten doctor prescriptions with AI Vision.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = apiKeyText,
                    onValueChange = {
                        apiKeyText = it
                        onUpdateSettings { s -> s.copy(geminiApiKey = it.trim()) }
                    },
                    label = { Text("Gemini API key (optional)") },
                    placeholder = { Text("AIza... (stored locally on device)") },
                    singleLine = true,
                    visualTransformation = if (revealApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { revealApiKey = !revealApiKey }) {
                            Icon(
                                if (revealApiKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = "Toggle API key visibility"
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = modelText,
                    onValueChange = {
                        modelText = it
                        onUpdateSettings { s -> s.copy(geminiModel = it.trim().ifBlank { GeminiVisionExtractor.DEFAULT_MODEL }) }
                    },
                    label = { Text("Gemini vision model") },
                    supportingText = { Text("Auto-falls back to an active model if a model ID returns 404") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.5-flash-lite").forEach { preset ->
                        FilterChip(
                            selected = modelText.trim() == preset,
                            onClick = {
                                modelText = preset
                                onUpdateSettings { s -> s.copy(geminiModel = preset) }
                            },
                            label = { Text(preset) }
                        )
                    }
                }

                FilledTonalButton(
                    enabled = apiKeyText.isNotBlank() && !isTestingApi,
                    onClick = {
                        isTestingApi = true
                        apiTestMessage = null
                        scope.launch {
                            val res = geminiTester.testConnection(apiKeyText, modelText)
                            isTestingApi = false
                            res.onSuccess { workingModel ->
                                apiTestSuccess = true
                                apiTestMessage = "Connected ✓ Using $workingModel"
                                modelText = workingModel
                                onUpdateSettings { s -> s.copy(geminiModel = workingModel) }
                            }.onFailure { err ->
                                apiTestSuccess = false
                                apiTestMessage = err.message ?: "Connection failed"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isTestingApi) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Testing Gemini API...")
                    } else {
                        Text("Test API Key & Auto-Select Model")
                    }
                }

                if (!apiTestMessage.isNullOrBlank()) {
                    Text(
                        text = apiTestMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (apiTestSuccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // 4. Reminders & Permissions
        item(key = "reminders") {
            SettingsSectionCard(title = "Reminders & Permissions") {
                if (!hasNotificationPermission) {
                    FilledTonalButton(
                        onClick = onRequestNotificationPermission,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Allow Medication Notifications")
                    }
                } else {
                    Text(
                        text = "Notifications: Allowed ✓",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (!canScheduleExactAlarms) {
                    OutlinedButton(
                        onClick = onRequestExactAlarmPermission,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.Alarm, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Enable Exact Alarm Timing")
                    }
                } else {
                    Text(
                        text = "Exact Alarms: Enabled ✓",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = "Snooze duration", style = MaterialTheme.typography.titleSmall)
                    val snoozeOptions = listOf(10, 15, 30)
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        snoozeOptions.forEachIndexed { idx, mins ->
                            SegmentedButton(
                                selected = settings.snoozeMinutes == mins,
                                onClick = { onUpdateSettings { it.copy(snoozeMinutes = mins) } },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = snoozeOptions.size)
                            ) {
                                Text("${mins}m")
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onSendTestReminder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Send Test Reminder Notification")
                }
            }
        }

        // 5. Seamless App Updates (GitHub Releases — matching your other Antigravity Android apps)
        item(key = "updates") {
            SettingsSectionCard(title = "App Updates (GitHub Releases)") {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Text(
                            text = "Installed version",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Icon(
                        Icons.Outlined.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                SettingsSwitchRow(
                    title = "Auto-check for updates on open",
                    subtitle = "Automatically check GitHub Releases for newer APKs",
                    checked = settings.autoCheckUpdates,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(autoCheckUpdates = enabled) }
                    }
                )

                OutlinedTextField(
                    value = repoText,
                    onValueChange = {
                        repoText = it
                        onUpdateSettings { s -> s.copy(updateRepoSlug = it.trim()) }
                    },
                    label = { Text("GitHub repository (owner/repo)") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                when (updateStatus) {
                    is UpdateStatus.Idle -> {
                        FilledTonalButton(
                            onClick = onCheckForUpdates,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Check for updates")
                        }
                    }

                    is UpdateStatus.Checking -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Checking GitHub Releases...")
                        }
                    }

                    is UpdateStatus.UpToDate -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "You are on the latest release (v${BuildConfig.VERSION_NAME}).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            OutlinedButton(
                                onClick = onCheckForUpdates,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Check again")
                            }
                        }
                    }

                    is UpdateStatus.Available -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Update available: ${updateStatus.info.tagName}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (updateStatus.info.releaseNotes.isNotBlank()) {
                                Text(
                                    text = updateStatus.info.releaseNotes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(
                                onClick = onInstallUpdate,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    Icons.Outlined.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Download & Install ${updateStatus.info.tagName}")
                            }
                        }
                    }

                    is UpdateStatus.Downloading -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Downloading ${updateStatus.info.tagName}... ${updateStatus.progressPercent}%",
                                style = MaterialTheme.typography.labelLarge
                            )
                            LinearProgressIndicator(
                                progress = { updateStatus.progressPercent / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    is UpdateStatus.Error -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = updateStatus.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            OutlinedButton(
                                onClick = onCheckForUpdates,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Retry check")
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }

    if (editingSlot != null) {
        val currentTarget = editingSlot!!
        val initial = when (currentTarget) {
            SlotEditorTarget.MORNING -> settings.timeSlots.morning()
            SlotEditorTarget.AFTERNOON -> settings.timeSlots.afternoon()
            SlotEditorTarget.EVENING -> settings.timeSlots.evening()
            SlotEditorTarget.BEDTIME -> settings.timeSlots.bedtime()
        }
        RxTimePickerDialog(
            initialTime = initial,
            title = "Set ${currentTarget.name.lowercase().replaceFirstChar { it.uppercase() }} time",
            onDismiss = { editingSlot = null },
            onConfirm = { picked ->
                onUpdateSettings { s ->
                    val nextSlots = when (currentTarget) {
                        SlotEditorTarget.MORNING -> s.timeSlots.copy(morningHour = picked.hour, morningMinute = picked.minute)
                        SlotEditorTarget.AFTERNOON -> s.timeSlots.copy(afternoonHour = picked.hour, afternoonMinute = picked.minute)
                        SlotEditorTarget.EVENING -> s.timeSlots.copy(eveningHour = picked.hour, eveningMinute = picked.minute)
                        SlotEditorTarget.BEDTIME -> s.timeSlots.copy(bedtimeHour = picked.hour, bedtimeMinute = picked.minute)
                    }
                    s.copy(timeSlots = nextSlots)
                }
                editingSlot = null
            }
        )
    }
}

@Composable
private fun SlotTimeRow(
    label: String,
    time: ReminderTime,
    onEdit: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton(onClick = onEdit) {
            Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(time.formatted12h())
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
