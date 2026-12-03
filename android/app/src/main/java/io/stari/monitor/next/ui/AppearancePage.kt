package io.stari.monitor.next.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuOpen
import androidx.compose.material.icons.automirrored.rounded.ShortText
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.CallToAction
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MotionPhotosOn
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Start
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider

private val scaleRange = 85..115

@Composable
internal fun AppearancePage(value: AppAppearance, dark: Boolean, onChange: (AppAppearance) -> Unit) {
    val material = value.uiStyle == AppUiStyle.MATERIAL
    val floating = value.floatingBottomBar
    var scale by remember(value.scale) { mutableFloatStateOf(value.scale.toFloat()) }
    var scaleDialog by rememberSaveable { mutableStateOf(false) }
    var bottomSize by rememberSaveable { mutableStateOf(false) }
    var reset by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.appPageScroll(),
        contentPadding = preferenceListPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        overscrollEffect = appOverscrollEffect(),
    ) {
        item {
            ThemePaletteControls(value, dark, onChange)
        }
        if (!material) {
            item {
                PreferenceGroup {
                    switch("模糊", value.blurTop, summary = "顶栏和贴底底栏的背景模糊", icon = Icons.Rounded.BlurOn) {
                        onChange(value.copy(blurTop = it))
                    }
                    switch("悬浮底栏", floating, summary = "底栏与屏幕边缘留出间距",
                        icon = Icons.Rounded.CallToAction) { enabled ->
                        onChange(value.copy(bottomBar = if (enabled) BottomBarStyle.FROSTED else BottomBarStyle.DOCKED))
                    }
                    animatedMiuix(floating) {
                        switch("液态玻璃", value.bottomBar == BottomBarStyle.FROSTED,
                            summary = "悬浮底栏显示玻璃效果", icon = Icons.Rounded.WaterDrop) { enabled ->
                            onChange(value.copy(bottomBar = if (enabled) BottomBarStyle.FROSTED else BottomBarStyle.FLOATING))
                        }
                    }
                }
            }
        }
        item {
            PreferenceGroup {
                if (Build.VERSION.SDK_INT >= 34) {
                    switch("预测性返回手势", value.predictiveBack,
                        summary = "系统返回手势支持时，滑动中预览上一页", icon = Icons.AutoMirrored.Rounded.MenuOpen) {
                        onChange(value.copy(predictiveBack = it))
                    }
                }
                switch("横移返回手势", value.swipeDismiss,
                    summary = "在页面内横移返回上一页，方向随界面语言", icon = Icons.Rounded.Swipe) {
                    onChange(value.copy(swipeDismiss = it))
                }
                choice("页面切换手势", PageGesture.entries.map { it.label }, value.pageGesture.ordinal,
                    icon = Icons.Rounded.ViewCarousel) {
                    onChange(value.copy(pageGesture = PageGesture.entries[it]))
                }
                arrow("界面缩放", icon = Icons.Rounded.AspectRatio, detail = "${scale.roundToInt()}%") {
                    scaleDialog = true
                }
                item {
                    val modifier = Modifier.fillMaxWidth()
                    val finish = { onChange(value.copy(scale = scale.roundToInt())) }
                    val range = scaleRange.first.toFloat()..scaleRange.last.toFloat()
                    if (material) {
                        MaterialSettingsSlider(scale, { scale = it }, modifier, onValueChangeFinished = finish,
                            valueRange = range, steps = 5)
                    } else {
                        MiuixSlider(scale, { scale = it }, modifier, onValueChangeFinished = finish,
                            valueRange = range, showKeyPoints = true,
                            keyPoints = listOf(85f, 90f, 100f, 110f, 115f), magnetThreshold = 1f)
                    }
                }
            }
        }
        item {
            PreferenceGroup(title = "更多外观") {
                choice("页面动画", AppMotion.entries.map { it.label }, value.motion.ordinal,
                    icon = Icons.Rounded.MotionPhotosOn) { onChange(value.copy(motion = AppMotion.entries[it])) }
                switch("拖动底栏切页", value.dragBar, icon = Icons.Rounded.Swipe) {
                    onChange(value.copy(dragBar = it))
                }
                switch("仅显示当前页标签", value.activeLabelOnly, icon = Icons.AutoMirrored.Rounded.ShortText) {
                    onChange(value.copy(activeLabelOnly = it))
                }
                switch("滚动时收起大标题", value.collapseTop, icon = Icons.Rounded.Layers) {
                    onChange(value.copy(collapseTop = it))
                }
                if (floating) {
                    arrow("底栏尺寸", icon = Icons.Rounded.AspectRatio) { bottomSize = true }
                }
                switch("启动时打开上次页面", value.rememberPage, icon = Icons.Rounded.Start) {
                    onChange(value.copy(rememberPage = it))
                }
            }
        }
        item {
            PreferenceGroup(title = "反馈") {
                switch("点击音效", value.sounds, icon = Icons.AutoMirrored.Rounded.VolumeUp) { onChange(value.copy(sounds = it)) }
                switch("触感反馈", value.haptics, icon = Icons.Rounded.Vibration) { onChange(value.copy(haptics = it)) }
            }
        }
        item {
            PreferenceGroup {
                arrow("恢复默认外观", icon = Icons.Rounded.RestartAlt) { reset = true }
            }
        }
    }
    ScaleDialog(scaleDialog, value.scale, onDismiss = { scaleDialog = false }) { onChange(value.copy(scale = it)) }
    val canResetBottomSize = value.bottomWidthDp != AppAppearance.DEFAULT_BOTTOM_WIDTH ||
        value.bottomHeightDp != AppAppearance.DEFAULT_BOTTOM_HEIGHT ||
        value.bottomGap != AppAppearance.DEFAULT_BOTTOM_GAP
    WindowDialog(
        show = bottomSize && floating,
        title = "底栏尺寸",
        dismissText = "完成",
        onDismissRequest = { bottomSize = false },
        confirmText = "重置尺寸",
        confirmEnabled = canResetBottomSize,
        onConfirm = {
            onChange(value.copy(
                bottomWidthDp = AppAppearance.DEFAULT_BOTTOM_WIDTH,
                bottomHeightDp = AppAppearance.DEFAULT_BOTTOM_HEIGHT,
                bottomGap = AppAppearance.DEFAULT_BOTTOM_GAP,
            ))
        },
    ) {
        AppearanceSlider("底栏宽度", value.bottomWidthDp, AppAppearance.BOTTOM_WIDTH_RANGE, "dp") {
            onChange(value.copy(bottomWidthDp = it))
        }
        AppearanceSlider("底栏高度", value.bottomHeightDp, AppAppearance.BOTTOM_HEIGHT_RANGE, "dp") {
            onChange(value.copy(bottomHeightDp = it))
        }
        AppearanceSlider("离底距离", value.bottomGap, 0..24, "dp") { onChange(value.copy(bottomGap = it)) }
    }
    WindowDialog(
        show = reset,
        title = "恢复默认外观？",
        onDismissRequest = { reset = false },
        confirmText = "恢复默认",
        onConfirm = { reset = false; onChange(AppAppearance()) },
    )
}

