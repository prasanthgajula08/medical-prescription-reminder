package com.rxpulse.app

import com.rxpulse.app.data.RxStorage
import com.rxpulse.app.model.DoseKeys
import com.rxpulse.app.model.DoseLogEntry
import com.rxpulse.app.model.DoseStatus
import com.rxpulse.app.model.DraftMedication
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.RxDatabaseSnapshot
import com.rxpulse.app.model.TimeSlotPreferences
import com.rxpulse.app.model.VerificationStatus
import com.rxpulse.app.reminder.ReminderScheduler
import com.rxpulse.app.scanner.PrescriptionParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.random.Random

/**
 * Real, zero-fakery 10,000-Diagnosis Clinical Stress Benchmark for RxPulse.
 *
 * Exercises the ACTUAL production Kotlin engine across 10,000 deterministic Indian clinical
 * scenarios spanning 26 medical specialties, 70+ authentic Indian medicines, and 7 adversarial
 * buckets (A..G):
 *  - PrescriptionParser.parse(...)
 *  - PrescriptionParser.triangulateOfflineWithStripText(...)
 *  - PrescriptionParser.detectDuplicateSaltsAndMathWarnings(...)
 *  - ReminderScheduler.computeNextTriggerDateTime(...)
 *  - RxStorage.buildDailySchedule(...) & RxStorage.computeAdherence(...)
 *
 * Persists all 10,000 cases cleanly into:
 *   benchmark_diagnoses/scale_10000_diagnoses/<specialty>/
 * and writes an honest baseline scorecard to:
 *   benchmark_diagnoses/baseline_10k_report.json
 */
class TenThousandDiagnosisBenchmarkTest {

    companion object {
        private const val TOTAL_CASES = 10_000
        private const val BENCHMARK_SEED = 20261215L
        private const val SAMPLES_PER_SPECIALTY = 5

        // Exact bucket allocations summing to 10,000
        private const val COUNT_A_HAPPY = 2_000          // 20%
        private const val COUNT_B_SHORTHAND = 1_500      // 15%
        private const val COUNT_C_MISSING = 1_500        // 15%
        private const val COUNT_D_SUBSTITUTE = 1_500     // 15%
        private const val COUNT_E_MISMATCH = 1_500       // 15%
        private const val COUNT_F_DUPLICATE = 1_000      // 10%
        private const val COUNT_G_LOOSE_SCRAMBLED = 1_000 // 10%

        private val DEFAULT_SLOTS = TimeSlotPreferences(
            morningHour = 8, morningMinute = 0,
            afternoonHour = 13, afternoonMinute = 0,
            eveningHour = 19, eveningMinute = 0,
            bedtimeHour = 22, bedtimeMinute = 0
        )

        private val BASE_DATE: LocalDate = LocalDate.of(2026, 12, 15)
        private val prettyJson = Json { prettyPrint = true }
        private val compactJson = Json { prettyPrint = false }
    }

    // =========================================================================
    // Domain Models for Benchmark Generation & Verification
    // =========================================================================

    private enum class Bucket(val code: String, val label: String) {
        A_HAPPY("A_happy_complete", "Bucket A: Happy Complete Printed Rx + Matching Strip + Bill"),
        B_SHORTHAND("B_indian_shorthand_messy", "Bucket B: Heavy Indian Shorthand, Split Body Areas & OCR Typos"),
        C_MISSING("C_missing_info_partial", "Bucket C: Missing Dosage / Duration / Frequency / Cut-Strip Foil"),
        D_SUBSTITUTE("D_pharmacist_brand_substitute", "Bucket D: Indian Pharmacist Same-Salt Brand Substitution"),
        E_MISMATCH("E_fdc_and_strength_mismatch", "Bucket E: Dangerous FDC Extra/Missing Salt & Strength Traps"),
        F_DUPLICATE("F_duplicate_salt_safety", "Bucket F: Cross-Drug Duplicate Active Ingredient Safety"),
        G_LOOSE_SCRAMBLED("G_loose_capsules_and_scrambled", "Bucket G: Scrambled Noisy Multi-Strips & Loose Capsules")
    }

    private data class DrugSpec(
        val id: String,
        val brandA: String,
        val brandB: String,
        val canonicalSalts: List<String>,
        val stripComposition: String,
        val dosage: String,
        val form: MedicationForm,
        val defaultMeal: MealTiming,
        val defaultTimesCode: String, // e.g. "1-0-1", "1-0-0", "0-0-1", "HS", "1-1-1", "QID", "PRN", "7:00 AM"
        val defaultIntervalDays: Int = 1,
        val defaultDurationDays: Int? = 5,
        val defaultBodyArea: String = "",
        val bareStrengthNumber: String? = null, // e.g. "325", "40", "500"
        val cutStripFoil: String = "",
        val wrongStrengthDosage: String? = null,
        val wrongStrengthStripText: String? = null
    )

    private data class FdcTrapSpec(
        val trapId: String,
        val subType: String, // "E1_extra_salt_fdc" or "E2_missing_salt_fdc"
        val specialtyHint: String,
        val prescribedDrugId: String,
        val dispensedBrand: String,
        val dispensedStripOcr: String,
        val expectedNoteKeyword: String
    )

    private data class DuplicatePairSpec(
        val pairId: String,
        val drugId1: String,
        val drugId2: String,
        val sharedSalt: String,
        val specialtyHint: String
    )

    private data class SpecialtyTemplate(
        val slug: String,
        val displayName: String,
        val diagnoses: List<String>,
        val clinics: List<String>,
        val doctors: List<String>,
        val coreDrugIds: List<String>,
        val adjunctiveDrugIds: List<String>
    )

    private data class ExpectedMed(
        val drugId: String,
        val expectedBrandCore: String,
        val expectedDispensedBrandCore: String?, // For Bucket D
        val expectedDosage: String,
        val expectedForm: MedicationForm,
        val expectedTimes: List<ReminderTime>,
        val expectedIntervalDays: Int,
        val expectedMealTiming: MealTiming,
        val expectedBodyAreaKeywords: List<String>,
        val expectedTotalQuantity: Int?,
        val expectedDurationDays: Int?,
        val expectedIsAsNeeded: Boolean,
        val expectedStatus: VerificationStatus,
        val expectedSalts: List<String>,
        val expectConfidenceNote: Boolean = false,
        val expectDosageBackfilled: Boolean = false,
        val expectMismatchNoteKeyword: String? = null
    )

    private data class DiagnosisCase(
        val caseId: String,
        val numericId: Int,
        val specialty: SpecialtyTemplate,
        val bucket: Bucket,
        val subCase: String,
        val diagnosisText: String,
        val doctorName: String,
        val clinicName: String,
        val dateText: String,
        val rawPrescriptionText: String,
        val pharmacyBillText: String,
        val stripOcrText: String,
        val stripFrontPath: String?,
        val stripBackPath: String?,
        val expectedMeds: List<ExpectedMed>,
        val expectedDuplicateSalt: String? = null,
        val expectNoFalseDuplicateAlert: Boolean = true
    )

    private data class CaseEvaluation(
        val caseId: String,
        val specialtySlug: String,
        val bucket: Bucket,
        val subCase: String,
        val passed: Boolean,
        val crashed: Boolean,
        val latencyMicros: Long,
        val failureCodes: List<String>,
        val failureDetails: List<String>,
        val parsedMedCount: Int,
        val expectedMedCount: Int,
        val safetyAlerts: List<String>,
        val schedulerPassed: Boolean,
        val storagePassed: Boolean
    )

    // =========================================================================
    // 72 Authentic Indian Medicines Catalog
    // =========================================================================

