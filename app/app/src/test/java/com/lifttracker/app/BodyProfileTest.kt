package com.lifttracker.app

import com.lifttracker.app.domain.BodyMeasurementRecord
import com.lifttracker.app.domain.BodyMetrics
import com.lifttracker.app.domain.BodyProfile
import com.lifttracker.app.domain.BodyProfileCodec
import com.lifttracker.app.domain.BodySex
import com.lifttracker.app.domain.HeartRateSamplePoint
import com.lifttracker.app.domain.MaxHeartRateSource
import com.lifttracker.app.domain.SessionAnalyzer
import com.lifttracker.app.domain.WorkoutExerciseEntry
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.domain.WorkoutSetEntry
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import com.fittribe.musclemap.BodyGender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BodyProfileTest {
    private val full = BodyProfile(
        birthYear = 1990,
        sex = BodySex.FEMALE,
        heightCm = 168.5,
        weightKg = 61.2,
        restingHeartRateBpm = 55,
        maxHeartRateBpm = 188
    )

    // ---- storage ---- //

    @Test
    fun codecRoundTripsAndToleratesMissingOrBadJson() {
        assertEquals(full, BodyProfileCodec.decode(BodyProfileCodec.encode(full)))
        assertEquals(BodyProfile(), BodyProfileCodec.decode(BodyProfileCodec.encode(BodyProfile())))
        assertEquals(BodyProfile(), BodyProfileCodec.decode(null))
        assertEquals(BodyProfile(), BodyProfileCodec.decode("not json"))
        assertEquals(BodyProfile(heightCm = 180.0), BodyProfileCodec.decode("""{"heightCm":180,"sex":"ALIEN"}"""))
    }

    // ---- formulas ---- //

    @Test
    fun ageMaxHeartRateAndBmi() {
        assertEquals(36, full.ageIn(2026))
        // 208 − 0.7 × 36 = 182.8
        assertEquals(183, full.estimatedMaxHeartRate(2026))
        assertNull(BodyProfile().estimatedMaxHeartRate(2026))
        assertEquals(21.55, BodyMetrics.bmi(168.5, 61.2)!!, 0.01)
        assertNull(BodyMetrics.bmi(null, 61.2))
    }

    @Test
    fun heartRateCaloriesNeedAgeAndWeight() {
        // Keytel, male, 30 years, 80 kg, 140 bpm: (−55.0969 + 88.326 + 15.904 + 6.051) / 4.184 ≈ 13.19 kcal/min.
        val male = BodyMetrics.heartRateCalories(140.0, 60.0, 30, 80.0, BodySex.MALE)!!
        assertEquals(791.6, male, 1.0)
        val female = BodyMetrics.heartRateCalories(140.0, 60.0, 30, 80.0, BodySex.FEMALE)!!
        val either = BodyMetrics.heartRateCalories(140.0, 60.0, 30, 80.0, BodySex.UNSPECIFIED)!!
        assertEquals((male + female) / 2.0, either, 1e-9)
        assertNull(BodyMetrics.heartRateCalories(140.0, 60.0, null, 80.0, BodySex.MALE))
        assertNull(BodyMetrics.heartRateCalories(140.0, 60.0, 30, null, BodySex.MALE))
    }

    @Test
    fun zonesUseHeartRateReserveWithRestingRate() {
        // Max 200: 130 bpm is 65% of max (zone 2) but (130 − 60) / 140 = 50% of reserve (zone 1).
        assertEquals(2, SessionAnalyzer.zoneOf(130.0, 200))
        assertEquals(1, SessionAnalyzer.zoneOf(130.0, 200, resting = 60))
        assertEquals(5, SessionAnalyzer.zoneOf(190.0, 200, resting = 60))
    }

    @Test
    fun maxHeartRateComesFromEntryThenAgeThenRecords() {
        val recorded = WorkoutSession(
            id = "r", title = "R", startTimeEpochSeconds = 0, endTimeEpochSeconds = 60, exercises = emptyList(),
            heartRateSamples = listOf(HeartRateSamplePoint(1000L, 171.0), HeartRateSamplePoint(2000L, 999.0))
        )
        assertEquals(188 to MaxHeartRateSource.ENTERED, SessionAnalyzer.referenceMaxOf(full, 2026, listOf(recorded)))
        assertEquals(
            183 to MaxHeartRateSource.AGE_ESTIMATE,
            SessionAnalyzer.referenceMaxOf(full.copy(maxHeartRateBpm = null), 2026, listOf(recorded))
        )
        // An impossible reading (999) is ignored.
        assertEquals(171 to MaxHeartRateSource.HIGHEST_RECORDED, SessionAnalyzer.referenceMaxOf(BodyProfile(), 2026, listOf(recorded)))
    }

    // ---- analysis with body data ---- //

    @Test
    fun analysisAddsCaloriesAndStrengthPerBodyWeight() {
        val start = LocalDate.of(2026, 6, 1).atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
        val session = WorkoutSession(
            id = "wk", title = "Legs", startTimeEpochSeconds = start, endTimeEpochSeconds = start + 1800,
            exercises = listOf(
                WorkoutExerciseEntry(
                    id = "e_squat", exerciseId = "squat", exerciseTitle = "Squat",
                    sets = listOf(WorkoutSetEntry(id = "s", setNumber = 1, weightKg = 90.0, reps = 5, completed = true))
                )
            ),
            heartRateSamples = (0L..1800L step 30).map { HeartRateSamplePoint((start + it) * 1000L, 130.0) }
        )
        val analysis = SessionAnalyzer.analyze(session, body = full)
        val heartRate = analysis.heartRate!!
        assertEquals(MaxHeartRateSource.ENTERED, heartRate.referenceSource)
        assertEquals(55, heartRate.restingBpm)
        assertTrue((heartRate.caloriesKcal ?: 0) > 100)
        // e1RM 90 × (1 + 5/30) = 105 kg, / 61.2 kg ≈ 1.72.
        assertEquals(1.72, analysis.exercises[0].oneRepMaxPerBodyWeight!!, 0.01)

        val bare = SessionAnalyzer.analyze(session)
        assertNull(bare.heartRate!!.caloriesKcal)
        assertNull(bare.exercises[0].oneRepMaxPerBodyWeight)
        assertEquals(MaxHeartRateSource.HIGHEST_RECORDED, bare.heartRate!!.referenceSource)
    }

    // ---- view model: entered values first, Health Connect fills gaps ---- //

    @Test
    fun healthConnectFillsWhatWasNotEntered() {
        val vm = LiftTrackerViewModel()
        vm.bodyMeasurements.clear()
        vm.bodyMeasurements.addAll(
            listOf(
                BodyMeasurementRecord("h", "read_restingHeartRate", 58.0, "bpm", "2026-12-08", 3L, "watch"),
                BodyMeasurementRecord("c", "read_height", 177.0, "cm", "2026-01-01", 2L, "phone"),
                BodyMeasurementRecord("w", "read_weight", 80.5, "kg", "2026-12-07", 1L, "scale")
            )
        )
        vm.updateBodyProfile(BodyProfile(birthYear = 1985, restingHeartRateBpm = 50))
        val effective = vm.effectiveBodyProfile
        assertEquals(177.0, effective.heightCm!!, 1e-9)
        assertEquals(80.5, effective.weightKg!!, 1e-9)
        // Entered resting heart rate wins over Health Connect's.
        assertEquals(50, effective.restingHeartRateBpm)
        assertEquals(1985, effective.birthYear)

        vm.updateBodyProfile(BodyProfile(weightKg = 78.0, sex = BodySex.FEMALE))
        assertEquals(78.0, vm.effectiveBodyWeightKg!!, 1e-9)
        assertEquals(58, vm.effectiveBodyProfile.restingHeartRateBpm)
        assertEquals(BodyGender.Female, vm.bodyGender)
    }
}
