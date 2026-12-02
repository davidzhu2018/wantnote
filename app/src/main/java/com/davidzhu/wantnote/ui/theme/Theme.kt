package com.davidzhu.wantnote.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import top.yukonga.miuix.kmp.theme.Colors as MiuixColors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.TextStyles
import top.yukonga.miuix.kmp.theme.defaultTextStyles
import top.yukonga.miuix.kmp.theme.darkColorScheme as miuixDarkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme as miuixLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.DayNightMode
import com.davidzhu.wantnote.data.ThemeColorSet
import com.davidzhu.wantnote.data.ThemeCustoms
import com.davidzhu.wantnote.data.ThemePalette
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.CustomUiStyleConfig
import com.davidzhu.wantnote.data.CustomUiStyleStore
import com.davidzhu.wantnote.data.UiStyle

val Paper = Color(0xFFF7F2EA)
val Ink = Color(0xFF3F2A1A)
val InkMuted = Color(0xFF8A7A6B)
val HighlightYellow = Color(0xFFFFE08A)
val AccentLine = Color(0xFFD9CBB8)

data class WantNoteColors(
    val highlight: Color,
)

val LocalWantNoteColors = staticCompositionLocalOf {
    WantNoteColors(highlight = HighlightYellow)
}

val LocalFontScale = staticCompositionLocalOf { 1.0f }

val LocalUiStyle = staticCompositionLocalOf { UiStyle.MIUIX }
val LocalCustomUiStyle = staticCompositionLocalOf { CustomUiStyleConfig() }

private data class Palette(
    val lightBg: Color,
    val lightInk: Color,
    val lightMuted: Color,
    val lightVariant: Color,
    val lightOutline: Color,
    val darkBg: Color,
    val darkInk: Color,
    val darkMuted: Color,
    val darkVariant: Color,
    val darkOutline: Color,
    val highlight: Color,
    val accentLight: Color? = null,
    val accentDark: Color? = null,
)