@Composable
private fun ScaleDialog(show: Boolean, scale: Int, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    if (!show) return
    var draft by rememberSaveable(scale) { mutableStateOf(scale.toString()) }
    val valid = draft.toIntOrNull()?.takeIf { it in scaleRange }
    WindowDialog(
        show = true, title = "界面缩放", summary = "范围 85～115%", onDismissRequest = onDismiss,
        confirmText = "应用", confirmEnabled = valid != null,
        onConfirm = { valid?.let(onApply); onDismiss() },
    ) {
        TextField(
            value = draft,
            onValueChange = { draft = it.take(3) },
            label = "缩放（%）",
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
}

@Composable
private fun AppearanceSlider(title: String, value: Int, range: IntRange, suffix: String, onChange: (Int) -> Unit) {
    SliderField(title, value.toFloat(), true, range.first.toFloat(), range.last.toFloat(),
        suffix = suffix, onPreview = {}, onCancel = {}, onChange = { onChange(it.roundToInt()) })
}

@Composable
internal fun HomeLayoutPage(value: HomeLayout, onChange: (HomeLayout) -> Unit) {
    var reset by rememberSaveable { mutableStateOf(false) }
    val playClick = LocalClickSound.current
    LazyColumn(
        modifier = Modifier.appPageScroll(), contentPadding = preferenceListPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp), overscrollEffect = appOverscrollEffect(),
    ) {
        item {
            PreferenceGroup {
                switch("紧凑布局", value.compact, icon = Icons.Rounded.AspectRatio) {
                    onChange(value.copy(compact = it))
                }
            }
        }
        itemsIndexed(value.order, key = { _, card -> card.name }) { index, card ->
            Card(Modifier.fillMaxWidth().animateItem()) {
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        SwitchPreference(card.label, card !in value.hidden, onCheckedChange = { visible ->
                            onChange(value.copy(hidden = if (visible) value.hidden - card else value.hidden + card))
                        })
                    }
                    IconButton(onClick = { playClick(); onChange(value.move(card, -1)) }, enabled = index > 0) {
                        Icon(Icons.Rounded.KeyboardArrowUp, "上移${card.label}")
                    }
                    IconButton(onClick = { playClick(); onChange(value.move(card, 1)) }, enabled = index < value.order.lastIndex) {
                        Icon(Icons.Rounded.KeyboardArrowDown, "下移${card.label}")
                    }
                }
            }
        }
        item {
            PreferenceGroup {
                arrow("恢复默认首页布局", icon = Icons.Rounded.RestartAlt) { reset = true }
            }
        }
    }
    WindowDialog(
        show = reset,
        title = "恢复默认首页布局？",
        onDismissRequest = { reset = false },
        confirmText = "恢复默认",
        onConfirm = { reset = false; onChange(HomeLayout()) },
    )
}
