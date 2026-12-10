package com.lifttracker.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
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
import com.lifttracker.app.domain.HeartRateSampleSource
import com.lifttracker.app.domain.WorkoutExerciseEntry
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.domain.WorkoutSetEntry
import com.lifttracker.app.polar.PolarH10
import com.lifttracker.app.polar.PolarH10State
import com.lifttracker.app.polar.StrapLink
import com.lifttracker.app.polar.StrapReading
import com.lifttracker.app.ui.LiftTrackerRoot
import com.lifttracker.app.ui.PolarH10Section
import com.lifttracker.app.ui.StrapStatusChip
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Polar H10 settings with seeded states: no Bluetooth is used, and the view model has no
 * storage attached, so the device's real workouts are never read or changed.
 */
@RunWith(AndroidJUnit4::class)
class PolarH10SettingsTest {
    @get:Rule
    val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val strap = PolarH10State(deviceId = "A1B2C3D4", deviceName = "Polar H10 A1B2C3D4", batteryPercent = 80)
    private val clicks = mutableListOf<String>()

    private fun show(
        state: PolarH10State,
        workoutActive: Boolean = false,
        bluetoothAllowed: Boolean = true,
        bluetoothDenied: Boolean = false,
    ) {
        rule.setContent {
            MaterialTheme {
                PolarH10Section(
                    state = state,
                    workoutActive = workoutActive,
                    bluetoothAllowed = bluetoothAllowed,
                    bluetoothDenied = bluetoothDenied,
                    onFind = { clicks += "find" },
                    onAllowBluetooth = { clicks += "allow" },
                    onForget = { clicks += "forget" },
                    onDismiss = { clicks += "dismiss" },
                )
            }
        }
    }

    @Test
    fun noStrapYetOffersFindingOne() {
        show(PolarH10State())
        rule.onNodeWithTag("polarH10Find").performClick()
        rule.onNodeWithTag("polarH10Forget").assertDoesNotExist()
        rule.onNodeWithTag("polarH10Status").assertDoesNotExist()
        assertEquals(listOf("find"), clicks)
    }

    @Test
    fun searchingDisablesFindAndSaysToWearIt() {
        show(PolarH10State(searching = true))
        rule.onNodeWithTag("polarH10Find").assertIsNotEnabled()
        rule.onNodeWithText("Looking for the strap… wear it so it wakes up.").assertExists()
    }

    @Test
    fun rememberedStrapCanBeForgotten() {
        show(strap)
        rule.onNodeWithTag("polarH10Name").assertExists()
        rule.onNodeWithText("Polar H10 A1B2C3D4").assertExists()
        rule.onNodeWithText("Battery 80%").assertExists()
        rule.onNodeWithText("Not connected.").assertExists()
        rule.onNodeWithTag("polarH10LiveBpm").assertDoesNotExist()
        rule.onNodeWithTag("polarH10Forget").performClick()
        assertEquals(listOf("forget"), clicks)
    }

    @Test
    fun connectedOutsideAWorkoutShowsTheLiveReading() {
        show(strap.copy(link = StrapLink.STREAMING, liveBpm = 64, contact = true))
        rule.onNodeWithText("Connected. Its heart rate goes into your next workout.").assertExists()
        rule.onNodeWithText("64 bpm").assertExists()
        rule.onNodeWithTag("polarH10Forget").assertExists()
    }

    @Test
    fun streamingDuringAWorkoutShowsTheLiveReadingAndHidesForget() {
        show(strap.copy(link = StrapLink.STREAMING, liveBpm = 132, contact = true), workoutActive = true)
        rule.onNodeWithText("Streaming heart rate to your workout.").assertExists()
        rule.onNodeWithText("132 bpm").assertExists()
        rule.onNodeWithText("Good skin contact").assertExists()
        rule.onNodeWithTag("polarH10Forget").assertDoesNotExist()
    }

