package com.lifttracker.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lifttracker.app.domain.SetType
import com.lifttracker.app.domain.WorkoutEvent
import com.lifttracker.app.domain.WorkoutEventType
import com.lifttracker.app.domain.WorkoutExerciseEntry
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.domain.WorkoutSetEntry
import com.lifttracker.app.storage.WorkoutDraft
import com.lifttracker.app.storage.WorkoutDraftStore
import com.lifttracker.app.ui.LiftTrackerRoot
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executor

/**
 * A seeded draft in a temporary file (not the app's own draft file, settings or workout database)
 * comes back as the running workout, the way it does after Android killed the app.
 */
@RunWith(AndroidJUnit4::class)
class WorkoutDraftRestoreTest {
    @get:Rule
    val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var draftFile: File

    /** Writes on the calling thread, so the file can be checked right away. */
    private val directExecutor = Executor { it.run() }

    @Before
    fun setUp() {
        // A restored workout asks for the notification permission; a system dialog would cover the app.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        draftFile = File(context.cacheDir, "test_workout_draft_${System.nanoTime()}.json")
    }

    @After
    fun tearDown() {
        draftFile.delete()
        File(draftFile.parentFile, "${draftFile.name}.tmp").delete()
    }

    private fun seededDraft(nowMs: Long): WorkoutDraft = WorkoutDraft(
        session = WorkoutSession(
            id = "active_workout_draft",
            title = "Draft Restore Test Workout",
            startTimeEpochSeconds = nowMs / 1000L - 900L,
            endTimeEpochSeconds = nowMs / 1000L,
            exercises = listOf(
                WorkoutExerciseEntry(
                    id = "draft_we_1",
                    exerciseId = "ex_bench_press",
                    exerciseTitle = "Barbell Bench Press",
                    restTimerSeconds = 120,
                    sets = listOf(
                        WorkoutSetEntry("draft_s1", 1, SetType.NORMAL, "100kg × 5", 100.0, 5, null, true, completedAtEpochMs = nowMs - 30_000L),
                        WorkoutSetEntry("draft_s2", 2, SetType.NORMAL, "100kg × 5", 100.0, 5, null, false)
                    )
                ),
                WorkoutExerciseEntry(
                    id = "draft_we_2",
                    exerciseId = "ex_overhead_press",
                    exerciseTitle = "Barbell Seated Overhead Press",
                    sets = listOf(WorkoutSetEntry("draft_s3", 1, SetType.NORMAL, "50kg × 8", 50.0, 8, null, false))
                )
            ),
            events = listOf(WorkoutEvent(WorkoutEventType.SET_COMPLETED, nowMs - 30_000L, "draft_we_1", "draft_s1"))
        ),
        savedAtEpochMs = nowMs,
        startedAtEpochMs = nowMs - 900_000L,
        elapsedSeconds = 900L,
        paused = false,
        restRemainingSeconds = 90,
        restEndsAtEpochMs = nowMs + 90_000L,
        restTargetSeconds = 120,
        restStartedBySetId = "draft_s1"
    )

    @Test
    fun seededDraftBringsTheWorkoutScreenBack() {
        val store = WorkoutDraftStore(draftFile, directExecutor)
        store.save(seededDraft(System.currentTimeMillis()))

        val vm = LiftTrackerViewModel().apply { appContext = context }
        rule.setContent { LiftTrackerRoot(vm) }
        rule.runOnIdle { vm.attachWorkoutDraftStore(store) }
        rule.waitForIdle()

        // The title shows on the Workout tab and on the workout screen over it.
        assertTrue(rule.onAllNodesWithText("Draft Restore Test Workout").fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithTag("workout_exercise_header_draft_we_1").assertIsDisplayed()
        rule.runOnIdle {
            assertTrue(vm.isWorkoutActive)
            assertTrue(vm.isWorkoutLayerOpen)
            assertEquals(listOf("draft_we_1", "draft_we_2"), vm.activeExercises.map { it.id })
            assertTrue(vm.activeExercises[0].sets[0].completed)
            // The rest was still running on the wall clock: about 90 s are left, not a fresh 120 s.
            assertTrue(vm.restTimerRemainingSeconds in 1..90)
            assertTrue(vm.workoutElapsedSeconds >= 900L)
        }

        // Changes made after the restore go back into the draft; finishing removes it.
        rule.runOnIdle {
            vm.toggleSetCompleted(0, 1)
            vm.saveWorkoutDraftNow()
        }
        assertTrue(store.load()!!.session.exercises[0].sets[1].completed)
        rule.runOnIdle { vm.discardActiveWorkout() }
        assertNull(store.load())
    }
}
