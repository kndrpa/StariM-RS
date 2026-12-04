package io.stari.monitor.next.systemui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.withSave
import androidx.core.view.isEmpty
import io.stari.monitor.next.layout.ClockPatterns
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.ui.MetricFormat
import io.stari.monitor.next.ui.MetricFormat.number
import java.text.SimpleDateFormat
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val SHIFT_INTERVAL_MS = 30_000L
private const val SHIFT_LIMIT_PX = 2

internal fun sameStripReading(item: Monitor.Item, previous: Monitor.Sample, current: Monitor.Sample): Boolean {
    if (previous.value.toBits() != current.value.toBits()) return false
    return when (item.id) {
        "cpu", "gpu" -> previous.hasUsage == current.hasUsage &&
            previous.hasFrequency == current.hasFrequency &&
            previous.minimum.toBits() == current.minimum.toBits() &&
            previous.maximum.toBits() == current.maximum.toBits() && previous.valuesList == current.valuesList
        "network" -> previous.valuesList == current.valuesList
        "fps" -> true
        else -> item.unit.isNotEmpty() || previous.unit == current.unit
    }
}

/** Renders the same fixed-width cells in SystemUI and in the app preview. */
internal class MonitorStrip(context: Context) : LinearLayout(context) {
    private val cells = mutableMapOf<String, Cell>()
    private val drawingBounds = Rect()
    private var config: Monitor.Configuration? = null
    private var profile = Monitor.DisplayProfile.getDefaultInstance()
    private var color = -1
    private var shadowText = false
    private var clockSecond = Long.MIN_VALUE
    private var clockLocale: Locale? = null
    private var clockZone: TimeZone? = null
    private var timeFormat: SimpleDateFormat? = null
    private var dateFormat: SimpleDateFormat? = null
    private val clockDate = Date()
    private var appliedDensity = 0f
    private var appliedFontScale = 0f
    private var visible = false
    private var safeInsets = StripMeasure.Insets(0, 0)
    private var shiftMargin = 0
    private var shiftPx = 0
    private var shiftStepPx = 1
    private val shiftTick = object : Runnable {
        override fun run() {
            if (shiftMargin > 0) {
                if (shiftPx == shiftMargin) shiftStepPx = -1
                if (shiftPx == -shiftMargin) shiftStepPx = 1
                shiftPx += shiftStepPx
                positionRows()
            }
            postDelayed(this, SHIFT_INTERVAL_MS)
        }
    }

