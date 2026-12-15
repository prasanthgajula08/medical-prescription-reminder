package com.rxpulse.app.scanner

import com.rxpulse.app.model.DraftMedication
import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ParsedPrescriptionDraft
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.TimeSlotPreferences
import java.util.Locale

/**
 * Deterministic on-device medical prescription parser.
 * Parses printed and OCR-extracted prescriptions containing:
 * - Form prefixes: Tab., Cap., Syp., Inj., Drops, Inhaler, Oint., Cream, Gel, Susp.
 * - Dosages: 500mg, 650 mg, 5 ml, 20 mcg, 1000 IU, 1%, 2 puffs
 * - Clinical & Indian shorthand: 1-0-1, 1-1-1, 0-0-1, 1-0-0, 0-1-0, 1-1-1-1, 1/2-0-1/2
 * - Latin / English frequencies: OD/QD, BD/BID, TDS/TID, QID, HS/QHS, QAM, Q6H/Q8H/Q12H, PRN/SOS
 * - Meal timing: AC / before food / empty stomach, PC / after food / with meals
 * - Duration: x 5 days, for 7 days, 2 weeks, 1 month, 10d
 */
object PrescriptionParser {

    private val formPrefixRegex = Regex(
        """^(?:rx[:.\s]*)?(?:\d+[.)]\s*|[•\-*]\s*)?(tab(?:let)?s?|cap(?:sule)?s?|syp|syrup|susp(?:ension)?|inj(?:ection)?|drop(?:s)?|eye\s*drops?|ear\s*drops?|nasal\s*drops?|inhaler|rotacap|respules?|oint(?:ment)?|cream|gel|lotion|powder|sachet|patch)\b\.?\s*""",
        RegexOption.IGNORE_CASE
    )

    private val numberedItemRegex = Regex("""^(?:\d+[.)]\s*|[•\-*]\s+)""")

    private val dosageRegex = Regex(
        """\b(\d+(?:\.\d+)?(?:\s*/\s*\d+(?:\.\d+)?)?\s*(?:mg|mcg|ug|µg|g|gm|ml|iu|%|units?|puffs?|drops?|tsp|tbsp|tabs?|caps?))\b""",
        RegexOption.IGNORE_CASE
    )

    // Matches 1-0-1, 1 - 1 - 1, 0-0-1, 1-1-1-1, ½-0-½, 0.5-0-0.5
    private val slotPatternRegex = Regex(
        """\b([0-3½¼¾](?:\.\d+)?)\s*[-–/]\s*([0-3½¼¾](?:\.\d+)?)\s*[-–/]\s*([0-3½¼¾](?:\.\d+)?)(?:\s*[-–/]\s*([0-3½¼¾](?:\.\d+)?))?\b"""
    )

