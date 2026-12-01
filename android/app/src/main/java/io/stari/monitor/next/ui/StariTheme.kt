package io.stari.monitor.next.ui

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.toColorInt
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.rememberDynamicColorScheme
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

// Material palette follows KernelSU Style UI Kit. See THIRD_PARTY_NOTICES.txt.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StariTheme(options: AppAppearance, dark: Boolean, content: @Composable () -> Unit) {
    val seed = options.accent.takeIf { options.monetEnabled && it.isNotEmpty() }?.let { Color(it.toColorInt()) }
    val style = if (seed == null) PaletteStyle.TonalSpot else options.palette
    val spec = when {
        seed != null -> options.colorSpec
        options.monetEnabled -> ColorSpec.SpecVersion.Default
        else -> ColorSpec.SpecVersion.SPEC_2025
    }
    val controller = remember(dark, options.monetEnabled, seed, style, spec) {
        ThemeController(
            colorSchemeMode = when {
                options.monetEnabled && dark -> ColorSchemeMode.MonetDark
                options.monetEnabled -> ColorSchemeMode.MonetLight
                dark -> ColorSchemeMode.Dark
                else -> ColorSchemeMode.Light
            },
            keyColor = seed,
            colorSpec = if (spec == ColorSpec.SpecVersion.SPEC_2025) ThemeColorSpec.Spec2025 else ThemeColorSpec.Spec2021,
            paletteStyle = ThemePaletteStyle.entries.firstOrNull { it.name == style.name } ?: ThemePaletteStyle.TonalSpot,
        )
    }
    val colors = controller.currentColors()
    val material = options.uiStyle == AppUiStyle.MATERIAL
    val pureBlack = dark && options.pureBlack && (!material || options.theme == AppThemeMode.DARK)
    val themeColors = remember(colors, pureBlack) {
        if (pureBlack) colors.copy(
                background = Color.Black,
                surface = Color.Black,
                surfaceContainer = lerp(Color.Black, colors.surfaceContainer, .52f),
                surfaceContainerHigh = lerp(Color.Black, colors.surfaceContainerHigh, .68f),
                surfaceContainerHighest = lerp(Color.Black, colors.surfaceContainerHighest, .76f),
        ) else colors
    }
    MiuixTheme(colors = themeColors) {
        val materialScheme = if (material) {
            materialThemeColors(options.accent, options.palette, options.colorSpec, dark, pureBlack)
        } else {
            systemMaterialColors(dark)
        }
        MaterialExpressiveTheme(colorScheme = materialScheme, motionScheme = MotionScheme.expressive()) {
            content()
        }
    }
}

@Composable
private fun systemMaterialColors(dark: Boolean): ColorScheme {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, dark, configuration) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
}

@Composable
internal fun materialThemeColors(
    accent: String,
    palette: PaletteStyle,
    spec: ColorSpec.SpecVersion,
    dark: Boolean,
    pureBlack: Boolean = false,
): ColorScheme {
    val colors = if (accent.isEmpty()) {
        val system = systemMaterialColors(dark)
        rememberDynamicColorScheme(
            seedColor = Color.Unspecified, isDark = dark, isAmoled = pureBlack, style = palette,
            specVersion = spec, primary = system.primary, secondary = system.secondary,
            tertiary = system.tertiary, neutral = system.surface, neutralVariant = system.surfaceVariant,
            error = system.error,
        )
    } else {
        val seed = remember(accent) { Color(accent.toColorInt()) }
        rememberDynamicColorScheme(
            seedColor = seed, isDark = dark, isAmoled = pureBlack, style = palette, specVersion = spec,
        )
    }
    return remember(colors, pureBlack) {
        if (pureBlack) colors.copy(background = Color.Black) else colors
    }
}
