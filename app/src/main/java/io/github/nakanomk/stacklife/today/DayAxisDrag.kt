package io.github.nakanomk.stacklife.today

import android.view.MotionEvent
import androidx.compose.foundation.lazy.LazyListState
import io.github.nakanomk.stacklife.i18n.uiText
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.nakanomk.stacklife.planner.*
import kotlin.math.min
import kotlinx.coroutines.flow.collectLatest

internal data class SlotSource(val key: OccurrenceKey.Schedule, val durationMillis: Long, val originalStart: Long? = null,
    val owner: Owner? = null, val completed: Boolean = false)
internal data class SlotDrop(val interval: ExactInterval, val command: PlannerCommand)
internal data class TrayPickup(val task: TrayEntry, val bounds: Rect, val grabOffset: Offset, val sourceTray: Rect)
private sealed interface DropTarget {
    data class Axis(val slot: SlotDrop) : DropTarget
    data class Tray(val command: PlannerCommand.ReturnScheduledTaskToTray) : DropTarget
}
private sealed class Pickup(val source: SlotSource, val revision: Long) {
    class Move(source: SlotSource, revision: Long, val grabMillis: Long, val tray: TrayPickup?) : Pickup(source, revision)
    class End(source: SlotSource, revision: Long, val grabPixels: Float, val railX: Float) : Pickup(source, revision)
}
internal data class CheckedSlot(val slot: SlotDrop, val error: String?)

internal class AxisDrag(val scale: DayAxisScale, val scroll: ScrollState) {
    // A held pointer need not move when the IME or tray moves across it. Recheck
    // the snap and edge-scroll regions on placement changes during a drag.
    var viewport by mutableStateOf(Rect.Zero)
        private set
    // The wheel uses the clipped height, not the root-space origin that changes
    // on every frame of a horizontal page transition.
    val viewportHeight by derivedStateOf(structuralEqualityPolicy()) { viewport.height }
    private var viewportLayout: LayoutCoordinates? = null
    private var rootLayout: LayoutCoordinates? = null
    fun placeViewport(layout: LayoutCoordinates) {
        viewportLayout = layout
        rootLayout = layout.findRootCoordinates()
        viewport = layout.boundsInRoot()
    }
    var trayBounds by mutableStateOf(Rect.Zero)
    var addBounds by mutableStateOf(Rect.Zero)
    var trayAvailable by mutableStateOf(false)
    var collapsedTarget by mutableStateOf(false)
    var cornerRadius by mutableFloatStateOf(0f)
    var temporarilyOpen by mutableStateOf(false)
        private set
    private fun isOverTray(at: Offset): Boolean {
        val rect = trayBounds
        if (!viewport.contains(at) || !rect.contains(at) || addBounds.contains(at)) return false
        val r = minOf(cornerRadius, rect.width / 2f, rect.height / 2f)
        // Use the distance from the centre instead of constructing a clamp range:
        // the visible capsule can be fractionally smaller than a diameter mid-layout.
        val dx = (kotlin.math.abs(at.x - rect.center.x) - (rect.width / 2f - r)).coerceAtLeast(0f)
        val dy = (kotlin.math.abs(at.y - rect.center.y) - (rect.height / 2f - r)).coerceAtLeast(0f)
        return dx*dx + dy*dy <= r*r
    }
    private var pickup by mutableStateOf<Pickup?>(null)
    var pointer by mutableStateOf(Offset.Zero)
        private set
    val active get() = pickup != null
    val trayPickup get() = (pickup as? Pickup.Move)?.tray
    fun isDragging(key: OccurrenceKey) = pickup?.source?.key == key
    private val returnable: Pickup.Move? get() = (pickup as? Pickup.Move)?.takeIf {
        it.tray == null && it.source.owner != null && it.source.owner != Owner.REMOVED
    }
    val hoveringCollapsed by derivedStateOf { returnable != null && collapsedTarget && isOverTray(pointer) }
    fun expandForHover() { if (hoveringCollapsed) temporarilyOpen = true }
    val traySource by derivedStateOf { returnable?.source?.takeIf { trayAvailable && isOverTray(pointer) } }
    val resizeRailX get() = (pickup as? Pickup.End)?.railX
    var checked by mutableStateOf<CheckedSlot?>(null)
    var dropNotice by mutableStateOf<String?>(null)
    // Gestures arrive in the transformed card/handle's coordinates, then localToRoot maps them
    // into the same space as tray hit tests. Only the untransformed viewport feeds instantAt.
    private fun contentY(point: Offset): Float {
        val viewportCoords = viewportLayout ?: return Float.NaN
        val root = rootLayout ?: return Float.NaN
        if (!viewportCoords.isAttached || !root.isAttached) return Float.NaN
        return viewportCoords.localPositionOf(root, point).y + scroll.value
    }

