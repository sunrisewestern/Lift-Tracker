package com.lifttracker.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

/**
 * Hold-to-reorder for exercise lists. Long-pressing an exercise opens a layer that lists only the
 * exercise names: the pressed card shrinks into its row under the finger, and the row follows the
 * finger while it stays down. Lifting the finger drops the exercise there and closes the layer.
 *
 * The whole gesture stays with the pressed card ([holdToReorder]), which feeds the finger position to
 * this state; [HoldToReorderOverlay] only draws it. All positions are window coordinates in pixels.
 */
@Stable
internal class HoldToReorderState {
    /** (id, name) of every exercise, in the order when the hold started. */
    var items by mutableStateOf<List<Pair<String, String>>>(emptyList())
        private set
    var draggedId by mutableStateOf<String?>(null)
        private set
    val active: Boolean get() = draggedId != null

    var pointerY by mutableFloatStateOf(0f)
        internal set
    internal var startPointerY = 0f
        private set
    /** Where the pressed card was when the hold started; the shrink animation starts from it. */
    internal var startBounds by mutableStateOf(Rect.Zero)
        private set

    // Layout of the name list, set by the overlay.
    internal var listTop by mutableFloatStateOf(Float.NaN)
    internal var pitch by mutableFloatStateOf(1f)
    internal var rowHeight by mutableFloatStateOf(1f)

    val fromIndex: Int get() = items.indexOfFirst { it.first == draggedId }

    /** The slot the held exercise would drop into now. */
    val targetIndex: Int by derivedStateOf {
        if (!active || items.isEmpty() || listTop.isNaN()) {
            fromIndex.coerceAtLeast(0)
        } else {
            ((pointerY - listTop - rowHeight / 2f) / pitch).roundToInt().coerceIn(0, items.lastIndex)
        }
    }

    internal fun start(items: List<Pair<String, String>>, id: String, pointerY: Float, cardBounds: Rect) {
        this.items = items
        this.pointerY = pointerY
        startPointerY = pointerY
        startBounds = cardBounds
        listTop = Float.NaN
        draggedId = id
    }

    /** Ends the hold; returns (from, to) when the exercise moved. */
    internal fun finish(): Pair<Int, Int>? {
        val from = fromIndex
        val to = targetIndex
        draggedId = null
        return if (from >= 0 && from != to) from to to else null
    }
}

@Composable
internal fun rememberHoldToReorderState() = remember { HoldToReorderState() }

/**
 * Put on an exercise card's header: a long press starts [state]'s reorder layer for exercise [id], and
 * the same finger then drags it; lifting it calls [onMove]. A short tap still reaches the header's own
 * buttons. [items] gives (id, name) of all exercises and [cardBounds] the card's bounds in the window.
 */
internal fun Modifier.holdToReorder(
    state: HoldToReorderState,
    id: String,
    enabled: Boolean,
    items: () -> List<Pair<String, String>>,
    cardBounds: () -> Rect,
    onMove: (from: Int, to: Int) -> Unit
): Modifier = composed {
    if (!enabled) return@composed this
    val haptics = LocalHapticFeedback.current
    var windowTop by remember { mutableFloatStateOf(0f) }
    this
        .onGloballyPositioned { windowTop = it.boundsInWindow().top }
        .pointerInput(id, state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                state.start(items(), id, windowTop + longPress.position.y, cardBounds())
                longPress.consume()
                try {
                    // Read before the children (Initial pass) and consume everything, so neither the
                    // list behind nor a button under the finger reacts to this gesture.
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == longPress.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        state.pointerY += change.positionChange().y
                        change.consume()
                    }
                } finally {
                    state.finish()?.let { (from, to) -> onMove(from, to) }
                }
            }
        }
}