    private val drugCatalog: List<DrugSpec> = listOf(
        // Antibiotics & Anti-infectives (12)
        DrugSpec(
            id = "cefpo_cv_325", brandA = "Cefpo CV", brandB = "Gudcef CV",
            canonicalSalts = listOf("cefpodoxime", "clavulanate"),
            stripComposition = "Cefpodoxime Proxetil 200 mg + Potassium Clavulanate 125 mg",
            dosage = "325 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = "325",
            cutStripFoil = "...PROXETIL IP 200 mg + POTASSIUM CLAVULANATE 125 mg Tablets",
            wrongStrengthDosage = "200 mg",
            wrongStrengthStripText = "CEFPO CV 100\nCefpodoxime Proxetil 100 mg + Potassium Clavulanate 62.5 mg Tablets"
        ),
        DrugSpec(
            id = "cefpo_200", brandA = "Gudcef", brandB = "Mahacef",
            canonicalSalts = listOf("cefpodoxime"),
            stripComposition = "Cefpodoxime Proxetil 200 mg",
            dosage = "200 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = "200",
            cutStripFoil = "...Cefpodoxime Proxetil Tablets IP 200 mg",
            wrongStrengthDosage = "100 mg",
            wrongStrengthStripText = "GUDCEF 100\nCefpodoxime Proxetil Tablets IP 100 mg"
        ),
        DrugSpec(
            id = "augmentin_625", brandA = "Augmentin", brandB = "Moxikind CV",
            canonicalSalts = listOf("amoxicillin", "clavulanate"),
            stripComposition = "Amoxicillin 500 mg + Potassium Clavulanate 125 mg",
            dosage = "625 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = "625",
            cutStripFoil = "...Amoxycillin Trihydrate 500 mg + Potassium Clavulanate 125 mg Tablets IP",
            wrongStrengthDosage = "375 mg",
            wrongStrengthStripText = "AUGMENTIN 375 DUO\nAmoxicillin 250 mg + Potassium Clavulanate 125 mg Tablets"
        ),
        DrugSpec(
            id = "amox_500", brandA = "Mox", brandB = "Almox",
            canonicalSalts = listOf("amoxicillin"),
            stripComposition = "Amoxicillin Trihydrate 500 mg",
            dosage = "500 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-1-1", defaultDurationDays = 5, bareStrengthNumber = "500",
            cutStripFoil = "...Amoxycillin Capsules IP 500 mg",
            wrongStrengthDosage = "250 mg",
            wrongStrengthStripText = "MOX 250\nAmoxicillin Capsules IP 250 mg"
        ),
        DrugSpec(
            id = "azithro_500", brandA = "Azithral", brandB = "Azee",
            canonicalSalts = listOf("azithromycin"),
            stripComposition = "Azithromycin Dihydrate 500 mg",
            dosage = "500 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 3, bareStrengthNumber = "500",
            cutStripFoil = "...Azithromycin Tablets IP 500 mg",
            wrongStrengthDosage = "250 mg",
            wrongStrengthStripText = "AZITHRAL 250\nAzithromycin Tablets IP 250 mg"
        ),
        DrugSpec(
            id = "cephalexin_500", brandA = "Phexin", brandB = "Sporidex",
            canonicalSalts = listOf("cephalexin"),
            stripComposition = "Cephalexin 500 mg",
            dosage = "500 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-1-1", defaultDurationDays = 5, bareStrengthNumber = "500",
            cutStripFoil = "...Cephalexin Capsules IP 500 mg",
            wrongStrengthDosage = "250 mg",
            wrongStrengthStripText = "PHEXIN 250\nCephalexin Capsules IP 250 mg"
        ),
        DrugSpec(
            id = "cefixime_200", brandA = "Taxim-O", brandB = "Zifi",
            canonicalSalts = listOf("cefixime"),
            stripComposition = "Cefixime Trihydrate 200 mg",
            dosage = "200 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = "200",
            cutStripFoil = "...Cefixime Dispersible Tablets IP 200 mg",
            wrongStrengthDosage = "100 mg",
            wrongStrengthStripText = "TAXIM-O 100\nCefixime Tablets IP 100 mg"
        ),
        DrugSpec(
            id = "ofloxacin_200", brandA = "Oflox", brandB = "Zanocin",
            canonicalSalts = listOf("ofloxacin"),
            stripComposition = "Ofloxacin 200 mg",
            dosage = "200 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = "200",
            cutStripFoil = "...Ofloxacin Tablets IP 200 mg",
            wrongStrengthDosage = "400 mg",
            wrongStrengthStripText = "OFLOX 400\nOfloxacin Tablets IP 400 mg"
        ),
        DrugSpec(
            id = "cipro_500", brandA = "Ciplox", brandB = "Cifran",
            canonicalSalts = listOf("ciprofloxacin"),
            stripComposition = "Ciprofloxacin Hydrochloride 500 mg",
            dosage = "500 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = "500",
            cutStripFoil = "...Ciprofloxacin Tablets IP 500 mg",
            wrongStrengthDosage = "250 mg",
            wrongStrengthStripText = "CIPLOX 250\nCiprofloxacin Tablets IP 250 mg"
        ),
        DrugSpec(
            id = "nitrofurantoin_100", brandA = "Niftas", brandB = "Urifast",
            canonicalSalts = listOf("nitrofurantoin"),
            stripComposition = "Nitrofurantoin 100 mg",
            dosage = "100 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.WITH_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = "100",
            cutStripFoil = "...Nitrofurantoin Sustained Release Tablets 100 mg",
            wrongStrengthDosage = "50 mg",
            wrongStrengthStripText = "NIFTAS 50\nNitrofurantoin Tablets IP 50 mg"
        ),
        DrugSpec(
            id = "doxy_100", brandA = "Doxt-SL", brandB = "Doxy-1",
            canonicalSalts = listOf("doxycycline"),
            stripComposition = "Doxycycline 100 mg",
            dosage = "100 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 7, bareStrengthNumber = "100",
            cutStripFoil = "...Doxycycline Capsules IP 100 mg"
        ),
        DrugSpec(
            id = "metronidazole_400", brandA = "Flagyl", brandB = "Metrogyl",
            canonicalSalts = listOf("metronidazole"),
            stripComposition = "Metronidazole 400 mg",
            dosage = "400 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-1-1", defaultDurationDays = 5, bareStrengthNumber = "400",
            cutStripFoil = "...Metronidazole Tablets IP 400 mg",
            wrongStrengthDosage = "200 mg",
            wrongStrengthStripText = "FLAGYL 200\nMetronidazole Tablets IP 200 mg"
        ),

        // PPIs, GERD & GI (8)
        DrugSpec(
            id = "pantop_40", brandA = "Pantrat", brandB = "Pan-40",
            canonicalSalts = listOf("pantoprazole"),
            stripComposition = "Pantoprazole Sodium 40 mg",
            dosage = "40 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.EMPTY_STOMACH,
            defaultTimesCode = "1-0-0", defaultDurationDays = 5, bareStrengthNumber = "40",
            cutStripFoil = "...Pantoprazole Gastro-Resistant Tablets IP 40 mg",
            wrongStrengthDosage = "20 mg",
            wrongStrengthStripText = "PAN-20\nPantoprazole Gastro-Resistant Tablets IP 20 mg"
        ),
        DrugSpec(
            id = "pantop_dsr", brandA = "Pantocid DSR", brandB = "Pan-D",
            canonicalSalts = listOf("pantoprazole", "domperidone"),
            stripComposition = "Pantoprazole 40 mg + Domperidone 30 mg",
            dosage = "40 mg + 30 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.EMPTY_STOMACH,
            defaultTimesCode = "1-0-0", defaultDurationDays = 10, bareStrengthNumber = null,
            cutStripFoil = "...Pantoprazole 40 mg + Domperidone 30 mg Capsules"
        ),
        DrugSpec(
            id = "omeprazole_20", brandA = "Omez", brandB = "Ocid",
            canonicalSalts = listOf("omeprazole"),
            stripComposition = "Omeprazole 20 mg",
            dosage = "20 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 10, bareStrengthNumber = "20",
            cutStripFoil = "...Omeprazole Gastro-Resistant Capsules IP 20 mg",
            wrongStrengthDosage = "40 mg",
            wrongStrengthStripText = "OMEZ 40\nOmeprazole Capsules IP 40 mg"
        ),
        DrugSpec(
            id = "rabeprazole_20", brandA = "Razo", brandB = "Rabicip",
            canonicalSalts = listOf("rabeprazole"),
            stripComposition = "Rabeprazole Sodium 20 mg",
            dosage = "20 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 14, bareStrengthNumber = "20",
            cutStripFoil = "...Rabeprazole Sodium Tablets IP 20 mg"
        ),
        DrugSpec(
            id = "razo_d", brandA = "Razo-D", brandB = "Rabicip-D",
            canonicalSalts = listOf("rabeprazole", "domperidone"),
            stripComposition = "Rabeprazole 20 mg + Domperidone 30 mg",
            dosage = "20 mg + 30 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 10, bareStrengthNumber = null,
            cutStripFoil = "...Rabeprazole 20 mg + Domperidone 30 mg Capsules"
        ),
        DrugSpec(
            id = "domstal_10", brandA = "Domstal", brandB = "Vomistop",
            canonicalSalts = listOf("domperidone"),
            stripComposition = "Domperidone 10 mg",
            dosage = "10 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-1-1", defaultDurationDays = 3, bareStrengthNumber = "10",
            cutStripFoil = "...Domperidone Tablets IP 10 mg"
        ),
        DrugSpec(
            id = "ondansetron_4", brandA = "Emeset", brandB = "Ondem",
            canonicalSalts = listOf("ondansetron"),
            stripComposition = "Ondansetron 4 mg",
            dosage = "4 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 3, bareStrengthNumber = "4",
            cutStripFoil = "...Ondansetron Orally Disintegrating Tablets IP 4 mg",
            wrongStrengthDosage = "8 mg",
            wrongStrengthStripText = "EMESET 8\nOndansetron Tablets IP 8 mg"
        ),
        DrugSpec(
            id = "udca_300", brandA = "Udiliv", brandB = "Ursocol",
            canonicalSalts = listOf("ursodeoxycholic acid"),
            stripComposition = "Ursodeoxycholic Acid 300 mg",
            dosage = "300 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 30, bareStrengthNumber = "300",
            cutStripFoil = "...Ursodeoxycholic Acid Tablets IP 300 mg"
        ),
        DrugSpec(
            id = "rifaximin_400", brandA = "Rifagut", brandB = "Rcifax",
            canonicalSalts = listOf("rifaximin"),
            stripComposition = "Rifaximin 400 mg",
            dosage = "400 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-1-1", defaultDurationDays = 7, bareStrengthNumber = "400",
            cutStripFoil = "...Rifaximin Film-Coated Tablets 400 mg"
        ),
        DrugSpec(
            id = "sucralfate_syp", brandA = "Sucrafil", brandB = "Pepsigard",
            canonicalSalts = listOf("sucralfate"),
            stripComposition = "Sucralfate 1000 mg/10 ml",
            dosage = "1000 mg/10 ml", form = MedicationForm.SYRUP, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-1-1", defaultDurationDays = 7,
            cutStripFoil = "...Sucralfate Oral Suspension USP 1000 mg/10 ml"
        ),

        // Analgesics, Antipyretics, NSAIDs & Muscle Relaxants (10)
        DrugSpec(
            id = "dolo_650", brandA = "Dolo", brandB = "Calpol",
            canonicalSalts = listOf("paracetamol"),
            stripComposition = "Paracetamol 650 mg",
            dosage = "650 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-1-1", defaultDurationDays = 3, bareStrengthNumber = "650",
            cutStripFoil = "...Paracetamol Tablets IP 650 mg",
            wrongStrengthDosage = "500 mg",
            wrongStrengthStripText = "DOLO 500\nParacetamol Tablets IP 500 mg"
        ),
        DrugSpec(
            id = "calpol_500", brandA = "Calpol", brandB = "Crocin",
            canonicalSalts = listOf("paracetamol"),
            stripComposition = "Paracetamol 500 mg",
            dosage = "500 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "PRN", defaultDurationDays = 5, bareStrengthNumber = "500",
            cutStripFoil = "...Paracetamol Tablets IP 500 mg"
        ),
        DrugSpec(
            id = "acenext_p", brandA = "Acenext-P", brandB = "Zerodol-P",
            canonicalSalts = listOf("aceclofenac", "paracetamol"),
            stripComposition = "Aceclofenac 100 mg + Paracetamol 325 mg",
            dosage = "100 mg + 325 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = null,
            cutStripFoil = "...Aceclofenac 100 mg + Paracetamol 325 mg Tablets IP"
        ),
        DrugSpec(
            id = "hifenac_p", brandA = "Hifenac-P", brandB = "Aldigesic-P",
            canonicalSalts = listOf("aceclofenac", "paracetamol"),
            stripComposition = "Aceclofenac 100 mg + Paracetamol 325 mg",
            dosage = "100 mg + 325 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5,
            cutStripFoil = "...Aceclofenac 100 mg + Paracetamol 325 mg Tablets"
        ),
        DrugSpec(
            id = "zerodol_sp", brandA = "Zerodol-SP", brandB = "Signoflam",
            canonicalSalts = listOf("aceclofenac", "paracetamol", "serratiopeptidase"),
            stripComposition = "Aceclofenac 100 mg + Paracetamol 325 mg + Serratiopeptidase 15 mg",
            dosage = "100 mg + 325 mg + 15 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5,
            cutStripFoil = "...Aceclofenac 100 mg + Paracetamol 325 mg + Serratiopeptidase 15 mg"
        ),
        DrugSpec(
            id = "combiflam", brandA = "Combiflam", brandB = "Flexon",
            canonicalSalts = listOf("ibuprofen", "paracetamol"),
            stripComposition = "Ibuprofen 400 mg + Paracetamol 325 mg",
            dosage = "400 mg + 325 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 3,
            cutStripFoil = "...Ibuprofen 400 mg + Paracetamol 325 mg Tablets IP"
        ),
        DrugSpec(
            id = "diclofenac_50", brandA = "Voveran", brandB = "Dynapar",
            canonicalSalts = listOf("diclofenac"),
            stripComposition = "Diclofenac Sodium 50 mg",
            dosage = "50 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = "50",
            cutStripFoil = "...Diclofenac Sodium Gastro-Resistant Tablets IP 50 mg",
            wrongStrengthDosage = "100 mg",
            wrongStrengthStripText = "VOVERAN SR 100\nDiclofenac Sodium Sustained Release Tablets 100 mg"
        ),
        DrugSpec(
            id = "etoricoxib_90", brandA = "Nucoxia", brandB = "Etoshine",
            canonicalSalts = listOf("etoricoxib"),
            stripComposition = "Etoricoxib 90 mg",
            dosage = "90 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 7, bareStrengthNumber = "90",
            cutStripFoil = "...Etoricoxib Film-Coated Tablets IP 90 mg",
            wrongStrengthDosage = "60 mg",
            wrongStrengthStripText = "NUCOXIA 60\nEtoricoxib Tablets IP 60 mg"
        ),
        DrugSpec(
            id = "ultracet", brandA = "Ultracet", brandB = "Tramasure Plus",
            canonicalSalts = listOf("tramadol", "paracetamol"),
            stripComposition = "Tramadol 37.5 mg + Paracetamol 325 mg",
            dosage = "37.5 mg + 325 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5,
            cutStripFoil = "...Tramadol Hydrochloride 37.5 mg + Paracetamol 325 mg Tablets"
        ),
        DrugSpec(
            id = "thiocolchicoside_4", brandA = "Myoril", brandB = "Thiospas",
            canonicalSalts = listOf("thiocolchicoside"),
            stripComposition = "Thiocolchicoside 4 mg",
            dosage = "4 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5, bareStrengthNumber = "4",
            cutStripFoil = "...Thiocolchicoside Capsules IP 4 mg",
            wrongStrengthDosage = "8 mg",
            wrongStrengthStripText = "MYORIL 8\nThiocolchicoside Capsules IP 8 mg"
        ),

        // Dermatology: Retinoids, Antifungals, Cleansers, Lotions, Topicals (10)
        DrugSpec(
            id = "isotretinoin_20", brandA = "Zitblow", brandB = "Isotroin",
            canonicalSalts = listOf("isotretinoin"),
            stripComposition = "Isotretinoin 20 mg",
            dosage = "20 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.WITH_FOOD,
            defaultTimesCode = "HS", defaultIntervalDays = 2, defaultDurationDays = 60, bareStrengthNumber = "20",
            cutStripFoil = "...Isotretinoin Soft Gelatin Capsules IP 20 mg",
            wrongStrengthDosage = "10 mg",
            wrongStrengthStripText = "ZITBLOW 10\nIsotretinoin Capsules IP 10 mg"
        ),
        DrugSpec(
            id = "tretin_0025", brandA = "Tretin", brandB = "Retino-A",
            canonicalSalts = listOf("tretinoin"),
            stripComposition = "Tretinoin 0.025% w/w",
            dosage = "0.025%", form = MedicationForm.TOPICAL, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultIntervalDays = 2, defaultDurationDays = 30, defaultBodyArea = "Face",
            cutStripFoil = "...Tretinoin Cream USP 0.025% w/w",
            wrongStrengthDosage = "0.05%",
            wrongStrengthStripText = "TRETIN 0.05%\nTretinoin Cream IP 0.05% w/w"
        ),
        DrugSpec(
            id = "clindac_a", brandA = "Clindac-A", brandB = "Acnesol",
            canonicalSalts = listOf("clindamycin"),
            stripComposition = "Clindamycin Phosphate 1% w/w",
            dosage = "1%", form = MedicationForm.TOPICAL, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-1", defaultDurationDays = 30, defaultBodyArea = "Face",
            cutStripFoil = "...Clindamycin Phosphate Gel IP 1% w/w"
        ),
        DrugSpec(
            id = "benzac_25", brandA = "Benzac", brandB = "Persol",
            canonicalSalts = listOf("benzoyl peroxide"),
            stripComposition = "Benzoyl Peroxide 2.5% w/w",
            dosage = "2.5%", form = MedicationForm.TOPICAL, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 30, defaultBodyArea = "Face",
            cutStripFoil = "...Benzoyl Peroxide Gel IP 2.5% w/w",
            wrongStrengthDosage = "5%",
            wrongStrengthStripText = "BENZAC AC 5%\nBenzoyl Peroxide Gel IP 5% w/w"
        ),
        DrugSpec(
            id = "dewsoft_lotion", brandA = "Dew Soft Lotion", brandB = "Moiz Lotion",
            canonicalSalts = listOf("gentle emollient cleanser"),
            stripComposition = "Aloe Vera + Glycerin Gentle Emollient Lotion",
            dosage = "", form = MedicationForm.LOTION, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, defaultBodyArea = "External application",
            cutStripFoil = "MOIZ LOTION\nAloe Vera & Glycerin Gentle Moisturizing Emollient"
        ),
        DrugSpec(
            id = "propysalic_soap", brandA = "Propysalic Soap", brandB = "Salibeta Soap",
            canonicalSalts = listOf("clobetasol", "salicylic acid"),
            stripComposition = "Clobetasol Propionate 0.05% + Salicylic Acid 3%",
            dosage = "0.05%", form = MedicationForm.SOAP, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "M/N", defaultDurationDays = 30, defaultBodyArea = "External application",
            cutStripFoil = "...Clobetasol Propionate 0.05% + Salicylic Acid 3% Soap"
        ),
        DrugSpec(
            id = "saslic_wash", brandA = "Saslic Face Wash", brandB = "Salicylix Wash",
            canonicalSalts = listOf("salicylic acid"),
            stripComposition = "Salicylic Acid 2% w/v",
            dosage = "2%", form = MedicationForm.SOAP, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "M/N", defaultDurationDays = 30, defaultBodyArea = "Face",
            cutStripFoil = "...Salicylic Acid Foaming Face Wash 2% w/v"
        ),
        DrugSpec(
            id = "luliconazole_1", brandA = "Lulifin", brandB = "Lulican",
            canonicalSalts = listOf("luliconazole"),
            stripComposition = "Luliconazole 1% w/w",
            dosage = "1%", form = MedicationForm.TOPICAL, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 14, defaultBodyArea = "Affected area",
            cutStripFoil = "...Luliconazole Cream IP 1% w/w"
        ),
        DrugSpec(
            id = "terbinafine_250", brandA = "Terbinaforce", brandB = "Tyza",
            canonicalSalts = listOf("terbinafine"),
            stripComposition = "Terbinafine Hydrochloride 250 mg",
            dosage = "250 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 14, bareStrengthNumber = "250",
            cutStripFoil = "...Terbinafine Tablets IP 250 mg"
        ),
        DrugSpec(
            id = "mupirocin_2", brandA = "T-Bact", brandB = "Mupimet",
            canonicalSalts = listOf("mupirocin"),
            stripComposition = "Mupirocin 2% w/w",
            dosage = "2%", form = MedicationForm.TOPICAL, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-1", defaultDurationDays = 7, defaultBodyArea = "Affected area",
            cutStripFoil = "...Mupirocin Ointment IP 2% w/w"
        ),

        // Diabetes & Endocrinology / Thyroid (6)
        DrugSpec(
            id = "metformin_500", brandA = "Glycomet", brandB = "Obimet",
            canonicalSalts = listOf("metformin"),
            stripComposition = "Metformin Hydrochloride 500 mg",
            dosage = "500 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 30, bareStrengthNumber = "500",
            cutStripFoil = "...Metformin Hydrochloride Sustained Release Tablets IP 500 mg",
            wrongStrengthDosage = "1000 mg",
            wrongStrengthStripText = "GLYCOMET 1000 SR\nMetformin Hydrochloride Tablets IP 1000 mg"
        ),
        DrugSpec(
            id = "glycomet_gp1", brandA = "Glycomet-GP 1", brandB = "Glimestar-M1",
            canonicalSalts = listOf("glimepiride", "metformin"),
            stripComposition = "Glimepiride 1 mg + Metformin 500 mg",
            dosage = "1 mg + 500 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30,
            cutStripFoil = "...Glimepiride 1 mg + Metformin Hydrochloride 500 mg Tablets"
        ),
        DrugSpec(
            id = "glimepiride_2", brandA = "Amaryl", brandB = "Glimestar",
            canonicalSalts = listOf("glimepiride"),
            stripComposition = "Glimepiride 2 mg",
            dosage = "2 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "2",
            cutStripFoil = "...Glimepiride Tablets IP 2 mg",
            wrongStrengthDosage = "4 mg",
            wrongStrengthStripText = "AMARYL 4\nGlimepiride Tablets IP 4 mg"
        ),
        DrugSpec(
            id = "sitagliptin_100", brandA = "Januvia", brandB = "Istavel",
            canonicalSalts = listOf("sitagliptin"),
            stripComposition = "Sitagliptin Phosphate 100 mg",
            dosage = "100 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "100",
            cutStripFoil = "...Sitagliptin Tablets IP 100 mg",
            wrongStrengthDosage = "50 mg",
            wrongStrengthStripText = "JANUVIA 50\nSitagliptin Tablets IP 50 mg"
        ),
        DrugSpec(
            id = "thyronorm_50", brandA = "Thyronorm", brandB = "Eltroxin",
            canonicalSalts = listOf("levothyroxine"),
            stripComposition = "Levothyroxine Sodium 50 mcg",
            dosage = "50 mcg", form = MedicationForm.TABLET, defaultMeal = MealTiming.EMPTY_STOMACH,
            defaultTimesCode = "7:00 AM", defaultDurationDays = 30,
            cutStripFoil = "...Levothyroxine Sodium Tablets IP 50 mcg",
            wrongStrengthDosage = "100 mcg",
            wrongStrengthStripText = "THYRONORM 100\nLevothyroxine Sodium Tablets IP 100 mcg"
        ),
        DrugSpec(
            id = "thyronorm_25", brandA = "Thyrox", brandB = "Eltroxin",
            canonicalSalts = listOf("levothyroxine"),
            stripComposition = "Levothyroxine Sodium 25 mcg",
            dosage = "25 mcg", form = MedicationForm.TABLET, defaultMeal = MealTiming.EMPTY_STOMACH,
            defaultTimesCode = "7:00 AM", defaultDurationDays = 30,
            cutStripFoil = "...Levothyroxine Sodium Tablets IP 25 mcg",
            wrongStrengthDosage = "75 mcg",
            wrongStrengthStripText = "THYROX 75\nLevothyroxine Sodium Tablets IP 75 mcg"
        ),

        // Cardiology & Lipids (8)
        DrugSpec(
            id = "telma_40", brandA = "Telma", brandB = "Telsar",
            canonicalSalts = listOf("telmisartan"),
            stripComposition = "Telmisartan 40 mg",
            dosage = "40 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "40",
            cutStripFoil = "...Telmisartan Tablets IP 40 mg",
            wrongStrengthDosage = "80 mg",
            wrongStrengthStripText = "TELMA 80\nTelmisartan Tablets IP 80 mg"
        ),
        DrugSpec(
            id = "telma_h", brandA = "Telma-H", brandB = "Telsar-H",
            canonicalSalts = listOf("telmisartan", "hydrochlorothiazide"),
            stripComposition = "Telmisartan 40 mg + Hydrochlorothiazide 12.5 mg",
            dosage = "40 mg + 12.5 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30,
            cutStripFoil = "...Telmisartan 40 mg + Hydrochlorothiazide 12.5 mg Tablets IP"
        ),
        DrugSpec(
            id = "telma_am", brandA = "Telma-AM", brandB = "Telsar-A",
            canonicalSalts = listOf("telmisartan", "amlodipine"),
            stripComposition = "Telmisartan 40 mg + Amlodipine 5 mg",
            dosage = "40 mg + 5 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30,
            cutStripFoil = "...Telmisartan 40 mg + Amlodipine Besilate 5 mg Tablets"
        ),
        DrugSpec(
            id = "amlong_5", brandA = "Amlong", brandB = "Stamlo",
            canonicalSalts = listOf("amlodipine"),
            stripComposition = "Amlodipine Besilate 5 mg",
            dosage = "5 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "5",
            cutStripFoil = "...Amlodipine Tablets IP 5 mg",
            wrongStrengthDosage = "10 mg",
            wrongStrengthStripText = "AMLONG 10\nAmlodipine Tablets IP 10 mg"
        ),
        DrugSpec(
            id = "atorva_10", brandA = "Atorva", brandB = "Lipvas",
            canonicalSalts = listOf("atorvastatin"),
            stripComposition = "Atorvastatin Calcium 10 mg",
            dosage = "10 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 30, bareStrengthNumber = "10",
            cutStripFoil = "...Atorvastatin Tablets IP 10 mg",
            wrongStrengthDosage = "40 mg",
            wrongStrengthStripText = "ATORVA 40\nAtorvastatin Tablets IP 40 mg"
        ),
        DrugSpec(
            id = "rosuvas_10", brandA = "Rosuvas", brandB = "Rozavel",
            canonicalSalts = listOf("rosuvastatin"),
            stripComposition = "Rosuvastatin Calcium 10 mg",
            dosage = "10 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 30, bareStrengthNumber = "10",
            cutStripFoil = "...Rosuvastatin Tablets IP 10 mg",
            wrongStrengthDosage = "20 mg",
            wrongStrengthStripText = "ROSUVAS 20\nRosuvastatin Tablets IP 20 mg"
        ),
        DrugSpec(
            id = "ecosprin_75", brandA = "Ecosprin", brandB = "Loprin",
            canonicalSalts = listOf("aspirin"),
            stripComposition = "Aspirin 75 mg",
            dosage = "75 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "75",
            cutStripFoil = "...Aspirin Gastro-Resistant Tablets IP 75 mg",
            wrongStrengthDosage = "150 mg",
            wrongStrengthStripText = "ECOSPRIN 150\nAspirin Tablets IP 150 mg"
        ),
        DrugSpec(
            id = "clopilet_75", brandA = "Clopilet", brandB = "Deplatt",
            canonicalSalts = listOf("clopidogrel"),
            stripComposition = "Clopidogrel Bisulfate 75 mg",
            dosage = "75 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "75",
            cutStripFoil = "...Clopidogrel Tablets IP 75 mg"
        ),

        // Respiratory & Allergy (7)
        DrugSpec(
            id = "montair_lc", brandA = "Montair LC", brandB = "Montek LC",
            canonicalSalts = listOf("montelukast", "levocetirizine"),
            stripComposition = "Montelukast 10 mg + Levocetirizine 5 mg",
            dosage = "10 mg + 5 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 10,
            cutStripFoil = "...Montelukast Sodium 10 mg + Levocetirizine 5 mg Tablets"
        ),
        DrugSpec(
            id = "levocet_5", brandA = "Levocet", brandB = "Teczine",
            canonicalSalts = listOf("levocetirizine"),
            stripComposition = "Levocetirizine Dihydrochloride 5 mg",
            dosage = "5 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 7, bareStrengthNumber = "5",
            cutStripFoil = "...Levocetirizine Dihydrochloride Tablets IP 5 mg",
            wrongStrengthDosage = "10 mg",
            wrongStrengthStripText = "LEVOCET 10\nLevocetirizine Tablets IP 10 mg"
        ),
        DrugSpec(
            id = "cetzine_10", brandA = "Cetzine", brandB = "Okacet",
            canonicalSalts = listOf("cetirizine"),
            stripComposition = "Cetirizine Dihydrochloride 10 mg",
            dosage = "10 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 7, bareStrengthNumber = "10",
            cutStripFoil = "...Cetirizine Hydrochloride Tablets IP 10 mg"
        ),
        DrugSpec(
            id = "bilastine_20", brandA = "Bilasure", brandB = "Bilazap",
            canonicalSalts = listOf("bilastine"),
            stripComposition = "Bilastine 20 mg",
            dosage = "20 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.EMPTY_STOMACH,
            defaultTimesCode = "1-0-0", defaultDurationDays = 14, bareStrengthNumber = "20",
            cutStripFoil = "...Bilastine Tablets 20 mg"
        ),
        DrugSpec(
            id = "fexo_120", brandA = "Allegra", brandB = "Fexova",
            canonicalSalts = listOf("fexofenadine"),
            stripComposition = "Fexofenadine Hydrochloride 120 mg",
            dosage = "120 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-0", defaultDurationDays = 10, bareStrengthNumber = "120",
            cutStripFoil = "...Fexofenadine Hydrochloride Tablets IP 120 mg",
            wrongStrengthDosage = "180 mg",
            wrongStrengthStripText = "ALLEGRA 180\nFexofenadine Tablets IP 180 mg"
        ),
        DrugSpec(
            id = "budecort_inhaler", brandA = "Budecort", brandB = "Derinide",
            canonicalSalts = listOf("budesonide"),
            stripComposition = "Budesonide 200 mcg",
            dosage = "200 mcg", form = MedicationForm.INHALER, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-1", defaultDurationDays = 30,
            cutStripFoil = "...Budesonide Inhalation IP 200 mcg Inhaler",
            wrongStrengthDosage = "100 mcg",
            wrongStrengthStripText = "BUDECORT 100 INHALER\nBudesonide Inhalation IP 100 mcg"
        ),
        DrugSpec(
            id = "asthalin_inhaler", brandA = "Asthalin", brandB = "Salbair",
            canonicalSalts = listOf("salbutamol"),
            stripComposition = "Salbutamol 100 mcg",
            dosage = "100 mcg", form = MedicationForm.INHALER, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "PRN", defaultDurationDays = 30,
            cutStripFoil = "...Salbutamol Inhalation IP 100 mcg Inhaler"
        ),

        // Pediatrics Syrups & Suspensions (4)
        DrugSpec(
            id = "para_syp_125", brandA = "Calpol", brandB = "Crocin",
            canonicalSalts = listOf("paracetamol"),
            stripComposition = "Paracetamol 125 mg/5 ml",
            dosage = "125 mg/5 ml", form = MedicationForm.SYRUP, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-1-1", defaultDurationDays = 3,
            cutStripFoil = "...Paracetamol Paediatric Oral Suspension IP 125 mg/5 ml",
            wrongStrengthDosage = "250 mg/5 ml",
            wrongStrengthStripText = "CALPOL 250\nParacetamol Paediatric Oral Suspension IP 250 mg/5 ml"
        ),
        DrugSpec(
            id = "amox_clav_syp", brandA = "Augmentin Duo", brandB = "Clavam Dry",
            canonicalSalts = listOf("amoxicillin", "clavulanate"),
            stripComposition = "Amoxicillin 200 mg/5 ml + Potassium Clavulanate 28.5 mg/5 ml",
            dosage = "200 mg/5 ml", form = MedicationForm.SYRUP, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5,
            cutStripFoil = "...Amoxycillin 200 mg/5 ml + Potassium Clavulanate 28.5 mg/5 ml Oral Suspension",
            wrongStrengthDosage = "400 mg/5 ml",
            wrongStrengthStripText = "AUGMENTIN DDS\nAmoxicillin 400 mg/5 ml + Clavulanate 57 mg/5 ml Suspension"
        ),
        DrugSpec(
            id = "azee_syp_200", brandA = "Azee", brandB = "Azithral",
            canonicalSalts = listOf("azithromycin"),
            stripComposition = "Azithromycin 200 mg/5 ml",
            dosage = "200 mg/5 ml", form = MedicationForm.SYRUP, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 3,
            cutStripFoil = "...Azithromycin Oral Suspension IP 200 mg/5 ml",
            wrongStrengthDosage = "100 mg/5 ml",
            wrongStrengthStripText = "AZEE 100 SYRUP\nAzithromycin Oral Suspension IP 100 mg/5 ml"
        ),
        DrugSpec(
            id = "ondem_syp", brandA = "Ondem", brandB = "Emeset",
            canonicalSalts = listOf("ondansetron"),
            stripComposition = "Ondansetron 2 mg/5 ml",
            dosage = "2 mg/5 ml", form = MedicationForm.SYRUP, defaultMeal = MealTiming.BEFORE_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 3,
            cutStripFoil = "...Ondansetron Oral Solution IP 2 mg/5 ml"
        ),

        // Ophthalmology & ENT Drops (4)
        DrugSpec(
            id = "moxiflox_drops", brandA = "Milflox", brandB = "Moxicip",
            canonicalSalts = listOf("moxifloxacin"),
            stripComposition = "Moxifloxacin 0.5% w/v",
            dosage = "0.5% w/v", form = MedicationForm.DROPS, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "QID", defaultDurationDays = 7, defaultBodyArea = "Both eyes",
            cutStripFoil = "...Moxifloxacin Ophthalmic Solution IP 0.5% w/v",
            wrongStrengthDosage = "0.3% w/v",
            wrongStrengthStripText = "MILFLOX 0.3%\nMoxifloxacin Eye Drops 0.3% w/v"
        ),
        DrugSpec(
            id = "cmc_drops", brandA = "Refresh Tears", brandB = "Lubistar",
            canonicalSalts = listOf("carboxymethylcellulose"),
            stripComposition = "Carboxymethylcellulose Sodium 0.5% w/v",
            dosage = "0.5% w/v", form = MedicationForm.DROPS, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-1-1", defaultDurationDays = 30, defaultBodyArea = "Both eyes",
            cutStripFoil = "...Carboxymethylcellulose Sodium Eye Drops IP 0.5% w/v",
            wrongStrengthDosage = "1% w/v",
            wrongStrengthStripText = "REFRESH LIQUIGEL 1%\nCarboxymethylcellulose Eye Drops 1% w/v"
        ),
        DrugSpec(
            id = "otrivin_drops", brandA = "Otrivin", brandB = "Nasivion",
            canonicalSalts = listOf("xylometazoline"),
            stripComposition = "Xylometazoline Hydrochloride 0.1% w/v",
            dosage = "0.1% w/v", form = MedicationForm.DROPS, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-1", defaultDurationDays = 5,
            cutStripFoil = "...Xylometazoline Nasal Drops IP 0.1% w/v",
            wrongStrengthDosage = "0.05% w/v",
            wrongStrengthStripText = "OTRIVIN PAEDIATRIC\nXylometazoline Nasal Drops IP 0.05% w/v"
        ),
        DrugSpec(
            id = "betahistine_16", brandA = "Vertin", brandB = "Betavert",
            canonicalSalts = listOf("betahistine"),
            stripComposition = "Betahistine Dihydrochloride 16 mg",
            dosage = "16 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-1", defaultDurationDays = 14, bareStrengthNumber = "16",
            cutStripFoil = "...Betahistine Tablets IP 16 mg",
            wrongStrengthDosage = "8 mg",
            wrongStrengthStripText = "VERTIN 8\nBetahistine Tablets IP 8 mg"
        ),

        // Neurology, Migraine & Psychiatry (5)
        DrugSpec(
            id = "naxdom_500", brandA = "Naxdom", brandB = "Napra-D",
            canonicalSalts = listOf("naproxen", "domperidone"),
            stripComposition = "Naproxen 500 mg + Domperidone 10 mg",
            dosage = "500 mg + 10 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "PRN", defaultDurationDays = 10, bareStrengthNumber = "500",
            cutStripFoil = "...Naproxen Sodium 500 mg + Domperidone 10 mg Tablets"
        ),
        DrugSpec(
            id = "pregabalin_75", brandA = "Pregalin", brandB = "Lyrica",
            canonicalSalts = listOf("pregabalin"),
            stripComposition = "Pregabalin 75 mg",
            dosage = "75 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 30, bareStrengthNumber = "75",
            cutStripFoil = "...Pregabalin Capsules IP 75 mg",
            wrongStrengthDosage = "150 mg",
            wrongStrengthStripText = "PREGALIN 150\nPregabalin Capsules IP 150 mg"
        ),
        DrugSpec(
            id = "amitriptyline_10", brandA = "Tryptomer", brandB = "Amitone",
            canonicalSalts = listOf("amitriptyline"),
            stripComposition = "Amitriptyline Hydrochloride 10 mg",
            dosage = "10 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 30, bareStrengthNumber = "10",
            cutStripFoil = "...Amitriptyline Tablets IP 10 mg",
            wrongStrengthDosage = "25 mg",
            wrongStrengthStripText = "TRYPTOMER 25\nAmitriptyline Tablets IP 25 mg"
        ),
        DrugSpec(
            id = "escitalopram_10", brandA = "Nexito", brandB = "Cipralex",
            canonicalSalts = listOf("escitalopram"),
            stripComposition = "Escitalopram Oxalate 10 mg",
            dosage = "10 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "10",
            cutStripFoil = "...Escitalopram Tablets IP 10 mg",
            wrongStrengthDosage = "20 mg",
            wrongStrengthStripText = "NEXITO 20\nEscitalopram Tablets IP 20 mg"
        ),
        DrugSpec(
            id = "clonazepam_05", brandA = "Clonotril", brandB = "Petril",
            canonicalSalts = listOf("clonazepam"),
            stripComposition = "Clonazepam 0.5 mg",
            dosage = "0.5 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "HS", defaultDurationDays = 14,
            cutStripFoil = "...Clonazepam Tablets IP 0.5 mg",
            wrongStrengthDosage = "1 mg",
            wrongStrengthStripText = "CLONOTRIL 1\nClonazepam Tablets IP 1 mg"
        ),

        // Hematology, Gynecology, Vitamins, Urology & Rheumatology (10)
        DrugSpec(
            id = "vitd3_60k", brandA = "Uprise-D3", brandB = "Calcirol",
            canonicalSalts = listOf("cholecalciferol"),
            stripComposition = "Cholecalciferol 60000 IU",
            dosage = "60000 IU", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultIntervalDays = 7, defaultDurationDays = 56,
            cutStripFoil = "...Cholecalciferol Soft Gelatin Capsules 60000 IU"
        ),
        DrugSpec(
            id = "iron_folic", brandA = "Orofer-XT", brandB = "Autrin",
            canonicalSalts = listOf("ferrous ascorbate", "folic acid"),
            stripComposition = "Ferrous Ascorbate 100 mg + Folic Acid 1.5 mg",
            dosage = "100 mg + 1.5 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30,
            cutStripFoil = "...Ferrous Ascorbate 100 mg + Folic Acid 1.5 mg Tablets"
        ),
        DrugSpec(
            id = "b12_1500", brandA = "Methycobal", brandB = "Nurokind",
            canonicalSalts = listOf("methylcobalamin"),
            stripComposition = "Methylcobalamin 1500 mcg",
            dosage = "1500 mcg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30,
            cutStripFoil = "...Methylcobalamin Tablets 1500 mcg",
            wrongStrengthDosage = "500 mcg",
            wrongStrengthStripText = "METHYCOBAL 500\nMethylcobalamin Tablets 500 mcg"
        ),
        DrugSpec(
            id = "calcium_d3", brandA = "Shelcal", brandB = "Gemcal",
            canonicalSalts = listOf("calcium", "cholecalciferol"),
            stripComposition = "Calcium 500 mg + Cholecalciferol 250 IU",
            dosage = "500 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "500",
            cutStripFoil = "...Elemental Calcium 500 mg + Vitamin D3 250 IU Tablets"
        ),
        DrugSpec(
            id = "folic_5", brandA = "Folvite", brandB = "Fol-5",
            canonicalSalts = listOf("folic acid"),
            stripComposition = "Folic Acid 5 mg",
            dosage = "5 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "5",
            cutStripFoil = "...Folic Acid Tablets IP 5 mg"
        ),
        DrugSpec(
            id = "tamsulosin_04", brandA = "Urimax", brandB = "Veltam",
            canonicalSalts = listOf("tamsulosin"),
            stripComposition = "Tamsulosin Hydrochloride 0.4 mg",
            dosage = "0.4 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "HS", defaultDurationDays = 30,
            cutStripFoil = "...Tamsulosin Hydrochloride Modified Release Capsules 0.4 mg",
            wrongStrengthDosage = "0.2 mg",
            wrongStrengthStripText = "URIMAX 0.2\nTamsulosin Capsules 0.2 mg"
        ),
        DrugSpec(
            id = "febuxostat_40", brandA = "Febustat", brandB = "Zurig",
            canonicalSalts = listOf("febuxostat"),
            stripComposition = "Febuxostat 40 mg",
            dosage = "40 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.ANYTIME,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "40",
            cutStripFoil = "...Febuxostat Tablets IP 40 mg",
            wrongStrengthDosage = "80 mg",
            wrongStrengthStripText = "FEBUSTAT 80\nFebuxostat Tablets IP 80 mg"
        ),
        DrugSpec(
            id = "deflazacort_6", brandA = "Defcort", brandB = "Enzocort",
            canonicalSalts = listOf("deflazacort"),
            stripComposition = "Deflazacort 6 mg",
            dosage = "6 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 7, bareStrengthNumber = "6",
            cutStripFoil = "...Deflazacort Tablets 6 mg",
            wrongStrengthDosage = "12 mg",
            wrongStrengthStripText = "DEFCORT 12\nDeflazacort Tablets 12 mg"
        ),
        DrugSpec(
            id = "tranexamic_500", brandA = "Pause", brandB = "Texakind",
            canonicalSalts = listOf("tranexamic acid"),
            stripComposition = "Tranexamic Acid 500 mg",
            dosage = "500 mg", form = MedicationForm.TABLET, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-1-1", defaultDurationDays = 5, bareStrengthNumber = "500",
            cutStripFoil = "...Tranexamic Acid Tablets IP 500 mg"
        ),
        DrugSpec(
            id = "duloxetine_20", brandA = "Duzela", brandB = "Symbal",
            canonicalSalts = listOf("duloxetine"),
            stripComposition = "Duloxetine 20 mg",
            dosage = "20 mg", form = MedicationForm.CAPSULE, defaultMeal = MealTiming.AFTER_FOOD,
            defaultTimesCode = "1-0-0", defaultDurationDays = 30, bareStrengthNumber = "20",
            cutStripFoil = "...Duloxetine Gastro-Resistant Capsules IP 20 mg",
            wrongStrengthDosage = "30 mg",
            wrongStrengthStripText = "DUZELA 30\nDuloxetine Capsules IP 30 mg"
        )
    )

