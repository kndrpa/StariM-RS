package io.stari.monitor.next.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.layout.MetricLabelIcons
import io.stari.monitor.next.protocol.Monitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun LabelSettings(
    item: Monitor.Item,
    layout: Monitor.ItemLayout,
    connected: Boolean,
    changeLayout: (Monitor.ItemLayout.Builder.() -> Unit) -> Unit,
    changeItem: (Monitor.Item.Builder.() -> Unit) -> Unit,
) {
    val icon = item.labelIcon
    val showsText = DisplayProfiles.showsTextLabel(item, layout)
    val showsIcon = DisplayProfiles.showsIconLabel(item, layout)
    var iconDialog by rememberSaveable(item.id) { mutableStateOf(false) }
    SwitchPreference("显示文字标签", showsText, enabled = connected, toggleOnRow = false) {
        changeLayout { setShowTextLabel(it) }
    }
    if (showsText) {
        DraftField("标签文字", item.label, connected,
            valid = { it.codePointCount(0, it.length) <= 24 && !it.any(Char::isISOControl) },
            summary = "留空隐藏", invalidMessage = "最多 24 个可见字符") { label -> changeItem { setLabel(label) } }
        FloatField("标签字号（sp）", item.labelSp, connected, 5f, 32f) { size -> changeItem { setLabelSp(size) } }
        if (item.label.isNotBlank()) {
            Choice("标签分隔符", listOf("冒号", "空格", "无"), item.labelSeparator, connected) { separator ->
                changeItem { setLabelSeparator(separator) }
            }
        }
    }
    SwitchPreference("显示图标标签", showsIcon, enabled = connected, toggleOnRow = false) {
        changeLayout { setShowIconLabel(it) }
    }
    if (!showsIcon) return
    TextButton("图标设置", enabled = connected, onClick = { iconDialog = true })
    if (iconDialog) {
        LabelIconDialog(item.id, icon, connected, onDismiss = { iconDialog = false }) { customArgb, size ->
            changeItem { setLabelIcon(labelIcon.toBuilder().setCustomArgb(customArgb).setSizeDp(size)) }
            iconDialog = false
        }
    }
}

@Composable
private fun LabelIconDialog(id: String, icon: Monitor.LabelIcon, connected: Boolean,
    onDismiss: () -> Unit, onApply: (String, Int) -> Unit) {
    var pixels by rememberSaveable { mutableStateOf(icon.customArgb) }
    var size by rememberSaveable {
        mutableFloatStateOf((icon.sizeDp.takeIf { it != 0 } ?: MetricLabelIcons.DEFAULT_SIZE_DP).toFloat())
    }
    var uri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { picked ->
        if (picked != null) {
            error = null
            uri = picked
        }
    }
    LaunchedEffect(uri) {
        val picked = uri ?: return@LaunchedEffect
        try {
            bitmap = withContext(Dispatchers.IO) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, picked)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > 1536) {
                        val scale = 1536f / longest
                        decoder.setTargetSize(
                            (info.size.width * scale).roundToInt().coerceAtLeast(1),
                            (info.size.height * scale).roundToInt().coerceAtLeast(1),
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "图片读取失败，请选择另一张图片。"
            uri = null
        }
    }

    val crop = bitmap
    if (crop != null) {
        CropLabelImage(crop, onDismiss = { uri = null }) {
            pixels = it
            uri = null
        }
        return
    }
    val custom = remember(pixels) {
        MetricLabelIcons.custom(Monitor.LabelIcon.newBuilder().setCustomArgb(pixels).build())
    }
    val preview = remember(custom, id) { (custom ?: MetricLabelIcons.builtin(id)).asImageBitmap() }
    WindowDialog(show = true, title = "图标设置", onDismissRequest = onDismiss,
        confirmText = "应用", confirmEnabled = connected && uri == null,
        onConfirm = { onApply(pixels, size.roundToInt()) }) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) {
                    Image(preview, "标签图标预览", Modifier.size(size.dp),
                        colorFilter = if (custom == null) ColorFilter.tint(displaySecondaryColor()) else null)
                }
                Text(if (custom == null) "内置图标" else "自选图片")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton("选择图片", enabled = uri == null, onClick = { picker.launch("image/*") })
                if (custom != null) TextButton("恢复内置图标", onClick = { pixels = "" })
            }
            if (uri != null) Hint("正在读取图片…")
            error?.let { Hint(it) }
            SliderField("图标大小", size, uri == null, MetricLabelIcons.MIN_SIZE_DP.toFloat(),
                MetricLabelIcons.MAX_SIZE_DP.toFloat(), onPreview = { size = it }, onCancel = {}) { size = it }
        }
    }
}

@Composable
private fun CropLabelImage(image: Bitmap, onDismiss: () -> Unit, onCrop: (String) -> Unit) {
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    var x by rememberSaveable { mutableFloatStateOf(.5f) }
    var y by rememberSaveable { mutableFloatStateOf(.5f) }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val cropSide = minOf(image.width, image.height)
    WindowDialog(show = true, title = "裁剪图标", onDismissRequest = onDismiss, confirmText = "使用",
        onConfirm = {
            val side = MetricLabelIcons.IMAGE_SIDE
            val result = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            AndroidCanvas(result).drawBitmap(image, null, cropDestination(image, side.toFloat(), zoom, x, y), paint)
            onCrop(MetricLabelIcons.encode(result))
        }) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(minOf(maxWidth, maxHeight, 260.dp))
                .clip(RoundedCornerShape(8.dp)).background(displaySecondaryColor().copy(alpha = .15f))
                .semantics { contentDescription = "正方形裁剪区域" }
                .pointerInput(image) {
                    detectTransformGestures { centroid, pan, scale, _ ->
                        val oldZoom = zoom
                        val nextZoom = (oldZoom * scale).coerceIn(1f, 12f)
                        val oldSide = cropSide / oldZoom
                        val nextSide = cropSide / nextZoom
                        val nextHalfX = nextSide / (2f * image.width)
                        val nextHalfY = nextSide / (2f * image.height)
                        val viewport = size.width.toFloat()
                        x = (x + ((centroid.x / viewport - .5f) * (oldSide - nextSide) - pan.x / viewport * nextSide) /
                            image.width).coerceIn(nextHalfX, 1f - nextHalfX)
                        y = (y + ((centroid.y / viewport - .5f) * (oldSide - nextSide) - pan.y / viewport * nextSide) /
                            image.height).coerceIn(nextHalfY, 1f - nextHalfY)
                        zoom = nextZoom
                    }
                }) {
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawBitmap(image, null, cropDestination(image, size.width, zoom, x, y), paint)
                }
            }
        }
        Hint("拖动图片调整位置，双指缩放。")
    }
}

private fun cropDestination(image: Bitmap, viewport: Float, zoom: Float, x: Float, y: Float): RectF {
    val scale = viewport * zoom / minOf(image.width, image.height)
    val width = image.width * scale
    val height = image.height * scale
    val left = viewport / 2 - x * width
    val top = viewport / 2 - y * height
    return RectF(left, top, left + width, top + height)
}
