package com.rxpulse.app.scanner

import com.rxpulse.app.model.DraftMedication
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.TimeSlotPreferences
import com.rxpulse.app.model.VerificationStatus
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic on-device medical prescription parser & offline Indian strip triangulation engine.
 * Supports:
 * - Indian clinic shorthand: T. / Tab., Cap., Syp., E/A, L/A, Soap, Lotion, Cream, Oint.,
 *   ✓ M / ✓ N, M/A/N, B/F, A/F, E/S, alt. days / alternate days / every 2 days, weekly,
 *   circled/parenthesized quantities like (6), (10), (30) or #10.
 * - Clinical context extraction: c/o ..., Δ: ..., Diagnosis: ..., Dx: ...
 * - Quantity-to-Duration math self-verification & alternate-day auto-confirmation.
 * - Offline medicine strip OCR triangulation (exact brand, pharmacist salt substitute, strength mismatch).
 * - Duplicate active ingredient (salt) and math conflict detection.
 */
object PrescriptionParser {

    private val formPrefixRegex = Regex(
        """^(?:rx[:.\s]*)?(?:\d+[.)]\s*|[•\-*]\s*)?(?:(?:e\s*/\s*a|l\s*/\s*a)\b\.?\s*)?(t\.\s*|tab(?:let)?s?|cap(?:sule)?s?|syp|syrup|susp(?:ension)?|inj(?:ection)?|drop(?:s)?|eye\s*drops?|ear\s*drops?|nasal\s*drops?|inhaler|rotacap|respules?|oint(?:ment)?|cream|gel|lotion|soap|face\s*wash|body\s*wash|wash|powder|sachet|patch)\b\.?\s*""",
        RegexOption.IGNORE_CASE
    )

    private val routePrefixOnlyRegex = Regex(
        """^(?:rx[:.\s]*)?(?:\d+[.)]\s*|[•\-*]\s*)?(e\s*/\s*a|l\s*/\s*a)\b\.?\s*""",
        RegexOption.IGNORE_CASE
    )

    private val inlineFormOrRouteRegex = Regex(
        """\b(tab(?:let)?s?|cap(?:sule)?s?|syp|syrup|susp(?:ension)?|inj(?:ection)?|eye\s*drops?|ear\s*drops?|nasal\s*drops?|drops?|inhaler|rotacap|respules?|oint(?:ment)?|cream|gel|lotion|soap|face\s*wash|body\s*wash|wash|powder|sachet|patch|e\s*/\s*a|l\s*/\s*a)\b""",
        RegexOption.IGNORE_CASE
    )

    private val numberedItemRegex = Regex("""^(?:\d+[.)]\s*|[•\-*]\s+)""")

    private val concentrationSlashRegex = Regex(
        """\b(\d+(?:\.\d+)?)\s*(mg|mcg|ug|µg|g|gm|iu)\s*/\s*(\d+(?:\.\d+)?)?\s*(ml)\b""",
        RegexOption.IGNORE_CASE
    )

    private val dosageRegex = Regex(
        """\b(\d+(?:\.\d+)?\s*(?:mg|mcg|ug|µg|g|gm|iu)\s*/\s*(?:\d+(?:\.\d+)?)?\s*ml\b|\d+(?:\.\d+)?\s*%(?:\s*(?:w/w|w/v|v/v)\b)?|\d+(?:\.\d+)?(?:\s*/\s*\d+(?:\.\d+)?)?\s*(?:mg|mcg|ug|µg|g|gm|ml|iu|units?|puffs?|drops?|tsp|tbsp)\b)""",
        RegexOption.IGNORE_CASE
    )

    // Bare Indian tablet/capsule strength right after brand name, e.g. "CEFPO CV 325 (6)" or "PANTRAT 40 (5)"
    private val bareIndianStrengthRegex = Regex(
        """(?<=[A-Za-z]\s)(\d{1,4}(?:\.\d+)?)(?=\s*(?:$|\(|#|—|-|–|\||,|/|;|\b(?:od|bd|tds|qid|hs|qhs|prn|sos|after|before|empty|with|a/f|b/f|e/s|morning|night|evening|alt|alternate|weekly|daily|for|x|×|✓|✔|√)))""",
        RegexOption.IGNORE_CASE
    )

    // Matches 1-0-1, 1 - 1 - 1, 0-0-1, 1-1-1-1, ½-0-½, 0.5-0-0.5
    private val slotPatternRegex = Regex(
        """\b([0-3½¼¾](?:\.\d+)?)\s*[-–/]\s*([0-3½¼¾](?:\.\d+)?)\s*[-–/]\s*([0-3½¼¾](?:\.\d+)?)(?:\s*[-–/]\s*([0-3½¼¾](?:\.\d+)?))?\b"""
    )

    // Indian clinic checkmark slots: ✓ M, ✓ N, ✓ A, ✓ E or M ✓ / N ✓
    private val checkmarkSlotRegex = Regex(
        """(?:[✓✔√]\s*([MANE])\b|\b([MANE])\s*[✓✔√])""",
        RegexOption.IGNORE_CASE
    )

    // M/A/N or M-A-N or M/N shorthand
    private val manShorthandRegex = Regex(
        """\b(M\s*[/\-&+]\s*A\s*[/\-&+]\s*N|M\s*[/\-&+]\s*N|M\s*[/\-&+]\s*E)\b""",
        RegexOption.IGNORE_CASE
    )

    // Circled/parenthesized or hashed quantities: (6), (10), (30), #10, Qty: 10
    private val quantityRegex = Regex(
        """(?:\(\s*(\d{1,3})\s*\)|#\s*(\d{1,3})\b|\b(?:qty|quantity|total)[:.\s]*(\d{1,3})\b)""",
        RegexOption.IGNORE_CASE
    )