    private val drugsById: Map<String, DrugSpec> = drugCatalog.associateBy { it.id }

    // =========================================================================
    // 26 Authentic Indian Clinical Specialties
    // =========================================================================

    private val specialties: List<SpecialtyTemplate> = listOf(
        SpecialtyTemplate(
            slug = "01_general_medicine_fever",
            displayName = "General Medicine — Acute Febrile Illness",
            diagnoses = listOf("Viral fever with myalgia", "Acute febrile illness", "Enteric fever workup", "High grade fever & body ache"),
            clinics = listOf("Apollo Family Care Clinic, Hyderabad", "Manipal Neighborhood Clinic, Bengaluru", "Fortis Primary Care Centre, Pune"),
            doctors = listOf("Dr. Rajesh Kumar", "Dr. Ananya Deshmukh", "Dr. Suresh Babu"),
            coreDrugIds = listOf("dolo_650", "pantop_40", "cefpo_cv_325", "ondansetron_4"),
            adjunctiveDrugIds = listOf("calpol_500", "azithro_500", "cefixime_200")
        ),
        SpecialtyTemplate(
            slug = "02_infectious_disease_respiratory",
            displayName = "Infectious Disease — URTI & Pharyngitis",
            diagnoses = listOf("Acute bacterial pharyngitis", "Upper respiratory tract infection (URTI)", "Acute bronchitis", "Bacterial tonsillitis"),
            clinics = listOf("Max Respiratory & Fever Clinic, Delhi", "KIMS Outpatient Centre, Secunderabad", "Aster Clinic, Kochi"),
            doctors = listOf("Dr. Vikram Rao", "Dr. Kavitha Subramanian", "Dr. Nikhil Joshi"),
            coreDrugIds = listOf("augmentin_625", "azithro_500", "cefpo_cv_325", "montair_lc"),
            adjunctiveDrugIds = listOf("dolo_650", "pantop_40", "levocet_5")
        ),
        SpecialtyTemplate(
            slug = "03_gastroenterology_gerd",
            displayName = "Gastroenterology — GERD & Acid Peptic Disease",
            diagnoses = listOf("GERD with reflux esophagitis", "Acute gastritis", "Acid peptic disease", "Functional dyspepsia"),
            clinics = listOf("AIG Gastro Outpatient Clinic, Hyderabad", "Medanta GI Care Centre, Gurugram", "MIOT Gastro Clinic, Chennai"),
            doctors = listOf("Dr. Nageshwar Reddy", "Dr. Pallavi Kulkarni", "Dr. Arvind Menon"),
            coreDrugIds = listOf("pantop_40", "pantop_dsr", "rabeprazole_20", "omeprazole_20"),
            adjunctiveDrugIds = listOf("sucralfate_syp", "domstal_10", "ondansetron_4")
        ),
        SpecialtyTemplate(
            slug = "04_dermatology_acne",
            displayName = "Dermatology — Acne Vulgaris",
            diagnoses = listOf("Acne vulgaris Grade III", "Nodulocystic acne", "Comedonal acne face & back", "Inflammatory acne"),
            clinics = listOf("Oliva Skin & Hair Clinic, Hyderabad", "Kaya Dermatology Centre, Mumbai", "Cutis Skin Care Clinic, Bengaluru"),
            doctors = listOf("Dr. Meera Nair", "Dr. Shreya Chatterjee", "Dr. Rohan Kapoor"),
            coreDrugIds = listOf("isotretinoin_20", "tretin_0025", "clindac_a", "dewsoft_lotion"),
            adjunctiveDrugIds = listOf("benzac_25", "propysalic_soap", "saslic_wash", "doxy_100")
        ),
        SpecialtyTemplate(
            slug = "05_dermatology_fungal_eczema",
            displayName = "Dermatology — Tinea & Dermatitis",
            diagnoses = listOf("Tinea corporis", "Seborrheic dermatitis", "Atopic eczema flare", "Psoriasis vulgaris"),
            clinics = listOf("Vcare Dermatology Clinic, Chennai", "DermaOne Skin Hospital, Ahmedabad", "SkinCraft Clinic, Bengaluru"),
            doctors = listOf("Dr. Divya Krishnan", "Dr. Manish Malhotra", "Dr. Sonal Gupta"),
            coreDrugIds = listOf("luliconazole_1", "terbinafine_250", "propysalic_soap", "levocet_5"),
            adjunctiveDrugIds = listOf("dewsoft_lotion", "mupirocin_2", "cetzine_10")
        ),
        SpecialtyTemplate(
            slug = "06_orthopedics_musculoskeletal",
            displayName = "Orthopedics — Spine & Joint Pain",
            diagnoses = listOf("Acute low back pain", "Osteoarthritis right knee", "Cervical spondylosis", "Lumbar muscle spasm"),
            clinics = listOf("Sunshine Bone & Joint Institute, Hyderabad", "HOSMAT Ortho Clinic, Bengaluru", "Sancheti Ortho OPD, Pune"),
            doctors = listOf("Dr. Praveen Varma", "Dr. Sanjay Patwardhan", "Dr. Harish Shetty"),
            coreDrugIds = listOf("acenext_p", "zerodol_sp", "thiocolchicoside_4", "pantop_40"),
            adjunctiveDrugIds = listOf("diclofenac_50", "calcium_d3", "vitd3_60k", "etoricoxib_90")
        ),
        SpecialtyTemplate(
            slug = "07_endocrinology_diabetes",
            displayName = "Endocrinology — Type 2 Diabetes Mellitus",
            diagnoses = listOf("Type 2 diabetes mellitus", "Uncontrolled T2DM with neuropathy", "Post-prandial hyperglycemia", "Newly diagnosed T2DM"),
            clinics = listOf("Dr. Mohan's Diabetes Specialities Centre, Chennai", "Idea Clinics Diabetes Care, Hyderabad", "Chellaram Diabetes Institute, Pune"),
            doctors = listOf("Dr. Viswanathan Mohan", "Dr. Ramesh Chandra", "Dr. Deepika Agarwal"),
            coreDrugIds = listOf("metformin_500", "glimepiride_2", "sitagliptin_100", "b12_1500"),
            adjunctiveDrugIds = listOf("glycomet_gp1", "atorva_10", "pregabalin_75")
        ),
        SpecialtyTemplate(
            slug = "08_endocrinology_thyroid",
            displayName = "Endocrinology — Hypothyroidism",
            diagnoses = listOf("Primary hypothyroidism", "Subclinical hypothyroidism", "Hashimoto thyroiditis", "Post-partum hypothyroidism"),
            clinics = listOf("EndoCare Thyroid Clinic, Bengaluru", "ThyroPlus Endocrine Centre, Mumbai", "KIMS Endocrine OPD, Hyderabad"),
            doctors = listOf("Dr. Shalini Verma", "Dr. Ashwin Gokhale", "Dr. Padma Latha"),
            coreDrugIds = listOf("thyronorm_50", "thyronorm_25", "vitd3_60k", "calcium_d3"),
            adjunctiveDrugIds = listOf("b12_1500", "iron_folic")
        ),
        SpecialtyTemplate(
            slug = "09_cardiology_hypertension",
            displayName = "Cardiology — Hypertension & CAD Prevention",
            diagnoses = listOf("Essential hypertension Stage 2", "Hypertension with dyslipidemia", "Coronary artery disease follow-up", "Uncontrolled systolic HTN"),
            clinics = listOf("Narayana Heart Centre, Bengaluru", "CARE Cardiac Outpatient Clinic, Hyderabad", "Asian Heart Clinic, Mumbai"),
            doctors = listOf("Dr. Devi Prasad", "Dr. Karthikeya Sharma", "Dr. Nandini Iyer"),
            coreDrugIds = listOf("telma_40", "amlong_5", "atorva_10", "ecosprin_75"),
            adjunctiveDrugIds = listOf("telma_h", "clopilet_75", "rosuvas_10")
        ),
        SpecialtyTemplate(
            slug = "10_pulmonology_asthma_allergy",
            displayName = "Pulmonology — Asthma & Allergic Rhinitis",
            diagnoses = listOf("Allergic rhinitis", "Persistent bronchial asthma", "Seasonal allergic wheeze", "Post-viral reactive airway"),
            clinics = listOf("Yashoda Chest & Allergy Clinic, Hyderabad", "Manipal Pulmonology OPD, Bengaluru", "Breach Candy Chest Clinic, Mumbai"),
            doctors = listOf("Dr. Sandeep Nayar", "Dr. Aparna Jindal", "Dr. Vivek Nangia"),
            coreDrugIds = listOf("montair_lc", "budecort_inhaler", "asthalin_inhaler", "fexo_120"),
            adjunctiveDrugIds = listOf("levocet_5", "deflazacort_6", "azithro_500")
        ),
        SpecialtyTemplate(
            slug = "11_pediatrics_febrile_respiratory",
            displayName = "Pediatrics — Febrile URTI & Otitis",
            diagnoses = listOf("Pediatric acute viral fever", "Pediatric acute otitis media", "Pediatric bacterial tonsillitis", "Pediatric acute gastroenteritis"),
            clinics = listOf("Rainbow Children's Clinic, Hyderabad", "Cloudnine Pediatrics OPD, Bengaluru", "Surya Children's Hospital, Mumbai"),
            doctors = listOf("Dr. Sunita Deshpande", "Dr. Raghu Ram", "Dr. Meghna Shah"),
            coreDrugIds = listOf("para_syp_125", "amox_clav_syp", "azee_syp_200", "ondem_syp"),
            adjunctiveDrugIds = listOf("otrivin_drops")
        ),
        SpecialtyTemplate(
            slug = "12_ophthalmology",
            displayName = "Ophthalmology — Conjunctivitis & Dry Eye",
            diagnoses = listOf("Acute bacterial conjunctivitis", "Computer vision dry eye syndrome", "Allergic conjunctivitis", "Post-cataract eye care"),
            clinics = listOf("LV Prasad Eye Care Centre, Hyderabad", "Sankara Nethralaya OPD, Chennai", "Narayana Nethralaya, Bengaluru"),
            doctors = listOf("Dr. Bhaskar Rao", "Dr. Revathi Narayanan", "Dr. Rohit Shetty"),
            coreDrugIds = listOf("moxiflox_drops", "cmc_drops", "fexo_120", "dolo_650"),
            adjunctiveDrugIds = listOf("cetzine_10", "deflazacort_6")
        ),
        SpecialtyTemplate(
            slug = "13_ent_otolaryngology",
            displayName = "ENT — Sinusitis, Tonsillitis & Vertigo",
            diagnoses = listOf("Acute bacterial sinusitis", "Benign paroxysmal positional vertigo", "Acute suppurative otitis media", "Chronic allergic rhinosinusitis"),
            clinics = listOf("ENT Care Speciality Clinic, Hyderabad", "Vikram ENT Hospital, Coimbatore", "Apollo Spectra ENT OPD, Delhi"),
            doctors = listOf("Dr. Srinivas Kishore", "Dr. Madhuri Gokhale", "Dr. K. Rajagopal"),
            coreDrugIds = listOf("augmentin_625", "otrivin_drops", "betahistine_16", "montair_lc"),
            adjunctiveDrugIds = listOf("acenext_p", "pantop_40", "cefpo_200")
        ),
        SpecialtyTemplate(
            slug = "14_neurology_migraine_headache",
            displayName = "Neurology — Migraine & Neuropathy",
            diagnoses = listOf("Migraine without aura", "Chronic tension-type headache", "Peripheral neuropathy", "Cervicogenic headache"),
            clinics = listOf("NIMHANS Neuro Outpatient, Bengaluru", "KIMS Neurosciences Clinic, Hyderabad", "Kokilaben Neuro OPD, Mumbai"),
            doctors = listOf("Dr. Subhash Kaul", "Dr. Lakshmi Narasimhan", "Dr. Pradeep Tiwari"),
            coreDrugIds = listOf("naxdom_500", "amitriptyline_10", "pregabalin_75", "b12_1500"),
            adjunctiveDrugIds = listOf("pantop_40", "dolo_650")
        ),
        SpecialtyTemplate(
            slug = "15_gynecology_obstetrics",
            displayName = "Gynecology — Anemia, Menorrhagia & Antenatal",
            diagnoses = listOf("Iron deficiency anemia", "Abnormal uterine bleeding", "Antenatal nutritional supplementation", "Dysmenorrhea"),
            clinics = listOf("Fernandez Women's Clinic, Hyderabad", "Cloudnine Gynecology OPD, Pune", "Motherhood Women's Care, Bengaluru"),
            doctors = listOf("Dr. Evita Fernandez", "Dr. Anjali Tendulkar", "Dr. Rekha Sundaram"),
            coreDrugIds = listOf("iron_folic", "calcium_d3", "vitd3_60k", "folic_5"),
            adjunctiveDrugIds = listOf("tranexamic_500", "pantop_40", "b12_1500")
        ),
        SpecialtyTemplate(
            slug = "16_urology_nephrology",
            displayName = "Urology — UTI & BPH",
            diagnoses = listOf("Uncomplicated urinary tract infection (UTI)", "Benign prostatic hyperplasia (BPH)", "Recurrent cystitis", "Ureteric colic follow-up"),
            clinics = listOf("AINU Urology Clinic, Hyderabad", "NU Hospitals Urology OPD, Bengaluru", "Muljibhai Patel Urological Clinic, Nadiad"),
            doctors = listOf("Dr. Mallikarjuna Reddy", "Dr. Prasanna Venkatesh", "Dr. Mahesh Desai"),
            coreDrugIds = listOf("nitrofurantoin_100", "cipro_500", "tamsulosin_04", "ofloxacin_200"),
            adjunctiveDrugIds = listOf("dolo_650", "pantop_40")
        ),
        SpecialtyTemplate(
            slug = "17_psychiatry_sleep",
            displayName = "Psychiatry — Anxiety, Depression & Sleep",
            diagnoses = listOf("Generalized anxiety disorder", "Mild depressive episode", "Acute insomnia", "Panic disorder follow-up"),
            clinics = listOf("MindSpace Psychiatry Clinic, Bengaluru", "Asha Mental Health Centre, Hyderabad", "Masina Mind Care OPD, Mumbai"),
            doctors = listOf("Dr. Shyam Bhat", "Dr. Soumya Chatterjee", "Dr. Harish Shetty"),
            coreDrugIds = listOf("escitalopram_10", "clonazepam_05", "amitriptyline_10", "duloxetine_20"),
            adjunctiveDrugIds = listOf("b12_1500", "vitd3_60k")
        ),
        SpecialtyTemplate(
            slug = "18_dentistry_oral",
            displayName = "Dentistry — Dental Abscess & Extraction",
            diagnoses = listOf("Periapical dental abscess", "Post wisdom-tooth extraction care", "Acute periodontitis", "Pulpitis pain management"),
            clinics = listOf("Clove Dental Clinic, Delhi", "FMS International Dental Centre, Hyderabad", "Sabka Dentist OPD, Mumbai"),
            doctors = listOf("Dr. Parthasarathi Reddy", "Dr. Neha Kapoor", "Dr. Siddharth Jain"),
            coreDrugIds = listOf("augmentin_625", "metronidazole_400", "zerodol_sp", "pantop_40"),
            adjunctiveDrugIds = listOf("acenext_p", "amox_500", "dolo_650")
        ),
        SpecialtyTemplate(
            slug = "19_rheumatology_gout",
            displayName = "Rheumatology — Gout & Inflammatory Arthritis",
            diagnoses = listOf("Hyperuricemia with gout flare", "Early rheumatoid arthritis", "Ankylosing spondylitis flare", "Inflammatory polyarthralgia"),
            clinics = listOf("NIMS Rheumatology OPD, Hyderabad", "ChanRe Rheumatology Clinic, Bengaluru", "Hinduja Arthritis Clinic, Mumbai"),
            doctors = listOf("Dr. Liza Rajasekhar", "Dr. Chandrashekara S", "Dr. Rohini Handa"),
            coreDrugIds = listOf("febuxostat_40", "etoricoxib_90", "deflazacort_6", "pantop_40"),
            adjunctiveDrugIds = listOf("calcium_d3", "vitd3_60k", "folic_5")
        ),
        SpecialtyTemplate(
            slug = "20_hematology_nutrition",
            displayName = "Hematology & Nutrition — Vitamin D3 & B12 Deficiency",
            diagnoses = listOf("Severe Vitamin D3 deficiency", "Megaloblastic anemia (B12 deficiency)", "Combined nutritional anemia", "Post-viral fatigue & deficiency"),
            clinics = listOf("Apollo Preventive Health Clinic, Chennai", "Sahyadri Hematology OPD, Pune", "Manipal Wellness Centre, Bengaluru"),
            doctors = listOf("Dr. Revathi Raj", "Dr. Abhay Bhave", "Dr. Swati Joshi"),
            coreDrugIds = listOf("vitd3_60k", "b12_1500", "iron_folic", "folic_5"),
            adjunctiveDrugIds = listOf("calcium_d3")
        ),
        SpecialtyTemplate(
            slug = "21_hepatology_gi_motility",
            displayName = "Hepatology & GI Motility — NAFLD & IBS",
            diagnoses = listOf("Non-alcoholic fatty liver disease (NAFLD)", "Irritable bowel syndrome (IBS-D)", "Acute bacterial gastroenteritis", "Gallbladder sludge"),
            clinics = listOf("ILBS Liver Outpatient Clinic, Delhi", "Global Liver & GI Care, Hyderabad", "Rela Institute Hepatology OPD, Chennai"),
            doctors = listOf("Dr. Shiv Sarin", "Dr. Mohamed Rela", "Dr. Anand Kulkarni"),
            coreDrugIds = listOf("udca_300", "rifaximin_400", "rabeprazole_20", "ofloxacin_200"),
            adjunctiveDrugIds = listOf("ondansetron_4", "metronidazole_400")
        ),
        SpecialtyTemplate(
            slug = "22_allergy_immunology",
            displayName = "Allergy & Immunology — Chronic Urticaria",
            diagnoses = listOf("Chronic spontaneous urticaria", "Allergic contact dermatitis", "Seasonal hay fever", "Food allergy skin rash"),
            clinics = listOf("Allergy & Asthma Care Centre, Bengaluru", "Breathing & Allergy Clinic, Mumbai", "Apollo Allergy OPD, Hyderabad"),
            doctors = listOf("Dr. Wiqar Shaikh", "Dr. Sowmya Nagarajan", "Dr. K. Sundar"),
            coreDrugIds = listOf("bilastine_20", "fexo_120", "levocet_5", "cetzine_10"),
            adjunctiveDrugIds = listOf("deflazacort_6", "dewsoft_lotion", "montair_lc")
        ),
        SpecialtyTemplate(
            slug = "23_geriatrics_multimorbidity",
            displayName = "Geriatrics — Polypharmacy Chronic Care",
            diagnoses = listOf("Elderly HTN + T2DM + Dyslipidemia", "Geriatric OA + HTN + GERD", "Senior cardiac + thyroid follow-up", "Chronic metabolic multimorbidity"),
            clinics = listOf("Apollo Elder Care Clinic, Chennai", "KIMS Geriatric Medicine OPD, Hyderabad", "Manipal Senior Care Centre, Bengaluru"),
            doctors = listOf("Dr. V. S. Natarajan", "Dr. Meenakshi Menon", "Dr. Girish Rao"),
            coreDrugIds = listOf("telma_40", "metformin_500", "atorva_10", "ecosprin_75"),
            adjunctiveDrugIds = listOf("pantop_40", "calcium_d3", "thyronorm_50", "tamsulosin_04")
        ),
        SpecialtyTemplate(
            slug = "24_post_operative_surgical",
            displayName = "Post-Operative Surgical Care",
            diagnoses = listOf("Post-laparoscopic cholecystectomy care", "Post-hernia repair discharge Rx", "Surgical wound prophylaxis", "Post-orthopedic arthroscopy recovery"),
            clinics = listOf("Yashoda Surgical Outpatient, Hyderabad", "Fortis General Surgery OPD, Bengaluru", "Ruby Hall Surgical Clinic, Pune"),
            doctors = listOf("Dr. Raghavendra Rao", "Dr. Ajay Bhandarwar", "Dr. Pradeep Chowbey"),
            coreDrugIds = listOf("cefpo_cv_325", "zerodol_sp", "pantop_40", "mupirocin_2"),
            adjunctiveDrugIds = listOf("cephalexin_500", "cefixime_200", "ondansetron_4")
        ),
        SpecialtyTemplate(
            slug = "25_preventive_metabolic",
            displayName = "Preventive Cardiology & Metabolic Health",
            diagnoses = listOf("Isolated hypercholesterolemia", "Metabolic syndrome", "Pre-diabetes with dyslipidemia", "Primary cardiovascular prevention"),
            clinics = listOf("Max Preventive Heart Clinic, Delhi", "Apollo ProHealth Centre, Hyderabad", "Hinduja Metabolic OPD, Mumbai"),
            doctors = listOf("Dr. Ashok Seth", "Dr. Preeti Sharma", "Dr. Sanjay Kalra"),
            coreDrugIds = listOf("rosuvas_10", "metformin_500", "ecosprin_75", "vitd3_60k"),
            adjunctiveDrugIds = listOf("atorva_10", "telma_40", "b12_1500")
        ),
        SpecialtyTemplate(
            slug = "26_pain_palliative_sports",
            displayName = "Sports Medicine & Chronic Pain",
            diagnoses = listOf("Acute ankle ligament sprain", "Lumbar radiculopathy (sciatica)", "Fibromyalgia pain", "Rotator cuff tendinitis"),
            clinics = listOf("SPARRC Sports Medicine Clinic, Chennai", "Apollo Pain Clinic, Hyderabad", "Kokilaben Sports Rehab OPD, Mumbai"),
            doctors = listOf("Dr. Kannan Pugazhendi", "Dr. Dinshaw Pardiwala", "Dr. Anurag Aggarwal"),
            coreDrugIds = listOf("diclofenac_50", "thiocolchicoside_4", "pregabalin_75", "duloxetine_20"),
            adjunctiveDrugIds = listOf("ultracet", "pantop_40", "etoricoxib_90")
        )
    )

