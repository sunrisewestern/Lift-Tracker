package com.lifttracker.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifttracker.app.domain.HeartRateSummary
import com.lifttracker.app.domain.SessionAnalysis
import com.lifttracker.app.domain.SessionAnalyzer
import com.lifttracker.app.domain.WeightUnit
import com.lifttracker.app.domain.WorkoutMechanics
import com.lifttracker.app.domain.WorkoutSession
import com.lifttracker.app.viewmodel.LiftTrackerViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val CardDark: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainer
private val CardElevated: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh
private val CardOutline: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
private val AccentBlue: Color @Composable get() = MaterialTheme.colorScheme.primary
private val AccentCyan: Color @Composable get() = MaterialTheme.colorScheme.secondary
private val AccentGreen = Color(0xFF27AE60)
private val AccentRed = Color(0xFFEB5757)
private val TextPrimary: Color @Composable get() = MaterialTheme.colorScheme.onSurface
private val TextSecondary: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** Below zone 1, then zone 1 to 5, coolest to hottest. */
private val ZoneColors = listOf(
    Color(0xFF5B6270),
    Color(0xFF8E9AAF),
    Color(0xFF2D9CDB),
    Color(0xFF27AE60),
    Color(0xFFF2994A),
    Color(0xFFEB5757)
)