    private val density get() = resources.displayMetrics.density

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        clipToPadding = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun configure(value: Monitor.Configuration, next: Monitor.DisplayProfile) {
        val fontScale = resources.configuration.fontScale
        val previous = config
        val reuse = appliedDensity == density && appliedFontScale == fontScale && previous != null &&
            previous.sameStripStyle(value) && (next == profile || moveExistingCells(next))
        config = value
        if (previous?.burnInShift != value.burnInShift) {
            requestLayout()
            scheduleShift()
        }
        if (reuse) return

        appliedDensity = density
        appliedFontScale = fontScale
        profile = next
        clockSecond = Long.MIN_VALUE
        clockLocale = null
        removeAllViews()
        cells.clear()

        val items = value.itemsList.associateBy { it.id }
        val rows = DisplayProfiles.displayRows(value, next)
        for ((index, layouts) in rows.withIndex()) {
            val style = DisplayProfiles.rowStyle(next, index)
            val row = StripRow(context)
            row.setPadding(0, space(1f), 0, space(1f))
            row.offsetX = rowOffset(style)
            addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = if (index == 0) 0 else space(next.rowSpacingDp)
            })
            for (layout in layouts) {
                val item = items.getValue(layout.id)
                val cell = Cell(item, layout, value)
                row.addView(cell.group, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = if (row.isEmpty()) 0 else itemSpacing(style)
                })
                cells[item.id] = cell
            }
        }
        applyTint()
    }

    private fun Monitor.Configuration.sameStripStyle(other: Monitor.Configuration): Boolean =
        this === other || (bold == other.bold && cpuBarColored == other.cpuBarColored &&
            gpuBarColored == other.gpuBarColored && clock24H == other.clock24H &&
            clockSeconds == other.clockSeconds && clockPattern == other.clockPattern && dateYear == other.dateYear &&
            dateMonth == other.dateMonth && dateDay == other.dateDay && itemsList == other.itemsList)

    private fun moveExistingCells(next: Monitor.DisplayProfile): Boolean {
        if (profile.itemsCount != next.itemsCount || profile.scalePercent != next.scalePercent ||
            profile.textScalePercent != next.textScalePercent || profile.graphicsScalePercent != next.graphicsScalePercent
        ) return false
        for (index in 0 until next.itemsCount) {
            val before = profile.getItems(index)
            val after = next.getItems(index)
            if (before.id != after.id || before.enabled != after.enabled || before.order != after.order ||
                before.showBar != after.showBar || before.showUsage != after.showUsage ||
                before.showFrequency != after.showFrequency || before.showFrequencyUnit != after.showFrequencyUnit ||
                before.cpuFrequencyMode != after.cpuFrequencyMode
            ) return false
        }
        for (index in 0 until childCount) {
            if (DisplayProfiles.rowLimit(profile, index) != DisplayProfiles.rowLimit(next, index)) return false
        }
        val safeAreaChanged = profile.safeLeftDp != next.safeLeftDp || profile.safeRightDp != next.safeRightDp
        profile = next
        if (safeAreaChanged) requestLayout()
        for (index in 0 until childCount) {
            val row = getChildAt(index) as StripRow
            val style = DisplayProfiles.rowStyle(next, index)
            row.offsetX = rowOffset(style)
            val verticalPadding = space(1f)
            if (row.paddingTop != verticalPadding) row.setPadding(0, verticalPadding, 0, verticalPadding)
            if (index > 0) setMargins(row, top = space(next.rowSpacingDp))
            for (child in 1 until row.childCount) setMargins(row.getChildAt(child), left = itemSpacing(style))
        }
        for (item in next.itemsList) cells[item.id]?.position(item)
        return true
    }

    private fun rowOffset(style: Monitor.Row) =
        dp(profile.offsetXDp) + dp(style.offsetXDp)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).takeUnless { MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED }
        safeInsets = StripMeasure.insets(width, dp(profile.safeLeftDp), dp(profile.safeRightDp))
        val safeWidth = width?.minus(safeInsets.left + safeInsets.right)
        // Measure rows inside the travel margin, but clip drawing at the actual safe area.
        shiftMargin = if (config?.burnInShift == true) {
            safeWidth?.let { ((it - 1) / 2).coerceIn(0, SHIFT_LIMIT_PX) } ?: SHIFT_LIMIT_PX
        } else 0
        shiftPx = shiftPx.coerceIn(-shiftMargin, shiftMargin)
        val left = safeInsets.left + shiftMargin
        val right = safeInsets.right + shiftMargin
        if (paddingLeft != left || paddingRight != right) setPadding(left, 0, right, 0)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        positionRows()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (visible == isVisible) return
        visible = isVisible
        scheduleShift()
    }

    override fun onDetachedFromWindow() {
        visible = false
        scheduleShift()
        super.onDetachedFromWindow()
    }

    fun setHostAlpha(value: Float) {
        val wasShowing = alpha > 0f
        alpha = value
        if (wasShowing != (alpha > 0f)) scheduleShift()
    }

    private fun scheduleShift() {
        removeCallbacks(shiftTick)
        if (visible && alpha > 0f && config?.burnInShift == true) {
            postDelayed(shiftTick, SHIFT_INTERVAL_MS)
        } else {
            shiftStepPx = 1
            if (shiftPx != 0) {
                shiftPx = 0
                positionRows()
            }
        }
    }

    private fun positionRows() {
        for (index in 0 until childCount) {
            val row = getChildAt(index) as StripRow
            val left = (paddingLeft - row.left).takeIf { paddingLeft > 0 }
            val right = (width - paddingRight - row.right).takeIf { paddingRight > 0 }
            row.translationX = (StripMeasure.rowOffset(row.offsetX, left, right) + shiftPx).toFloat()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (safeInsets.left == 0 && safeInsets.right == 0) {
            super.dispatchDraw(canvas)
            return
        }
        canvas.withSave {
            if (getClipBounds(drawingBounds)) {
                if (safeInsets.left > 0) drawingBounds.left = maxOf(drawingBounds.left, safeInsets.left)
                if (safeInsets.right > 0) drawingBounds.right = minOf(drawingBounds.right, width - safeInsets.right)
                clipRect(drawingBounds)
            }
            super.dispatchDraw(this)
        }
    }

    private fun itemSpacing(row: Monitor.Row): Int = space(row.itemSpacingDp)

    private fun setMargins(view: View, top: Int = 0, left: Int = 0, right: Int = 0) {
        val params = view.layoutParams as LayoutParams
        if (params.topMargin == top && params.leftMargin == left && params.rightMargin == right) return
        params.setMargins(left, top, right, params.bottomMargin)
        view.layoutParams = params
    }

    fun tint(value: Int, shadowText: Boolean = false) {
        if (color == value && this.shadowText == shadowText) return
        color = value
        this.shadowText = shadowText
        applyTint()
    }

    private fun applyTint() {
        val textAlpha = Color.alpha(color)
        val shadow = if (!shadowText || textAlpha == 0) Color.TRANSPARENT
            else if (Color.luminance(color) >= 0.5f) Color.argb(textAlpha * 217 / 255, 0, 0, 0)
            else Color.argb(textAlpha * 191 / 255, 255, 255, 255)
        val radius = if (shadow == Color.TRANSPARENT) 0f else density
        for (cell in cells.values) cell.tint(radius, shadow)
    }

    private fun TextView.tintText(radius: Float, shadow: Int) {
        setTextColor(color)
        if (radius != shadowRadius || shadow != shadowColor) setShadowLayer(radius, 0f, 0f, shadow)
    }

    fun update(samples: Map<String, Monitor.Sample>, connected: Boolean) {
        if (config == null) return
        updateClock()
        val now = SystemClock.elapsedRealtime()
        for (cell in cells.values) {
            if (cell.item.id == "time" || cell.item.id == "date") continue
            cell.render(samples[cell.item.id], connected, now)
        }
    }

    fun displayedFps(): Monitor.Sample? = cells["fps"]?.displayedFps()

    fun displayedItems(): Set<String> = cells.keys

    fun updateClock() {
        val setting = config ?: return
        val time = cells["time"]
        val date = cells["date"]
        if (time == null && date == null) return
        val now = System.currentTimeMillis()
        if (now / 1000 == clockSecond) return
        clockSecond = now / 1000
        val locale = Locale.getDefault()
        val zone = TimeZone.getDefault()
        if (locale != clockLocale) {
            val timePattern = ClockPatterns.pattern(setting)
            val datePattern = buildList {
                if (setting.dateYear) add("yyyy")
                if (setting.dateMonth) add("MM")
                if (setting.dateDay) add("dd")
            }.joinToString("/")
            timeFormat = time?.let { SimpleDateFormat(timePattern, locale) }
            dateFormat = if (date != null && datePattern.isNotEmpty()) SimpleDateFormat(datePattern, locale) else null
            clockLocale = locale
            clockZone = null
        }
        if (zone != clockZone) {
            timeFormat?.timeZone = zone
            dateFormat?.timeZone = zone
            clockZone = zone
        }
        clockDate.time = now
        time?.showClock(timeFormat?.format(clockDate).orEmpty())
        date?.showClock(dateFormat?.format(clockDate).orEmpty())
    }

    private fun text(valueSp: Float, bold: Boolean, probe: String? = null): TextView = TextView(context).apply {
        textSize = valueSp * scale(profile.textScalePercent)
        setTypeface(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
        isSingleLine = true
        includeFontPadding = true
        setTextColor(color)
        if (probe != null) {
            width = ceil(paint.measureText(probe)).toInt()
        }
    }

    private fun show(view: TextView, value: String, alpha: Float) {
        if (!value.contentEquals(view.text)) {
            val width = view.paint.measureText(value) / view.textScaleX
            view.textScaleX = if (width > view.maxWidth) view.maxWidth / width else 1f
            view.text = value
        }
        view.alpha = alpha
    }

    private fun scale(componentPercent: Int): Float =
        (profile.scalePercent.takeUnless { it == 0 } ?: 100) / 100f *
            (componentPercent.takeUnless { it == 0 } ?: 100) / 100f

    private fun space(value: Float): Int = dp(value * scale(profile.spacingScalePercent))

    private fun dp(value: Int) = dp(value.toFloat())
    private fun dp(value: Float) = (value * density).roundToInt()

    private inner class Cell(
        val item: Monitor.Item,
        initialLayout: Monitor.ItemLayout,
        config: Monitor.Configuration,
    ) {
        private var sample: Monitor.Sample? = null
        private var quality: Monitor.Quality? = null
        private var faded = false
        private var renderedAt = 0L
        private val cpu = item.id == "cpu"
        private val processor = cpu || item.id == "gpu"
        private val label = DisplayProfiles.labelText(item)?.let { caption ->
            text(item.labelSp, config.bold).apply { text = caption }
        }
        private val value = if (processor) null else text(item.valueSp, config.bold, valueProbe(item, config))
        private val usage = if (processor && initialLayout.showUsage) {
            text(item.valueSp, config.bold, numberProbe(99, item.decimals) + MetricFormat.suffix(item))
                .apply { gravity = Gravity.CENTER }
        } else null
        private val frequency = if (processor && initialLayout.showFrequency) FrequencyText(item, initialLayout, config.bold, cpu) else null
        private val bars = if (processor && initialLayout.showBar) {
            Bars(context, if (cpu) config.cpuBarColored else config.gpuBarColored)
        } else null
        val group = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            label?.let {
                addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = space(1f) })
            }
            if (bars != null) {
                val graphicScale = scale(profile.graphicsScalePercent)
                val barWidth = if (cpu) 24f else 5f
                val barHeight = maxOf(5f, item.valueSp * 6f / 7f)
                addView(bars, LayoutParams(dp(barWidth * graphicScale).coerceAtLeast(1), dp(barHeight * graphicScale).coerceAtLeast(1)))
            }
            usage?.let(::addView)
            frequency?.let { addView(it.view, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)) }
            value?.let(::addView)
        }

        init {
            position(initialLayout)
        }

        fun position(next: Monitor.ItemLayout) {
            group.translationX = dp(next.offsetXDp).toFloat()
            group.translationY = dp(next.offsetYDp).toFloat()
            val gap = when {
                usage != null -> next.barUsageGapDp
                frequency != null -> next.barUsageGapDp + next.usageFrequencyGapDp
                else -> 0f
            }
            label?.let { setMargins(it, right = space(1f)) }
            bars?.let { setMargins(it, left = space(2f), right = space(gap)) }
            if (frequency != null && usage != null) setMargins(frequency.view, left = space(next.usageFrequencyGapDp))
        }

        fun tint(radius: Float, shadow: Int) {
            label?.tintText(radius, shadow)
            value?.tintText(radius, shadow)
            usage?.tintText(radius, shadow)
            frequency?.tint(radius, shadow)
            bars?.tint(color)
        }

        fun render(reading: Monitor.Sample?, connected: Boolean, now: Long) {
            val reported = MetricFormat.quality(reading, item.intervalMs, now)
            val isOld = !connected || reported == Monitor.Quality.STALE
            val previous = sample
            val sameState = reported == quality && faded == isOld
            if (sameState && previous === reading) return
            quality = reported
            faded = isOld
            sample = reading
            renderedAt = now
            if (sameState && previous != null && reading != null && sameStripReading(item, previous, reading)) return
            if (reading == null || (reported != Monitor.Quality.VALID && reported != Monitor.Quality.STALE)) {
                val placeholder = if (reported == Monitor.Quality.WARMING_UP) "…" else "--"
                value?.let { show(it, placeholder, .55f) }
                usage?.let { show(it, placeholder, .55f) }
                frequency?.update(null, placeholder, .55f)
                label?.alpha = .55f
                bars?.update(emptyList())
                return
            }

            val alpha = if (isOld) .55f else 1f
            value?.let { show(it, MetricFormat.value(item, reading, "--"), alpha) }
            usage?.let { show(it, MetricFormat.usage(item, reading, "--"), alpha) }
            frequency?.update(reading, "--", alpha)
            label?.alpha = alpha
            bars?.let {
                it.alpha = alpha
                val readings = when {
                    !reading.hasUsage -> emptyList()
                    item.id == "gpu" && reading.valuesCount == 0 -> listOf(reading.value)
                    else -> reading.valuesList
                }
                it.update(readings)
            }
        }

        fun displayedFps(): Monitor.Sample? {
            val state = quality ?: return null
            val reading = sample ?: return Monitor.Sample.newBuilder().setMetricId("fps").setUnit("fps")
                .setBoottimeMs(renderedAt).setQuality(state).setDetail("监视条当前没有 FPS 读数").build()
            val displayQuality = if (faded && state == Monitor.Quality.VALID) Monitor.Quality.STALE else state
            if (reading.unit == "fps" && reading.quality == displayQuality) return reading
            return reading.toBuilder().setUnit("fps").setQuality(displayQuality).build()
        }

        fun showClock(clock: String) {
            value?.let { show(it, clock, 1f) }
            label?.alpha = 1f
        }
    }

    private inner class FrequencyText(
        private val item: Monitor.Item,
        layout: Monitor.ItemLayout,
        bold: Boolean,
        cpu: Boolean,
    ) {
        private val symbols = mutableListOf<TextView>()
        private val probe = numberProbe(if (cpu) 9999 else 999, item.decimals)
        private val first = text(item.valueSp, bold, probe)
        private val mode = if (cpu) layout.cpuFrequencyMode else 1
        private val last = if (mode == 0) text(item.valueSp, bold, probe) else null
        val view = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(symbol("(", bold))
            first.gravity = Gravity.CENTER
            addView(first)
            if (last != null) {
                addView(symbol("-", bold))
                last.gravity = Gravity.CENTER
                addView(last)
            }
            addView(symbol(frequencyUnit(layout) + ")", bold))
        }

        private fun frequencyUnit(layout: Monitor.ItemLayout): String =
            if (layout.showFrequencyUnit) MetricFormat.frequencySuffix(item) else ""

        private fun symbol(value: String, bold: Boolean) = text(item.valueSp, bold).apply {
            text = value
            symbols.add(this)
        }

        fun tint(radius: Float, shadow: Int) {
            first.tintText(radius, shadow)
            last?.tintText(radius, shadow)
            for (symbol in symbols) symbol.tintText(radius, shadow)
        }

        fun update(sample: Monitor.Sample?, placeholder: String, alpha: Float) {
            val reading = sample?.takeIf(MetricFormat::hasFrequency)
            val firstValue = reading?.let { number(if (mode == 1) it.maximum else it.minimum, item.decimals) }
                ?: placeholder
            show(first, firstValue, alpha)
            last?.let { show(it, reading?.let { rate -> number(rate.maximum, item.decimals) }.orEmpty(), alpha) }
            for (symbol in symbols) {
                symbol.visibility = if (reading == null) INVISIBLE else VISIBLE
                symbol.alpha = alpha
            }
        }
    }

    private fun valueProbe(item: Monitor.Item, config: Monitor.Configuration): String {
        val value = when (item.id) {
            "ram", "swap" -> number(999.0, item.decimals)
            "battery_level" -> number(100.0, item.decimals)
            "battery_temperature", "cpu_temperature", "battery_power" -> number(99.9, item.decimals)
            "battery_voltage" -> number(if (item.unit == "mV") 9999.0 else 9.99, item.decimals)
            "battery_current" -> number(if (item.unit == "mA") 9999.0 else 9.99, item.decimals)
            "fps" -> if (item.decimals == 6) "1000" else number(1000.0, item.decimals)
            else -> numberProbe(9999, item.decimals)
        }
        return when (item.id) {
            "time" -> if (config.clockPattern.isEmpty()) {
                (if (config.clockSeconds) "00:00:00" else "00:00") + if (config.clock24H) "" else " PM"
            } else {
                val formatter = SimpleDateFormat(ClockPatterns.pattern(config), Locale.getDefault())
                listOf(11, 23).map { hour ->
                    formatter.format(GregorianCalendar(2000, 0, 1, hour, 59, 59).time)
                }.maxBy { it.length }
            }
            "date" -> "0000/00/00"
            "battery_power" -> (if (item.decimals == 3) "+99.99" else "-$value") + MetricFormat.suffix(item)
            "battery_current" -> "-$value" + MetricFormat.suffix(item)
            "fps" -> value + MetricFormat.suffix(item, "")
            "network" -> {
                val unit = MetricFormat.networkSuffix(item, if (item.unit == "auto") "MB" else item.unit.substringBefore('/'))
                "↓$value $unit ↑$value $unit"
            }
            else -> value + MetricFormat.suffix(item)
        }
    }

    private fun numberProbe(maximum: Int, decimals: Int): String {
        val probe = number(maximum.toDouble(), decimals)
        if (decimals !in 3..5) return probe
        val short = number(9.99, decimals)
        return if (short.length > probe.length) short else probe
    }

    private class StripRow(context: Context) : LinearLayout(context) {
        var offsetX = 0
            set(value) {
                if (field == value) return
                field = value
                requestLayout()
            }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), heightMeasureSpec)
            val natural = measuredWidth
            val visible = resolveSize(natural, widthMeasureSpec)
            pivotX = 0f
            scaleX = StripMeasure.scale(natural, visible)
            setMeasuredDimension(visible, measuredHeight)
        }
    }

    private class Bars(context: Context, private val colored: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var values = emptyList<Double>()
        private var tint = -1

        fun tint(next: Int) {
            if (tint == next) return
            tint = next
            invalidate()
        }

        fun update(next: List<Double>) {
            if (values == next) return
            values = next
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (values.isEmpty()) return
            val spacePerBar = width.toFloat() / values.size
            val gap = minOf(resources.displayMetrics.density * .5f, spacePerBar / 2f)
            val barWidth = (width - gap * (values.size - 1)) / values.size
            for ((index, value) in values.withIndex()) {
                val x = index * (barWidth + gap)
                val right = minOf(width.toFloat(), x + barWidth)
                val usage = value.coerceIn(0.0, 100.0).toFloat()
                paint.color = (tint and 0xFFFFFF) or 0x40000000
                canvas.drawRect(x, 0f, right, height.toFloat(), paint)
                paint.color = when {
                    !colored -> tint
                    usage >= 85f -> 0xFFEA4335.toInt()
                    else -> 0xFF4285F4.toInt()
                }
                canvas.drawRect(x, height * (1 - usage / 100), right, height.toFloat(), paint)
            }
        }
    }
}
