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
 * - Indian clinic shorthand: T. / T / Tab. / Cap, / Syp., E/A, L/A, Soap, Lotion, Cream, Oint.,
 *   ✓ M / ✓ N, M/A/N, B/F, A/F, E/S, alt. days / alternate days / every 2 days, weekly,
 *   circled/parenthesized quantities like (6), (10), (30) or #10, and OCR lookalike cleanup.
 * - Clinical context extraction: c/o ..., Δ: ..., Diagnosis: ..., Dx: ...
 * - Quantity-to-Duration math self-verification & alternate-day auto-confirmation.
 * - Offline medicine strip OCR triangulation (exact brand, pharmacist salt substitute, cut-strip foil,
 *   FDC extra/missing salt mismatch, strength/concentration mismatch).
 * - Duplicate active ingredient (salt) and math conflict detection.
 */
object PrescriptionParser {

    private val formPrefixRegex = Regex(
        """^(?:rx[:.\s]*)?(?:\d+[.)]\s*|[•\-*]\s*)?(?:(?:e\s*/\s*a|l\s*/\s*a)\b[.,]?\s*)?(?:[tc][.,]?\s+|(?:tab(?:let)?s?|cap(?:sule)?s?|syp|syrup|susp(?:ension)?|inj(?:ection)?|eye\s*drops?|ear\s*drops?|nasal\s*drops?|drop(?:s)?|inhaler|rotacap|respules?|oint(?:ment)?|cream|gel|lotion|soap|face\s*wash|body\s*wash|wash|gargle(?:s)?|powder|sachet|patch)\b[.,]?\s*)""",
        RegexOption.IGNORE_CASE
    )

