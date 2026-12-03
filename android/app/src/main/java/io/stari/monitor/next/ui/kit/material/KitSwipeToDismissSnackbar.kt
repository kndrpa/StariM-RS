// Ported from KernelSU Style UI Kit (7467e97), GPL-3.0. See THIRD_PARTY_NOTICES.txt.
package io.stari.monitor.next.ui.kit.material

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

private const val SNACKBAR_DISMISS_DELAY_MS = 3_000L

@Composable
internal fun KitSwipeToDismissSnackbar(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    SwipeToDismissBox(
        state = rememberSwipeToDismissBoxState(),
        modifier = Modifier.autoDismissSnackbar { onDismiss() },
        backgroundContent = {},
        onDismiss = { onDismiss() },
    ) {
        content()
    }
}

@Composable
private fun Modifier.autoDismissSnackbar(onDismiss: () -> Unit): Modifier {
    val dismiss by rememberUpdatedState(onDismiss)
    val releasedAt = remember { MutableStateFlow<Long?>(SystemClock.uptimeMillis()) }
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        SNACKBAR_DISMISS_DELAY_MS,
        containsText = true,
    ) ?: SNACKBAR_DISMISS_DELAY_MS
    LaunchedEffect(timeout) {
        releasedAt.collectLatest { since ->
            if (since != null) {
                delay(timeout - (SystemClock.uptimeMillis() - since))
                if (releasedAt.value == since) dismiss()
            }
        }
    }

    return pointerInput(releasedAt) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            releasedAt.value = null
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                releasedAt.value = SystemClock.uptimeMillis()
            }
        }
    }
}