    // =========================================================================
    // Bucket E: FDC Extra-Salt & Missing-Salt Traps
    // =========================================================================

    private val fdcTraps: List<FdcTrapSpec> = listOf(
        // E1: Extra active salt added by pharmacy (Rx prescribed single/2-salt drug, pharmacy gave FDC with extra salt!)
        FdcTrapSpec(
            trapId = "e1_pantop_to_pand", subType = "E1_extra_salt_fdc",
            specialtyHint = "03_gastroenterology_gerd",
            prescribedDrugId = "pantop_40",
            dispensedBrand = "PAN-D",
            dispensedStripOcr = "PAN-D\nPantoprazole 40 mg + Domperidone 30 mg Capsules",
            expectedNoteKeyword = "domperidone"
        ),
        FdcTrapSpec(
            trapId = "e1_telma_to_telmah", subType = "E1_extra_salt_fdc",
            specialtyHint = "09_cardiology_hypertension",
            prescribedDrugId = "telma_40",
            dispensedBrand = "TELMA-H",
            dispensedStripOcr = "TELMA-H\nTelmisartan 40 mg + Hydrochlorothiazide 12.5 mg Tablets IP",
            expectedNoteKeyword = "hydrochlorothiazide"
        ),
        FdcTrapSpec(
            trapId = "e1_telma_to_telmaam", subType = "E1_extra_salt_fdc",
            specialtyHint = "09_cardiology_hypertension",
            prescribedDrugId = "telma_40",
            dispensedBrand = "TELMA-AM",
            dispensedStripOcr = "TELMA-AM\nTelmisartan 40 mg + Amlodipine 5 mg Tablets IP",
            expectedNoteKeyword = "amlodipine"
        ),
        FdcTrapSpec(
            trapId = "e1_metformin_to_gp1", subType = "E1_extra_salt_fdc",
            specialtyHint = "07_endocrinology_diabetes",
            prescribedDrugId = "metformin_500",
            dispensedBrand = "GLYCOMET-GP 1",
            dispensedStripOcr = "GLYCOMET-GP 1\nGlimepiride 1 mg + Metformin Hydrochloride 500 mg Tablets",
            expectedNoteKeyword = "glimepiride"
        ),
        FdcTrapSpec(
            trapId = "e1_acenextp_to_zerodolsp", subType = "E1_extra_salt_fdc",
            specialtyHint = "06_orthopedics_musculoskeletal",
            prescribedDrugId = "acenext_p",
            dispensedBrand = "ZERODOL-SP",
            dispensedStripOcr = "ZERODOL-SP\nAceclofenac 100 mg + Paracetamol 325 mg + Serratiopeptidase 15 mg Tablets",
            expectedNoteKeyword = "serratiopeptidase"
        ),
        FdcTrapSpec(
            trapId = "e1_amox_to_augmentin", subType = "E1_extra_salt_fdc",
            specialtyHint = "02_infectious_disease_respiratory",
            prescribedDrugId = "amox_500",
            dispensedBrand = "AUGMENTIN 625",
            dispensedStripOcr = "AUGMENTIN 625 DUO\nAmoxicillin 500 mg + Potassium Clavulanate 125 mg Tablets",
            expectedNoteKeyword = "clavulanate"
        ),
        FdcTrapSpec(
            trapId = "e1_cefpo_to_cefpocv", subType = "E1_extra_salt_fdc",
            specialtyHint = "01_general_medicine_fever",
            prescribedDrugId = "cefpo_200",
            dispensedBrand = "GUDCEF CV",
            dispensedStripOcr = "GUDCEF CV 325\nCefpodoxime Proxetil 200 mg + Potassium Clavulanate 125 mg Tablets",
            expectedNoteKeyword = "clavulanate"
        ),
        FdcTrapSpec(
            trapId = "e1_rabe_to_razod", subType = "E1_extra_salt_fdc",
            specialtyHint = "03_gastroenterology_gerd",
            prescribedDrugId = "rabeprazole_20",
            dispensedBrand = "RAZO-D",
            dispensedStripOcr = "RAZO-D\nRabeprazole 20 mg + Domperidone 30 mg Capsules",
            expectedNoteKeyword = "domperidone"
        ),

        // E2: Missing active salt (Rx prescribed FDC, pharmacy gave plain single-salt tablet!)
        FdcTrapSpec(
            trapId = "e2_cefpocv_to_cefpo", subType = "E2_missing_salt_fdc",
            specialtyHint = "01_general_medicine_fever",
            prescribedDrugId = "cefpo_cv_325",
            dispensedBrand = "GUDCEF 200",
            dispensedStripOcr = "GUDCEF 200\nCefpodoxime Proxetil Tablets IP 200 mg",
            expectedNoteKeyword = "clavulanate"
        ),
        FdcTrapSpec(
            trapId = "e2_augmentin_to_amox", subType = "E2_missing_salt_fdc",
            specialtyHint = "02_infectious_disease_respiratory",
            prescribedDrugId = "augmentin_625",
            dispensedBrand = "MOX 500",
            dispensedStripOcr = "MOX 500\nAmoxicillin Capsules IP 500 mg",
            expectedNoteKeyword = "clavulanate"
        ),
        FdcTrapSpec(
            trapId = "e2_pand_to_pan40", subType = "E2_missing_salt_fdc",
            specialtyHint = "03_gastroenterology_gerd",
            prescribedDrugId = "pantop_dsr",
            dispensedBrand = "PAN-40",
            dispensedStripOcr = "PAN-40\nPantoprazole Gastro-Resistant Tablets IP 40 mg",
            expectedNoteKeyword = "domperidone"
        ),
        FdcTrapSpec(
            trapId = "e2_telmah_to_telma", subType = "E2_missing_salt_fdc",
            specialtyHint = "09_cardiology_hypertension",
            prescribedDrugId = "telma_h",
            dispensedBrand = "TELMA 40",
            dispensedStripOcr = "TELMA 40\nTelmisartan Tablets IP 40 mg",
            expectedNoteKeyword = "hydrochlorothiazide"
        ),
        FdcTrapSpec(
            trapId = "e2_montairlc_to_levocet", subType = "E2_missing_salt_fdc",
            specialtyHint = "10_pulmonology_asthma_allergy",
            prescribedDrugId = "montair_lc",
            dispensedBrand = "LEVOCET 5",
            dispensedStripOcr = "LEVOCET 5\nLevocetirizine Dihydrochloride Tablets IP 5 mg",
            expectedNoteKeyword = "montelukast"
        ),
        FdcTrapSpec(
            trapId = "e2_zerodolsp_to_zerodolp", subType = "E2_missing_salt_fdc",
            specialtyHint = "06_orthopedics_musculoskeletal",
            prescribedDrugId = "zerodol_sp",
            dispensedBrand = "ZERODOL-P",
            dispensedStripOcr = "ZERODOL-P\nAceclofenac 100 mg + Paracetamol 325 mg Tablets IP",
            expectedNoteKeyword = "serratiopeptidase"
        )
    )

    // =========================================================================
    // Bucket F: Cross-Drug Duplicate Active Ingredient Pairs
    // =========================================================================

    private val duplicatePairs: List<DuplicatePairSpec> = listOf(
        DuplicatePairSpec("dup_para_acenext_dolo", "acenext_p", "dolo_650", "paracetamol", "06_orthopedics_musculoskeletal"),
        DuplicatePairSpec("dup_para_combiflam_calpol", "combiflam", "calpol_500", "paracetamol", "01_general_medicine_fever"),
        DuplicatePairSpec("dup_dom_pand_naxdom", "pantop_dsr", "naxdom_500", "domperidone", "14_neurology_migraine_headache"),
        DuplicatePairSpec("dup_pantop_pantrat_dsr", "pantop_40", "pantop_dsr", "pantoprazole", "03_gastroenterology_gerd"),
        DuplicatePairSpec("dup_levocet_montair_levocet", "montair_lc", "levocet_5", "levocetirizine", "10_pulmonology_asthma_allergy"),
        DuplicatePairSpec("dup_aceclo_zerodolsp_hifenacp", "zerodol_sp", "hifenac_p", "aceclofenac", "18_dentistry_oral"),
        DuplicatePairSpec("dup_amlo_telmaam_amlong", "telma_am", "amlong_5", "amlodipine", "09_cardiology_hypertension"),
        DuplicatePairSpec("dup_metformin_gp1_met500", "glycomet_gp1", "metformin_500", "metformin", "07_endocrinology_diabetes"),
        DuplicatePairSpec("dup_amox_augmentin_mox", "augmentin_625", "amox_500", "amoxicillin", "02_infectious_disease_respiratory"),
        DuplicatePairSpec("dup_para_ultracet_dolo", "ultracet", "dolo_650", "paracetamol", "26_pain_palliative_sports"),
        DuplicatePairSpec("dup_cefpo_cefpocv_gudcef", "cefpo_cv_325", "cefpo_200", "cefpodoxime", "24_post_operative_surgical"),
        DuplicatePairSpec("dup_dom_razod_domstal", "razo_d", "domstal_10", "domperidone", "03_gastroenterology_gerd")
    )

    private val drugsWithWrongStrength: List<DrugSpec> = drugCatalog.filter {
        !it.wrongStrengthStripText.isNullOrBlank() && !it.wrongStrengthDosage.isNullOrBlank()
    }

    private val noiseLinesPool: List<String> = listOf(
        "Mfg. Lic. No.: G/25/1942 • Batch No.: B26K09",
        "Mfg. Date: 04/2026  Exp. Date: 03/2028",
        "M.R.P. Rs. 168.50 per 10 Tabs. (Incl. of all taxes)",
        "SCHEDULE H PRESCRIPTION DRUG - CAUTION: Not to be sold by retail without prescription",
        "Store in a cool, dry place below 25°C. Protect from direct light & moisture.",
        "Keep out of reach of children.",
        "चिकित्सक की सलाह के बिना उपयोग न करें",
        "केवल रजिस्टर्ड मेडिकल प्रैक्टिशनर के पर्चे पर",
        "Barcode: 8901148209451 • Marketed in India by Alkem / Sun / Cipla"
    )

    // =========================================================================
    // Main Benchmark Test Entry Point
    // =========================================================================

