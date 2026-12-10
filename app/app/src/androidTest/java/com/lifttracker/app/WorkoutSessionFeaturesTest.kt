package com.lifttracker.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lifttracker.app.domain.HeartRateSamplePoint
import com.lifttracker.app.domain.WorkoutEvent
import com.lifttracker.app.domain.WorkoutEventType
import com.lifttracker.app.domain.WorkoutExerciseEntry
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.domain.WorkoutSetEntry
import com.lifttracker.app.ui.LiftTrackerRoot
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import com.lifttracker.app.viewmodel.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Seeded data only (no storage attached): the device's real workouts and settings are never read or changed. */
@RunWith(AndroidJUnit4::class)
class WorkoutSessionFeaturesTest {
    @get:Rule
    val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun appWithRoutineWorkout(): LiftTrackerViewModel {
        // Opening a workout asks for the notification permission; a system dialog would cover the app.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val vm = LiftTrackerViewModel().apply { appContext = context }
        rule.setContent { LiftTrackerRoot(vm) }
        rule.runOnIdle {
            vm.selectedTab = MainTab.WORKOUT
            vm.startRoutineAsWorkout(vm.routines.first())
        }
        rule.waitForIdle()
        return vm
    }

    @Test
    fun reopeningWorkoutScrollsToTheExerciseInProgress() {
        val vm = appWithRoutineWorkout()
        rule.runOnIdle {
            // Enough exercises that the last one starts off screen.
            vm.exercises.take(5).forEach { vm.addExerciseToActiveWorkout(it) }
            val lastIndex = vm.activeExercises.lastIndex
            for (exIdx in 0 until lastIndex) {
                vm.activeExercises[exIdx].sets.indices.forEach { vm.toggleSetCompleted(exIdx, it) }
            }
            vm.minimizeWorkoutLayer()
        }
        rule.waitForIdle()
        val current = vm.activeExercises.last().id
        rule.onNodeWithTag("workout_exercise_header_$current").assertDoesNotExist()

        rule.runOnIdle { vm.openActiveWorkoutLayer() }
        rule.waitForIdle()
        rule.onNodeWithTag("workout_exercise_header_$current").assertIsDisplayed()
    }

    @Test
    fun saveButtonUpdatesTheRoutineInsteadOfAddingOne() {
        val vm = appWithRoutineWorkout()
        val routine = vm.routines.first()
        val routineCount = vm.routines.size
        rule.runOnIdle { vm.addSetToActiveExercise(0) }
        val expectedSets = vm.activeExercises[0].sets.size

        rule.onNodeWithTag("active_workout_list").performScrollToNode(hasTestTag("active_workout_save_routine"))
        rule.onNode(hasText("📋 Update Routine"), useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("active_workout_save_routine").performClick()
        rule.onNodeWithTag("routine_choice_update").performClick()

        rule.runOnIdle {
            assertEquals(routineCount, vm.routines.size)
            val saved = vm.routines.first { it.id == routine.id }
            assertEquals(routine.title, saved.title)
            assertEquals(expectedSets, saved.exercises[0].sets.size)
        }
    }

    @Test
    fun finishCanAlsoUpdateTheRoutine() {
        val vm = appWithRoutineWorkout()
        val routine = vm.routines.first()
        val routineCount = vm.routines.size
        rule.runOnIdle {
            vm.addSetToActiveExercise(0)
            vm.toggleSetCompleted(0, 0)
        }
        val expectedSets = vm.activeExercises[0].sets.size

        rule.onNodeWithText("✓ Finish").performClick()
        rule.onNodeWithTag("finish_update_routine").performClick()
        rule.onNodeWithText("✓ Finish & Save").performClick()

        rule.runOnIdle {
            assertEquals(routineCount, vm.routines.size)
            assertEquals(expectedSets, vm.routines.first { it.id == routine.id }.exercises[0].sets.size)
            assertEquals(routine.id, vm.workoutHistory.first().routineId)
        }
    }

    @Test
    fun workoutDetailShowsHeartRateAnalysis() {
        val vm = LiftTrackerViewModel().apply { appContext = context }
        val startSec = 1_800_000_000L
        val startMs = startSec * 1000L
        fun done(id: String, atSec: Long) = WorkoutSetEntry(
            id = id, setNumber = 1, weightKg = 100.0, reps = 5, completed = true, completedAtEpochMs = startMs + atSec * 1000L
        )
        val session = WorkoutSession(
            id = "wk_hr_test",
            title = "HR Test Day",
            startTimeEpochSeconds = startSec,
            endTimeEpochSeconds = startSec + 900,
            exercises = listOf(
                WorkoutExerciseEntry(
                    id = "e_bench", exerciseId = "ex_bench", exerciseTitle = "Bench Press",
                    sets = listOf(done("s1", 120), done("s2", 300))
                )
            ),
            averageHeartRateBpm = 130,
            // One mis-pressed tick, taken back.
            events = listOf(WorkoutEvent(WorkoutEventType.SET_UNCOMPLETED, startMs + 200_000L, "e_bench", "s2")),
            heartRateSamples = (0L..900L step 15).map { sec ->
                HeartRateSamplePoint(startMs + sec * 1000L, if (sec in 100..140 || sec in 280..320) 165.0 else 115.0)
            }
        )
        rule.setContent { LiftTrackerRoot(vm) }
        rule.runOnIdle {
            vm.workoutHistory.add(0, session)
            vm.openWorkoutSessionDetailLayer(session.id)
        }
        rule.waitForIdle()

        rule.onNodeWithTag("workout_detail_list").performScrollToNode(hasTestTag("session_analysis"))
        rule.onNodeWithTag("session_analysis_hr", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("session_analysis_hr_chart", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("session_analysis_zones", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("session_analysis_exercise_e_bench", useUnmergedTree = true).assertExists()
        // Peak 165 bpm. Heart rate is last at its rest low at 90 s and 270 s, so the sets start there:
        // each took ~0:30, and the rest between them ran 120 s → 270 s = 2:30.
        rule.onNode(hasText("165").and(hasAncestorTag("session_analysis_hr")), useUnmergedTree = true).assertExists()
        rule.onNode(hasText("2:30").and(hasAncestorTag("session_analysis_avg_rest")), useUnmergedTree = true).assertExists()
        rule.onNode(hasText("0:30").and(hasAncestorTag("session_analysis_avg_set")), useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("session_analysis_set_s1", useUnmergedTree = true)
            .assertTextEquals("  Set 1: ~0:30 · ♥ 165 avg · 165 peak")
        rule.onNodeWithTag("session_analysis_set_s2", useUnmergedTree = true)
            .assertTextEquals("  Set 1: ~0:30 · ♥ 165 avg · 165 peak · after 2:30 rest")
        rule.onNodeWithTag("session_analysis_undone", useUnmergedTree = true).assertExists()
        assertTrue(vm.isWorkoutSessionDetailLayerOpen)
    }

    private fun hasAncestorTag(tag: String) = androidx.compose.ui.test.hasAnyAncestor(hasTestTag(tag))
}