    private fun accepts(at: Offset) = viewport.contains(at) && !trayBounds.contains(at) &&
        trayPickup?.sourceTray?.contains(at) != true && !addBounds.contains(at)

    private fun Rect.edgeBelow(at: Offset) =
        if (at.x >= left && at.x < right && at.y < top) top else viewport.bottom
    private fun Rect.edgeAbove(at: Offset) =
        if (at.x >= left && at.x < right && at.y >= bottom) bottom else viewport.top

    fun uncoveredBottom(at: Offset) = minOf(viewport.bottom, trayBounds.edgeBelow(at),
        minOf(addBounds.edgeBelow(at), trayPickup?.sourceTray?.edgeBelow(at) ?: viewport.bottom))

    fun edgeVelocity(edgePixels: Float, maxSpeed: Float): Float {
        if (!active || !accepts(pointer)) return 0f
        val top = maxOf(viewport.top, trayBounds.edgeAbove(pointer),
            maxOf(addBounds.edgeAbove(pointer), trayPickup?.sourceTray?.edgeAbove(pointer) ?: viewport.top))
        val bottom = uncoveredBottom(pointer)
        val edge = min(edgePixels, (bottom - top) / 4f)
        return when {
            edge <= 0f -> 0f
            pointer.y < top + edge -> -maxSpeed * (1f - (pointer.y - top) / edge)
            pointer.y > bottom - edge -> maxSpeed * (1f - (bottom - pointer.y) / edge)
            else -> 0f
        }
    }

    // Restrict invalidation (and domain previews) to distinct snapped instants, not pointer pixels.
    private val snapped by derivedStateOf {
        val session = pickup ?: return@derivedStateOf null
        val y = contentY(pointer)
        if (session.source.completed || !accepts(pointer) || !(y >= 0f && y < scale.height)) null
        else {
            val step = 5 * MINUTE_MS
            when (session) {
                is Pickup.Move -> {
                    val delta = scale.instantAt(y) - session.grabMillis - scale.day.startMillis
                    val millis = scale.day.startMillis + Math.floorDiv(delta + step / 2, step) * step
                    millis.takeIf { intersectsWindow(it, it + session.source.durationMillis, scale.day.startMillis, scale.day.endMillis) }
                }
                is Pickup.End -> {
                    val start = requireNotNull(session.source.originalStart)
                    val end = start + session.source.durationMillis
                    val endY = y + session.grabPixels
                    // Preserve an unsnapped original when the handle returns to its starting pixel.
                    if (kotlin.math.abs(scale.yAt(end) - endY) < 1f) end else {
                        // Snap relative to the original sub-minute offset.
                        val origin = scale.day.startMillis + Math.floorMod(start - scale.day.startMillis, MINUTE_MS)
                        val steps = Math.floorDiv(scale.instantAt(endY) - origin + step / 2, step)
                        origin + steps.coerceIn(0L, Math.floorDiv(scale.day.endMillis - origin, step)) * step
                    }
                }
            }
        }
    }
    val candidate by derivedStateOf {
        val session = pickup
        val millis = snapped
        if (session == null || millis == null) null else {
            val start = if (session is Pickup.End) requireNotNull(session.source.originalStart) else millis
            val end = if (session is Pickup.End) millis else start + session.source.durationMillis
            // Changing a span to a point is explicit in the editor, not an accidental resize.
            if (end < start || session is Pickup.End && end == start) null else {
                val interval = ExactInterval(start, end)
                val key = session.source.key
                SlotDrop(interval, if (session.trayTask() && key.originalDay == null) PlannerCommand.PlaceTask(key.scheduleId,start,scale.day.zone.id,
                    session.source.durationMillis,expectedRevision=session.revision) else if (key.originalDay == null) PlannerCommand.SetSchedule(key.scheduleId,
                    SchedulePattern.Once(interval), expectedRevision = session.revision)
                else PlannerCommand.SetOccurrenceOverride(key, EditScope.THIS, OccurrenceEdit.MoveThis(interval), expectedRevision = session.revision))
            }
        }
    }
    private fun Pickup.trayTask() = this is Pickup.Move && tray != null