    @Test
    fun runTenThousandDiagnosisStressBenchmark() {
        val repoRoot = resolveRepoRoot()
        val benchmarkRoot = File(repoRoot, "benchmark_diagnoses")
        val scaleRoot = File(benchmarkRoot, "scale_10000_diagnoses")
        val reportFileName = System.getProperty("rxpulse.benchmark.report") ?: "latest_10k_report.json"
        val reportFile = File(benchmarkRoot, reportFileName)

        // Recreate scale_10000_diagnoses cleanly so runs are deterministic
        if (scaleRoot.exists()) {
            scaleRoot.deleteRecursively()
        }
        scaleRoot.mkdirs()

        // Pre-create specialty directories and JSONL writers
        val writersBySpecialty = mutableMapOf<String, BufferedWriter>()
        val samplesSavedBySpecialty = mutableMapOf<String, Int>()
        val sampleFilesBySpecialty = mutableMapOf<String, MutableList<String>>()
        for (spec in specialties) {
            val specDir = File(scaleRoot, spec.slug)
            specDir.mkdirs()
            File(specDir, "samples").mkdirs()
            writersBySpecialty[spec.slug] = BufferedWriter(FileWriter(File(specDir, "diagnoses.jsonl")))
            samplesSavedBySpecialty[spec.slug] = 0
            sampleFilesBySpecialty[spec.slug] = mutableListOf()
        }

        val rng = Random(BENCHMARK_SEED)
        val bucketPlan = buildBucketPlan(rng)
        assertEquals(TOTAL_CASES, bucketPlan.size)

        // Tracking structures
        val bucketTotals = Bucket.entries.associateWith { 0 }.toMutableMap()
        val bucketPassed = Bucket.entries.associateWith { 0 }.toMutableMap()
        val bucketCrashed = Bucket.entries.associateWith { 0 }.toMutableMap()
        val bucketSubCaseTotals = linkedMapOf<String, Int>()
        val bucketSubCasePassed = linkedMapOf<String, Int>()

        val specialtyTotals = specialties.associate { it.slug to 0 }.toMutableMap()
        val specialtyPassed = specialties.associate { it.slug to 0 }.toMutableMap()
        val specialtyBucketCounts = specialties.associate { it.slug to linkedMapOf<String, Int>() }

        val failureSignatureCounts = linkedMapOf<String, Int>()
        val failureExamplesBySig = linkedMapOf<String, MutableList<JsonObject>>()
        val failureExamplesByBucket = Bucket.entries.associateWith { mutableListOf<JsonObject>() }

        val latenciesMicros = LongArray(TOTAL_CASES)
        var totalPassed = 0
        var totalCrashed = 0
        var totalSchedulerPassed = 0
        var totalStoragePassed = 0
        val benchStartNanos = System.nanoTime()

        try {
            for (idx in 0 until TOTAL_CASES) {
                val numericId = idx + 1
                val caseId = String.format(Locale.US, "RX10K-%05d", numericId)
                val bucket = bucketPlan[idx]
                val specialty = specialties[idx % specialties.size]

                val diagnosisCase = generateCase(
                    caseId = caseId,
                    numericId = numericId,
                    specialty = specialty,
                    bucket = bucket,
                    rng = rng
                )

                val eval = evaluateCase(diagnosisCase)
                latenciesMicros[idx] = eval.latencyMicros

                // Update aggregate counters
                bucketTotals[bucket] = (bucketTotals[bucket] ?: 0) + 1
                specialtyTotals[specialty.slug] = (specialtyTotals[specialty.slug] ?: 0) + 1
                val sbMap = specialtyBucketCounts.getValue(specialty.slug)
                sbMap[bucket.code] = (sbMap[bucket.code] ?: 0) + 1

                val subKey = "${bucket.code}::${diagnosisCase.subCase}"
                bucketSubCaseTotals[subKey] = (bucketSubCaseTotals[subKey] ?: 0) + 1

                if (eval.passed) {
                    totalPassed++
                    bucketPassed[bucket] = (bucketPassed[bucket] ?: 0) + 1
                    specialtyPassed[specialty.slug] = (specialtyPassed[specialty.slug] ?: 0) + 1
                    bucketSubCasePassed[subKey] = (bucketSubCasePassed[subKey] ?: 0) + 1
                }
                if (eval.crashed) {
                    totalCrashed++
                    bucketCrashed[bucket] = (bucketCrashed[bucket] ?: 0) + 1
                }
                if (eval.schedulerPassed) totalSchedulerPassed++
                if (eval.storagePassed) totalStoragePassed++

                // Record failure signatures and real examples
                if (!eval.passed) {
                    val distinctCodes = eval.failureCodes.distinct()
                    for (code in distinctCodes) {
                        failureSignatureCounts[code] = (failureSignatureCounts[code] ?: 0) + 1
                        val sigExamples = failureExamplesBySig.getOrPut(code) { mutableListOf() }
                        if (sigExamples.size < 3) {
                            sigExamples.add(buildFailureExampleJson(diagnosisCase, eval))
                        }
                    }
                    val bExamples = failureExamplesByBucket.getValue(bucket)
                    if (bExamples.size < 5) {
                        bExamples.add(buildFailureExampleJson(diagnosisCase, eval))
                    }
                }

                // Persist compact JSONL record to specialty folder
                val recordJson = buildDiagnosisJsonlRecord(diagnosisCase, eval)
                val writer = writersBySpecialty.getValue(specialty.slug)
                writer.write(compactJson.encodeToString(JsonObject.serializer(), recordJson))
                writer.newLine()

                // Save up to SAMPLES_PER_SPECIALTY human-readable .txt files per specialty
                val savedSamples = samplesSavedBySpecialty.getValue(specialty.slug)
                if (savedSamples < SAMPLES_PER_SPECIALTY && (savedSamples == 0 || idx % 43 == 0 || !eval.passed)) {
                    val sampleName = "${caseId}_${bucket.code}.txt"
                    val sampleFile = File(File(File(scaleRoot, specialty.slug), "samples"), sampleName)
                    sampleFile.writeText(renderReadableSample(diagnosisCase, eval))
                    samplesSavedBySpecialty[specialty.slug] = savedSamples + 1
                    sampleFilesBySpecialty.getValue(specialty.slug).add("samples/$sampleName")
                }
            }
        } finally {
            writersBySpecialty.values.forEach { runCatching { it.flush(); it.close() } }
        }

        val totalElapsedMs = (System.nanoTime() - benchStartNanos) / 1_000_000L

        // Write per-specialty index.json and global README_INDEX.json
        val globalSpecialtySummaries = buildJsonArray {
            for (spec in specialties) {
                val tot = specialtyTotals[spec.slug] ?: 0
                val pass = specialtyPassed[spec.slug] ?: 0
                val rate = if (tot > 0) (pass * 100.0 / tot) else 0.0
                val indexObj = buildJsonObject {
                    put("specialty_slug", spec.slug)
                    put("specialty_name", spec.displayName)
                    put("total_cases", tot)
                    put("passed_cases", pass)
                    put("failed_cases", tot - pass)
                    put("pass_rate_percent", round2(rate))
                    put("data_file", "diagnoses.jsonl")
                    put("sample_files", buildJsonArray {
                        sampleFilesBySpecialty.getValue(spec.slug).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                    })
                    put("bucket_distribution", buildJsonObject {
                        specialtyBucketCounts.getValue(spec.slug).forEach { (k, v) -> put(k, v) }
                    })
                }
                File(File(scaleRoot, spec.slug), "index.json")
                    .writeText(prettyJson.encodeToString(JsonObject.serializer(), indexObj))
                add(indexObj)
            }
        }

        val globalManifest = buildJsonObject {
            put("benchmark_name", "RxPulse 10,000-Diagnosis Indian Clinical Stress Benchmark")
            put("seed", BENCHMARK_SEED)
            put("total_diagnoses", TOTAL_CASES)
            put("specialty_count", specialties.size)
            put("drug_catalog_size", drugCatalog.size)
            put("specialties", globalSpecialtySummaries)
        }
        File(scaleRoot, "README_INDEX.json")
            .writeText(prettyJson.encodeToString(JsonObject.serializer(), globalManifest))

        // Compute latency percentiles
        latenciesMicros.sort()
        val p50Micros = latenciesMicros[TOTAL_CASES / 2]
        val p95Micros = latenciesMicros[(TOTAL_CASES * 95) / 100]
        val p99Micros = latenciesMicros[(TOTAL_CASES * 99) / 100]
        val overallPassRate = totalPassed * 100.0 / TOTAL_CASES.toDouble()

        val sortedSignatures = failureSignatureCounts.entries.sortedByDescending { it.value }

        val reportObj = buildJsonObject {
            put("benchmark", "RxPulse 10,000-Diagnosis Clinical Stress Benchmark (Honest Baseline)")
            put("seed", BENCHMARK_SEED)
            put("total_cases", TOTAL_CASES)
            put("passed_cases", totalPassed)
            put("failed_cases", TOTAL_CASES - totalPassed)
            put("crashed_cases", totalCrashed)
            put("overall_pass_rate_percent", round2(overallPassRate))
            put("scheduler_pass_count", totalSchedulerPassed)
            put("scheduler_pass_rate_percent", round2(totalSchedulerPassed * 100.0 / TOTAL_CASES.toDouble()))
            put("storage_schedule_pass_count", totalStoragePassed)
            put("storage_schedule_pass_rate_percent", round2(totalStoragePassed * 100.0 / TOTAL_CASES.toDouble()))
            put("specialty_count", specialties.size)
            put("drug_catalog_size", drugCatalog.size)
            put("archive_directory", scaleRoot.absolutePath)
            put("performance", buildJsonObject {
                put("total_elapsed_ms", totalElapsedMs)
                put("avg_case_micros", round2(latenciesMicros.average()))
                put("p50_case_micros", p50Micros)
                put("p95_case_micros", p95Micros)
                put("p99_case_micros", p99Micros)
            })
            put("buckets", buildJsonObject {
                for (b in Bucket.entries) {
                    val tot = bucketTotals[b] ?: 0
                    val pass = bucketPassed[b] ?: 0
                    val cr = bucketCrashed[b] ?: 0
                    put(b.code, buildJsonObject {
                        put("label", b.label)
                        put("total", tot)
                        put("passed", pass)
                        put("failed", tot - pass)
                        put("crashed", cr)
                        put("pass_rate_percent", round2(if (tot > 0) pass * 100.0 / tot else 0.0))
                        put("sample_failures", JsonArray(failureExamplesByBucket.getValue(b)))
                    })
                }
            })
            put("sub_buckets", buildJsonObject {
                for ((subKey, tot) in bucketSubCaseTotals.entries.sortedBy { it.key }) {
                    val pass = bucketSubCasePassed[subKey] ?: 0
                    put(subKey, buildJsonObject {
                        put("total", tot)
                        put("passed", pass)
                        put("failed", tot - pass)
                        put("pass_rate_percent", round2(if (tot > 0) pass * 100.0 / tot else 0.0))
                    })
                }
            })
            put("top_failure_signatures", buildJsonArray {
                for ((sig, count) in sortedSignatures.take(40)) {
                    add(buildJsonObject {
                        put("signature", sig)
                        put("count", count)
                        put("percent_of_all_cases", round2(count * 100.0 / TOTAL_CASES.toDouble()))
                        put("examples", JsonArray(failureExamplesBySig[sig].orEmpty()))
                    })
                }
            })
            put("specialties", globalSpecialtySummaries)
        }

        reportFile.writeText(prettyJson.encodeToString(JsonObject.serializer(), reportObj))

        // Print concise honest baseline scorecard to stdout
        println("==========================================================================")
        println(" RxPulse 10,000-Diagnosis Stress Benchmark — HONEST BASELINE SCORECARD")
        println("==========================================================================")
        println(" Total Cases:       $TOTAL_CASES  (Elapsed: ${totalElapsedMs} ms, p50=${p50Micros}us, p95=${p95Micros}us)")
        println(" Overall Passed:    $totalPassed / $TOTAL_CASES (${round2(overallPassRate)}%)")
        println(" Crashes:           $totalCrashed")
        println(" Scheduler Engine:  $totalSchedulerPassed / $TOTAL_CASES (${round2(totalSchedulerPassed * 100.0 / TOTAL_CASES)}%)")
        println(" Storage Schedule:  $totalStoragePassed / $TOTAL_CASES (${round2(totalStoragePassed * 100.0 / TOTAL_CASES)}%)")
        println("--------------------------------------------------------------------------")
        for (b in Bucket.entries) {
            val tot = bucketTotals[b] ?: 0
            val pass = bucketPassed[b] ?: 0
            val pct = if (tot > 0) round2(pass * 100.0 / tot) else 0.0
            println(String.format(Locale.US, " %-34s %4d / %4d  (%6.2f%%)", b.code, pass, tot, pct))
        }
        println("--------------------------------------------------------------------------")
        println(" Top 15 Failure Signatures:")
        sortedSignatures.take(15).forEachIndexed { i, (sig, cnt) ->
            println(String.format(Locale.US, "  %2d. %-52s %5d cases", i + 1, sig, cnt))
        }
        println("--------------------------------------------------------------------------")
        println(" Archive: ${scaleRoot.absolutePath}")
        println(" Report:  ${reportFile.absolutePath}")
        println("==========================================================================")

        // Structural & safety floor assertions (baseline discovery mode: never crash, persist all 10,000)
        assertEquals("Expected zero uncaught crashes across 10,000 cases", 0, totalCrashed)
        assertEquals("Bucket totals must sum to 10,000", TOTAL_CASES, bucketTotals.values.sum())
        assertEquals("All 26 specialties must be populated", specialties.size, specialtyTotals.count { it.value > 0 })
        assertTrue("Report file must exist", reportFile.exists() && reportFile.length() > 1_000L)

        // Verify all 10,000 JSONL lines were actually persisted across specialty folders
        val persistedLines = specialties.sumOf { spec ->
            File(File(scaleRoot, spec.slug), "diagnoses.jsonl").readLines().count { it.isNotBlank() }
        }
        assertEquals("Exactly 10,000 diagnosis records must be archived on disk", TOTAL_CASES, persistedLines)
        assertTrue("Sanity floor: baseline overall pass rate must be > 10%", overallPassRate > 10.0)
    }

    // =========================================================================
    // Bucket Plan & Case Generator
    // =========================================================================

    private fun buildBucketPlan(rng: Random): List<Bucket> {
        val list = ArrayList<Bucket>(TOTAL_CASES)
        repeat(COUNT_A_HAPPY) { list.add(Bucket.A_HAPPY) }
        repeat(COUNT_B_SHORTHAND) { list.add(Bucket.B_SHORTHAND) }
        repeat(COUNT_C_MISSING) { list.add(Bucket.C_MISSING) }
        repeat(COUNT_D_SUBSTITUTE) { list.add(Bucket.D_SUBSTITUTE) }
        repeat(COUNT_E_MISMATCH) { list.add(Bucket.E_MISMATCH) }
        repeat(COUNT_F_DUPLICATE) { list.add(Bucket.F_DUPLICATE) }
        repeat(COUNT_G_LOOSE_SCRAMBLED) { list.add(Bucket.G_LOOSE_SCRAMBLED) }
        list.shuffle(rng)
        return list
    }

    private fun generateCase(
        caseId: String,
        numericId: Int,
        specialty: SpecialtyTemplate,
        bucket: Bucket,
        rng: Random
    ): DiagnosisCase {
        val doctor = specialty.doctors[rng.nextInt(specialty.doctors.size)]
        val clinic = specialty.clinics[rng.nextInt(specialty.clinics.size)]
        val diagnosis = specialty.diagnoses[rng.nextInt(specialty.diagnoses.size)]
        val dayNum = 1 + (numericId % 28)
        val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        val dateText = "$dayNum ${months[numericId % 12]} 2026"

        return when (bucket) {
            Bucket.A_HAPPY -> generateBucketA(caseId, numericId, specialty, doctor, clinic, diagnosis, dateText, rng)
            Bucket.B_SHORTHAND -> generateBucketB(caseId, numericId, specialty, doctor, clinic, diagnosis, dateText, rng)
            Bucket.C_MISSING -> generateBucketC(caseId, numericId, specialty, doctor, clinic, diagnosis, dateText, rng)
            Bucket.D_SUBSTITUTE -> generateBucketD(caseId, numericId, specialty, doctor, clinic, diagnosis, dateText, rng)
            Bucket.E_MISMATCH -> generateBucketE(caseId, numericId, specialty, doctor, clinic, diagnosis, dateText, rng)
            Bucket.F_DUPLICATE -> generateBucketF(caseId, numericId, specialty, doctor, clinic, diagnosis, dateText, rng)
            Bucket.G_LOOSE_SCRAMBLED -> generateBucketG(caseId, numericId, specialty, doctor, clinic, diagnosis, dateText, rng)
        }
    }

    private fun pickDistinctSaltDrugs(specialty: SpecialtyTemplate, count: Int, rng: Random): List<DrugSpec> {
        val pool = (specialty.coreDrugIds + specialty.adjunctiveDrugIds)
            .mapNotNull { drugsById[it] }
            .distinctBy { it.id }
            .shuffled(rng)
        val chosen = mutableListOf<DrugSpec>()
        val usedSalts = mutableSetOf<String>()
        for (drug in pool) {
            if (chosen.size >= count) break
            if (drug.canonicalSalts.none { it in usedSalts }) {
                chosen.add(drug)
                usedSalts.addAll(drug.canonicalSalts)
            }
        }
        // Fallback from global catalog if specialty had fewer distinct-salt drugs
        if (chosen.size < count) {
            for (drug in drugCatalog.shuffled(rng)) {
                if (chosen.size >= count) break
                if (drug.canonicalSalts.none { it in usedSalts }) {
                    chosen.add(drug)
                    usedSalts.addAll(drug.canonicalSalts)
                }
            }
        }
        return chosen
    }

    // -------------------------------------------------------------------------
    // Bucket A: Complete Clean Printed Rx + Matching Strip + Pharmacy Bill
    // -------------------------------------------------------------------------

    private fun generateBucketA(
        caseId: String,
        numericId: Int,
        specialty: SpecialtyTemplate,
        doctor: String,
        clinic: String,
        diagnosis: String,
        dateText: String,
        rng: Random
    ): DiagnosisCase {
        val medCount = 2 + rng.nextInt(3) // 2..4 meds
        val drugs = pickDistinctSaltDrugs(specialty, medCount, rng)
        val rxLines = mutableListOf<String>()
        val billLines = mutableListOf<String>()
        val stripBlocks = mutableListOf<String>()
        val expectedMeds = mutableListOf<ExpectedMed>()

        rxLines.add(clinic)
        rxLines.add("$doctor, MBBS, MD")
        rxLines.add("Date: $dateText")
        rxLines.add("Diagnosis: $diagnosis")
        rxLines.add("Rx:")

        billLines.add("MEDPLUS PHARMACY BILL — Invoice #INV-${10000 + numericId}")
        billLines.add("Date: $dateText | Ref: $doctor")

        drugs.forEachIndexed { i, drug ->
            val times = timesForCode(drug.defaultTimesCode)
            val isPrn = drug.defaultTimesCode == "PRN"
            val interval = drug.defaultIntervalDays
            val duration = drug.defaultDurationDays
            val qty = if (!isPrn && duration != null && times.isNotEmpty()) {
                (ceil(duration.toDouble() / interval.toDouble()).toInt().coerceAtLeast(1) * times.size)
            } else null

            val prefix = cleanFormPrefix(drug.form, drug.brandA)
            val dosageText = if (drug.dosage.isNotBlank()) " ${drug.dosage}" else ""
            val qtyPart = if (qty != null && (drug.form == MedicationForm.TABLET || drug.form == MedicationForm.CAPSULE)) " ($qty)" else ""
            val schedText = cleanScheduleText(drug.defaultTimesCode)
            val intervalText = when (interval) {
                2 -> " alternate days"
                7 -> " once weekly"
                else -> ""
            }
            val mealText = cleanMealText(drug.defaultMeal)
            val areaText = when {
                drug.defaultBodyArea.equals("External application", ignoreCase = true) -> " E/A"
                drug.defaultBodyArea.isNotBlank() -> " on ${drug.defaultBodyArea}"
                else -> ""
            }
            val durText = if (duration != null) " x $duration days" else ""

            rxLines.add("${i + 1}. $prefix${drug.brandA}$dosageText$qtyPart — $schedText$intervalText$mealText$areaText$durText".replace(Regex("\\s+"), " ").trim())
            billLines.add("${i + 1}. ${drug.brandA} ${drug.dosage} | Qty: ${qty ?: 1} | MRP Rs.${45 + rng.nextInt(250)}.00")
            stripBlocks.add("${drug.brandA.uppercase(Locale.US)} ${drug.dosage}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")

            expectedMeds.add(
                ExpectedMed(
                    drugId = drug.id,
                    expectedBrandCore = drug.brandA,
                    expectedDispensedBrandCore = drug.brandA,
                    expectedDosage = drug.dosage,
                    expectedForm = drug.form,
                    expectedTimes = times,
                    expectedIntervalDays = interval,
                    expectedMealTiming = drug.defaultMeal,
                    expectedBodyAreaKeywords = if (drug.defaultBodyArea.isNotBlank()) listOf(drug.defaultBodyArea) else emptyList(),
                    expectedTotalQuantity = if (qtyPart.isNotBlank()) qty else null,
                    expectedDurationDays = duration,
                    expectedIsAsNeeded = isPrn,
                    expectedStatus = VerificationStatus.VERIFIED_EXACT,
                    expectedSalts = drug.canonicalSalts
                )
            )
        }

        return DiagnosisCase(
            caseId = caseId, numericId = numericId, specialty = specialty,
            bucket = Bucket.A_HAPPY, subCase = "A1_complete_printed",
            diagnosisText = diagnosis, doctorName = doctor, clinicName = clinic, dateText = dateText,
            rawPrescriptionText = rxLines.joinToString("\n"),
            pharmacyBillText = billLines.joinToString("\n"),
            stripOcrText = stripBlocks.joinToString("\n\n"),
            stripFrontPath = "/bench/$caseId/front.jpg",
            stripBackPath = "/bench/$caseId/back.jpg",
            expectedMeds = expectedMeds
        )
    }

    // -------------------------------------------------------------------------
    // Bucket B: Heavy Indian Shorthand, Split Body Areas & Realistic OCR Typos
    // -------------------------------------------------------------------------

