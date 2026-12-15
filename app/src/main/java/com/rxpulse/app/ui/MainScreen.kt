package com.rxpulse.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rxpulse.app.model.AdherenceSummary
import com.rxpulse.app.model.AppSettings
import com.rxpulse.app.model.DoseStatus
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.PrescriptionRecord
import com.rxpulse.app.model.ScheduledDoseItem
import com.rxpulse.app.ui.components.MedicationEditorDialog
import com.rxpulse.app.ui.screens.PrescriptionsScreen
import com.rxpulse.app.ui.screens.ScanScreen
import com.rxpulse.app.ui.screens.SettingsScreen
import com.rxpulse.app.ui.screens.TodayScreen
import com.rxpulse.app.update.UpdateStatus

enum class MainTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    TODAY("Today", Icons.Filled.Today, Icons.Outlined.Today),
    SCAN("Scan Rx", Icons.Filled.DocumentScanner, Icons.Outlined.DocumentScanner),
    MEDS("Meds", Icons.Filled.Medication, Icons.Outlined.Medication),
    SETTINGS("Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    activeTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    snackbarHostState: SnackbarHostState,
    schedule: List<ScheduledDoseItem>,
    summary: AdherenceSummary,
    medications: List<Medication>,
    prescriptions: List<PrescriptionRecord>,
    settings: AppSettings,
    hasNotificationPermission: Boolean,
    canScheduleExactAlarms: Boolean,
    updateStatus: UpdateStatus,
    isScanning: Boolean,
    scanError: String?,
    draft: ParsedPrescriptionDraft?,
    editingMedication: Medication?,
    showAddMedicationDialog: Boolean,
    onSetDoseStatus: (ScheduledDoseItem, DoseStatus) -> Unit,
    onTakePhoto: () -> Unit,
    onPickImage: () -> Unit,
    onPickPdf: () -> Unit,
    onParseRawText: (String) -> Unit,
    onLoadSample: () -> Unit,
    onUpdateDraft: (ParsedPrescriptionDraft) -> Unit,
    onClearDraft: () -> Unit,
    onConfirmSaveDraft: (ParsedPrescriptionDraft) -> Unit,
    onOpenAddMedication: () -> Unit,
    onCloseMedicationDialog: () -> Unit,
    onSaveMedication: (Medication) -> Unit,
    onToggleMedicationActive: (String) -> Unit,
    onEditMedication: (Medication) -> Unit,
    onDeleteMedication: (String) -> Unit,
    onDeletePrescription: (String, Boolean) -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestExactAlarmPermission: () -> Unit,
    onSendTestReminder: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onInstallUpdate: () -> Unit
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when (activeTab) {
                            MainTab.TODAY -> "RxPulse"
                            MainTab.SCAN -> "Scan Prescription"
                            MainTab.MEDS -> "Medications & Rx"
                            MainTab.SETTINGS -> "Settings"
                        },
                        fontWeight = FontWeight.Bold
                    )
                },
                scrollBehavior = scrollBehavior
            )
        },
        floatingActionButton = {
            if (activeTab == MainTab.TODAY) {
                ExtendedFloatingActionButton(
                    onClick = { onSelectTab(MainTab.SCAN) },
                    icon = { Icon(Icons.Outlined.DocumentScanner, contentDescription = null) },
                    text = { Text("Scan Rx") }
                )
            } else if (activeTab == MainTab.MEDS) {
                ExtendedFloatingActionButton(
                    onClick = onOpenAddMedication,
                    icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                    text = { Text("Add Med") }
                )
            }
        },
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEach { tab ->
                    val selected = tab == activeTab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { onSelectTab(tab) },
                        icon = {
                            if (tab == MainTab.SETTINGS && updateStatus is UpdateStatus.Available) {
                                BadgedBox(badge = { Badge() }) {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.label
                                )
                            }
                        },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Non-intrusive Material You update banner whenever a newer GitHub Release is detected
            AnimatedVisibility(visible = updateStatus is UpdateStatus.Available && activeTab != MainTab.SETTINGS) {
                val available = updateStatus as? UpdateStatus.Available
                if (available != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Update ${available.info.tagName} ready",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                Text(
                                    text = "Tap to download and install via GitHub Releases",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
                                )
                            }
                            FilledTonalButton(onClick = onInstallUpdate) {
                                Icon(
                                    Icons.Outlined.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(" Install")
                            }
                        }
                    }
                }
            }

            when (activeTab) {
                MainTab.TODAY -> TodayScreen(
                    schedule = schedule,
                    summary = summary,
                    hasNotificationPermission = hasNotificationPermission,
                    canScheduleExactAlarms = canScheduleExactAlarms,
                    onSetDoseStatus = onSetDoseStatus,
                    onOpenScanner = { onSelectTab(MainTab.SCAN) },
                    onTrySamplePrescription = {
                        onLoadSample()
                        onSelectTab(MainTab.SCAN)
                    },
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestExactAlarmPermission = onRequestExactAlarmPermission
                )

                MainTab.SCAN -> ScanScreen(
                    isScanning = isScanning,
                    scanError = scanError,
                    draft = draft,
                    hasGeminiKey = settings.geminiApiKey.isNotBlank(),
                    scanEngineMode = settings.scanEngineMode,
                    onTakePhoto = onTakePhoto,
                    onPickImage = onPickImage,
                    onPickPdf = onPickPdf,
                    onParseRawText = onParseRawText,
                    onLoadSample = onLoadSample,
                    onUpdateDraft = onUpdateDraft,
                    onClearDraft = onClearDraft,
                    onConfirmSaveDraft = onConfirmSaveDraft
                )

                MainTab.MEDS -> PrescriptionsScreen(
                    medications = medications,
                    prescriptions = prescriptions,
                    onToggleMedicationActive = onToggleMedicationActive,
                    onEditMedication = onEditMedication,
                    onDeleteMedication = onDeleteMedication,
                    onDeletePrescription = onDeletePrescription
                )

                MainTab.SETTINGS -> SettingsScreen(
                    settings = settings,
                    hasNotificationPermission = hasNotificationPermission,
                    canScheduleExactAlarms = canScheduleExactAlarms,
                    updateStatus = updateStatus,
                    onUpdateSettings = onUpdateSettings,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestExactAlarmPermission = onRequestExactAlarmPermission,
                    onSendTestReminder = onSendTestReminder,
                    onCheckForUpdates = onCheckForUpdates,
                    onInstallUpdate = onInstallUpdate
                )
            }
        }
    }

    if (showAddMedicationDialog || editingMedication != null) {
        MedicationEditorDialog(
            initialMedication = editingMedication,
            defaultTimes = listOf(settings.timeSlots.morning()),
            onDismiss = onCloseMedicationDialog,
            onSave = onSaveMedication
        )
    }
}
