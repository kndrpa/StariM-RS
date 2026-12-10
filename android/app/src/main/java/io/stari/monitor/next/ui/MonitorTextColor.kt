package io.stari.monitor.next.ui

import android.graphics.Color as AndroidColor
import android.util.DisplayMetrics
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.layout.DisplaySlot
import io.stari.monitor.next.layout.MetricLabelIcons
import io.stari.monitor.next.layout.customTextColor
import io.stari.monitor.next.protocol.Monitor
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val presetRows = listOf(
    "白色" to 0xFFFFFFFF.toInt(), "浅灰" to 0xFFD1D1D1.toInt(),
    "中灰" to 0xFF969696.toInt(), "深灰" to 0xFF575757.toInt(),
    "黑色" to 0xFF000000.toInt(), "雾蓝" to 0xFFA8C3DB.toInt(),
    "苔绿" to 0xFFA8C2AA.toInt(), "米金" to 0xFFDCC394.toInt(),
    "粉灰" to 0xFFDBACB7.toInt(), "淡紫" to 0xFFC6B5D9.toInt(),
).chunked(5)

private val hueColors = listOf(
    Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red,
)

@Composable
internal fun MonitorTextColorPreference(
    config: Monitor.Configuration,
    slot: DisplaySlot,
    enabled: Boolean,
    onApply: (Monitor.MonitorTextColors) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val playClick = LocalClickSound.current
    val outline = if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.colorScheme.outlineVariant
        else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = .45f)
    val shape = RoundedCornerShape(12.dp)
    val light = config.customTextColor(dark = false)
    val dark = config.customTextColor(dark = true)
    Row(
        Modifier.fillMaxWidth().clip(shape).clickable(enabled = enabled, role = Role.Button) { playClick(); open = true }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("文字颜色", Modifier.weight(1f))
        if (light == null && dark == null) {
            Text("跟随系统")
        } else {
            ColorDot(light ?: LightDefault, outline, "浅色模式")
            ColorDot(dark ?: DarkDefault, outline, "深色模式")
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp))
    }
    if (open && enabled) {
        MonitorTextColorDialog(config, slot, light, dark, outline, onDismiss = { open = false }, onApply = onApply)
    }
}

private const val LightDefault = 0xFF000000.toInt()
private const val DarkDefault = 0xFFFFFFFF.toInt()
private val colorModes = listOf("浅色模式", "深色模式")

@Composable
private fun ColorDot(argb: Int, outline: Color, description: String) {
    Box(Modifier.size(20.dp).background(Color(argb), CircleShape).border(1.dp, outline, CircleShape)
        .semantics { contentDescription = description })
}

@Composable
private fun MonitorTextColorDialog(
    config: Monitor.Configuration,
    slot: DisplaySlot,
    savedLight: Int?,
    savedDark: Int?,
    outline: Color,
    onDismiss: () -> Unit,
    onApply: (Monitor.MonitorTextColors) -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    var dark by rememberSaveable { mutableStateOf(systemDark) }
    var lightHex by rememberSaveable { mutableStateOf(formatColor(savedLight ?: LightDefault)) }
    var darkHex by rememberSaveable { mutableStateOf(formatColor(savedDark ?: DarkDefault)) }
    var lightAuto by rememberSaveable { mutableStateOf(savedLight == null) }
    var darkAuto by rememberSaveable { mutableStateOf(savedDark == null) }
    var customExpanded by rememberSaveable { mutableStateOf(false) }
    val light = parseColor(lightHex)
    val darkColor = parseColor(darkHex)
    val editableLight = light ?: savedLight ?: LightDefault
    val editableDark = darkColor ?: savedDark ?: DarkDefault
    val auto = if (dark) darkAuto else lightAuto
    val invalidMode = when {
        !lightAuto && light == null -> colorModes[0]
        !darkAuto && darkColor == null -> colorModes[1]
        else -> null
    }

    WindowDialog(
        show = true, title = "文字颜色", onDismissRequest = onDismiss,
        confirmText = "应用", confirmEnabled = invalidMode == null,
        onConfirm = {
            val colors = Monitor.MonitorTextColors.newBuilder()
            if (!lightAuto && light != null) colors.setLight(light)
            if (!darkAuto && darkColor != null) colors.setDark(darkColor)
            onApply(colors.build())
            onDismiss()
        },
    ) {
        ModeSelector(colorModes, if (dark) 1 else 0, Modifier.fillMaxWidth()) { dark = it == 1 }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ColorPreview(config, DisplayProfiles.stored(config, slot), Color(if (lightAuto) LightDefault else editableLight),
                Color(if (darkAuto) DarkDefault else editableDark))
            SwitchPreference(title = "跟随系统颜色", checked = auto, toggleOnRow = false) {
                if (dark) darkAuto = it else lightAuto = it
            }
            key(dark) {
                val hex = if (dark) darkHex else lightHex
                val editable = if (dark) editableDark else editableLight
                ColorEditor(hex, editable, selectPreset = !auto && (if (dark) darkColor else light) != null,
                    outline = outline, customExpanded = customExpanded, onToggleCustom = { customExpanded = !customExpanded }) { edited ->
                    if (dark) {
                        darkHex = edited
                        darkAuto = false
                    } else {
                        lightHex = edited
                        lightAuto = false
                    }
                }
            }
        }
        if (invalidMode != null) {
            val error = if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.colorScheme.error
                else MiuixTheme.colorScheme.error
            Text("$invalidMode 的色值无效", color = error)
        }
    }
}

