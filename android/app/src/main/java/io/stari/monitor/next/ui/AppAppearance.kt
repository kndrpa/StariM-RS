package io.stari.monitor.next.ui

import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import org.json.JSONArray
import org.json.JSONObject

internal enum class AppThemeMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色")
}

internal enum class AppUiStyle(val label: String) {
    MIUIX("Miuix"), MATERIAL("Material 3")
}

internal enum class BottomBarStyle {
    DOCKED, FLOATING, FROSTED
}

internal enum class AppMotion(val label: String) {
    SYSTEM("跟随系统"), FULL("完整动画"), REDUCED("减少动画")
}

internal enum class PageGesture(val label: String) {
    NATIVE("默认"), CROSS_AXIS("跨轴拦截"), IOS("iOS 风格"), OFF("关闭")
}

internal data class AppAppearance(
    val uiStyle: AppUiStyle = AppUiStyle.MIUIX,
    val theme: AppThemeMode = AppThemeMode.SYSTEM,
    val pureBlack: Boolean = false,
    val monetEnabled: Boolean = false,
    val accent: String = "",
    val customAccent: String = DEFAULT_CUSTOM_ACCENT,
    val palette: PaletteStyle = PaletteStyle.TonalSpot,
    val colorSpec: ColorSpec.SpecVersion = ColorSpec.SpecVersion.Default,
    val bottomBar: BottomBarStyle = BottomBarStyle.FROSTED,
    val bottomWidthDp: Int = DEFAULT_BOTTOM_WIDTH,
    val bottomHeightDp: Int = DEFAULT_BOTTOM_HEIGHT,
    val bottomGap: Int = DEFAULT_BOTTOM_GAP,
    val activeLabelOnly: Boolean = false,
    val collapseTop: Boolean = true,
    val blurTop: Boolean = true,
    val motion: AppMotion = AppMotion.SYSTEM,
    val pageGesture: PageGesture = PageGesture.CROSS_AXIS,
    val dragBar: Boolean = true,
    val predictiveBack: Boolean = true,
    val swipeDismiss: Boolean = false,
    val scale: Int = 100,
    val rememberPage: Boolean = false,
    val sounds: Boolean = false,
    val haptics: Boolean = false,
) {
    val floatingBottomBar: Boolean get() = uiStyle == AppUiStyle.MIUIX && bottomBar != BottomBarStyle.DOCKED

    fun toJson() = JSONObject()
        .put("uiStyle", uiStyle.name)
        .put("theme", theme.name).put("pureBlack", pureBlack)
        .put("monetEnabled", monetEnabled).put("accent", accent).put("customAccent", customAccent)
        .put("palette", palette.name).put("colorSpec", colorSpec.name)
        .put("bottomBar", bottomBar.name).put("bottomWidthDp", bottomWidthDp)
        .put("bottomHeightDp", bottomHeightDp).put("bottomGap", bottomGap)
        .put("activeLabelOnly", activeLabelOnly).put("collapseTop", collapseTop).put("blurTop", blurTop)
        .put("motion", motion.name).put("pageGesture", pageGesture.name).put("dragBar", dragBar)
        .put("predictiveBack", predictiveBack).put("swipeDismiss", swipeDismiss)
        .put("scale", scale).put("rememberPage", rememberPage)
        .put("sounds", sounds).put("haptics", haptics)

    companion object {
        private const val DEFAULT_BOTTOM_WIDTH = 256
        private const val DEFAULT_BOTTOM_HEIGHT = 64
        val BOTTOM_WIDTH_RANGE = 176..320
        val BOTTOM_HEIGHT_RANGE = 58..76
        private const val DEFAULT_BOTTOM_GAP = 12
        private const val DEFAULT_CUSTOM_ACCENT = "#2877ED"

        val accentPattern = Regex("#[0-9a-fA-F]{6}")

        fun fromJson(json: JSONObject): AppAppearance = AppAppearance(
            uiStyle = json.enum("uiStyle", AppUiStyle.MIUIX),
            theme = json.enum("theme", AppThemeMode.SYSTEM),
            pureBlack = json.optBoolean("pureBlack"),
            monetEnabled = json.optBoolean("monetEnabled"),
            accent = json.optAccent("accent").orEmpty(),
            customAccent = json.optAccent("customAccent") ?: DEFAULT_CUSTOM_ACCENT,
            palette = json.enum("palette", PaletteStyle.TonalSpot),
            colorSpec = json.enum("colorSpec", ColorSpec.SpecVersion.Default),
            bottomBar = json.enum("bottomBar", BottomBarStyle.FROSTED),
            bottomWidthDp = json.optInt("bottomWidthDp", DEFAULT_BOTTOM_WIDTH).coerceIn(BOTTOM_WIDTH_RANGE),
            bottomHeightDp = json.optInt("bottomHeightDp", DEFAULT_BOTTOM_HEIGHT).coerceIn(BOTTOM_HEIGHT_RANGE),
            bottomGap = json.optInt("bottomGap", DEFAULT_BOTTOM_GAP).coerceIn(0, 24),
            activeLabelOnly = json.optBoolean("activeLabelOnly"),
            collapseTop = json.optBoolean("collapseTop", true),
            blurTop = json.optBoolean("blurTop", true),
            motion = json.enum("motion", AppMotion.SYSTEM),
            pageGesture = json.enum("pageGesture", PageGesture.CROSS_AXIS),
            dragBar = json.optBoolean("dragBar", true),
            predictiveBack = json.optBoolean("predictiveBack", true),
            swipeDismiss = json.optBoolean("swipeDismiss"),
            scale = json.optInt("scale", 100).coerceIn(85, 115),
            rememberPage = json.optBoolean("rememberPage"),
            sounds = json.optBoolean("sounds"),
            haptics = json.optBoolean("haptics"),
        )
    }
}