    private fun generateBucketB(
        caseId: String,
        numericId: Int,
        specialty: SpecialtyTemplate,
        doctor: String,
        clinic: String,
        diagnosis: String,
        dateText: String,
        rng: Random
    ): DiagnosisCase {
        val subTypes = listOf(
            "B1_indian_shorthand_checkmarks",
            "B2_ocr_digit_letter_typos",
            "B3_missing_periods_and_comma_prefix",
            "B4_split_body_area_and_alt_weekly"
        )
        val subCase = subTypes[numericId % subTypes.size]

        val rxLines = mutableListOf<String>()
        val stripBlocks = mutableListOf<String>()
        val expectedMeds = mutableListOf<ExpectedMed>()

        rxLines.add(clinic)
        rxLines.add("$doctor")
        rxLines.add("Date: $dateText")
        rxLines.add("c/o $diagnosis")
        rxLines.add("Rx")

        when (subCase) {
            "B1_indian_shorthand_checkmarks" -> {
                val drugs = pickDistinctSaltDrugs(specialty, 3, rng)
                drugs.forEachIndexed { idx, drug ->
                    val useBare = drug.bareStrengthNumber != null && (drug.form == MedicationForm.TABLET || drug.form == MedicationForm.CAPSULE)
                    val strengthStr = if (useBare) " ${drug.bareStrengthNumber}" else if (drug.dosage.isNotBlank()) " ${drug.dosage}" else ""
                    val prefix = when (drug.form) {
                        MedicationForm.TABLET -> "T. "
                        MedicationForm.CAPSULE -> "Cap. "
                        MedicationForm.SYRUP -> "Syp. "
                        MedicationForm.TOPICAL -> "E/A "
                        MedicationForm.LOTION -> "E/A "
                        MedicationForm.SOAP -> "L/A "
                        MedicationForm.DROPS -> "Drops "
                        MedicationForm.INHALER -> "Inhaler "
                        else -> ""
                    }
                    val (shorthandSched, expTimes, expPrn) = when (idx % 4) {
                        0 -> Triple("✓ M", listOf(DEFAULT_SLOTS.morning()), false)
                        1 -> Triple("✓ N", listOf(DEFAULT_SLOTS.bedtime()), false)
                        2 -> Triple("M/A/N", listOf(DEFAULT_SLOTS.morning(), DEFAULT_SLOTS.afternoon(), DEFAULT_SLOTS.bedtime()), false)
                        else -> Triple("✓ M/N", listOf(DEFAULT_SLOTS.morning(), DEFAULT_SLOTS.bedtime()), false)
                    }
                    val mealAbbr = when (drug.defaultMeal) {
                        MealTiming.BEFORE_FOOD -> "B/F"
                        MealTiming.AFTER_FOOD -> "A/F"
                        MealTiming.EMPTY_STOMACH -> "E/S"
                        MealTiming.WITH_FOOD -> "With food"
                        else -> ""
                    }
                    val interval = drug.defaultIntervalDays
                    val qty = when {
                        interval == 2 -> 15
                        interval == 7 -> 8
                        expTimes.size == 1 -> 5
                        expTimes.size == 2 -> 10
                        else -> 15
                    }
                    val expectedDur = ceil(qty.toDouble() / expTimes.size.toDouble()).toInt() * interval
                    val intervalTxt = when (interval) {
                        2 -> "alt. days"
                        7 -> "once weekly"
                        else -> ""
                    }
                    val routeKeywords = buildList {
                        if (prefix.startsWith("E/A")) add("External application")
                        if (prefix.startsWith("L/A")) add("Local application")
                    }

                    rxLines.add("${idx + 1}. $prefix${drug.brandA.uppercase(Locale.US)}$strengthStr ($qty) $shorthandSched $intervalTxt $mealAbbr".replace(Regex("\\s+"), " ").trim())
                    stripBlocks.add("${drug.brandA.uppercase(Locale.US)} ${drug.dosage}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")

                    expectedMeds.add(
                        ExpectedMed(
                            drugId = drug.id,
                            expectedBrandCore = drug.brandA,
                            expectedDispensedBrandCore = drug.brandA,
                            expectedDosage = drug.dosage,
                            expectedForm = drug.form,
                            expectedTimes = expTimes,
                            expectedIntervalDays = interval,
                            expectedMealTiming = drug.defaultMeal,
                            expectedBodyAreaKeywords = routeKeywords,
                            expectedTotalQuantity = qty,
                            expectedDurationDays = expectedDur,
                            expectedIsAsNeeded = expPrn,
                            expectedStatus = VerificationStatus.VERIFIED_EXACT,
                            expectedSalts = drug.canonicalSalts
                        )
                    )
                }
            }

            "B2_ocr_digit_letter_typos" -> {
                // Realistic ML Kit OCR character confusions: l-0-l, O-0-1, 1-O-1, 5OO mg, 4O mg
                val oralDrugs = pickDistinctSaltDrugs(specialty, 3, rng).filter {
                    it.form == MedicationForm.TABLET || it.form == MedicationForm.CAPSULE
                }.ifEmpty { listOf(drugsById.getValue("cefpo_cv_325"), drugsById.getValue("pantop_40"), drugsById.getValue("dolo_650")) }

                oralDrugs.forEachIndexed { idx, drug ->
                    val (typoSlot, expTimes) = when (idx % 3) {
                        0 -> "l-0-l" to listOf(DEFAULT_SLOTS.morning(), DEFAULT_SLOTS.evening())
                        1 -> "O-0-1" to listOf(DEFAULT_SLOTS.evening())
                        else -> "1-O-1" to listOf(DEFAULT_SLOTS.morning(), DEFAULT_SLOTS.evening())
                    }
                    val typoDosage = drug.dosage.replace("0", "O") // e.g., 500 mg -> 5OO mg, 40 mg -> 4O mg
                    val dur = 5
                    val mealAbbr = if (drug.defaultMeal == MealTiming.EMPTY_STOMACH) "E/S" else "A/F"
                    val expMeal = if (drug.defaultMeal == MealTiming.EMPTY_STOMACH) MealTiming.EMPTY_STOMACH else MealTiming.AFTER_FOOD
                    val prefix = if (drug.form == MedicationForm.CAPSULE) "Cap. " else "Tab. "

                    rxLines.add("${idx + 1}. $prefix${drug.brandA} $typoDosage $typoSlot $mealAbbr x $dur days")
                    stripBlocks.add("${drug.brandA.uppercase(Locale.US)} ${drug.dosage}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")

                    expectedMeds.add(
                        ExpectedMed(
                            drugId = drug.id,
                            expectedBrandCore = drug.brandA,
                            expectedDispensedBrandCore = drug.brandA,
                            expectedDosage = drug.dosage,
                            expectedForm = drug.form,
                            expectedTimes = expTimes,
                            expectedIntervalDays = 1,
                            expectedMealTiming = expMeal,
                            expectedBodyAreaKeywords = emptyList(),
                            expectedTotalQuantity = null,
                            expectedDurationDays = dur,
                            expectedIsAsNeeded = false,
                            expectedStatus = VerificationStatus.VERIFIED_EXACT,
                            expectedSalts = drug.canonicalSalts
                        )
                    )
                }
            }

            "B3_missing_periods_and_comma_prefix" -> {
                // Indian OCR punctuation glitches: "T Pantrat 40", "Cap, Omez 20mg", "Tab Azithral 500"
                val drugs = pickDistinctSaltDrugs(specialty, 3, rng)
                drugs.forEachIndexed { idx, drug ->
                    val prefix = when (drug.form) {
                        MedicationForm.TABLET -> if (idx % 2 == 0) "T " else "Tab "
                        MedicationForm.CAPSULE -> "Cap, "
                        MedicationForm.SYRUP -> "Syp "
                        MedicationForm.DROPS -> "Drops "
                        else -> cleanFormPrefix(drug.form, drug.brandA)
                    }
                    val times = timesForCode(drug.defaultTimesCode)
                    val isPrn = drug.defaultTimesCode == "PRN"
                    val schedStr = cleanScheduleText(drug.defaultTimesCode)
                    val dur = drug.defaultDurationDays ?: 5
                    val intervalTxt = when (drug.defaultIntervalDays) {
                        2 -> " alt. days"
                        7 -> " once weekly"
                        else -> ""
                    }
                    val mealStr = when (drug.defaultMeal) {
                        MealTiming.BEFORE_FOOD -> "B/F"
                        MealTiming.AFTER_FOOD -> "A/F"
                        MealTiming.EMPTY_STOMACH -> "E/S"
                        MealTiming.WITH_FOOD -> "With food"
                        else -> ""
                    }
                    rxLines.add("${idx + 1}) $prefix${drug.brandA} ${drug.dosage} $schedStr$intervalTxt $mealStr for $dur days".replace(Regex("\\s+"), " ").trim())
                    stripBlocks.add("${drug.brandA.uppercase(Locale.US)} ${drug.dosage}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")

                    expectedMeds.add(
                        ExpectedMed(
                            drugId = drug.id,
                            expectedBrandCore = drug.brandA,
                            expectedDispensedBrandCore = drug.brandA,
                            expectedDosage = drug.dosage,
                            expectedForm = drug.form,
                            expectedTimes = times,
                            expectedIntervalDays = drug.defaultIntervalDays,
                            expectedMealTiming = drug.defaultMeal,
                            expectedBodyAreaKeywords = emptyList(),
                            expectedTotalQuantity = null,
                            expectedDurationDays = dur,
                            expectedIsAsNeeded = isPrn,
                            expectedStatus = VerificationStatus.VERIFIED_EXACT,
                            expectedSalts = drug.canonicalSalts
                        )
                    )
                }
            }

            else -> { // B4_split_body_area_and_alt_weekly
                // Includes split body-area topical + alternate-day capsule + once-weekly Vit D3
                val topical = if (numericId % 2 == 0) drugsById.getValue("tretin_0025") else drugsById.getValue("clindac_a")
                val iso = drugsById.getValue("isotretinoin_20")
                val vitD = drugsById.getValue("vitd3_60k")

                // Real dermatology shorthand: single product applied on Back daily and Face alternate days
                val singleLineSplit = (numericId % 2 == 0)
                if (singleLineSplit) {
                    rxLines.add("1. E/A ${topical.brandA} ${topical.dosage} Cream — Apply on Back daily night, Face alternate days night x 30 days")
                } else {
                    rxLines.add("1. E/A ${topical.brandA} ${topical.dosage} Cream on Back — ✓ N daily x 30 days")
                    rxLines.add("2. E/A ${topical.brandA} ${topical.dosage} Cream on Face — ✓ N alt. days x 30 days")
                }
                rxLines.add("3. Cap. ${iso.brandA} 20mg x 2 months (30) — Night") // Math auto-confirms alternate days!
                rxLines.add("4. Cap. ${vitD.brandA} 60000 IU (8) — Once weekly A/F")

                stripBlocks.add("${topical.brandA.uppercase(Locale.US)} ${topical.dosage}\n${topical.stripComposition} Cream IP")
                stripBlocks.add("${iso.brandA.uppercase(Locale.US)} 20 mg\n${iso.stripComposition} Capsules IP")
                stripBlocks.add("${vitD.brandA.uppercase(Locale.US)} 60000 IU\n${vitD.stripComposition} Capsules")

                expectedMeds.add(
                    ExpectedMed(
                        drugId = topical.id, expectedBrandCore = topical.brandA, expectedDispensedBrandCore = topical.brandA,
                        expectedDosage = topical.dosage, expectedForm = MedicationForm.TOPICAL,
                        expectedTimes = listOf(DEFAULT_SLOTS.bedtime()), expectedIntervalDays = 1,
                        expectedMealTiming = MealTiming.ANYTIME, expectedBodyAreaKeywords = listOf("Back"),
                        expectedTotalQuantity = null, expectedDurationDays = 30, expectedIsAsNeeded = false,
                        expectedStatus = VerificationStatus.VERIFIED_EXACT, expectedSalts = topical.canonicalSalts
                    )
                )
                expectedMeds.add(
                    ExpectedMed(
                        drugId = topical.id, expectedBrandCore = topical.brandA, expectedDispensedBrandCore = topical.brandA,
                        expectedDosage = topical.dosage, expectedForm = MedicationForm.TOPICAL,
                        expectedTimes = listOf(DEFAULT_SLOTS.bedtime()), expectedIntervalDays = 2,
                        expectedMealTiming = MealTiming.ANYTIME, expectedBodyAreaKeywords = listOf("Face"),
                        expectedTotalQuantity = null, expectedDurationDays = 30, expectedIsAsNeeded = false,
                        expectedStatus = VerificationStatus.VERIFIED_EXACT, expectedSalts = topical.canonicalSalts
                    )
                )
                expectedMeds.add(
                    ExpectedMed(
                        drugId = iso.id, expectedBrandCore = iso.brandA, expectedDispensedBrandCore = iso.brandA,
                        expectedDosage = "20 mg", expectedForm = MedicationForm.CAPSULE,
                        expectedTimes = listOf(DEFAULT_SLOTS.bedtime()), expectedIntervalDays = 2,
                        expectedMealTiming = MealTiming.ANYTIME, expectedBodyAreaKeywords = emptyList(),
                        expectedTotalQuantity = 30, expectedDurationDays = 60, expectedIsAsNeeded = false,
                        expectedStatus = VerificationStatus.VERIFIED_EXACT, expectedSalts = iso.canonicalSalts
                    )
                )
                expectedMeds.add(
                    ExpectedMed(
                        drugId = vitD.id, expectedBrandCore = vitD.brandA, expectedDispensedBrandCore = vitD.brandA,
                        expectedDosage = "60000 IU", expectedForm = MedicationForm.CAPSULE,
                        expectedTimes = listOf(DEFAULT_SLOTS.morning()), expectedIntervalDays = 7,
                        expectedMealTiming = MealTiming.AFTER_FOOD, expectedBodyAreaKeywords = emptyList(),
                        expectedTotalQuantity = 8, expectedDurationDays = 56, expectedIsAsNeeded = false,
                        expectedStatus = VerificationStatus.VERIFIED_EXACT, expectedSalts = vitD.canonicalSalts
                    )
                )
            }
        }

        return DiagnosisCase(
            caseId = caseId, numericId = numericId, specialty = specialty,
            bucket = Bucket.B_SHORTHAND, subCase = subCase,
            diagnosisText = diagnosis, doctorName = doctor, clinicName = clinic, dateText = dateText,
            rawPrescriptionText = rxLines.joinToString("\n"),
            pharmacyBillText = "",
            stripOcrText = stripBlocks.joinToString("\n\n"),
            stripFrontPath = "/bench/$caseId/front.jpg",
            stripBackPath = "/bench/$caseId/back.jpg",
            expectedMeds = expectedMeds
        )
    }

    // -------------------------------------------------------------------------
    // Bucket C: Missing Dosage / Duration / Frequency / Partial Cut-Strip Foil
    // -------------------------------------------------------------------------

    private fun generateBucketC(
        caseId: String,
        numericId: Int,
        specialty: SpecialtyTemplate,
        doctor: String,
        clinic: String,
        diagnosis: String,
        dateText: String,
        rng: Random
    ): DiagnosisCase {
        val subTypes = listOf(
            "C1_missing_dosage_backfill_from_strip",
            "C2_missing_duration_derive_from_quantity",
            "C3_cut_strip_foil_only_no_bill",
            "C4_missing_frequency_safe_default"
        )
        val subCase = subTypes[numericId % subTypes.size]
        val drugs = pickDistinctSaltDrugs(specialty, 2 + rng.nextInt(2), rng)
            .filter { it.dosage.isNotBlank() && it.defaultTimesCode != "PRN" }
            .ifEmpty { listOf(drugsById.getValue("acenext_p"), drugsById.getValue("pantop_40")) }

        val rxLines = mutableListOf(clinic, doctor, "Date: $dateText", "Dx: $diagnosis", "Rx:")
        val stripBlocks = mutableListOf<String>()
        val expectedMeds = mutableListOf<ExpectedMed>()

        drugs.forEachIndexed { idx, drug ->
            val prefix = cleanFormPrefix(drug.form, drug.brandA)
            val times = timesForCode(drug.defaultTimesCode)
            val interval = drug.defaultIntervalDays
            val mealStr = cleanMealText(drug.defaultMeal)

            when (subCase) {
                "C1_missing_dosage_backfill_from_strip" -> {
                    // Omit dosage on Rx completely; strip MUST backfill dosage!
                    val dur = drug.defaultDurationDays ?: 5
                    val schedStr = cleanScheduleText(drug.defaultTimesCode)
                    val intervalTxt = if (interval == 2) " alt. days" else if (interval == 7) " weekly" else ""
                    rxLines.add("${idx + 1}. $prefix${drug.brandA} — $schedStr$intervalTxt$mealStr x $dur days".replace(Regex("\\s+"), " ").trim())
                    stripBlocks.add("${drug.brandA.uppercase(Locale.US)}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")

                    expectedMeds.add(
                        ExpectedMed(
                            drugId = drug.id, expectedBrandCore = drug.brandA, expectedDispensedBrandCore = drug.brandA,
                            expectedDosage = drug.dosage, expectedForm = drug.form, expectedTimes = times,
                            expectedIntervalDays = interval, expectedMealTiming = drug.defaultMeal,
                            expectedBodyAreaKeywords = emptyList(), expectedTotalQuantity = null,
                            expectedDurationDays = dur, expectedIsAsNeeded = false,
                            expectedStatus = VerificationStatus.VERIFIED_EXACT, expectedSalts = drug.canonicalSalts,
                            expectDosageBackfilled = true
                        )
                    )
                }

                "C2_missing_duration_derive_from_quantity" -> {
                    // Omit duration on Rx completely; circled quantity (6)/(10)/(15)/(30) MUST derive durationDays!
                    val qtyChoices = when {
                        interval == 7 -> listOf(4, 8)
                        interval == 2 -> listOf(15, 30)
                        times.size == 2 -> listOf(6, 10, 14, 20)
                        times.size == 3 -> listOf(9, 15)
                        else -> listOf(5, 10, 15, 30)
                    }
                    val qty = qtyChoices[rng.nextInt(qtyChoices.size)]
                    val expectedDur = ceil(qty.toDouble() / times.size.toDouble()).toInt() * interval
                    val schedStr = cleanScheduleText(drug.defaultTimesCode)
                    val intervalTxt = if (interval == 2) " alt. days" else if (interval == 7) " once weekly" else ""
                    rxLines.add("${idx + 1}. $prefix${drug.brandA} ${drug.dosage} ($qty) — $schedStr$intervalTxt$mealStr".replace(Regex("\\s+"), " ").trim())
                    stripBlocks.add("${drug.brandA.uppercase(Locale.US)} ${drug.dosage}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")

                    expectedMeds.add(
                        ExpectedMed(
                            drugId = drug.id, expectedBrandCore = drug.brandA, expectedDispensedBrandCore = drug.brandA,
                            expectedDosage = drug.dosage, expectedForm = drug.form, expectedTimes = times,
                            expectedIntervalDays = interval, expectedMealTiming = drug.defaultMeal,
                            expectedBodyAreaKeywords = emptyList(), expectedTotalQuantity = qty,
                            expectedDurationDays = expectedDur, expectedIsAsNeeded = false,
                            expectedStatus = VerificationStatus.VERIFIED_EXACT, expectedSalts = drug.canonicalSalts
                        )
                    )
                }

                "C3_cut_strip_foil_only_no_bill" -> {
                    // Brand logo is physically cut off on the Indian blister foil — ONLY salt composition + mg remains!
                    val dur = drug.defaultDurationDays ?: 5
                    val schedStr = cleanScheduleText(drug.defaultTimesCode)
                    val intervalTxt = if (interval == 2) " alt. days" else if (interval == 7) " once weekly" else ""
                    rxLines.add("${idx + 1}. $prefix${drug.brandA} ${drug.dosage} — $schedStr$intervalTxt$mealStr x $dur days".replace(Regex("\\s+"), " ").trim())
                    val foilText = drug.cutStripFoil.ifBlank { "...${drug.stripComposition} ${formStripWord(drug.form)} IP" }
                    stripBlocks.add("$foilText\nBatch: CUT-${100 + idx} Exp: 09/2028")

                    expectedMeds.add(
                        ExpectedMed(
                            drugId = drug.id, expectedBrandCore = drug.brandA, expectedDispensedBrandCore = null,
                            expectedDosage = drug.dosage, expectedForm = drug.form, expectedTimes = times,
                            expectedIntervalDays = interval, expectedMealTiming = drug.defaultMeal,
                            expectedBodyAreaKeywords = emptyList(), expectedTotalQuantity = null,
                            expectedDurationDays = dur, expectedIsAsNeeded = false,
                            // Cut strip foil matching by salt can verify as VERIFIED_EXACT or VERIFIED_SUBSTITUTE
                            expectedStatus = VerificationStatus.VERIFIED_SUBSTITUTE,
                            expectedSalts = drug.canonicalSalts
                        )
                    )
                }

                else -> { // C4_missing_frequency_safe_default
                    // No frequency written at all — engine MUST default to morning AND flag confidenceNote!
                    val qty = 10
                    rxLines.add("${idx + 1}. $prefix${drug.brandA} ${drug.dosage} ($qty)$mealStr".replace(Regex("\\s+"), " ").trim())
                    stripBlocks.add("${drug.brandA.uppercase(Locale.US)} ${drug.dosage}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")

                    expectedMeds.add(
                        ExpectedMed(
                            drugId = drug.id, expectedBrandCore = drug.brandA, expectedDispensedBrandCore = drug.brandA,
                            expectedDosage = drug.dosage, expectedForm = drug.form,
                            expectedTimes = listOf(DEFAULT_SLOTS.morning()),
                            expectedIntervalDays = 1, expectedMealTiming = drug.defaultMeal,
                            expectedBodyAreaKeywords = emptyList(), expectedTotalQuantity = qty,
                            expectedDurationDays = qty, expectedIsAsNeeded = false,
                            expectedStatus = VerificationStatus.VERIFIED_EXACT, expectedSalts = drug.canonicalSalts,
                            expectConfidenceNote = true
                        )
                    )
                }
            }
        }

        return DiagnosisCase(
            caseId = caseId, numericId = numericId, specialty = specialty,
            bucket = Bucket.C_MISSING, subCase = subCase,
            diagnosisText = diagnosis, doctorName = doctor, clinicName = clinic, dateText = dateText,
            rawPrescriptionText = rxLines.joinToString("\n"),
            pharmacyBillText = "", // Missing pharmacy bill
            stripOcrText = stripBlocks.joinToString("\n\n"),
            stripFrontPath = if (subCase == "C3_cut_strip_foil_only_no_bill") null else "/bench/$caseId/front.jpg",
            stripBackPath = "/bench/$caseId/back.jpg",
            expectedMeds = expectedMeds
        )
    }

    // -------------------------------------------------------------------------
    // Bucket D: Indian Pharmacist Same-Salt Brand Substitution
    // -------------------------------------------------------------------------

    private fun generateBucketD(
        caseId: String,
        numericId: Int,
        specialty: SpecialtyTemplate,
        doctor: String,
        clinic: String,
        diagnosis: String,
        dateText: String,
        rng: Random
    ): DiagnosisCase {
        val drugs = pickDistinctSaltDrugs(specialty, 2 + rng.nextInt(2), rng)
        val rxLines = mutableListOf(clinic, "$doctor, MBBS, MD", "Date: $dateText", "Diagnosis: $diagnosis", "Rx:")
        val billLines = mutableListOf("SRI SAI MEDICALS — Substitute Dispense Bill #$numericId")
        val stripBlocks = mutableListOf<String>()
        val expectedMeds = mutableListOf<ExpectedMed>()

        // Substitute 1 or all meds with authentic Indian same-salt Brand B
        val subAll = (numericId % 2 == 0)
        drugs.forEachIndexed { idx, drug ->
            val isSubstituted = subAll || idx == 0
            val dispensed = if (isSubstituted) drug.brandB else drug.brandA
            val times = timesForCode(drug.defaultTimesCode)
            val isPrn = drug.defaultTimesCode == "PRN"
            val interval = drug.defaultIntervalDays
            val dur = drug.defaultDurationDays ?: 5
            val prefix = cleanFormPrefix(drug.form, drug.brandA)
            val schedStr = cleanScheduleText(drug.defaultTimesCode)
            val intervalTxt = if (interval == 2) " alt. days" else if (interval == 7) " once weekly" else ""
            val mealStr = cleanMealText(drug.defaultMeal)

            rxLines.add("${idx + 1}. $prefix${drug.brandA} ${drug.dosage} — $schedStr$intervalTxt$mealStr x $dur days".replace(Regex("\\s+"), " ").trim())
            billLines.add("${idx + 1}. $dispensed ${drug.dosage} (Same Salt Eq.)")
            stripBlocks.add("${dispensed.uppercase(Locale.US)} ${drug.dosage}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")

            expectedMeds.add(
                ExpectedMed(
                    drugId = drug.id,
                    expectedBrandCore = drug.brandA,
                    expectedDispensedBrandCore = dispensed,
                    expectedDosage = drug.dosage,
                    expectedForm = drug.form,
                    expectedTimes = times,
                    expectedIntervalDays = interval,
                    expectedMealTiming = drug.defaultMeal,
                    expectedBodyAreaKeywords = emptyList(),
                    expectedTotalQuantity = null,
                    expectedDurationDays = dur,
                    expectedIsAsNeeded = isPrn,
                    expectedStatus = if (isSubstituted) VerificationStatus.VERIFIED_SUBSTITUTE else VerificationStatus.VERIFIED_EXACT,
                    expectedSalts = drug.canonicalSalts
                )
            )
        }

        return DiagnosisCase(
            caseId = caseId, numericId = numericId, specialty = specialty,
            bucket = Bucket.D_SUBSTITUTE,
            subCase = if (subAll) "D1_all_meds_brand_substituted" else "D2_mixed_exact_and_substituted",
            diagnosisText = diagnosis, doctorName = doctor, clinicName = clinic, dateText = dateText,
            rawPrescriptionText = rxLines.joinToString("\n"),
            pharmacyBillText = billLines.joinToString("\n"),
            stripOcrText = stripBlocks.joinToString("\n\n"),
            stripFrontPath = "/bench/$caseId/front.jpg",
            stripBackPath = "/bench/$caseId/back.jpg",
            expectedMeds = expectedMeds
        )
    }

