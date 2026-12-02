package com.lifttracker.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifttracker.app.domain.PlateCalculator
import com.lifttracker.app.domain.PlateLoad

/** The words of a plate hint, kept apart from the drawing so tests and talkback read the same. */
internal fun plateHintText(target: Double, load: PlateLoad?, bar: Double, unit: String): String {
    val barText = "${PlateCalculator.formatWeight(bar)} $unit bar"
    return when {
        load == null && target < bar -> "Lighter than the $barText"
        load == null -> "No plate combination"
        load.emptyBar && !load.exact -> "Nearest: empty $barText"
        load.emptyBar -> "Empty $barText"
        load.exact -> "Each side: ${PlateCalculator.describePerSide(load.perSide)}"
        else -> "Each side: ${PlateCalculator.describePerSide(load.perSide)} = ${PlateCalculator.formatWeight(load.total)} $unit"
    }
}

/**
 * One line under a barbell set: the plates to put on each side of the bar for its weight, drawn
 * as small plates and spelled out. When the plates can't make the weight exactly, the nearest
 * total is shown with a "Use" chip that sets the set to it.
 */
@Composable
internal fun PlateLoadHint(
    target: Double,
    load: PlateLoad?,
    bar: Double,
    unit: String,
    onUseWeight: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val text = plateHintText(target, load, bar, unit)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (load != null && !load.emptyBar) {
            val heaviest = load.perSide.maxOrNull() ?: 1.0
            Row(horizontalArrangement = Arrangement.spacedBy(1.5.dp), verticalAlignment = Alignment.CenterVertically) {
                load.perSide.take(10).forEach { plate ->
                    val h = (6f + 12f * (plate / heaviest).toFloat()).coerceIn(6f, 18f)
                    Box(
                        Modifier
                            .width(if (plate >= heaviest * 0.5) 4.dp else 3.dp)
                            .height(h.dp)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(colors.secondary.copy(alpha = 0.35f + 0.65f * (plate / heaviest).toFloat()))
                    )
                }
                Box(Modifier.width(8.dp).height(3.dp).background(colors.onSurfaceVariant.copy(alpha = 0.6f)))
            }
        }
        Text(
            text = text,
            color = if (load != null && !load.exact) colors.tertiary else colors.onSurfaceVariant,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (load != null && !load.exact) {
            Text(
                text = "Use",
                color = colors.secondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.secondary.copy(alpha = 0.14f))
                    .clickable {
                        // Let a weight field being typed in commit first, so it can't overwrite
                        // the nearest weight when it loses focus later.
                        focus.clearFocus()
                        onUseWeight(load.total)
                    }
                    .padding(horizontal = 8.dp, vertical = 2.dp)
                    .testTag("plate_hint_use"),
            )
        }
    }
}