/** Draws the reorder layer while a hold is in progress; place it over the whole screen. */
@Composable
internal fun HoldToReorderOverlay(state: HoldToReorderState) {
    if (!state.active) return
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val rowHeightPx = with(density) { 46.dp.toPx() }
    val gapPx = with(density) { 6.dp.toPx() }
    val edgePx = with(density) { 72.dp.toPx() }
    var overlayBounds by remember { mutableStateOf(Rect.Zero) }
    val shrink = remember { Animatable(0f) }
    val items = state.items
    val draggedId = state.draggedId
    val from = state.fromIndex
    val target = state.targetIndex

    LaunchedEffect(Unit) {
        shrink.animateTo(1f, tween(durationMillis = 240, easing = FastOutSlowInEasing))
    }
    // Place the list so the held exercise's slot is under the finger, kept on screen when it fits.
    LaunchedEffect(overlayBounds) {
        if (overlayBounds == Rect.Zero || !state.listTop.isNaN()) return@LaunchedEffect
        state.rowHeight = rowHeightPx
        state.pitch = rowHeightPx + gapPx
        val listHeight = items.size * state.pitch
        val wanted = state.startPointerY - (from * state.pitch + rowHeightPx / 2f)
        val minTop = overlayBounds.top + edgePx
        val maxTop = overlayBounds.bottom - edgePx - listHeight
        state.listTop = if (maxTop >= minTop) wanted.coerceIn(minTop, maxTop) else wanted
    }
    // A list too long for the screen scrolls while the finger is held near the top or bottom edge.
    // Frames are only requested while that is happening, so a still hold costs nothing.
    LaunchedEffect(overlayBounds) {
        if (overlayBounds == Rect.Zero) return@LaunchedEffect
        val bounds = overlayBounds
        fun scrollRange(): ClosedFloatingPointRange<Float>? {
            if (state.listTop.isNaN()) return null
            val minTop = bounds.bottom - edgePx - items.size * state.pitch
            val maxTop = bounds.top + edgePx
            return if (minTop < maxTop) minTop..maxTop else null
        }
        snapshotFlow {
            val range = scrollRange()
            when {
                range == null -> 0f
                state.pointerY < bounds.top + edgePx && state.listTop < range.endInclusive -> 12f
                state.pointerY > bounds.bottom - edgePx && state.listTop > range.start -> -12f
                else -> 0f
            }
        }.collectLatest { step ->
            if (step == 0f) return@collectLatest
            while (isActive) {
                withFrameNanos { }
                val range = scrollRange() ?: break
                state.listTop = (state.listTop + step).coerceIn(range.start, range.endInclusive)
            }
        }
    }
    var lastTarget by remember { mutableStateOf(target) }
    LaunchedEffect(target) {
        if (target != lastTarget) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        lastTarget = target
    }

    val colors = MaterialTheme.colorScheme
    val p = shrink.value
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayBounds = it.boundsInWindow() }
            .background(colors.background.copy(alpha = 0.94f * p))
            .testTag("hold_reorder_layer")
    ) {
        Text(
            text = "Move to the new place, then let go",
            color = colors.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 16.dp)
                .alpha(p)
        )
        if (state.listTop.isNaN()) return@Box
        val others = items.filter { it.first != draggedId }
        others.forEachIndexed { i, (id, name) ->
            key(id) {
                val slot = if (i >= target) i + 1 else i
                val animatedSlot by animateFloatAsState(
                    targetValue = slot.toFloat(),
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "reorderSlot"
                )
                val y = state.listTop - overlayBounds.top + animatedSlot * state.pitch
                ReorderRow(
                    number = slot + 1,
                    name = name,
                    held = false,
                    modifier = Modifier
                        .offset { IntOffset(0, y.roundToInt()) }
                        .padding(horizontal = 20.dp)
                        .fillMaxWidth()
                        .height(with(density) { rowHeightPx.toDp() })
                        .graphicsLayer {
                            alpha = p
                            scaleX = 0.92f + 0.08f * p
                            scaleY = 0.92f + 0.08f * p
                        }
                        .testTag("hold_reorder_row_$id")
                )
            }
        }
        // The held exercise: shrinks from its card into a row centred under the finger.
        val heldName = items.getOrNull(from)?.second.orEmpty()
        val start = state.startBounds
        val follow = state.pointerY - state.startPointerY
        val endTop = state.pointerY - rowHeightPx / 2f
        val top = lerp(start.top + follow, endTop, p) - overlayBounds.top
        val height = lerp(start.height.coerceAtLeast(rowHeightPx), rowHeightPx, p)
        val sideStart = with(density) { 20.dp.toPx() }
        val left = lerp(start.left - overlayBounds.left, sideStart, p)
        val width = lerp(start.width, overlayBounds.width - 2 * sideStart, p).coerceAtLeast(1f)
        ReorderRow(
            number = target + 1,
            name = heldName,
            held = true,
            modifier = Modifier
                .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                .width(with(density) { width.toDp() })
                .height(with(density) { height.toDp() })
                .graphicsLayer {
                    scaleX = 1f + 0.03f * p
                    scaleY = 1f + 0.03f * p
                }
                .testTag("hold_reorder_held")
        )
    }
}

@Composable
private fun ReorderRow(number: Int, name: String, held: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .shadow(if (held) 12.dp else 0.dp, shape)
            .background(if (held) colors.surfaceVariant else colors.surface, shape)
            .border(BorderStroke(if (held) 1.5.dp else 1.dp, if (held) colors.secondary else colors.outlineVariant), shape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$number",
            color = if (held) colors.secondary else colors.onSurfaceVariant,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(26.dp)
        )
        Text(
            text = name,
            color = if (held) colors.secondary else colors.onSurface,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text("≡", color = if (held) colors.secondary else colors.onSurfaceVariant, fontSize = 16.sp)
    }
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
