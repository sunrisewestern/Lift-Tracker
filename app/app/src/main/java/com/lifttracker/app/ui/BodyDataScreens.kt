package com.lifttracker.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.health.connect.client.PermissionController
import com.lifttracker.app.domain.BodyMetrics
import com.lifttracker.app.domain.BodyProfile
import com.lifttracker.app.domain.BodySex
import com.lifttracker.app.domain.WeightUnit
import com.lifttracker.app.domain.WorkoutMechanics
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import com.lifttracker.app.viewmodel.ProfileLayer
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

private const val CM_PER_INCH = 2.54

private fun number(value: Double, decimals: Int = 1): String {
    val text = String.format(Locale.US, "%.${decimals}f", value)
    return text.trimEnd('0').trimEnd('.')
}

/** Height for display: centimetres with kg, feet and inches with lb. */
private fun heightLabel(heightCm: Double, unit: WeightUnit): String =
    if (unit == WeightUnit.KG) {
        "${heightCm.roundToInt()} cm"
    } else {
        val inches = (heightCm / CM_PER_INCH).roundToInt()
        "${inches / 12}′${inches % 12}″"
    }

/** The Profile tab's "Body data" card: what is entered, and a tap to edit it. */
@Composable
internal fun BodyDataCard(viewModel: LiftTrackerViewModel) {
    val profile = viewModel.bodyProfile
    val unit = viewModel.weightUnit
    val year = LocalDate.now().year
    val healthHeight = viewModel.latestHeightCm
    val healthResting = viewModel.latestRestingHeartRateBpm
    val nothingYet = profile.isEmpty && viewModel.latestWeightKg == null && healthHeight == null && healthResting == null
    ProfileCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            SectionTitle("Body data")
            Chip(if (nothingYet) "Add" else "Edit", onClick = { viewModel.openProfileLayer(ProfileLayer.BODY_DATA) })
        }
        if (nothingYet) {
            Text(
                text = "Add your age, sex, height, weight and heart rate, or sync them from Health Connect. Workout analysis then uses them for heart rate zones, calories from heart rate and strength relative to body weight.",
                color = Muted,
                fontSize = 12.sp,
                modifier = Modifier.testTag("body_data_empty")
            )
        } else {
            val weight = viewModel.effectiveBodyWeightKg
            val lines = buildList {
                profile.ageIn(year)?.let { add("Age" to "$it") }
                if (profile.sex != BodySex.UNSPECIFIED) add("Sex" to profile.sex.label)
                when {
                    profile.heightCm != null -> add("Height" to heightLabel(profile.heightCm, unit))
                    healthHeight != null -> add("Height" to heightLabel(healthHeight, unit) + HEALTH_TAG)
                }
                weight?.let {
                    val source = if (profile.weightKg == null) HEALTH_TAG else ""
                    add("Weight" to WorkoutMechanics.formatWeight(it, unit) + source)
                }
                BodyMetrics.bmi(profile.heightCm ?: healthHeight, weight)?.let { add("BMI" to number(it)) }
                when {
                    profile.restingHeartRateBpm != null -> add("Resting heart rate" to "${profile.restingHeartRateBpm} bpm")
                    healthResting != null -> add("Resting heart rate" to "$healthResting bpm$HEALTH_TAG")
                }
                when {
                    profile.maxHeartRateBpm != null -> add("Max heart rate" to "${profile.maxHeartRateBpm} bpm")
                    profile.estimatedMaxHeartRate(year) != null ->
                        add("Max heart rate" to "${profile.estimatedMaxHeartRate(year)} bpm (from age)")
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("body_data_summary")) {
                lines.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label, color = Muted, fontSize = 13.sp)
                        Text(value, color = OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

private const val HEALTH_TAG = " · Health Connect"

/** One number field with its own error line. */
@Composable
private fun NumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    tag: String,
    error: String?,
    hint: String? = null,
    decimals: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onValueChange(text.filter { it.isDigit() || (decimals && (it == '.' || it == ',')) }) },
        label = { Text(label) },
        isError = error != null,
        supportingText = when {
            error != null -> { { Text(error, color = MaterialTheme.colorScheme.error) } }
            hint != null -> { { Text(hint, color = Muted) } }
            else -> null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (decimals) KeyboardType.Decimal else KeyboardType.Number,
            imeAction = ImeAction.Next
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
    )
}

private fun parseDecimal(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()

/** Full-screen page to enter or change body data. */
@Composable
internal fun BodyDataLayerScreen(viewModel: LiftTrackerViewModel) {
    val saved = viewModel.bodyProfile
    val unit = viewModel.weightUnit
    val year = LocalDate.now().year
    val metricHeight = unit == WeightUnit.KG

    var birthYear by remember { mutableStateOf(saved.birthYear?.toString().orEmpty()) }
    var sex by remember { mutableStateOf(saved.sex) }
    var height by remember {
        mutableStateOf(
            saved.heightCm?.let { if (metricHeight) number(it) else number(it / CM_PER_INCH) }.orEmpty()
        )
    }
    var weight by remember {
        // Exact conversion: the display rounding (to 0.5 lb) would change the weight on every save.
        mutableStateOf(saved.weightKg?.let { number(it * unit.factorFromKg) }.orEmpty())
    }
    var resting by remember { mutableStateOf(saved.restingHeartRateBpm?.toString().orEmpty()) }
    var maxHr by remember { mutableStateOf(saved.maxHeartRateBpm?.toString().orEmpty()) }
    var showErrors by remember { mutableStateOf(false) }
    val healthHeight = viewModel.latestHeightCm
    val healthResting = viewModel.latestRestingHeartRateBpm
    val healthWeight = viewModel.latestWeightKg
    val permissionLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { _ -> viewModel.onBodyDataPermissionsResult() }

    // ---- validation: blank means "not set" ---- //
    val birthYearValue = birthYear.toIntOrNull()
    val birthYearError = when {
        birthYear.isBlank() -> null
        birthYearValue == null || birthYearValue !in (year - BodyMetrics.MAX_AGE)..(year - 5) ->
            "Enter a year from ${year - BodyMetrics.MAX_AGE} to ${year - 5}"
        else -> null
    }
    val heightCm = parseDecimal(height)?.let { if (metricHeight) it else it * CM_PER_INCH }
    val heightError = when {
        height.isBlank() -> null
        heightCm == null || heightCm !in BodyMetrics.HEIGHT_CM_RANGE ->
            if (metricHeight) "Enter 100 to 250 cm" else "Enter 40 to 98 inches"
        else -> null
    }
    val weightKg = parseDecimal(weight)?.let { it / unit.factorFromKg }
    val weightError = when {
        weight.isBlank() -> null
        weightKg == null || weightKg !in BodyMetrics.WEIGHT_KG_RANGE -> {
            val low = kotlin.math.ceil(BodyMetrics.WEIGHT_KG_RANGE.start * unit.factorFromKg).toInt()
            val high = kotlin.math.floor(BodyMetrics.WEIGHT_KG_RANGE.endInclusive * unit.factorFromKg).toInt()
            "Enter $low to $high ${unit.label}"
        }
        else -> null
    }
    val restingValue = resting.toIntOrNull()
    val restingError = when {
        resting.isBlank() -> null
        restingValue == null || restingValue !in BodyMetrics.RESTING_HR_RANGE -> "Enter 30 to 120 bpm"
        else -> null
    }
    val maxValue = maxHr.toIntOrNull()
    val maxError = when {
        maxHr.isBlank() -> null
        maxValue == null || maxValue !in BodyMetrics.MAX_HR_RANGE -> "Enter 100 to 230 bpm"
        (restingValue?.takeIf { restingError == null } ?: healthResting)?.let { maxValue <= it } == true ->
            "Must be above your resting heart rate"
        else -> null
    }
    val hasErrors = listOf(birthYearError, heightError, weightError, restingError, maxError).any { it != null }
    val estimatedMax = birthYearValue?.takeIf { birthYearError == null }?.let { BodyProfile(birthYear = it).estimatedMaxHeartRate(year) }

    ProfileLayerScaffold(title = "Body data", onBack = { viewModel.closeProfileLayer() }) {
        item(key = "about") {
            Text(
                text = "Every field is optional and stays on this phone (and in settings backups). Workout analysis uses these for heart rate zones, calories from heart rate and strength relative to body weight.",
                color = Muted,
                fontSize = 12.sp
            )
        }
        item(key = "health") {
            ProfileCard {
                SectionTitle("Health Connect")
                Text(
                    text = "Height, weight and resting heart rate can come from Health Connect (for example from your watch or scale). A value you type below takes priority. Health Connect has no birth date, sex or max heart rate, so enter those here.",
                    color = Muted,
                    fontSize = 12.sp
                )
                val synced = buildList {
                    healthHeight?.let { add("Height ${heightLabel(it, unit)}") }
                    healthWeight?.let { add("Weight ${WorkoutMechanics.formatWeight(it, unit)}") }
                    healthResting?.let { add("Resting $it bpm") }
                }
                Text(
                    text = if (synced.isEmpty()) "Nothing synced yet." else "Latest: " + synced.joinToString(" · "),
                    color = OnSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("body_health_values")
                )
                viewModel.healthStatusMessage?.let { Text(it, color = Muted, fontSize = 11.sp) }
                OutlinedButton(
                    enabled = viewModel.isHealthConnectAvailable && !viewModel.isMeasurementSyncInProgress,
                    onClick = {
                        val missing = viewModel.bodyDataHealthPermissions - viewModel.healthPermissions
                            .filter { it.granted }.map { it.androidPermission }.toSet()
                        if (missing.isEmpty()) {
                            viewModel.syncBodyDataFromHealthConnect()
                        } else {
                            permissionLauncher.launch(viewModel.bodyDataHealthPermissions)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("body_health_sync")
                ) {
                    Text(
                        when {
                            !viewModel.isHealthConnectAvailable -> "Health Connect not available"
                            viewModel.isMeasurementSyncInProgress -> "Syncing…"
                            else -> "Sync from Health Connect"
                        }
                    )
                }
            }
        }
        item(key = "body") {
            ProfileCard {
                SectionTitle("You")
                NumberField("Birth year", birthYear, { birthYear = it.take(4) }, "body_birth_year", birthYearError.takeIf { showErrors || birthYear.length == 4 })
                Text("Sex (for calorie estimates)", color = Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BodySex.entries.forEach { option ->
                        Chip(option.label, selected = sex == option, onClick = { sex = option })
                    }
                }
                NumberField(
                    label = if (metricHeight) "Height (cm)" else "Height (inches)",
                    value = height,
                    onValueChange = { height = it.take(6) },
                    tag = "body_height",
                    error = heightError.takeIf { showErrors },
                    hint = healthHeight?.let {
                        if (metricHeight) "Health Connect: ${heightLabel(it, unit)}"
                        else "Health Connect: ${number(it / CM_PER_INCH)} in (${heightLabel(it, unit)})"
                    },
                    decimals = true
                )
                NumberField(
                    label = "Weight (${unit.label})",
                    value = weight,
                    onValueChange = { weight = it.take(6) },
                    tag = "body_weight",
                    error = weightError.takeIf { showErrors },
                    hint = healthWeight?.let { "Health Connect: ${WorkoutMechanics.formatWeight(it, unit)}" },
                    decimals = true
                )
                if (healthWeight != null || healthHeight != null) {
                    Text("Leave a field blank to use the Health Connect value shown in it.", color = Muted, fontSize = 11.sp)
                }
            }
        }
        item(key = "heart") {
            ProfileCard {
                SectionTitle("Heart rate")
                NumberField(
                    label = "Resting heart rate (bpm)",
                    value = resting,
                    onValueChange = { resting = it.take(3) },
                    tag = "body_resting_hr",
                    error = restingError.takeIf { showErrors },
                    hint = healthResting?.let { "Health Connect: $it" }
                )
                Text(
                    "With a resting heart rate, zones use your heart rate reserve (max − resting), which suits fitter people better.",
                    color = Muted,
                    fontSize = 11.sp
                )
                NumberField(
                    label = "Max heart rate (bpm)",
                    value = maxHr,
                    onValueChange = { maxHr = it.take(3) },
                    tag = "body_max_hr",
                    error = maxError.takeIf { showErrors },
                    hint = estimatedMax?.let { "Estimated $it from age" }
                )
                Text(
                    text = when {
                        estimatedMax != null -> "Leave blank to use $estimatedMax bpm (208 − 0.7 × age). Enter your own if you've measured a higher one."
                        else -> "Leave blank to use your birth year's estimate, or without one, the highest heart rate you've recorded."
                    },
                    color = Muted,
                    fontSize = 11.sp
                )
            }
        }
        item(key = "actions") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        viewModel.requestConfirmation(
                            title = "Clear body data?",
                            message = "Your birth year, sex, height, weight and heart rates are removed from this app. Health Connect data is not touched.",
                            confirmLabel = "Clear"
                        ) {
                            viewModel.updateBodyProfile(BodyProfile())
                            viewModel.closeProfileLayer()
                        }
                    },
                    enabled = !saved.isEmpty,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Clear")
                }
                Button(
                    onClick = {
                        showErrors = true
                        if (!hasErrors) {
                            viewModel.updateBodyProfile(
                                BodyProfile(
                                    birthYear = birthYearValue,
                                    sex = sex,
                                    heightCm = heightCm?.let { (it * 10).roundToInt() / 10.0 },
                                    weightKg = weightKg?.let { (it * 100).roundToInt() / 100.0 },
                                    restingHeartRateBpm = restingValue,
                                    maxHeartRateBpm = maxValue
                                )
                            )
                            viewModel.closeProfileLayer()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("body_save")
                ) {
                    Text("Save", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
