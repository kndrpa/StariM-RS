package io.stari.monitor.next.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card as MaterialCard
import androidx.compose.material3.CardDefaults as MaterialCardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text as MaterialText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.window.WindowDialog as MiuixWindowDialog

internal val LocalAppUiStyle = staticCompositionLocalOf { AppUiStyle.MIUIX }
internal val LocalAppDark = staticCompositionLocalOf { false }
internal val LocalAppHaptics = staticCompositionLocalOf { false }

@Composable
internal fun appSecondaryTextColor(): Color =
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.colorScheme.onSurfaceVariant
    else MiuixTheme.colorScheme.onSurfaceContainerVariant

@Composable
internal fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
) {
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        MaterialText(text, modifier, color = color, fontSize = fontSize, fontWeight = fontWeight,
            lineHeight = lineHeight, maxLines = maxLines, overflow = overflow, softWrap = softWrap)
    } else {
        MiuixText(text, modifier, color = color, fontSize = fontSize, fontWeight = fontWeight,
            lineHeight = lineHeight, maxLines = maxLines, overflow = overflow, softWrap = softWrap)
    }
}

@Composable
internal fun Card(
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = PaddingValues(0.dp),
    color: Color = Color.Unspecified,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        MaterialCard(
            modifier = modifier,
            shape = MaterialTheme.shapes.large,
            colors = MaterialCardDefaults.cardColors(
                containerColor = if (color == Color.Unspecified) MaterialTheme.colorScheme.surfaceContainerLow else color,
            ),
        ) {
            Column(Modifier.padding(insideMargin), content = content)
        }
    } else {
        val colors = if (color == Color.Unspecified) MiuixCardDefaults.defaultColors()
            else MiuixCardDefaults.defaultColors(color = color)
        MiuixCard(modifier = modifier, insideMargin = insideMargin, colors = colors, content = content)
    }
}

@Composable
internal fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        FilledTonalButton(onClick, modifier, enabled = enabled) { content() }
    } else {
        MiuixButton(onClick = onClick, modifier = modifier, enabled = enabled) { content() }
    }
}

@Composable
internal fun TextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        OutlinedTextField(value, onValueChange, modifier, enabled = enabled, label = { MaterialText(label) },
            singleLine = singleLine, keyboardOptions = keyboardOptions)
    } else {
        MiuixTextField(value, onValueChange, modifier = modifier, label = label, enabled = enabled,
            singleLine = singleLine, keyboardOptions = keyboardOptions)
    }
}

@Composable
internal fun WindowDialog(
    show: Boolean,
    title: String,
    summary: String? = null,
    onDismissRequest: () -> Unit,
    confirmText: String? = null,
    confirmEnabled: Boolean = true,
    dismissText: String = "取消",
    dismissEnabled: Boolean = true,
    onConfirm: () -> Unit = onDismissRequest,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val dismiss = { if (dismissEnabled) onDismissRequest() }
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        if (show) {
            val body: (@Composable () -> Unit)? = if (summary == null && content == null) null else {
                {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (summary != null) MaterialText(summary)
                        content?.invoke(this)
                    }
                }
            }
            AlertDialog(
                onDismissRequest = dismiss,
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                properties = DialogProperties(decorFitsSystemWindows = false),
                title = { MaterialText(title) },
                shape = MaterialTheme.shapes.extraLarge,
                text = body,
                confirmButton = {
                    TextButton(confirmText ?: dismissText, if (confirmText == null) dismiss else onConfirm,
                        enabled = if (confirmText == null) dismissEnabled else confirmEnabled)
                },
                dismissButton = if (confirmText == null) null else {
                    { TextButton(dismissText, dismiss, enabled = dismissEnabled) }
                },
            )
        }
    } else {
        MiuixWindowDialog(show = show, title = title, summary = summary, onDismissRequest = dismiss) {
            val dialogDismiss = LocalDismissState.current
            val playClick = LocalClickSound.current
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content?.invoke(this)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    TextButton(dismissText, dialogDismiss ?: dismiss, Modifier.weight(1f), enabled = dismissEnabled)
                    if (confirmText != null) {
                        MiuixTextButton(
                            text = confirmText, onClick = { playClick(); onConfirm() },
                            modifier = Modifier.weight(1f), enabled = confirmEnabled,
                            colors = MiuixButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }
    }
}