    private val durationDaysRegex = Regex(
        """(?:for|x|×|duration[:\s]*)\s*(\d{1,3})\s*(days?|d|weeks?|wks?|w|months?|mos?|m)\b|\b(\d{1,3})\s*(days?|weeks?|wks?|months?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val everyHoursRegex = Regex(
        """\b(?:q|every)\s*(\d{1,2})\s*(?:h|hr|hrs|hours?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val intervalAlternateRegex = Regex(
        """\b(alt\.?\s*days?|alternate\s*days?|every\s*2\s*days?|every\s*other\s*day|q\.?o\.?d\.?|e\.?o\.?d\.?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val intervalEveryNDaysRegex = Regex(
        """\bevery\s*(\d{1,2})\s*days?\b""",
        RegexOption.IGNORE_CASE
    )

    private val intervalWeeklyRegex = Regex(
        """\b(weekly|once\s*(?:a\s*)?week|every\s*week|once\s*weekly)\b""",
        RegexOption.IGNORE_CASE
    )

    private val explicitTimesPerDayRegex = Regex(
        """\b(once|twice|thrice|1\s*time|2\s*times|3\s*times|4\s*times)\s*(?:a\s*day|daily|per\s*day)\b""",
        RegexOption.IGNORE_CASE
    )

    private val explicitClockRegex = Regex(
        """\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b""",
        RegexOption.IGNORE_CASE
    )

    private val doctorRegex = Regex(
        """\b(Dr\.?\s+[A-Z][A-Za-z.\s]{2,35})"""
    )

    private val dateRegex = Regex(
        """\b(\d{1,2}[/-]\d{1,2}[/-]\d{2,4}|(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\s+\d{1,2},?\s+\d{2,4}|\d{1,2}\s+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\s+\d{2,4})\b""",
        RegexOption.IGNORE_CASE
    )

    private val clinicalContextLineRegex = Regex(
        """^(?:c\s*/\s*o|Δ|dx|diagnosis|chief\s*complaints?|complaints?|symptoms?|impression|k\s*/\s*c\s*/\s*o|h\s*/\s*o)\s*[:.\-]?\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val standaloneClinicalConditions = listOf(
        "fever", "viral fever", "acne", "acne vulgaris", "urti", "uti", "gastritis",
        "dermatitis", "eczema", "psoriasis", "pharyngitis", "tonsillitis", "bronchitis",
        "allergic rhinitis", "sinusitis", "migraine", "hypertension", "diabetes",
        "hypothyroidism", "fungal infection", "tinea", "dandruff", "seborrheic"
    )

    private val skipHeaderKeywords = listOf(
        "patient name", "patient:", "age:", "sex:", "gender:", "weight:", "bp:", "pulse:",
        "temp:", "diagnosis:", "dx:", "c/o", "chief complaint", "symptoms:", "allergies:",
        "follow up", "follow-up", "review after", "next visit", "signature", "reg no",
        "reg. no", "license", "phone:", "tel:", "mobile:", "email:", "address:", "hospital",
        "clinic", "medical center", "pharmacy", "date:", "vitals", "spo2", "height:",
        "complaints:", "impression:"
    )

    // Curated Indian clinic brand & generic salt catalog for offline triangulation & duplicate salt alerts
    private data class IndianDrugEntry(
        val id: String,
        val canonicalSalts: List<String>,
        val compositionDisplay: String,
        val knownBrands: List<String>,
        val saltKeywords: List<String>
    )

    private val indianDrugCatalog: List<IndianDrugEntry> = listOf(
        IndianDrugEntry(
            id = "cefpo_cv",
            canonicalSalts = listOf("cefpodoxime", "clavulanate"),
            compositionDisplay = "Cefpodoxime Proxetil + Potassium Clavulanate",
            knownBrands = listOf(
                "cefpo cv", "cefpocv", "cefpo-cv", "gudcef cv", "gudcef-cv",
                "mahacef cv", "mahacef-cv", "swich cv", "cepodem xp", "cefoprox cv", "monocept cv"
            ),
            saltKeywords = listOf("cefpodoxime", "clavulanate", "clavulanic")
        ),
        IndianDrugEntry(
            id = "cefpodoxime",
            canonicalSalts = listOf("cefpodoxime"),
            compositionDisplay = "Cefpodoxime Proxetil",
            knownBrands = listOf("cefpo", "gudcef", "mahacef", "cepodem", "cefoprox", "swich", "cefpodoxime"),
            saltKeywords = listOf("cefpodoxime")
        ),
        IndianDrugEntry(
            id = "aceclofenac_para_serra",
            canonicalSalts = listOf("aceclofenac", "paracetamol", "serratiopeptidase"),
            compositionDisplay = "Aceclofenac + Paracetamol + Serratiopeptidase",
            knownBrands = listOf(
                "zerodol sp", "zerodol-sp", "acenext sp", "acenext-sp",
                "hifenac d", "hifenac-d", "signoflam", "aceclo sera"
            ),
            saltKeywords = listOf("aceclofenac", "paracetamol", "serratiopeptidase")
        ),
        IndianDrugEntry(
            id = "aceclofenac_para",
            canonicalSalts = listOf("aceclofenac", "paracetamol"),
            compositionDisplay = "Aceclofenac + Paracetamol",
            knownBrands = listOf(
                "acenext p", "acenext-p", "acenext", "zerodol p", "zerodol-p",
                "hifenac p", "hifenac-p", "acemiz plus", "dolokind plus",
                "aldigesic p", "aceclo plus", "movexx plus"
            ),
            saltKeywords = listOf("aceclofenac", "paracetamol")
        ),
        IndianDrugEntry(
            id = "pantoprazole_dom",
            canonicalSalts = listOf("pantoprazole", "domperidone"),
            compositionDisplay = "Pantoprazole + Domperidone",
            knownBrands = listOf(
                "pan d", "pan-d", "pantop d", "pantop-d", "pantop dsr",
                "pantocid dsr", "pantodac dsr", "pantrat dsr", "pantrat d"
            ),
            saltKeywords = listOf("pantoprazole", "domperidone")
        ),
        IndianDrugEntry(
            id = "pantoprazole",
            canonicalSalts = listOf("pantoprazole"),
            compositionDisplay = "Pantoprazole",
            knownBrands = listOf(
                "pantrat", "pantop", "pan 40", "pan-40", "pan 20", "pan-20",
                "pantocid", "pantodac", "pantin", "topp", "pantoprazole"
            ),
            saltKeywords = listOf("pantoprazole")
        ),
        IndianDrugEntry(
            id = "isotretinoin",
            canonicalSalts = listOf("isotretinoin"),
            compositionDisplay = "Isotretinoin",
            knownBrands = listOf("zitblow", "isotroin", "sotret", "tretiva", "acutret", "isobest", "isotretinoin"),
            saltKeywords = listOf("isotretinoin")
        ),
        IndianDrugEntry(
            id = "tretinoin",
            canonicalSalts = listOf("tretinoin"),
            compositionDisplay = "Tretinoin",
            knownBrands = listOf("tretin", "retino a", "retino-a", "a ret", "a-ret", "revize", "tretinoin"),
            saltKeywords = listOf("tretinoin")
        ),
        IndianDrugEntry(
            id = "clobetasol_salicylic",
            canonicalSalts = listOf("clobetasol", "salicylic acid"),
            compositionDisplay = "Clobetasol Propionate + Salicylic Acid",
            knownBrands = listOf("propysalic", "propysalic nf", "propysalic-nf", "salibeta", "clobetamil", "halovate s"),
            saltKeywords = listOf("clobetasol", "salicylic")
        ),
        IndianDrugEntry(
            id = "salicylic_acid",
            canonicalSalts = listOf("salicylic acid"),
            compositionDisplay = "Salicylic Acid",
            knownBrands = listOf("saslic", "salicylix", "salicylic", "acne aid"),
            saltKeywords = listOf("salicylic")
        ),
        IndianDrugEntry(
            id = "dew_soft",
            canonicalSalts = listOf("gentle emollient cleanser"),
            compositionDisplay = "Gentle Moisturizing Emollient / Aloe & Glycerin",
            knownBrands = listOf("dew soft", "dewsoft", "cetaphil", "moiz", "episof", "episoft"),
            saltKeywords = listOf("aloe vera", "glycerin", "cetyl alcohol", "emollient")
        ),
        IndianDrugEntry(
            id = "amox_clav",
            canonicalSalts = listOf("amoxicillin", "clavulanate"),
            compositionDisplay = "Amoxicillin + Potassium Clavulanate",
            knownBrands = listOf(
                "augmentin", "moxikind cv", "moxikind-cv", "clavam",
                "amoxyclav", "moxclav", "advent", "mega cv", "sensiclav"
            ),
            saltKeywords = listOf("amoxicillin", "amoxycillin", "clavulanate", "clavulanic")
        ),
        IndianDrugEntry(
            id = "amoxicillin",
            canonicalSalts = listOf("amoxicillin"),
            compositionDisplay = "Amoxicillin",
            knownBrands = listOf("mox", "almox", "novamox", "amoxycillin", "amoxicillin"),
            saltKeywords = listOf("amoxicillin", "amoxycillin")
        ),
        IndianDrugEntry(
            id = "azithromycin",
            canonicalSalts = listOf("azithromycin"),
            compositionDisplay = "Azithromycin",
            knownBrands = listOf("azee", "azithral", "azicip", "zady", "azax", "azithromycin"),
            saltKeywords = listOf("azithromycin")
        ),
        IndianDrugEntry(
            id = "montelukast_levocet",
            canonicalSalts = listOf("montelukast", "levocetirizine"),
            compositionDisplay = "Montelukast + Levocetirizine",
            knownBrands = listOf("montair lc", "montair-lc", "montek lc", "telekast l", "montina l"),
            saltKeywords = listOf("montelukast", "levocetirizine")
        ),
        IndianDrugEntry(
            id = "levocetirizine",
            canonicalSalts = listOf("levocetirizine"),
            compositionDisplay = "Levocetirizine",
            knownBrands = listOf("levocet", "xyzal", "teczine", "vozet", "levocetirizine"),
            saltKeywords = listOf("levocetirizine")
        ),
        IndianDrugEntry(
            id = "cetirizine",
            canonicalSalts = listOf("cetirizine"),
            compositionDisplay = "Cetirizine",
            knownBrands = listOf("cetzine", "okacet", "alerid", "zyrtec", "incid", "cetirizine"),
            saltKeywords = listOf("cetirizine")
        ),
        IndianDrugEntry(
            id = "metformin",
            canonicalSalts = listOf("metformin"),
            compositionDisplay = "Metformin Hydrochloride",
            knownBrands = listOf("glycomet", "glucophage", "cetapin", "obimet", "glyciphage", "metformin"),
            saltKeywords = listOf("metformin")
        ),
        IndianDrugEntry(
            id = "atorvastatin",
            canonicalSalts = listOf("atorvastatin"),
            compositionDisplay = "Atorvastatin",
            knownBrands = listOf("atorva", "lipitor", "tonact", "storvas", "atocor", "lipvas", "atorvastatin"),
            saltKeywords = listOf("atorvastatin")
        ),
        IndianDrugEntry(
            id = "paracetamol",
            canonicalSalts = listOf("paracetamol"),
            compositionDisplay = "Paracetamol",
            knownBrands = listOf(
                "dolo", "dolo 650", "dolo-650", "crocin", "calpol",
                "pacimol", "p 500", "p-500", "p 650", "p-650", "paracetamol", "acetaminophen"
            ),
            saltKeywords = listOf("paracetamol", "acetaminophen")
        ),
        IndianDrugEntry(
            id = "omeprazole",
            canonicalSalts = listOf("omeprazole"),
            compositionDisplay = "Omeprazole",
            knownBrands = listOf("omez", "ocid", "omeprazole"),
            saltKeywords = listOf("omeprazole")
        ),
        IndianDrugEntry(
            id = "rabeprazole",
            canonicalSalts = listOf("rabeprazole"),
            compositionDisplay = "Rabeprazole",
            knownBrands = listOf("razo", "rabeloc", "rabicip", "cyra", "rabeprazole"),
            saltKeywords = listOf("rabeprazole")
        ),
        IndianDrugEntry(
            id = "ibuprofen_para",
            canonicalSalts = listOf("ibuprofen", "paracetamol"),
            compositionDisplay = "Ibuprofen + Paracetamol",
            knownBrands = listOf("combiflam", "ibugesic plus", "flexon"),
            saltKeywords = listOf("ibuprofen", "paracetamol")
        ),
        IndianDrugEntry(
            id = "ibuprofen",
            canonicalSalts = listOf("ibuprofen"),
            compositionDisplay = "Ibuprofen",
            knownBrands = listOf("brufen", "ibugesic", "ibuprofen"),
            saltKeywords = listOf("ibuprofen")
        ),
        IndianDrugEntry(
            id = "diclofenac",
            canonicalSalts = listOf("diclofenac"),
            compositionDisplay = "Diclofenac",
            knownBrands = listOf("voveran", "dynapar", "diclofenac"),
            saltKeywords = listOf("diclofenac")
        ),
        IndianDrugEntry(
            id = "levothyroxine",
            canonicalSalts = listOf("levothyroxine"),
            compositionDisplay = "Levothyroxine Sodium",
            knownBrands = listOf("thyronorm", "eltroxin", "thyrox", "levothyroxine"),
            saltKeywords = listOf("levothyroxine", "thyroxine")
        ),
        IndianDrugEntry(
            id = "clindamycin",
            canonicalSalts = listOf("clindamycin"),
            compositionDisplay = "Clindamycin Phosphate",
            knownBrands = listOf("clindac a", "clindac-a", "acnesol", "deriva cms", "clindamycin"),
            saltKeywords = listOf("clindamycin")
        ),
        IndianDrugEntry(
            id = "benzoyl_peroxide",
            canonicalSalts = listOf("benzoyl peroxide"),
            compositionDisplay = "Benzoyl Peroxide",
            knownBrands = listOf("benzac", "persol", "perobar", "benzoyl peroxide"),
            saltKeywords = listOf("benzoyl peroxide")
        ),
        IndianDrugEntry(
            id = "cephalexin",
            canonicalSalts = listOf("cephalexin"),
            compositionDisplay = "Cephalexin",
            knownBrands = listOf("phexin", "sporidex", "ceff", "cephalexin", "cefalexin"),
            saltKeywords = listOf("cephalexin", "cefalexin")
        )
    )

    private val saltAliases: Map<String, String> = mapOf(
        "acetaminophen" to "paracetamol",
        "paracetamol ip" to "paracetamol",
        "amoxycillin" to "amoxicillin",
        "amoxicillin trihydrate" to "amoxicillin",
        "potassium clavulanate" to "clavulanate",
        "clavulanic acid" to "clavulanate",
        "cefpodoxime proxetil" to "cefpodoxime",
        "pantoprazole sodium" to "pantoprazole",
        "clobetasol propionate" to "clobetasol",
        "metformin hydrochloride" to "metformin",
        "metformin hcl" to "metformin",
        "levothyroxine sodium" to "levothyroxine",
        "cefalexin" to "cephalexin",
        "clindamycin phosphate" to "clindamycin",
        "cetirizine dihydrochloride" to "cetirizine",
        "cetirizine hcl" to "cetirizine",
        "levocetirizine dihydrochloride" to "levocetirizine",
        "atorvastatin calcium" to "atorvastatin"
    )

    fun parse(
        rawText: String,
        timeSlots: TimeSlotPreferences = TimeSlotPreferences(),
        engineUsed: String = "On-Device OCR",
        imagePath: String? = null
    ): ParsedPrescriptionDraft {
        val cleanedLines = rawText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .lines()
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotBlank() }

        val doctorName = extractDoctorName(cleanedLines)
        val clinicName = extractClinicName(cleanedLines, doctorName)
        val dateText = extractDate(cleanedLines)
        val clinicalContext = extractClinicalContext(cleanedLines)

        // Group continuation lines (e.g., medication name on line 1, "1-0-1 after food x 5 days" on line 2)
        val candidateBlocks = groupMedicationBlocks(cleanedLines)
        val drafts = candidateBlocks.mapNotNull { block ->
            parseBlock(block, timeSlots)
        }

        val safetyAlerts = detectDuplicateSaltsAndMathWarnings(drafts)

        val warnings = buildList {
            if (drafts.isEmpty()) {
                add("No structured medication lines were auto-detected. You can edit the raw text or add medications manually below.")
            } else if (drafts.any { it.dosage.isBlank() }) {
                add("Some dosage strengths were not printed clearly — snap the medicine strips to verify before saving.")
            }
        }

        return ParsedPrescriptionDraft(
            doctorName = doctorName,
            clinicName = clinicName,
            clinicalContext = clinicalContext,
            prescribedDateText = dateText,
            rawExtractedText = rawText.trim(),
            engineUsed = engineUsed,
            imagePath = imagePath,
            medications = drafts,
            warnings = warnings,
            safetyAlerts = safetyAlerts
        )
    }

    /**
     * Offline triangulation engine: matches printed medicine strip OCR text against a parsed
     * prescription draft using fuzzy brand matching + Indian generic salt lookup + strength checks.
     */
    fun triangulateOfflineWithStripText(
        draft: ParsedPrescriptionDraft,
        stripOcrText: String,
        stripFrontPath: String?,
        stripBackPath: String?
    ): ParsedPrescriptionDraft {
        val cleanedStrip = stripOcrText.trim()
        val updatedFrontPaths = (draft.stripFrontPaths + listOfNotNull(stripFrontPath))
            .filter { it.isNotBlank() }
            .distinct()
        val updatedBackPaths = (draft.stripBackPaths + listOfNotNull(stripBackPath))
            .filter { it.isNotBlank() }
            .distinct()

        if (cleanedStrip.isBlank()) {
            return draft.copy(
                stripFrontPaths = updatedFrontPaths,
                stripBackPaths = updatedBackPaths
            )
        }

        val stripSegments = segmentStripOcr(cleanedStrip)
        val primaryStripPhoto = stripFrontPath?.takeIf { it.isNotBlank() }
            ?: stripBackPath?.takeIf { it.isNotBlank() }

        val updatedMeds = draft.medications.map { med ->
            triangulateSingleMedication(
                med = med,
                stripSegments = stripSegments,
                fullStripText = cleanedStrip,
                primaryStripPhoto = primaryStripPhoto
            )
        }

        val safetyAlerts = (draft.safetyAlerts + detectDuplicateSaltsAndMathWarnings(updatedMeds))
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        return draft.copy(
            stripFrontPaths = updatedFrontPaths,
            stripBackPaths = updatedBackPaths,
            medications = updatedMeds,
            safetyAlerts = safetyAlerts
        )
    }

    /**
     * Extracts a clean dosage/concentration summary from a generic composition string when the
     * doctor's prescription omitted the strength (e.g. "Aceclofenac 100 mg + Paracetamol 325 mg" -> "100 mg + 325 mg").
     */
    fun extractDosageSummaryFromComposition(composition: String): String {
        if (composition.isBlank()) return ""
        val strengths = extractStrengthValues(composition)
            .distinctBy { "${it.amount}_${it.unit}" }
        return when {
            strengths.isEmpty() -> ""
            strengths.size == 1 -> strengths.first().rawText
            else -> strengths.take(3).joinToString(" + ") { it.rawText }
        }
    }

    /**
     * Detects duplicate active ingredients across medications and math conflicts between
     * tablet quantities, frequency, interval days, and duration.
     */
    fun detectDuplicateSaltsAndMathWarnings(meds: List<DraftMedication>): List<String> {
        val alerts = mutableListOf<String>()

        // 1. Duplicate active salt detection across distinct medications
        val saltToMeds = linkedMapOf<String, MutableList<DraftMedication>>()
        for (med in meds) {
            val salts = inferCanonicalSalts(med)
            for (salt in salts) {
                saltToMeds.getOrPut(salt) { mutableListOf() }.add(med)
            }
        }

        for ((salt, matchingMeds) in saltToMeds) {
            if (matchingMeds.size < 2) continue
            // If all entries are the exact same topical product split intentionally across distinct body areas (e.g. Back vs Face), skip
            val distinctProductKeys = matchingMeds.map {
                normalizeTokenKey(it.dispensedBrandName.ifBlank { it.prescribedName.ifBlank { it.name } })
            }.distinct()
            val distinctBodyAreas = matchingMeds.map { it.bodyAreaOrRoute.trim().lowercase(Locale.US) }
                .filter { it.isNotBlank() }
                .distinct()
            if (distinctProductKeys.size == 1 && distinctBodyAreas.size == matchingMeds.size) {
                continue
            }

            val displaySalt = salt.split(" ").joinToString(" ") { w ->
                w.replaceFirstChar { it.titlecase(Locale.US) }
            }
            val names = matchingMeds.map { m ->
                val dispensed = m.dispensedBrandName.trim()
                if (dispensed.isNotBlank() && !dispensed.equals(m.name, ignoreCase = true)) {
                    "${m.name} ($dispensed)"
                } else {
                    m.name
                }
            }.distinct()
            if (names.size >= 2) {
                alerts.add(
                    "Duplicate active ingredient ($displaySalt) in ${names.joinToString(" & ")} — check with your doctor or pharmacist to avoid double-dosing."
                )
            }
        }

        // 2. Quantity-to-duration math conflict & mismatch alerts
        for (med in meds) {
            if (med.verificationStatus == VerificationStatus.MISMATCH_ALERT && med.verificationNote.isNotBlank()) {
                alerts.add("${med.name}: ${med.verificationNote}")
            }

            val qty = med.totalQuantity
            val dosesPerDay = med.times.size
            val interval = med.intervalDays.coerceIn(1, 30)
            if (!med.isAsNeeded && qty != null && qty > 0 && dosesPerDay > 0) {
                val dur = med.durationDays
                if (dur == null) {
                    if (qty % dosesPerDay != 0) {
                        alerts.add(
                            "${med.name}: Quantity ($qty) does not divide evenly into ${dosesPerDay}x/day — verify duration and pill count."
                        )
                    }
                } else {
                    val scheduledDays = ceil(dur.toDouble() / interval.toDouble()).toInt().coerceAtLeast(1)
                    val expectedQty = scheduledDays * dosesPerDay
                    val tolerance = max(dosesPerDay, 1)
                    if (abs(qty - expectedQty) > tolerance) {
                        val intervalText = if (interval > 1) " every $interval days" else ""
                        alerts.add(
                            "${med.name}: Quantity ($qty) doesn't match ${dosesPerDay}x/day$intervalText for $dur days (~$expectedQty needed) — verify schedule."
                        )
                    }
                }
            }
        }

        return alerts.distinct()
    }

    // -------------------------------------------------------------------------
    // Offline Triangulation Helpers
    // -------------------------------------------------------------------------

    private data class StripSegment(
        val text: String,
        val normalized: String
    )

    private data class StrengthValue(
        val amount: Double,
        val unit: String,
        val rawText: String
    )

    private fun segmentStripOcr(stripOcrText: String): List<StripSegment> {
        val rawBlocks = stripOcrText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .split(Regex("""\n\s*\n+|---+|===+"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val segments = mutableListOf<StripSegment>()
        for (block in rawBlocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotBlank() }
            segments.add(StripSegment(block, normalizeForSearch(block)))
            if (lines.size > 1) {
                // Also add sliding 2-line windows & individual lines so multi-strip single-block OCR isolates each strip's strength
                for (i in lines.indices) {
                    segments.add(StripSegment(lines[i], normalizeForSearch(lines[i])))
                    if (i + 1 < lines.size) {
                        val pair = "${lines[i]} ${lines[i + 1]}"
                        segments.add(StripSegment(pair, normalizeForSearch(pair)))
                    }
                }
            }
        }
        return segments.distinctBy { it.text }
    }

    private fun triangulateSingleMedication(
        med: DraftMedication,
        stripSegments: List<StripSegment>,
        fullStripText: String,
        primaryStripPhoto: String?
    ): DraftMedication {
        val rxName = med.prescribedName.ifBlank { med.name }.trim()
        val rxNorm = normalizeForSearch(rxName)
        val rxTokens = tokenizeMeaningful(rxName)
        val rxEntry = lookupDrugEntryByText(
            listOfNotNull(rxName, med.name, med.genericComposition.takeIf { it.isNotBlank() }).joinToString(" ")
        )
        val rxStrengths = extractStrengthValues("${med.dosage} $rxName")

        // Prefer smaller/more focused segments first so strength checks stay tightly scoped to the matched strip
        val sortedSegments = stripSegments.sortedBy { it.text.length }

        // Pass 1: Exact or fuzzy brand name match
        var matchedSegment: StripSegment? = null
        var isExactBrandMatch = false
        var matchedDispensedBrand = ""
        var matchedComposition = ""
        var compositionMismatchMessage: String? = null

        for (seg in sortedSegments) {
            if (matchesBrandName(rxNorm, rxTokens, seg.normalized)) {
                matchedSegment = seg
                isExactBrandMatch = true
                matchedDispensedBrand = extractBrandFromSegment(seg.text, rxEntry) ?: rxName
                matchedComposition = extractCompositionFromSegment(seg.text, stripSegments, rxEntry)
                // Also verify that an exact-ish brand match didn't secretly add/drop an active salt (e.g. Pan 40 vs Pan-D)
                val segEntry = lookupDrugEntryByText(expandStripContext(seg, stripSegments))
                if (rxEntry != null && segEntry != null && segEntry.canonicalSalts.toSet() != rxEntry.canonicalSalts.toSet()) {
                    compositionMismatchMessage = buildCompositionMismatchMessage(rxEntry, segEntry, matchedDispensedBrand)
                }
                break
            }
        }

        // Pass 2: Same generic salt substitute match (different Indian brand or foil salt match)
        if (matchedSegment == null && rxEntry != null) {
            for (seg in sortedSegments) {
                val segHasOtherBrand = rxEntry.knownBrands.firstOrNull { brand ->
                    containsPhrase(seg.normalized, brand)
                }
                val segMatchesAllSalts = rxEntry.canonicalSalts.all { salt ->
                    matchesSaltInText(salt, seg.normalized)
                }
                val segEntry = lookupDrugEntryByText(seg.text)
                val sameSaltSet = segEntry != null &&
                    segEntry.canonicalSalts.toSet() == rxEntry.canonicalSalts.toSet()

                if ((segHasOtherBrand != null && (segEntry == null || sameSaltSet)) ||
                    (segMatchesAllSalts && (segEntry == null || sameSaltSet))
                ) {
                    matchedSegment = seg
                    isExactBrandMatch = segHasOtherBrand != null &&
                        (normalizeTokenKey(segHasOtherBrand) == normalizeTokenKey(rxName) ||
                            rxNorm.contains(normalizeForSearch(segHasOtherBrand)))
                    matchedDispensedBrand = when {
                        segHasOtherBrand != null -> formatBrandTitle(segHasOtherBrand)
                        else -> extractBrandFromSegment(seg.text, rxEntry) ?: rxName
                    }
                    matchedComposition = extractCompositionFromSegment(seg.text, stripSegments, rxEntry)
                    break
                }
            }
        }

        // Pass 2.5: Fixed-Dose Combination (FDC) / Extra-or-Missing Salt Mismatch Check
        // Catches e.g. Rx prescribed Pantrat 40 (Pantoprazole only), pharmacy dispensed Pan-D (Pantoprazole + Domperidone)
        if (matchedSegment == null && rxEntry != null) {
            for (seg in sortedSegments) {
                val segEntry = lookupDrugEntryByText(seg.text) ?: continue
                val rxSalts = rxEntry.canonicalSalts.toSet()
                val stripSalts = segEntry.canonicalSalts.toSet()
                val isSupersetOrSubset = rxSalts != stripSalts &&
                    (stripSalts.containsAll(rxSalts) || rxSalts.containsAll(stripSalts))
                if (isSupersetOrSubset) {
                    matchedSegment = seg
                    isExactBrandMatch = false
                    matchedDispensedBrand = extractBrandFromSegment(seg.text, segEntry) ?: segEntry.compositionDisplay
                    matchedComposition = extractCompositionFromSegment(seg.text, stripSegments, segEntry)
                    compositionMismatchMessage = buildCompositionMismatchMessage(rxEntry, segEntry, matchedDispensedBrand)
                    break
                }
            }
        }

        // Pass 3: If Rx already had genericComposition (not in catalog), match generic salt tokens directly in strip
        if (matchedSegment == null && med.genericComposition.isNotBlank()) {
            val rxSalts = extractSaltsFromComposition(med.genericComposition)
            if (rxSalts.isNotEmpty()) {
                for (seg in sortedSegments) {
                    if (rxSalts.all { matchesSaltInText(it, seg.normalized) }) {
                        matchedSegment = seg
                        isExactBrandMatch = false
                        matchedDispensedBrand = extractBrandFromSegment(seg.text, null) ?: rxName
                        matchedComposition = extractCompositionFromSegment(seg.text, stripSegments, null)
                            .ifBlank { med.genericComposition }
                        break
                    }
                }
            }
        }

        if (matchedSegment == null) {
            return med
        }

        // Expand context to the smallest strictly larger containing segment that has strength/composition values
        val expandedText = expandStripContext(matchedSegment, stripSegments)
        val stripStrengths = extractStrengthValues(matchedSegment.text).ifEmpty {
            extractStrengthValues(expandedText)
        }

        val strengthMismatchMessage = checkStrengthConflict(rxStrengths, stripStrengths)
        val mismatchMessage = compositionMismatchMessage ?: strengthMismatchMessage
        val finalComposition = matchedComposition
            .ifBlank { extractCompositionFromSegment(expandedText, stripSegments, rxEntry) }
            .ifBlank { med.genericComposition }
            .ifBlank { rxEntry?.compositionDisplay.orEmpty() }
            .ifBlank { extractCompositionFromSegment(fullStripText, stripSegments, rxEntry) }

        val updatedDosage = when {
            med.dosage.isNotBlank() -> med.dosage
            stripStrengths.size == 1 -> stripStrengths.first().rawText
            stripStrengths.size in 2..3 -> stripStrengths.distinctBy { "${it.amount}_${it.unit}" }.joinToString(" + ") { it.rawText }
            else -> extractDosageSummaryFromComposition(finalComposition)
        }

        return when {
            mismatchMessage != null -> med.copy(
                prescribedName = rxName,
                dispensedBrandName = matchedDispensedBrand,
                genericComposition = finalComposition,
                verificationStatus = VerificationStatus.MISMATCH_ALERT,
                verificationNote = mismatchMessage,
                safetyWarnings = (med.safetyWarnings + mismatchMessage).distinct(),
                stripImagePath = primaryStripPhoto ?: med.stripImagePath
            )

            isExactBrandMatch -> med.copy(
                prescribedName = rxName,
                dispensedBrandName = matchedDispensedBrand,
                genericComposition = finalComposition,
                dosage = updatedDosage,
                verificationStatus = VerificationStatus.VERIFIED_EXACT,
                verificationNote = if (finalComposition.isNotBlank()) {
                    "Verified on strip ($finalComposition)"
                } else {
                    "Verified exact brand match on medicine strip"
                },
                stripImagePath = primaryStripPhoto ?: med.stripImagePath
            )

            else -> med.copy(
                prescribedName = rxName,
                dispensedBrandName = matchedDispensedBrand,
                genericComposition = finalComposition,
                dosage = updatedDosage,
                verificationStatus = VerificationStatus.VERIFIED_SUBSTITUTE,
                verificationNote = "Pharmacist brand equivalent (same medicine salt)",
                stripImagePath = primaryStripPhoto ?: med.stripImagePath
            )
        }
    }

    private fun matchesBrandName(
        rxNorm: String,
        rxTokens: List<String>,
        stripNorm: String
    ): Boolean {
        if (rxNorm.length >= 3 && containsPhrase(stripNorm, rxNorm)) return true
        val rxCompact = rxNorm.replace(" ", "")
        val stripCompact = stripNorm.replace(" ", "")
        if (rxCompact.length >= 4 && stripCompact.contains(rxCompact)) return true

        val primaryToken = rxTokens.firstOrNull { it.length >= 4 } ?: return false
        val stripWords = stripNorm.split(" ").filter { it.length >= 3 }
        val primaryMatched = stripWords.any { word ->
            word == primaryToken ||
                (primaryToken.length >= 5 && levenshteinSimilarity(primaryToken, word) >= 0.78)
        }
        if (!primaryMatched) return false

        // If Rx has a short modifier token like "cv", "p", "d", "dsr", "sr", require it if present
        val modifierTokens = rxTokens.drop(1).filter { it.length in 1..3 && it.all { ch -> ch.isLetter() } }
        if (modifierTokens.isNotEmpty()) {
            return modifierTokens.all { mod ->
                stripWords.contains(mod) || stripCompact.contains(primaryToken + mod)
            }
        }
        return true
    }

    private fun checkStrengthConflict(
        rxStrengths: List<StrengthValue>,
        stripStrengths: List<StrengthValue>
    ): String? {
        if (rxStrengths.isEmpty() || stripStrengths.isEmpty()) return null

        for (rx in rxStrengths) {
            val sameUnitStrip = stripStrengths.filter { it.unit == rx.unit }
            if (sameUnitStrip.isEmpty()) continue

            val exactMatch = sameUnitStrip.any { abs(it.amount - rx.amount) <= max(0.001, rx.amount * 0.02) }
            if (exactMatch) continue

            // Combo tablets often write combined mg on Rx (e.g. Cefpo CV 325 = 200 + 125; Augmentin 625 = 500 + 125)
            val sumOfStrip = sameUnitStrip.sumOf { it.amount }
            if (sameUnitStrip.size >= 2 && abs(sumOfStrip - rx.amount) <= max(0.01, rx.amount * 0.02)) {
                continue
            }

            val stripDisplay = sameUnitStrip.joinToString(" / ") { it.rawText }
            val label = if (rx.unit == "%" || rx.unit == "mg/ml" || rx.unit == "mcg/ml") {
                "Concentration mismatch"
            } else {
                "Strength mismatch"
            }
            return "$label: Prescription says ${rx.rawText}, but strip shows $stripDisplay. Confirm with pharmacist before taking."
        }
        return null
    }

    private fun buildCompositionMismatchMessage(
        rxEntry: IndianDrugEntry,
        stripEntry: IndianDrugEntry,
        dispensedBrand: String
    ): String {
        val rxSalts = rxEntry.canonicalSalts.toSet()
        val stripSalts = stripEntry.canonicalSalts.toSet()
        val extra = (stripSalts - rxSalts).map { it.replaceFirstChar { c -> c.titlecase(Locale.US) } }
        val missing = (rxSalts - stripSalts).map { it.replaceFirstChar { c -> c.titlecase(Locale.US) } }
        return when {
            extra.isNotEmpty() && missing.isEmpty() ->
                "Composition mismatch: Rx prescribed ${rxEntry.compositionDisplay} only, but strip ($dispensedBrand) also contains ${extra.joinToString(", ")}. Confirm with pharmacist before taking."
            missing.isNotEmpty() && extra.isEmpty() ->
                "Composition mismatch: Rx prescribed ${rxEntry.compositionDisplay}, but strip ($dispensedBrand) is missing ${missing.joinToString(", ")}. Confirm with pharmacist before taking."
            else ->
                "Composition mismatch: Rx prescribed ${rxEntry.compositionDisplay}, but strip ($dispensedBrand) contains ${stripEntry.compositionDisplay}. Confirm with pharmacist before taking."
        }
    }

    private fun expandStripContext(matchedSegment: StripSegment, stripSegments: List<StripSegment>): String {
        val directStrengths = extractStrengthValues(matchedSegment.text)
        val directHasSalt = lookupDrugEntryByText(matchedSegment.text)?.canonicalSalts?.any {
            matchesSaltInText(it, matchedSegment.normalized)
        } == true
        if (directStrengths.isNotEmpty() && directHasSalt) {
            return matchedSegment.text
        }
        val containing = stripSegments
            .filter { it.text.length > matchedSegment.text.length && it.text.contains(matchedSegment.text) }
            .sortedBy { it.text.length }
        return containing.firstOrNull { seg ->
            val segStrengths = extractStrengthValues(seg.text)
            val segEntry = lookupDrugEntryByText(seg.text)
            segStrengths.isNotEmpty() && (segEntry == null || segEntry.canonicalSalts.any { matchesSaltInText(it, seg.normalized) })
        }?.text
            ?: containing.firstOrNull { extractStrengthValues(it.text).isNotEmpty() }?.text
            ?: matchedSegment.text
    }

    private fun extractStrengthValues(text: String): List<StrengthValue> {
        val results = mutableListOf<StrengthValue>()
        val consumedRanges = mutableListOf<IntRange>()

        // 1. Capture liquid/syrup concentrations first (e.g. "125 mg/5 ml", "250 mg / 5 ml", "100 mcg/ml")
        for (m in concentrationSlashRegex.findAll(text)) {
            val rawAmt = m.groupValues[1].toDoubleOrNull() ?: continue
            val rawUnit = m.groupValues[2].lowercase(Locale.US)
            val denomMl = m.groupValues[3].toDoubleOrNull()?.takeIf { it > 0.0 } ?: 1.0
            val (scaledAmt, normUnit) = when (rawUnit) {
                "g", "gm" -> (rawAmt * 1000.0 / denomMl) to "mg/ml"
                "ug", "µg" -> (rawAmt / denomMl) to "mcg/ml"
                "mcg" -> (rawAmt / denomMl) to "mcg/ml"
                "iu" -> (rawAmt / denomMl) to "iu/ml"
                else -> (rawAmt / denomMl) to "mg/ml"
            }
            results.add(StrengthValue(scaledAmt, normUnit, m.value.trim().replace(Regex("\\s+"), " ")))
            consumedRanges.add(m.range)
        }

        // 2. Capture standard strengths & % concentrations (e.g. "0.025% w/w", "500 mg", "40 mg")
        for (m in dosageRegex.findAll(text)) {
            if (consumedRanges.any { it.first <= m.range.first && m.range.last <= it.last }) continue
            val raw = m.groupValues[1].trim()
            if (raw.contains("/") && raw.lowercase(Locale.US).contains("ml")) continue
            val numMatch = Regex("""(\d+(?:\.\d+)?)\s*(mg|mcg|ug|µg|g|gm|ml|iu|%)""", RegexOption.IGNORE_CASE).find(raw)
            if (numMatch != null) {
                val rawAmt = numMatch.groupValues[1].toDoubleOrNull() ?: continue
                val rawUnit = numMatch.groupValues[2].lowercase(Locale.US)
                val (normAmt, normUnit) = when (rawUnit) {
                    "g", "gm" -> rawAmt * 1000.0 to "mg"
                    "ug", "µg" -> rawAmt to "mcg"
                    else -> rawAmt to rawUnit
                }
                results.add(StrengthValue(normAmt, normUnit, raw.replace(Regex("\\s+"), " ")))
            }
        }
        return results
    }

    private fun lookupDrugEntryByText(text: String): IndianDrugEntry? {
        val norm = normalizeForSearch(text)
        if (norm.isBlank()) return null

        // 1. Check explicit printed salt matches FIRST, preferring entries that match the MOST salts
        // (so "Aceclofenac 100 mg + Paracetamol 325 mg" resolves to aceclofenac_para, not plain paracetamol,
        // and "Pantoprazole 40 mg + Domperidone 30 mg" resolves to pantoprazole_dom, not plain pantoprazole!)
        var bestSaltEntry: IndianDrugEntry? = null
        var bestSaltCount = 0
        for (entry in indianDrugCatalog) {
            if (entry.canonicalSalts.all { matchesSaltInText(it, norm) }) {
                if (entry.canonicalSalts.size > bestSaltCount) {
                    bestSaltCount = entry.canonicalSalts.size
                    bestSaltEntry = entry
                }
            }
        }
        if (bestSaltEntry != null && bestSaltCount >= 2) {
            return bestSaltEntry
        }

        // 2. Check brand matches (prefer more salts first, then longer brand name so "cefpo cv" beats "cefpo" and "pan d" beats "pan")
        var bestBrandEntry: IndianDrugEntry? = null
        var bestBrandSaltCount = 0
        var bestBrandLen = 0
        for (entry in indianDrugCatalog) {
            for (brand in entry.knownBrands) {
                if (containsPhrase(norm, brand)) {
                    val isBetter = entry.canonicalSalts.size > bestBrandSaltCount ||
                        (entry.canonicalSalts.size == bestBrandSaltCount && brand.length > bestBrandLen)
                    if (isBetter) {
                        bestBrandSaltCount = entry.canonicalSalts.size
                        bestBrandLen = brand.length
                        bestBrandEntry = entry
                    }
                }
            }
        }
        return bestBrandEntry ?: bestSaltEntry
    }

    private fun extractBrandFromSegment(segmentText: String, entry: IndianDrugEntry?): String? {
        val norm = normalizeForSearch(segmentText)
        if (entry != null) {
            val matchedBrand = entry.knownBrands
                .sortedByDescending { it.length }
                .firstOrNull { containsPhrase(norm, it) }
            if (matchedBrand != null) return formatBrandTitle(matchedBrand)
        }
        val anyEntry = lookupDrugEntryByText(segmentText)
        if (anyEntry != null) {
            val matchedBrand = anyEntry.knownBrands
                .sortedByDescending { it.length }
                .firstOrNull { containsPhrase(norm, it) }
            if (matchedBrand != null) return formatBrandTitle(matchedBrand)
        }
        val firstLine = segmentText.lines().firstOrNull()?.trim().orEmpty()
        val cleaned = formPrefixRegex.replace(firstLine, "")
            .replace(dosageRegex, "")
            .replace(Regex("""\b(tablets?|capsules?|ip|usp|bp|gastro[- ]resistant|film[- ]coated|oral|suspension|syrup|cream|lotion|ointment|soap)\b""", RegexOption.IGNORE_CASE), "")
            .trim(' ', '-', '–', ':', ',', '.', ';', '+', '/')
            .replace(Regex("\\s+"), " ")
        return cleaned.takeIf { it.length in 2..32 }
    }

    private fun extractCompositionFromSegment(
        segmentText: String,
        allSegments: List<StripSegment>,
        entry: IndianDrugEntry?
    ): String {
        val targetEntry = entry ?: lookupDrugEntryByText(segmentText)
        val candidates = buildList {
            add(segmentText)
            allSegments
                .filter { it.text.length > segmentText.length && it.text.contains(segmentText) }
                .sortedBy { it.text.length }
                .take(2)
                .forEach { add(it.text) }
        }

        // 1. First look inside the matched segment and its immediate containing block
        for (candidate in candidates) {
            findPrintedCompositionLine(candidate, targetEntry)?.let { return it }
        }

        // 2. If the brand was matched on a front strip / pharmacy bill (no salt printed),
        // search across ALL strip segments (e.g. back foil photo!) for the matching printed salt + concentration line!
        if (targetEntry != null) {
            for (seg in allSegments.sortedBy { it.text.length }) {
                val matchesAllSalts = targetEntry.canonicalSalts.all { matchesSaltInText(it, seg.normalized) }
                if (matchesAllSalts) {
                    findPrintedCompositionLine(seg.text, targetEntry)?.let { return it }
                }
            }
        }

        return targetEntry?.compositionDisplay.orEmpty()
    }

    private fun findPrintedCompositionLine(text: String, targetEntry: IndianDrugEntry?): String? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() }
        for (line in lines) {
            val normLine = normalizeForSearch(line)
            val hasStrength = extractStrengthValues(line).isNotEmpty()
            val hasSaltWord = targetEntry?.saltKeywords?.any { normLine.contains(it) } == true ||
                (line.contains("+") && hasStrength)
            if (hasStrength && hasSaltWord) {
                val cleaned = line
                    .replace(Regex("""\b(gastro[- ]resistant|film[- ]coated|sustained[- ]release|extended[- ]release|tablets?|capsules?|syrup|suspension|oral\s*drops?|cream|lotion|ointment|gel|ip|usp|bp)\b""", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("""\s*\+\s*"""), " + ")
                    .replace(Regex("""\s+"""), " ")
                    .trim(' ', '-', '–', ':', ',', '.', ';')
                if (cleaned.length in 5..110) {
                    return cleaned
                }
            }
        }
        return null
    }

    private fun inferCanonicalSalts(med: DraftMedication): List<String> {
        val salts = linkedSetOf<String>()
        if (med.genericComposition.isNotBlank()) {
            salts.addAll(extractSaltsFromComposition(med.genericComposition))
        }
        val combinedText = listOf(med.dispensedBrandName, med.prescribedName, med.name, med.genericComposition)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        val entry = lookupDrugEntryByText(combinedText)
        if (entry != null) {
            salts.addAll(entry.canonicalSalts)
        }
        return salts.toList()
    }

    private fun extractSaltsFromComposition(composition: String): List<String> {
        return composition
            .split(Regex("""[+,/&]|\band\b|\bwith\b""", RegexOption.IGNORE_CASE))
            .map { part ->
                part.lowercase(Locale.US)
                    .replace(dosageRegex, "")
                    .replace(Regex("""\b(ip|usp|bp|eq\.?\s*to|tablets?|capsules?|cream|lotion|ointment|gel|syrup|w/w|w/v)\b"""), "")
                    .replace(Regex("""[^a-z\s]"""), " ")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
            }
            .filter { it.length >= 3 }
            .map { raw ->
                saltAliases[raw] ?: saltAliases.entries.firstOrNull { raw.contains(it.key) }?.value ?: raw
            }
            .distinct()
    }

    private fun matchesSaltInText(canonicalSalt: String, normalizedText: String): Boolean {
        if (containsPhrase(normalizedText, canonicalSalt)) return true
        for ((alias, target) in saltAliases) {
            if (target == canonicalSalt && containsPhrase(normalizedText, alias)) return true
        }
        if (canonicalSalt == "clavulanate" && containsPhrase(normalizedText, "clavulanic")) return true
        return false
    }

    private fun containsPhrase(normalizedText: String, phrase: String): Boolean {
        val cleanPhrase = normalizeForSearch(phrase)
        if (cleanPhrase.isBlank()) return false
        return Regex("""(?:^|\s)${Regex.escape(cleanPhrase)}(?:$|\s)""").containsMatchIn(normalizedText)
    }

    private fun normalizeForSearch(text: String): String {
        return text.lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9.%]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun normalizeTokenKey(text: String): String {
        return text.lowercase(Locale.US).replace(Regex("""[^a-z0-9]"""), "")
    }

    private fun tokenizeMeaningful(text: String): List<String> {
        val stopWords = setOf("tab", "tablet", "cap", "capsule", "syp", "syrup", "cream", "lotion", "soap", "oint", "ointment", "gel", "drops", "mg", "mcg", "ml")
        return normalizeForSearch(text)
            .split(" ")
            .filter { it.isNotBlank() && it !in stopWords && !it.all { ch -> ch.isDigit() } }
    }

    private fun levenshteinSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1.0
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = min(min(dp[j] + 1, dp[j - 1] + 1), prev + cost)
                prev = temp
            }
        }
        return 1.0 - (dp[b.length].toDouble() / maxLen.toDouble())
    }

    private fun formatBrandTitle(raw: String): String {
        return raw.split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                part.split("-").joinToString("-") { seg ->
                    when {
                        seg.length <= 2 && seg.all { it.isLetter() } -> seg.uppercase(Locale.US)
                        seg.equals("dsr", ignoreCase = true) -> "DSR"
                        else -> seg.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
                    }
                }
            }
    }

    // -------------------------------------------------------------------------
    // Prescription Line & Header Parsing
    // -------------------------------------------------------------------------

    private fun extractDoctorName(lines: List<String>): String {
        for (line in lines.take(10)) {
            val m = doctorRegex.find(line)
            if (m != null) {
                return m.groupValues[1]
                    .substringBefore(",")
                    .substringBefore("MBBS")
                    .substringBefore("MD")
                    .substringBefore("DO")
                    .trim()
            }
        }
        return ""
    }

    private fun extractClinicName(lines: List<String>, doctorName: String): String {
        val clinicKeywords = listOf("clinic", "hospital", "medical", "care", "health", "center", "centre", "diagnostics")
        return lines.take(6).firstOrNull { line ->
            val lower = line.lowercase(Locale.US)
            clinicKeywords.any { lower.contains(it) } && (doctorName.isBlank() || !line.contains(doctorName))
        }.orEmpty()
    }

    private fun extractDate(lines: List<String>): String {
        for (line in lines.take(12)) {
            val match = dateRegex.find(line)
            if (match != null) return match.groupValues[1].trim()
        }
        return ""
    }

    private fun extractClinicalContext(lines: List<String>): String {
        val clues = mutableListOf<String>()
        for (line in lines.take(14)) {
            val ctxMatch = clinicalContextLineRegex.find(line)
            if (ctxMatch != null) {
                val value = ctxMatch.groupValues[1].trim()
                if (value.isNotBlank()) clues.add(value)
                continue
            }
            // Standalone clinical note lines (no med prefix, no dosage, no slot pattern)
            if (!formPrefixRegex.containsMatchIn(line) &&
                !routePrefixOnlyRegex.containsMatchIn(line) &&
                !dosageRegex.containsMatchIn(line) &&
                !slotPatternRegex.containsMatchIn(line)
            ) {
                val lower = line.lowercase(Locale.US)
                if (standaloneClinicalConditions.any { cond ->
                        Regex("""\b${Regex.escape(cond)}\b""").containsMatchIn(lower)
                    }
                ) {
                    clues.add(line.trim())
                }
            }
        }
        return clues.distinct().joinToString(" • ")
    }

    private fun isHeaderOrNoiseLine(line: String): Boolean {
        val lower = line.lowercase(Locale.US)
        if (lower == "rx" || lower == "rx:" || lower == "prescription" || lower == "medications" || lower == "medications:") {
            return true
        }
        if (clinicalContextLineRegex.containsMatchIn(line) && !formPrefixRegex.containsMatchIn(line)) {
            return true
        }
        if (doctorRegex.containsMatchIn(line) && !formPrefixRegex.containsMatchIn(line) && !dosageRegex.containsMatchIn(line)) {
            return true
        }
        return skipHeaderKeywords.any { lower.startsWith(it) || lower.contains("$it ") }
    }

    private fun isScheduleOnlyLine(line: String): Boolean {
        val lower = line.lowercase(Locale.US)
        if (numberedItemRegex.containsMatchIn(line)) return false
        val hasMedFormOrRoute = formPrefixRegex.containsMatchIn(line) ||
            routePrefixOnlyRegex.containsMatchIn(line) ||
            inlineFormOrRouteRegex.containsMatchIn(line)
        if (hasMedFormOrRoute) return false

        val hasScheduleSignal = slotPatternRegex.containsMatchIn(line) ||
            checkmarkSlotRegex.containsMatchIn(line) ||
            manShorthandRegex.containsMatchIn(line) ||
            hasFrequencyKeyword(lower) ||
            extractMealTiming(lower) != MealTiming.ANYTIME ||
            durationDaysRegex.containsMatchIn(line) ||
            intervalAlternateRegex.containsMatchIn(line) ||
            intervalWeeklyRegex.containsMatchIn(line) ||
            lower.startsWith("sig:") ||
            lower.startsWith("take ") ||
            lower.startsWith("apply ") ||
            lower.startsWith("inhale ") ||
            lower.startsWith("instill ")

        return hasScheduleSignal && !dosageRegex.containsMatchIn(line)
    }

    private fun looksLikeMedicationLine(line: String): Boolean {
        if (isHeaderOrNoiseLine(line)) return false
        val lower = line.lowercase(Locale.US)
        if (formPrefixRegex.containsMatchIn(line) || routePrefixOnlyRegex.containsMatchIn(line)) return true
        if (inlineFormOrRouteRegex.containsMatchIn(line)) return true
        if (dosageRegex.containsMatchIn(line)) return true
        if (slotPatternRegex.containsMatchIn(line) && line.length > 8) return true
        if ((checkmarkSlotRegex.containsMatchIn(line) || manShorthandRegex.containsMatchIn(line)) && line.length > 6) return true
        if (quantityRegex.containsMatchIn(line) && line.length > 6) return true
        if (numberedItemRegex.containsMatchIn(line) &&
            (hasFrequencyKeyword(lower) || durationDaysRegex.containsMatchIn(line) || intervalAlternateRegex.containsMatchIn(line))
        ) {
            return true
        }
        return false
    }

    private fun groupMedicationBlocks(lines: List<String>): List<String> {
        val blocks = mutableListOf<StringBuilder>()
        for (line in lines) {
            if (isHeaderOrNoiseLine(line)) continue

            when {
                looksLikeMedicationLine(line) && !isScheduleOnlyLine(line) -> {
                    blocks.add(StringBuilder(line))
                }
                isScheduleOnlyLine(line) && blocks.isNotEmpty() -> {
                    blocks.last().append(" | ").append(line)
                }
            }
        }
        return blocks.map { it.toString() }
    }

    private fun parseBlock(block: String, timeSlots: TimeSlotPreferences): DraftMedication? {
        val lower = block.lowercase(Locale.US)

        // 1. Detect form & body area / route (E/A, L/A, Face, Back, Scalp, etc.)
        val form = detectForm(lower)
        val bodyAreaOrRoute = extractBodyAreaOrRoute(lower)

        // 2. Detect dosage strength (explicit unit first, then Indian bare tablet/capsule strength fallback)
        val dosageMatches = dosageRegex.findAll(block).map { it.groupValues[1].trim() }.toList()
        var bareStrengthToken: String? = null
        val primaryDosage = if (dosageMatches.isNotEmpty()) {
            dosageMatches.first()
        } else if (form == MedicationForm.TABLET || form == MedicationForm.CAPSULE) {
            val bareMatch = bareIndianStrengthRegex.find(block.substringBefore(" | "))
            val num = bareMatch?.groupValues?.get(1)?.toDoubleOrNull()
            if (bareMatch != null && num != null && num in 5.0..2000.0) {
                bareStrengthToken = bareMatch.groupValues[1]
                "${bareMatch.groupValues[1]} mg"
            } else {
                ""
            }
        } else {
            ""
        }

        // 3. Detect meal timing (including B/F, A/F, E/S)
        val mealTiming = extractMealTiming(lower)

        // 4. Detect circled/parenthesized/hashed total quantity
        val totalQuantity = extractTotalQuantity(block)

        // 5. Detect duration
        val rawDurationDays = extractDurationDays(block)

        // 6. Detect interval days (alternate days, every N days, weekly)
        val rawIntervalDays = extractIntervalDays(lower)

        // 7. Detect schedule times & frequency label
        val schedule = extractSchedule(block, lower, timeSlots)

        // 8. Quantity-to-Duration Math Self-Verification
        val mathResult = applyQuantityDurationMath(
            totalQuantity = totalQuantity,
            durationDays = rawDurationDays,
            intervalDays = rawIntervalDays,
            dosesPerDay = schedule.times.size,
            isAsNeeded = schedule.asNeeded,
            baseFrequencyLabel = schedule.frequencyLabel
        )

        // 9. Clean medication name
        val medName = extractMedicationName(block, primaryDosage, bareStrengthToken)
        if (medName.length < 2) return null

        val instructions = buildInstructionsNote(
            block = block,
            mealTiming = mealTiming,
            asNeeded = schedule.asNeeded,
            bodyAreaOrRoute = bodyAreaOrRoute
        )

        val confidenceNote = when {
            mathResult.autoDetectedNote.isNotBlank() -> mathResult.autoDetectedNote
            schedule.inferredDefault -> "Default morning time applied — tap to adjust"
            else -> ""
        }

        return DraftMedication(
            name = medName,
            prescribedName = medName,
            dosage = primaryDosage,
            form = form,
            times = schedule.times,
            intervalDays = mathResult.intervalDays,
            mealTiming = mealTiming,
            bodyAreaOrRoute = bodyAreaOrRoute,
            frequencyLabel = mathResult.frequencyLabel,
            totalQuantity = totalQuantity,
            durationDays = mathResult.durationDays,
            instructions = instructions,
            isAsNeeded = schedule.asNeeded,
            verificationStatus = VerificationStatus.NEEDS_STRIP_PHOTO,
            verificationNote = mathResult.verificationNote,
            safetyWarnings = mathResult.safetyWarnings,
            confidenceNote = confidenceNote
        )
    }

    private data class MathVerificationResult(
        val durationDays: Int?,
        val intervalDays: Int,
        val frequencyLabel: String,
        val verificationNote: String = "",
        val autoDetectedNote: String = "",
        val safetyWarnings: List<String> = emptyList()
    )

    private fun applyQuantityDurationMath(
        totalQuantity: Int?,
        durationDays: Int?,
        intervalDays: Int,
        dosesPerDay: Int,
        isAsNeeded: Boolean,
        baseFrequencyLabel: String
    ): MathVerificationResult {
        var finalDuration = durationDays
        var finalInterval = intervalDays.coerceIn(1, 30)
        var verificationNote = ""
        var autoDetectedNote = ""
        val warnings = mutableListOf<String>()

        if (!isAsNeeded && totalQuantity != null && totalQuantity > 0 && dosesPerDay > 0) {
            if (finalDuration == null) {
                // Compute durationDays = ceil(totalQuantity / dosesPerDay) * intervalDays
                val doseDays = ceil(totalQuantity.toDouble() / dosesPerDay.toDouble()).toInt().coerceAtLeast(1)
                finalDuration = (doseDays * finalInterval).coerceIn(1, 365)
                if (totalQuantity % dosesPerDay != 0) {
                    val note = "Quantity ($totalQuantity) does not divide evenly by ${dosesPerDay}x/day — verify exact days"
                    verificationNote = note
                    warnings.add(note)
                }
            } else {
                // Both totalQuantity and durationDays are present: cross-verify math!
                val exactMatch = abs(totalQuantity * finalInterval - finalDuration * dosesPerDay) <= max(dosesPerDay, 1) * finalInterval
                if (!exactMatch) {
                    // Check if intervalDays == 1 and quantity is exactly half of durationDays * dosesPerDay (e.g. 30 caps over 60 days = alternate days!)
                    val matchesAlternateDays = finalInterval == 1 &&
                        finalDuration >= 2 &&
                        abs(totalQuantity * 2 - finalDuration * dosesPerDay) <= max(dosesPerDay, 1) * 2
                    if (matchesAlternateDays) {
                        finalInterval = 2
                        autoDetectedNote = "Auto-confirmed alternate days ($totalQuantity units over $finalDuration days)"
                    } else {
                        val scheduledDays = ceil(finalDuration.toDouble() / finalInterval.toDouble()).toInt().coerceAtLeast(1)
                        val expectedQty = scheduledDays * dosesPerDay
                        val note = "Quantity ($totalQuantity) differs from schedule (~$expectedQty needed for $finalDuration days) — verify with pharmacist"
                        verificationNote = note
                        warnings.add(note)
                    }
                }
            }
        }

        val finalLabel = enrichFrequencyLabelWithInterval(baseFrequencyLabel, finalInterval)
        return MathVerificationResult(
            durationDays = finalDuration,
            intervalDays = finalInterval,
            frequencyLabel = finalLabel,
            verificationNote = verificationNote,
            autoDetectedNote = autoDetectedNote,
            safetyWarnings = warnings
        )
    }

    private fun enrichFrequencyLabelWithInterval(label: String, intervalDays: Int): String {
        val lower = label.lowercase(Locale.US)
        return when (intervalDays) {
            1 -> label
            2 -> if (lower.contains("alternate")) label else "$label • Alternate days"
            7 -> if (lower.contains("week")) label else "$label • Weekly"
            else -> "$label • Every $intervalDays days"
        }
    }

    private fun detectForm(lower: String): MedicationForm = when {
        Regex("""\b(soap|face\s*wash|body\s*wash|cleansing\s*bar)\b""").containsMatchIn(lower) -> MedicationForm.SOAP
        Regex("""\blotion\b""").containsMatchIn(lower) -> MedicationForm.LOTION
        Regex("""\b(oint(?:ment)?|cream|gel|topical|patch)\b""").containsMatchIn(lower) -> MedicationForm.TOPICAL
        Regex("""\b(e\s*/\s*a|l\s*/\s*a)\b""").containsMatchIn(lower) -> MedicationForm.TOPICAL
        Regex("""\b(drop(?:s)?|eye\s*drop|ear\s*drop|nasal\s*drop)\b""").containsMatchIn(lower) -> MedicationForm.DROPS
        Regex("""\b(inj(?:ection)?|vial|ampoule|syringe)\b""").containsMatchIn(lower) -> MedicationForm.INJECTION
        Regex("""\b(inhaler|puff(?:s)?|nebuli|respule)\b""").containsMatchIn(lower) -> MedicationForm.INHALER
        Regex("""\b(syp|syrup|susp(?:ension)?|liquid|elixir|ml|tsp|tbsp)\b""").containsMatchIn(lower) -> MedicationForm.SYRUP
        Regex("""\b(cap(?:sule)?s?|rotacap)\b""").containsMatchIn(lower) -> MedicationForm.CAPSULE
        Regex("""(?:^|\s)t\.\s|\b(tab(?:let)?s?)\b""").containsMatchIn(lower) -> MedicationForm.TABLET
        else -> MedicationForm.TABLET
    }

    private fun extractBodyAreaOrRoute(lower: String): String {
        val parts = mutableListOf<String>()
        when {
            Regex("""\be\s*/\s*a\b""").containsMatchIn(lower) -> parts.add("External application")
            Regex("""\bl\s*/\s*a\b""").containsMatchIn(lower) -> parts.add("Local application")
        }
        val areas = listOf(
            "face" to "Face",
            "back" to "Back",
            "scalp" to "Scalp",
            "chest" to "Chest",
            "neck" to "Neck",
            "affected area" to "Affected area",
            "both eyes" to "Both eyes",
            "left eye" to "Left eye",
            "right eye" to "Right eye"
        )
        for ((needle, label) in areas) {
            if (Regex("""\b${Regex.escape(needle)}\b""").containsMatchIn(lower)) {
                parts.add(label)
            }
        }
        return parts.distinct().joinToString(" • ")
    }

    private fun extractMealTiming(lower: String): MealTiming = when {
        Regex("""\b(empty\s*stomach|before\s*breakfast|on\s*waking|e\s*/\s*s|e\.s\.?)\b""").containsMatchIn(lower) -> MealTiming.EMPTY_STOMACH
        Regex("""\b(before\s*(?:food|meal|meals|eating|lunch|dinner)|b\s*/\s*f|b\.f\.?|a\.?c\.?)\b""").containsMatchIn(lower) -> MealTiming.BEFORE_FOOD
        Regex("""\b(after\s*(?:food|meal|meals|eating|breakfast|lunch|dinner)|a\s*/\s*f|a\.f\.?|p\.?c\.?)\b""").containsMatchIn(lower) -> MealTiming.AFTER_FOOD
        Regex("""\b(with\s*(?:food|meal|meals|milk))\b""").containsMatchIn(lower) -> MealTiming.WITH_FOOD
        else -> MealTiming.ANYTIME
    }

    private fun extractTotalQuantity(block: String): Int? {
        for (m in quantityRegex.findAll(block)) {
            val raw = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }
            val value = raw.toIntOrNull()
            if (value != null && value in 1..365) {
                return value
            }
        }
        return null
    }

    private fun extractDurationDays(block: String): Int? {
        val match = durationDaysRegex.find(block) ?: return null
        val numberStr = match.groupValues[1].ifBlank { match.groupValues[3] }
        val unitStr = match.groupValues[2].ifBlank { match.groupValues[4] }.lowercase(Locale.US)
        val count = numberStr.toIntOrNull() ?: return null
        if (count <= 0) return null
        return when {
            unitStr.startsWith("w") -> (count * 7).coerceAtMost(365)
            unitStr.startsWith("m") -> (count * 30).coerceAtMost(365)
            else -> count.coerceAtMost(365)
        }
    }

    private fun extractIntervalDays(lower: String): Int {
        if (intervalAlternateRegex.containsMatchIn(lower)) return 2
        if (intervalWeeklyRegex.containsMatchIn(lower)) return 7
        val everyN = intervalEveryNDaysRegex.find(lower)?.groupValues?.get(1)?.toIntOrNull()
        if (everyN != null && everyN in 2..30) return everyN
        return 1
    }

    private data class ScheduleResult(
        val times: List<ReminderTime>,
        val frequencyLabel: String,
        val asNeeded: Boolean = false,
        val inferredDefault: Boolean = false
    )

    private fun extractSchedule(
        block: String,
        lower: String,
        slots: TimeSlotPreferences
    ): ScheduleResult {
        // Explicit clock times (e.g. "8:00 AM and 8:00 PM")
        val clockMatches = explicitClockRegex.findAll(block).mapNotNull { m ->
            val rawHour = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val amPm = m.groupValues[3].lowercase(Locale.US)
            if (rawHour !in 1..12 || min !in 0..59) return@mapNotNull null
            val hour24 = when {
                amPm == "am" && rawHour == 12 -> 0
                amPm == "pm" && rawHour != 12 -> rawHour + 12
                else -> rawHour
            }
            ReminderTime(hour24, min)
        }.distinct().sorted().toList()
        if (clockMatches.isNotEmpty()) {
            return ScheduleResult(
                times = clockMatches,
                frequencyLabel = "${clockMatches.size}x daily (custom times)"
            )
        }

        // PRN / SOS / As needed
        if (Regex("""\b(prn|p\.r\.n\.?|sos|s\.o\.s\.?|as\s*needed|if\s*needed|when\s*required)\b""").containsMatchIn(lower)) {
            return ScheduleResult(
                times = emptyList(),
                frequencyLabel = "As needed (PRN)",
                asNeeded = true
            )
        }

        // Indian M/A/N or M/N shorthand (check before single-letter checkmark so "✓ M/N" captures both M and N)
        val manMatch = manShorthandRegex.find(block)
        if (manMatch != null) {
            val letters = manMatch.groupValues[1].uppercase(Locale.US)
            val times = buildList {
                if ('M' in letters) add(slots.morning())
                if ('A' in letters) add(slots.afternoon())
                if ('E' in letters) add(slots.evening())
                if ('N' in letters) add(slots.bedtime())
            }.distinct().sorted()
            if (times.isNotEmpty()) {
                val clean = letters.replace(" ", "")
                val label = when (times.size) {
                    2 -> "Twice daily ($clean)"
                    3 -> "3 times daily ($clean)"
                    else -> "${times.size} times daily ($clean)"
                }
                return ScheduleResult(times = times, frequencyLabel = label)
            }
        }

        // Indian checkmark slots: ✓ M, ✓ N, ✓ A, ✓ E or M ✓ / N ✓
        // Strip E/A and L/A route tokens first so the 'A' in "E/A ✓ M" is never misread as "A ✓" (Afternoon)
        val blockWithoutRoute = block.replace(Regex("""\b[el]\s*/\s*a\b""", RegexOption.IGNORE_CASE), " ")
        val checkMarks = checkmarkSlotRegex.findAll(blockWithoutRoute)
            .map { m -> (m.groupValues[1].ifBlank { m.groupValues[2] }).uppercase(Locale.US) }
            .distinct()
            .toList()
        if (checkMarks.isNotEmpty()) {
            val times = buildList {
                if ("M" in checkMarks) add(slots.morning())
                if ("A" in checkMarks) add(slots.afternoon())
                if ("E" in checkMarks) add(slots.evening())
                if ("N" in checkMarks) add(slots.bedtime())
            }.distinct().sorted()
            if (times.isNotEmpty()) {
                val label = when (times.size) {
                    1 -> if ("N" in checkMarks) "Once at night" else "Once daily (${checkMarks.joinToString("/")})"
                    2 -> "Twice daily (${checkMarks.joinToString("/")})"
                    else -> "${times.size} times daily (${checkMarks.joinToString("/")})"
                }
                return ScheduleResult(times = times, frequencyLabel = label)
            }
        }

        // 1-0-1 / 1-1-1 / 0-0-1 / 1-1-1-1 pattern
        val slotMatch = slotPatternRegex.find(block)
        if (slotMatch != null) {
            val s1 = isNonZeroDose(slotMatch.groupValues[1])
            val s2 = isNonZeroDose(slotMatch.groupValues[2])
            val s3 = isNonZeroDose(slotMatch.groupValues[3])
            val s4Raw = slotMatch.groupValues.getOrNull(4).orEmpty()
            val s4 = s4Raw.isNotBlank() && isNonZeroDose(s4Raw)

            val times = buildList {
                if (s1) add(slots.morning())
                if (s2) add(slots.afternoon())
                if (s3) add(slots.evening())
                if (s4) add(slots.bedtime())
            }.distinct().sorted()

            if (times.isNotEmpty()) {
                val patternText = slotMatch.value.replace(" ", "")
                val label = when (times.size) {
                    1 -> "Once daily ($patternText)"
                    2 -> "Twice daily ($patternText)"
                    3 -> "3 times daily ($patternText)"
                    else -> "${times.size} times daily ($patternText)"
                }
                return ScheduleResult(times = times, frequencyLabel = label)
            }
        }

        // Every N hours (Q6H, Q8H, Q12H, every 8 hours)
        val everyHourMatch = everyHoursRegex.find(lower)
        if (everyHourMatch != null) {
            val interval = everyHourMatch.groupValues[1].toIntOrNull()
            if (interval != null && interval in 4..24) {
                val times = buildIntervalTimes(slots.morning(), interval)
                return ScheduleResult(
                    times = times,
                    frequencyLabel = "Every $interval hours"
                )
            }
        }

        // Clinical abbreviations & English frequency words
        return when {
            Regex("""\b(qid|q\.i\.d\.?|4\s*times\s*(?:a\s*day|daily)|four\s*times)\b""").containsMatchIn(lower) ->
                ScheduleResult(
                    times = listOf(slots.morning(), slots.afternoon(), slots.evening(), slots.bedtime()),
                    frequencyLabel = "4 times daily (QID)"
                )

            Regex("""\b(tds|t\.d\.s\.?|tid|t\.i\.d\.?|thrice|3\s*times\s*(?:a\s*day|daily)|three\s*times)\b""").containsMatchIn(lower) ->
                ScheduleResult(
                    times = listOf(slots.morning(), slots.afternoon(), slots.evening()),
                    frequencyLabel = "3 times daily (TDS)"
                )

            Regex("""\b(bd|b\.d\.?|bid|b\.i\.d\.?|twice|2\s*times\s*(?:a\s*day|daily)|two\s*times|morning\s*(?:&|and)\s*(?:night|evening))\b""").containsMatchIn(lower) ->
                ScheduleResult(
                    times = listOf(slots.morning(), slots.evening()),
                    frequencyLabel = "Twice daily (BD)"
                )

            Regex("""\b(hs|h\.s\.?|qhs|q\.h\.s\.?|at\s*bedtime|at\s*night|night|nightly|before\s*sleep|bedtime|nocte)\b""").containsMatchIn(lower) ->
                ScheduleResult(
                    times = listOf(slots.bedtime()),
                    frequencyLabel = "Once at night (HS)"
                )

            Regex("""\b(od|o\.d\.?|qd|q\.d\.?|qam|once\s*(?:a\s*day|daily)|every\s*morning|in\s*the\s*morning)\b""").containsMatchIn(lower) ->
                ScheduleResult(
                    times = listOf(slots.morning()),
                    frequencyLabel = "Once daily (OD)"
                )

            Regex("""\b(afternoon|midday|at\s*lunch)\b""").containsMatchIn(lower) ->
                ScheduleResult(
                    times = listOf(slots.afternoon()),
                    frequencyLabel = "Once in afternoon"
                )

            Regex("""\b(evening|at\s*dinner)\b""").containsMatchIn(lower) ->
                ScheduleResult(
                    times = listOf(slots.evening()),
                    frequencyLabel = "Once in evening"
                )

            else -> {
                val explicitCount = explicitTimesPerDayRegex.find(lower)?.groupValues?.getOrNull(1).orEmpty()
                when {
                    explicitCount.startsWith("4") -> ScheduleResult(
                        listOf(slots.morning(), slots.afternoon(), slots.evening(), slots.bedtime()),
                        "4 times daily"
                    )
                    explicitCount.startsWith("3") || explicitCount == "thrice" -> ScheduleResult(
                        listOf(slots.morning(), slots.afternoon(), slots.evening()),
                        "3 times daily"
                    )
                    explicitCount.startsWith("2") || explicitCount == "twice" -> ScheduleResult(
                        listOf(slots.morning(), slots.evening()),
                        "Twice daily"
                    )
                    else -> ScheduleResult(
                        times = listOf(slots.morning()),
                        frequencyLabel = "Once daily",
                        inferredDefault = true
                    )
                }
            }
        }
    }

    private fun buildIntervalTimes(start: ReminderTime, intervalHours: Int): List<ReminderTime> {
        val count = (24 / intervalHours).coerceIn(1, 6)
        return (0 until count).map { idx ->
            val hour = (start.hour + idx * intervalHours) % 24
            ReminderTime(hour, start.minute)
        }.distinct().sorted()
    }

    private fun isNonZeroDose(token: String): Boolean {
        val clean = token.trim()
        if (clean == "½" || clean == "¼" || clean == "¾") return true
        return (clean.toDoubleOrNull() ?: 0.0) > 0.0
    }

    private fun hasFrequencyKeyword(lower: String): Boolean {
        return Regex(
            """\b(od|o\.d\.?|qd|bd|b\.d\.?|bid|b\.i\.d\.?|tds|t\.d\.s\.?|tid|t\.i\.d\.?|qid|q\.i\.d\.?|hs|qhs|prn|sos|once|twice|thrice|daily|bedtime|morning|night|evening|alt\.?\s*days?|alternate\s*days?|weekly|every\s*\d+\s*(?:h(?:ours?|rs?)?|days?))\b"""
        ).containsMatchIn(lower)
    }

    private fun extractMedicationName(
        block: String,
        primaryDosage: String,
        bareStrengthToken: String?
    ): String {
        var working = block.substringBefore(" | ").trim()
        working = routePrefixOnlyRegex.replace(working, "").trim()
        working = formPrefixRegex.replace(working, "").trim()
        working = numberedItemRegex.replace(working, "").trim()

        // Strip trailing dosage (or bare Indian strength token)
        if (primaryDosage.isNotBlank()) {
            val idx = working.indexOf(primaryDosage, ignoreCase = true)
            if (idx > 1) {
                working = working.substring(0, idx)
            } else if (!bareStrengthToken.isNullOrBlank()) {
                val bareIdx = Regex("""\b${Regex.escape(bareStrengthToken)}\b""").find(working)?.range?.first
                if (bareIdx != null && bareIdx > 1) {
                    working = working.substring(0, bareIdx)
                }
            }
        }

        val cutPatterns = listOf(
            quantityRegex,
            slotPatternRegex,
            checkmarkSlotRegex,
            manShorthandRegex,
            durationDaysRegex,
            everyHoursRegex,
            intervalAlternateRegex,
            intervalWeeklyRegex,
            Regex(
                """\b(od|o\.d\.?|qd|bd|b\.d\.?|bid|b\.i\.d\.?|tds|t\.d\.s\.?|tid|t\.i\.d\.?|qid|hs|qhs|prn|sos|e\s*/\s*a|l\s*/\s*a|b\s*/\s*f|a\s*/\s*f|e\s*/\s*s|before\s*food|after\s*food|with\s*food|empty\s*stomach|once\s*daily|twice\s*daily|night|morning|evening|take\s+\d|sig:)\b""",
                RegexOption.IGNORE_CASE
            )
        )
        for (regex in cutPatterns) {
            val m = regex.find(working)
            if (m != null && m.range.first > 1) {
                working = working.substring(0, m.range.first)
            }
        }

        // Remove trailing form words if duplicated at end (e.g. "Propysalic Lotion" -> keep clean or strip redundant)
        return working
            .trim(' ', '-', '–', '—', ':', ',', '.', ';', '(', ')')
            .replace(Regex("\\s+"), " ")
            .split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.split("-").joinToString("-") { seg ->
                    if (seg.all { it.isUpperCase() } && seg.length > 3) {
                        seg.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
                    } else {
                        seg
                    }
                }
            }
    }

    private fun buildInstructionsNote(
        block: String,
        mealTiming: MealTiming,
        asNeeded: Boolean,
        bodyAreaOrRoute: String
    ): String {
        val parts = mutableListOf<String>()
        if (bodyAreaOrRoute.isNotBlank()) {
            parts.add(bodyAreaOrRoute)
        }
        if (mealTiming != MealTiming.ANYTIME) {
            parts.add(mealTiming.shortHint)
        }
        if (asNeeded) {
            parts.add("Take only when needed")
        }
        val extraSig = block.substringAfter(" | ", "").trim()
        if (extraSig.isNotBlank() && extraSig.length <= 90) {
            parts.add(extraSig)
        }
        return parts.distinct().joinToString(" • ")
    }

    const val SAMPLE_PRESCRIPTION_TEXT = """
Apollo Family Care Clinic
Dr. Rajesh Kumar, MBBS, MD
Date: 15 Dec 2026
c/o Fever, throat pain & acne

Rx:
1. T. CEFPO CV 325 (6) — 1-0-1 After food
2. T. ACENEXT-P (10) — 1-0-1 After food
3. T. PANTRAT 40 (5) — 1-0-0 Empty stomach
4. Cap. ZITBLOW 20mg x 2 months (30) — Night alternate days
"""
}
