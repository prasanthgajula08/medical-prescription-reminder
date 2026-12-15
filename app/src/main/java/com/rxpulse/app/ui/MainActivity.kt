package com.rxpulse.app.ui

import android.Manifest
import android.content.ClipData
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
import com.rxpulse.app.model.DraftMedication
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.PrescriptionRecord
import com.rxpulse.app.model.VerificationStatus
import com.rxpulse.app.reminder.ReminderScheduler
import com.rxpulse.app.scanner.PrescriptionParser
import com.rxpulse.app.scanner.PrescriptionProcessor
import com.rxpulse.app.ui.theme.RxPulseTheme
import com.rxpulse.app.update.GitHubAppUpdater
import com.rxpulse.app.update.InstallLaunchResult
import com.rxpulse.app.update.UpdateStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {

    private enum class CapturePurpose {
        PRESCRIPTION_PHOTO,
        STRIP_FRONT,
        STRIP_BACK,
        VERIFY_SAVED_MED_STRIP
    }

    private lateinit var storage: RxStorage
    private lateinit var processor: PrescriptionProcessor
    private val updater = GitHubAppUpdater()

    private var activeTab by mutableStateOf(MainTab.TODAY)
    private var hasNotificationPermission by mutableStateOf(true)
    private var canScheduleExactAlarms by mutableStateOf(true)
    private var updateStatus by mutableStateOf<UpdateStatus>(UpdateStatus.Idle)
    private var isScanning by mutableStateOf(false)
    private var scanningMessage by mutableStateOf("Reading prescription...")
    private var scanError by mutableStateOf<String?>(null)
    private var currentDraft by mutableStateOf<ParsedPrescriptionDraft?>(null)
    private var pendingStripFrontPaths by mutableStateOf<List<String>>(emptyList())
    private var pendingStripBackPaths by mutableStateOf<List<String>>(emptyList())
    private var editingMedication by mutableStateOf<Medication?>(null)
    private var showAddMedicationDialog by mutableStateOf(false)

    private var verifyingMedication by mutableStateOf<Medication?>(null)
    private var savedVerifyFrontPaths by mutableStateOf<List<String>>(emptyList())
    private var savedVerifyBackPaths by mutableStateOf<List<String>>(emptyList())
    private var isVerifyingSavedMed by mutableStateOf(false)
    private var savedVerifyError by mutableStateOf<String?>(null)

    private var lastAutoUpdateCheckMs: Long = 0L
    private var pendingInstallApk: File? = null
    private var pendingCameraUri: Uri? = null
    private var capturePurpose: CapturePurpose = CapturePurpose.PRESCRIPTION_PHOTO
    private var savedVerifyCaptureIsFront: Boolean = true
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
            handleCapturedImageUri(uri)
        }
    }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            handleCapturedImageUri(uri)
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
            val summary = remember(schedule, dbSnapshot.medications) {
                RxStorage.computeAdherence(schedule, dbSnapshot.medications)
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
                    scanningMessage = scanningMessage,
                    scanError = scanError,
                    draft = currentDraft,
                    pendingStripFrontPaths = pendingStripFrontPaths,
                    pendingStripBackPaths = pendingStripBackPaths,
                    editingMedication = editingMedication,
                    showAddMedicationDialog = showAddMedicationDialog,
                    verifyingMedication = verifyingMedication,
                    savedVerifyFrontPaths = savedVerifyFrontPaths,
                    savedVerifyBackPaths = savedVerifyBackPaths,
                    isVerifyingSavedMed = isVerifyingSavedMed,
                    savedVerifyError = savedVerifyError,
                    onSetDoseStatus = { item, status ->
                        storage.setDoseStatus(item.medication.id, item.epochDay, item.time, status)
                    },
                    onTakePhoto = { launchCameraCapture(CapturePurpose.PRESCRIPTION_PHOTO) },
                    onPickImage = { launchGalleryPick(CapturePurpose.PRESCRIPTION_PHOTO) },
                    onPickPdf = { pickPdfLauncher.launch(arrayOf("application/pdf")) },
                    onParseRawText = { text ->
                        scanError = null
                        pendingStripFrontPaths = emptyList()
                        pendingStripBackPaths = emptyList()
                        currentDraft = processor.processRawText(text, storage.currentSnapshot.settings)
                    },
                    onLoadSample = {
                        scanError = null
                        pendingStripFrontPaths = emptyList()
                        pendingStripBackPaths = emptyList()
                        currentDraft = processor.processRawText(
                            PrescriptionParser.SAMPLE_PRESCRIPTION_TEXT,
                            storage.currentSnapshot.settings
                        )
                    },
                    onCaptureStripFront = { launchCameraCapture(CapturePurpose.STRIP_FRONT) },
                    onPickStripFront = { launchGalleryPick(CapturePurpose.STRIP_FRONT) },
                    onCaptureStripBack = { launchCameraCapture(CapturePurpose.STRIP_BACK) },
                    onPickStripBack = { launchGalleryPick(CapturePurpose.STRIP_BACK) },
                    onRemoveStripPhoto = { isFront, path ->
                        if (isFront) {
                            pendingStripFrontPaths = pendingStripFrontPaths.filterNot { it == path }
                            currentDraft = currentDraft?.let { d ->
                                d.copy(stripFrontPaths = d.stripFrontPaths.filterNot { it == path })
                            }
                        } else {
                            pendingStripBackPaths = pendingStripBackPaths.filterNot { it == path }
                            currentDraft = currentDraft?.let { d ->
                                d.copy(stripBackPaths = d.stripBackPaths.filterNot { it == path })
                            }
                        }
                    },
                    onRunStripVerification = ::runDraftStripVerification,
                    onShareForPharmacistCheck = ::shareDraftForPharmacistCheck,
                    onUpdateDraft = { updated -> currentDraft = updated },
                    onClearDraft = {
                        currentDraft = null
                        pendingStripFrontPaths = emptyList()
                        pendingStripBackPaths = emptyList()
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
                    onVerifyMedicationStrip = { med ->
                        verifyingMedication = med
                        savedVerifyFrontPaths = emptyList()
                        savedVerifyBackPaths = emptyList()
                        savedVerifyError = null
                    },
                    onShareMedicationCheck = ::shareSavedMedicationForPharmacistCheck,
                    onCaptureSavedMedStrip = { isFront ->
                        savedVerifyCaptureIsFront = isFront
                        launchCameraCapture(CapturePurpose.VERIFY_SAVED_MED_STRIP)
                    },
                    onPickSavedMedStrip = { isFront ->
                        savedVerifyCaptureIsFront = isFront
                        launchGalleryPick(CapturePurpose.VERIFY_SAVED_MED_STRIP)
                    },
                    onRemoveSavedMedStrip = { isFront, path ->
                        if (isFront) {
                            savedVerifyFrontPaths = savedVerifyFrontPaths.filterNot { it == path }
                        } else {
                            savedVerifyBackPaths = savedVerifyBackPaths.filterNot { it == path }
                        }
                    },
                    onRunSavedMedVerification = ::runSavedMedicationStripVerification,
                    onDismissSavedMedVerification = {
                        verifyingMedication = null
                        savedVerifyFrontPaths = emptyList()
                        savedVerifyBackPaths = emptyList()
                        savedVerifyError = null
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

    private fun launchCameraCapture(purpose: CapturePurpose) {
        capturePurpose = purpose
        runCatching {
            val scansDir = File(cacheDir, "scans").apply { mkdirs() }
            val photoFile = File(scansDir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", photoFile)
            pendingCameraUri = uri
            takePictureLauncher.launch(uri)
        }.onFailure { err ->
            val msg = "Could not open camera: ${err.message}"
            if (purpose == CapturePurpose.VERIFY_SAVED_MED_STRIP) {
                savedVerifyError = msg
            } else {
                scanError = msg
            }
        }
    }

    private fun launchGalleryPick(purpose: CapturePurpose) {
        capturePurpose = purpose
        pickImageLauncher.launch("image/*")
    }

    private fun handleCapturedImageUri(uri: Uri) {
        when (capturePurpose) {
            CapturePurpose.PRESCRIPTION_PHOTO -> processImageUri(uri)
            CapturePurpose.STRIP_FRONT -> persistStripPhoto(uri, prefix = "strip_front") { path ->
                pendingStripFrontPaths = (pendingStripFrontPaths + path).distinct()
            }
            CapturePurpose.STRIP_BACK -> persistStripPhoto(uri, prefix = "strip_back") { path ->
                pendingStripBackPaths = (pendingStripBackPaths + path).distinct()
            }
            CapturePurpose.VERIFY_SAVED_MED_STRIP -> {
                val isFront = savedVerifyCaptureIsFront
                val prefix = if (isFront) "strip_front" else "strip_back"
                persistStripPhoto(uri, prefix = prefix) { path ->
                    if (isFront) {
                        savedVerifyFrontPaths = (savedVerifyFrontPaths + path).distinct()
                    } else {
                        savedVerifyBackPaths = (savedVerifyBackPaths + path).distinct()
                    }
                    savedVerifyError = null
                }
            }
        }
    }

    private fun persistStripPhoto(
        uri: Uri,
        prefix: String,
        onSaved: (String) -> Unit
    ) {
        lifecycleScope.launch {
            val savedPath = withContext(Dispatchers.IO) {
                processor.persistTempImage(uri, prefix)
            }
            if (savedPath != null) {
                onSaved(savedPath)
            } else {
                showToast("Could not load strip photo. Please try again.")
            }
        }
    }

    private fun processImageUri(uri: Uri) {
        activeTab = MainTab.SCAN
        isScanning = true
        scanningMessage = "Reading prescription photo..."
        scanError = null
        pendingStripFrontPaths = emptyList()
        pendingStripBackPaths = emptyList()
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
        scanningMessage = "Extracting pages from PDF..."
        scanError = null
        pendingStripFrontPaths = emptyList()
        pendingStripBackPaths = emptyList()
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

    private fun runDraftStripVerification() {
        val draft = currentDraft ?: return
        val frontPaths = (draft.stripFrontPaths + pendingStripFrontPaths).distinct()
        val backPaths = (draft.stripBackPaths + pendingStripBackPaths).distinct()
        if (frontPaths.isEmpty() && backPaths.isEmpty()) {
            showToast("Add at least one medicine strip front or back photo first.")
            return
        }

        isScanning = true
        scanningMessage = "Cross-checking medicine strips against prescription..."
        scanError = null
        lifecycleScope.launch {
            val result = processor.verifyDraftWithStrips(
                draft = draft,
                frontPaths = frontPaths,
                backPaths = backPaths,
                settings = storage.currentSnapshot.settings
            )
            isScanning = false
            result.onSuccess { verified ->
                currentDraft = verified
                pendingStripFrontPaths = verified.stripFrontPaths
                pendingStripBackPaths = verified.stripBackPaths
                val verifiedCount = verified.medications.count {
                    it.verificationStatus == VerificationStatus.VERIFIED_EXACT ||
                        it.verificationStatus == VerificationStatus.VERIFIED_SUBSTITUTE
                }
                val mismatchCount = verified.mismatchCount
                val summaryMsg = when {
                    mismatchCount > 0 ->
                        "$verifiedCount verified, $mismatchCount mismatch alert${if (mismatchCount == 1) "" else "s"} — review before saving!"
                    verifiedCount > 0 ->
                        "Verified $verifiedCount of ${verified.medications.size} medication${if (verified.medications.size == 1) "" else "s"} against strip photos!"
                    else ->
                        "Strip check finished — review medications below."
                }
                showToast(summaryMsg)
            }.onFailure { err ->
                scanError = err.message ?: "Could not verify medicine strips."
            }
        }
    }

    private fun runSavedMedicationStripVerification() {
        val targetMed = verifyingMedication ?: return
        val frontPaths = savedVerifyFrontPaths.distinct()
        val backPaths = savedVerifyBackPaths.distinct()
        if (frontPaths.isEmpty() && backPaths.isEmpty()) {
            savedVerifyError = "Add at least one front or back strip photo first."
            return
        }

        val snapshot = storage.currentSnapshot
        val linkedRx = targetMed.prescriptionId?.let { rxId ->
            snapshot.prescriptions.firstOrNull { it.id == rxId }
        }
        val targetMeds = if (targetMed.prescriptionId != null) {
            snapshot.medications.filter { it.prescriptionId == targetMed.prescriptionId }
        } else {
            listOf(targetMed)
        }

        isVerifyingSavedMed = true
        savedVerifyError = null
        lifecycleScope.launch {
            val result = processor.verifySavedMedicationsWithStrips(
                prescription = linkedRx,
                medications = targetMeds,
                frontPaths = frontPaths,
                backPaths = backPaths,
                settings = snapshot.settings
            )
            isVerifyingSavedMed = false
            result.onSuccess { (updatedMeds, alerts) ->
                val updatedRx = linkedRx?.copy(
                    stripFrontPaths = (linkedRx.stripFrontPaths + frontPaths).distinct(),
                    stripBackPaths = (linkedRx.stripBackPaths + backPaths).distinct()
                )
                storage.updateMedicationsAndPrescription(updatedRx, updatedMeds)
                updatedMeds.forEach { med ->
                    if (med.isActive && !med.isAsNeeded) {
                        ReminderScheduler.scheduleMedication(this@MainActivity, med)
                    } else {
                        ReminderScheduler.cancelMedication(this@MainActivity, med)
                    }
                }

                verifyingMedication = null
                savedVerifyFrontPaths = emptyList()
                savedVerifyBackPaths = emptyList()
                savedVerifyError = null

                val verifiedCount = updatedMeds.count {
                    it.verificationStatus == VerificationStatus.VERIFIED_EXACT ||
                        it.verificationStatus == VerificationStatus.VERIFIED_SUBSTITUTE
                }
                val mismatchCount = updatedMeds.count {
                    it.verificationStatus == VerificationStatus.MISMATCH_ALERT
                }
                val summaryText = buildString {
                    if (mismatchCount > 0) {
                        append("Check mismatch on $mismatchCount med${if (mismatchCount == 1) "" else "s"} ($verifiedCount verified)")
                    } else if (verifiedCount > 0) {
                        append("Verified $verifiedCount of ${updatedMeds.size} medication${if (updatedMeds.size == 1) "" else "s"}!")
                    } else {
                        append("Updated strip check for ${updatedMeds.size} medication${if (updatedMeds.size == 1) "" else "s"}.")
                    }
                    if (alerts.isNotEmpty()) {
                        append(" • Alert: ${alerts.first()}")
                    }
                }
                showToast(summaryText)
            }.onFailure { err ->
                savedVerifyError = err.message ?: "Could not verify strip photo."
            }
        }
    }

    private fun shareDraftForPharmacistCheck(med: DraftMedication) {
        val draft = currentDraft
        shareForPharmacistCheck(
            medName = med.name,
            prescribedName = med.prescribedName,
            dispensedBrandName = med.dispensedBrandName,
            genericComposition = med.genericComposition,
            dosage = med.dosage,
            frequencyLabel = med.frequencyLabel,
            totalQuantity = med.totalQuantity,
            durationDays = med.durationDays,
            verificationNote = med.verificationNote,
            rxImagePath = draft?.imagePath,
            stripImagePath = med.stripImagePath
                ?: pendingStripFrontPaths.firstOrNull()
                ?: draft?.stripFrontPaths?.firstOrNull()
                ?: pendingStripBackPaths.firstOrNull()
                ?: draft?.stripBackPaths?.firstOrNull()
        )
    }

    private fun shareSavedMedicationForPharmacistCheck(med: Medication) {
        val linkedRx = med.prescriptionId?.let { rxId ->
            storage.currentSnapshot.prescriptions.firstOrNull { it.id == rxId }
        }
        shareForPharmacistCheck(
            medName = med.name,
            prescribedName = med.prescribedName,
            dispensedBrandName = med.dispensedBrandName,
            genericComposition = med.genericComposition,
            dosage = med.dosage,
            frequencyLabel = med.frequencyLabel,
            totalQuantity = med.totalQuantity,
            durationDays = med.durationDays,
            verificationNote = med.verificationNote,
            rxImagePath = linkedRx?.imagePath,
            stripImagePath = med.stripImagePath
                ?: linkedRx?.stripFrontPaths?.firstOrNull()
                ?: linkedRx?.stripBackPaths?.firstOrNull()
        )
    }

    private fun shareForPharmacistCheck(
        medName: String,
        prescribedName: String,
        dispensedBrandName: String,
        genericComposition: String,
        dosage: String,
        frequencyLabel: String,
        totalQuantity: Int?,
        durationDays: Int?,
        verificationNote: String,
        rxImagePath: String?,
        stripImagePath: String?
    ) {
        val displayWritten = prescribedName.ifBlank { medName }.trim()
        val scheduleParts = buildList {
            if (frequencyLabel.isNotBlank()) add(frequencyLabel)
            if (totalQuantity != null) add("$totalQuantity tabs/units")
            else if (durationDays != null) add("$durationDays days")
        }.joinToString(", ")

        val message = buildString {
            append("Hi, could you please confirm this medicine from my prescription?\n")
            append("Written as: $displayWritten")
            if (dosage.isNotBlank() && !displayWritten.contains(dosage, ignoreCase = true)) {
                append(" $dosage")
            }
            if (scheduleParts.isNotBlank()) {
                append(" ($scheduleParts)")
            }
            if (dispensedBrandName.isNotBlank() && !dispensedBrandName.equals(displayWritten, ignoreCase = true)) {
                append("\nDispensed strip: $dispensedBrandName")
            }
            if (genericComposition.isNotBlank()) {
                append("\nSalt/Composition: $genericComposition")
            }
            if (verificationNote.isNotBlank()) {
                append("\nNote: $verificationNote")
            }
            append("\nAttached prescription/strip photo.")
        }

        val uris = listOfNotNull(rxImagePath, stripImagePath)
            .distinct()
            .mapNotNull { resolveShareableUri(it) }

        val intent = when {
            uris.size >= 2 -> Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                putExtra(Intent.EXTRA_TEXT, message)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newUri(contentResolver, "RxPulse Photos", uris.first()).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
            }
            uris.size == 1 -> Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                putExtra(Intent.EXTRA_TEXT, message)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newUri(contentResolver, "RxPulse Photo", uris.first())
            }
            else -> Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, message)
            }
        }

        runCatching {
            startActivity(Intent.createChooser(intent, "Ask Pharmacist or Doctor"))
        }.onFailure {
            showToast("Could not open share sheet.")
        }
    }

    private fun resolveShareableUri(path: String): Uri? {
        val source = File(path)
        if (!source.exists()) return null
        val authority = "${packageName}.fileprovider"
        val direct = runCatching { FileProvider.getUriForFile(this, authority, source) }.getOrNull()
        if (direct != null) return direct

        return runCatching {
            val shareDir = File(cacheDir, "scans").apply { mkdirs() }
            val copy = File(shareDir, "share_${System.currentTimeMillis()}_${source.name}")
            source.copyTo(copy, overwrite = true)
            FileProvider.getUriForFile(this, authority, copy)
        }.getOrNull()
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

        val mergedFrontPaths = (draft.stripFrontPaths + pendingStripFrontPaths).distinct()
        val mergedBackPaths = (draft.stripBackPaths + pendingStripBackPaths).distinct()

        val record = PrescriptionRecord(
            id = rxId,
            title = title,
            doctorName = draft.doctorName.trim(),
            clinicName = draft.clinicName.trim(),
            clinicalContext = draft.clinicalContext.trim(),
            prescribedDateText = draft.prescribedDateText.trim().ifBlank { fallbackDate },
            imagePath = draft.imagePath,
            stripFrontPaths = mergedFrontPaths,
            stripBackPaths = mergedBackPaths,
            rawExtractedText = draft.rawExtractedText,
            engineUsed = draft.engineUsed
        )

        val meds = draft.medications.map { d ->
            Medication(
                id = UUID.randomUUID().toString(),
                prescriptionId = rxId,
                name = d.name.trim(),
                prescribedName = d.prescribedName.trim(),
                dispensedBrandName = d.dispensedBrandName.trim(),
                genericComposition = d.genericComposition.trim(),
                dosage = d.dosage.trim(),
                form = d.form,
                times = d.times.distinct().sorted(),
                intervalDays = d.intervalDays.coerceIn(1, 30),
                mealTiming = d.mealTiming,
                bodyAreaOrRoute = d.bodyAreaOrRoute.trim(),
                frequencyLabel = d.frequencyLabel,
                totalQuantity = d.totalQuantity,
                durationDays = d.durationDays,
                startDateEpochDay = today.toEpochDay(),
                instructions = d.instructions.trim(),
                isActive = true,
                isAsNeeded = d.isAsNeeded,
                verificationStatus = d.verificationStatus,
                verificationNote = d.verificationNote.trim(),
                safetyWarnings = d.safetyWarnings,
                stripImagePath = d.stripImagePath
            )
        }

        storage.savePrescriptionWithMedications(record, meds)
        meds.forEach { ReminderScheduler.scheduleMedication(this, it) }

        currentDraft = null
        pendingStripFrontPaths = emptyList()
        pendingStripBackPaths = emptyList()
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