    @Test
    fun noSkinContactIsExplained() {
        show(strap.copy(link = StrapLink.STREAMING, liveBpm = null, contact = false), workoutActive = true)
        rule.onNodeWithText("– bpm").assertExists()
        rule.onNodeWithText("No skin contact: moisten the electrodes").assertExists()
    }

    @Test
    fun bluetoothOffIsSaidInsteadOfWaitingForAReading() {
        show(strap.copy(link = StrapLink.CONNECTING, bluetoothOff = true), workoutActive = true)
        rule.onNodeWithText("Bluetooth is off. Turn it on to use the strap.").assertExists()
        rule.onNodeWithTag("polarH10LiveBpm").assertDoesNotExist()
    }

    @Test
    fun connectingSaysToWearIt() {
        show(strap.copy(link = StrapLink.CONNECTING))
        rule.onNodeWithText("Connecting… wear the strap so it wakes up, and keep it near the phone.").assertExists()
        rule.onNodeWithText("Waiting for a reading…").assertExists()
    }

    @Test
    fun missingBluetoothPermissionCanBeAllowed() {
        show(strap, bluetoothAllowed = false, bluetoothDenied = true)
        rule.onNodeWithText("Allow Bluetooth so the app can connect to the strap.").assertExists()
        rule.onNodeWithText(PolarH10.BLUETOOTH_PERMISSION_MESSAGE).assertExists()
        rule.onNodeWithTag("polarH10Allow").performClick()
        rule.onNodeWithText("OK").performClick()
        assertEquals(listOf("allow", "dismiss"), clicks)
    }

    @Test
    fun headerChipShowsReadyOutsideAWorkoutAndEveryStateDuringOne() {
        var state by mutableStateOf(strap)
        var workoutActive by mutableStateOf(false)
        rule.setContent {
            MaterialTheme { StrapStatusChip(state = state, workoutActive = workoutActive, onClick = { clicks += "chip" }) }
        }
        rule.onNodeWithTag("header_strap_chip").assertDoesNotExist()

        // Outside a workout: hidden until the strap answers, so a strap left at home leaves no chip.
        rule.runOnIdle { state = strap.copy(link = StrapLink.CONNECTING) }
        rule.onNodeWithTag("header_strap_chip").assertDoesNotExist()
        rule.runOnIdle { state = strap.copy(link = StrapLink.STREAMING, liveBpm = 64, contact = true) }
        rule.onNodeWithText("Ready").assertExists()
        rule.onNodeWithTag("header_strap_chip").performClick()
        assertEquals(listOf("chip"), clicks)
        rule.runOnIdle { state = strap.copy(link = StrapLink.STREAMING, liveBpm = null, contact = false) }
        rule.onNodeWithText("No contact").assertExists()

        // During a workout every state shows.
        rule.runOnIdle {
            workoutActive = true
            state = strap.copy(link = StrapLink.CONNECTING)
        }
        rule.onNodeWithText("Strap…").assertExists()
        rule.runOnIdle { state = strap.copy(link = StrapLink.CONNECTING, bluetoothOff = true) }
        rule.onNodeWithText("BT off").assertExists()
        rule.runOnIdle { state = strap.copy(link = StrapLink.STREAMING, liveBpm = 120, contact = true) }
        rule.onNodeWithText("Ready").assertExists()
    }

    @Test
    fun settingsHubLeadsToTheStrapScreen() {
        val vm = LiftTrackerViewModel().apply { appContext = context }
        rule.setContent { LiftTrackerRoot(vm) }
        rule.runOnIdle { vm.openSettingsLayer() }
        rule.waitForIdle()
        rule.onNodeWithTag("settings_hub_list").performScrollToNode(hasText("Polar H10 Chest Strap"))
        rule.onNodeWithText("Polar H10 Chest Strap").performClick()
        rule.onNodeWithText("Live chest-strap heart rate in your workouts.").assertExists()
    }

