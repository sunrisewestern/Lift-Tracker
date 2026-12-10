package com.lifttracker.app

import com.lifttracker.app.domain.HeartRateMerge
import com.lifttracker.app.domain.HeartRateSamplePoint
import com.lifttracker.app.domain.HeartRateSampleSource
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.export.WorkoutExporter
import com.lifttracker.app.polar.StrapReading
import com.lifttracker.app.storage.SQLiteWorkoutStorage
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import com.lifttracker.app.wear.WearIncomingMessage
import com.lifttracker.shared.WearHeartRateSample
import com.lifttracker.shared.WearProtocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Heart rate from a Polar H10 chest strap next to the watch's: merging, storing and live display. */
class ChestStrapHeartRateTest {
    private val baseMs = 1_800_000_000_000L
    private fun watch(sec: Long, bpm: Int) = HeartRateSamplePoint(baseMs + sec * 1000L, bpm.toDouble())
    private fun strap(sec: Long, bpm: Int) =
        HeartRateSamplePoint(baseMs + sec * 1000L, bpm.toDouble(), HeartRateSampleSource.POLAR_H10)

    // ---- merging ---- //

    @Test
    fun watchOnlySamplesComeBackUnchanged() {
        // Out of order on purpose: watch batches can arrive late, and nothing is reordered without a strap.
        val samples = listOf(watch(10, 120), watch(5, 110), watch(20, 130))
        assertEquals(samples, HeartRateMerge.merge(samples))
    }

    @Test
    fun strapWinsWhereItRecordsAndTheWatchFillsItsGaps() {
        val strapSamples = (0L..10L).map { strap(it, 140 + it.toInt()) } + strap(40, 150)
        val watchSamples = listOf(
            watch(2, 100), // strap recording: dropped
            watch(15, 101), // 5 s after the strap's last reading: still covered
            watch(16, 102), // strap dropped out: kept
            watch(30, 103), // kept
            watch(36, 104), // 4 s before the strap is back: covered
        )
        val merged = HeartRateMerge.merge(strapSamples + watchSamples)
        assertEquals(strapSamples.size + 2, merged.size)
        assertEquals(listOf(102.0, 103.0), merged.filter { it.source == HeartRateSampleSource.WATCH }.map { it.heartRate })
        assertEquals("merged samples are in time order", merged.sortedBy { it.heartRateTimestampMs }, merged)
    }

    @Test
    fun watchSamplesTheStrapReplacesAreKeptAside() {
        val samples = listOf(strap(0, 140), strap(1, 141), watch(2, 100), watch(30, 103))
        assertEquals(listOf(watch(2, 100)), HeartRateMerge.replacedWatchSamples(samples))
        assertTrue(HeartRateMerge.replacedWatchSamples(listOf(watch(2, 100))).isEmpty())
    }

    // ---- comparing strap and watch ---- //

    @Test
    fun comparisonPairsWatchReadingsWithTheNearestStrapReading() {
        val strapSamples = (0L..60L).map { strap(it, 150) }
        // The watch reads 10 low twice, then 4 high once; a fourth reading has no strap near it.
        val compared = session(strapSamples + watch(200, 90)).copy(
            endTimeEpochSeconds = baseMs / 1000L + 600,
            watchComparisonSamples = listOf(watch(10, 140), watch(20, 140), watch(30, 154))
        )
        val comparison = HeartRateMerge.compare(compared)!!
        assertEquals(3, comparison.pairedSamples)
        assertEquals(150, comparison.strapAverageBpm)
        assertEquals(145, comparison.watchAverageBpm)
        assertEquals(154, comparison.watchPeakBpm)
        assertEquals(-5, comparison.meanDifferenceBpm)
        assertEquals(8, comparison.meanAbsoluteDifferenceBpm)
        assertEquals("every watch reading is drawn, not only the paired ones", 4, comparison.watchPoints.size)
        assertEquals(61, comparison.strapPoints.size)
    }

    @Test
    fun nothingToCompareWithoutBothDevicesAtOnce() {
        assertNull(HeartRateMerge.compare(session(listOf(watch(0, 100), watch(5, 101)))))
        assertNull(HeartRateMerge.compare(session(listOf(strap(0, 140)))))
        assertNull("the watch only filled a gap", HeartRateMerge.compare(session(listOf(strap(0, 140), watch(60, 120)))))
    }

    @Test
    fun sourceIsNamedOnlyWhenTheStrapRecorded() {
        assertNull(HeartRateMerge.describeSource(listOf(watch(0, 100))))
        assertNull(HeartRateMerge.describeSource(emptyList()))
        assertEquals("Polar H10 chest strap", HeartRateMerge.describeSource(listOf(strap(0, 100), strap(1, 101))))
        assertEquals(
            "Polar H10 chest strap, watch where the strap dropped out",
            HeartRateMerge.describeSource(listOf(strap(0, 100), watch(30, 101)))
        )
    }

    // ---- storage and export ---- //

    private fun session(samples: List<HeartRateSamplePoint>) = WorkoutSession(
        id = "wk_strap",
        title = "Strap Day",
        startTimeEpochSeconds = baseMs / 1000L,
        endTimeEpochSeconds = baseMs / 1000L + 600,
        exercises = emptyList(),
        averageHeartRateBpm = 120,
        heartRateSamples = samples
    )

