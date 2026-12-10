package io.stari.monitor.next.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal class MetricReorder(private val list: LazyListState, private val edge: Float) {
    private class Drag(val id: String, val origin: List<String>, val fixed: Set<String>, val firstIndex: Int, top: Float, val gripY: Float) {
        var top by mutableFloatStateOf(top)
    }

    private var drag by mutableStateOf<Drag?>(null)
    var order by mutableStateOf<List<String>?>(null)
        private set
    val draggedId get() = drag?.id
    val saving get() = order != null && drag == null

    fun translation(id: String): Float {
        val active = drag?.takeIf { it.id == id } ?: return 0f
        return itemOffset(id)?.let { active.top - it } ?: 0f
    }

    fun cancel() {
        if (drag != null) {
            drag = null
            order = null
        }
    }

    fun moveAccessible(
        ids: List<String>, fixed: Set<String>, id: String, direction: Int, save: (List<String>, () -> Unit) -> Unit
    ): Boolean {
        if (order != null) return false
        val from = ids.indexOf(id)
        if (from < 0 || id in fixed) return false
        val to = generateSequence(from + direction) { it + direction }
            .takeWhile { it in ids.indices }.firstOrNull { ids[it] !in fixed } ?: return false
        val next = move(ids, fixed, from, to)
        order = next
        save(next.filterNot { it in fixed }) { order = null }
        return true
    }

    fun Modifier.dragHandle(
        id: String, ids: () -> List<String>, fixedIds: () -> Set<String>, gripTop: () -> Float, haptic: HapticFeedback,
        onStart: () -> Unit, save: (List<String>, () -> Unit) -> Unit
    ) = pointerInput(this@MetricReorder, id) {
        detectDragGesturesAfterLongPress(
            onDragStart = { position ->
                val sequence = ids()
                val fixed = fixedIds()
                val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
                val index = sequence.indexOf(id)
                if (order == null && row != null && index >= 0 && id !in fixed) {
                    drag = Drag(id, sequence, fixed, row.index - index, row.offset.toFloat(), gripTop() + position.y)
                    order = sequence
                    onStart()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            },
            onDrag = { change, delta ->
                drag?.takeIf { it.id == id }?.let {
                    change.consume()
                    it.top += delta.y
                    updateOrder(it)
                }
            },
            onDragEnd = {
                val active = drag?.takeIf { it.id == id }
                if (active != null) updateOrder(active)
                val next = order
                if (active != null && next != null) {
                    if (next == active.origin) cancel() else {
                        drag = null
                        save(next.filterNot { it in active.fixed }) { order = null }
                    }
                }
            },
            onDragCancel = { if (drag?.id == id) cancel() }
        )
    }

    suspend fun trackDrag() = coroutineScope {
        val active = drag ?: return@coroutineScope
        launch {
            // A move changes the visible row offsets on the next layout pass.
            snapshotFlow { list.layoutInfo }.collect {
                if (drag === active) updateOrder(active)
            }
        }
        snapshotFlow { scrollSpeed(active) != 0f }.collectLatest { scrolling ->
            if (!scrolling) return@collectLatest
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val speed = scrollSpeed(active)
                val elapsed = ((now - last) / 1_000_000_000f).coerceAtMost(.05f)
                last = now
                if (speed != 0f) list.scrollBy(speed * edge * 9 * elapsed)
            }
        }
    }

    private fun scrollSpeed(active: Drag): Float {
        if (drag !== active) return 0f
        val sequence = order ?: return 0f
        val layout = list.layoutInfo
        val zone = edge.coerceAtMost((layout.viewportEndOffset - layout.viewportStartOffset) / 2f)
        if (zone <= 0f) return 0f
        val pointer = active.top + active.gripY
        val upper = layout.viewportStartOffset + zone
        val lower = layout.viewportEndOffset - zone
        return when {
            pointer < upper && sequence.first { it !in active.fixed } != active.id && list.canScrollBackward -> (pointer - upper) / zone
            pointer > lower && sequence.last { it !in active.fixed } != active.id && list.canScrollForward -> (pointer - lower) / zone
            else -> 0f
        }.coerceIn(-1f, 1f)
    }

    private fun itemOffset(id: String) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.offset

    private fun updateOrder(active: Drag) {
        val sequence = order ?: return
        val from = sequence.indexOf(active.id)
        val visible = list.layoutInfo.visibleItemsInfo
        val row = visible.firstOrNull { it.key == active.id } ?: return
        // Wait for the previous move to be placed before comparing its neighbors.
        if (row.index != active.firstIndex + from) return
        val direction = if (active.top < row.offset) -1 else 1
        val probe = active.top + active.gripY
        val target = visible.asSequence()
            .filter { sequence.getOrNull(it.index - active.firstIndex) == it.key }
            .filter { it.key !in active.fixed }
            .filter { (it.index - row.index) * direction > 0 }
            .filter { (probe - (it.offset + it.size / 2f)) * direction >= 0f }
            .maxByOrNull { it.index * direction } ?: return
        val to = target.index - active.firstIndex
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        order = move(sequence, active.fixed, from, to)
    }

    private fun move(ids: List<String>, fixed: Set<String>, from: Int, to: Int): List<String> {
        val slots = ids.indices.filter { ids[it] !in fixed }
        val movable = slots.map { ids[it] }.toMutableList()
        val id = movable.removeAt(slots.indexOf(from))
        movable.add(slots.indexOf(to), id)
        return ids.toMutableList().apply {
            slots.forEachIndexed { index, slot -> this[slot] = movable[index] }
        }
    }
}
