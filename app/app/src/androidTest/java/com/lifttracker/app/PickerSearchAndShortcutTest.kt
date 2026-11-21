package com.lifttracker.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.onFirst
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lifttracker.app.domain.EquipmentType
import com.lifttracker.app.domain.ExerciseDefinition
import com.lifttracker.app.domain.MuscleGroup
import com.lifttracker.app.shortcuts.RoutineShortcuts
import com.lifttracker.app.ui.ExercisePickerDialog
import com.lifttracker.app.ui.theme.LiftTrackerTheme
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import com.lifttracker.app.viewmodel.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Seeded data only: never reads or changes the device's real workouts. */
@RunWith(AndroidJUnit4::class)
class PickerSearchAndShortcutTest {
    @get:Rule
    val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun def(id: String, title: String) = ExerciseDefinition(
        id = id, title = title, primaryMuscle = MuscleGroup.CHEST, secondaryMuscles = emptyList(),
        equipment = EquipmentType.BARBELL, targetMuscle = "pectorals", bodyPart = "chest",
        summaryNotes = "", instructions = emptyList(), coachingCues = emptyList()
    )

    @Test
    fun aliasPickerListsAllHitsAndShowsPastedTextOnOneLine() {
        val exercises = (1..40).map { def("p$it", "Press variation $it") } + def("row", "Barbell Row")
        rule.setContent {
            LiftTrackerTheme {
                ExercisePickerDialog(
                    title = "This exercise is another name for…",
                    exercises = exercises,
                    onDismiss = {},
                    onSelect = {},
                    otherNames = { if (it.id == "row") listOf("Pendlay") else emptyList() }
                )
            }
        }
        // A name pasted with a line break is shown, and searched, as one line.
        rule.onNodeWithTag("exercise_picker_search").performTextInput("press\nvariation")
        rule.onNodeWithTag("exercise_picker_search").assert(hasText("press variation"))
        rule.onNodeWithTag("exercise_picker_count").assertTextEquals("40 matches")
        // More than the old 30-row cap are listed.
        rule.onNodeWithTag("exercise_picker_item_p40").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aliasNamesAreSearchable() {
        rule.setContent {
            LiftTrackerTheme {
                ExercisePickerDialog(
                    title = "Pick",
                    exercises = listOf(def("row", "Barbell Row"), def("bench", "Bench Press")),
                    onDismiss = {},
                    onSelect = {},
                    otherNames = { if (it.id == "row") listOf("Pendlay") else emptyList() }
                )
            }
        }
        rule.onNodeWithTag("exercise_picker_search").performTextInput("pendlay")
        rule.onNodeWithText("Barbell Row").assertIsDisplayed()
        rule.onNodeWithTag("exercise_picker_count").assertTextEquals("1 match")
    }

    @Test
    fun shortcutsCoverRoutinesAndEmptyWorkout() {
        val vm = LiftTrackerViewModel()
        val shortcuts = RoutineShortcuts.build(context, vm.routines.toList(), max = 4)
        assertEquals(4, shortcuts.size)
        assertEquals("Empty workout", shortcuts.last().shortLabel)
        assertEquals(vm.routines.first().title.take(25).trimEnd(), shortcuts.first().shortLabel)
        assertEquals(vm.routines.first().id, shortcuts.first().intent.getStringExtra(RoutineShortcuts.EXTRA_ROUTINE_ID))
    }

    @Test
    fun shortcutStartsTheRoutine() {
        val vm = LiftTrackerViewModel()
        val routine = vm.routines[1]
        rule.runOnIdle { vm.startWorkoutFromShortcut(routine.id) }
        // No storage attached, so history never loads; the shortcut gives up waiting after 5 s.
        rule.waitUntil(timeoutMillis = 10_000) { rule.runOnIdle { vm.isWorkoutActive } }
        rule.runOnIdle {
            assertEquals(routine.title, vm.activeWorkoutTitle)
            assertEquals(MainTab.WORKOUT, vm.selectedTab)
            assertEquals(routine.exercises.size, vm.activeExercises.size)
        }
    }

    @Test
    fun reorderingAFolderKeepsOtherRoutinesInPlace() {
        val vm = LiftTrackerViewModel()
        val ids = vm.routines.map { it.id }
        assertTrue(ids.size >= 3)
        // Move the third shown routine to the top.
        val newOrder = listOf(ids[2], ids[0], ids[1]) + ids.drop(3)
        rule.runOnIdle { vm.reorderRoutinesWithinList(newOrder) }
        assertEquals(newOrder, vm.routines.map { it.id })
        // A subset (a folder) only reorders its own routines' slots.
        val subset = listOf(newOrder[1], newOrder[0])
        rule.runOnIdle { vm.reorderRoutinesWithinList(subset) }
        assertEquals(listOf(newOrder[1], newOrder[0]) + newOrder.drop(2), vm.routines.map { it.id })
    }
}
