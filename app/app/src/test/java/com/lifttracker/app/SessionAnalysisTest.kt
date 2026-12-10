package com.lifttracker.app

import com.lifttracker.app.domain.BodyProfile
import com.lifttracker.app.domain.HeartRateSamplePoint
import com.lifttracker.app.domain.SessionAnalyzer
import com.lifttracker.app.domain.SetType
import com.lifttracker.app.domain.WorkoutExerciseEntry
import com.lifttracker.app.domain.WorkoutMechanics
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.domain.WorkoutSetEntry
import com.lifttracker.app.storage.SQLiteWorkoutStorage
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionAnalysisTest {
    private val startSec = 1_800_000_000L
    private val startMs = startSec * 1000L

    private fun set(id: String, weight: Double, reps: Int, doneAtSec: Long?, type: SetType = SetType.NORMAL) =
        WorkoutSetEntry(
            id = id, setNumber = 1, setType = type, weightKg = weight, reps = reps,
            completed = doneAtSec != null,
            completedAtEpochMs = doneAtSec?.let { startMs + it * 1000L } ?: 0L
        )

    private fun entry(id: String, vararg sets: WorkoutSetEntry) =
        WorkoutExerciseEntry(id = "e_$id", exerciseId = id, exerciseTitle = id.uppercase(), sets = sets.toList())

    private fun session(
        id: String = "wk",
        exercises: List<WorkoutExerciseEntry>,
        hr: List<Pair<Long, Double>> = emptyList(),
        durationSec: Long = 1200,
        endOffsetSec: Long = 0,
        title: String = "Push",
        routineId: String = ""
    ) = WorkoutSession(
        id = id,
        title = title,
        startTimeEpochSeconds = startSec + endOffsetSec,
        endTimeEpochSeconds = startSec + endOffsetSec + durationSec,
        exercises = exercises,
        heartRateSamples = hr.map { (sec, bpm) -> HeartRateSamplePoint(startMs + (endOffsetSec + sec) * 1000L, bpm) },
        routineId = routineId
    )

    // ---- current exercise for auto-scroll ---- //

    @Test
    fun currentExerciseIsTheOneInProgressThenTheNext() {
        val bench = entry("bench", set("b1", 60.0, 8, 100), set("b2", 60.0, 8, null))
        val row = entry("row", set("r1", 50.0, 10, null))
        assertEquals(0, WorkoutMechanics.currentExerciseIndex(listOf(bench, row)))

        val benchDone = entry("bench", set("b1", 60.0, 8, 100), set("b2", 60.0, 8, 200))
        assertEquals(1, WorkoutMechanics.currentExerciseIndex(listOf(benchDone, row)))

        // A skipped exercise earlier on is picked up once everything after is done.
        val rowDone = entry("row", set("r1", 50.0, 10, 300))
        val skipped = entry("curl", set("c1", 10.0, 12, null))
        assertEquals(0, WorkoutMechanics.currentExerciseIndex(listOf(skipped, benchDone, rowDone)))

        // Nothing logged yet: no scroll.
        assertNull(WorkoutMechanics.currentExerciseIndex(listOf(entry("bench", set("b1", 60.0, 8, null)))))
        // Everything done: the last exercise.
        assertEquals(1, WorkoutMechanics.currentExerciseIndex(listOf(benchDone, rowDone)))
    }

    // ---- analysis numbers ---- //

    @Test
    fun analysisTimesRestsAndHeartRatePerExercise() {
        val bench = entry("bench", set("b1", 100.0, 5, 120), set("b2", 100.0, 5, 240))
        val row = entry("row", set("r1", 80.0, 8, 420), set("r2", 80.0, 8, null))
        // 100 bpm before the first set, 150 around the bench sets, 120 later.
        val hr = (0L..1200L step 10).map { sec ->
            sec to when {
                sec < 100 -> 100.0
                sec <= 250 -> 150.0
                else -> 120.0
            }
        }
        val analysis = SessionAnalyzer.analyze(session(exercises = listOf(bench, row), hr = hr), body = BodyProfile(maxHeartRateBpm = 200))

        assertEquals(3, analysis.completedSets)
        assertEquals(4, analysis.totalSets)
        // Rests: 120 s (bench → bench) and 180 s (bench → row).
        assertEquals(150, analysis.averageRestSeconds)
        val benchStats = analysis.exercises[0]
        assertEquals(240L, benchStats.activeSeconds) // from workout start to its last set
        assertEquals(120, benchStats.averageRestSeconds)
        assertEquals(150, benchStats.peakBpm)
        val rowStats = analysis.exercises[1]
        assertEquals(180L, rowStats.activeSeconds)
        // Two samples at 150 just after the last bench set, then 120.
        assertTrue(rowStats.averageBpm!! in 120..125)

        assertNotNull(analysis.heartRate)
        val heartRate = analysis.heartRate!!
        assertEquals(150, heartRate.maxBpm)
        assertEquals(100, heartRate.minBpm)
        assertEquals(200, heartRate.referenceMaxBpm)
        // 150 / 200 = 75% → zone 3; 120 / 200 = 60% → zone 2; 100 / 200 = 50% → zone 1.
        val zoneSeconds = heartRate.zones.associate { it.zone to it.seconds }
        assertTrue(zoneSeconds.getValue(3) in 140L..170L)
        assertTrue(zoneSeconds.getValue(2) > zoneSeconds.getValue(3))
        assertEquals(0L, zoneSeconds.getValue(5))
        // Recovery: 0 after bench set 1 (still 150 until the next set), 30 after set 2 (150 → 120).
        assertEquals(15, heartRate.averageRecoveryBpm)
    }

    @Test
    fun noHeartRateAndNoSetTimesStillAnalyses() {
        val legacy = entry("squat", WorkoutSetEntry(id = "s", setNumber = 1, weightKg = 100.0, reps = 5, completed = true))
        val analysis = SessionAnalyzer.analyze(session(exercises = listOf(legacy)))
        assertNull(analysis.heartRate)
        assertNull(analysis.averageRestSeconds)
        assertNull(analysis.exercises[0].activeSeconds)
        assertTrue(!analysis.hasSetTimes)
        assertEquals(500.0, analysis.totalVolumeKg, 1e-9)
    }

    @Test
    fun zonesDefaultToTheHighestRecordedHeartRate() {
        val older = session(id = "old", exercises = emptyList(), hr = listOf(0L to 190.0), endOffsetSec = -10_000)
        val current = session(exercises = emptyList(), hr = listOf(0L to 95.0, 60L to 171.0))
        val heartRate = SessionAnalyzer.analyze(current, listOf(older, current)).heartRate!!
        assertEquals(190, heartRate.referenceMaxBpm)
        assertEquals(5, SessionAnalyzer.zoneOf(171.0, 190))
        assertEquals(1, SessionAnalyzer.zoneOf(95.0, 190))
        assertEquals(0, SessionAnalyzer.zoneOf(90.0, 190))
    }

    @Test
    fun comparesWithThePreviousWorkoutOfTheSameRoutine() {
        val bench = entry("bench", set("b1", 100.0, 5, 120))
        val previous = session(id = "prev", exercises = listOf(entry("bench", set("b1", 90.0, 5, 120))), endOffsetSec = -86_400, routineId = "rt_push")
        val otherRoutine = session(id = "other", exercises = emptyList(), endOffsetSec = -3_600, routineId = "rt_pull")
        val current = session(exercises = listOf(bench), routineId = "rt_push")
        val comparison = SessionAnalyzer.analyze(current, listOf(current, otherRoutine, previous)).comparison!!
        assertEquals("prev", comparison.previousSessionId)
        assertEquals(50.0, comparison.volumeChangeKg, 1e-9)
        assertEquals(0, comparison.completedSetsChange)
        assertNull(comparison.averageBpmChange)
    }

    // ---- storage round trip ---- //

    @Test
    fun routineIdAndSetTimesSurviveStorage() {
        val original = session(exercises = listOf(entry("bench", set("b1", 100.0, 5, 120))), routineId = "rt_push")
        val restored = SQLiteWorkoutStorage.deserializeWorkoutSession(SQLiteWorkoutStorage.serializeWorkoutSession(original))!!
        assertEquals("rt_push", restored.routineId)
        assertEquals(startMs + 120_000L, restored.exercises[0].sets[0].completedAtEpochMs)
    }

    // ---- updating a routine from a workout ---- //

    @Test
    fun workoutUpdatesTheRoutineItStartedFrom() {
        val vm = LiftTrackerViewModel()
        val routine = vm.routines.first()
        val routineCount = vm.routines.size
        vm.startRoutineAsWorkout(routine)
        assertEquals(routine.id, vm.activeSourceRoutine?.id)

        vm.addSetToActiveExercise(0)
        vm.toggleSetCompleted(0, 0)
        assertTrue(vm.activeExercises[0].sets[0].completedAtEpochMs > 0L)
        val expectedSets = vm.activeExercises[0].sets.size

        val updated = vm.updateSourceRoutineFromActiveWorkout()!!
        assertEquals(routineCount, vm.routines.size)
        assertEquals(routine.id, updated.id)
        assertEquals(routine.title, updated.title)
        assertEquals(routine.folderName, updated.folderName)
        val savedSets = vm.routines.first { it.id == routine.id }.exercises[0].sets
        assertEquals(expectedSets, savedSets.size)
        assertTrue(savedSets.none { it.completed || it.completedAtEpochMs != 0L })

        vm.finishActiveWorkout()
        val logged = vm.workoutHistory.first()
        assertEquals(routine.id, logged.routineId)
        assertEquals(routine.id, vm.sourceRoutineOf(logged)?.id)
        assertNull(vm.activeRoutineId)

        // An empty workout has no routine to update.
        vm.startEmptyWorkoutSession()
        assertNull(vm.activeSourceRoutine)
        assertNull(vm.updateSourceRoutineFromActiveWorkout())
    }

    @Test
    fun loggedWorkoutUpdatesItsRoutineByIdOrUniqueTitle() {
        val vm = LiftTrackerViewModel()
        val routine = vm.routines.first()
        val legacy = session(
            exercises = listOf(entry("ex_new", set("n1", 20.0, 12, 60), set("n2", 20.0, 12, null))),
            title = routine.title
        )
        assertEquals(routine.id, vm.sourceRoutineOf(legacy)?.id)
        vm.updateSourceRoutineFromSession(legacy)
        val saved = vm.routines.first { it.id == routine.id }
        assertEquals(listOf("ex_new"), saved.exercises.map { it.exerciseId })
        assertEquals(2, saved.exercises[0].sets.size)

        assertNull(vm.sourceRoutineOf(legacy.copy(title = "Something else")))
        assertNull(vm.sourceRoutineOf(legacy.copy(routineId = "rt_deleted")))
    }
}
