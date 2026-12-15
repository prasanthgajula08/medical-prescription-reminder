package com.rxpulse.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.rxpulse.app.BuildConfig
import com.rxpulse.app.RxPulseApplication
import com.rxpulse.app.data.RxStorage
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.PrescriptionRecord
import com.rxpulse.app.reminder.ReminderScheduler
import com.rxpulse.app.scanner.PrescriptionParser
import com.rxpulse.app.scanner.PrescriptionProcessor
import com.rxpulse.app.ui.theme.RxPulseTheme
import com.rxpulse.app.update.GitHubAppUpdater
import com.rxpulse.app.update.InstallLaunchResult
import com.rxpulse.app.update.UpdateStatus
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {

    private lateinit var storage: RxStorage
    private lateinit var processor: PrescriptionProcessor
    private val updater = GitHubAppUpdater()

    private var activeTab by mutableStateOf(MainTab.TODAY)
    private var hasNotificationPermission by mutableStateOf(true)
    private var canScheduleExactAlarms by mutableStateOf(true)
    private var updateStatus by mutableStateOf<UpdateStatus>(UpdateStatus.Idle)
    private var isScanning by mutableStateOf(false)
    private var scanError by mutableStateOf<String?>(null)
    private var currentDraft by mutableStateOf<ParsedPrescriptionDraft?>(null)
    private var editingMedication by mutableStateOf<Medication?>(null)
    private var showAddMedicationDialog by mutableStateOf(false)

    private var lastAutoUpdateCheckMs: Long = 0L
    private var pendingInstallApk: File? = null
    private var pendingCameraUri: Uri? = null
    private val snackbarHostState = SnackbarHostState()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshPermissions()
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            processImageUri(uri)
        }
    }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            processImageUri(uri)
        }
    }

    private val pickPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            processPdfUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        storage = (application as RxPulseApplication).storage
        processor = PrescriptionProcessor(this)
        refreshPermissions()

        setContent {
            val dbSnapshot by storage.state.collectAsState()
            val todayEpochDay = LocalDate.now().toEpochDay()
            val schedule = remember(dbSnapshot, todayEpochDay) {
                RxStorage.buildDailySchedule(dbSnapshot, todayEpochDay)
            }
            val summary = remember(schedule) {
                RxStorage.computeAdherence(schedule)
            }

            RxPulseTheme(
                themeMode = dbSnapshot.settings.themeMode,
                useDynamicColor = dbSnapshot.settings.useDynamicColor
            ) {
                MainScreen(
                    activeTab = activeTab,
                    onSelectTab = { activeTab = it },
                    snackbarHostState = snackbarHostState,
                    schedule = schedule,
                    summary = summary,
                    medications = dbSnapshot.medications,
                    prescriptions = dbSnapshot.prescriptions,
                    settings = dbSnapshot.settings,
                    hasNotificationPermission = hasNotificationPermission,
                    canScheduleExactAlarms = canScheduleExactAlarms,
                    updateStatus = updateStatus,
                    isScanning = isScanning,
                    scanError = scanError,
                    draft = currentDraft,
                    editingMedication = editingMedication,
                    showAddMedicationDialog = showAddMedicationDialog,
                    onSetDoseStatus = { item, status ->
                        storage.setDoseStatus(item.medication.id, item.epochDay, item.time, status)
                    },
                    onTakePhoto = ::launchCameraCapture,
                    onPickImage = { pickImageLauncher.launch("image/*") },
                    onPickPdf = { pickPdfLauncher.launch(arrayOf("application/pdf")) },
                    onParseRawText = { text ->
                        scanError = null
                        currentDraft = processor.processRawText(text, storage.currentSnapshot.settings)
                    },
                    onLoadSample = {
                        scanError = null
                        currentDraft = processor.processRawText(
                            PrescriptionParser.SAMPLE_PRESCRIPTION_TEXT,
                            storage.currentSnapshot.settings
                        )
                    },
                    onUpdateDraft = { updated -> currentDraft = updated },
                    onClearDraft = {
                        currentDraft = null
                        scanError = null
                    },
                    onConfirmSaveDraft = ::saveDraftAndSchedule,
                    onOpenAddMedication = {
                        editingMedication = null
                        showAddMedicationDialog = true
                    },
                    onCloseMedicationDialog = {
                        editingMedication = null
                        showAddMedicationDialog = false
                    },
                    onSaveMedication = { med ->
                        storage.upsertMedication(med)
                        if (med.isActive && !med.isAsNeeded) {
                            ReminderScheduler.scheduleMedication(this, med)
                        } else {
                            ReminderScheduler.cancelMedication(this, med)
                        }
                        editingMedication = null
                        showAddMedicationDialog = false
                        showToast("Saved ${med.name} reminders")
                    },
                    onToggleMedicationActive = { medId ->
                        val updated = storage.toggleMedicationActive(medId)
                        if (updated != null) {
                            if (updated.isActive) {
                                ReminderScheduler.scheduleMedication(this, updated)
                            } else {
                                ReminderScheduler.cancelMedication(this, updated)
                            }
                        }
                    },
                    onEditMedication = { med ->
                        editingMedication = med
                        showAddMedicationDialog = false
                    },
                    onDeleteMedication = { medId ->
                        storage.currentSnapshot.medications.firstOrNull { it.id == medId }?.let {
                            ReminderScheduler.cancelMedication(this, it)
                        }
                        storage.deleteMedication(medId)
                        showToast("Medication removed")
                    },
                    onDeletePrescription = { rxId, deleteMeds ->
                        if (deleteMeds) {
                            storage.currentSnapshot.medications
                                .filter { it.prescriptionId == rxId }
                                .forEach { ReminderScheduler.cancelMedication(this, it) }
                        }
                        storage.deletePrescription(rxId, deleteMeds)
                        showToast("Prescription deleted")
                    },
                    onUpdateSettings = { transform ->
                        storage.updateSettings(transform)
                    },
                    onRequestNotificationPermission = ::requestNotificationPermission,
                    onRequestExactAlarmPermission = ::requestExactAlarmPermission,
                    onSendTestReminder = ::sendTestReminder,
                    onCheckForUpdates = { checkForUpdates(manual = true) },
                    onInstallUpdate = ::downloadAndInstallUpdate
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        storage.reloadFromDisk()
        refreshPermissions()
        resumePendingInstallIfPermitted()

        val settings = storage.currentSnapshot.settings
        val now = System.currentTimeMillis()
        if (settings.autoCheckUpdates && now - lastAutoUpdateCheckMs > 120_000L) {
            lastAutoUpdateCheckMs = now
            checkForUpdates(manual = false)
        }
    }

    private fun refreshPermissions() {
        hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        canScheduleExactAlarms = ReminderScheduler.canScheduleExactAlarms(this)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestExactAlarmPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:$packageName")
            )
            runCatching { startActivity(intent) }
        }
    }

    private fun sendTestReminder() {
        if (!hasNotificationPermission) {
            requestNotificationPermission()
            return
        }
        val now = LocalTime.now()
        ReminderScheduler.showReminderNotification(
            context = this,
            notificationId = 99001,
            medicationId = "test",
            medicationName = "Amoxicillin",
            dosage = "500 mg",
            mealHint = "After food",
            hour = now.hour,
            minute = now.minute,
            epochDay = LocalDate.now().toEpochDay(),
            snoozeMinutes = storage.currentSnapshot.settings.snoozeMinutes,
            isTest = true
        )
        showToast("Test reminder notification sent!")
    }

    private fun launchCameraCapture() {
        runCatching {
            val scansDir = File(cacheDir, "scans").apply { mkdirs() }
            val photoFile = File(scansDir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", photoFile)
            pendingCameraUri = uri
            takePictureLauncher.launch(uri)
        }.onFailure { err ->
            scanError = "Could not open camera: ${err.message}"
        }
    }

    private fun processImageUri(uri: Uri) {
        activeTab = MainTab.SCAN
        isScanning = true
        scanError = null
        lifecycleScope.launch {
            val result = processor.processImageUri(uri, storage.currentSnapshot.settings)
            isScanning = false
            result.onSuccess { draft ->
                currentDraft = draft
            }.onFailure { err ->
                scanError = err.message ?: "Failed to read prescription image."
            }
        }
    }

    private fun processPdfUri(uri: Uri) {
        activeTab = MainTab.SCAN
        isScanning = true
        scanError = null
        lifecycleScope.launch {
            val result = processor.processPdfUri(uri, storage.currentSnapshot.settings)
            isScanning = false
            result.onSuccess { draft ->
                currentDraft = draft
            }.onFailure { err ->
                scanError = err.message ?: "Failed to read prescription PDF."
            }
        }
    }

    private fun saveDraftAndSchedule(draft: ParsedPrescriptionDraft) {
        val today = LocalDate.now()
        val rxId = UUID.randomUUID().toString()
        val fallbackDate = today.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault()))
        val title = when {
            draft.doctorName.isNotBlank() && draft.prescribedDateText.isNotBlank() ->
                "${draft.doctorName} • ${draft.prescribedDateText}"
            draft.doctorName.isNotBlank() -> "${draft.doctorName} • $fallbackDate"
            draft.clinicName.isNotBlank() -> "${draft.clinicName} • $fallbackDate"
            else -> "Prescription • $fallbackDate"
        }

        val record = PrescriptionRecord(
            id = rxId,
            title = title,
            doctorName = draft.doctorName.trim(),
            clinicName = draft.clinicName.trim(),
            prescribedDateText = draft.prescribedDateText.trim().ifBlank { fallbackDate },
            imagePath = draft.imagePath,
            rawExtractedText = draft.rawExtractedText,
            engineUsed = draft.engineUsed
        )

        val meds = draft.medications.map { d ->
            Medication(
                id = UUID.randomUUID().toString(),
                prescriptionId = rxId,
                name = d.name.trim(),
                dosage = d.dosage.trim(),
                form = d.form,
                times = d.times.distinct().sorted(),
                mealTiming = d.mealTiming,
                frequencyLabel = d.frequencyLabel,
                durationDays = d.durationDays,
                startDateEpochDay = today.toEpochDay(),
                instructions = d.instructions.trim(),
                isActive = true,
                isAsNeeded = d.isAsNeeded
            )
        }

        storage.savePrescriptionWithMedications(record, meds)
        meds.forEach { ReminderScheduler.scheduleMedication(this, it) }

        currentDraft = null
        scanError = null
        activeTab = MainTab.TODAY
        showToast("Created reminders for ${meds.size} medication${if (meds.size == 1) "" else "s"}!")

        if (!hasNotificationPermission) {
            requestNotificationPermission()
        }
    }

    private fun checkForUpdates(manual: Boolean) {
        val repo = storage.currentSnapshot.settings.updateRepoSlug
        if (repo.isBlank()) return
        if (manual) {
            updateStatus = UpdateStatus.Checking
        }
        lifecycleScope.launch {
            val result = updater.checkForUpdate(repo, BuildConfig.VERSION_NAME)
            result.onSuccess { info ->
                updateStatus = when {
                    info != null -> UpdateStatus.Available(info)
                    manual -> UpdateStatus.UpToDate
                    else -> UpdateStatus.Idle
                }
            }.onFailure { err ->
                if (manual) {
                    updateStatus = UpdateStatus.Error(err.message ?: "Failed to check updates")
                }
            }
        }
    }

    private fun downloadAndInstallUpdate() {
        val available = updateStatus as? UpdateStatus.Available ?: return
        val info = available.info
        updateStatus = UpdateStatus.Downloading(info, 0)
        lifecycleScope.launch {
            val result = updater.downloadApk(this@MainActivity, info) { pct ->
                runOnUiThread {
                    updateStatus = UpdateStatus.Downloading(info, pct)
                }
            }
            result.onSuccess { apkFile ->
                pendingInstallApk = apkFile
                val launchResult = updater.launchInstaller(this@MainActivity, apkFile)
                updateStatus = UpdateStatus.Available(info)
                when (launchResult) {
                    InstallLaunchResult.LAUNCHED_INSTALLER -> {
                        pendingInstallApk = null
                    }
                    InstallLaunchResult.NEEDS_INSTALL_PERMISSION -> {
                        showToast("Allow \"Install unknown apps\" for RxPulse — installation will resume automatically.")
                    }
                    InstallLaunchResult.FAILED -> {
                        updateStatus = UpdateStatus.Error("Could not launch Android package installer.")
                    }
                }
            }.onFailure { err ->
                updateStatus = UpdateStatus.Error(err.message ?: "APK download failed")
            }
        }
    }

    private fun resumePendingInstallIfPermitted() {
        val apk = pendingInstallApk ?: return
        if (!apk.exists()) {
            pendingInstallApk = null
            return
        }
        if (packageManager.canRequestPackageInstalls()) {
            val res = updater.launchInstaller(this, apk)
            if (res == InstallLaunchResult.LAUNCHED_INSTALLER) {
                pendingInstallApk = null
            }
        }
    }

    private fun showToast(message: String) {
        lifecycleScope.launch {
            snackbarHostState.showSnackbar(message)
        }
    }
}
