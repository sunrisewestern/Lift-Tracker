package com.lifttracker.app

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
class RoutineEditorExerciseLinkTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun tappingAnExerciseNameOpensItsDetailsAndKeepsTheEditorOpen() {
        val vm = LiftTrackerViewModel().apply {
            appContext = InstrumentationRegistry.getInstrumentation().targetContext
        }
        val routine = vm.routines.first()
        rule.runOnIdle { vm.openEditRoutineEditor(routine) }
        val entry = rule.runOnIdle { vm.routineEditorExercises[1] }
        val expectedId = rule.runOnIdle { vm.findExercise(entry.exerciseId, entry.exerciseTitle)!!.id }

        rule.setContent { LiftTrackerTheme { RoutineEditorLayerScreen(vm) } }
        assertFalse(vm.isExerciseDetailLayerOpen)
        rule.onNodeWithTag("routine_editor_exercise_name_${entry.id}").performScrollTo().performClick()

        rule.runOnIdle {
            assertTrue(vm.isExerciseDetailLayerOpen)
            assertEquals(expectedId, vm.selectedExerciseId)
            assertTrue(vm.isRoutineEditorLayerOpen)
        }
        // Back from the details returns to the editor with the draft untouched.
        rule.runOnIdle { vm.closeExerciseDetailLayer() }
        rule.runOnIdle {
            assertFalse(vm.isExerciseDetailLayerOpen)
            assertTrue(vm.isRoutineEditorLayerOpen)
            assertEquals(routine.exercises.size, vm.routineEditorExercises.size)
        }
    }
}
