package com.lifttracker.app

import com.lifttracker.app.domain.HeartRateSamplePoint
import com.lifttracker.app.domain.SetType
import com.lifttracker.app.domain.WorkoutEvent
import com.lifttracker.app.domain.WorkoutEventType
import com.lifttracker.app.domain.WorkoutExerciseEntry
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.domain.WorkoutSetEntry
import com.lifttracker.app.storage.DraftUndoneTick
import com.lifttracker.app.storage.WorkoutDraft
import com.lifttracker.app.storage.WorkoutDraftCodec
import com.lifttracker.app.storage.WorkoutDraftStore
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor

class WorkoutDraftTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val nowMs = 1_800_000_000_000L

    /** Writes and deletes on the calling thread, so the file can be checked right away. */
    private val directExecutor = Executor { it.run() }

    private fun store(file: File = File(tempFolder.root, WorkoutDraftStore.FILE_NAME)) = WorkoutDraftStore(file, directExecutor)

    private fun runningWorkout(): LiftTrackerViewModel = LiftTrackerViewModel().apply {
        startRoutineAsWorkout(routines.first())
    }

    private fun sampleDraft(): WorkoutDraft = WorkoutDraft(
        session = WorkoutSession(
            id = "active_workout_draft",
            title = "Test Push",
            startTimeEpochSeconds = nowMs / 1000L - 600L,
            endTimeEpochSeconds = nowMs / 1000L,
            notes = "Seeded draft",
            exercises = listOf(
                WorkoutExerciseEntry(
                    id = "we_1",
                    exerciseId = "ex_bench_press",
                    exerciseTitle = "Barbell Bench Press",
                    restTimerSeconds = 120,
                    sets = listOf(
                        WorkoutSetEntry("s_1", 1, SetType.WARMUP, "60kg × 10", 60.0, 10, null, true, completedAtEpochMs = nowMs - 300_000L),
                        WorkoutSetEntry("s_2", 2, SetType.NORMAL, "100kg × 6", 100.0, 6, 8.5, false)
                    )
                )
            ),
            heartRateSamples = listOf(HeartRateSamplePoint(nowMs - 200_000L, 121.0), HeartRateSamplePoint(nowMs - 100_000L, 134.0)),
            routineId = "rt_push",
            events = listOf(WorkoutEvent(WorkoutEventType.SET_COMPLETED, nowMs - 300_000L, "we_1", "s_1"))
        ),
        savedAtEpochMs = nowMs,
        startedAtEpochMs = nowMs - 600_000L,
        elapsedSeconds = 600L,
        paused = false,
        restRemainingSeconds = 45,
        restEndsAtEpochMs = nowMs + 45_000L,
        restTargetSeconds = 120,
        restStartedBySetId = "s_1",
        undoneTicks = listOf(DraftUndoneTick("s_2", nowMs - 50_000L, nowMs - 40_000L, nowMs + 10_000L)),
        exerciseIndex = 0,
        setIndex = 1
    )

    // ---- round trip ---- //

    @Test
    fun draftSurvivesEncodeAndDecode() {
        val draft = sampleDraft()
        assertEquals(draft, WorkoutDraftCodec.decode(WorkoutDraftCodec.encode(draft)))
    }

    @Test
    fun storeSavesLoadsAndClears() {
        val draftStore = store()
        assertNull(draftStore.load())
        draftStore.save(sampleDraft())
        assertEquals(sampleDraft(), draftStore.load())
        draftStore.clear()
        assertNull(draftStore.load())
    }

    @Test
    fun unreadableDraftIsIgnored() {
        val file = File(tempFolder.root, WorkoutDraftStore.FILE_NAME).apply { writeText("{not json") }
        assertNull(store(file).load())
        file.writeText("""{"version":99,"workout":{}}""")
        assertNull(store(file).load())
    }

    // ---- restore ---- //

    @Test
    fun capturedWorkoutComesBackInAFreshViewModel() {
        val vm = runningWorkout()
        vm.toggleSetCompleted(0, 0)
        vm.toggleSetCompleted(0, 1)
        vm.toggleSetCompleted(0, 1) // untick: kept as an undone tick
        vm.toggleSetCompleted(0, 1)
        vm.workoutElapsedSeconds = 300L
        val restLeft = vm.restTimerRemainingSeconds
        assertTrue(restLeft > 30)

        val draft = vm.captureWorkoutDraft(nowMs)!!
        val restored = LiftTrackerViewModel()
        restored.restoreWorkoutDraft(WorkoutDraftCodec.decode(WorkoutDraftCodec.encode(draft))!!, nowMs + 30_000L)

        assertTrue(restored.isWorkoutActive)
        assertTrue(restored.isWorkoutLayerOpen)
        assertEquals(vm.activeWorkoutTitle, restored.activeWorkoutTitle)
        assertEquals(vm.activeRoutineId, restored.activeRoutineId)
        assertEquals(vm.activeExercises.toList(), restored.activeExercises.toList())
        assertEquals(vm.activeWorkoutEvents, restored.activeWorkoutEvents)
        // Time away counts toward the workout, and the rest kept running on the wall clock.
        assertEquals(330L, restored.workoutElapsedSeconds)
        assertEquals(restLeft - 30, restored.restTimerRemainingSeconds)
        assertEquals(vm.restTimerTargetSeconds, restored.restTimerTargetSeconds)

        // The restored workout finishes with its events, like one that was never interrupted.
        restored.finishActiveWorkout()
        assertEquals(vm.activeWorkoutEvents, restored.workoutHistory.first().events)
        assertEquals(vm.activeRoutineId, restored.workoutHistory.first().routineId)
    }

    @Test
    fun restThatRanOutWhileAwayIsLoggedAsEnded() {
        val vm = runningWorkout()
        vm.toggleSetCompleted(0, 0)
        val draft = vm.captureWorkoutDraft(nowMs)!!
        assertTrue(draft.restEndsAtEpochMs > nowMs)

        val restored = LiftTrackerViewModel()
        restored.restoreWorkoutDraft(draft, draft.restEndsAtEpochMs + 60_000L)

        assertEquals(0, restored.restTimerRemainingSeconds)
        val last = restored.activeWorkoutEvents.last()
        assertEquals(WorkoutEventType.REST_ENDED, last.type)
        assertEquals(draft.restEndsAtEpochMs, last.atEpochMs)
    }

    @Test
    fun pausedWorkoutKeepsItsTimeAndRest() {
        val vm = runningWorkout()
        vm.toggleSetCompleted(0, 0)
        vm.workoutElapsedSeconds = 120L
        vm.toggleWorkoutPaused()
        val restLeft = vm.restTimerRemainingSeconds
        val draft = vm.captureWorkoutDraft(nowMs)!!

        val restored = LiftTrackerViewModel()
        restored.restoreWorkoutDraft(draft, nowMs + 600_000L)

        assertTrue(restored.isTimerPaused)
        assertEquals(120L, restored.workoutElapsedSeconds)
        assertEquals(restLeft, restored.restTimerRemainingSeconds)
    }

    @Test
    fun minimizedWorkoutComesBackMinimized() {
        val vm = runningWorkout()
        vm.minimizeWorkoutLayer()
        val restored = LiftTrackerViewModel()
        restored.restoreWorkoutDraft(WorkoutDraftCodec.decode(WorkoutDraftCodec.encode(vm.captureWorkoutDraft(nowMs)!!))!!, nowMs)
        assertTrue(restored.isWorkoutActive)
        assertFalse(restored.isWorkoutLayerOpen)
    }

    @Test
    fun clockSetBackDoesNotStretchTheRestOrShortenTheWorkout() {
        val draft = sampleDraft()
        val restored = LiftTrackerViewModel()
        // Restored "an hour before" it was saved.
        restored.restoreWorkoutDraft(draft, nowMs - 3_600_000L)
        assertEquals(draft.restRemainingSeconds, restored.restTimerRemainingSeconds)
        assertEquals(draft.elapsedSeconds, restored.workoutElapsedSeconds)
    }

    @Test
    fun draftWithoutASaveTimeIsIgnored() {
        val text = WorkoutDraftCodec.encode(sampleDraft().copy(savedAtEpochMs = 0L))
        assertNull(WorkoutDraftCodec.decode(text))
    }

    @Test
    fun attachingAStoreWithADraftRestoresTheWorkout() {
        val draftStore = store()
        draftStore.save(sampleDraft())
        val vm = LiftTrackerViewModel()
        vm.attachWorkoutDraftStore(draftStore)
        assertTrue(vm.isWorkoutActive)
        assertEquals("Test Push", vm.activeWorkoutTitle)
        assertEquals("rt_push", vm.activeRoutineId)
        assertEquals(listOf("s_1", "s_2"), vm.activeExercises.single().sets.map { it.id })
    }

    @Test
    fun noDraftIsSavedWithoutARunningWorkout() {
        val vm = LiftTrackerViewModel()
        assertNull(vm.captureWorkoutDraft(nowMs))
        val draftStore = store()
        vm.attachWorkoutDraftStore(draftStore)
        assertFalse(vm.isWorkoutActive)
        vm.saveWorkoutDraftNow()
        assertNull(draftStore.load())
    }

    // ---- clear ---- //

    @Test
    fun finishingClearsTheDraft() {
        val draftStore = store()
        val vm = LiftTrackerViewModel().apply { attachWorkoutDraftStore(draftStore) }
        vm.startRoutineAsWorkout(vm.routines.first())
        vm.toggleSetCompleted(0, 0)
        vm.saveWorkoutDraftNow()
        assertNotNull(draftStore.load())
        vm.finishActiveWorkout()
        assertNull(draftStore.load())
    }

    @Test
    fun discardingClearsTheDraft() {
        val draftStore = store()
        val vm = LiftTrackerViewModel().apply { attachWorkoutDraftStore(draftStore) }
        vm.startRoutineAsWorkout(vm.routines.first())
        vm.saveWorkoutDraftNow()
        assertNotNull(draftStore.load())
        vm.discardActiveWorkout()
        assertNull(draftStore.load())
    }

    @Test
    fun resettingTheAppClearsTheDraft() {
        val draftStore = store()
        val vm = LiftTrackerViewModel().apply { attachWorkoutDraftStore(draftStore) }
        vm.startRoutineAsWorkout(vm.routines.first())
        vm.saveWorkoutDraftNow()
        assertNotNull(draftStore.load())
        vm.resetAppDefaults()
        assertNull(draftStore.load())
        assertFalse(vm.isWorkoutActive)
    }
}
