package com.lifttracker.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.ui.LiftTrackerRoot
import com.lifttracker.app.ui.MonthGrid
import com.lifttracker.app.ui.theme.LiftTrackerTheme
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import com.lifttracker.app.viewmodel.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/** Seeded data only (no storage attached): the device's real workouts and settings are never read or changed. */
@RunWith(AndroidJUnit4::class)
class CalendarAndPlatesTest {
    @get:Rule
    val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun session(id: String, title: String) =
        WorkoutSession(id = id, title = title, startTimeEpochSeconds = 0, endTimeEpochSeconds = 3600, exercises = emptyList())

    private fun layoutOf(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    @Test
    fun calendarShowsWholeRoutineNamesUnderDays() {
        val month = YearMonth.of(2026, 11)
        val single = month.atDay(10)
        val busy = month.atDay(12)
        val days = mapOf(
            single to listOf(session("a", "Pull Day A — Posterior Chain & Lats")),
            busy to listOf(session("b", "Push Day A — Heavy Chest & Delts"), session("c", "Legs Day A — Squat Focus")),
        )
        rule.setContent {
            LiftTrackerTheme { MonthGrid(month, days, LocalDate.of(2026, 11, 30), DayOfWeek.MONDAY, showTitles = true) {} }
        }

        // The routine's name before the dash, shown whole (it used to be clipped to "Pull Day A —").
        rule.onNodeWithTag("calendar_day_label_$single", useUnmergedTree = true).assertTextEquals("Pull Day A")
        val layout = layoutOf("calendar_day_label_$single")
        assertFalse("routine name is cut off", layout.hasVisualOverflow)
        assertTrue(layout.lineCount <= 2)

        // A day with two workouts: the first name and a separate "+1 more" that can't be cut off.
        rule.onNodeWithTag("calendar_day_label_$busy", useUnmergedTree = true).assertTextEquals("Push Day A")
        rule.onNodeWithTag("calendar_day_more_$busy", useUnmergedTree = true).assertTextEquals("+1 more")
    }

    private fun activeWorkout(): LiftTrackerViewModel {
        // Opening a workout asks for the notification permission; a system dialog would cover the app.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val vm = LiftTrackerViewModel().apply { appContext = context }
        rule.setContent { LiftTrackerRoot(vm) }
        rule.runOnIdle {
            vm.selectedTab = MainTab.WORKOUT
            vm.openActiveWorkoutLayer()
        }
        rule.waitForIdle()
        return vm
    }

    private fun hint(setId: String) = rule.onNode(hasTestTag("plate_hint_$setId"), useUnmergedTree = true)

    @Test
    fun barbellSetsShowPlatesPerSide() {
        val vm = activeWorkout()
        // Sample bench press: 60 kg warm-up, then 102.5 kg, on the default 20 kg bar.
        hint("act_s1").assertExists()
        rule.onNode(hasText("Each side: 20"), useUnmergedTree = true).assertExists()
        rule.onNode(hasText("Each side: 25 · 15 · 1.25"), useUnmergedTree = true).assertExists()

        // Turned off in settings: the hints go away.
        rule.runOnIdle { vm.updateShowPlateCalculator(false) }
        hint("act_s1").assertDoesNotExist()
    }

    @Test
    fun unreachableWeightOffersNearestLoad() {
        val vm = activeWorkout()
        // Without 1.25 kg plates, 102.5 kg can't be made; the nearest is 100 kg.
        rule.runOnIdle { vm.togglePlateInCurrentUnit(1.25) }
        rule.onNode(hasText("Each side: 25 · 15 = 100 kg"), useUnmergedTree = true).assertExists()
        hint("act_s2").performScrollTo()
        rule.onNode(hasTestTag("plate_hint_use").and(hasAncestorTag("plate_hint_act_s2")), useUnmergedTree = true).performClick()
        rule.runOnIdle {
            assertEquals(100.0, vm.activeExercises.first().sets[1].weightKg, 1e-9)
        }
        rule.onNode(hasText("Each side: 25 · 15"), useUnmergedTree = true).assertExists()
    }

    private fun hasAncestorTag(tag: String) = androidx.compose.ui.test.hasAnyAncestor(hasTestTag(tag))
}