/** Workout analysis on the workout detail page: pace, rest, heart rate and a line per exercise. */
@Composable
internal fun SessionAnalysisCard(viewModel: LiftTrackerViewModel, session: WorkoutSession) {
    val historySize = viewModel.workoutHistory.size
    val analysis = remember(session, historySize) {
        SessionAnalyzer.analyze(session, viewModel.workoutHistory.toList())
    }
    val unit = viewModel.weightUnit
    Card(
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("session_analysis")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("WORKOUT ANALYSIS", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            OverviewRow(analysis, unit)
            analysis.comparison?.let { ComparisonRow(analysis, unit) }
            val heartRate = analysis.heartRate
            if (heartRate != null) {
                HeartRateSection(heartRate, analysis, session)
            } else {
                Text(
                    text = "No heart rate for this workout. Wear the watch app during a workout to see heart rate, zones and recovery here.",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("session_analysis_no_hr")
                )
            }
            if (analysis.exercises.isNotEmpty()) {
                HorizontalDivider(color = CardOutline)
                ExerciseBreakdown(analysis, unit)
            }
            if (!analysis.hasSetTimes) {
                Text(
                    text = "Set times start with workouts logged on this version, so older workouts have no per-exercise time, rest or heart rate.",
                    color = TextSecondary,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun OverviewRow(analysis: SessionAnalysis, unit: WeightUnit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatTile(
            label = "SETS DONE",
            value = "${analysis.completedSets}/${analysis.totalSets}",
            modifier = Modifier.weight(1f)
        )
        StatTile(
            label = "PER MINUTE",
            value = WorkoutMechanics.formatWeight(analysis.volumePerMinuteKg, unit),
            modifier = Modifier.weight(1f)
        )
        StatTile(
            label = "AVG REST",
            value = analysis.averageRestSeconds?.let { WorkoutMechanics.formatClock(it) } ?: "—",
            modifier = Modifier
                .weight(1f)
                .testTag("session_analysis_avg_rest")
        )
    }
}

@Composable
private fun ComparisonRow(analysis: SessionAnalysis, unit: WeightUnit) {
    val comparison = analysis.comparison ?: return
    val dateLabel = remember(comparison.previousEndEpochSeconds) {
        SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(comparison.previousEndEpochSeconds * 1000L))
    }
    val parts = buildList {
        add(signed(comparison.volumeChangeKg, WorkoutMechanics.formatWeight(abs(comparison.volumeChangeKg), unit)) + " volume")
        if (comparison.completedSetsChange != 0) add(signed(comparison.completedSetsChange.toDouble(), "${abs(comparison.completedSetsChange)}") + " sets")
        add(signed(comparison.durationChangeSeconds.toDouble(), WorkoutMechanics.formatDuration(abs(comparison.durationChangeSeconds))) + " time")
        comparison.averageBpmChange?.let { add(signed(it.toDouble(), "${abs(it)}") + " avg bpm") }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(CardElevated)
            .padding(10.dp)
            .testTag("session_analysis_comparison")
    ) {
        Text("Since last time ($dateLabel)", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Text(
            text = parts.joinToString("  ·  "),
            color = if (comparison.volumeChangeKg >= 0) AccentGreen else TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

private fun signed(value: Double, magnitude: String): String = when {
    value > 0 -> "+$magnitude"
    value < 0 -> "−$magnitude"
    else -> "±$magnitude"
}

@Composable
private fun HeartRateSection(heartRate: HeartRateSummary, analysis: SessionAnalysis, session: WorkoutSession) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("session_analysis_hr")) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("AVG HR", "${heartRate.averageBpm}", Modifier.weight(1f), AccentRed)
            StatTile("PEAK", "${heartRate.maxBpm}", Modifier.weight(1f), AccentRed)
            StatTile("LOW", "${heartRate.minBpm}", Modifier.weight(1f))
            StatTile(
                label = "RECOVERY",
                value = heartRate.averageRecoveryBpm?.let { "−$it" } ?: "—",
                modifier = Modifier.weight(1f),
                valueColor = AccentGreen
            )
        }
        HeartRateChart(heartRate, analysis, session)
        ZoneBreakdown(heartRate)
        if (heartRate.averageRecoveryBpm != null) {
            Text(
                text = "Recovery: how far your heart rate dropped, on average, between the end of a set and the start of the next.",
                color = TextSecondary,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun HeartRateChart(heartRate: HeartRateSummary, analysis: SessionAnalysis, session: WorkoutSession) {
    val points = heartRate.points
    val durationSec = analysis.durationSeconds.coerceAtLeast(1L)
    val startMs = session.startTimeEpochSeconds * 1000L
    val setMarks = remember(session) {
        session.exercises.flatMap { ex -> ex.sets.filter { it.completed && it.completedAtEpochMs > 0L } }
            .map { (it.completedAtEpochMs - startMs) / 1000L }
            .filter { it in 0..durationSec }
    }
    val lineColor = AccentRed
    val gridColor = CardOutline
    val markColor = AccentCyan.copy(alpha = 0.55f)
    val minBpm = (heartRate.minBpm - 5).coerceAtLeast(30)
    val maxBpm = heartRate.maxBpm + 5
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("$maxBpm bpm", color = TextSecondary, fontSize = 10.sp)
        if (setMarks.isNotEmpty()) Text("┃ set done", color = markColor, fontSize = 10.sp)
    }
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(140.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(CardElevated)
            .padding(horizontal = 8.dp, vertical = 10.dp)
            .testTag("session_analysis_hr_chart")
            .semantics {
                contentDescription = "Heart rate chart: ${heartRate.minBpm} to ${heartRate.maxBpm} bpm, average ${heartRate.averageBpm}"
            }
    ) {
        val range = (maxBpm - minBpm).coerceAtLeast(1).toFloat()
        fun xAt(sec: Long) = size.width * (sec.toFloat() / durationSec.toFloat()).coerceIn(0f, 1f)
        fun yAt(bpm: Int) = size.height - size.height * ((bpm - minBpm) / range).coerceIn(0f, 1f)
        listOf(0f, 0.5f, 1f).forEach { f ->
            drawLine(gridColor, Offset(0f, size.height * f), Offset(size.width, size.height * f), strokeWidth = 1.dp.toPx())
        }
        setMarks.forEach { sec ->
            val x = xAt(sec)
            drawLine(markColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
        }
        if (points.size == 1) {
            drawCircle(lineColor, radius = 3.dp.toPx(), center = Offset(xAt(points[0].first), yAt(points[0].second)))
        } else {
            val path = Path()
            points.forEachIndexed { i, (sec, bpm) ->
                if (i == 0) path.moveTo(xAt(sec), yAt(bpm)) else path.lineTo(xAt(sec), yAt(bpm))
            }
            drawPath(path, lineColor, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("0:00", color = TextSecondary, fontSize = 10.sp)
        Text("$minBpm bpm", color = TextSecondary, fontSize = 10.sp)
        Text(WorkoutMechanics.formatDuration(analysis.durationSeconds), color = TextSecondary, fontSize = 10.sp)
    }
}

@Composable
private fun ZoneBreakdown(heartRate: HeartRateSummary) {
    val total = heartRate.zones.sumOf { it.seconds }
    if (total <= 0L || heartRate.referenceMaxBpm <= 0) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("session_analysis_zones")) {
        Text(
            text = "Time in zones (of ${heartRate.referenceMaxBpm} bpm, the highest heart rate you've recorded)",
            color = TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(CardElevated)
        ) {
            heartRate.zones.forEach { zone ->
                if (zone.seconds > 0L) {
                    Box(
                        modifier = Modifier
                            .weight(zone.seconds.toFloat())
                            .fillMaxHeight()
                            .background(ZoneColors[zone.zone])
                    )
                }
            }
        }
        heartRate.zones.reversed().filter { it.zone > 0 || it.seconds > 0L }.forEach { zone ->
            val share = if (total > 0) (zone.seconds * 100 / total).toInt() else 0
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(ZoneColors[zone.zone])
                )
                Text(
                    text = if (zone.zone > 0) "Z${zone.zone} ${zone.label}" else zone.label,
                    color = TextPrimary,
                    fontSize = 11.sp,
                    modifier = Modifier.width(110.dp)
                )
                Text(
                    text = if (zone.zone > 0) "${zone.lowerPercent}%+" else "<50%",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    modifier = Modifier.width(40.dp)
                )
                Text(
                    text = "${WorkoutMechanics.formatDuration(zone.seconds)} · $share%",
                    color = TextSecondary,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun ExerciseBreakdown(analysis: SessionAnalysis, unit: WeightUnit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("BY EXERCISE", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        analysis.exercises.forEach { ex ->
            Column(modifier = Modifier.testTag("session_analysis_exercise_${ex.entryId}")) {
                Text(
                    text = ex.title,
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val details = buildList {
                    add("${ex.completedSets}/${ex.totalSets} sets")
                    if (ex.volumeKg > 0.0) add(WorkoutMechanics.formatWeight(ex.volumeKg, unit))
                    if (ex.bestOneRepMaxKg > 0.0) add("e1RM ${WorkoutMechanics.formatWeight(ex.bestOneRepMaxKg, unit)}")
                    ex.activeSeconds?.takeIf { it > 0 }?.let { add(WorkoutMechanics.formatDuration(it)) }
                    ex.averageRestSeconds?.let { add("rest ${WorkoutMechanics.formatClock(it)}") }
                }
                Text(details.joinToString(" · "), color = TextSecondary, fontSize = 11.sp)
                if (ex.averageBpm != null) {
                    Text(
                        text = "♥ avg ${ex.averageBpm} · peak ${ex.peakBpm ?: ex.averageBpm} bpm",
                        color = AccentRed,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = AccentBlue
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(CardElevated)
            .border(1.dp, CardOutline, RoundedCornerShape(10.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Spacer(modifier = Modifier.height(1.dp))
        Text(value, color = valueColor, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
    }
}
