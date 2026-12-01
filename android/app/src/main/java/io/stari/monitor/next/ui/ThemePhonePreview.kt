// Phone previews adapted from KernelSU Style UI Kit (7467e97), GPL-3.0.
package io.stari.monitor.next.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.stari.monitor.next.R
import io.stari.monitor.next.ui.kit.FloatingBarInset
import io.stari.monitor.next.ui.kit.FloatingBarItemSpacing
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ThemePhonePreview(value: AppAppearance, dark: Boolean) {
    val material = value.uiStyle == AppUiStyle.MATERIAL
    val materialColors = MaterialTheme.colorScheme
    val miuix = MiuixTheme.colorScheme
    val background = when {
        material -> materialColors.background
        value.monetEnabled -> miuix.background
        else -> miuix.surface
    }
    val text = if (material) materialColors.onSurface else miuix.onBackground
    val accent = when {
        material -> materialColors.secondaryContainer
        value.monetEnabled -> miuix.secondaryContainer
        dark -> Color(0xFF1A3825)
        else -> Color(0xFFDFFAE4)
    }
    val card = when {
        material -> materialColors.surfaceContainerHighest
        value.monetEnabled -> miuix.surfaceContainerHighest
        else -> miuix.surfaceVariant
    }
    val outline = if (material) materialColors.outlineVariant else miuix.outline
    val shape = RoundedCornerShape(20.dp)
    val window = LocalWindowInfo.current.containerSize
    val ratio = if (material) .535f else
        (window.width.toFloat() / window.height.coerceAtLeast(1)).coerceIn(.4f, .535f)
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(top = if (material) 0.dp else 24.dp, bottom = if (material) 12.dp else 56.dp),
        contentAlignment = Alignment.Center,
    ) {
        val width = (maxWidth * if (material) .43f else .4f).coerceAtMost(160.dp)
        Column(
            Modifier.width(width).aspectRatio(ratio).clip(shape).background(background).border(1.dp, outline, shape),
        ) {
            Box(Modifier.fillMaxWidth().height(width * .30f).padding(start = 12.dp, bottom = 10.dp),
                contentAlignment = Alignment.BottomStart) {
                Text(stringResource(R.string.app_name), color = text, fontSize = if (material) 14.sp else 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val radius = if (material) 12.dp else 6.dp
                Box(Modifier.fillMaxWidth().height(width * if (material) .26f else .35f)
                    .background(accent, RoundedCornerShape(radius)))
                if (material) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        repeat(2) {
                            Box(Modifier.fillMaxWidth().height(width * .22f).background(card, RoundedCornerShape(radius)))
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(width * .28f).background(card, RoundedCornerShape(radius)))
                } else {
                    Box(Modifier.fillMaxWidth().height(width * .48f).background(card, RoundedCornerShape(radius)))
                    Box(Modifier.fillMaxWidth().height(width * .28f).background(card, RoundedCornerShape(radius)))
                }
            }
            if (value.floatingBottomBar) {
                FloatingPhoneBottomBar(value, width, Modifier.align(Alignment.CenterHorizontally))
            } else if (material) {
                Row(
                    Modifier.fillMaxWidth().height(40.dp).clearAndSetSemantics {}
                        .background(materialColors.surfaceContainer),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppTabs.forEachIndexed { index, label ->
                        val selected = index == 0
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.width(23.dp).height(13.dp).background(
                                    if (selected) materialColors.secondaryContainer else Color.Transparent,
                                    CircleShape,
                                ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(tabIcon(index, material = true, selected = selected), null, Modifier.size(11.dp),
                                    tint = if (selected) materialColors.onSecondaryContainer else materialColors.onSurfaceVariant)
                            }
                            if (selected || !value.activeLabelOnly) {
                                Text(label, color = materialColors.onSurfaceVariant, fontSize = 5.sp,
                                    lineHeight = 7.sp, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().height(36.dp).background(if (value.monetEnabled) miuix.surfaceContainer else miuix.surface),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(13.dp).background(miuix.primary, RoundedCornerShape(2.dp)))
                    Box(Modifier.size(13.dp).background(miuix.onBackground, RoundedCornerShape(2.dp)))
                }
            }
        }
    }
}

@Composable
private fun FloatingPhoneBottomBar(appearance: AppAppearance, previewWidth: Dp, modifier: Modifier) {
    val colors = MiuixTheme.colorScheme
    val accent = colors.primary
    val frosted = appearance.bottomBar == BottomBarStyle.FROSTED
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val scale = (previewWidth / windowWidth.coerceAtLeast(previewWidth)).coerceAtMost(.5f)
    Row(
        modifier
            .clearAndSetSemantics {}
            .padding(bottom = (appearance.bottomGap + 24).dp * scale)
            .width(appearance.bottomWidthDp.dp.coerceAtMost((windowWidth - 24.dp).coerceAtLeast(0.dp)) * scale)
            .height(appearance.bottomHeightDp.dp * scale)
            .background(colors.surfaceContainer.copy(alpha = if (frosted) .6f else 1f), CircleShape)
            .border(.5.dp, colors.onSurface.copy(alpha = .16f), CircleShape)
            .padding(FloatingBarInset * scale),
    ) {
        AppTabs.forEachIndexed { index, label ->
            val selected = index == 0
            val tint = if (selected) accent else colors.onSurface
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .background(if (selected) accent.copy(alpha = .15f) else Color.Transparent, CircleShape),
                verticalArrangement = Arrangement.spacedBy(FloatingBarItemSpacing * scale, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MiuixIcon(tabIcon(index, material = false), null, Modifier.size(24.dp * scale), tint = tint)
                if (selected || !appearance.activeLabelOnly) {
                    Text(label, color = tint, fontSize = 11.sp * scale, lineHeight = 14.sp * scale,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