@Composable
internal fun ColorEditor(
    hex: String, value: Int, selectPreset: Boolean, outline: Color,
    customExpanded: Boolean, onToggleCustom: () -> Unit, onEdit: (String) -> Unit,
) {
    val hsv = remember { toHsv(value) }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var saturation by remember { mutableFloatStateOf(hsv[1]) }
    var brightness by remember { mutableFloatStateOf(hsv[2]) }
    var alpha by remember { mutableIntStateOf(AndroidColor.alpha(value)) }

    fun enter(text: String) {
        parseColor(text)?.let { color ->
            val next = toHsv(color)
            hue = next[0]
            saturation = next[1]
            brightness = next[2]
            alpha = AndroidColor.alpha(color)
        }
        onEdit(text)
    }

    fun adjust(nextHue: Float, nextSaturation: Float, nextBrightness: Float) {
        hue = nextHue
        saturation = nextSaturation
        brightness = nextBrightness
        onEdit(formatColor(AndroidColor.HSVToColor(
            alpha, floatArrayOf(nextHue, nextSaturation, nextBrightness),
        )))
    }

    for (row in presetRows) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            for ((label, argb) in row) {
                val swatch = Color(argb)
                val selected = selectPreset && value == argb
                Box(Modifier.size(40.dp).clip(CircleShape).background(swatch)
                    .border(1.dp, outline, CircleShape)
                    .selectable(selected, role = Role.RadioButton) { enter(formatColor(argb)) }
                    .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                    if (selected) Icon(Icons.Rounded.Check, null,
                        tint = if (swatch.luminance() > .45f) Color.Black else Color.White)
                }
            }
        }
    }
    TextButton(if (customExpanded) "收起自定义颜色" else "自定义颜色", onClick = onToggleCustom)
    if (customExpanded) {
        HueSlider(hue) { adjust(it, saturation, brightness) }
        SaturationValuePicker(hue, saturation, brightness) { x, y -> adjust(hue, x, 1f - y) }
        TextField(hex, { enter(it.trim().take(16)) }, "色值（RGB 或 ARGB）", Modifier.fillMaxWidth())
    }
}

