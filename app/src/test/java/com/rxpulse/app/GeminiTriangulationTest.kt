package com.rxpulse.app

import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.TimeSlotPreferences
import com.rxpulse.app.model.VerificationStatus
import com.rxpulse.app.scanner.GeminiVisionExtractor
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiTriangulationTest {

    private val extractor = GeminiVisionExtractor()
    private val slots = TimeSlotPreferences(
        morningHour = 8, morningMinute = 0,
        afternoonHour = 13, afternoonMinute = 0,
        eveningHour = 19, eveningMinute = 0,
        bedtimeHour = 22, bedtimeMinute = 0
    )

    private fun wrapInGeminiEnvelope(innerJsonText: String): String {
        val envelope = buildJsonObject {
            put(
                "candidates",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "content",
                                buildJsonObject {
                                    put(
                                        "parts",
                                        buildJsonArray {
                                            add(buildJsonObject { put("text", innerJsonText) })
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            )
        }
        return envelope.toString()
    }

    @Test
    fun parsesRichTriangulatedResponseWithVerificationStatusesAlternateDaysAndSafetyAlerts() {
        val innerJson = """
            ```json
            {
              "doctorName": "Dr. Kavitha Reddy",
              "clinicName": "Skin & General Care Clinic",
              "clinicalContext": "Acute URTI & Acne Vulgaris",
              "prescribedDate": "15 Dec 2026",
              "rawText": "T. CEFPO CV 325 (6) 1-0-1\nT. PANTRAT 40 (5) 1-0-0\nT. ACENEXT-P (10) 1-0-1\nCap. ZITBLOW 20mg x 2 months (30) alt days\nDEW SOFT Lotion E/A Face M",
              "safetyAlerts": [
                "Verify Acenext-P strip strength with pharmacist before taking."
              ],
              "medications": [
                {
                  "name": "Cefpo CV 325",
                  "prescribedName": "T. CEFPO CV 325",
                  "dispensedBrandName": "Cefpo CV 325",
                  "genericComposition": "Cefpodoxime Proxetil 200 mg + Potassium Clavulanate 125 mg",
                  "dosage": "325 mg",
                  "form": "TABLET",
                  "frequencyLabel": "Twice daily (1-0-1)",
                  "times24h": ["08:00", "19:00"],
                  "intervalDays": 1,
                  "mealTiming": "AFTER_FOOD",
                  "bodyAreaOrRoute": "Oral",
                  "totalQuantity": 6,
                  "durationDays": null,
                  "instructions": "Complete full antibiotic course",
                  "isAsNeeded": false,
                  "verificationStatus": "VERIFIED_EXACT",
                  "verificationNote": "Exact brand & 325 mg combined strength confirmed on strip",
                  "safetyWarnings": []
                },
                {
                  "name": "Pan-40",
                  "prescribedName": "T. PANTRAT 40",
                  "dispensedBrandName": "Pan-40",
                  "genericComposition": "Pantoprazole Sodium 40 mg",
                  "dosage": "40 mg",
                  "form": "TABLET",
                  "frequencyLabel": "Once daily (1-0-0)",
                  "times24h": ["08:00"],
                  "intervalDays": 1,
                  "mealTiming": "EMPTY_STOMACH",
                  "bodyAreaOrRoute": "Oral",
                  "totalQuantity": 5,
                  "durationDays": 5,
                  "instructions": "Take 30 min before breakfast",
                  "isAsNeeded": false,
                  "verificationStatus": "VERIFIED_SUBSTITUTE",
                  "verificationNote": "Pharmacist dispensed Pan-40 — identical Pantoprazole 40 mg salt",
                  "safetyWarnings": []
                },
                {
                  "name": "Acenext-P",
                  "prescribedName": "T. ACENEXT-P",
                  "dispensedBrandName": "Zerodol-SP",
                  "genericComposition": "Aceclofenac 100 mg + Paracetamol 325 mg + Serratiopeptidase 15 mg",
                  "dosage": "100/325/15 mg",
                  "form": "TABLET",
                  "frequencyLabel": "Twice daily (1-0-1)",
                  "times24h": ["08:00", "19:00"],
                  "intervalDays": 1,
                  "mealTiming": "AFTER_FOOD",
                  "bodyAreaOrRoute": "Oral",
                  "totalQuantity": 10,
                  "durationDays": 5,
                  "instructions": "After meals",
                  "isAsNeeded": false,
                  "verificationStatus": "MISMATCH_ALERT",
                  "verificationNote": "Dispensed strip adds Serratiopeptidase not written on prescription",
                  "safetyWarnings": [
                    "Extra ingredient Serratiopeptidase detected on strip — confirm with pharmacist"
                  ]
                },
                {
                  "name": "Zitblow 20mg",
                  "prescribedName": "Cap. ZITBLOW 20mg",
                  "dispensedBrandName": "Zitblow 20",
                  "genericComposition": "Isotretinoin 20 mg",
                  "dosage": "20 mg",
                  "form": "CAPSULE",
                  "frequencyLabel": "Once at night • Alternate days",
                  "times24h": ["22:00"],
                  "intervalDays": 2,
                  "mealTiming": "AFTER_FOOD",
                  "bodyAreaOrRoute": "Oral",
                  "totalQuantity": 30,
                  "durationDays": 60,
                  "instructions": "Take after dinner every alternate night",
                  "isAsNeeded": false,
                  "verificationStatus": "VERIFIED_EXACT",
                  "verificationNote": "Exact Isotretinoin 20 mg strip verified",
                  "safetyWarnings": []
                },
                {
                  "name": "Dew Soft Lotion",
                  "prescribedName": "DEW SOFT Lotion",
                  "dispensedBrandName": "Dew Soft",
                  "genericComposition": "Aloe Vera + Glycerin Moisturizing Emollient",
                  "dosage": "Apply thin layer",
                  "form": "LOTION",
                  "frequencyLabel": "Once daily (Morning)",
                  "times24h": ["08:00"],
                  "intervalDays": 1,
                  "mealTiming": "ANYTIME",
                  "bodyAreaOrRoute": "External application • Face",
                  "totalQuantity": null,
                  "durationDays": 30,
                  "instructions": "Apply gently after washing face",
                  "isAsNeeded": false,
                  "verificationStatus": "VERIFIED_EXACT",
                  "verificationNote": "Exact lotion bottle verified",
                  "safetyWarnings": []
                }
              ]
            }
            ```
        """.trimIndent()

        val draft = extractor.parseGeminiResponse(
            rawApiResponse = wrapInGeminiEnvelope(innerJson),
            modelName = "gemini-2.5-flash",
            timeSlots = slots,
            savedImagePath = "/files/rx_1.jpg",
            savedFrontPaths = listOf("/files/strip_front_1.jpg"),
            savedBackPaths = listOf("/files/strip_back_1.jpg"),
            hasStripPhotos = true
        )

        assertEquals("Dr. Kavitha Reddy", draft.doctorName)
        assertEquals("Skin & General Care Clinic", draft.clinicName)
        assertEquals("Acute URTI & Acne Vulgaris", draft.clinicalContext)
        assertEquals("Gemini AI Triangulation (gemini-2.5-flash)", draft.engineUsed)
        assertEquals(listOf("/files/strip_front_1.jpg"), draft.stripFrontPaths)
        assertEquals(listOf("/files/strip_back_1.jpg"), draft.stripBackPaths)
        assertEquals(5, draft.medications.size)
        assertEquals(1, draft.mismatchCount)
        assertTrue(draft.safetyAlerts.any { it.contains("Acenext-P", ignoreCase = true) })

        // 1. VERIFIED_EXACT + deterministic quantity-to-duration fallback (6 / 2 = 3 days)
        val cefpo = draft.medications[0]
        assertEquals(VerificationStatus.VERIFIED_EXACT, cefpo.verificationStatus)
        assertEquals("Cefpodoxime Proxetil 200 mg + Potassium Clavulanate 125 mg", cefpo.genericComposition)
        assertEquals(6, cefpo.totalQuantity)
        assertEquals(3, cefpo.durationDays)
        assertEquals("/files/strip_front_1.jpg", cefpo.stripImagePath)

        // 2. VERIFIED_SUBSTITUTE
        val pan = draft.medications[1]
        assertEquals(VerificationStatus.VERIFIED_SUBSTITUTE, pan.verificationStatus)
        assertEquals("T. PANTRAT 40", pan.prescribedName)
        assertEquals("Pan-40", pan.dispensedBrandName)
        assertEquals("Pantoprazole Sodium 40 mg", pan.genericComposition)
        assertEquals(MealTiming.EMPTY_STOMACH, pan.mealTiming)

        // 3. MISMATCH_ALERT
        val acenext = draft.medications[2]
        assertEquals(VerificationStatus.MISMATCH_ALERT, acenext.verificationStatus)
        assertEquals("Zerodol-SP", acenext.dispensedBrandName)
        assertEquals(1, acenext.safetyWarnings.size)
        assertTrue(acenext.safetyWarnings.first().contains("Serratiopeptidase", ignoreCase = true))

        // 4. Alternate days (intervalDays = 2)
        val zitblow = draft.medications[3]
        assertEquals(MedicationForm.CAPSULE, zitblow.form)
        assertEquals(2, zitblow.intervalDays)
        assertEquals(30, zitblow.totalQuantity)
        assertEquals(60, zitblow.durationDays)
        assertEquals(listOf(ReminderTime(22, 0)), zitblow.times)

        // 5. Topical lotion with bodyAreaOrRoute
        val dewSoft = draft.medications[4]
        assertEquals(MedicationForm.LOTION, dewSoft.form)
        assertEquals("External application • Face", dewSoft.bodyAreaOrRoute)
        assertEquals("Aloe Vera + Glycerin Moisturizing Emollient", dewSoft.genericComposition)
    }

    @Test
    fun defaultsToNeedsStripPhotoWhenNoStripPhotosWereProvided() {
        val innerJson = """
            {
              "doctorName": "Dr. Arun Mehta",
              "clinicName": "City Clinic",
              "clinicalContext": "Gastritis",
              "prescribedDate": "15 Dec 2026",
              "rawText": "T. PANTRAT 40 (5) 1-0-0",
              "medications": [
                {
                  "name": "Pantrat 40",
                  "dosage": "40 mg",
                  "form": "TABLET",
                  "frequencyLabel": "Once daily (1-0-0)",
                  "times24h": ["08:00"],
                  "mealTiming": "EMPTY_STOMACH",
                  "totalQuantity": 5,
                  "durationDays": 5,
                  "isAsNeeded": false
                }
              ]
            }
        """.trimIndent()

        val draft = extractor.parseGeminiResponse(
            rawApiResponse = wrapInGeminiEnvelope(innerJson),
            modelName = "gemini-2.5-flash",
            timeSlots = slots,
            savedImagePath = "/files/rx_only.jpg",
            hasStripPhotos = false
        )

        assertEquals("Gemini AI Vision (gemini-2.5-flash)", draft.engineUsed)
        assertEquals(1, draft.medications.size)
        assertEquals(VerificationStatus.NEEDS_STRIP_PHOTO, draft.medications.first().verificationStatus)
        assertNull(draft.medications.first().stripImagePath)
        assertEquals(1, draft.unverifiedCount)
    }

    @Test
    fun enforcesLooseUnboxedCapsuleRefusalWeeklyGuardAndNtiSubstituteWarning() {
        val innerJson = """
            {
              "doctorName": "Dr. Test",
              "clinicName": "Clinic",
              "clinicalContext": "Hypothyroidism & Vitamin D deficiency",
              "prescribedDate": "15 Dec 2026",
              "rawText": "Loose capsule + Uprise-D3 60K + Thyronorm 50 mcg",
              "safetyAlerts": [],
              "medications": [
                {
                  "name": "Unidentified Loose Capsule",
                  "prescribedName": "Unknown",
                  "dispensedBrandName": "",
                  "genericComposition": "",
                  "dosage": "",
                  "form": "CAPSULE",
                  "frequencyLabel": "Once daily",
                  "times24h": ["08:00"],
                  "verificationStatus": "VERIFIED_EXACT",
                  "verificationNote": "Loose capsule without strip or blister foil",
                  "safetyWarnings": []
                },
                {
                  "name": "Uprise-D3 60K",
                  "prescribedName": "Cap. Uprise-D3 60K",
                  "dispensedBrandName": "Uprise-D3 60K",
                  "genericComposition": "Cholecalciferol 60000 IU",
                  "dosage": "60000 IU",
                  "form": "CAPSULE",
                  "frequencyLabel": "Once",
                  "times24h": ["08:00"],
                  "verificationStatus": "VERIFIED_EXACT",
                  "verificationNote": "Verified",
                  "safetyWarnings": []
                },
                {
                  "name": "Thyronorm 50",
                  "prescribedName": "Thyronorm 50 mcg",
                  "dispensedBrandName": "Eltroxin 50 mcg",
                  "genericComposition": "Levothyroxine Sodium 50 mcg",
                  "dosage": "50 mcg",
                  "form": "TABLET",
                  "frequencyLabel": "Once daily",
                  "times24h": ["08:00"],
                  "verificationStatus": "VERIFIED_SUBSTITUTE",
                  "verificationNote": "Same salt",
                  "safetyWarnings": []
                }
              ]
            }
        """.trimIndent()

        val draft = extractor.parseGeminiResponse(
            rawApiResponse = wrapInGeminiEnvelope(innerJson),
            modelName = "gemini-4-hydrogen",
            timeSlots = slots,
            savedImagePath = "/files/rx.jpg",
            savedFrontPaths = listOf("/files/strip.jpg"),
            hasStripPhotos = true
        )

        val loose = draft.medications[0]
        assertEquals(VerificationStatus.NEEDS_STRIP_PHOTO, loose.verificationStatus)
        assertTrue(loose.times.isEmpty())

        val vitD = draft.medications[1]
        assertEquals(7, vitD.intervalDays)
        assertTrue(vitD.safetyWarnings.any { it.contains("weekly", ignoreCase = true) })

        val thyro = draft.medications[2]
        assertEquals(VerificationStatus.VERIFIED_SUBSTITUTE, thyro.verificationStatus)
        assertTrue(thyro.safetyWarnings.any { it.contains("brand", ignoreCase = true) })
    }
}