    private val durationDaysRegex = Regex(
        """(?:for|x|×|duration[:\s]*)\s*(\d{1,3})\s*(days?|d|weeks?|wks?|w|months?|mos?)\b|\b(\d{1,3})\s*(days?|weeks?|wks?|months?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val everyHoursRegex = Regex(
        """\b(?:q|every)\s*(\d{1,2})\s*(?:h|hr|hrs|hours?)\b""",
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

    private val skipHeaderKeywords = listOf(
        "patient name", "patient:", "age:", "sex:", "gender:", "weight:", "bp:", "pulse:",
        "temp:", "diagnosis:", "chief complaint", "symptoms:", "allergies:", "follow up",
        "follow-up", "review after", "next visit", "signature", "reg no", "reg. no",
        "license", "phone:", "tel:", "mobile:", "email:", "address:", "hospital", "clinic",
        "medical center", "pharmacy", "date:", "vitals", "spo2", "height:"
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

        // Group continuation lines (e.g., medication name on line 1, "1-0-1 after food x 5 days" on line 2)
        val candidateBlocks = groupMedicationBlocks(cleanedLines)
        val drafts = candidateBlocks.mapNotNull { block ->
            parseBlock(block, timeSlots)
        }

        val warnings = buildList {
            if (drafts.isEmpty()) {
                add("No structured medication lines were auto-detected. You can edit the raw text or add medications manually below.")
            } else if (drafts.any { it.dosage.isBlank() }) {
                add("Some dosage strengths were not printed clearly — please verify before saving reminders.")
            }
        }

        return ParsedPrescriptionDraft(
            doctorName = doctorName,
            clinicName = clinicName,
            prescribedDateText = dateText,
            rawExtractedText = rawText.trim(),
            engineUsed = engineUsed,
            imagePath = imagePath,
            medications = drafts,
            warnings = warnings
        )
    }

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

    private fun isHeaderOrNoiseLine(line: String): Boolean {
        val lower = line.lowercase(Locale.US)
        if (lower == "rx" || lower == "rx:" || lower == "prescription" || lower == "medications" || lower == "medications:") {
            return true
        }
        if (doctorRegex.containsMatchIn(line) && !formPrefixRegex.containsMatchIn(line) && !dosageRegex.containsMatchIn(line)) {
            return true
        }
        return skipHeaderKeywords.any { lower.startsWith(it) || lower.contains("$it ") }
    }

    private fun isScheduleOnlyLine(line: String): Boolean {
        val lower = line.lowercase(Locale.US)
        val hasMedPrefix = formPrefixRegex.containsMatchIn(line)
        if (hasMedPrefix) return false

        val hasScheduleSignal = slotPatternRegex.containsMatchIn(line) ||
            hasFrequencyKeyword(lower) ||
            extractMealTiming(lower) != MealTiming.ANYTIME ||
            durationDaysRegex.containsMatchIn(line) ||
            lower.startsWith("sig:") ||
            lower.startsWith("take ") ||
            lower.startsWith("apply ") ||
            lower.startsWith("inhale ") ||
            lower.startsWith("instill ")

        // If the line starts with a number AND has a dosage like "2. Amoxicillin 500mg", it's a new med, not a continuation
        val looksLikeNewMed = numberedItemRegex.containsMatchIn(line) && dosageRegex.containsMatchIn(line)
        if (looksLikeNewMed) return false

        return hasScheduleSignal && !dosageRegex.containsMatchIn(line)
    }

    private fun looksLikeMedicationLine(line: String): Boolean {
        if (isHeaderOrNoiseLine(line)) return false
        val lower = line.lowercase(Locale.US)
        if (formPrefixRegex.containsMatchIn(line)) return true
        if (dosageRegex.containsMatchIn(line)) return true
        if (slotPatternRegex.containsMatchIn(line) && line.length > 8) return true
        if (numberedItemRegex.containsMatchIn(line) && (hasFrequencyKeyword(lower) || durationDaysRegex.containsMatchIn(line))) {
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

        // 1. Detect form
        val form = detectForm(lower)

        // 2. Detect dosage strength
        val dosageMatches = dosageRegex.findAll(block).map { it.groupValues[1].trim() }.toList()
        val primaryDosage = dosageMatches.firstOrNull().orEmpty()

        // 3. Detect meal timing
        val mealTiming = extractMealTiming(lower)

        // 4. Detect duration
        val durationDays = extractDurationDays(block)

        // 5. Detect schedule times & frequency label
        val schedule = extractSchedule(block, lower, timeSlots)

        // 6. Clean medication name
        val medName = extractMedicationName(block, primaryDosage)
        if (medName.length < 2) return null

        val instructions = buildInstructionsNote(block, mealTiming, schedule.asNeeded)

        return DraftMedication(
            name = medName,
            dosage = primaryDosage,
            form = form,
            times = schedule.times,
            mealTiming = mealTiming,
            frequencyLabel = schedule.frequencyLabel,
            durationDays = durationDays,
            instructions = instructions,
            isAsNeeded = schedule.asNeeded,
            confidenceNote = if (schedule.inferredDefault) "Default morning time applied — tap to adjust" else ""
        )
    }

    private fun detectForm(lower: String): MedicationForm = when {
        Regex("""\b(tab(?:let)?s?)\b""").containsMatchIn(lower) -> MedicationForm.TABLET
        Regex("""\b(cap(?:sule)?s?|rotacap)\b""").containsMatchIn(lower) -> MedicationForm.CAPSULE
        Regex("""\b(syp|syrup|susp(?:ension)?|liquid|elixir|ml|tsp|tbsp)\b""").containsMatchIn(lower) -> MedicationForm.SYRUP
        Regex("""\b(drop(?:s)?|eye\s*drop|ear\s*drop|nasal\s*drop)\b""").containsMatchIn(lower) -> MedicationForm.DROPS
        Regex("""\b(inj(?:ection)?|vial|ampoule|syringe)\b""").containsMatchIn(lower) -> MedicationForm.INJECTION
        Regex("""\b(inhaler|puff(?:s)?|nebuli|respule)\b""").containsMatchIn(lower) -> MedicationForm.INHALER
        Regex("""\b(oint(?:ment)?|cream|gel|lotion|topical|patch)\b""").containsMatchIn(lower) -> MedicationForm.TOPICAL
        else -> MedicationForm.TABLET
    }

    private fun extractMealTiming(lower: String): MealTiming = when {
        Regex("""\b(empty\s*stomach|before\s*breakfast|on\s*waking)\b""").containsMatchIn(lower) -> MealTiming.EMPTY_STOMACH
        Regex("""\b(before\s*(?:food|meal|meals|eating|lunch|dinner)|a\.?c\.?)\b""").containsMatchIn(lower) -> MealTiming.BEFORE_FOOD
        Regex("""\b(after\s*(?:food|meal|meals|eating|breakfast|lunch|dinner)|p\.?c\.?)\b""").containsMatchIn(lower) -> MealTiming.AFTER_FOOD
        Regex("""\b(with\s*(?:food|meal|meals|milk))\b""").containsMatchIn(lower) -> MealTiming.WITH_FOOD
        else -> MealTiming.ANYTIME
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
                if (s3) add(if (s4Raw.isNotBlank()) slots.evening() else slots.evening())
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

            Regex("""\b(hs|h\.s\.?|qhs|q\.h\.s\.?|at\s*bedtime|at\s*night|before\s*sleep|bedtime|nocte)\b""").containsMatchIn(lower) ->
                ScheduleResult(
                    times = listOf(slots.bedtime()),
                    frequencyLabel = "Once at bedtime (HS)"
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
            """\b(od|o\.d\.?|qd|bd|b\.d\.?|bid|b\.i\.d\.?|tds|t\.d\.s\.?|tid|t\.i\.d\.?|qid|q\.i\.d\.?|hs|qhs|prn|sos|once|twice|thrice|daily|bedtime|morning|night|evening|every\s*\d+\s*h(?:ours?|rs?)?)\b"""
        ).containsMatchIn(lower)
    }

    private fun extractMedicationName(block: String, primaryDosage: String): String {
        // Focus on the first segment before " | "
        var working = block.substringBefore(" | ").trim()
        working = formPrefixRegex.replace(working, "").trim()
        working = numberedItemRegex.replace(working, "").trim()

        // Strip trailing dosage, schedule patterns, duration, meal phrases
        if (primaryDosage.isNotBlank()) {
            val idx = working.indexOf(primaryDosage, ignoreCase = true)
            if (idx > 1) {
                working = working.substring(0, idx)
            }
        }

        val cutPatterns = listOf(
            slotPatternRegex,
            durationDaysRegex,
            everyHoursRegex,
            Regex("""\b(od|o\.d\.?|qd|bd|b\.d\.?|bid|b\.i\.d\.?|tds|t\.d\.s\.?|tid|t\.i\.d\.?|qid|hs|qhs|prn|sos|before\s*food|after\s*food|with\s*food|empty\s*stomach|once\s*daily|twice\s*daily|take\s+\d|sig:)\b""", RegexOption.IGNORE_CASE)
        )
        for (regex in cutPatterns) {
            val m = regex.find(working)
            if (m != null && m.range.first > 1) {
                working = working.substring(0, m.range.first)
            }
        }

        return working
            .trim(' ', '-', '–', ':', ',', '.', ';', '(', ')')
            .replace(Regex("\\s+"), " ")
            .split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                if (word.all { it.isUpperCase() } && word.length > 3) {
                    word.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
                } else {
                    word
                }
            }
    }

    private fun buildInstructionsNote(block: String, mealTiming: MealTiming, asNeeded: Boolean): String {
        val parts = mutableListOf<String>()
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
City Care Medical Clinic
Dr. Ananya Sharma, MD
Date: 14 Dec 2026
Patient: Demo User

Rx:
1. Tab. Amoxicillin 500 mg — 1-1-1 After food x 5 days
2. Cap. Pantoprazole 40 mg — 1-0-0 Empty stomach for 14 days
3. Tab. Cetirizine 10 mg — HS (At bedtime) for 7 days
4. Syp. Dextromethorphan 10 ml — BD After food x 5 days
5. Tab. Paracetamol 650 mg — SOS (As needed for fever)
"""
}
