package com.lifttracker.app

import com.lifttracker.app.domain.HeartRateSamplePoint
import com.lifttracker.app.domain.SessionAnalyzer
import com.lifttracker.app.domain.SetStartSource
import com.lifttracker.app.domain.WorkoutEvent
import com.lifttracker.app.domain.WorkoutEventType
import com.lifttracker.app.domain.WorkoutExerciseEntry
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.domain.WorkoutSetEntry
import com.lifttracker.app.storage.SQLiteWorkoutStorage
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutEventsTest {
    private val startSec = 1_800_000_000L
    private val startMs = startSec * 1000L
    private fun at(sec: Long) = startMs + sec * 1000L

    private fun runningWorkout(): LiftTrackerViewModel = LiftTrackerViewModel().apply {
        startRoutineAsWorkout(routines.first())
    }

    // ---- recording ---- //

    @Test
    fun ticksUnticksAndSkipsAreRecordedAndSaved() {
        val vm = runningWorkout()
        vm.toggleSetCompleted(0, 0)
        vm.skipRestTimer()
        vm.toggleSetCompleted(0, 1)
        vm.toggleSetCompleted(0, 1)
        assertEquals(
            listOf(
                WorkoutEventType.SET_COMPLETED,
                WorkoutEventType.REST_SKIPPED,
                WorkoutEventType.SET_COMPLETED,
                WorkoutEventType.SET_UNCOMPLETED
            ),
            vm.activeWorkoutEvents.map { it.type }
        )
        val entry = vm.activeExercises[0]
        assertEquals(entry.id, vm.activeWorkoutEvents[0].exerciseEntryId)
        assertEquals(entry.sets[0].id, vm.activeWorkoutEvents[0].setId)

        vm.finishActiveWorkout()
        val saved = vm.workoutHistory.first()
        assertEquals(4, saved.events.size)
        assertTrue(vm.activeWorkoutEvents.isEmpty())

        val restored = SQLiteWorkoutStorage.deserializeWorkoutSession(SQLiteWorkoutStorage.serializeWorkoutSession(saved))!!
        assertEquals(saved.events, restored.events)
    }

    @Test
    fun skipWithNoRestRunningIsNotRecorded() {
        val vm = runningWorkout()
        vm.skipRestTimer()
        assertTrue(vm.activeWorkoutEvents.isEmpty())
    }

    // ---- mis-presses ---- //

    @Test
    fun reTickAfterAMistakenUntickKeepsTheRealTime() {
        val vm = runningWorkout()
        vm.toggleSetCompleted(0, 0)
        val original = vm.activeExercises[0].sets[0].completedAtEpochMs
        vm.skipRestTimer()
        Thread.sleep(15)
        vm.toggleSetCompleted(0, 0) // mis-press: untick
        assertEquals(0L, vm.activeExercises[0].sets[0].completedAtEpochMs)
        vm.toggleSetCompleted(0, 0) // put it back
        assertEquals(original, vm.activeExercises[0].sets[0].completedAtEpochMs)
        // Its rest was already taken: putting the tick back doesn't start another one.
        assertEquals(0, vm.restTimerRemainingSeconds)
    }

    @Test
    fun reTickingGivesBackTheRestTheMisPressStopped() {
        val vm = runningWorkout()
        vm.toggleSetCompleted(0, 0)
        val rest = vm.restTimerRemainingSeconds
        assertTrue(rest > 0)
        vm.toggleSetCompleted(0, 0) // mis-press: untick stops the rest
        assertEquals(0, vm.restTimerRemainingSeconds)
        vm.toggleSetCompleted(0, 0) // put it back: the rest carries on
        assertTrue(vm.restTimerRemainingSeconds in (rest - 1)..rest)
    }

    @Test
    fun removingASetForgetsItsUntick() {
        val vm = runningWorkout()
        vm.toggleSetCompleted(0, 1)
        vm.toggleSetCompleted(0, 1)
        vm.removeSetFromActiveExercise(0, 1)
        vm.finishActiveWorkout()
        // The event stays in the log, but a deleted set's untick isn't counted.
        assertEquals(0, SessionAnalyzer.analyze(vm.workoutHistory.first()).undoneTicks)
    }

    @Test
    fun untickingTheSetThatStartedTheRestStopsIt() {
        val vm = runningWorkout()
        vm.toggleSetCompleted(0, 0) // mis-press on a set not done yet
        assertTrue(vm.restTimerRemainingSeconds > 0)
        vm.toggleSetCompleted(0, 0)
        assertEquals(0, vm.restTimerRemainingSeconds)
        assertTrue(!vm.activeExercises[0].sets[0].completed)
    }

    // ---- matching heart rate to sets ---- //

    private fun bench(vararg doneAtSec: Long) = WorkoutExerciseEntry(
        id = "e_bench", exerciseId = "bench", exerciseTitle = "Bench",
        sets = doneAtSec.mapIndexed { i, sec ->
            WorkoutSetEntry(id = "b${i + 1}", setNumber = i + 1, weightKg = 100.0, reps = 5, completed = true, completedAtEpochMs = at(sec))
        }
    )

    @Test
    fun setStartsComeFromSkipsOrHeartRateNotTheRestTimer() {
        // Set 1 done at 60 s; rest timer runs out at 150 s but the next set starts later;
        // set 2 done at 190 s; rest skipped at 290 s; set 3 done at 320 s.
        val events = listOf(
            WorkoutEvent(WorkoutEventType.SET_COMPLETED, at(60), "e_bench", "b1"),
            WorkoutEvent(WorkoutEventType.REST_ENDED, at(150)),
            WorkoutEvent(WorkoutEventType.SET_COMPLETED, at(190), "e_bench", "b2"),
            WorkoutEvent(WorkoutEventType.REST_SKIPPED, at(290)),
            WorkoutEvent(WorkoutEventType.SET_COMPLETED, at(320), "e_bench", "b3")
        )
        // 100 bpm at rest; climbs to 140 for set 1, 150 for set 2 (from 150 s), 165 for set 3.
        val hr = (0L..400L step 5).map { sec ->
            val bpm = when (sec) {
                in 30..80 -> 140.0
                in 150..210 -> 150.0
                in 290..340 -> 165.0
                else -> 100.0
            }
            HeartRateSamplePoint(at(sec), bpm)
        }
        val session = WorkoutSession(
            id = "wk", title = "Push", startTimeEpochSeconds = startSec, endTimeEpochSeconds = startSec + 400,
            exercises = listOf(bench(60, 190, 320)), heartRateSamples = hr, events = events
        )
        val analysis = SessionAnalyzer.analyze(session)
        val sets = analysis.exercises[0].sets
        assertEquals(listOf("b1", "b2", "b3"), sets.map { it.setId })

        // Set 1: heart rate was last at its low at 25 s.
        assertEquals(at(25), sets[0].startedAtEpochMs)
        assertEquals(SetStartSource.HEART_RATE, sets[0].startSource)
        assertEquals(35L, sets[0].workSeconds)
        assertEquals(140, sets[0].peakBpm)

        // Set 2: from heart rate (last low at 145 s), not the rest timer's end at 150 s.
        assertEquals(at(145), sets[1].startedAtEpochMs)
        assertEquals(SetStartSource.HEART_RATE, sets[1].startSource)
        assertEquals(45L, sets[1].workSeconds)
        assertEquals(150, sets[1].averageBpm) // samples after the low point at 145 s
        assertEquals(85L, sets[1].restBeforeSeconds) // 60 s → 145 s

        // Set 3: the skip says when it started.
        assertEquals(at(290), sets[2].startedAtEpochMs)
        assertEquals(SetStartSource.SKIPPED_REST, sets[2].startSource)
        assertEquals(30L, sets[2].workSeconds)
        assertEquals(165, sets[2].peakBpm)
        assertEquals(100L, sets[2].restBeforeSeconds) // 190 s → 290 s

        assertEquals(37, analysis.averageWorkSeconds) // (35 + 45 + 30) / 3
        assertEquals(93, analysis.averageRestSeconds) // (85 + 100) / 2, rounded
        assertEquals(0, analysis.undoneTicks)
    }

    @Test
    fun withoutHeartRateOnlyASkipMarksAStart() {
        val events = listOf(WorkoutEvent(WorkoutEventType.REST_ENDED, at(100)), WorkoutEvent(WorkoutEventType.REST_SKIPPED, at(250)))
        val session = WorkoutSession(
            id = "wk", title = "Push", startTimeEpochSeconds = startSec, endTimeEpochSeconds = startSec + 400,
            exercises = listOf(bench(60, 190, 300)), events = events
        )
        val sets = SessionAnalyzer.analyze(session).exercises[0].sets
        assertNull(sets[1].startedAtEpochMs) // the rest timer's end is not a start
        assertEquals(50L, sets[2].workSeconds)
    }

    @Test
    fun fallingHeartRateIsNotASetStart() {
        // Heart rate falls from 120 to 100 six seconds before the tick, then the watch drops out:
        // the 120 reading before the low point is not a climb.
        val hr = (0L..186L step 3).map { sec -> HeartRateSamplePoint(at(sec), if (sec in 180..184) 120.0 else 100.0) }
        val session = WorkoutSession(
            id = "wk", title = "Push", startTimeEpochSeconds = startSec, endTimeEpochSeconds = startSec + 300,
            exercises = listOf(bench(60, 192)), heartRateSamples = hr
        )
        assertNull(SessionAnalyzer.analyze(session).exercises[0].sets[1].startedAtEpochMs)
    }

    @Test
    fun aFirstSetBeforeTheSavedStartStillGetsItsHeartRate() {
        // A pause moved the saved start to 100 s, after the first set (done at 60 s).
        val hr = (0L..300L step 5).map { sec -> HeartRateSamplePoint(at(sec), if (sec in 30..70) 150.0 else 100.0) }
        val session = WorkoutSession(
            id = "wk", title = "Push", startTimeEpochSeconds = startSec + 100, endTimeEpochSeconds = startSec + 300,
            exercises = listOf(bench(60)), heartRateSamples = hr
        )
        val set = SessionAnalyzer.analyze(session).exercises[0].sets[0]
        assertEquals(at(25), set.startedAtEpochMs)
        assertEquals(150, set.peakBpm)
    }

    @Test
    fun aRestEventRightBeforeTheTickIsNotTheSetStart() {
        // Rest skipped 2 s before ticking: the set can't have taken 2 s, so its start stays unknown.
        val session = WorkoutSession(
            id = "wk", title = "Push", startTimeEpochSeconds = startSec, endTimeEpochSeconds = startSec + 400,
            exercises = listOf(bench(60, 190)),
            events = listOf(WorkoutEvent(WorkoutEventType.REST_SKIPPED, at(188)), WorkoutEvent(WorkoutEventType.SET_UNCOMPLETED, at(100), "e_bench", "b1"))
        )
        val analysis = SessionAnalyzer.analyze(session)
        assertNull(analysis.exercises[0].sets[1].startedAtEpochMs)
        assertNull(analysis.exercises[0].sets[1].restBeforeSeconds)
        assertEquals(1, analysis.undoneTicks)
    }
}
