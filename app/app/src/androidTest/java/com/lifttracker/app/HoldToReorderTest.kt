package com.lifttracker.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lifttracker.app.ui.RoutineEditorLayerScreen
import com.lifttracker.app.ui.theme.LiftTrackerTheme
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Sample data only (no storage attached): the device's real routines are never read or changed. */
@RunWith(AndroidJUnit4::class)
class HoldToReorderTest {
    @get:Rule
    val rule = createComposeRule()

    private fun editorWithRoutine(): LiftTrackerViewModel {
        val vm = LiftTrackerViewModel().apply {
            appContext = InstrumentationRegistry.getInstrumentation().targetContext
        }
        rule.runOnIdle { vm.openEditRoutineEditor(vm.routines.first()) }
        rule.setContent { LiftTrackerTheme { RoutineEditorLayerScreen(vm) } }
        return vm
    }

    @Test
    fun holdShowsNameLayerAndReleaseDropsTheExercise() {
        val vm = editorWithRoutine()
        val ids = rule.runOnIdle { vm.routineEditorExercises.map { it.id } }
        assertTrue(ids.size >= 3)
        val first = ids.first()
        val header = rule.onNodeWithTag("routine_editor_exercise_header_$first")

        // Press and hold: the name-only layer appears and stays while the finger is down.
        header.performTouchInput { down(center) }
        // The long-press timer runs on the test clock, not on touch-event timestamps.
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithTag("hold_reorder_layer").assertExists()
        rule.onNodeWithTag("hold_reorder_held").assertExists()
        rule.onNodeWithTag("hold_reorder_row_${ids[1]}").assertExists()

        // Drag down about three rows while still holding.
        val step = with(rule.density) { 52f * density }
        header.performTouchInput {
            repeat(6) { moveBy(Offset(0f, step / 2f)); advanceEventTime(16) }
        }
        rule.onNodeWithTag("hold_reorder_layer").assertExists()

        // Let go: the layer closes and the exercise has moved down.
        header.performTouchInput { up() }
        rule.waitForIdle()
        rule.onNodeWithTag("hold_reorder_layer").assertDoesNotExist()
        val after = rule.runOnIdle { vm.routineEditorExercises.map { it.id } }
        assertTrue("moved: $after", after.indexOf(first) >= 1)
        assertEquals(ids.toSet(), after.toSet())
    }

    @Test
    fun shortTapOnTheNameStillOpensTheExercise() {
        val vm = editorWithRoutine()
        val entry = rule.runOnIdle { vm.routineEditorExercises.first() }
        rule.onNodeWithTag("routine_editor_exercise_name_${entry.id}").performTouchInput {
            down(center)
            advanceEventTime(80)
            up()
        }
        rule.runOnIdle {
            assertTrue(vm.isExerciseDetailLayerOpen)
        }
        rule.onNodeWithTag("hold_reorder_layer").assertDoesNotExist()
        assertFalse(rule.runOnIdle { vm.routineEditorExercises.first().id != entry.id })
    }
}