    private val target by derivedStateOf {
        val back = traySource
        if (back != null) DropTarget.Tray(PlannerCommand.ReturnScheduledTaskToTray(back.key, requireNotNull(pickup).revision))
        else candidate?.let { DropTarget.Axis(it) }
    }

    fun start(source: SlotSource, at: Offset, revision: Long, tray: TrayPickup? = null) {
        val y = contentY(at)
        if (!y.isFinite()) return
        dropNotice = null
        checked = null
        pointer = at
        pickup = Pickup.Move(source, revision, source.originalStart?.let { scale.instantAt(y) - it } ?: 0L, tray)
    }

    fun startEnd(source: SlotSource, at: Offset, railX: Float, revision: Long) {
        val y = contentY(at)
        if (!y.isFinite()) return
        val end = requireNotNull(source.originalStart) + source.durationMillis
        dropNotice = null
        checked = null
        pointer = at
        pickup = Pickup.End(source, revision, scale.yAt(end) - y, railX)
    }
    fun move(to: Offset) { pointer = to }
    fun stop() { pickup = null; checked = null; temporarilyOpen = false }

    fun release(at: Offset, revision: Long, send: (PlannerCommand) -> Unit) {
        move(at)
        val y = contentY(at)
        if (!y.isFinite()) return
        val session = pickup ?: return
        if (session.revision != revision) {
            dropNotice = uiText("The schedule changed. Drag again.", "日程已更新，请重新拖动。")
            return
        }
        val command = when (val drop = target) {
            is DropTarget.Tray -> { send(drop.command); return }
            is DropTarget.Axis -> drop.slot
            null -> return
        }
        val original = session.source.originalStart
        when (session) {
            is Pickup.End -> if (command.interval.endMillis - command.interval.startMillis == session.source.durationMillis) return
            is Pickup.Move -> if (original != null &&
                (scale.instantAt(y) - session.grabMillis == original || command.interval.startMillis == original)) return
        }
        val error = checked?.takeIf { it.slot == command }?.error
        // If the finger lifted before the hover preview finished, submission still goes
        // through the exact same domain preview + revision-checked commit, never a blind write.
        if (error != null) dropNotice = error else send(command.command)
    }
}

internal fun Modifier.slotDrag(
    source: SlotSource, drag: AxisDrag, revision: Long, enabled: Boolean, send: (PlannerCommand) -> Unit,
): Modifier = composed {
    var layout by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val latestRevision by rememberUpdatedState(revision)
    val latestSend by rememberUpdatedState(send)
    onPlaced { layout = it }.pointerInput(source, drag, enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val base = latestRevision
            val held = singleLongPress(down) ?: return@awaitEachGesture
            val coords = layout?.takeIf { it.isAttached } ?: return@awaitEachGesture
            if (base != latestRevision) return@awaitEachGesture
            drag.start(source, coords.localToRoot(held.position), base)
            trackSlot(held.id, coords, drag, { latestRevision }, { latestSend(it) })
        }
    }
}

// BiliPai FavoriteDragSelection: acquire on the list, claim moves in Initial after the
// long press, and retain the original pointer until release even if its row is recycled.
internal fun Modifier.trayDrag(
    drag: AxisDrag, plan: DayPlan, tasks: List<TrayEntry>, enabled: Boolean, state: LazyListState,
    rows: Map<String, LayoutCoordinates>, send: (PlannerCommand) -> Unit,
): Modifier = composed {
    var layout by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val latestPlan by rememberUpdatedState(plan)
    val latestTasks by rememberUpdatedState(tasks)
    val latestSend by rememberUpdatedState(send)
    onPlaced { layout = it }.pointerInput(drag, enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val list = layout?.takeIf { it.isAttached } ?: return@awaitEachGesture
            val origin = list.localToRoot(down.position)
            val id = state.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                val coords = rows[item.key as? String ?: return@firstOrNull false]
                coords != null && coords.isAttached && coords.boundsInRoot().contains(origin)
            }?.key as? String ?: return@awaitEachGesture
            val row = rows[id] ?: return@awaitEachGesture
            val revision = latestPlan.revision
            val held = singleLongPress(down) ?: return@awaitEachGesture
            if (!list.isAttached || !row.isAttached || row !== rows[id] || latestPlan.revision != revision) return@awaitEachGesture
            val at = list.localToRoot(held.position)
            if (!row.boundsInRoot().contains(at)) return@awaitEachGesture
            val task = latestTasks.firstOrNull { it.id == id } ?: return@awaitEachGesture
            val bounds = Rect(row.localToRoot(Offset.Zero),
                row.localToRoot(Offset(row.size.width.toFloat(), row.size.height.toFloat())))
            drag.start(SlotSource(task.key, task.duration), at, revision,
                TrayPickup(task, bounds, at - bounds.topLeft, drag.trayBounds))
            trackSlot(held.id, list, drag, { latestPlan.revision }) { command ->
                if (latestTasks.any { it.id == id }) latestSend(command)
            }
        }
    }
}