    @Test
    fun sourceSurvivesSavingAndOldSamplesReadAsWatch() {
        val saved = session(listOf(strap(0, 140), watch(30, 120))).copy(watchComparisonSamples = listOf(watch(1, 131)))
        val json = SQLiteWorkoutStorage.workoutSessionToJson(saved)
        val points = json.getJSONArray("heartRateSamples")
        assertEquals("polar_h10", points.getJSONArray(0).getString(2))
        assertEquals("watch samples keep the old two-element form", 2, points.getJSONArray(1).length())

        val restored = SQLiteWorkoutStorage.deserializeWorkoutSession(SQLiteWorkoutStorage.serializeWorkoutSession(saved))!!
        assertEquals(saved.heartRateSamples, restored.heartRateSamples)
        assertEquals(saved.watchComparisonSamples, restored.watchComparisonSamples)

        // A workout saved before sources were recorded.
        val old = SQLiteWorkoutStorage.workoutSessionToJson(session(emptyList()))
        old.put("heartRateSamples", JSONArray().put(JSONArray().put(baseMs).put(118.0)))
        val oldRestored = SQLiteWorkoutStorage.workoutSessionFromJson(old, "wk_old", baseMs / 1000L)!!
        assertEquals(HeartRateSampleSource.WATCH, oldRestored.heartRateSamples.single().source)
    }

    @Test
    fun jsonExportNamesEachSamplesSource() {
        val json = JSONObject(WorkoutExporter.exportJson(listOf(session(listOf(strap(0, 140), watch(30, 120)))), emptyList()))
        val samples = json.getJSONArray("workouts").getJSONObject(0).getJSONArray("heartRateSamples")
        assertEquals("polar_h10", samples.getJSONObject(0).getString("source"))
        assertEquals("watch", samples.getJSONObject(1).getString("source"))
    }

    // ---- running workout ---- //

    private fun watchMessage(vararg samples: WearHeartRateSample) =
        WearIncomingMessage(WearProtocol.MSG_HEART_RATE, WearHeartRateSample.listToJson(samples.toList()), "node1")

    @Test
    fun strapIsShownLiveAndSavedInsteadOfTheWatch() {
        val vm = LiftTrackerViewModel()
        vm.startRoutineAsWorkout(vm.routines.first())
        val now = System.currentTimeMillis()
        vm.onStrapReading(StrapReading(now - 3000, 140))
        vm.onStrapReading(StrapReading(now - 2000, 142))
        vm.onStrapReading(StrapReading(now - 1000, 144))
        assertEquals(144, vm.liveHeartRateBpm)
        assertTrue(vm.liveHeartRateFromStrap)

        vm.handleWatchMessage(watchMessage(WearHeartRateSample(now - 2500, 100), WearHeartRateSample(now - 1500, 101)))
        assertEquals("the strap stays the live reading while it streams", 144, vm.liveHeartRateBpm)
        assertTrue(vm.liveHeartRateFromStrap)

        vm.finishActiveWorkout()
        val saved = vm.workoutHistory.first()
        assertEquals(3, saved.heartRateSamples.size)
        assertTrue(saved.heartRateSamples.all { it.source == HeartRateSampleSource.POLAR_H10 })
        assertEquals(142, saved.averageHeartRateBpm)
        assertEquals("the watch's readings are kept to compare", listOf(100.0, 101.0), saved.watchComparisonSamples.map { it.heartRate })
        assertEquals(2, HeartRateMerge.compare(saved)!!.pairedSamples)
    }

    @Test
    fun watchTakesOverWhenTheStrapGoesQuiet() {
        val vm = LiftTrackerViewModel()
        vm.startRoutineAsWorkout(vm.routines.first())
        val now = System.currentTimeMillis()
        vm.onStrapReading(StrapReading(now - 20_000, 150))
        vm.handleWatchMessage(watchMessage(WearHeartRateSample(now - 21_000, 99), WearHeartRateSample(now - 1000, 110)))
        assertEquals(110, vm.liveHeartRateBpm)
        assertFalse(vm.liveHeartRateFromStrap)

        vm.finishActiveWorkout()
        val samples = vm.workoutHistory.first().heartRateSamples
        // The watch sample 1 s from the strap's is dropped; the one 19 s later fills the gap.
        assertEquals(listOf(150.0, 110.0), samples.map { it.heartRate })
        assertEquals(listOf(HeartRateSampleSource.POLAR_H10, HeartRateSampleSource.WATCH), samples.map { it.source })
    }

    @Test
    fun strapReadingsOutsideAWorkoutAreShownButNotKept() {
        val vm = LiftTrackerViewModel()
        val historySize = vm.workoutHistory.size
        vm.onStrapReading(StrapReading(System.currentTimeMillis(), 70))
        assertEquals(70, vm.liveHeartRateBpm)
        vm.startRoutineAsWorkout(vm.routines.first())
        vm.finishActiveWorkout()
        assertEquals(historySize + 1, vm.workoutHistory.size)
        assertTrue(vm.workoutHistory.first().heartRateSamples.isEmpty())
    }
}
