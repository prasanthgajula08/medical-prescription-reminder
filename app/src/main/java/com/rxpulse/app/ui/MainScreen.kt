package com.rxpulse.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rxpulse.app.model.AdherenceSummary
import com.rxpulse.app.model.AppSettings
import com.rxpulse.app.model.DoseStatus
import com.rxpulse.app.model.DraftMedication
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
import java.io.File
import kotlin.math.max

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
    scanningMessage: String,
    scanError: String?,
    draft: ParsedPrescriptionDraft?,
    pendingStripFrontPaths: List<String>,
    pendingStripBackPaths: List<String>,
    editingMedication: Medication?,
    showAddMedicationDialog: Boolean,
    verifyingMedication: Medication?,
    savedVerifyFrontPaths: List<String>,
    savedVerifyBackPaths: List<String>,
    isVerifyingSavedMed: Boolean,
    savedVerifyError: String?,
    onSetDoseStatus: (ScheduledDoseItem, DoseStatus) -> Unit,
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
    onOpenAddMedication: () -> Unit,
    onCloseMedicationDialog: () -> Unit,
    onSaveMedication: (Medication) -> Unit,
    onToggleMedicationActive: (String) -> Unit,
    onEditMedication: (Medication) -> Unit,
    onDeleteMedication: (String) -> Unit,
    onVerifyMedicationStrip: (Medication) -> Unit,
    onShareMedicationCheck: (Medication) -> Unit,
    onCaptureSavedMedStrip: (Boolean) -> Unit,
    onPickSavedMedStrip: (Boolean) -> Unit,
    onRemoveSavedMedStrip: (Boolean, String) -> Unit,
    onRunSavedMedVerification: () -> Unit,
    onDismissSavedMedVerification: () -> Unit,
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
                            when {
                                tab == MainTab.SETTINGS && updateStatus is UpdateStatus.Available -> {
                                    BadgedBox(badge = { Badge() }) {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label
                                        )
                                    }
                                }
                                tab == MainTab.MEDS && summary.unverifiedMedicationCount > 0 -> {
                                    BadgedBox(
                                        badge = {
                                            Badge {
                                                Text(summary.unverifiedMedicationCount.toString())
                                            }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label
                                        )
                                    }
                                }
                                else -> {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                }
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
                    onOpenVerifyMeds = { onSelectTab(MainTab.MEDS) },
                    onTrySamplePrescription = {
                        onLoadSample()
                        onSelectTab(MainTab.SCAN)
                    },
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestExactAlarmPermission = onRequestExactAlarmPermission
                )

                MainTab.SCAN -> ScanScreen(
                    isScanning = isScanning,
                    scanningMessage = scanningMessage,
                    scanError = scanError,
                    draft = draft,
                    pendingStripFrontPaths = pendingStripFrontPaths,
                    pendingStripBackPaths = pendingStripBackPaths,
                    hasGeminiKey = settings.geminiApiKey.isNotBlank(),
                    scanEngineMode = settings.scanEngineMode,
                    onTakePhoto = onTakePhoto,
                    onPickImage = onPickImage,
                    onPickPdf = onPickPdf,
                    onParseRawText = onParseRawText,
                    onLoadSample = onLoadSample,
                    onCaptureStripFront = onCaptureStripFront,
                    onPickStripFront = onPickStripFront,
                    onCaptureStripBack = onCaptureStripBack,
                    onPickStripBack = onPickStripBack,
                    onRemoveStripPhoto = onRemoveStripPhoto,
                    onRunStripVerification = onRunStripVerification,
                    onShareForPharmacistCheck = onShareForPharmacistCheck,
                    onUpdateDraft = onUpdateDraft,
                    onClearDraft = onClearDraft,
                    onConfirmSaveDraft = onConfirmSaveDraft,
                    onOpenSettings = { onSelectTab(MainTab.SETTINGS) }
                )

                MainTab.MEDS -> PrescriptionsScreen(
                    medications = medications,
                    prescriptions = prescriptions,
                    onToggleMedicationActive = onToggleMedicationActive,
                    onEditMedication = onEditMedication,
                    onDeleteMedication = onDeleteMedication,
                    onVerifyMedicationStrip = onVerifyMedicationStrip,
                    onShareMedicationCheck = onShareMedicationCheck,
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

    if (verifyingMedication != null) {
        val siblingCount = verifyingMedication.prescriptionId?.let { rxId ->
            medications.count { it.prescriptionId == rxId }
        } ?: 1
        VerifySavedMedicationDialog(
            medication = verifyingMedication,
            siblingCount = siblingCount,
            frontPaths = savedVerifyFrontPaths,
            backPaths = savedVerifyBackPaths,
            isVerifying = isVerifyingSavedMed,
            errorMessage = savedVerifyError,
            onCaptureFront = { onCaptureSavedMedStrip(true) },
            onPickFront = { onPickSavedMedStrip(true) },
            onCaptureBack = { onCaptureSavedMedStrip(false) },
            onPickBack = { onPickSavedMedStrip(false) },
            onRemovePhoto = onRemoveSavedMedStrip,
            onRunVerify = onRunSavedMedVerification,
            onDismiss = onDismissSavedMedVerification
        )
    }
}