// The stock detector permits a second finger to take over a long press. Scheduling is
// single-pointer only; neither a second contact nor a scrolling list may arm it.
private suspend fun AwaitPointerEventScope.singleLongPress(down: PointerInputChange): PointerInputChange? {
    if (currentEvent.multipleContacts()) return null
    var last = down
    val rejected = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.singleOrNull()
            if (event.multipleContacts() || change == null || change.id != down.id || !change.pressed ||
                change.isConsumed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
            last = change
            if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
        }
        true
    }
    return if (rejected == null) last else null
}

// Compose filters changes to this hit path; the Android contact count also catches a
// second finger landing on a sibling such as the dock.
private fun PointerEvent.multipleContacts() = changes.size != 1 || (motionEvent?.pointerCount ?: 1) != 1

/** Already selected: grab the endpoint on vertical slop, not a second long press.
 * Until then the surrounding day pager, scroll and accessible click remain available. */
internal fun Modifier.endDrag(
    source: SlotSource, drag: AxisDrag, revision: Long, enabled: Boolean, send: (PlannerCommand) -> Unit,
): Modifier = composed {
    var layout by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val latestRevision by rememberUpdatedState(revision)
    val latestSend by rememberUpdatedState(send)
    onPlaced { layout = it }.pointerInput(source, drag, enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val coords = layout?.takeIf { it.isAttached } ?: return@awaitEachGesture
            val start = coords.localToRoot(down.position)
            val base = latestRevision
            val slop = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                ?: return@awaitEachGesture
            if (slop.id != down.id || !coords.isAttached) return@awaitEachGesture
            drag.startEnd(source, start, coords.localToRoot(Offset(size.width / 2f, 0f)).x, base)
            drag.move(coords.localToRoot(slop.position))
            trackSlot(slop.id, coords, drag, { latestRevision }, { latestSend(it) })
        }
    }
}

private suspend fun AwaitPointerEventScope.trackSlot(
    id: PointerId, coords: LayoutCoordinates, drag: AxisDrag, revision: () -> Long, send: (PlannerCommand) -> Unit,
) {
    try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.motionEvent?.actionMasked == MotionEvent.ACTION_CANCEL) break
            if (event.multipleContacts()) {
                event.changes.forEach { it.consume() }
                break
            }
            val point = event.changes[0]
            if (point.id != id || point.isConsumed || !coords.isAttached) break
            val root = coords.localToRoot(point.position)
            point.consume()
            if (!point.pressed) {
                drag.release(root, revision(), send)
                break
            }
            drag.move(root)
        }
    } finally {
        drag.stop()
    }
}

@Composable
internal fun DragEffects(drag: AxisDrag, checkSlot: suspend (PlannerCommand) -> String?) {
    val latestCheck by rememberUpdatedState(checkSlot)
    LaunchedEffect(drag) {
        snapshotFlow { drag.hoveringCollapsed }.collectLatest { hovering ->
            if (hovering) { kotlinx.coroutines.delay(350L); drag.expandForHover() }
        }
    }
    val command = drag.candidate
    LaunchedEffect(drag, command) {
        if (command != null) drag.checked = CheckedSlot(command, latestCheck(command.command))
        else drag.checked = null
    }
    val density = LocalDensity.current
    val edgePixels = with(density) { 40.dp.toPx() }
    val maxSpeed = with(density) { 480.dp.toPx() }
    val velocity by remember(drag, edgePixels, maxSpeed) {
        derivedStateOf { drag.edgeVelocity(edgePixels, maxSpeed) }
    }
    val direction = velocity.compareTo(0f)
    LaunchedEffect(drag, direction) {
        if (direction == 0) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (if (direction < 0) drag.scroll.canScrollBackward else drag.scroll.canScrollForward) {
            val now = withFrameNanos { it }
            drag.scroll.scrollBy(velocity * ((now - last) / 1_000_000_000f).coerceAtMost(0.05f))
            last = now
        }
    }
}