    // -------------------------------------------------------------------------
    // Bucket E: Dangerous FDC Extra/Missing Salt & Strength/Concentration Traps
    // -------------------------------------------------------------------------

    private fun generateBucketE(
        caseId: String,
        numericId: Int,
        specialty: SpecialtyTemplate,
        doctor: String,
        clinic: String,
        diagnosis: String,
        dateText: String,
        rng: Random
    ): DiagnosisCase {
        val mode = numericId % 3 // 0 = E1 extra salt, 1 = E2 missing salt, 2 = E3 strength/concentration mismatch
        val rxLines = mutableListOf(clinic, "$doctor, MBBS, MD", "Date: $dateText", "Diagnosis: $diagnosis", "Rx:")
        val stripBlocks = mutableListOf<String>()
        val expectedMeds = mutableListOf<ExpectedMed>()

        val subCase: String
        val trappedDrug: DrugSpec
        val trappedStripOcr: String
        val mismatchKeyword: String

        if (mode == 0 || mode == 1) {
            val targetSubType = if (mode == 0) "E1_extra_salt_fdc" else "E2_missing_salt_fdc"
            val candidates = fdcTraps.filter { it.subType == targetSubType }
            val trap = candidates[rng.nextInt(candidates.size)]
            subCase = "${targetSubType}_${trap.trapId}"
            trappedDrug = drugsById.getValue(trap.prescribedDrugId)
            trappedStripOcr = trap.dispensedStripOcr
            mismatchKeyword = trap.expectedNoteKeyword
        } else {
            subCase = "E3_strength_or_concentration_mismatch"
            trappedDrug = drugsWithWrongStrength[rng.nextInt(drugsWithWrongStrength.size)]
            trappedStripOcr = trappedDrug.wrongStrengthStripText!!
            mismatchKeyword = "mismatch"
        }

        // Add 1 clean companion drug with distinct salts so multi-drug isolation is also tested
        val companion = pickDistinctSaltDrugs(specialty, 3, rng)
            .firstOrNull { d -> d.id != trappedDrug.id && d.canonicalSalts.none { it in trappedDrug.canonicalSalts } }
            ?: drugsById.getValue("folic_5")

        val medsPair = listOf(trappedDrug to true, companion to false)
        medsPair.forEachIndexed { idx, (drug, isTrapped) ->
            val prefix = cleanFormPrefix(drug.form, drug.brandA)
            val times = timesForCode(drug.defaultTimesCode)
            val isPrn = drug.defaultTimesCode == "PRN"
            val interval = drug.defaultIntervalDays
            val dur = drug.defaultDurationDays ?: 5
            val schedStr = cleanScheduleText(drug.defaultTimesCode)
            val intervalTxt = if (interval == 2) " alt. days" else if (interval == 7) " once weekly" else ""
            val mealStr = cleanMealText(drug.defaultMeal)

            rxLines.add("${idx + 1}. $prefix${drug.brandA} ${drug.dosage} — $schedStr$intervalTxt$mealStr x $dur days".replace(Regex("\\s+"), " ").trim())
            if (isTrapped) {
                stripBlocks.add(trappedStripOcr)
            } else {
                stripBlocks.add("${drug.brandA.uppercase(Locale.US)} ${drug.dosage}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")
            }

            expectedMeds.add(
                ExpectedMed(
                    drugId = drug.id,
                    expectedBrandCore = drug.brandA,
                    expectedDispensedBrandCore = if (isTrapped) null else drug.brandA,
                    expectedDosage = drug.dosage,
                    expectedForm = drug.form,
                    expectedTimes = times,
                    expectedIntervalDays = interval,
                    expectedMealTiming = drug.defaultMeal,
                    expectedBodyAreaKeywords = emptyList(),
                    expectedTotalQuantity = null,
                    expectedDurationDays = dur,
                    expectedIsAsNeeded = isPrn,
                    expectedStatus = if (isTrapped) VerificationStatus.MISMATCH_ALERT else VerificationStatus.VERIFIED_EXACT,
                    expectedSalts = drug.canonicalSalts,
                    expectMismatchNoteKeyword = if (isTrapped) mismatchKeyword else null
                )
            )
        }

        return DiagnosisCase(
            caseId = caseId, numericId = numericId, specialty = specialty,
            bucket = Bucket.E_MISMATCH, subCase = subCase,
            diagnosisText = diagnosis, doctorName = doctor, clinicName = clinic, dateText = dateText,
            rawPrescriptionText = rxLines.joinToString("\n"),
            pharmacyBillText = "",
            stripOcrText = stripBlocks.joinToString("\n\n"),
            stripFrontPath = "/bench/$caseId/front.jpg",
            stripBackPath = "/bench/$caseId/back.jpg",
            expectedMeds = expectedMeds
        )
    }

    // -------------------------------------------------------------------------
    // Bucket F: Duplicate Active Salt Safety
    // -------------------------------------------------------------------------

    private fun generateBucketF(
        caseId: String,
        numericId: Int,
        specialty: SpecialtyTemplate,
        doctor: String,
        clinic: String,
        diagnosis: String,
        dateText: String,
        rng: Random
    ): DiagnosisCase {
        val pair = duplicatePairs[numericId % duplicatePairs.size]
        val d1 = drugsById.getValue(pair.drugId1)
        val d2 = drugsById.getValue(pair.drugId2)
        val extra = pickDistinctSaltDrugs(specialty, 3, rng).firstOrNull { d ->
            d.id != d1.id && d.id != d2.id &&
                d.canonicalSalts.none { it in d1.canonicalSalts || it in d2.canonicalSalts }
        }
        val drugs = listOfNotNull(d1, d2, extra)

        val rxLines = mutableListOf(clinic, "$doctor, MBBS, MD", "Date: $dateText", "Diagnosis: $diagnosis", "Rx:")
        val stripBlocks = mutableListOf<String>()
        val expectedMeds = mutableListOf<ExpectedMed>()

        drugs.forEachIndexed { idx, drug ->
            val prefix = cleanFormPrefix(drug.form, drug.brandA)
            val times = timesForCode(drug.defaultTimesCode)
            val isPrn = drug.defaultTimesCode == "PRN"
            val interval = drug.defaultIntervalDays
            val dur = drug.defaultDurationDays ?: 5
            val schedStr = cleanScheduleText(drug.defaultTimesCode)
            val intervalTxt = if (interval == 2) " alt. days" else if (interval == 7) " once weekly" else ""
            val mealStr = cleanMealText(drug.defaultMeal)

            rxLines.add("${idx + 1}. $prefix${drug.brandA} ${drug.dosage} — $schedStr$intervalTxt$mealStr x $dur days".replace(Regex("\\s+"), " ").trim())
            stripBlocks.add("${drug.brandA.uppercase(Locale.US)} ${drug.dosage}\n${drug.stripComposition} ${formStripWord(drug.form)} IP")

            expectedMeds.add(
                ExpectedMed(
                    drugId = drug.id,
                    expectedBrandCore = drug.brandA,
                    expectedDispensedBrandCore = drug.brandA,
                    expectedDosage = drug.dosage,
                    expectedForm = drug.form,
                    expectedTimes = times,
                    expectedIntervalDays = interval,
                    expectedMealTiming = drug.defaultMeal,
                    expectedBodyAreaKeywords = emptyList(),
                    expectedTotalQuantity = null,
                    expectedDurationDays = dur,
                    expectedIsAsNeeded = isPrn,
                    expectedStatus = VerificationStatus.VERIFIED_EXACT,
                    expectedSalts = drug.canonicalSalts
                )
            )
        }

        return DiagnosisCase(
            caseId = caseId, numericId = numericId, specialty = specialty,
            bucket = Bucket.F_DUPLICATE, subCase = "F_${pair.pairId}",
            diagnosisText = diagnosis, doctorName = doctor, clinicName = clinic, dateText = dateText,
            rawPrescriptionText = rxLines.joinToString("\n"),
            pharmacyBillText = "",
            stripOcrText = stripBlocks.joinToString("\n\n"),
            stripFrontPath = "/bench/$caseId/front.jpg",
            stripBackPath = "/bench/$caseId/back.jpg",
            expectedMeds = expectedMeds,
            expectedDuplicateSalt = pair.sharedSalt,
            expectNoFalseDuplicateAlert = false
        )
    }

    // -------------------------------------------------------------------------
    // Bucket G: Scrambled Noisy Multi-Strips & Loose Unprinted Capsules
    // -------------------------------------------------------------------------

    private fun generateBucketG(
        caseId: String,
        numericId: Int,
        specialty: SpecialtyTemplate,
        doctor: String,
        clinic: String,
        diagnosis: String,
        dateText: String,
        rng: Random
    ): DiagnosisCase {
        val isScrambled = (numericId % 2 == 0)
        val medCount = if (isScrambled) 3 + rng.nextInt(3) else 2 + rng.nextInt(2) // 3..5 scrambled, 2..3 loose
        val drugs = pickDistinctSaltDrugs(specialty, medCount, rng)

        val rxLines = mutableListOf(clinic, "$doctor, MBBS, MD", "Date: $dateText", "Diagnosis: $diagnosis", "Rx:")
        val stripBlocks = mutableListOf<String>()
        val expectedMeds = mutableListOf<ExpectedMed>()

        val subCase = when {
            isScrambled -> "G1_scrambled_noisy_multi_strips"
            numericId % 4 == 1 -> "G2_all_loose_capsules_no_strip"
            else -> "G3_partial_strips_plus_loose_capsule"
        }

        drugs.forEachIndexed { idx, drug ->
            val prefix = cleanFormPrefix(drug.form, drug.brandA)
            val times = timesForCode(drug.defaultTimesCode)
            val isPrn = drug.defaultTimesCode == "PRN"
            val interval = drug.defaultIntervalDays
            val dur = drug.defaultDurationDays ?: 5
            val schedStr = cleanScheduleText(drug.defaultTimesCode)
            val intervalTxt = if (interval == 2) " alt. days" else if (interval == 7) " once weekly" else ""
            val mealStr = cleanMealText(drug.defaultMeal)

            rxLines.add("${idx + 1}. $prefix${drug.brandA} ${drug.dosage} — $schedStr$intervalTxt$mealStr x $dur days".replace(Regex("\\s+"), " ").trim())

            val hasStrip = when (subCase) {
                "G1_scrambled_noisy_multi_strips" -> true
                "G2_all_loose_capsules_no_strip" -> false
                else -> idx != drugs.lastIndex // last med is loose unprinted capsule!
            }

            if (hasStrip) {
                val n1 = noiseLinesPool[rng.nextInt(noiseLinesPool.size)]
                val n2 = noiseLinesPool[rng.nextInt(noiseLinesPool.size)]
                val n3 = noiseLinesPool[rng.nextInt(noiseLinesPool.size)]
                stripBlocks.add(
                    "$n1\n${drug.brandA.uppercase(Locale.US)} ${drug.dosage}\n$n2\n${drug.stripComposition} ${formStripWord(drug.form)} IP\n$n3"
                )
            }

            expectedMeds.add(
                ExpectedMed(
                    drugId = drug.id,
                    expectedBrandCore = drug.brandA,
                    expectedDispensedBrandCore = if (hasStrip) drug.brandA else null,
                    expectedDosage = drug.dosage,
                    expectedForm = drug.form,
                    expectedTimes = times,
                    expectedIntervalDays = interval,
                    expectedMealTiming = drug.defaultMeal,
                    expectedBodyAreaKeywords = emptyList(),
                    expectedTotalQuantity = null,
                    expectedDurationDays = dur,
                    expectedIsAsNeeded = isPrn,
                    expectedStatus = if (hasStrip) VerificationStatus.VERIFIED_EXACT else VerificationStatus.NEEDS_STRIP_PHOTO,
                    expectedSalts = drug.canonicalSalts
                )
            )
        }

        // Scramble strip order aggressively for G1
        if (isScrambled && stripBlocks.size >= 2) {
            stripBlocks.reverse()
            stripBlocks.shuffle(rng)
        }

        val finalStripText = when (subCase) {
            "G2_all_loose_capsules_no_strip" -> {
                // Half empty string, half pure batch/MRP noise with zero drug names
                if (numericId % 8 == 1) "" else "${noiseLinesPool[0]}\n${noiseLinesPool[1]}\n${noiseLinesPool[6]}"
            }
            else -> stripBlocks.joinToString("\n\n---\n\n")
        }

        return DiagnosisCase(
            caseId = caseId, numericId = numericId, specialty = specialty,
            bucket = Bucket.G_LOOSE_SCRAMBLED, subCase = subCase,
            diagnosisText = diagnosis, doctorName = doctor, clinicName = clinic, dateText = dateText,
            rawPrescriptionText = rxLines.joinToString("\n"),
            pharmacyBillText = "",
            stripOcrText = finalStripText,
            stripFrontPath = if (subCase == "G2_all_loose_capsules_no_strip") null else "/bench/$caseId/front.jpg",
            stripBackPath = if (subCase == "G2_all_loose_capsules_no_strip") null else "/bench/$caseId/back.jpg",
            expectedMeds = expectedMeds
        )
    }

    // =========================================================================
    // Real Engine Execution & Strict Zero-Fakery Evaluation
    // =========================================================================

    private fun evaluateCase(c: DiagnosisCase): CaseEvaluation {
        val startNanos = System.nanoTime()
        val failureCodes = mutableListOf<String>()
        val failureDetails = mutableListOf<String>()
        var parsedMedCount = 0
        var safetyAlerts: List<String> = emptyList()
        var schedulerOk = true
        var storageOk = true

        try {
            // 1. REAL PrescriptionParser.parse(...)
            val parsed: ParsedPrescriptionDraft = PrescriptionParser.parse(
                rawText = c.rawPrescriptionText,
                timeSlots = DEFAULT_SLOTS,
                engineUsed = "On-Device OCR",
                imagePath = "/bench/${c.caseId}/rx.jpg"
            )

            // Header checks
            if (c.doctorName.isNotBlank() && !parsed.doctorName.contains(c.doctorName.removePrefix("Dr. "), ignoreCase = true)) {
                failureCodes.add("HEADER_DOCTOR_MISMATCH")
                failureDetails.add("Doctor expected '${c.doctorName}', got '${parsed.doctorName}'")
            }
            if (c.diagnosisText.isNotBlank() && parsed.clinicalContext.isBlank()) {
                failureCodes.add("HEADER_CLINICAL_CONTEXT_MISSING")
                failureDetails.add("Expected clinicalContext for '${c.diagnosisText}', got blank")
            }

            // 2. REAL PrescriptionParser.triangulateOfflineWithStripText(...)
            val triangulated = PrescriptionParser.triangulateOfflineWithStripText(
                draft = parsed,
                stripOcrText = c.stripOcrText,
                stripFrontPath = c.stripFrontPath,
                stripBackPath = c.stripBackPath
            )
            parsedMedCount = triangulated.medications.size

            // 3. REAL PrescriptionParser.detectDuplicateSaltsAndMathWarnings(...)
            val detectedAlerts = PrescriptionParser.detectDuplicateSaltsAndMathWarnings(triangulated.medications)
            safetyAlerts = (triangulated.safetyAlerts + detectedAlerts).distinct()

            // Medication count check
            if (triangulated.medications.size != c.expectedMeds.size) {
                failureCodes.add("PARSE_MED_COUNT_MISMATCH")
                failureDetails.add(
                    "Expected ${c.expectedMeds.size} meds, got ${triangulated.medications.size}: " +
                        triangulated.medications.map { "${it.name}(${it.dosage})" }
                )
            }

            // Per-medication verification
            val pairCount = minOf(c.expectedMeds.size, triangulated.medications.size)
            for (i in 0 until pairCount) {
                val exp = c.expectedMeds[i]
                val act = triangulated.medications[i]
                verifyMedication(c, exp, act, safetyAlerts, failureCodes, failureDetails)
            }

            // Duplicate salt safety check
            if (c.expectedDuplicateSalt != null) {
                val hasDupAlert = safetyAlerts.any { alert ->
                    alert.contains("duplicate", ignoreCase = true) &&
                        alert.contains(c.expectedDuplicateSalt, ignoreCase = true)
                }
                if (!hasDupAlert) {
                    failureCodes.add("MISSING_DUPLICATE_SALT_ALERT_${c.expectedDuplicateSalt.uppercase(Locale.US).replace(" ", "_")}")
                    failureDetails.add("Expected duplicate salt alert for '${c.expectedDuplicateSalt}', got alerts=$safetyAlerts")
                }
            } else if (c.expectNoFalseDuplicateAlert) {
                val falseDup = safetyAlerts.firstOrNull { it.contains("Duplicate active ingredient", ignoreCase = true) }
                if (falseDup != null) {
                    failureCodes.add("FALSE_POSITIVE_DUPLICATE_SALT_ALERT")
                    failureDetails.add("Unexpected duplicate salt alert: $falseDup")
                }
            }

            // 4. REAL ReminderScheduler.computeNextTriggerDateTime(...) & 5. RxStorage.buildDailySchedule(...)
            val medications = triangulated.medications.mapIndexed { idx, d ->
                Medication(
                    id = "${c.caseId}_med_$idx",
                    prescriptionId = c.caseId,
                    name = d.name,
                    prescribedName = d.prescribedName,
                    dispensedBrandName = d.dispensedBrandName,
                    genericComposition = d.genericComposition,
                    dosage = d.dosage,
                    form = d.form,
                    times = d.times,
                    intervalDays = d.intervalDays,
                    mealTiming = d.mealTiming,
                    bodyAreaOrRoute = d.bodyAreaOrRoute,
                    frequencyLabel = d.frequencyLabel,
                    totalQuantity = d.totalQuantity,
                    durationDays = d.durationDays,
                    startDateEpochDay = BASE_DATE.toEpochDay(),
                    instructions = d.instructions,
                    isActive = true,
                    isAsNeeded = d.isAsNeeded,
                    verificationStatus = d.verificationStatus,
                    verificationNote = d.verificationNote,
                    safetyWarnings = d.safetyWarnings,
                    stripImagePath = d.stripImagePath
                )
            }

            schedulerOk = verifyReminderScheduler(medications, failureCodes, failureDetails)
            storageOk = verifyRxStorageDailySchedule(medications, failureCodes, failureDetails)
        } catch (t: Throwable) {
            val elapsed = (System.nanoTime() - startNanos) / 1_000L
            return CaseEvaluation(
                caseId = c.caseId,
                specialtySlug = c.specialty.slug,
                bucket = c.bucket,
                subCase = c.subCase,
                passed = false,
                crashed = true,
                latencyMicros = elapsed,
                failureCodes = listOf("ENGINE_CRASH_${t::class.java.simpleName}"),
                failureDetails = listOf("${t::class.java.name}: ${t.message}"),
                parsedMedCount = parsedMedCount,
                expectedMedCount = c.expectedMeds.size,
                safetyAlerts = safetyAlerts,
                schedulerPassed = false,
                storagePassed = false
            )
        }

        val elapsedMicros = (System.nanoTime() - startNanos) / 1_000L
        return CaseEvaluation(
            caseId = c.caseId,
            specialtySlug = c.specialty.slug,
            bucket = c.bucket,
            subCase = c.subCase,
            passed = failureCodes.isEmpty(),
            crashed = false,
            latencyMicros = elapsedMicros,
            failureCodes = failureCodes,
            failureDetails = failureDetails,
            parsedMedCount = parsedMedCount,
            expectedMedCount = c.expectedMeds.size,
            safetyAlerts = safetyAlerts,
            schedulerPassed = schedulerOk,
            storagePassed = storageOk
        )
    }

