// Ported from KernelSU Style UI Kit (7467e97), GPL-3.0. See THIRD_PARTY_NOTICES.txt.
package io.stari.monitor.next.ui.kit.miuix.animation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import android.os.SystemClock
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import io.stari.monitor.next.ui.kit.miuix.modifier.inspectDragGestures
import kotlin.math.abs

internal class DampedDragAnimation(
    private val animationScope: CoroutineScope,
    initialValue: Float,
    private val valueRange: ClosedRange<Float>,
    visibilityThreshold: Float,
    private val pressedScale: Float,
    private val animate: Boolean,
    private val animateGlass: Boolean,
    private val canDrag: DampedDragAnimation.(Offset) -> Boolean,
    private val onDragStopped: DampedDragAnimation.(cancelled: Boolean) -> Unit,
    private val onDrag: DampedDragAnimation.(Offset) -> Unit,
) {

    private val valueAnimationSpec =
        spring(1f, 1000f, visibilityThreshold)
    private val velocityAnimationSpec =
        spring(0.5f, 300f, visibilityThreshold * 10f)
    private val pressProgressAnimationSpec =
        spring(1f, 1000f, 0.001f)
    private val scaleXAnimationSpec =
        spring(0.6f, 250f, 0.001f)
    private val scaleYAnimationSpec =
        spring(0.7f, 250f, 0.001f)

    private val valueAnimation =
        Animatable(initialValue, visibilityThreshold)
    private val velocityAnimation =
        Animatable(0f, 5f)
    private val pressProgressAnimation =
        Animatable(0f, 0.001f)
    private val scaleXAnimation =
        Animatable(1f, 0.001f)
    private val scaleYAnimation =
        Animatable(1f, 0.001f)

    private var releaseJob: Job? = null

    private val velocityTracker = if (animateGlass) VelocityTracker() else null

    val value: Float get() = valueAnimation.value
    val targetValue: Float get() = valueAnimation.targetValue
    val pressProgress: Float get() = pressProgressAnimation.value
    val scaleX: Float get() = scaleXAnimation.value
    val scaleY: Float get() = scaleYAnimation.value
    val velocity: Float get() = velocityAnimation.value

    val modifier: Modifier = Modifier.pointerInput(this) {
        inspectDragGestures(
            onDragStart = { press() },
            onDragEnd = {
                onDragStopped(false)
                release()
            },
            onDragCancel = {
                onDragStopped(true)
                release()
            }
        ) { change, dragAmount ->
            val position = change.position
            val previousPosition = change.previousPosition

            val isInside = canDrag(position)
            val wasInside = canDrag(previousPosition)

            if (dragAmount.x != 0f && isInside && wasInside) {
                onDrag(dragAmount)
            }
        }
    }

    private fun press() {
        if (!animateGlass) return
        releaseJob?.cancel()
        velocityTracker?.resetTracking()
        animationScope.launch {
            launch { pressProgressAnimation.animateTo(1f, pressProgressAnimationSpec) }
            launch { scaleXAnimation.animateTo(pressedScale, scaleXAnimationSpec) }
            launch { scaleYAnimation.animateTo(pressedScale, scaleYAnimationSpec) }
        }
    }

    private fun release() {
        if (!animateGlass) return
        releaseJob?.cancel()
        releaseJob = animationScope.launch {
            awaitFrame()
            if (value != targetValue) {
                val threshold = (valueRange.endInclusive - valueRange.start) * 0.025f
                snapshotFlow { valueAnimation.value }
                    .filter { abs(it - valueAnimation.targetValue) < threshold }
                    .first()
            }
            launch { pressProgressAnimation.animateTo(0f, pressProgressAnimationSpec) }
            launch { scaleXAnimation.animateTo(1f, scaleXAnimationSpec) }
            launch { scaleYAnimation.animateTo(1f, scaleYAnimationSpec) }
        }
    }

    fun updateValue(value: Float) {
        val targetValue = value.coerceIn(valueRange)
        animationScope.launch {
            if (animate) valueAnimation.animateTo(targetValue, valueAnimationSpec) { updateVelocity() }
            else valueAnimation.snapTo(targetValue)
        }
    }

    fun settle(value: Float) {
        val target = value.coerceIn(valueRange)
        animationScope.launch {
            if (animate) {
                launch { valueAnimation.animateTo(target, valueAnimationSpec) }
                if (velocity != 0f) launch { velocityAnimation.animateTo(0f, velocityAnimationSpec) }
            } else {
                valueAnimation.snapTo(target)
            }
        }
    }

    fun select(value: Float) {
        if (this.value == value && targetValue == value) return
        press()
        settle(value)
        release()
    }

    private fun updateVelocity() {
        val tracker = velocityTracker ?: return
        tracker.addPosition(
            SystemClock.uptimeMillis(),
            Offset(value, 0f)
        )
        val targetVelocity = tracker.calculateVelocity().x / (valueRange.endInclusive - valueRange.start)
        animationScope.launch { velocityAnimation.animateTo(targetVelocity, velocityAnimationSpec) }
    }
}
