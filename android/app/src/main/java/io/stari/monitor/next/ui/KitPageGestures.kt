// Adapted from Miuix PagerGestureUtils.kt for KernelSU Style UI Kit's pager modes.
// Copyright 2026, compose-miuix-ui contributors
// SPDX-License-Identifier: Apache-2.0

package io.stari.monitor.next.ui

import androidx.compose.animation.core.animate
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.pageLeft
import androidx.compose.ui.semantics.pageRight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastFirstOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.time.Duration.Companion.milliseconds
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.springAnimateToPage

@Composable
internal fun Modifier.kitPageGestures(
    pagerState: PagerState,
    mode: PageGesture?,
    canPage: () -> Boolean,
): Modifier = when (mode) {
    PageGesture.CROSS_AXIS -> then(PagerSwipeElement(pagerState, canPage))
    PageGesture.IOS -> haltChildFling(remember { PagerFlingTrackerConnection() }, canPage)
    else -> this
}

private suspend fun PagerState.animateToPage(
    scrollScope: ScrollScope,
    target: Int,
    initialVelocity: Float = 0f,
) = with(scrollScope) {
    if (pageCount == 0) return@with
    val destination = target.coerceIn(0, pageCount - 1)
    val pageSize = layoutInfo.pageSize + layoutInfo.pageSpacing
    updateTargetPage(destination)
    if (pageSize > 0) {
        val distance = (destination - currentPage - currentPageOffsetFraction) * pageSize
        var previousValue = 0f
        animate(
            initialValue = 0f,
            targetValue = distance,
            initialVelocity = initialVelocity,
            animationSpec = PagerNavigationSpringSpec,
        ) { currentValue, _ ->
            previousValue += scrollBy(currentValue - previousValue)
        }
    }
    // Complete within this mutation so cancellation cannot snap a newer gesture to an old target.
    if (pageCount > 0) updateCurrentPage(destination.coerceAtMost(pageCount - 1))
}

private data class PagerSwipeElement(
    val pagerState: PagerState,
    val canPage: () -> Boolean,
) : ModifierNodeElement<PagerSwipeNode>() {
    override fun create(): PagerSwipeNode = PagerSwipeNode(pagerState, canPage)

    override fun update(node: PagerSwipeNode) {
        node.update(pagerState, canPage)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "crossAxisPageGestures"
        properties["pagerState"] = pagerState
    }
}

private sealed interface PagerDragEvent {
    data class Delta(val value: Float) : PagerDragEvent
    data class End(val velocity: Float) : PagerDragEvent
}