@Composable
private fun ColorPreview(config: Monitor.Configuration, profile: Monitor.DisplayProfile, light: Color, dark: Color) {
    val item = config.itemsList.firstOrNull { it.id == "cpu" }
    val layout = profile.itemsList.firstOrNull { it.id == "cpu" } ?: Monitor.ItemLayout.getDefaultInstance()
    val icon = item?.takeIf { DisplayProfiles.showsIconLabel(it, layout) }?.labelIcon
    val custom = remember(icon) { icon?.let(MetricLabelIcons::custom) }
    val iconImage = remember(icon) {
        icon?.let { (custom ?: MetricLabelIcons.builtin("cpu")).asImageBitmap() }
    }
    val configuration = LocalConfiguration.current
    val monitorDensity = Density(configuration.densityDpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT, configuration.fontScale)
    val labelSize = item?.labelSp ?: 7f
    val valueSize = item?.valueSp ?: 7f
    val preview = buildAnnotatedString {
        item?.let { DisplayProfiles.labelText(it, layout) }?.let { label ->
            withStyle(SpanStyle(fontSize = labelSize.sp)) { append(label) }
        }
        append("42%")
    }
    val style = TextStyle(fontSize = valueSize.sp, fontFamily = FontFamily.Monospace,
        fontWeight = if (config.bold) FontWeight.Bold else FontWeight.Normal)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        val backgrounds = listOf(Color(0xFFF4F4F4) to light, Color(0xFF202020) to dark)
        for ((background, tint) in backgrounds) {
            Box(Modifier.weight(1f).background(background).padding(horizontal = 6.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalDensity provides monitorDensity) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                        if (iconImage != null && icon != null) {
                            val size = icon.sizeDp.takeUnless { it == 0 } ?: MetricLabelIcons.DEFAULT_SIZE_DP
                            Image(iconImage, null, Modifier.size(size.dp),
                                colorFilter = if (custom == null) ColorFilter.tint(tint) else null)
                        }
                        BasicText(preview, style = style.copy(color = tint), maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun SaturationValuePicker(hue: Float, saturation: Float, brightness: Float, onChange: (Float, Float) -> Unit) {
    val currentChange by rememberUpdatedState(onChange)
    val shape = RoundedCornerShape(12.dp)
    val pure = Color.hsv(hue.coerceIn(0f, 360f), 1f, 1f)
    Canvas(Modifier.fillMaxWidth().height(126.dp).clip(shape)
        .semantics { contentDescription = "饱和度与亮度色盘" }
        .trackColorDrag(6) { x, y -> currentChange(x, y) }) {
        val radius = 6.dp.toPx().coerceAtMost(size.minDimension / 2)
        drawRect(Brush.horizontalGradient(listOf(Color.White, pure), startX = radius, endX = size.width - radius))
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = radius, endY = size.height - radius))
        val point = Offset(radius + saturation * (size.width - 2 * radius),
            radius + (1f - brightness) * (size.height - 2 * radius))
        drawCircle(Color.Black, radius, point, style = Stroke(3.dp.toPx()))
        drawCircle(Color.White, radius, point, style = Stroke(1.5.dp.toPx()))
    }
}

@Composable
private fun HueSlider(hue: Float, onChange: (Float) -> Unit) {
    val currentChange by rememberUpdatedState(onChange)
    Canvas(Modifier.fillMaxWidth().height(32.dp).semantics {
        contentDescription = "色相"
        progressBarRangeInfo = ProgressBarRangeInfo(hue, 0f..360f)
        setProgress { onChange(it.coerceIn(0f, 360f)); true }
    }.trackColorDrag(8) { x, _ -> currentChange(x * 360f) }) {
        val radius = 8.dp.toPx().coerceAtMost(size.minDimension / 2)
        val gradient = Brush.horizontalGradient(hueColors, startX = radius, endX = size.width - radius)
        drawRoundRect(gradient, topLeft = Offset(0f, center.y - radius),
            size = Size(size.width, radius * 2),
            cornerRadius = CornerRadius(radius))
        val point = Offset(radius + hue / 360f * (size.width - 2 * radius), center.y)
        drawCircle(Color.hsv(hue.coerceIn(0f, 360f), 1f, 1f), radius, point)
        drawCircle(Color.Black, radius, point, style = Stroke(3.dp.toPx()))
        drawCircle(Color.White, radius, point, style = Stroke(1.5.dp.toPx()))
    }
}

private fun Modifier.trackColorDrag(insetDp: Int, onChange: (Float, Float) -> Unit): Modifier = pointerInput(insetDp) {
    awaitEachGesture {
        val down = awaitFirstDown()
        val inset = insetDp.dp.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
        var pointer = down
        while (pointer.pressed) {
            val x = (pointer.position.x - inset) / (size.width - 2 * inset).coerceAtLeast(1f)
            val y = (pointer.position.y - inset) / (size.height - 2 * inset).coerceAtLeast(1f)
            onChange(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
            pointer.consume()
            pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
        }
    }
}

private fun toHsv(color: Int) = FloatArray(3).apply { AndroidColor.colorToHSV(color, this) }

internal fun formatColor(color: Int) = if (AndroidColor.alpha(color) == 255) {
    "#%06X".format(color and 0xFFFFFF)
} else "#%08X".format(color)

internal fun parseColor(value: String): Int? {
    val hex = value.trim().removePrefix("#")
    if (hex.length != 6 && hex.length != 8) return null
    if (hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
    return (if (hex.length == 6) "FF$hex" else hex).toLong(16).toInt()
}
