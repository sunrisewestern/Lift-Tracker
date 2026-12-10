package com.lifttracker.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lifttracker.app.domain.BodyMeasurementRecord
import com.lifttracker.app.domain.BodyProfile
import com.lifttracker.app.domain.BodySex
import com.lifttracker.app.domain.HeartRateSamplePoint
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.ui.LiftTrackerRoot
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import com.lifttracker.app.viewmodel.MainTab
import com.lifttracker.app.viewmodel.ProfileLayer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Seeded data only: the view model has no storage or settings attached, so the device's real
 * workouts, body data and Health Connect data are never read or changed.
 */
@RunWith(AndroidJUnit4::class)
class BodyDataTest {
    @get:Rule
    val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun app(): LiftTrackerViewModel {
        val vm = LiftTrackerViewModel().apply { appContext = context }
        rule.setContent { LiftTrackerRoot(vm) }
        rule.runOnIdle {
            vm.bodyMeasurements.clear()
            vm.selectedTab = MainTab.PROFILE
        }
        rule.waitForIdle()
        return vm
    }

    @Test
    fun enterBodyDataFromProfile() {
        val vm = app()
        rule.onNodeWithTag("body_data_empty", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Add").performClick()

        field("body_birth_year").performTextInput("1990")
        rule.onNodeWithText("Female").performClick()
        field("body_height").performTextInput("170")
        field("body_weight").performTextInput("65")
        field("body_resting_hr").performTextInput("52")
        field("body_save").performClick()

        rule.runOnIdle {
            assertEquals(
                BodyProfile(birthYear = 1990, sex = BodySex.FEMALE, heightCm = 170.0, weightKg = 65.0, restingHeartRateBpm = 52),
                vm.bodyProfile
            )
            assertEquals(null, vm.profileLayer)
        }
        rule.onNodeWithTag("body_data_summary", useUnmergedTree = true).assertExists()
        // 65 / 1.7² = 22.5
        rule.onNode(hasText("22.5").and(hasAncestorTag("body_data_summary")), useUnmergedTree = true).assertExists()
        rule.onNode(hasText("52 bpm").and(hasAncestorTag("body_data_summary")), useUnmergedTree = true).assertExists()
    }

    @Test
    fun invalidValuesAreNotSaved() {
        val vm = app()
        rule.runOnIdle { vm.openProfileLayer(ProfileLayer.BODY_DATA) }
        field("body_resting_hr").performTextInput("110")
        field("body_max_hr").performTextInput("105")
        field("body_save").performClick()
        field("body_max_hr")
        rule.onNode(hasText("Must be above your resting heart rate"), useUnmergedTree = true).assertExists()
        rule.runOnIdle {
            assertEquals(BodyProfile(), vm.bodyProfile)
            assertEquals(ProfileLayer.BODY_DATA, vm.profileLayer)
        }
    }

    @Test
    fun healthConnectValuesShowAndFillGaps() {
        val vm = app()
        rule.runOnIdle {
            vm.bodyMeasurements.addAll(
                listOf(
                    BodyMeasurementRecord("h", "read_restingHeartRate", 58.0, "bpm", "2026-12-08", 3L, "watch"),
                    BodyMeasurementRecord("c", "read_height", 180.0, "cm", "2026-01-01", 2L, "phone")
                )
            )
        }
        rule.onNode(hasText("58 bpm · Health Connect").and(hasAncestorTag("body_data_summary")), useUnmergedTree = true).assertExists()
        rule.runOnIdle { vm.openProfileLayer(ProfileLayer.BODY_DATA) }
        rule.onNodeWithTag("body_health_values", useUnmergedTree = true).assertExists()
        field("body_resting_hr")
        rule.onNode(hasText("Health Connect: 58"), useUnmergedTree = true).assertExists()
    }

    @Test
    fun workoutAnalysisUsesEnteredMaxHeartRate() {
        val vm = app()
        val start = 1_800_000_000L
        val session = WorkoutSession(
            id = "wk_body_test", title = "Body Test", startTimeEpochSeconds = start, endTimeEpochSeconds = start + 900,
            exercises = emptyList(),
            heartRateSamples = (0L..900L step 15).map { HeartRateSamplePoint((start + it) * 1000L, 150.0) }
        )
        rule.runOnIdle {
            vm.updateBodyProfile(BodyProfile(birthYear = 1990, weightKg = 70.0, maxHeartRateBpm = 190))
            vm.workoutHistory.add(0, session)
            vm.openWorkoutSessionDetailLayer(session.id)
        }
        rule.waitForIdle()
        rule.onNodeWithTag("workout_detail_list")
            .performScrollToNode(hasTestTag("session_analysis"))
        rule.onNode(hasText("Time in zones (of 190 bpm, your max heart rate)"), useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("session_analysis_hr_calories", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("session_analysis_body_hint", useUnmergedTree = true).assertDoesNotExist()
    }

    /** Scrolls the page's lazy list until [tag] is composed, then returns it. */
    private fun field(tag: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        rule.onNodeWithTag("profile_layer_list").performScrollToNode(hasTestTag(tag))
        return rule.onNodeWithTag(tag)
    }

    private fun hasAncestorTag(tag: String) = androidx.compose.ui.test.hasAnyAncestor(hasTestTag(tag))
}