    private val routePrefixOnlyRegex = Regex(
        """^(?:rx[:.\s]*)?(?:\d+[.)]\s*|[•\-*]\s*)?(e\s*/\s*a|l\s*/\s*a)\b[.,]?\s*""",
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

    private const val SINGLE_DOSAGE_PATTERN =
        """(?:\d+(?:\.\d+)?\s*(?:mg|mcg|ug|µg|g|gm|iu)\s*/\s*(?:\d+(?:\.\d+)?)?\s*ml\b|\d+(?:\.\d+)?\s*%(?:\s*(?:w/w|w/v|v/v)\b)?|\d+(?:\.\d+)?(?:\s*/\s*\d+(?:\.\d+)?)?\s*(?:mg|mcg|ug|µg|g|gm|ml|iu|units?|puffs?|drops?|tsp|tbsp)\b)"""

    private val dosageRegex = Regex(
        """\b($SINGLE_DOSAGE_PATTERN)""",
        RegexOption.IGNORE_CASE
    )

    // Matches multi-strength FDC dosages like "10 mg + 5 mg", "100 mg + 325 mg + 15 mg", "100 mg + 1.5 mg"
    private val comboDosageRegex = Regex(
        """\b($SINGLE_DOSAGE_PATTERN(?:\s*\+\s*$SINGLE_DOSAGE_PATTERN){1,2})""",
        RegexOption.IGNORE_CASE
    )

    // OCR lookalike normalizers for slot patterns (l-0-l, O-0-1, 1-O-1) and numeric strengths (5OO mg, 4O mg, O.5 mg)
    private val ocrSlotFixRegex = Regex(
        """(?<![A-Za-z0-9])([0-3lI|Oo½¼¾](?:\.\d+)?)\s*([-–])\s*([0-3lI|Oo½¼¾](?:\.\d+)?)\s*([-–])\s*([0-3lI|Oo½¼¾](?:\.\d+)?)(?:\s*([-–])\s*([0-3lI|Oo½¼¾](?:\.\d+)?))?(?![A-Za-z0-9])"""
    )

    private val ocrDosageNumberFixRegex = Regex(
        """(?<![A-Za-z0-9])([0-9OoIl]+(?:\.[0-9OoIl]+)?)(?=\s*(?:mg|mcg|ug|µg|g|gm|ml|iu|units?|%)(?:\b|[^a-zA-Z]|$))""",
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

    // Commonwealth clinical fraction durations: 10/7 (10 days), 2/52 (2 weeks = 14 days), 3/12 (3 months = 90 days)
    private val fractionDurationRegex = Regex(
        """(?<![\d/])(\d{1,2})\s*/\s*(7|52|12)(?![\d/])"""
    )

    // Indian multiplicative shorthand: 1x1 (once daily), 1x2 (twice daily), 1x3 (3x daily)
    private val multiplicativeDoseRegex = Regex(
        """\b1\s*[x×]\s*([1-4])\b""",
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

    private val possessiveDoctorRegex = Regex(
        """\bDr\.?\s+[A-Z][A-Za-z.\s]{1,30}['’]s\b"""
    )

    private val clinicLineIndicators = listOf(
        "clinic", "hospital", "centre", "center", "care", "specialities", "specialties",
        "foundation", "institute", "diagnostics", "medical", "pharmacy", "health", "opd"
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

    private val stripNoiseRegex = Regex(
        """\b(?:mfg|exp\.?|expiry|batch|lot\s*no|m\.?r\.?p|rs\.?\s*\d|incl\.?\s*of\s*all\s*taxes|schedule\s*h|caution|not\s*to\s*be\s*sold|store\s*in\s*a|protect\s*from|keep\s*out\s*of\s*reach|barcode|marketed\s*(?:in|by)|manufactured\s*by|lic\.?\s*no|regd\.?\s*trademark)\b""",
        RegexOption.IGNORE_CASE
    )

    private val compositionFormStripRegex = Regex(
        """\b(?:gastro[- ]?resistant|film[- ]?coated|sustained[- ]?release|extended[- ]?release|prolonged[- ]?release|delayed[- ]?release|modified[- ]?release|orally\s*disintegrating|soft\s*gelatin|dispersible|chewable|effervescent|paediatric|pediatric|oral\s*suspension|oral\s*solution|ophthalmic\s*solution|eye\s*drops?|ear\s*drops?|nasal\s*drops?|oral\s*drops?|drops?|tablets?|capsules?|syrup|suspension|solution|inhalation|inhaler|rotacap|respules?|cream|ointment|gel|cleansing\s*bar|foaming\s*face\s*wash|face\s*wash|soap|ip|usp|bp|nf)\b""",
        RegexOption.IGNORE_CASE
    )

    private val compositionFormMarkerRegex = Regex(
        """\b(?:tablets?|capsules?|oral\s*suspension|oral\s*solution|ophthalmic\s*solution|eye\s*drops?|ear\s*drops?|nasal\s*drops?|drops?|inhalation|inhaler|rotacap|cream|ointment|gel|cleansing\s*bar|foaming\s*face\s*wash|face\s*wash|lotion|soap|gastro[- ]?resistant|sustained[- ]?release|extended[- ]?release|modified[- ]?release|film[- ]?coated|dispersible|soft\s*gelatin|orally\s*disintegrating|emollient|ip|usp|bp)\b""",
        RegexOption.IGNORE_CASE
    )

    private val saltNoiseWordsRegex = Regex(
        """\b(?:oral|orally|disintegrating|suspension|solution|drops?|eye|ear|nasal|ophthalmic|inhaler|inhalation|rotacap|respules?|syrup|elixir|pediatric|paediatric|gastro|resistant|prolonged|sustained|extended|delayed|modified|release|film|coated|soft|gelatin|chewable|dispersible|effervescent|sugar|free|mint|flavour|flavor|eq|equivalent|to|elemental|gentle|moisturizing|foaming|face|body|wash|cleansing|bar|soap|cream|lotion|ointment|gel|tablets?|capsules?|tabs?|caps?|pack|injection|vial|ampoule|ip|usp|bp|nf|diluted|paste|dried|sr|er|cr|dr|pr|xl|xr|dt|md|w/w|w/v|v/v|sodium|potassium|hydrochloride|dihydrochloride|hcl|dihydrate|trihydrate|monohydrate|mesylate|besylate|besilate|maleate|tartrate|succinate|fumarate|bisulfate|bisulphate|sulfate|sulphate|phosphate|propionate|dipropionate|valerate|proxetil|sesquihydrate|oxalate|acetate|citrate|lactate|gluconate|carbonate)\b""",
        RegexOption.IGNORE_CASE
    )

    private val trailingCalciumSaltRegex = Regex("""^(.+?)\s+calcium$""")

    private val trailingFormOrPharmacopoeiaForBrandRegex = Regex(
        """\b(?:tablets?|capsules?|ip|usp|bp|gastro[- ]?resistant|film[- ]?coated|oral\s*suspension|oral\s*solution|suspension|syrup|inhaler|cream|ointment|gel|drops?)\b""",
        RegexOption.IGNORE_CASE
    )

    // Curated comprehensive ~95-drug Indian clinical formulary for offline triangulation & duplicate salt alerts
    private data class IndianDrugEntry(
        val id: String,
        val canonicalSalts: List<String>,
        val compositionDisplay: String,
        val knownBrands: List<String>,
        val saltKeywords: List<String>
    ) {
        val canonicalSaltSet: Set<String> = canonicalSalts.toSet()
        val normalizedBrands: List<Pair<String, String>> = knownBrands
            .map { it to normalizeForSearch(it) }
            .filter { it.second.isNotBlank() }
            .sortedByDescending { it.second.length }
        val normalizedSaltKeywords: List<String> = saltKeywords
            .map { normalizeForSearch(it) }
            .filter { it.isNotBlank() }
    }

    private val indianDrugCatalog: List<IndianDrugEntry> = listOf(
        // --- Antibiotics & Anti-infectives ---
        IndianDrugEntry(
            id = "cefpo_cv",
            canonicalSalts = listOf("cefpodoxime", "clavulanate"),
            compositionDisplay = "Cefpodoxime Proxetil + Potassium Clavulanate",
            knownBrands = listOf(
                "cefpo cv", "cefpocv", "cefpo-cv", "gudcef cv", "gudcef-cv",
                "mahacef cv", "mahacef-cv", "swich cv", "cepodem xp", "cefoprox cv", "monocept cv"
            ),
            saltKeywords = listOf("cefpodoxime", "proxetil", "clavulanate", "clavulanic")
        ),
        IndianDrugEntry(
            id = "cefpodoxime",
            canonicalSalts = listOf("cefpodoxime"),
            compositionDisplay = "Cefpodoxime Proxetil",
            knownBrands = listOf("cefpo", "gudcef", "mahacef", "cepodem", "cefoprox", "swich", "cefpodoxime"),
            saltKeywords = listOf("cefpodoxime", "proxetil")
        ),
        IndianDrugEntry(
            id = "amox_clav",
            canonicalSalts = listOf("amoxicillin", "clavulanate"),
            compositionDisplay = "Amoxicillin + Potassium Clavulanate",
            knownBrands = listOf(
                "augmentin duo", "augmentin dds", "augmentin", "moxikind cv", "moxikind-cv",
                "clavam dry", "clavam", "amoxyclav", "moxclav", "advent", "mega cv", "sensiclav"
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
            id = "cephalexin",
            canonicalSalts = listOf("cephalexin"),
            compositionDisplay = "Cephalexin",
            knownBrands = listOf("phexin", "sporidex", "ceff", "cephalexin", "cefalexin"),
            saltKeywords = listOf("cephalexin", "cefalexin")
        ),
        IndianDrugEntry(
            id = "cefixime",
            canonicalSalts = listOf("cefixime"),
            compositionDisplay = "Cefixime",
            knownBrands = listOf("taxim-o", "taxim o", "zifi", "mahacef-o", "cefolac", "milixim", "cefixime"),
            saltKeywords = listOf("cefixime")
        ),
        IndianDrugEntry(
            id = "ofloxacin",
            canonicalSalts = listOf("ofloxacin"),
            compositionDisplay = "Ofloxacin",
            knownBrands = listOf("oflox", "zanocin", "zenflox", "tarivid", "ofloxacin"),
            saltKeywords = listOf("ofloxacin")
        ),
        IndianDrugEntry(
            id = "ciprofloxacin",
            canonicalSalts = listOf("ciprofloxacin"),
            compositionDisplay = "Ciprofloxacin",
            knownBrands = listOf("ciplox", "cifran", "alcipro", "cipro", "ciprofloxacin"),
            saltKeywords = listOf("ciprofloxacin")
        ),
        IndianDrugEntry(
            id = "levofloxacin",
            canonicalSalts = listOf("levofloxacin"),
            compositionDisplay = "Levofloxacin",
            knownBrands = listOf("levoflox", "glevo", "loxof", "tavanic", "levofloxacin"),
            saltKeywords = listOf("levofloxacin")
        ),
        IndianDrugEntry(
            id = "nitrofurantoin",
            canonicalSalts = listOf("nitrofurantoin"),
            compositionDisplay = "Nitrofurantoin",
            knownBrands = listOf("niftas", "urifast", "furadantin", "martifur", "nitrofurantoin"),
            saltKeywords = listOf("nitrofurantoin")
        ),
        IndianDrugEntry(
            id = "doxycycline",
            canonicalSalts = listOf("doxycycline"),
            compositionDisplay = "Doxycycline",
            knownBrands = listOf("doxt-sl", "doxt sl", "doxy-1", "doxy 1", "minicycline", "doxycycline"),
            saltKeywords = listOf("doxycycline")
        ),
        IndianDrugEntry(
            id = "metronidazole",
            canonicalSalts = listOf("metronidazole"),
            compositionDisplay = "Metronidazole",
            knownBrands = listOf("flagyl", "metrogyl", "aristogyl", "metronidazole"),
            saltKeywords = listOf("metronidazole")
        ),
        IndianDrugEntry(
            id = "clarithromycin",
            canonicalSalts = listOf("clarithromycin"),
            compositionDisplay = "Clarithromycin",
            knownBrands = listOf("claribid", "crixan", "clarithro", "clarithromycin"),
            saltKeywords = listOf("clarithromycin")
        ),

        // --- PPIs, GERD, GI & Hepatology ---
        IndianDrugEntry(
            id = "pantoprazole_dom",
            canonicalSalts = listOf("pantoprazole", "domperidone"),
            compositionDisplay = "Pantoprazole + Domperidone",
            knownBrands = listOf(
                "pan-d", "pan d", "pantop-d", "pantop d", "pantop dsr",
                "pantocid dsr", "pantodac dsr", "pantrat dsr", "pantrat d", "pan dsr"
            ),
            saltKeywords = listOf("pantoprazole", "domperidone")
        ),
        IndianDrugEntry(
            id = "pantoprazole",
            canonicalSalts = listOf("pantoprazole"),
            compositionDisplay = "Pantoprazole",
            knownBrands = listOf(
                "pantrat", "pantop", "pan-40", "pan 40", "pan-20", "pan 20",
                "pantocid", "pantodac", "pantin", "topp", "pantoprazole"
            ),
            saltKeywords = listOf("pantoprazole")
        ),
        IndianDrugEntry(
            id = "rabeprazole_dom",
            canonicalSalts = listOf("rabeprazole", "domperidone"),
            compositionDisplay = "Rabeprazole + Domperidone",
            knownBrands = listOf(
                "razo-d", "razo d", "rabicip-d", "rabicip d", "rabemac dsr",
                "rablet-d", "rablet d", "cyra-d", "cyra d", "veloz-d", "veloz d"
            ),
            saltKeywords = listOf("rabeprazole", "domperidone")
        ),
        IndianDrugEntry(
            id = "rabeprazole",
            canonicalSalts = listOf("rabeprazole"),
            compositionDisplay = "Rabeprazole",
            knownBrands = listOf("razo", "rablet", "rabeloc", "rabicip", "cyra", "veloz", "rabeprazole"),
            saltKeywords = listOf("rabeprazole")
        ),
        IndianDrugEntry(
            id = "omeprazole_dom",
            canonicalSalts = listOf("omeprazole", "domperidone"),
            compositionDisplay = "Omeprazole + Domperidone",
            knownBrands = listOf("omez-d", "omez d", "ocid-d", "ocid d", "omez dsr"),
            saltKeywords = listOf("omeprazole", "domperidone")
        ),
        IndianDrugEntry(
            id = "omeprazole",
            canonicalSalts = listOf("omeprazole"),
            compositionDisplay = "Omeprazole",
            knownBrands = listOf("omez", "ocid", "omeprazole"),
            saltKeywords = listOf("omeprazole")
        ),
        IndianDrugEntry(
            id = "esomeprazole_dom",
            canonicalSalts = listOf("esomeprazole", "domperidone"),
            compositionDisplay = "Esomeprazole + Domperidone",
            knownBrands = listOf("sompraz-d", "sompraz d", "nexpro-rd", "nexpro rd", "esomac-d"),
            saltKeywords = listOf("esomeprazole", "domperidone")
        ),
        IndianDrugEntry(
            id = "esomeprazole",
            canonicalSalts = listOf("esomeprazole"),
            compositionDisplay = "Esomeprazole",
            knownBrands = listOf("sompraz", "nexpro", "esomac", "esomeprazole"),
            saltKeywords = listOf("esomeprazole")
        ),
        IndianDrugEntry(
            id = "domperidone",
            canonicalSalts = listOf("domperidone"),
            compositionDisplay = "Domperidone",
            knownBrands = listOf("domstal", "vomistop", "motilium", "domperidone"),
            saltKeywords = listOf("domperidone")
        ),
        IndianDrugEntry(
            id = "ondansetron",
            canonicalSalts = listOf("ondansetron"),
            compositionDisplay = "Ondansetron",
            knownBrands = listOf("emeset", "ondem", "vomikind", "periset", "ondansetron"),
            saltKeywords = listOf("ondansetron")
        ),
        IndianDrugEntry(
            id = "ursodeoxycholic_acid",
            canonicalSalts = listOf("ursodeoxycholic acid"),
            compositionDisplay = "Ursodeoxycholic Acid",
            knownBrands = listOf("udiliv", "ursocol", "udihep", "ursokem", "ursodeoxycholic acid"),
            saltKeywords = listOf("ursodeoxycholic")
        ),
        IndianDrugEntry(
            id = "rifaximin",
            canonicalSalts = listOf("rifaximin"),
            compositionDisplay = "Rifaximin",
            knownBrands = listOf("rifagut", "rcifax", "sibofix", "torfix", "rifaximin"),
            saltKeywords = listOf("rifaximin")
        ),
        IndianDrugEntry(
            id = "sucralfate",
            canonicalSalts = listOf("sucralfate"),
            compositionDisplay = "Sucralfate",
            knownBrands = listOf("sucrafil", "pepsigard", "sucral", "sparacid", "sucralfate"),
            saltKeywords = listOf("sucralfate")
        ),

        // --- Analgesics, NSAIDs, Ortho & Muscle Relaxants ---
        IndianDrugEntry(
            id = "aceclofenac_para_serra",
            canonicalSalts = listOf("aceclofenac", "paracetamol", "serratiopeptidase"),
            compositionDisplay = "Aceclofenac + Paracetamol + Serratiopeptidase",
            knownBrands = listOf(
                "zerodol-sp", "zerodol sp", "acenext-sp", "acenext sp",
                "hifenac-d", "hifenac d", "signoflam", "aceclo sera"
            ),
            saltKeywords = listOf("aceclofenac", "paracetamol", "serratiopeptidase")
        ),
        IndianDrugEntry(
            id = "aceclofenac_para",
            canonicalSalts = listOf("aceclofenac", "paracetamol"),
            compositionDisplay = "Aceclofenac + Paracetamol",
            knownBrands = listOf(
                "acenext-p", "acenext p", "acenext", "zerodol-p", "zerodol p",
                "hifenac-p", "hifenac p", "acemiz plus", "dolokind plus",
                "aldigesic-p", "aldigesic p", "aceclo plus", "movexx plus"
            ),
            saltKeywords = listOf("aceclofenac", "paracetamol")
        ),
        IndianDrugEntry(
            id = "aceclofenac",
            canonicalSalts = listOf("aceclofenac"),
            compositionDisplay = "Aceclofenac",
            knownBrands = listOf("zerodol", "hifenac", "acemiz", "aceclofenac"),
            saltKeywords = listOf("aceclofenac")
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
            id = "tramadol_para",
            canonicalSalts = listOf("tramadol", "paracetamol"),
            compositionDisplay = "Tramadol + Paracetamol",
            knownBrands = listOf("ultracet", "tramasure plus", "dolowin tc", "calpol t", "tramazac p"),
            saltKeywords = listOf("tramadol", "paracetamol")
        ),
        IndianDrugEntry(
            id = "tramadol",
            canonicalSalts = listOf("tramadol"),
            compositionDisplay = "Tramadol",
            knownBrands = listOf("tramazac", "contrimal", "domadol", "tramadol"),
            saltKeywords = listOf("tramadol")
        ),
        IndianDrugEntry(
            id = "paracetamol",
            canonicalSalts = listOf("paracetamol"),
            compositionDisplay = "Paracetamol",
            knownBrands = listOf(
                "dolo-650", "dolo 650", "dolo 500", "dolo", "crocin", "calpol",
                "pacimol", "p-500", "p 500", "p-650", "p 650", "paracetamol", "acetaminophen"
            ),
            saltKeywords = listOf("paracetamol", "acetaminophen")
        ),
        IndianDrugEntry(
            id = "diclofenac",
            canonicalSalts = listOf("diclofenac"),
            compositionDisplay = "Diclofenac",
            knownBrands = listOf("voveran", "dynapar", "reactin", "diclofenac"),
            saltKeywords = listOf("diclofenac")
        ),
        IndianDrugEntry(
            id = "etoricoxib_thio",
            canonicalSalts = listOf("etoricoxib", "thiocolchicoside"),
            compositionDisplay = "Etoricoxib + Thiocolchicoside",
            knownBrands = listOf("nucoxia mr", "etoshine mr", "retoz mr"),
            saltKeywords = listOf("etoricoxib", "thiocolchicoside")
        ),
        IndianDrugEntry(
            id = "etoricoxib",
            canonicalSalts = listOf("etoricoxib"),
            compositionDisplay = "Etoricoxib",
            knownBrands = listOf("nucoxia", "etoshine", "etorica", "retoz", "etova", "etoricoxib"),
            saltKeywords = listOf("etoricoxib")
        ),
        IndianDrugEntry(
            id = "thiocolchicoside",
            canonicalSalts = listOf("thiocolchicoside"),
            compositionDisplay = "Thiocolchicoside",
            knownBrands = listOf("myoril", "thiospas", "thioquest", "muscoril", "thiocolchicoside"),
            saltKeywords = listOf("thiocolchicoside")
        ),
        IndianDrugEntry(
            id = "naproxen_dom",
            canonicalSalts = listOf("naproxen", "domperidone"),
            compositionDisplay = "Naproxen + Domperidone",
            knownBrands = listOf("naxdom", "napra-d", "napra d", "naprosyn-d", "xenadom"),
            saltKeywords = listOf("naproxen", "domperidone")
        ),
        IndianDrugEntry(
            id = "naproxen",
            canonicalSalts = listOf("naproxen"),
            compositionDisplay = "Naproxen",
            knownBrands = listOf("naprosyn", "xenar", "naproxen"),
            saltKeywords = listOf("naproxen")
        ),

        // --- Dermatology & Antifungals ---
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
            knownBrands = listOf("tretin", "retino-a", "retino a", "a-ret", "a ret", "revize", "tretinoin"),
            saltKeywords = listOf("tretinoin")
        ),
        IndianDrugEntry(
            id = "clobetasol_salicylic",
            canonicalSalts = listOf("clobetasol", "salicylic acid"),
            compositionDisplay = "Clobetasol Propionate + Salicylic Acid",
            knownBrands = listOf(
                "propysalic nf", "propysalic-nf", "propysalic soap", "propysalic",
                "salibeta soap", "salibeta", "clobetamil", "halovate s"
            ),
            saltKeywords = listOf("clobetasol", "salicylic")
        ),
        IndianDrugEntry(
            id = "salicylic_acid",
            canonicalSalts = listOf("salicylic acid"),
            compositionDisplay = "Salicylic Acid",
            knownBrands = listOf("saslic face wash", "saslic", "salicylix wash", "salicylix", "salicylic", "acne aid"),
            saltKeywords = listOf("salicylic")
        ),
        IndianDrugEntry(
            id = "dew_soft",
            canonicalSalts = listOf("gentle emollient cleanser"),
            compositionDisplay = "Aloe Vera + Glycerin Gentle Emollient",
            knownBrands = listOf("dew soft lotion", "dew soft", "dewsoft", "cetaphil", "moiz lotion", "moiz", "episof", "episoft"),
            saltKeywords = listOf("aloe vera", "glycerin", "cetyl alcohol", "emollient")
        ),
        IndianDrugEntry(
            id = "clindamycin",
            canonicalSalts = listOf("clindamycin"),
            compositionDisplay = "Clindamycin Phosphate",
            knownBrands = listOf("clindac-a", "clindac a", "acnesol", "deriva cms", "clindamycin"),
            saltKeywords = listOf("clindamycin")
        ),
        IndianDrugEntry(
            id = "benzoyl_peroxide",
            canonicalSalts = listOf("benzoyl peroxide"),
            compositionDisplay = "Benzoyl Peroxide",
            knownBrands = listOf("benzac ac", "benzac", "persol", "perobar", "benzoyl peroxide"),
            saltKeywords = listOf("benzoyl peroxide")
        ),
        IndianDrugEntry(
            id = "luliconazole",
            canonicalSalts = listOf("luliconazole"),
            compositionDisplay = "Luliconazole",
            knownBrands = listOf("lulifin", "lulican", "lulibet", "lulimac", "luliconazole"),
            saltKeywords = listOf("luliconazole")
        ),
        IndianDrugEntry(
            id = "terbinafine",
            canonicalSalts = listOf("terbinafine"),
            compositionDisplay = "Terbinafine",
            knownBrands = listOf("terbinaforce", "tyza", "sebifin", "zimig", "terbinafine"),
            saltKeywords = listOf("terbinafine")
        ),
        IndianDrugEntry(
            id = "mupirocin",
            canonicalSalts = listOf("mupirocin"),
            compositionDisplay = "Mupirocin",
            knownBrands = listOf("t-bact", "t bact", "mupimet", "bactroban", "supirocin", "mupirocin"),
            saltKeywords = listOf("mupirocin")
        ),
        IndianDrugEntry(
            id = "ketoconazole",
            canonicalSalts = listOf("ketoconazole"),
            compositionDisplay = "Ketoconazole",
            knownBrands = listOf("nizoral", "scalpe", "danfree", "ketomac", "ketoconazole"),
            saltKeywords = listOf("ketoconazole")
        ),
        IndianDrugEntry(
            id = "itraconazole",
            canonicalSalts = listOf("itraconazole"),
            compositionDisplay = "Itraconazole",
            knownBrands = listOf("candiforce", "itaspor", "syntran", "itraconazole"),
            saltKeywords = listOf("itraconazole")
        ),
        IndianDrugEntry(
            id = "adapalene",
            canonicalSalts = listOf("adapalene"),
            compositionDisplay = "Adapalene",
            knownBrands = listOf("adaferin", "deriva", "adiff", "adapalene"),
            saltKeywords = listOf("adapalene")
        ),

        // --- Diabetes & Endocrinology / Thyroid ---
        IndianDrugEntry(
            id = "glimepiride_metformin",
            canonicalSalts = listOf("glimepiride", "metformin"),
            compositionDisplay = "Glimepiride + Metformin",
            knownBrands = listOf(
                "glycomet-gp 1", "glycomet gp 1", "glycomet-gp 2", "glycomet gp 2",
                "glycomet-gp", "glycomet gp", "glimestar-m1", "glimestar m1",
                "glimestar-m2", "glimestar m2", "amaryl m", "gemer", "gluconorm g"
            ),
            saltKeywords = listOf("glimepiride", "metformin")
        ),
        IndianDrugEntry(
            id = "metformin",
            canonicalSalts = listOf("metformin"),
            compositionDisplay = "Metformin Hydrochloride",
            knownBrands = listOf("glycomet", "glucophage", "cetapin", "obimet", "glyciphage", "metformin"),
            saltKeywords = listOf("metformin")
        ),
        IndianDrugEntry(
            id = "glimepiride",
            canonicalSalts = listOf("glimepiride"),
            compositionDisplay = "Glimepiride",
            knownBrands = listOf("amaryl", "glimestar", "glimer", "zoryl", "glimepiride"),
            saltKeywords = listOf("glimepiride")
        ),
        IndianDrugEntry(
            id = "sitagliptin",
            canonicalSalts = listOf("sitagliptin"),
            compositionDisplay = "Sitagliptin",
            knownBrands = listOf("januvia", "istavel", "zita", "sitaglyn", "sitagliptin"),
            saltKeywords = listOf("sitagliptin")
        ),
        IndianDrugEntry(
            id = "vildagliptin",
            canonicalSalts = listOf("vildagliptin"),
            compositionDisplay = "Vildagliptin",
            knownBrands = listOf("galvus", "zomelis", "jalra", "vysov", "vildagliptin"),
            saltKeywords = listOf("vildagliptin")
        ),
        IndianDrugEntry(
            id = "empagliflozin",
            canonicalSalts = listOf("empagliflozin"),
            compositionDisplay = "Empagliflozin",
            knownBrands = listOf("jardiance", "gibtulio", "empaone", "empagliflozin"),
            saltKeywords = listOf("empagliflozin")
        ),
        IndianDrugEntry(
            id = "dapagliflozin",
            canonicalSalts = listOf("dapagliflozin"),
            compositionDisplay = "Dapagliflozin",
            knownBrands = listOf("forxiga", "udapa", "oxra", "dapagliflozin"),
            saltKeywords = listOf("dapagliflozin")
        ),
        IndianDrugEntry(
            id = "levothyroxine",
            canonicalSalts = listOf("levothyroxine"),
            compositionDisplay = "Levothyroxine Sodium",
            knownBrands = listOf("thyronorm", "eltroxin", "thyrox", "levothyroxine"),
            saltKeywords = listOf("levothyroxine", "thyroxine")
        ),

        // --- Cardiology, Antihypertensives, Lipids & Antiplatelets ---
        IndianDrugEntry(
            id = "telmisartan_hctz",
            canonicalSalts = listOf("telmisartan", "hydrochlorothiazide"),
            compositionDisplay = "Telmisartan + Hydrochlorothiazide",
            knownBrands = listOf(
                "telma-h", "telma h", "telsar-h", "telsar h",
                "telmikind-h", "telmikind h", "tazloc-h", "telvas-h"
            ),
            saltKeywords = listOf("telmisartan", "hydrochlorothiazide")
        ),
        IndianDrugEntry(
            id = "telmisartan_amlo",
            canonicalSalts = listOf("telmisartan", "amlodipine"),
            compositionDisplay = "Telmisartan + Amlodipine",
            knownBrands = listOf(
                "telma-am", "telma am", "telsar-a", "telsar a",
                "telmikind-am", "telmikind am", "tazloc-am", "telvas-am"
            ),
            saltKeywords = listOf("telmisartan", "amlodipine")
        ),
        IndianDrugEntry(
            id = "telmisartan",
            canonicalSalts = listOf("telmisartan"),
            compositionDisplay = "Telmisartan",
            knownBrands = listOf("telma", "telsar", "telmikind", "tazloc", "telvas", "telmisartan"),
            saltKeywords = listOf("telmisartan")
        ),
        IndianDrugEntry(
            id = "amlodipine",
            canonicalSalts = listOf("amlodipine"),
            compositionDisplay = "Amlodipine",
            knownBrands = listOf("amlong", "stamlo", "amlokind", "amlovas", "amlodipine"),
            saltKeywords = listOf("amlodipine")
        ),
        IndianDrugEntry(
            id = "atorvastatin",
            canonicalSalts = listOf("atorvastatin"),
            compositionDisplay = "Atorvastatin",
            knownBrands = listOf("atorva", "lipitor", "tonact", "storvas", "atocor", "lipvas", "atorvastatin"),
            saltKeywords = listOf("atorvastatin")
        ),
        IndianDrugEntry(
            id = "rosuvastatin",
            canonicalSalts = listOf("rosuvastatin"),
            compositionDisplay = "Rosuvastatin",
            knownBrands = listOf("rosuvas", "rozavel", "rosulip", "crestor", "razel", "rosuvastatin"),
            saltKeywords = listOf("rosuvastatin")
        ),
        IndianDrugEntry(
            id = "aspirin",
            canonicalSalts = listOf("aspirin"),
            compositionDisplay = "Aspirin",
            knownBrands = listOf("ecosprin", "loprin", "disprin", "delisprin", "aspirin"),
            saltKeywords = listOf("aspirin", "acetylsalicylic")
        ),
        IndianDrugEntry(
            id = "clopidogrel",
            canonicalSalts = listOf("clopidogrel"),
            compositionDisplay = "Clopidogrel",
            knownBrands = listOf("clopilet", "deplatt", "clopivas", "plavix", "clopidogrel"),
            saltKeywords = listOf("clopidogrel")
        ),
        IndianDrugEntry(
            id = "metoprolol",
            canonicalSalts = listOf("metoprolol"),
            compositionDisplay = "Metoprolol",
            knownBrands = listOf("betaloc", "metolar", "seloken", "prolomet", "metoprolol"),
            saltKeywords = listOf("metoprolol")
        ),
        IndianDrugEntry(
            id = "losartan",
            canonicalSalts = listOf("losartan"),
            compositionDisplay = "Losartan",
            knownBrands = listOf("losar", "repace", "losacar", "losartan"),
            saltKeywords = listOf("losartan")
        ),

        // --- Respiratory, Allergy, Ophthalmology & ENT ---
        IndianDrugEntry(
            id = "montelukast_levocet",
            canonicalSalts = listOf("montelukast", "levocetirizine"),
            compositionDisplay = "Montelukast + Levocetirizine",
            knownBrands = listOf("montair lc", "montair-lc", "montek lc", "montek-lc", "telekast l", "montina l"),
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
            id = "bilastine",
            canonicalSalts = listOf("bilastine"),
            compositionDisplay = "Bilastine",
            knownBrands = listOf("bilasure", "bilazap", "bilagra", "bilastine"),
            saltKeywords = listOf("bilastine")
        ),
        IndianDrugEntry(
            id = "fexofenadine",
            canonicalSalts = listOf("fexofenadine"),
            compositionDisplay = "Fexofenadine",
            knownBrands = listOf("allegra", "fexova", "altiva", "histafree", "fexofenadine"),
            saltKeywords = listOf("fexofenadine")
        ),
        IndianDrugEntry(
            id = "budesonide",
            canonicalSalts = listOf("budesonide"),
            compositionDisplay = "Budesonide",
            knownBrands = listOf("budecort", "derinide", "pulmicort", "budesonide"),
            saltKeywords = listOf("budesonide")
        ),
        IndianDrugEntry(
            id = "salbutamol",
            canonicalSalts = listOf("salbutamol"),
            compositionDisplay = "Salbutamol",
            knownBrands = listOf("asthalin", "salbair", "ventolin", "salbutamol"),
            saltKeywords = listOf("salbutamol", "albuterol")
        ),
        IndianDrugEntry(
            id = "moxifloxacin",
            canonicalSalts = listOf("moxifloxacin"),
            compositionDisplay = "Moxifloxacin",
            knownBrands = listOf("milflox", "moxicip", "vigamox", "moxigram", "moxifloxacin"),
            saltKeywords = listOf("moxifloxacin")
        ),
        IndianDrugEntry(
            id = "carboxymethylcellulose",
            canonicalSalts = listOf("carboxymethylcellulose"),
            compositionDisplay = "Carboxymethylcellulose Sodium",
            knownBrands = listOf(
                "refresh tears", "refresh liquigel", "lubistar",
                "add tears", "tears naturale", "carboxymethylcellulose"
            ),
            saltKeywords = listOf("carboxymethylcellulose")
        ),
        IndianDrugEntry(
            id = "xylometazoline",
            canonicalSalts = listOf("xylometazoline"),
            compositionDisplay = "Xylometazoline Hydrochloride",
            knownBrands = listOf("otrivin paediatric", "otrivin", "nasivion", "otrinoz", "xylometazoline"),
            saltKeywords = listOf("xylometazoline")
        ),
        IndianDrugEntry(
            id = "betahistine",
            canonicalSalts = listOf("betahistine"),
            compositionDisplay = "Betahistine",
            knownBrands = listOf("vertin", "betavert", "gidin", "betahistine"),
            saltKeywords = listOf("betahistine")
        ),

        // --- Neurology & Psychiatry ---
        IndianDrugEntry(
            id = "pregabalin",
            canonicalSalts = listOf("pregabalin"),
            compositionDisplay = "Pregabalin",
            knownBrands = listOf("pregalin", "lyrica", "pregabid", "maxgalin", "nervijen", "pregabalin"),
            saltKeywords = listOf("pregabalin")
        ),
        IndianDrugEntry(
            id = "amitriptyline",
            canonicalSalts = listOf("amitriptyline"),
            compositionDisplay = "Amitriptyline",
            knownBrands = listOf("tryptomer", "amitone", "sarotena", "eliwel", "amitriptyline"),
            saltKeywords = listOf("amitriptyline")
        ),
        IndianDrugEntry(
            id = "escitalopram",
            canonicalSalts = listOf("escitalopram"),
            compositionDisplay = "Escitalopram",
            knownBrands = listOf("nexito", "cipralex", "stalopam", "feliz s", "escitalopram"),
            saltKeywords = listOf("escitalopram")
        ),
        IndianDrugEntry(
            id = "clonazepam",
            canonicalSalts = listOf("clonazepam"),
            compositionDisplay = "Clonazepam",
            knownBrands = listOf("clonotril", "petril", "rivotril", "zapiz", "clonazepam"),
            saltKeywords = listOf("clonazepam")
        ),
        IndianDrugEntry(
            id = "duloxetine",
            canonicalSalts = listOf("duloxetine"),
            compositionDisplay = "Duloxetine",
            knownBrands = listOf("duzela", "symbal", "dulane", "cymbalta", "duloxetine"),
            saltKeywords = listOf("duloxetine")
        ),

        // --- Vitamins, Hematology, Gynecology, Urology & Rheumatology ---
        IndianDrugEntry(
            id = "calcium_vitd3",
            canonicalSalts = listOf("calcium", "cholecalciferol"),
            compositionDisplay = "Calcium + Cholecalciferol",
            knownBrands = listOf("shelcal 500", "shelcal", "gemcal", "cipcal", "calcimax", "ostocalcium"),
            saltKeywords = listOf("calcium", "cholecalciferol", "vitamin d3", "vit d3")
        ),
        IndianDrugEntry(
            id = "cholecalciferol",
            canonicalSalts = listOf("cholecalciferol"),
            compositionDisplay = "Cholecalciferol",
            knownBrands = listOf("uprise-d3", "uprise d3", "calcirol", "arachitol", "d-rise", "tayo", "cholecalciferol"),
            saltKeywords = listOf("cholecalciferol", "vitamin d3", "vit d3")
        ),
        IndianDrugEntry(
            id = "ferrous_ascorbate_folic",
            canonicalSalts = listOf("ferrous ascorbate", "folic acid"),
            compositionDisplay = "Ferrous Ascorbate + Folic Acid",
            knownBrands = listOf("orofer-xt", "orofer xt", "autrin", "dexorange", "livogen", "hemfer", "feronia-xt"),
            saltKeywords = listOf("ferrous ascorbate", "folic acid")
        ),
        IndianDrugEntry(
            id = "methylcobalamin",
            canonicalSalts = listOf("methylcobalamin"),
            compositionDisplay = "Methylcobalamin",
            knownBrands = listOf("methycobal", "nurokind", "neurobion", "mecobal", "methylcobalamin"),
            saltKeywords = listOf("methylcobalamin", "mecobalamin")
        ),
        IndianDrugEntry(
            id = "folic_acid",
            canonicalSalts = listOf("folic acid"),
            compositionDisplay = "Folic Acid",
            knownBrands = listOf("folvite", "fol-5", "fol 5", "folsafe", "folic acid"),
            saltKeywords = listOf("folic acid")
        ),
        IndianDrugEntry(
            id = "tamsulosin",
            canonicalSalts = listOf("tamsulosin"),
            compositionDisplay = "Tamsulosin",
            knownBrands = listOf("urimax", "veltam", "contiflo", "flomax", "tamsulosin"),
            saltKeywords = listOf("tamsulosin")
        ),
        IndianDrugEntry(
            id = "febuxostat",
            canonicalSalts = listOf("febuxostat"),
            compositionDisplay = "Febuxostat",
            knownBrands = listOf("febustat", "zurig", "febutaz", "foxstat", "febuxostat"),
            saltKeywords = listOf("febuxostat")
        ),
        IndianDrugEntry(
            id = "deflazacort",
            canonicalSalts = listOf("deflazacort"),
            compositionDisplay = "Deflazacort",
            knownBrands = listOf("defcort", "enzocort", "dezacor", "orthocort", "deflazacort"),
            saltKeywords = listOf("deflazacort")
        ),
        IndianDrugEntry(
            id = "tranexamic_acid",
            canonicalSalts = listOf("tranexamic acid"),
            compositionDisplay = "Tranexamic Acid",
            knownBrands = listOf("pause", "texakind", "trapic", "trenaxa", "tranexamic acid"),
            saltKeywords = listOf("tranexamic acid", "tranexamic")
        )
    )

    private val saltAliases: Map<String, String> = mapOf(
        "acetaminophen" to "paracetamol",
        "paracetamol ip" to "paracetamol",
        "amoxycillin" to "amoxicillin",
        "amoxicillin trihydrate" to "amoxicillin",
        "amoxycillin trihydrate" to "amoxicillin",
        "potassium clavulanate" to "clavulanate",
        "clavulanic acid" to "clavulanate",
        "clavulanic" to "clavulanate",
        "cefpodoxime proxetil" to "cefpodoxime",
        "proxetil" to "cefpodoxime",
        "pantoprazole sodium" to "pantoprazole",
        "rabeprazole sodium" to "rabeprazole",
        "clobetasol propionate" to "clobetasol",
        "metformin hydrochloride" to "metformin",
        "metformin hcl" to "metformin",
        "levothyroxine sodium" to "levothyroxine",
        "thyroxine" to "levothyroxine",
        "cefalexin" to "cephalexin",
        "clindamycin phosphate" to "clindamycin",
        "cetirizine dihydrochloride" to "cetirizine",
        "cetirizine hydrochloride" to "cetirizine",
        "cetirizine hcl" to "cetirizine",
        "levocetirizine dihydrochloride" to "levocetirizine",
        "atorvastatin calcium" to "atorvastatin",
        "rosuvastatin calcium" to "rosuvastatin",
        "amlodipine besilate" to "amlodipine",
        "amlodipine besylate" to "amlodipine",
        "diclofenac sodium" to "diclofenac",
        "naproxen sodium" to "naproxen",
        "montelukast sodium" to "montelukast",
        "vitamin d3" to "cholecalciferol",
        "vit d3" to "cholecalciferol",
        "mecobalamin" to "methylcobalamin",
        "albuterol" to "salbutamol",
        "acetylsalicylic acid" to "aspirin",
        "aloe vera" to "gentle emollient cleanser",
        "glycerin" to "gentle emollient cleanser",
        "emollient" to "gentle emollient cleanser"
    )

    // Pre-grouped aliases by canonical salt for fast O(1) lookup
    private val aliasesByCanonicalSalt: Map<String, List<String>> = buildMap {
        val grouped = mutableMapOf<String, MutableList<String>>()
        for ((alias, canonical) in saltAliases) {
            grouped.getOrPut(canonical) { mutableListOf() }.add(normalizeForSearch(alias))
        }
        for ((k, v) in grouped) {
            put(k, v.distinct())
        }
    }

    private val allCanonicalSaltKeywords: Set<String> = buildSet {
        for (entry in indianDrugCatalog) {
            addAll(entry.canonicalSalts)
            addAll(entry.normalizedSaltKeywords)
        }
        addAll(saltAliases.keys.map { normalizeForSearch(it) })
    }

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
        val drafts = candidateBlocks.flatMap { block ->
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
     * prescription draft using scoped per-strip block matching + Indian generic salt lookup + strength checks.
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

        val stripBlocks = parseStripBlocks(cleanedStrip)
        val primaryStripPhoto = stripFrontPath?.takeIf { it.isNotBlank() }
            ?: stripBackPath?.takeIf { it.isNotBlank() }

        // First pass: resolve all clean exact/substitute matches so FDC mismatch checks never steal another med's matched strip
        val cleanMatchedBlockIndices = mutableSetOf<Int>()
        val firstPassResults = draft.medications.map { med ->
            val match = findCleanStripMatch(med, stripBlocks)
            if (match != null) {
                cleanMatchedBlockIndices.add(match.block.index)
            }
            med to match
        }

        val updatedMeds = firstPassResults.map { (med, cleanMatch) ->
            applyTriangulationMatch(
                med = med,
                cleanMatch = cleanMatch,
                stripBlocks = stripBlocks,
                cleanMatchedBlockIndices = cleanMatchedBlockIndices,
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

    fun isHighDoseWeeklyDrug(name: String, composition: String = "", dosage: String = ""): Boolean {
        val combined = "$name $composition $dosage".lowercase(Locale.US)
        val isVitD60k = (combined.contains("60000") || combined.contains("60,000") || Regex("""\b60\s*k\b""").containsMatchIn(combined)) &&
            (combined.contains("cholecalciferol") || combined.contains("d3") || combined.contains("uprise") || combined.contains("calcirol") || combined.contains("arachitol") || combined.contains("vitamin d"))
        val isFluconazole150 = (combined.contains("fluconazole") || combined.contains("forcan") || combined.contains("fluka") || combined.contains("zocon")) &&
            Regex("""\b150\b""").containsMatchIn(combined)
        val isAlendronate70 = (combined.contains("alendronate") || combined.contains("osteofos")) &&
            Regex("""\b70\b""").containsMatchIn(combined)
        return isVitD60k || isFluconazole150 || isAlendronate70
    }

    fun isNarrowTherapeuticIndexDrug(text: String): Boolean {
        val lower = text.lowercase(Locale.US)
        return listOf("levothyroxine", "thyroxine", "thyronorm", "eltroxin", "warfarin", "phenytoin", "carbamazepine", "digoxin", "lithium")
            .any { lower.contains(it) }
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

        // 2. Clinical spacing interaction checks (e.g., Levothyroxine + Calcium/Iron >= 4h apart)
        val hasLevothyroxine = saltToMeds.containsKey("levothyroxine")
        if (hasLevothyroxine) {
            val interactingMinerals = listOfNotNull(
                saltToMeds["calcium"]?.firstOrNull()?.name,
                saltToMeds["ferrous ascorbate"]?.firstOrNull()?.name,
                saltToMeds["iron"]?.firstOrNull()?.name
            ).distinct()
            if (interactingMinerals.isNotEmpty()) {
                val thyroName = saltToMeds["levothyroxine"]?.firstOrNull()?.name ?: "Levothyroxine"
                alerts.add(
                    "Spacing interaction: Take $thyroName on an empty stomach and keep at least 4 hours apart from ${interactingMinerals.joinToString(" & ")} for proper absorption."
                )
            }
        }

        // 3. Quantity-to-duration math conflict & mismatch alerts
        for (med in meds) {
            if (med.verificationStatus == VerificationStatus.MISMATCH_ALERT) {
                val note = med.verificationNote.ifBlank {
                    "Medicine strip mismatch detected — confirm with pharmacist before taking."
                }
                alerts.add("${med.name}: $note")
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
    // Offline Triangulation Helpers (Scoped Per-Strip Blocks)
    // -------------------------------------------------------------------------

    private data class StripBlock(
        val index: Int,
        val rawText: String,
        val normalized: String,
        val paddedNormalized: String,
        val cleanLines: List<String>,
        val brandHeaderLine: String,
        val brandHeaderNormalized: String,
        val brandHeaderPadded: String,
        val compositionLine: String?,
        val cleanedComposition: String,
        val detectedEntry: IndianDrugEntry?,
        val canonicalSalts: Set<String>,
        val detectedBrand: String,
        val strengths: List<StrengthValue>,
        val isCutStripFoil: Boolean
    )

    private data class StripMatchCandidate(
        val block: StripBlock,
        val isExactBrandMatch: Boolean,
        val dispensedBrand: String,
        val composition: String,
        val compositionMismatchMessage: String? = null
    )

    private data class StrengthValue(
        val amount: Double,
        val unit: String,
        val rawText: String
    )

    private fun isStripNoiseLine(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.isBlank()) return true
        // Lines with no ASCII letters (e.g. Devanagari regulatory cautions or pure symbols/numbers)
        if (!trimmed.any { it in 'A'..'Z' || it in 'a'..'z' }) return true
        return stripNoiseRegex.containsMatchIn(trimmed)
    }

    private fun parseStripBlocks(stripOcrText: String): List<StripBlock> {
        val rawBlocks = stripOcrText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .split(Regex("""\n\s*\n+|---+|===+"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val parsed = mutableListOf<StripBlock>()
        for (rawBlock in rawBlocks) {
            val cleanLines = rawBlock.lines()
                .map { it.trim().replace(Regex("\\s+"), " ") }
                .filter { it.isNotBlank() && !isStripNoiseLine(it) }
            if (cleanLines.isEmpty()) continue

            val firstLine = cleanLines.first()
            val startsWithEllipsis = firstLine.startsWith("...") || firstLine.startsWith("…")

            val brandHeaderLine: String
            val rawCompositionLine: String?
            val isCutStripFoil: Boolean

            if (startsWithEllipsis) {
                isCutStripFoil = true
                brandHeaderLine = ""
                rawCompositionLine = firstLine
            } else if (cleanLines.size == 1) {
                val singleLooksLikeComp = looksLikePureCompositionLine(firstLine)
                if (singleLooksLikeComp) {
                    isCutStripFoil = true
                    brandHeaderLine = ""
                    rawCompositionLine = firstLine
                } else {
                    isCutStripFoil = false
                    brandHeaderLine = firstLine
                    rawCompositionLine = null
                }
            } else {
                isCutStripFoil = false
                brandHeaderLine = firstLine
                rawCompositionLine = findPrintedCompositionLine(
                    lines = cleanLines.drop(1),
                    brandHeaderLine = brandHeaderLine,
                    targetEntry = null
                ) ?: cleanLines.drop(1).firstOrNull { line ->
                    extractStrengthValues(line).isNotEmpty() ||
                        line.contains("+") ||
                        line.contains("&") ||
                        compositionFormMarkerRegex.containsMatchIn(line)
                }
            }

            val normFull = normalizeForSearch(cleanLines.joinToString(" "))
            val paddedFull = " $normFull "
            val normHeader = normalizeForSearch(brandHeaderLine)
            val paddedHeader = if (normHeader.isNotBlank()) " $normHeader " else ""

            // Resolve drug entry from printed composition line FIRST (ground truth), then brand header
            val entryFromComp = rawCompositionLine?.let { lookupDrugEntryByText(it) }
            val entryFromHeader = if (brandHeaderLine.isNotBlank()) lookupDrugEntryByText(brandHeaderLine) else null
            val detectedEntry = entryFromComp ?: entryFromHeader ?: lookupDrugEntryByText(cleanLines.joinToString(" "))

            val refinedCompLine = rawCompositionLine ?: findPrintedCompositionLine(
                lines = cleanLines,
                brandHeaderLine = brandHeaderLine,
                targetEntry = detectedEntry
            )

            val cleanedComposition = cleanPrintedCompositionLine(refinedCompLine, detectedEntry)
            val canonicalSalts: Set<String> = when {
                detectedEntry != null -> detectedEntry.canonicalSaltSet
                cleanedComposition.isNotBlank() -> extractSaltsFromComposition(cleanedComposition).toSet()
                else -> emptySet()
            }

            val detectedBrand = if (brandHeaderLine.isNotBlank()) {
                extractBrandFromHeaderLine(brandHeaderLine, detectedEntry)
            } else {
                ""
            }

            // Prefer strengths from composition line (ground truth), falling back to brand header line
            val compStrengths = refinedCompLine?.let { extractStrengthValues(it) }.orEmpty()
            val headerStrengths = if (brandHeaderLine.isNotBlank()) extractStrengthValues(brandHeaderLine) else emptyList()
            val strengths = compStrengths.ifEmpty { headerStrengths }

            parsed.add(
                StripBlock(
                    index = parsed.size,
                    rawText = rawBlock,
                    normalized = normFull,
                    paddedNormalized = paddedFull,
                    cleanLines = cleanLines,
                    brandHeaderLine = brandHeaderLine,
                    brandHeaderNormalized = normHeader,
                    brandHeaderPadded = paddedHeader,
                    compositionLine = refinedCompLine,
                    cleanedComposition = cleanedComposition,
                    detectedEntry = detectedEntry,
                    canonicalSalts = canonicalSalts,
                    detectedBrand = detectedBrand,
                    strengths = strengths,
                    isCutStripFoil = isCutStripFoil
                )
            )
        }
        return parsed
    }

    private fun looksLikePureCompositionLine(line: String): Boolean {
        if (line.startsWith("...") || line.startsWith("…")) return true
        val norm = normalizeForSearch(line)
        val padded = " $norm "
        val hasFormMarker = compositionFormMarkerRegex.containsMatchIn(line)
        val hasSaltWord = allCanonicalSaltKeywords.any { kw -> kw.length >= 4 && padded.contains(" $kw ") }
        if (hasSaltWord && (hasFormMarker || extractStrengthValues(line).isNotEmpty())) {
            // Make sure it's not an ALL-CAPS brand header like "MONTAIR LC 10 mg + 5 mg"
            val isAllCapsBrand = isAllCapsBrandHeader(line)
            if (!isAllCapsBrand) return true
        }
        return false
    }

    private fun isAllCapsBrandHeader(line: String): Boolean {
        val letters = line.filter { it.isLetter() }
        if (letters.isEmpty()) return false
        // Exclude unit letters like mg/mcg/ml/w/v when checking uppercase brand header
        val withoutUnits = line
            .replace(comboDosageRegex, " ")
            .replace(dosageRegex, " ")
            .replace(Regex("""\b(?:w/w|w/v|v/v|ip|usp|bp)\b""", RegexOption.IGNORE_CASE), " ")
        val coreLetters = withoutUnits.filter { it.isLetter() }
        return coreLetters.isNotEmpty() && coreLetters.all { it.isUpperCase() }
    }

    private fun findPrintedCompositionLine(
        lines: List<String>,
        brandHeaderLine: String,
        targetEntry: IndianDrugEntry?
    ): String? {
        val brandNorm = normalizeForSearch(
            brandHeaderLine
                .replace(comboDosageRegex, "")
                .replace(dosageRegex, "")
        )

        // Priority 1: Non-brand-header line with targetEntry salt keywords (with or without strength — supports lotions!)
        if (targetEntry != null) {
            for (line in lines) {
                if (isSameAsBrandHeader(line, brandNorm, targetEntry)) continue
                val padded = " ${normalizeForSearch(line)} "
                val hasSalt = targetEntry.normalizedSaltKeywords.any { kw -> padded.contains(" $kw ") } ||
                    targetEntry.canonicalSalts.any { salt -> matchesSaltInPaddedText(salt, padded) }
                if (hasSalt) return line
            }
        }

        // Priority 2: Non-brand-header line that has strength/concentration OR "+"/"&" OR pharmaceutical form marker
        // Works for BOTH catalog and non-catalog single-salt drugs (e.g. "Folic Acid 5 mg Tablets IP", "Aspirin 75 mg Tablets IP")
        for (line in lines) {
            if (isSameAsBrandHeader(line, brandNorm, targetEntry)) continue
            val hasStrength = extractStrengthValues(line).isNotEmpty()
            val hasFormOrCombo = compositionFormMarkerRegex.containsMatchIn(line) ||
                line.contains("+") ||
                line.contains("&")
            if (hasStrength || hasFormOrCombo) {
                return line
            }
        }

        return null
    }

    private fun isSameAsBrandHeader(line: String, brandNorm: String, targetEntry: IndianDrugEntry?): Boolean {
        if (line.startsWith("...") || line.startsWith("…")) return false
        val lineNoDosage = normalizeForSearch(
            line.replace(comboDosageRegex, "").replace(dosageRegex, "")
        )
        if (brandNorm.isNotBlank() && lineNoDosage == brandNorm) return true
        // Skip ALL-CAPS brand headers (e.g., "MONTAIR LC 10 mg + 5 mg", "PANTOCID DSR 40 mg + 30 mg")
        // unless the line contains a known pharmaceutical form word like Tablets/Capsules/IP
        if (isAllCapsBrandHeader(line) && !compositionFormMarkerRegex.containsMatchIn(line)) {
            val padded = " ${normalizeForSearch(line)} "
            val hasExplicitSalt = targetEntry?.normalizedSaltKeywords?.any { padded.contains(" $it ") } == true
            if (!hasExplicitSalt) return true
        }
        return false
    }

    private fun cleanPrintedCompositionLine(rawLine: String?, targetEntry: IndianDrugEntry?): String {
        if (rawLine.isNullOrBlank()) return ""
        var cleaned = rawLine
            .replace("…", " ")
            .replace(Regex("""^\.+\s*"""), "")
            .replace(compositionFormStripRegex, " ")
            .replace(Regex("""\s*\+\s*"""), " + ")
            .replace(Regex("""\s*&\s*"""), " + ")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '–', ':', ',', '.', ';', '+')

        // Remove duplicate trailing "Lotion" if printed twice (e.g. "Gentle Emollient Lotion Lotion IP")
        cleaned = cleaned.replace(Regex("""\b(lotion)\s+\1\b""", RegexOption.IGNORE_CASE), "$1")

        // If a cut blister foil truncated "Cefpodoxime" leaving only "PROXETIL 200 mg + ...", restore the full generic name
        if (Regex("""\bproxetil\b""", RegexOption.IGNORE_CASE).containsMatchIn(cleaned) &&
            !cleaned.contains("cefpodoxime", ignoreCase = true)
        ) {
            cleaned = cleaned.replace(Regex("""\bproxetil\b""", RegexOption.IGNORE_CASE), "Cefpodoxime Proxetil")
        }

        if (cleaned.length !in 3..130) {
            return targetEntry?.compositionDisplay.orEmpty()
        }
        return cleaned
    }

    private fun extractBrandFromHeaderLine(brandHeaderLine: String, entry: IndianDrugEntry?): String {
        val headerNorm = normalizeForSearch(brandHeaderLine)
        val headerPadded = " $headerNorm "

        // First clean the printed header line directly (strips dosage, preserves authentic brand text like "Pan-40", "Glimestar-M1", "Montek LC")
        val strippedHeader = brandHeaderLine
            .replace(comboDosageRegex, "")
            .replace(dosageRegex, "")
            .replace(trailingFormOrPharmacopoeiaForBrandRegex, "")
            .trim(' ', '-', '–', ':', ',', '.', ';', '+', '/')
            .replace(Regex("\\s+"), " ")

        if (strippedHeader.length in 2..36) {
            return formatBrandTitle(strippedHeader)
        }

        // Fallback to matched catalog brand
        if (entry != null) {
            val matched = entry.normalizedBrands.firstOrNull { (_, normBrand) ->
                headerPadded.contains(" $normBrand ")
            }
            if (matched != null) return formatBrandTitle(matched.first)
        }
        return strippedHeader.takeIf { it.length in 2..36 }.orEmpty()
    }

    private fun findCleanStripMatch(
        med: DraftMedication,
        stripBlocks: List<StripBlock>
    ): StripMatchCandidate? {
        val rxName = med.prescribedName.ifBlank { med.name }.trim()
        val rxNorm = normalizeForSearch(rxName)
        val rxTokens = tokenizeMeaningful(rxName)
        val rxEntry = lookupDrugEntryByText(
            listOfNotNull(rxName, med.name, med.genericComposition.takeIf { it.isNotBlank() }).joinToString(" ")
        )
        val rxSalts = rxEntry?.canonicalSaltSet
            ?: med.genericComposition.takeIf { it.isNotBlank() }?.let { extractSaltsFromComposition(it).toSet() }
            ?: emptySet()
        val rxStrengths = extractStrengthValues("${med.dosage} $rxName")

        // Order blocks preferring strength matches as a tie-breaker (for multi-strength same-salt prescriptions)
        val orderedBlocks = if (rxStrengths.isNotEmpty()) {
            stripBlocks.sortedBy { block ->
                if (checkStrengthConflict(rxStrengths, block.strengths) == null) 0 else 1
            }
        } else {
            stripBlocks
        }

        // Pass 1: Exact or fuzzy brand match against the strip's BRAND HEADER LINE, with compatible salts!
        for (block in orderedBlocks) {
            if (block.brandHeaderNormalized.isBlank()) continue
            if (!matchesBrandName(rxNorm, rxTokens, block.brandHeaderNormalized, block.brandHeaderPadded)) continue

            // Ensure salts do not conflict (e.g. Rx "Glycomet" must NOT match strip "GLYCOMET-GP 1" in Pass 1!)
            val saltsCompatible = rxSalts.isEmpty() || block.canonicalSalts.isEmpty() || block.canonicalSalts == rxSalts
            if (!saltsCompatible) continue

            val comp = resolveBlockComposition(block, stripBlocks, rxEntry)
            val dispensed = block.detectedBrand.ifBlank { rxName }
            return StripMatchCandidate(
                block = block,
                isExactBrandMatch = true,
                dispensedBrand = dispensed,
                composition = comp
            )
        }

        // Pass 2: Same generic salt substitute match (different Indian brand or cut-strip foil with brand cut off)
        if (rxEntry != null) {
            for (block in orderedBlocks) {
                val sameSaltSet = block.canonicalSalts.isNotEmpty() && block.canonicalSalts == rxEntry.canonicalSaltSet
                val matchedOtherBrand = rxEntry.normalizedBrands.firstOrNull { (_, normBrand) ->
                    block.brandHeaderPadded.isNotBlank() && block.brandHeaderPadded.contains(" $normBrand ")
                }
                val blockMatchesAllSalts = rxEntry.canonicalSalts.all { salt ->
                    matchesSaltInPaddedText(salt, block.paddedNormalized)
                }

                val isCompatibleEntry = block.canonicalSalts.isEmpty() || sameSaltSet
                if ((matchedOtherBrand != null && isCompatibleEntry) || (blockMatchesAllSalts && isCompatibleEntry)) {
                    val isExact = !block.isCutStripFoil &&
                        block.brandHeaderNormalized.isNotBlank() &&
                        matchesBrandName(rxNorm, rxTokens, block.brandHeaderNormalized, block.brandHeaderPadded)

                    val dispensed = when {
                        block.isCutStripFoil -> ""
                        block.detectedBrand.isNotBlank() -> block.detectedBrand
                        matchedOtherBrand != null -> formatBrandTitle(matchedOtherBrand.first)
                        else -> ""
                    }
                    val comp = resolveBlockComposition(block, stripBlocks, rxEntry)
                    return StripMatchCandidate(
                        block = block,
                        isExactBrandMatch = isExact,
                        dispensedBrand = dispensed,
                        composition = comp
                    )
                }
            }
        }

        // Pass 3: Non-catalog drug where genericComposition was already known on Rx -> match all salt tokens
        if (rxEntry == null && rxSalts.isNotEmpty()) {
            for (block in orderedBlocks) {
                if (rxSalts.all { matchesSaltInPaddedText(it, block.paddedNormalized) }) {
                    val isExact = !block.isCutStripFoil &&
                        block.brandHeaderNormalized.isNotBlank() &&
                        matchesBrandName(rxNorm, rxTokens, block.brandHeaderNormalized, block.brandHeaderPadded)
                    val comp = resolveBlockComposition(block, stripBlocks, null).ifBlank { med.genericComposition }
                    return StripMatchCandidate(
                        block = block,
                        isExactBrandMatch = isExact,
                        dispensedBrand = if (block.isCutStripFoil) "" else block.detectedBrand.ifBlank { rxName },
                        composition = comp
                    )
                }
            }
        }

        return null
    }

    private fun findFdcMismatchMatch(
        med: DraftMedication,
        stripBlocks: List<StripBlock>,
        cleanMatchedBlockIndices: Set<Int>
    ): StripMatchCandidate? {
        val rxName = med.prescribedName.ifBlank { med.name }.trim()
        val rxEntry = lookupDrugEntryByText(
            listOfNotNull(rxName, med.name, med.genericComposition.takeIf { it.isNotBlank() }).joinToString(" ")
        ) ?: return null
        val rxSalts = rxEntry.canonicalSaltSet

        // Only inspect strip blocks not already cleanly matched to another medication on this Rx
        val candidateBlocks = stripBlocks.filter { it.index !in cleanMatchedBlockIndices }
        for (block in candidateBlocks) {
            val stripSalts = block.canonicalSalts
            if (stripSalts.isEmpty() || stripSalts == rxSalts) continue
            val isSupersetOrSubset = stripSalts.containsAll(rxSalts) || rxSalts.containsAll(stripSalts)
            if (isSupersetOrSubset) {
                val dispensed = block.detectedBrand.ifBlank {
                    block.detectedEntry?.compositionDisplay ?: block.cleanedComposition
                }
                val comp = block.cleanedComposition
                    .ifBlank { block.detectedEntry?.compositionDisplay.orEmpty() }
                val mismatchMsg = buildCompositionMismatchMessage(
                    rxDisplay = rxEntry.compositionDisplay,
                    rxSalts = rxSalts,
                    stripDisplay = block.detectedEntry?.compositionDisplay ?: comp,
                    stripSalts = stripSalts,
                    dispensedBrand = dispensed
                )
                return StripMatchCandidate(
                    block = block,
                    isExactBrandMatch = false,
                    dispensedBrand = dispensed,
                    composition = comp,
                    compositionMismatchMessage = mismatchMsg
                )
            }
        }
        return null
    }

    private fun resolveBlockComposition(
        block: StripBlock,
        allBlocks: List<StripBlock>,
        targetEntry: IndianDrugEntry?
    ): String {
        if (block.cleanedComposition.isNotBlank()) {
            return block.cleanedComposition
        }
        // Only if this matched block had NO composition line (e.g. front-only brand photo),
        // look for a companion back-foil block that matches ALL canonical salts of targetEntry!
        if (targetEntry != null) {
            for (other in allBlocks) {
                if (other.index == block.index) continue
                if (other.cleanedComposition.isNotBlank() &&
                    other.canonicalSalts == targetEntry.canonicalSaltSet
                ) {
                    return other.cleanedComposition
                }
            }
            return targetEntry.compositionDisplay
        }
        return ""
    }

    private fun applyTriangulationMatch(
        med: DraftMedication,
        cleanMatch: StripMatchCandidate?,
        stripBlocks: List<StripBlock>,
        cleanMatchedBlockIndices: Set<Int>,
        primaryStripPhoto: String?
    ): DraftMedication {
        val rxName = med.prescribedName.ifBlank { med.name }.trim()
        val rxStrengths = extractStrengthValues("${med.dosage} $rxName")

        val match = cleanMatch ?: findFdcMismatchMatch(med, stripBlocks, cleanMatchedBlockIndices)
            ?: return med

        val stripStrengths = match.block.strengths
        val strengthMismatchMessage = if (match.compositionMismatchMessage == null) {
            checkStrengthConflict(rxStrengths, stripStrengths)
        } else {
            null
        }
        val mismatchMessage = match.compositionMismatchMessage ?: strengthMismatchMessage

        val finalComposition = match.composition
            .ifBlank { med.genericComposition }

        val updatedDosage = when {
            med.dosage.isNotBlank() -> med.dosage
            stripStrengths.size == 1 -> stripStrengths.first().rawText
            stripStrengths.size in 2..3 -> stripStrengths
                .distinctBy { "${it.amount}_${it.unit}" }
                .joinToString(" + ") { it.rawText }
            else -> extractDosageSummaryFromComposition(finalComposition)
        }

        return when {
            mismatchMessage != null -> med.copy(
                prescribedName = rxName,
                dispensedBrandName = match.dispensedBrand,
                genericComposition = finalComposition,
                verificationStatus = VerificationStatus.MISMATCH_ALERT,
                verificationNote = mismatchMessage,
                safetyWarnings = (med.safetyWarnings + mismatchMessage).distinct(),
                stripImagePath = primaryStripPhoto ?: med.stripImagePath
            )

            match.isExactBrandMatch -> med.copy(
                prescribedName = rxName,
                dispensedBrandName = match.dispensedBrand,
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
                dispensedBrandName = match.dispensedBrand,
                genericComposition = finalComposition,
                dosage = updatedDosage,
                verificationStatus = VerificationStatus.VERIFIED_SUBSTITUTE,
                verificationNote = if (match.block.isCutStripFoil) {
                    "Verified active salt on cut medicine foil ($finalComposition)"
                } else {
                    "Pharmacist brand equivalent (same medicine salt)"
                },
                stripImagePath = primaryStripPhoto ?: med.stripImagePath
            )
        }
    }

    private fun matchesBrandName(
        rxNorm: String,
        rxTokens: List<String>,
        stripHeaderNorm: String,
        stripHeaderPadded: String
    ): Boolean {
        if (rxNorm.isBlank() || stripHeaderNorm.isBlank()) return false

        // 1. Exact phrase match on word boundaries (never arbitrary substring like "razo" in "pantoprazole"!)
        if (rxNorm.length >= 3 && stripHeaderPadded.contains(" $rxNorm ")) {
            // Make sure a plain brand like "Telma" or "Razo" does NOT match a modifier FDC header like "Telma H" or "Razo D"
            // if the header has an extra letter modifier token right after rxNorm
            val afterIdx = stripHeaderPadded.indexOf(" $rxNorm ") + rxNorm.length + 2
            val remainder = stripHeaderPadded.substring(afterIdx).trim()
            val nextToken = remainder.substringBefore(" ")
            val isFdcSuffix = nextToken in setOf("d", "dsr", "h", "am", "a", "gp", "cv", "sp", "p", "m", "m1", "m2", "mr", "lc", "l")
            if (!isFdcSuffix) return true
        }

        // 2. Token-level comparison (handles hyphen/space variants like "CEFPO CV" vs "CEFPOCV", "DEW SOFT" vs "DEWSOFT", and minor OCR typos)
        val stripWords = stripHeaderNorm.split(" ").filter { it.isNotBlank() }
        val stripMeaningful = stripWords.filter { it !in brandStopWords && !it.all { ch -> ch.isDigit() } }
        if (rxTokens.isEmpty() || stripMeaningful.isEmpty()) return false

        // Whole-token compact match for multi-word brand variants (e.g. "cefpo" + "cv" == "cefpocv"), NOT substring!
        val rxCompact = rxTokens.joinToString("")
        if (rxTokens.size >= 2 && rxCompact.length >= 5) {
            if (stripMeaningful.any { it == rxCompact }) return true
        }
        val stripCompact = stripMeaningful.joinToString("")
        if (rxCompact.length >= 4 && rxCompact == stripCompact) return true

        val primaryToken = rxTokens.firstOrNull { it.length >= 4 } ?: return false
        val primaryMatched = stripWords.any { word ->
            word == primaryToken ||
                (primaryToken.length >= 5 && word.length >= 4 && levenshteinSimilarity(primaryToken, word) >= 0.80)
        }
        if (!primaryMatched) return false

        // If Rx has a short modifier token like "cv", "p", "d", "dsr", "sr", "h", "am", "gp", "lc", require it in strip header!
        val rxModifiers = rxTokens.drop(1).filter { it.length in 1..3 && it.all { ch -> ch.isLetterOrDigit() } }
        if (rxModifiers.isNotEmpty()) {
            return rxModifiers.all { mod ->
                stripWords.contains(mod) || stripWords.contains(primaryToken + mod)
            }
        }

        // Conversely, if Rx has NO FDC modifier, do NOT treat an FDC-suffixed strip header (e.g. "TELMA-H", "RAZO-D", "PAN-D") as an exact brand match
        val stripExtraFdcMod = stripWords.any { it in setOf("d", "dsr", "h", "am", "gp", "cv", "sp", "lc") }
        if (stripExtraFdcMod) return false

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
        rxDisplay: String,
        rxSalts: Set<String>,
        stripDisplay: String,
        stripSalts: Set<String>,
        dispensedBrand: String
    ): String {
        val extra = (stripSalts - rxSalts).map { it.replaceFirstChar { c -> c.titlecase(Locale.US) } }
        val missing = (rxSalts - stripSalts).map { it.replaceFirstChar { c -> c.titlecase(Locale.US) } }
        return when {
            extra.isNotEmpty() && missing.isEmpty() ->
                "Composition mismatch: Rx prescribed $rxDisplay only, but strip ($dispensedBrand) also contains ${extra.joinToString(", ")}. Confirm with pharmacist before taking."
            missing.isNotEmpty() && extra.isEmpty() ->
                "Composition mismatch: Rx prescribed $rxDisplay, but strip ($dispensedBrand) is missing ${missing.joinToString(", ")}. Confirm with pharmacist before taking."
            else ->
                "Composition mismatch: Rx prescribed $rxDisplay, but strip ($dispensedBrand) contains $stripDisplay. Confirm with pharmacist before taking."
        }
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

        // 2. Capture standard strengths & % concentrations (e.g. "0.025% w/w", "500 mg", "40 mg", "60000 IU")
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
        val padded = " $norm "

        // 1. Check explicit printed salt matches FIRST, preferring entries that match the MOST salts
        var bestSaltEntry: IndianDrugEntry? = null
        var bestSaltCount = 0
        for (entry in indianDrugCatalog) {
            if (entry.canonicalSalts.all { matchesSaltInPaddedText(it, padded) }) {
                if (entry.canonicalSalts.size > bestSaltCount) {
                    bestSaltCount = entry.canonicalSalts.size
                    bestSaltEntry = entry
                }
            }
        }
        if (bestSaltEntry != null && bestSaltCount >= 2) {
            return bestSaltEntry
        }

        // 2. Check brand matches (prefer more salts first, then longer brand name so "glycomet gp 1" beats "glycomet" and "telma h" beats "telma")
        var bestBrandEntry: IndianDrugEntry? = null
        var bestBrandSaltCount = 0
        var bestBrandLen = 0
        for (entry in indianDrugCatalog) {
            for ((_, normBrand) in entry.normalizedBrands) {
                if (padded.contains(" $normBrand ")) {
                    val isBetter = entry.canonicalSalts.size > bestBrandSaltCount ||
                        (entry.canonicalSalts.size == bestBrandSaltCount && normBrand.length > bestBrandLen)
                    if (isBetter) {
                        bestBrandSaltCount = entry.canonicalSalts.size
                        bestBrandLen = normBrand.length
                        bestBrandEntry = entry
                    }
                }
            }
        }
        return bestBrandEntry ?: bestSaltEntry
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
        // Strip concentrations (like "125 mg/5 ml") and dosages BEFORE splitting on "/" so "/5 ml" never becomes a fake salt!
        val withoutDosages = composition
            .lowercase(Locale.US)
            .replace(concentrationSlashRegex, " ")
            .replace(comboDosageRegex, " ")
            .replace(dosageRegex, " ")
            .replace(Regex("""\b(?:w/w|w/v|v/v)\b"""), " ")

        return withoutDosages
            .split(Regex("""[+,/&]|\band\b|\bwith\b""", RegexOption.IGNORE_CASE))
            .map { part ->
                var cleaned = part
                    .replace(saltNoiseWordsRegex, " ")
                    .replace(Regex("""[^a-z0-9\s]"""), " ")
                    .replace(Regex("""\b\d+\b"""), " ")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                // Strip trailing "calcium" ONLY when preceded by a drug name (e.g. "atorvastatin calcium" -> "atorvastatin"), NOT standalone "calcium"!
                val trailingCalcium = trailingCalciumSaltRegex.matchEntire(cleaned)
                if (trailingCalcium != null) {
                    cleaned = trailingCalcium.groupValues[1].trim()
                }
                cleaned
            }
            .filter { it.length >= 3 }
            .map { raw ->
                saltAliases[raw]
                    ?: saltAliases.entries.firstOrNull { (k, _) ->
                        " $raw ".contains(" $k ")
                    }?.value
                    ?: raw
            }
            .filter { it.length >= 3 }
            .distinct()
    }

    private fun matchesSaltInPaddedText(canonicalSalt: String, paddedNormalizedText: String): Boolean {
        if (paddedNormalizedText.contains(" $canonicalSalt ")) return true
        val aliases = aliasesByCanonicalSalt[canonicalSalt]
        if (aliases != null) {
            for (alias in aliases) {
                if (paddedNormalizedText.contains(" $alias ")) return true
            }
        }
        return false
    }

    private fun normalizeForSearch(text: String): String {
        return text.lowercase(Locale.US)
            .replace("…", " ")
            // Replace all dots EXCEPT decimal points strictly between digits (preserves 0.5, 12.5, 0.025; strips ...Clindamycin)
            .replace(Regex("""(?<!\d)\.|\.(?!\d)"""), " ")
            .replace(Regex("""[^a-z0-9.%]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun normalizeTokenKey(text: String): String {
        return text.lowercase(Locale.US).replace(Regex("""[^a-z0-9]"""), "")
    }

    private val brandStopWords = setOf(
        "tab", "tablet", "tablets", "cap", "capsule", "capsules", "syp", "syrup",
        "cream", "lotion", "soap", "oint", "ointment", "gel", "drops", "eye", "ear", "nasal",
        "inhaler", "face", "wash", "mg", "mcg", "ml", "iu", "ip", "usp", "bp"
    )

    private fun tokenizeMeaningful(text: String): List<String> {
        return normalizeForSearch(text)
            .split(" ")
            .filter { it.isNotBlank() && it !in brandStopWords && !it.all { ch -> ch.isDigit() } }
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
                        seg.equals("dds", ignoreCase = true) -> "DDS"
                        else -> seg.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
                    }
                }
            }
    }

    // -------------------------------------------------------------------------
    // OCR Lookalike Normalization (Slots & Numeric Strengths)
    // -------------------------------------------------------------------------

    private fun normalizeOcrLookalikes(line: String): String {
        // 1. Fix OCR lookalikes inside X-Y-Z / X-Y-Z-W dose slots: l-0-l -> 1-0-1, O-0-1 -> 0-0-1, 1-O-1 -> 1-0-1
        var result = ocrSlotFixRegex.replace(line) { m ->
            fun fixSlot(s: String): String = s
                .replace('l', '1')
                .replace('I', '1')
                .replace('|', '1')
                .replace('O', '0')
                .replace('o', '0')

            val s1 = fixSlot(m.groupValues[1])
            val sep1 = m.groupValues[2]
            val s2 = fixSlot(m.groupValues[3])
            val sep2 = m.groupValues[4]
            val s3 = fixSlot(m.groupValues[5])
            val sep3 = m.groupValues[6]
            val s4 = m.groupValues[7]
            if (s4.isNotBlank()) {
                "$s1$sep1$s2$sep2$s3$sep3${fixSlot(s4)}"
            } else {
                "$s1$sep1$s2$sep2$s3"
            }
        }

        // 2. Fix OCR lookalikes inside numeric strengths right before dosage units: 5OO mg -> 500 mg, 4O mg -> 40 mg, O.5 mg -> 0.5 mg
        result = ocrDosageNumberFixRegex.replace(result) { m ->
            val token = m.groupValues[1]
            // Require at least one real digit so English words are never rewritten
            if (token.any { it.isDigit() }) {
                token
                    .replace('O', '0')
                    .replace('o', '0')
                    .replace('I', '1')
                    .replace('l', '1')
            } else {
                token
            }
        }
        return result
    }

    // -------------------------------------------------------------------------
    // Prescription Line & Header Parsing
    // -------------------------------------------------------------------------

    private fun extractDoctorName(lines: List<String>): String {
        val headerLines = lines.take(10)
        // Pass 1: Prefer an actual prescribing doctor line, skipping clinic/hospital letterheads like "Dr. Mohan's Diabetes Specialities Centre"
        for (line in headerLines) {
            val lower = line.lowercase(Locale.US)
            val isClinicHeader = possessiveDoctorRegex.containsMatchIn(line) ||
                clinicLineIndicators.any { lower.contains(it) }
            if (isClinicHeader) continue

            val m = doctorRegex.find(line)
            if (m != null) {
                return cleanDoctorNameMatch(m.groupValues[1])
            }
        }
        // Pass 2: Fallback if only a letterhead with "Dr." exists
        for (line in headerLines) {
            val m = doctorRegex.find(line)
            if (m != null) {
                return cleanDoctorNameMatch(m.groupValues[1])
            }
        }
        return ""
    }

    private fun cleanDoctorNameMatch(raw: String): String {
        return raw
            .substringBefore(",")
            .substringBefore("MBBS")
            .substringBefore("MD")
            .substringBefore("MS")
            .substringBefore("DO")
            .substringBefore("DM")
            .substringBefore("DNB")
            .substringBefore("BDS")
            .trim()
    }

    private fun extractClinicName(lines: List<String>, doctorName: String): String {
        val clinicKeywords = listOf("clinic", "hospital", "medical", "care", "health", "center", "centre", "diagnostics", "specialities", "institute")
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
        for (rawLine in lines) {
            if (isHeaderOrNoiseLine(rawLine)) continue
            val line = normalizeOcrLookalikes(rawLine)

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

    private fun parseBlock(block: String, timeSlots: TimeSlotPreferences): List<DraftMedication> {
        val lower = block.lowercase(Locale.US)
        val form = detectForm(lower)

        // Check for single-line split body-area topical prescriptions, e.g.:
        // "1. E/A Tretin 0.025% Cream — Apply on Back daily night, Face alternate days night x 30 days"
        if (form == MedicationForm.TOPICAL || form == MedicationForm.LOTION || form == MedicationForm.SOAP) {
            val splitBlocks = trySplitMultiBodyAreaBlock(block)
            if (splitBlocks != null) {
                return splitBlocks.mapNotNull { parseSingleBlock(it, timeSlots) }
            }
        }

        return listOfNotNull(parseSingleBlock(block, timeSlots))
    }

    private fun trySplitMultiBodyAreaBlock(block: String): List<String>? {
        val separatorMatch = Regex("""\s*[—–]\s*|\s+-\s+|\bapply\s+""", RegexOption.IGNORE_CASE).find(block)
            ?: return null
        val prefixPart = block.substring(0, separatorMatch.range.first).trim()
        val tailPart = block.substring(separatorMatch.range.last + 1).trim()
        if (!tailPart.contains(",") && !tailPart.contains(";")) return null

        val durationMatch = durationDaysRegex.find(tailPart)
        val sharedDuration = durationMatch?.value?.trim().orEmpty()
        val tailWithoutDuration = if (durationMatch != null) {
            tailPart.removeRange(durationMatch.range).trim()
        } else {
            tailPart
        }

        val subClauses = tailWithoutDuration.split(Regex("""[,;]"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (subClauses.size < 2) return null

        val areaRegex = Regex("""\b(face|back|scalp|chest|neck|affected\s*area|both\s*eyes|left\s*eye|right\s*eye)\b""", RegexOption.IGNORE_CASE)
        val allHaveDistinctAreas = subClauses.all { areaRegex.containsMatchIn(it) } &&
            subClauses.mapNotNull { areaRegex.find(it)?.value?.lowercase(Locale.US) }.distinct().size == subClauses.size
        if (!allHaveDistinctAreas) return null

        return subClauses.map { clause ->
            buildString {
                append(prefixPart)
                append(" — ")
                append(clause)
                if (sharedDuration.isNotBlank()) {
                    append(" ")
                    append(sharedDuration)
                }
            }
        }
    }

    private fun parseSingleBlock(block: String, timeSlots: TimeSlotPreferences): DraftMedication? {
        val lower = block.lowercase(Locale.US)
        val headPart = block.substringBefore(" | ")

        // 1. Detect form & body area / route (E/A, L/A, Face, Back, Scalp, etc.)
        val form = detectForm(lower)
        val bodyAreaOrRoute = extractBodyAreaOrRoute(lower)

        // 2. Detect dosage strength (combo multi-strength FDC first, then single explicit unit, then bare Indian tablet/capsule strength)
        val comboMatch = comboDosageRegex.find(headPart)?.groupValues?.get(1)?.trim()
            ?.replace(Regex("""\s*\+\s*"""), " + ")
            ?.replace(Regex("""\s+"""), " ")
        val dosageMatches = dosageRegex.findAll(headPart).map { it.groupValues[1].trim() }.toList()
        var bareStrengthToken: String? = null
        val primaryDosage = when {
            !comboMatch.isNullOrBlank() -> comboMatch
            dosageMatches.isNotEmpty() -> dosageMatches.first()
            form == MedicationForm.TABLET || form == MedicationForm.CAPSULE -> {
                val bareMatch = bareIndianStrengthRegex.find(headPart)
                val num = bareMatch?.groupValues?.get(1)?.toDoubleOrNull()
                val precedingWord = if (bareMatch != null) {
                    headPart.substring(0, bareMatch.range.first).trim().substringAfterLast(" ")
                } else {
                    ""
                }
                // Allow 1..4 mg bare strengths (e.g. Amaryl 2, Emeset 4, Myoril 4) only after a full brand word (>= 3 letters, no hyphen suffix like Glycomet-GP 1)
                val validBare = bareMatch != null && num != null && (
                    num in 5.0..2000.0 ||
                        (num in 1.0..4.9 && precedingWord.length >= 3 && !precedingWord.contains("-"))
                    )
                if (validBare) {
                    bareStrengthToken = bareMatch!!.groupValues[1]
                    "${bareMatch.groupValues[1]} mg"
                } else {
                    ""
                }
            }
            else -> ""
        }

        // 3. Detect meal timing (including B/F, A/F, E/S)
        val mealTiming = extractMealTiming(lower)

        // 4. Detect circled/parenthesized/hashed total quantity
        val totalQuantity = extractTotalQuantity(block)

        // 5. Detect duration
        val rawDurationDays = extractDurationDays(block)

        // 6. Detect interval days (alternate days, every N days, weekly) + high-dose weekly safety guard
        val parsedIntervalDays = extractIntervalDays(lower)
        val highDoseWeekly = isHighDoseWeeklyDrug(block, dosage = primaryDosage)
        val explicitDaily = Regex("""\b(daily|every\s*day|1-0-0|0-0-1|1-0-1|1-1-1)\b""").containsMatchIn(lower)
        val rawIntervalDays = if (highDoseWeekly && parsedIntervalDays == 1 && !explicitDaily) 7 else parsedIntervalDays
        val weeklyGuardWarning = if (highDoseWeekly && rawIntervalDays == 7 && parsedIntervalDays == 1) {
            "High-dose weekly medication — defaulted to once weekly (confirm exact schedule with doctor; never take daily)."
        } else {
            null
        }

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

        val combinedWarnings = (mathResult.safetyWarnings + listOfNotNull(weeklyGuardWarning)).distinct()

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
            safetyWarnings = combinedWarnings,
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
        Regex("""\b(cap(?:sule)?s?|rotacap)\b|(?:^|\s|\d[.)]\s*)c[.,]\s+""").containsMatchIn(lower) -> MedicationForm.CAPSULE
        Regex("""(?:^|\s|\d[.)]\s*)t[.,]?\s+|\b(tab(?:let)?s?)\b""").containsMatchIn(lower) -> MedicationForm.TABLET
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
        val match = durationDaysRegex.find(block)
        if (match != null) {
            val numberStr = match.groupValues[1].ifBlank { match.groupValues[3] }
            val unitStr = match.groupValues[2].ifBlank { match.groupValues[4] }.lowercase(Locale.US)
            val count = numberStr.toIntOrNull()
            if (count != null && count > 0) {
                return when {
                    unitStr.startsWith("w") -> (count * 7).coerceAtMost(365)
                    unitStr.startsWith("m") -> (count * 30).coerceAtMost(365)
                    else -> count.coerceAtMost(365)
                }
            }
        }
        // Fallback: Commonwealth clinical fraction durations (10/7 = 10 days, 2/52 = 14 days, 3/12 = 90 days)
        // Skip date strings like 14/12/2026 (already excluded by negative lookahead/lookbehind on '/')
        val frac = fractionDurationRegex.find(block) ?: return null
        val n = frac.groupValues[1].toIntOrNull() ?: return null
        val denom = frac.groupValues[2].toIntOrNull() ?: return null
        if (n <= 0) return null
        return when (denom) {
            7 -> n.coerceAtMost(365)
            52 -> (n * 7).coerceAtMost(365)
            12 -> (n * 30).coerceAtMost(365)
            else -> null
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

        // Indian multiplicative shorthand (1x1, 1x2, 1x3, 1x4)
        val multMatch = multiplicativeDoseRegex.find(lower)
        if (multMatch != null) {
            val timesPerDay = multMatch.groupValues[1].toIntOrNull() ?: 1
            return when (timesPerDay) {
                1 -> ScheduleResult(listOf(slots.morning()), "Once daily (1x1)")
                2 -> ScheduleResult(listOf(slots.morning(), slots.evening()), "Twice daily (1x2)")
                3 -> ScheduleResult(listOf(slots.morning(), slots.afternoon(), slots.evening()), "3 times daily (1x3)")
                else -> ScheduleResult(listOf(slots.morning(), slots.afternoon(), slots.evening(), slots.bedtime()), "4 times daily (1x4)")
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

        // Strip trailing dosage (combo or single or bare Indian strength token)
        if (primaryDosage.isNotBlank()) {
            val idx = working.indexOf(primaryDosage, ignoreCase = true)
            if (idx > 1) {
                working = working.substring(0, idx)
            } else {
                val firstDosageIdx = comboDosageRegex.find(working)?.range?.first
                    ?: dosageRegex.find(working)?.range?.first
                if (firstDosageIdx != null && firstDosageIdx > 1) {
                    working = working.substring(0, firstDosageIdx)
                } else if (!bareStrengthToken.isNullOrBlank()) {
                    val bareIdx = Regex("""\b${Regex.escape(bareStrengthToken)}\b""").find(working)?.range?.first
                    if (bareIdx != null && bareIdx > 1) {
                        working = working.substring(0, bareIdx)
                    }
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
            explicitClockRegex,
            Regex("""\s*[—–]\s*"""),
            Regex(
                """\b(od|o\.d\.?|qd|bd|b\.d\.?|bid|b\.i\.d\.?|tds|t\.d\.s\.?|tid|t\.i\.d\.?|qid|hs|qhs|prn|sos|e\s*/\s*a|l\s*/\s*a|b\s*/\s*f|a\s*/\s*f|e\s*/\s*s|before\s*food|after\s*food|with\s*food|empty\s*stomach|once\s*daily|twice\s*daily|daily|night|morning|evening|apply\b|take\s+\d|sig:|at\s+\d|on\s+(?:face|back|scalp|chest|neck|affected|both\s*eyes|left\s*eye|right\s*eye))\b""",
                RegexOption.IGNORE_CASE
            )
        )
        for (regex in cutPatterns) {
            val m = regex.find(working)
            if (m != null && m.range.first > 1) {
                working = working.substring(0, m.range.first)
            }
        }

        return working
            .trim(' ', '-', '–', '—', ':', ',', '.', ';', '(', ')', '+')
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