private val Palettes = mapOf(
    ThemePalette.PAPER to Palette(
        lightBg = Color(0xFFF7F2EA),
        lightInk = Color(0xFF3F2A1A),
        lightMuted = Color(0xFF8A7A6B),
        lightVariant = Color(0xFFF1E8DC),
        lightOutline = Color(0xFFD9CBB8),
        darkBg = Color(0xFF1C1712),
        darkInk = Color(0xFFF0E6D8),
        darkMuted = Color(0xFFB4A392),
        darkVariant = Color(0xFF2A231C),
        darkOutline = Color(0xFF4A3F34),
        highlight = Color(0xFFE8C04A),
    ),
    ThemePalette.INK to Palette(
        lightBg = Color(0xFFF3F3F1),
        lightInk = Color(0xFF1A1A1A),
        lightMuted = Color(0xFF6F6F6F),
        lightVariant = Color(0xFFE7E7E4),
        lightOutline = Color(0xFFCCCCC8),
        darkBg = Color(0xFF121212),
        darkInk = Color(0xFFEDEDED),
        darkMuted = Color(0xFFA3A3A3),
        darkVariant = Color(0xFF1E1E1E),
        darkOutline = Color(0xFF3A3A3A),
        highlight = Color(0xFFE8C04A),
    ),
    ThemePalette.SAGE to Palette(
        lightBg = Color(0xFFEEF3EE),
        lightInk = Color(0xFF1E3A2F),
        lightMuted = Color(0xFF5E7A6E),
        lightVariant = Color(0xFFDCE8DF),
        lightOutline = Color(0xFFC3D2C7),
        darkBg = Color(0xFF121A16),
        darkInk = Color(0xFFD8E6DC),
        darkMuted = Color(0xFF9BB3A6),
        darkVariant = Color(0xFF1C2922),
        darkOutline = Color(0xFF33463C),
        highlight = Color(0xFFC5DD7A),
    ),
    ThemePalette.ROSE to Palette(
        lightBg = Color(0xFFF8EEEE),
        lightInk = Color(0xFF3A1F24),
        lightMuted = Color(0xFF8A6A70),
        lightVariant = Color(0xFFF1DEE1),
        lightOutline = Color(0xFFE0C6CB),
        darkBg = Color(0xFF1A1214),
        darkInk = Color(0xFFF0DDE0),
        darkMuted = Color(0xFFC4A8AD),
        darkVariant = Color(0xFF2A1C1F),
        darkOutline = Color(0xFF4A3338),
        highlight = Color(0xFFF0B4C0),
    ),
    // 0.18.1：「蔚蓝」默认主题——存放 COUI（ColorOS 17）经典凝光蓝配色方案。
    ThemePalette.AZURE to Palette(
        lightBg = Color(0xFFF5F6F8),
        lightInk = Color(0xFF1A1C1E),
        lightMuted = Color(0xFF6B7280),
        lightVariant = Color(0xFFFFFFFF),
        lightOutline = Color(0xFFD9E1EC),
        darkBg = Color(0xFF0E1014),
        darkInk = Color(0xFFF2F4F8),
        darkMuted = Color(0xFF98A2B3),
        darkVariant = Color(0xFF1B1E26),
        darkOutline = Color(0xFF2D3442),
        highlight = Color(0xFF90C8FF),
        accentLight = Color(0xFF1677FF),
        accentDark = Color(0xFF4B8BFF),
    ),
    // 0.23.0：新增 5 套主题（天真蓝 / 梦幻紫 / 清新绿 / 复古红 / 高级灰）
    ThemePalette.INNOCENT_BLUE to Palette(
        lightBg = Color(0xFFEFF7FF),
        lightInk = Color(0xFF14314D),
        lightMuted = Color(0xFF5C7E9E),
        lightVariant = Color(0xFFFFFFFF),
        lightOutline = Color(0xFFC8E0F7),
        darkBg = Color(0xFF0E1722),
        darkInk = Color(0xFFE6F2FF),
        darkMuted = Color(0xFF8FB2D4),
        darkVariant = Color(0xFF172536),
        darkOutline = Color(0xFF28405C),
        highlight = Color(0xFF7CC4FF),
        accentLight = Color(0xFF2B95FF),
        accentDark = Color(0xFF5BB0FF),
    ),
    ThemePalette.DREAMY_PURPLE to Palette(
        lightBg = Color(0xFFF6F2FF),
        lightInk = Color(0xFF2B1C47),
        lightMuted = Color(0xFF7B679E),
        lightVariant = Color(0xFFFFFFFF),
        lightOutline = Color(0xFFDFD3F7),
        darkBg = Color(0xFF141021),
        darkInk = Color(0xFFF0E9FF),
        darkMuted = Color(0xFFB39FD6),
        darkVariant = Color(0xFF211A36),
        darkOutline = Color(0xFF392E5C),
        highlight = Color(0xFFC4A5FF),
        accentLight = Color(0xFF7C4DFF),
        accentDark = Color(0xFFA78BFA),
    ),
    ThemePalette.FRESH_GREEN to Palette(
        lightBg = Color(0xFFEFFBF3),
        lightInk = Color(0xFF143A28),
        lightMuted = Color(0xFF56826C),
        lightVariant = Color(0xFFFFFFFF),
        lightOutline = Color(0xFFC6EAD4),
        darkBg = Color(0xFF0E1B14),
        darkInk = Color(0xFFE5F7EC),
        darkMuted = Color(0xFF8DBAA1),
        darkVariant = Color(0xFF162B20),
        darkOutline = Color(0xFF284A38),
        highlight = Color(0xFF7EE0A6),
        accentLight = Color(0xFF16A34A),
        accentDark = Color(0xFF34D399),
    ),
    ThemePalette.VINTAGE_RED to Palette(
        lightBg = Color(0xFFFAF1EE),
        lightInk = Color(0xFF421A18),
        lightMuted = Color(0xFF8F5E5B),
        lightVariant = Color(0xFFFFFBF9),
        lightOutline = Color(0xFFE6C9C4),
        darkBg = Color(0xFF1D1110),
        darkInk = Color(0xFFF7E4E1),
        darkMuted = Color(0xFFC79B96),
        darkVariant = Color(0xFF2B1918),
        darkOutline = Color(0xFF4D2E2C),
        highlight = Color(0xFFE89B90),
        accentLight = Color(0xFFA8322D),
        accentDark = Color(0xFFE05A54),
    ),
    ThemePalette.LUXURY_GRAY to Palette(
        lightBg = Color(0xFFF2F3F5),
        lightInk = Color(0xFF1F2329),
        lightMuted = Color(0xFF6E7681),
        lightVariant = Color(0xFFFFFFFF),
        lightOutline = Color(0xFFD5D9E0),
        darkBg = Color(0xFF131518),
        darkInk = Color(0xFFECEEF2),
        darkMuted = Color(0xFF9AA1AC),
        darkVariant = Color(0xFF1E2126),
        darkOutline = Color(0xFF323740),
        highlight = Color(0xFFB8C0CC),
        accentLight = Color(0xFF4B5563),
        accentDark = Color(0xFF9CA3AF),
    ),
)