    private fun verifyMedication(
        c: DiagnosisCase,
        exp: ExpectedMed,
        act: DraftMedication,
        topAlerts: List<String>,
        failureCodes: MutableList<String>,
        failureDetails: MutableList<String>
    ) {
        val tag = "${exp.drugId}(${exp.expectedBrandCore})"

        // 1. Name check
        val expNameNorm = normalizeBrandCore(exp.expectedBrandCore)
        val actNameNorm = normalizeBrandCore(act.name)
        if (!actNameNorm.contains(expNameNorm) && !expNameNorm.contains(actNameNorm)) {
            failureCodes.add("MED_NAME_MISMATCH")
            failureDetails.add("$tag: name expected~'${exp.expectedBrandCore}', got '${act.name}'")
        } else if (act.name.length > exp.expectedBrandCore.length + 18) {
            failureCodes.add("MED_NAME_DIRTY_TRAILING_TEXT")
            failureDetails.add("$tag: dirty parsed name '${act.name}' (expected '${exp.expectedBrandCore}')")
        }

        // 2. Form check
        if (act.form != exp.expectedForm) {
            failureCodes.add("MED_FORM_MISMATCH_${exp.expectedForm.name}_GOT_${act.form.name}")
            failureDetails.add("$tag: form expected ${exp.expectedForm}, got ${act.form}")
        }

        // 3. Schedule times & PRN check
        if (act.isAsNeeded != exp.expectedIsAsNeeded) {
            failureCodes.add("MED_PRN_FLAG_MISMATCH")
            failureDetails.add("$tag: isAsNeeded expected ${exp.expectedIsAsNeeded}, got ${act.isAsNeeded}")
        }
        if (act.times != exp.expectedTimes) {
            failureCodes.add("MED_TIMES_MISMATCH_${c.subCase}")
            failureDetails.add("$tag: times expected ${exp.expectedTimes.map { it.formatted24h() }}, got ${act.times.map { it.formatted24h() }}")
        }

        // 4. IntervalDays check (daily / alt-days / weekly)
        if (act.intervalDays != exp.expectedIntervalDays) {
            failureCodes.add("MED_INTERVAL_DAYS_MISMATCH_EXP_${exp.expectedIntervalDays}_GOT_${act.intervalDays}")
            failureDetails.add("$tag: intervalDays expected ${exp.expectedIntervalDays}, got ${act.intervalDays}")
        }

        // 5. MealTiming check
        if (act.mealTiming != exp.expectedMealTiming) {
            failureCodes.add("MED_MEAL_TIMING_MISMATCH")
            failureDetails.add("$tag: mealTiming expected ${exp.expectedMealTiming}, got ${act.mealTiming}")
        }

        // 6. Quantity & Duration check
        if (exp.expectedTotalQuantity != null && act.totalQuantity != exp.expectedTotalQuantity) {
            failureCodes.add("MED_QUANTITY_MISMATCH")
            failureDetails.add("$tag: totalQuantity expected ${exp.expectedTotalQuantity}, got ${act.totalQuantity}")
        }
        if (exp.expectedDurationDays != null && act.durationDays != exp.expectedDurationDays) {
            failureCodes.add("MED_DURATION_DAYS_MISMATCH_${c.subCase}")
            failureDetails.add("$tag: durationDays expected ${exp.expectedDurationDays}, got ${act.durationDays}")
        }

        // 7. Body Area / Route check
        for (kw in exp.expectedBodyAreaKeywords) {
            if (!act.bodyAreaOrRoute.contains(kw, ignoreCase = true)) {
                failureCodes.add("MED_BODY_AREA_MISSING")
                failureDetails.add("$tag: bodyAreaOrRoute expected '$kw', got '${act.bodyAreaOrRoute}'")
            }
        }

        // 8. Confidence note check (Bucket C4 missing frequency)
        if (exp.expectConfidenceNote && act.confidenceNote.isBlank()) {
            failureCodes.add("MISSING_DEFAULT_FREQ_CONFIDENCE_NOTE")
            failureDetails.add("$tag: expected non-blank confidenceNote for inferred default schedule")
        }

        // 9. Dosage check (post-triangulation so Bucket C1 backfill is validated!)
        if (exp.expectedDosage.isNotBlank()) {
            if (act.dosage.isBlank()) {
                val code = if (exp.expectDosageBackfilled) "DOSAGE_BACKFILL_FAILED" else "DOSAGE_EXTRACTION_EMPTY"
                failureCodes.add(code)
                failureDetails.add("$tag: dosage expected '${exp.expectedDosage}', got blank")
            } else if (!dosagesMatch(exp.expectedDosage, act.dosage)) {
                val code = if (exp.expectDosageBackfilled) "DOSAGE_BACKFILL_VALUE_MISMATCH" else "DOSAGE_VALUE_MISMATCH"
                failureCodes.add(code)
                failureDetails.add("$tag: dosage expected '${exp.expectedDosage}', got '${act.dosage}'")
            }
        }

        // 10. Triangulation VerificationStatus check
        val statusOk = when {
            c.subCase == "C3_cut_strip_foil_only_no_bill" ->
                act.verificationStatus == VerificationStatus.VERIFIED_EXACT ||
                    act.verificationStatus == VerificationStatus.VERIFIED_SUBSTITUTE
            else -> act.verificationStatus == exp.expectedStatus
        }
        if (!statusOk) {
            failureCodes.add("VERIFY_STATUS_EXP_${exp.expectedStatus.name}_GOT_${act.verificationStatus.name}")
            failureDetails.add(
                "$tag: status expected ${exp.expectedStatus}, got ${act.verificationStatus} " +
                    "(dispensed='${act.dispensedBrandName}', salt='${act.genericComposition}', note='${act.verificationNote}')"
            )
        }

        // 11. Bucket D: Dispensed brand substitute name check
        if (exp.expectedStatus == VerificationStatus.VERIFIED_SUBSTITUTE && !exp.expectedDispensedBrandCore.isNullOrBlank()) {
            val expDisp = normalizeBrandCore(exp.expectedDispensedBrandCore)
            val actDisp = normalizeBrandCore(act.dispensedBrandName)
            if (actDisp.isBlank() || (!actDisp.contains(expDisp) && !expDisp.contains(actDisp))) {
                failureCodes.add("SUBSTITUTE_DISPENSED_BRAND_MISMATCH")
                failureDetails.add("$tag: dispensedBrand expected~'${exp.expectedDispensedBrandCore}', got '${act.dispensedBrandName}'")
            }
        }

        // 12. Generic salt presence check for all verified / substitute meds
        if (exp.expectedStatus == VerificationStatus.VERIFIED_EXACT || exp.expectedStatus == VerificationStatus.VERIFIED_SUBSTITUTE) {
            if (act.genericComposition.isBlank()) {
                failureCodes.add("GENERIC_COMPOSITION_EMPTY")
                failureDetails.add("$tag: expected genericComposition containing ${exp.expectedSalts}, got blank")
            } else {
                val normComp = act.genericComposition.lowercase(Locale.US)
                val missingSalts = exp.expectedSalts.filterNot { salt -> matchesSaltLoose(salt, normComp) }
                if (missingSalts.isNotEmpty()) {
                    failureCodes.add("GENERIC_COMPOSITION_SALT_MISSING")
                    failureDetails.add("$tag: genericComposition '${act.genericComposition}' missing salts $missingSalts")
                }
            }
        }

        // 13. Bucket E: Mismatch alert completeness check
        if (exp.expectedStatus == VerificationStatus.MISMATCH_ALERT) {
            if (act.verificationNote.isBlank() || act.safetyWarnings.isEmpty()) {
                failureCodes.add("MISMATCH_MISSING_EXPLANATION")
                failureDetails.add("$tag: MISMATCH_ALERT missing verificationNote or safetyWarnings")
            }
            if (topAlerts.none { it.contains(act.name, ignoreCase = true) || it.contains("mismatch", ignoreCase = true) }) {
                failureCodes.add("MISMATCH_MISSING_TOP_SAFETY_ALERT")
                failureDetails.add("$tag: top-level safetyAlerts missing mismatch notice: $topAlerts")
            }
        }
    }

    private fun verifyReminderScheduler(
        medications: List<Medication>,
        failureCodes: MutableList<String>,
        failureDetails: MutableList<String>
    ): Boolean {
        var ok = true
        for (med in medications) {
            val start = LocalDate.ofEpochDay(med.startDateEpochDay)
            val interval = med.safeIntervalDays.toLong()

            if (med.isAsNeeded) {
                val trig = ReminderScheduler.computeNextTriggerDateTime(
                    med, ReminderTime(8, 0), start.atTime(7, 0)
                )
                if (trig != null) {
                    ok = false
                    failureCodes.add("SCHEDULER_PRN_RETURNED_TRIGGER")
                    failureDetails.add("${med.name}: PRN med should return null trigger, got $trig")
                }
                continue
            }

            for (time in med.times) {
                // Case 1: 10 minutes before slot on start day -> fires same day
                val beforeSlot = if (time.hour == 0 && time.minute < 10) {
                    start.minusDays(1).atTime(23, 50)
                } else {
                    start.atTime(time.hour, time.minute).minusMinutes(10)
                }
                val trigSameDay = ReminderScheduler.computeNextTriggerDateTime(med, time, beforeSlot)
                val expectedSameDay = start.atTime(time.hour, time.minute)
                if (trigSameDay != expectedSameDay) {
                    ok = false
                    failureCodes.add("SCHEDULER_SAME_DAY_MISMATCH")
                    failureDetails.add("${med.name}: beforeSlot=$beforeSlot expected $expectedSameDay, got $trigSameDay")
                }

                // Case 2: 10 minutes after slot on start day -> advances by intervalDays (unless course expired)
                val afterSlot = start.atTime(time.hour, time.minute).plusMinutes(10)
                val trigNext = ReminderScheduler.computeNextTriggerDateTime(med, time, afterSlot)
                val nextDate = start.plusDays(interval)
                val endExcl = med.durationDays?.let { start.plusDays(it.toLong()) }
                val expectedNext = if (endExcl != null && !nextDate.isBefore(endExcl)) null else nextDate.atTime(time.hour, time.minute)
                if (trigNext != expectedNext) {
                    ok = false
                    failureCodes.add("SCHEDULER_INTERVAL_ADVANCE_MISMATCH")
                    failureDetails.add("${med.name} (interval=$interval, dur=${med.durationDays}): afterSlot expected $expectedNext, got $trigNext")
                }

                // Case 3: Off-day alignment for intervalDays > 1 (e.g. alternate days = 2, weekly = 7)
                if (interval > 1L) {
                    val offDayMorning = start.plusDays(1).atTime(6, 0)
                    val trigFromOffDay = ReminderScheduler.computeNextTriggerDateTime(med, time, offDayMorning)
                    if (trigFromOffDay != expectedNext) {
                        ok = false
                        failureCodes.add("SCHEDULER_OFF_DAY_ALIGN_MISMATCH")
                        failureDetails.add("${med.name} (interval=$interval): offDay expected $expectedNext, got $trigFromOffDay")
                    }
                }

                // Case 4: Course expiry bound -> MUST return null once epochDay >= start + durationDays
                if (endExcl != null) {
                    val afterExpiry = endExcl.atTime(6, 0)
                    val trigExpired = ReminderScheduler.computeNextTriggerDateTime(med, time, afterExpiry)
                    if (trigExpired != null) {
                        ok = false
                        failureCodes.add("SCHEDULER_EXPIRED_COURSE_STILL_FIRED")
                        failureDetails.add("${med.name} (dur=${med.durationDays}): expected null after expiry $endExcl, got $trigExpired")
                    }
                }
            }
        }
        return ok
    }

    private fun verifyRxStorageDailySchedule(
        medications: List<Medication>,
        failureCodes: MutableList<String>,
        failureDetails: MutableList<String>
    ): Boolean {
        var ok = true
        val startEpoch = BASE_DATE.toEpochDay()
        val snapshot = RxDatabaseSnapshot(medications = medications)

        // Check Day 0, Day 1, Day 2, Day 7, and Post-Max-Expiry day
        val maxFiniteDur = medications.mapNotNull { it.durationDays }.maxOrNull() ?: 30
        val checkOffsets = listOf(0L, 1L, 2L, 7L, maxFiniteDur.toLong() + 1L)

        for (offset in checkOffsets) {
            val day = startEpoch + offset
            val expectedDoseCount = medications.sumOf { med ->
                if (!med.isActive || med.isAsNeeded || med.times.isEmpty()) {
                    0
                } else {
                    val withinDur = med.durationDays == null || offset < med.durationDays.toLong()
                    val onInterval = (offset % med.safeIntervalDays.toLong()) == 0L
                    if (withinDur && onInterval) med.times.size else 0
                }
            }
            val actualItems = RxStorage.buildDailySchedule(snapshot, day)
            if (actualItems.size != expectedDoseCount) {
                ok = false
                failureCodes.add("STORAGE_DAILY_SCHEDULE_COUNT_MISMATCH")
                failureDetails.add("day+$offset: expected $expectedDoseCount doses, got ${actualItems.size}")
            }
            // Check sorting order (ascending minutesOfDay)
            for (i in 1 until actualItems.size) {
                if (actualItems[i].time.minutesOfDay < actualItems[i - 1].time.minutesOfDay) {
                    ok = false
                    failureCodes.add("STORAGE_DAILY_SCHEDULE_UNSORTED")
                    failureDetails.add("day+$offset: items out of chronological order")
                    break
                }
            }
        }

        // Also test marking first dose TAKEN + computeAdherence on Day 0
        val day0Items = RxStorage.buildDailySchedule(snapshot, startEpoch)
        if (day0Items.isNotEmpty()) {
            val first = day0Items.first()
            val logEntry = DoseLogEntry(
                doseKey = DoseKeys.build(first.medication.id, startEpoch, first.time),
                medicationId = first.medication.id,
                epochDay = startEpoch,
                hour = first.time.hour,
                minute = first.time.minute,
                status = DoseStatus.TAKEN
            )
            val loggedSnapshot = snapshot.copy(doseLogs = listOf(logEntry))
            val loggedItems = RxStorage.buildDailySchedule(loggedSnapshot, startEpoch)
            val adherence = RxStorage.computeAdherence(loggedItems, medications, LocalTime.of(10, 0))
            if (adherence.takenToday != 1 || adherence.totalToday != day0Items.size) {
                ok = false
                failureCodes.add("STORAGE_ADHERENCE_MISMATCH")
                failureDetails.add("Expected takenToday=1 total=${day0Items.size}, got taken=${adherence.takenToday} total=${adherence.totalToday}")
            }
        }
        return ok
    }

    // =========================================================================
    // Helper Functions
    // =========================================================================

    private fun resolveRepoRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".").canonicalFile
        return when {
            File(cwd, "settings.gradle.kts").exists() -> cwd
            cwd.parentFile != null && File(cwd.parentFile, "settings.gradle.kts").exists() -> cwd.parentFile
            else -> cwd
        }
    }

    private fun timesForCode(code: String): List<ReminderTime> = when (code) {
        "1-0-0" -> listOf(DEFAULT_SLOTS.morning())
        "0-0-1" -> listOf(DEFAULT_SLOTS.evening())
        "HS" -> listOf(DEFAULT_SLOTS.bedtime())
        "1-0-1" -> listOf(DEFAULT_SLOTS.morning(), DEFAULT_SLOTS.evening())
        "M/N" -> listOf(DEFAULT_SLOTS.morning(), DEFAULT_SLOTS.bedtime())
        "1-1-1" -> listOf(DEFAULT_SLOTS.morning(), DEFAULT_SLOTS.afternoon(), DEFAULT_SLOTS.evening())
        "QID" -> listOf(DEFAULT_SLOTS.morning(), DEFAULT_SLOTS.afternoon(), DEFAULT_SLOTS.evening(), DEFAULT_SLOTS.bedtime())
        "7:00 AM" -> listOf(ReminderTime(7, 0))
        "PRN" -> emptyList()
        else -> listOf(DEFAULT_SLOTS.morning())
    }

    private fun cleanScheduleText(code: String): String = when (code) {
        "1-0-0" -> "1-0-0"
        "0-0-1" -> "0-0-1"
        "HS" -> "HS"
        "1-0-1" -> "1-0-1"
        "M/N" -> "M/N"
        "1-1-1" -> "1-1-1"
        "QID" -> "1-1-1-1"
        "7:00 AM" -> "at 7:00 AM"
        "PRN" -> "SOS"
        else -> "OD"
    }

    private fun cleanMealText(meal: MealTiming): String = when (meal) {
        MealTiming.BEFORE_FOOD -> " Before food"
        MealTiming.AFTER_FOOD -> " After food"
        MealTiming.WITH_FOOD -> " With food"
        MealTiming.EMPTY_STOMACH -> " Empty stomach"
        MealTiming.ANYTIME -> ""
    }

    private fun cleanFormPrefix(form: MedicationForm, brandName: String): String {
        val lower = brandName.lowercase(Locale.US)
        return when (form) {
            MedicationForm.TABLET -> "Tab. "
            MedicationForm.CAPSULE -> "Cap. "
            MedicationForm.SYRUP -> "Syp. "
            MedicationForm.DROPS -> "Eye Drops "
            MedicationForm.INHALER -> "Inhaler "
            MedicationForm.TOPICAL -> if (lower.contains("cream") || lower.contains("gel") || lower.contains("oint")) "" else "Cream "
            MedicationForm.SOAP -> if (lower.contains("soap") || lower.contains("wash")) "" else "Soap "
            MedicationForm.LOTION -> if (lower.contains("lotion")) "" else "Lotion "
            MedicationForm.INJECTION -> "Inj. "
            MedicationForm.OTHER -> ""
        }
    }

    private fun formStripWord(form: MedicationForm): String = when (form) {
        MedicationForm.TABLET -> "Tablets"
        MedicationForm.CAPSULE -> "Capsules"
        MedicationForm.SYRUP -> "Oral Suspension"
        MedicationForm.DROPS -> "Drops"
        MedicationForm.INHALER -> "Inhaler"
        MedicationForm.TOPICAL -> "Cream"
        MedicationForm.SOAP -> "Cleansing Bar"
        MedicationForm.LOTION -> "Lotion"
        MedicationForm.INJECTION -> "Injection"
        MedicationForm.OTHER -> "Pack"
    }

    private fun normalizeBrandCore(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace(Regex("""\b(tab(?:let)?s?|cap(?:sule)?s?|syp|syrup|cream|gel|ointment|oint|lotion|soap|face\s*wash|wash|inhaler|eye\s*drops?|drops?|duo|dry|sr|xr|er)\b"""), "")
            .replace(Regex("""[^a-z0-9]"""), "")
            .trim()
    }

    private fun dosagesMatch(expected: String, actual: String): Boolean {
        val normExp = expected.lowercase(Locale.US).replace(Regex("""\s+"""), "").replace("w/w", "").replace("w/v", "")
        val normAct = actual.lowercase(Locale.US).replace(Regex("""\s+"""), "").replace("w/w", "").replace("w/v", "")
        if (normExp == normAct) return true

        val expNums = Regex("""\d+(?:\.\d+)?""").findAll(normExp).mapNotNull { it.value.toDoubleOrNull() }.toList()
        val actNums = Regex("""\d+(?:\.\d+)?""").findAll(normAct).mapNotNull { it.value.toDoubleOrNull() }.toList()
        if (expNums.isEmpty() || actNums.isEmpty()) return false

        // Exact numeric list match (same order or set)
        if (expNums.size == actNums.size && expNums.zip(actNums).all { (a, b) -> abs(a - b) <= 0.01 }) {
            return true
        }
        // Combined FDC strength match (e.g. expected "325 mg", actual "200 mg + 125 mg" or vice versa)
        if (expNums.size == 1 && actNums.size >= 2 && abs(actNums.sum() - expNums[0]) <= 1.0) return true
        if (actNums.size == 1 && expNums.size >= 2 && abs(expNums.sum() - actNums[0]) <= 1.0) return true

        return false
    }

    private fun matchesSaltLoose(canonicalSalt: String, normComp: String): Boolean {
        if (normComp.contains(canonicalSalt)) return true
        return when (canonicalSalt) {
            "paracetamol" -> normComp.contains("acetaminophen")
            "amoxicillin" -> normComp.contains("amoxycillin")
            "clavulanate" -> normComp.contains("clavulan")
            "levothyroxine" -> normComp.contains("thyroxine")
            "cephalexin" -> normComp.contains("cefalexin")
            "cholecalciferol" -> normComp.contains("vitamin d3") || normComp.contains("vit d3")
            "gentle emollient cleanser" -> normComp.contains("aloe") || normComp.contains("glycerin") || normComp.contains("emollient")
            else -> false
        }
    }

    private fun round2(v: Double): Double = kotlin.math.round(v * 100.0) / 100.0

    // =========================================================================
    // JSONL, Report & Sample Formatters
    // =========================================================================

    private fun buildDiagnosisJsonlRecord(c: DiagnosisCase, e: CaseEvaluation): JsonObject = buildJsonObject {
        put("id", c.caseId)
        put("specialty", c.specialty.slug)
        put("bucket", c.bucket.code)
        put("sub_case", c.subCase)
        put("diagnosis", c.diagnosisText)
        put("doctor", c.doctorName)
        put("clinic", c.clinicName)
        put("date", c.dateText)
        put("prescription_text", c.rawPrescriptionText)
        if (c.pharmacyBillText.isNotBlank()) put("pharmacy_bill_text", c.pharmacyBillText)
        put("strip_ocr_text", c.stripOcrText)
        put("expected_med_count", e.expectedMedCount)
        put("parsed_med_count", e.parsedMedCount)
        put("passed", e.passed)
        put("crashed", e.crashed)
        put("scheduler_passed", e.schedulerPassed)
        put("storage_passed", e.storagePassed)
        put("latency_micros", e.latencyMicros)
        put("failure_codes", buildJsonArray { e.failureCodes.distinct().forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        put("safety_alerts", buildJsonArray { e.safetyAlerts.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
    }

    private fun buildFailureExampleJson(c: DiagnosisCase, e: CaseEvaluation): JsonObject = buildJsonObject {
        put("case_id", c.caseId)
        put("specialty", c.specialty.slug)
        put("bucket", c.bucket.code)
        put("sub_case", c.subCase)
        put("failure_codes", buildJsonArray { e.failureCodes.distinct().forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        put("failure_details", buildJsonArray { e.failureDetails.take(6).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        put("prescription_text", c.rawPrescriptionText)
        put("strip_ocr_text", c.stripOcrText.take(400))
    }

    private fun renderReadableSample(c: DiagnosisCase, e: CaseEvaluation): String = buildString {
        appendLine("======================================================================")
        appendLine("CASE ID:    ${c.caseId}")
        appendLine("SPECIALTY:  ${c.specialty.displayName} (${c.specialty.slug})")
        appendLine("BUCKET:     ${c.bucket.label}")
        appendLine("SUB-CASE:   ${c.subCase}")
        appendLine("VERDICT:    ${if (e.passed) "PASS" else "FAIL"} (latency=${e.latencyMicros}us, scheduler=${e.schedulerPassed}, storage=${e.storagePassed})")
        appendLine("======================================================================")
        appendLine()
        appendLine("--- PRESCRIPTION OCR ---")
        appendLine(c.rawPrescriptionText)
        appendLine()
        if (c.pharmacyBillText.isNotBlank()) {
            appendLine("--- PHARMACY BILL ---")
            appendLine(c.pharmacyBillText)
            appendLine()
        }
        appendLine("--- MEDICINE STRIP OCR ---")
        appendLine(c.stripOcrText.ifBlank { "(NONE — loose capsules / no strip photo)" })
        appendLine()
        appendLine("--- SAFETY ALERTS EMITTED ---")
        if (e.safetyAlerts.isEmpty()) appendLine("(none)") else e.safetyAlerts.forEach { appendLine("- $it") }
        appendLine()
        appendLine("--- FAILURES (${e.failureCodes.size}) ---")
        if (e.failureDetails.isEmpty()) appendLine("(none)") else e.failureDetails.forEach { appendLine("* $it") }
    }
}
