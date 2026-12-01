// Ported from KernelSU Style UI Kit (7467e97), GPL-3.0. See THIRD_PARTY_NOTICES.txt.
package io.stari.monitor.next.ui.kit.material

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

@Composable
internal fun KitSnackbarHost(hostState: SnackbarHostState, snackbar: @Composable (SnackbarData) -> Unit) {
    val swipeState = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(
        state = swipeState,
        backgroundContent = {},
        onDismiss = { hostState.currentSnackbarData?.dismiss() },
    ) {
        SnackbarHost(hostState, snackbar = snackbar)
    }
    LaunchedEffect(hostState.currentSnackbarData) {
        if (hostState.currentSnackbarData != null) swipeState.snapTo(SwipeToDismissBoxValue.Settled)
    }
}