/**
 * 内置主题的出厂配色（0.9.0 起「内置主题配色」允许被覆盖，
 * 覆盖值持久化在 AppSettings.themeCustomJson，可一键重置）。
 */
fun builtinColorSet(palette: ThemePalette): ThemeColorSet {
    val p = Palettes[palette] ?: return ThemeColorSet()
    return ThemeColorSet(
        lightBg = p.lightBg.toArgb().toLong() and 0xFFFFFFFFL,
        lightInk = p.lightInk.toArgb().toLong() and 0xFFFFFFFFL,
        lightMuted = p.lightMuted.toArgb().toLong() and 0xFFFFFFFFL,
        lightVariant = p.lightVariant.toArgb().toLong() and 0xFFFFFFFFL,
        lightOutline = p.lightOutline.toArgb().toLong() and 0xFFFFFFFFL,
        darkBg = p.darkBg.toArgb().toLong() and 0xFFFFFFFFL,
        darkInk = p.darkInk.toArgb().toLong() and 0xFFFFFFFFL,
        darkMuted = p.darkMuted.toArgb().toLong() and 0xFFFFFFFFL,
        darkVariant = p.darkVariant.toArgb().toLong() and 0xFFFFFFFFL,
        darkOutline = p.darkOutline.toArgb().toLong() and 0xFFFFFFFFL,
        highlight = p.highlight.toArgb().toLong() and 0xFFFFFFFFL,
    )
}

/** ARGB long → Compose Color（主题编辑器与 ThemeCustom 存储用）。 */
fun colorFromArgb(value: Long): Color = Color(value.toInt())

/**
 * 解析当前主题的生效配色：
 * - 内置主题：出厂色 + themeCustomJson 中的覆盖（可重置）。
 * - USER_ 前缀自建主题：自建值缺省回退 PAPER 出厂色。
 * - 未知/被删主题：fromStorage 回退 PAPER 出厂色，保证永远有可用配色。
 */
private fun resolvePalette(
    themeName: String,
    customs: Map<String, ThemeColorSet>,
): Palette {
    val paper = Palettes.getValue(ThemePalette.PAPER)
    val resolved = ThemeCustoms.resolve(
        themeName = themeName,
        builtIn = builtinColorSet(ThemePalette.fromStorage(themeName)),
        customs = customs,
        fallback = builtinColorSet(ThemePalette.PAPER),
    ) ?: return paper
    fun argb(color: Color): Long = color.toArgb().toLong() and 0xFFFFFFFFL
    fun pick(value: Long?, base: Color): Color = colorFromArgb(value ?: argb(base))
    return Palette(
        lightBg = pick(resolved.lightBg, paper.lightBg),
        lightInk = pick(resolved.lightInk, paper.lightInk),
        lightMuted = pick(resolved.lightMuted, paper.lightMuted),
        lightVariant = pick(resolved.lightVariant, paper.lightVariant),
        lightOutline = pick(resolved.lightOutline, paper.lightOutline),
        darkBg = pick(resolved.darkBg, paper.darkBg),
        darkInk = pick(resolved.darkInk, paper.darkInk),
        darkMuted = pick(resolved.darkMuted, paper.darkMuted),
        darkVariant = pick(resolved.darkVariant, paper.darkVariant),
        darkOutline = pick(resolved.darkOutline, paper.darkOutline),
        highlight = pick(resolved.highlight, paper.highlight),
        accentLight = Palettes[ThemePalette.fromStorage(themeName)]?.accentLight,
        accentDark = Palettes[ThemePalette.fromStorage(themeName)]?.accentDark,
    )
}

