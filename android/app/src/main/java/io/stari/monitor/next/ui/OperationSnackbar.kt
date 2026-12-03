package io.stari.monitor.next.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface as MaterialSurface
import androidx.compose.material3.Text as MaterialText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.stari.monitor.next.ui.kit.material.KitSwipeToDismissSnackbar
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val OUTLINE_ALPHA_SCALE = .35f

@Composable
internal fun OperationSnackbarHost(
    messages: Flow<String>,
    bottomBarHeight: Int,
    backdrop: LayerBackdrop?,
    onVisibilityChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val material = LocalAppUiStyle.current == AppUiStyle.MATERIAL
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hostState = remember { SnackbarHostState() }
    val setVisible by rememberUpdatedState(onVisibilityChanged)
    LaunchedEffect(messages, material, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            messages.collectLatest { message ->
                if (!material) setVisible(true)
                try {
                    hostState.showSnackbar(message, duration = SnackbarDuration.Indefinite)
                } finally {
                    if (!material) setVisible(false)
                }
            }
        }
    }

    val bottomInsets = appBottomInsets().union(WindowInsets.systemGestures).union(WindowInsets.ime)
        .only(WindowInsetsSides.Bottom).union(WindowInsets(bottom = bottomBarHeight))
    // Leave 8 dp to the navigation or inset anchor after the surface padding.
    val placement = modifier.windowInsetsPadding(bottomInsets)
        .offset(y = 4.dp)
        .widthIn(max = 304.dp)
    Box(placement) {
        // Miuix's scrollable host clips the message as it moves outside the viewport.
        SnackbarHost(hostState) { data ->
            Box(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                KitSwipeToDismissSnackbar(onDismiss = { data.dismiss() }) {
                    if (material) {
                        val colors = MaterialTheme.colorScheme
                        val outline = colors.outlineVariant
                        MaterialSurface(
                            shape = RoundedCornerShape(24.dp),
                            color = colors.surfaceContainerHigh,
                            contentColor = colors.onSurface,
                            border = BorderStroke(1.dp, outline.copy(alpha = outline.alpha * OUTLINE_ALPHA_SCALE)),
                        ) {
                            MaterialText(
                                text = data.visuals.message,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            )
                        }
                    } else {
                        MiuixSnackbarMessage(data.visuals.message, backdrop)
                    }
                }
            }
        }
    }
}

@Composable
private fun MiuixSnackbarMessage(message: String, backdrop: LayerBackdrop?) {
    val colors = MiuixTheme.colorScheme
    val outline = colors.outline
    val tint = lerp(colors.surfaceContainer, Color.Black, .03f)
    val surface = if (backdrop == null) {
        Modifier.background(tint)
    } else {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { CircleShape },
            effects = {
                blur(4.dp.toPx(), 4.dp.toPx())
            },
            onDrawSurface = { drawRect(tint.copy(alpha = .52f)) },
        )
    }
    MiuixText(
        text = message,
        color = colors.onSurface,
        style = MiuixTheme.textStyles.body2,
        modifier = Modifier.clip(CircleShape)
            .then(surface)
            .border(1.dp, outline.copy(alpha = outline.alpha * OUTLINE_ALPHA_SCALE), CircleShape)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 16.dp, vertical = 9.dp),
    )
}