private class PagerSwipeNode(
    var pagerState: PagerState,
    var canPage: () -> Boolean,
) : DelegatingNode(),
    CompositionLocalConsumerModifierNode,
    SemanticsModifierNode,
    PointerInputModifierNode {
    private var motionJob: Job? = null
    private var nonTouchEvents: Channel<PagerDragEvent>? = null
    private var wheelEndJob: Job? = null
    private val pointerNode = delegate(
        SuspendingPointerInputModifierNode {
            val velocityTracker = VelocityTracker()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                if (!canPage()) {
                    if (motionJob?.isActive == true) {
                        finishNonTouchInput()
                        motionJob?.cancel()
                        val state = pagerState
                        motionJob = coroutineScope.launch {
                            state.scrollToPage(state.currentPage)
                        }
                    }
                    return@awaitEachGesture
                }
                val state = pagerState
                val scrollSign = scrollSign()
                finishNonTouchInput()
                var events = if (motionJob?.isActive == true) startMotion(state) else null

                var pointerId = down.id
                var accumulated = Offset.Zero
                var dragging = false
                var ended = false
                velocityTracker.resetTracking()
                velocityTracker.addPointerInputChange(down)
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (!canPage()) break
                        val change = event.changes.fastFirstOrNull { it.id == pointerId } ?: break
                        if (change.isConsumed) break
                        if (!change.pressed) {
                            val replacement = event.changes.fastFirstOrNull { it.pressed }
                            if (replacement != null) {
                                pointerId = replacement.id
                                velocityTracker.resetTracking()
                                velocityTracker.addPointerInputChange(replacement)
                                continue
                            }
                            velocityTracker.addPointerInputChange(change)
                            val velocity = if (dragging) {
                                change.consume()
                                velocityTracker.calculateVelocity(
                                    Velocity(viewConfiguration.maximumFlingVelocity, viewConfiguration.maximumFlingVelocity),
                                ).x * scrollSign
                            } else {
                                0f
                            }
                            events?.trySend(PagerDragEvent.End(velocity))
                            ended = true
                            break
                        }

                        velocityTracker.addPointerInputChange(change)
                        val delta = change.position - change.previousPosition
                        accumulated += delta
                        if (!dragging) {
                            val x = abs(accumulated.x)
                            val y = abs(accumulated.y)
                            if (x > viewConfiguration.touchSlop && x > y) {
                                dragging = true
                                val dragEvents = events ?: startMotion(state).also { events = it }
                                change.consume()
                                // Keep the first drag frame's movement beyond slop.
                                val overSlop = accumulated.x - sign(accumulated.x) * viewConfiguration.touchSlop
                                dragEvents.trySend(PagerDragEvent.Delta(overSlop * scrollSign))
                            } else if (y > viewConfiguration.touchSlop) {
                                // Yield to the child; finally settles the pager.
                                break
                            }
                        } else {
                            change.consume()
                            events?.trySend(PagerDragEvent.Delta(delta.x * scrollSign))
                        }
                    }
                } finally {
                    if (!ended) events?.trySend(PagerDragEvent.End(0f))
                    events?.close()
                }
            }
        },
    )

    private fun scrollSign(): Float = if (
        (currentValueOf(LocalLayoutDirection) == LayoutDirection.Rtl) xor pagerState.layoutInfo.reverseLayout
    ) {
        1f
    } else {
        -1f
    }

    private fun startMotion(state: PagerState = pagerState): Channel<PagerDragEvent> {
        val minimumVelocity = with(currentValueOf(LocalDensity)) { 400.dp.toPx() }
        val events = Channel<PagerDragEvent>(Channel.UNLIMITED)
        motionJob?.cancel()
        motionJob = coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                state.scroll(MutatePriority.UserInput) {
                    // Keep drag and settling under one mutation so new input cancels them together.
                    for (event in events) {
                        when (event) {
                            is PagerDragEvent.Delta -> scrollBy(event.value)

                            is PagerDragEvent.End -> {
                                val position = state.currentPage + state.currentPageOffsetFraction
                                val target = when {
                                    event.velocity > minimumVelocity -> ceil(position).toInt()
                                    event.velocity < -minimumVelocity -> floor(position).toInt()
                                    else -> position.roundToInt()
                                }
                                state.animateToPage(this, target, event.velocity)
                                break
                            }
                        }
                    }
                }
            } finally {
                events.cancel()
            }
        }
        return events
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        pointerNode.onPointerEvent(pointerEvent, pass, bounds)
        if (pass != PointerEventPass.Main) return
        // Handle wheel/trackpad input after children, since native pager input is disabled.
        val isWheel = pointerEvent.type == PointerEventType.Scroll
        val isPan = pointerEvent.type == PointerEventType.PanMove
        if (pointerEvent.type == PointerEventType.PanEnd) {
            finishNonTouchInput()
            return
        }
        if ((!isWheel && !isPan) || !canPage()) return
        var delta = Offset.Zero
        for (change in pointerEvent.changes) {
            if (change.isConsumed) return
            delta += if (isWheel) change.scrollDelta else change.panOffset
        }
        if (delta.x == 0f || abs(delta.x) <= abs(delta.y)) return
        val scale = if (isWheel) with(currentValueOf(LocalDensity)) { 48.dp.toPx() } else 1f
        val events = if (motionJob?.isActive == true) nonTouchEvents else null
        val activeEvents = events ?: startMotion().also { nonTouchEvents = it }
        activeEvents.trySend(PagerDragEvent.Delta(-delta.x * scale * scrollSign()))
        pointerEvent.changes.forEach { it.consume() }
        if (isWheel) {
            wheelEndJob?.cancel()
            wheelEndJob = coroutineScope.launch {
                delay(120.milliseconds)
                finishNonTouchInput()
            }
        }
    }

    override fun onCancelPointerInput() {
        pointerNode.onCancelPointerInput()
        finishNonTouchInput()
    }

    private fun finishNonTouchInput() {
        wheelEndJob?.cancel()
        wheelEndJob = null
        nonTouchEvents?.let {
            it.trySend(PagerDragEvent.End(0f))
            it.close()
        }
        nonTouchEvents = null
    }

    override fun onDetach() {
        finishNonTouchInput()
        motionJob?.cancel()
        motionJob = null
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        pageLeft { navigateBy(scrollSign().toInt()) }
        pageRight { navigateBy(-scrollSign().toInt()) }
    }

    private fun navigateBy(pages: Int): Boolean {
        val target = pagerState.currentPage + pages
        if (target !in 0 until pagerState.pageCount) return false
        finishNonTouchInput()
        motionJob?.cancel()
        motionJob = coroutineScope.launch { pagerState.springAnimateToPage(target) }
        return true
    }

    fun update(state: PagerState, canPage: () -> Boolean) {
        this.canPage = canPage
        if (pagerState != state) {
            finishNonTouchInput()
            motionJob?.cancel()
            pagerState = state
            pointerNode.resetPointerInputHandler()
        }
    }
}

private class PagerFlingTrackerConnection : NestedScrollConnection {
    var isChildFlinging = false
        private set

    var haltFling = false

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y != 0f) {
            // A new drag supersedes the pending halt.
            haltFling = false
            isChildFlinging = false
        } else if (source == NestedScrollSource.SideEffect && available.y != 0f && isChildFlinging && haltFling) {
            isChildFlinging = false
            // Cancel the fling; consuming its delta would only hide a frame.
            throw CancellationException("Child fling halted by pager gesture")
        }
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        // The pending halt applies only to the previous fling.
        haltFling = false
        isChildFlinging = available.y != 0f
        return Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        // Keep halted momentum from reaching an ancestor.
        val haltedVelocity = if (haltFling) Velocity(0f, available.y) else Velocity.Zero
        isChildFlinging = false
        haltFling = false
        return haltedVelocity
    }
}

private fun Modifier.haltChildFling(
    flingTracker: PagerFlingTrackerConnection,
    canPage: () -> Boolean,
): Modifier =
    nestedScroll(flingTracker).pointerInput(flingTracker, canPage) {
        val touchSlop = viewConfiguration.touchSlop

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            if (!canPage()) return@awaitEachGesture
            val downPos = down.position
            val hadMomentum = flingTracker.isChildFlinging
            if (!hadMomentum) {
                return@awaitEachGesture
            }

            flingTracker.haltFling = true
            var isHalting = false

            while (true) {
                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                if (!canPage()) break
                val change = event.changes.fastFirstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break

                val totalDx = abs(change.position.x - downPos.x)
                val totalDy = abs(change.position.y - downPos.y)

                if (!isHalting && totalDx > touchSlop && totalDx > totalDy * 2f) {
                    isHalting = true
                }

                if (isHalting) {
                    change.consume()
                } else if (totalDy > touchSlop && totalDy > totalDx) {
                    flingTracker.haltFling = false
                    break
                }
            }
        }
    }