@Composable
fun WantNoteTheme(
    settings: AppSettings = AppSettings.DEFAULT,
    fontFamily: FontFamily = FontFamily.Default,
    content: @Composable () -> Unit,
) {
    val uiStyle = settings.uiStyleOption
    val customs = remember(settings.themeCustomJson) { ThemeCustoms.parse(settings.themeCustomJson) }
    val rawPalette = resolvePalette(settings.themeName, customs)
    // 0.18.0：COUI 风格基于用户所选主题（纸色/墨色/青松/暮粉/自建主题）派生凝光通透表面，
    // 切换主题时背景、卡片、强调色与描边全部实时联动，不再锁死单一色板。
    val palette = when (uiStyle) {
        UiStyle.COUI -> Palette(
            lightBg = lerp(rawPalette.lightBg, Color(0xFFF6F7F9), 0.22f),
            lightInk = rawPalette.lightInk,
            lightMuted = rawPalette.lightMuted,
            lightVariant = lerp(rawPalette.lightVariant, Color.White, 0.72f),
            lightOutline = lerp(rawPalette.lightOutline, Color.White, 0.20f),
            darkBg = rawPalette.darkBg,
            darkInk = rawPalette.darkInk,
            darkMuted = rawPalette.darkMuted,
            darkVariant = lerp(rawPalette.darkVariant, Color.White, 0.06f),
            darkOutline = rawPalette.darkOutline,
            highlight = rawPalette.highlight,
            accentLight = rawPalette.accentLight,
            accentDark = rawPalette.accentDark,
        )
        UiStyle.QMUI -> Palette(
            // 0.30.1：QMUI 风格完整支持所有主题切换（默认配套「蔚蓝」主题），基于当前主题派生高对比清爽表面与清晰分隔线
            lightBg = lerp(rawPalette.lightBg, Color(0xFFF5F6F8), 0.18f),
            lightInk = rawPalette.lightInk,
            lightMuted = rawPalette.lightMuted,
            lightVariant = lerp(rawPalette.lightVariant, Color.White, 0.82f),
            lightOutline = lerp(rawPalette.lightOutline, Color(0xFFE5E7EB), 0.25f),
            darkBg = rawPalette.darkBg,
            darkInk = rawPalette.darkInk,
            darkMuted = rawPalette.darkMuted,
            darkVariant = lerp(rawPalette.darkVariant, Color.White, 0.04f),
            darkOutline = rawPalette.darkOutline,
            highlight = rawPalette.highlight,
            accentLight = rawPalette.accentLight,
            accentDark = rawPalette.accentDark,
        )
        else -> rawPalette
    }
    val dark = when (settings.dayNightMode) {
        DayNightMode.LIGHT -> false
        DayNightMode.DARK -> true
        DayNightMode.SYSTEM -> isSystemInDarkTheme()
    }
    val scale = settings.fontScaleOption.scale
    val primaryColor = if (dark) {
        palette.accentDark ?: palette.darkInk
    } else {
        palette.accentLight ?: palette.lightInk
    }
    val onPrimaryColor = if (dark) {
        if (palette.accentDark != null) Color.White else palette.darkBg
    } else {
        if (palette.accentLight != null) Color.White else palette.lightBg
    }
    val scheme = if (dark) {
        darkColorScheme(
            primary = primaryColor,
            onPrimary = onPrimaryColor,
            background = palette.darkBg,
            onBackground = palette.darkInk,
            surface = if (uiStyle == UiStyle.COUI || uiStyle == UiStyle.QMUI) palette.darkVariant else palette.darkBg,
            onSurface = palette.darkInk,
            surfaceVariant = palette.darkVariant,
            onSurfaceVariant = palette.darkMuted,
            outline = palette.darkOutline,
            tertiary = palette.highlight,
            secondary = palette.darkMuted,
            onSecondary = palette.darkBg,
        )
    } else {
        lightColorScheme(
            primary = primaryColor,
            onPrimary = onPrimaryColor,
            background = palette.lightBg,
            onBackground = palette.lightInk,
            surface = if (uiStyle == UiStyle.COUI || uiStyle == UiStyle.QMUI) palette.lightVariant else palette.lightBg,
            onSurface = palette.lightInk,
            surfaceVariant = palette.lightVariant,
            onSurfaceVariant = palette.lightMuted,
            outline = palette.lightOutline,
            tertiary = palette.highlight,
            secondary = palette.lightMuted,
            onSecondary = palette.lightBg,
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = scheme.background.toArgb()
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    // 0.13.0：整套 chrome 换成 Miuix（小米 HyperOS 风）。MiuixTheme 是应用主题，
    // 用户主题（配色 / 日夜 / 字体缩放）先解析成同一套 palette，再映射进 Miuix 的
    // Colors；MaterialTheme 留在内层只作为自定义版面（Markdown / 图谱 / 卡片）
    // 的 typography 与色值 token，保证两者永远一致，不会出现两套视觉语言。
    val miuixColors = remember(palette, dark, uiStyle, primaryColor, onPrimaryColor) {
        val base = miuixColorsFor(palette, dark)
        val withAccent = if (palette.accentLight != null || palette.accentDark != null) {
            base.copy(primary = primaryColor, onPrimary = onPrimaryColor, primaryVariant = primaryColor)
        } else {
            base
        }
        if (uiStyle == UiStyle.COUI || uiStyle == UiStyle.QMUI) {
            val cardBg = if (dark) palette.darkVariant else palette.lightVariant
            withAccent.copy(
                primary = primaryColor,
                onPrimary = onPrimaryColor,
                primaryVariant = primaryColor,
                surface = cardBg,
                surfaceContainer = cardBg,
                surfaceContainerHigh = if (dark) lerp(cardBg, Color.White, 0.05f) else lerp(cardBg, palette.lightBg, 0.35f),
                surfaceContainerHighest = if (dark) lerp(cardBg, Color.White, 0.10f) else lerp(cardBg, palette.lightBg, 0.60f),
            )
        } else {
            withAccent
        }
    }
    val miuixTextStyles = remember(scale, fontFamily) { scaledTextStyles(scale, fontFamily) }
    val ctx = LocalView.current.context
    val customUiStyle by CustomUiStyleStore.observe(ctx).collectAsStateWithLifecycle()
    CompositionLocalProvider(
        LocalWantNoteColors provides WantNoteColors(highlight = palette.highlight),
        LocalFontScale provides scale,
        LocalEditorFontFamily provides fontFamily,
        LocalUiStyle provides uiStyle,
        LocalCustomUiStyle provides customUiStyle,
    ) {
        MiuixTheme(colors = miuixColors, textStyles = miuixTextStyles) {
            MaterialTheme(
                colorScheme = scheme,
                typography = scaledTypography(scale, fontFamily),
                content = content,
            )
        }
    }
}

/**
 * WantNote palette → Miuix [MiuixColors]。
 *
 * Miuix 的语义槽位（primary 用于开关 / 按钮 / 聚焦描边，secondaryVariant 是默认
 * 按钮底色，surfaceContainer 是卡片 / 弹窗底色，secondaryContainer 是输入框底色）
 * 全部从用户当前主题解析出来的 palette 取值，所以换肤、日夜、字体缩放都不受影响。
 */
private fun miuixColorsFor(palette: Palette, dark: Boolean): MiuixColors {
    val bg = if (dark) palette.darkBg else palette.lightBg
    val ink = if (dark) palette.darkInk else palette.lightInk
    val muted = if (dark) palette.darkMuted else palette.lightMuted
    val variant = if (dark) palette.darkVariant else palette.lightVariant
    val outline = if (dark) palette.darkOutline else palette.lightOutline
    val error = if (dark) Color(0xFFF2B8B5) else Color(0xFFB3261E)
    val onError = if (dark) Color(0xFF601410) else Color.White
    return if (dark) {
        miuixDarkColorScheme(
            primary = ink,
            onPrimary = bg,
            primaryVariant = ink,
            onPrimaryVariant = bg,
            primaryContainer = variant,
            onPrimaryContainer = ink,
            error = error,
            onError = onError,
            errorContainer = variant,
            onErrorContainer = ink,
            secondary = variant,
            onSecondary = ink,
            secondaryVariant = variant,
            onSecondaryVariant = ink,
            secondaryContainer = variant,
            onSecondaryContainer = muted,
            secondaryContainerVariant = variant,
            onSecondaryContainerVariant = muted,
            tertiaryContainer = variant,
            onTertiaryContainer = palette.highlight,
            tertiaryContainerVariant = variant,
            background = bg,
            onBackground = ink,
            onBackgroundVariant = muted,
            surface = bg,
            onSurface = ink,
            surfaceVariant = variant,
            onSurfaceSecondary = muted,
            onSurfaceVariantSummary = muted,
            onSurfaceVariantActions = muted,
            surfaceContainer = variant,
            onSurfaceContainer = ink,
            onSurfaceContainerVariant = muted,
            surfaceContainerHigh = variant,
            onSurfaceContainerHigh = ink,
            surfaceContainerHighest = variant,
            onSurfaceContainerHighest = ink,
            outline = outline,
            dividerLine = outline.copy(alpha = 0.6f),
        )
    } else {
        miuixLightColorScheme(
            primary = ink,
            onPrimary = bg,
            primaryVariant = ink,
            onPrimaryVariant = bg,
            primaryContainer = variant,
            onPrimaryContainer = ink,
            error = error,
            onError = onError,
            errorContainer = variant,
            onErrorContainer = ink,
            secondary = variant,
            onSecondary = ink,
            secondaryVariant = variant,
            onSecondaryVariant = ink,
            secondaryContainer = variant,
            onSecondaryContainer = muted,
            secondaryContainerVariant = variant,
            onSecondaryContainerVariant = muted,
            tertiaryContainer = variant,
            onTertiaryContainer = palette.highlight,
            tertiaryContainerVariant = variant,
            background = bg,
            onBackground = ink,
            onBackgroundVariant = muted,
            surface = bg,
            onSurface = ink,
            surfaceVariant = variant,
            onSurfaceSecondary = muted,
            onSurfaceVariantSummary = muted,
            onSurfaceVariantActions = muted,
            surfaceContainer = variant,
            onSurfaceContainer = ink,
            onSurfaceContainerVariant = muted,
            surfaceContainerHigh = variant,
            onSurfaceContainerHigh = ink,
            surfaceContainerHighest = variant,
            onSurfaceContainerHighest = ink,
            outline = outline,
            dividerLine = outline.copy(alpha = 0.6f),
        )
    }
}

private fun scaledTypography(scale: Float, fontFamily: FontFamily): Typography {
    val base = Typography()
    fun androidx.compose.ui.text.TextStyle.scaled() = copy(
        fontFamily = fontFamily,
        fontSize = (fontSize.value * scale).sp,
        lineHeight = (lineHeight.value * scale).sp,
    )
    return base.copy(
        displayLarge = base.displayLarge.scaled(),
        displayMedium = base.displayMedium.scaled(),
        displaySmall = base.displaySmall.scaled(),
        headlineLarge = base.headlineLarge.scaled(),
        headlineMedium = base.headlineMedium.scaled(),
        headlineSmall = base.headlineSmall.scaled(),
        titleLarge = base.titleLarge.scaled(),
        titleMedium = base.titleMedium.scaled(),
        titleSmall = base.titleSmall.scaled(),
        bodyLarge = base.bodyLarge.scaled(),
        bodyMedium = base.bodyMedium.scaled(),
        bodySmall = base.bodySmall.scaled(),
        labelLarge = base.labelLarge.scaled(),
        labelMedium = base.labelMedium.scaled(),
        labelSmall = base.labelSmall.scaled(),
    )
}

/**
 * Miuix 的字体令牌同样吃用户字号缩放与自定义字体，
 * 保证 chrome（顶栏 / 按钮 / 弹窗 / 列表）与自绘版面字重字号一致。
 */
private fun scaledTextStyles(scale: Float, fontFamily: FontFamily): TextStyles {
    val base = defaultTextStyles()
    fun TextStyle.scaled() = copy(
        fontFamily = fontFamily,
        fontSize = (fontSize.value * scale).sp,
        lineHeight = if (lineHeight == TextUnit.Unspecified) {
            lineHeight
        } else {
            (lineHeight.value * scale).sp
        },
    )
    return base.copy(
        main = base.main.scaled(),
        paragraph = base.paragraph.scaled(),
        body1 = base.body1.scaled(),
        body2 = base.body2.scaled(),
        button = base.button.scaled(),
        footnote1 = base.footnote1.scaled(),
        footnote2 = base.footnote2.scaled(),
        headline1 = base.headline1.scaled(),
        headline2 = base.headline2.scaled(),
        subtitle = base.subtitle.scaled(),
        title1 = base.title1.scaled(),
        title2 = base.title2.scaled(),
        title3 = base.title3.scaled(),
        title4 = base.title4.scaled(),
    )
}