private fun JSONObject.optAccent(key: String): String? =
    optString(key).takeIf(AppAppearance.accentPattern::matches)?.uppercase()

internal enum class HomeCard(val label: String, val metricId: String? = null, val wide: Boolean = false) {
    CPU("CPU", "cpu", wide = true), GPU("GPU", "gpu", wide = true),
    RAM("内存占用", "ram"), ZRAM("ZRAM", "swap"), TEMPERATURE("电池温度", "battery_temperature"),
    POWER("功耗", "battery_power"), SOURCE("数据源"), SYNC("同步"),
}

internal data class HomeLayout(
    val order: List<HomeCard> = HomeCard.entries,
    val hidden: Set<HomeCard> = emptySet(),
    val compact: Boolean = false,
) {
    fun visibleMetrics(): Set<String> = order.asSequence()
        .filterNot { it in hidden }
        .mapNotNull { it.metricId }
        .toSet()

    fun move(card: HomeCard, offset: Int): HomeLayout {
        val index = order.indexOf(card)
        val target = index + offset
        if (index < 0 || target !in order.indices) return this
        return copy(order = order.toMutableList().apply { add(target, removeAt(index)) })
    }

    fun toJson() = JSONObject().put("order", JSONArray(order.map { it.name }))
        .put("hidden", JSONArray(hidden.map { it.name })).put("compact", compact)

    companion object {
        fun fromJson(json: JSONObject): HomeLayout {
            val order = json.homeCards("order").distinct()
            return HomeLayout(
                order = order + HomeCard.entries.filterNot { it in order },
                hidden = json.homeCards("hidden").toSet(),
                compact = json.optBoolean("compact"),
            )
        }

        private fun JSONObject.homeCards(key: String): List<HomeCard> {
            val array = optJSONArray(key) ?: return emptyList()
            val names = HomeCard.entries.associateBy { it.name }
            return List(array.length()) { names[array.optString(it)] }.filterNotNull()
        }
    }
}

internal enum class BackupSection(val label: String) {
    APPEARANCE("应用外观"), HOME("首页布局"), MONITOR("监视器配置")
}

internal data class AppBackup(
    val appearance: AppAppearance? = null,
    val home: HomeLayout? = null,
    val monitor: String? = null,
) {
    val sections: Set<BackupSection> get() = buildSet {
        if (appearance != null) add(BackupSection.APPEARANCE)
        if (home != null) add(BackupSection.HOME)
        if (monitor != null) add(BackupSection.MONITOR)
    }

    fun encode(): String = JSONObject().put("format", FORMAT).put("version", VERSION).apply {
        appearance?.let { put("appearance", it.toJson()) }
        home?.let { put("home", it.toJson()) }
        monitor?.let { put("monitor", JSONObject(it)) }
    }.toString(2)

    companion object {
        private const val FORMAT = "starim-rs-backup"
        private const val VERSION = 3
        private const val MONITOR_SCHEMA_VERSION = 3

        fun decode(text: String): AppBackup {
            val json = JSONObject(text)
            require(json.optString("format") == FORMAT && json.optInt("version") == VERSION) {
                "请选择 StariM RS 2.0 导出的设置备份"
            }
            fun section(key: String): JSONObject? {
                if (!json.has(key)) return null
                return requireNotNull(json.optJSONObject(key)) { "备份中的 $key 格式无效" }
            }
            fun checked(key: String, defaults: JSONObject): JSONObject? = section(key)?.also { section ->
                for (field in defaults.keys()) {
                    if (!section.has(field)) continue
                    val value = section.get(field)
                    val valid = when (defaults.get(field)) {
                        is Boolean -> value is Boolean
                        is Int -> value is Int || value is Long && value in Int.MIN_VALUE..Int.MAX_VALUE
                        is String -> value is String
                        is JSONArray -> value is JSONArray && (0 until value.length()).all { value.get(it) is String }
                        else -> true
                    }
                    require(valid) { "备份中的 $key.$field 格式无效" }
                }
            }
            return AppBackup(
                appearance = checked("appearance", AppAppearance().toJson())?.let(AppAppearance::fromJson),
                home = checked("home", HomeLayout().toJson())?.let(HomeLayout::fromJson),
                monitor = section("monitor")?.also {
                    require(it.optString("format") == "starim-rs-monitor" &&
                        it.optJSONObject("config")?.optInt("schema_version") == MONITOR_SCHEMA_VERSION) {
                        "监视器配置须来自 StariM RS 2.0"
                    }
                }?.toString(),
            ).also { require(it.sections.isNotEmpty()) { "备份中没有可导入的设置" } }
        }
    }
}

private inline fun <reified T : Enum<T>> JSONObject.enum(key: String, default: T): T =
    enumValues<T>().firstOrNull { it.name == optString(key) } ?: default