    @Test
    fun liveHeartRateChipMarksTheStrap() {
        val vm = LiftTrackerViewModel().apply { appContext = context }
        rule.setContent { LiftTrackerRoot(vm) }
        rule.runOnIdle { vm.onStrapReading(StrapReading(System.currentTimeMillis(), 97)) }
        rule.onNodeWithTag("live_hr_strap", useUnmergedTree = true).assertExists()
        rule.runOnIdle { assertEquals(97, vm.liveHeartRateBpm) }
    }

    @Test
    fun workoutDetailNamesTheChestStrap() {
        val vm = LiftTrackerViewModel().apply { appContext = context }
        val startSec = 1_800_000_000L
        val startMs = startSec * 1000L
        val session = WorkoutSession(
            id = "wk_strap_test",
            title = "Strap Test Day",
            startTimeEpochSeconds = startSec,
            endTimeEpochSeconds = startSec + 600,
            exercises = listOf(
                WorkoutExerciseEntry(
                    id = "e_squat", exerciseId = "ex_squat", exerciseTitle = "Squat",
                    sets = listOf(
                        WorkoutSetEntry(
                            id = "s1", setNumber = 1, weightKg = 100.0, reps = 5, completed = true,
                            completedAtEpochMs = startMs + 300_000L
                        )
                    )
                )
            ),
            averageHeartRateBpm = 130,
            heartRateSamples = (0L..600L step 5).map { sec ->
                HeartRateSamplePoint(startMs + sec * 1000L, 120.0 + sec % 40, HeartRateSampleSource.POLAR_H10)
            }
        )
        rule.setContent { LiftTrackerRoot(vm) }
        rule.runOnIdle {
            vm.workoutHistory.add(0, session)
            vm.openWorkoutSessionDetailLayer(session.id)
        }
        rule.waitForIdle()
        rule.onNodeWithTag("workout_detail_list").performScrollToNode(hasTestTag("session_analysis"))
        rule.onNodeWithTag("session_analysis_hr_source", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Heart rate from the Polar H10 chest strap", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("session_analysis_hr_compare_toggle", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun workoutDetailComparesStrapAndWatchOnRequest() {
        val vm = LiftTrackerViewModel().apply { appContext = context }
        val startSec = 1_800_000_000L
        val startMs = startSec * 1000L
        val session = WorkoutSession(
            id = "wk_compare_test",
            title = "Compare Test Day",
            startTimeEpochSeconds = startSec,
            endTimeEpochSeconds = startSec + 600,
            exercises = listOf(
                WorkoutExerciseEntry(
                    id = "e_row", exerciseId = "ex_row", exerciseTitle = "Barbell Row",
                    sets = listOf(
                        WorkoutSetEntry(
                            id = "s1", setNumber = 1, weightKg = 80.0, reps = 8, completed = true,
                            completedAtEpochMs = startMs + 300_000L
                        )
                    )
                )
            ),
            averageHeartRateBpm = 140,
            heartRateSamples = (0L..600L step 2).map { sec ->
                HeartRateSamplePoint(startMs + sec * 1000L, 140.0, HeartRateSampleSource.POLAR_H10)
            },
            // The watch reads 10 bpm low throughout.
            watchComparisonSamples = (1L..599L step 10).map { sec -> HeartRateSamplePoint(startMs + sec * 1000L, 130.0) }
        )
        rule.setContent { LiftTrackerRoot(vm) }
        rule.runOnIdle {
            vm.workoutHistory.add(0, session)
            vm.openWorkoutSessionDetailLayer(session.id)
        }
        rule.waitForIdle()
        rule.onNodeWithTag("workout_detail_list").performScrollToNode(hasTestTag("session_analysis_hr_compare_toggle"))
        rule.onNodeWithTag("session_analysis_hr_compare_stats", useUnmergedTree = true).assertDoesNotExist()

        rule.onNodeWithTag("session_analysis_hr_compare_toggle", useUnmergedTree = true).performClick()
        rule.onNodeWithTag("session_analysis_hr_compare_legend", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("session_analysis_hr_compare_stats", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("the watch read 10 bpm lower on average", substring = true, useUnmergedTree = true).assertExists()
    }
}