@Composable
private fun VerifySavedMedicationDialog(
    medication: Medication,
    siblingCount: Int,
    frontPaths: List<String>,
    backPaths: List<String>,
    isVerifying: Boolean,
    errorMessage: String?,
    onCaptureFront: () -> Unit,
    onPickFront: () -> Unit,
    onCaptureBack: () -> Unit,
    onPickBack: () -> Unit,
    onRemovePhoto: (Boolean, String) -> Unit,
    onRunVerify: () -> Unit,
    onDismiss: () -> Unit
) {
    val canVerify = (frontPaths.isNotEmpty() || backPaths.isNotEmpty()) && !isVerifying
    AlertDialog(
        onDismissRequest = { if (!isVerifying) onDismiss() },
        icon = { Icon(Icons.Outlined.VerifiedUser, contentDescription = null) },
        title = { Text("Verify Medicine Strip") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = buildString {
                        append("Snap the front and/or back (salt composition) of ")
                        append(medication.name)
                        if (siblingCount > 1) {
                            append(". You can place all $siblingCount strips from this prescription together in one photo to verify them all at once.")
                        } else {
                            append(" to verify exact match or same-salt substitute.")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text("Strip Front (Brand Name)", style = MaterialTheme.typography.labelLarge)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilledTonalButton(
                        onClick = onCaptureFront,
                        enabled = !isVerifying,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Camera")
                    }
                    OutlinedButton(
                        onClick = onPickFront,
                        enabled = !isVerifying,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Gallery")
                    }
                }
                if (frontPaths.isNotEmpty()) {
                    StripThumbRow(
                        paths = frontPaths,
                        enabled = !isVerifying,
                        onRemove = { path -> onRemovePhoto(true, path) }
                    )
                }

                Text("Strip Back (Generic Salt / Composition)", style = MaterialTheme.typography.labelLarge)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilledTonalButton(
                        onClick = onCaptureBack,
                        enabled = !isVerifying,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Camera")
                    }
                    OutlinedButton(
                        onClick = onPickBack,
                        enabled = !isVerifying,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Gallery")
                    }
                }
                if (backPaths.isNotEmpty()) {
                    StripThumbRow(
                        paths = backPaths,
                        enabled = !isVerifying,
                        onRemove = { path -> onRemovePhoto(false, path) }
                    )
                }

                if (isVerifying) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                        Text(
                            text = "Cross-checking strips against prescription...",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (!errorMessage.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onRunVerify,
                enabled = canVerify
            ) {
                Text("Verify Now")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isVerifying) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun StripThumbRow(
    paths: List<String>,
    enabled: Boolean,
    onRemove: (String) -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        paths.forEach { path ->
            val bmp = remember(path) { decodeDialogThumb(path) }
            Box(modifier = Modifier.size(72.dp)) {
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Strip preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                    )
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {}
                }
                if (enabled) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        shape = CircleShape,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(3.dp)
                            .size(22.dp)
                    ) {
                        IconButton(
                            onClick = { onRemove(path) },
                            modifier = Modifier.size(22.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Remove photo",
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun decodeDialogThumb(path: String): Bitmap? {
    val file = File(path)
    if (!file.exists()) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val origW = bounds.outWidth
        val origH = bounds.outHeight
        if (origW <= 0 || origH <= 0) return null
        var sample = 1
        while (max(origW / sample, origH / sample) > 320) {
            sample *= 2
        }
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }.getOrNull()
}
