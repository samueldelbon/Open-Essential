package com.craft.capturespace.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.Normalizer

/** Selectable Bento themes. SYSTEM follows the phone's dark/light setting. */
enum class AppTheme { SYSTEM, LIGHT, DARK, GRAPHITE, WARM_PAPER }

/**
 * Persists the selected theme in SharedPreferences and exposes it as a StateFlow so every
 * screen recomposes immediately when it changes, without restarting the app.
 */
object ThemeStore {
    private const val PREFS = "settings"
    private const val KEY = "app_theme"

    private val _theme = MutableStateFlow(AppTheme.SYSTEM)
    val theme: StateFlow<AppTheme> = _theme.asStateFlow()

    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        val saved = p.getString(KEY, null)
        _theme.value = AppTheme.entries.firstOrNull { it.name == saved } ?: AppTheme.SYSTEM
    }

    fun set(theme: AppTheme) {
        _theme.value = theme
        prefs?.edit()?.putString(KEY, theme.name)?.apply()
    }
}

/**
 * Semantic accents. Red is reserved for active audio recording, critical alerts and the active
 * tab indicator. Amber is reserved for active AI work, smart suggestions and the "Mi Día" state.
 */
object Palette {
    val Red = Color(0xFFD71921)        // Nothing red
    val Amber = Color(0xFFF5C400)      // amber on dark surfaces
    val AmberLight = Color(0xFFD99B00) // amber on light surfaces
    val Yellow = Amber                 // kept for existing callers
    val YellowTint = Color(0x1AF5C400) // soft amber wash
    val Blue = Color(0xFF4C94EB)       // links and map coordinates
    val Green = Color(0xFF34C759)      // done / positive semantic accent
    val InputBar = Color(0xFF323232)
    val InputText = Color(0xFFF2F2F2)
}

/** Timings read from the original's integer resources (base.apk, 2.2.0). */
object Motion {
    const val NAV_MS = 150          // config_navAnimTime, used by nav_default_*_anim (alpha 0↔1)
    const val TAB_INDICATOR_MS = 300 // design_tab_indicator_anim_duration_ms
    const val CARD_MS = 120         // mtrl_card_anim_duration_ms
    const val BUTTON_MS = 100       // m3_btn_anim_duration_ms
    const val SHEET_MS = 150        // bottom_sheet_slide_duration
}

/** Sizes read from the original's dimension resources (border_radius_*, ref_spacer_*, spectrum_*). */
object Dimens {
    val RadiusXs = 8.dp
    val RadiusS = 16.dp
    val RadiusM = 20.dp   // capture and section cards
    val RadiusL = 24.dp
    val PageMargin = 24.dp
    val MarginDense = 16.dp
    val InputBarMin = 64.dp
    val SpectrumBar = 2.dp
    val SpectrumMaxHalf = 16.dp
    const val LABEL_TRACKING = 0.1f // ref_tracking_loose_100 (em)
}

@Immutable
data class Tones(
    val dark: Boolean,
    val bg: Color,
    val card: Color,
    val card2: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val divider: Color,
    val chip: Color,
    /** Hairline used by the Bento cards (1 dp). */
    val border: Color,
    /** Semantic amber for this theme: AI work, suggestions and "Mi Día". */
    val amber: Color,
)

/** Light Bento theme: #F2F2F7 page, pure white cards and #D1D1D6 hairlines. */
val LightTones = Tones(
    dark = false,
    bg = Color(0xFFF2F2F7), card = Color(0xFFFFFFFF), card2 = Color(0xFFF2F2F7),
    text = Color(0xFF111111), text2 = Color(0xFF3D3D3D), text3 = Color(0xFF6B6B6B),
    divider = Color(0xFFD1D1D6), chip = Color(0xFFE5E5EA),
    border = Color(0xFFD1D1D6), amber = Palette.AmberLight,
)

/** OLED dark theme: true black page, #0F0F0F cards and #262626 hairlines. */
val DarkTones = Tones(
    dark = true,
    bg = Color(0xFF000000), card = Color(0xFF0F0F0F), card2 = Color(0xFF1C1C1C),
    text = Color(0xFFF5F5F5), text2 = Color(0xFFCFCFCF), text3 = Color(0xFF8A8A8A),
    divider = Color(0xFF262626), chip = Color(0xFF1A1A1A),
    border = Color(0xFF262626), amber = Palette.Amber,
)

/** Matte graphite dark theme: #18191B page, #212326 cards and #32353A hairlines. */
val GraphiteTones = Tones(
    dark = true,
    bg = Color(0xFF18191B), card = Color(0xFF212326), card2 = Color(0xFF2A2C30),
    text = Color(0xFFECEEEF), text2 = Color(0xFFB8BDC3), text3 = Color(0xFF8A9097),
    divider = Color(0xFF32353A), chip = Color(0xFF2A2C30),
    border = Color(0xFF32353A), amber = Palette.Amber,
)

/** Warm paper light theme: #F4EFE6 page, #FAF7F2 cards and #DDD5C7 hairlines. */
val WarmPaperTones = Tones(
    dark = false,
    bg = Color(0xFFF4EFE6), card = Color(0xFFFAF7F2), card2 = Color(0xFFEFEAE0),
    text = Color(0xFF1F1D1A), text2 = Color(0xFF4A443C), text3 = Color(0xFF7A7165),
    divider = Color(0xFFDDD5C7), chip = Color(0xFFE8E0D2),
    border = Color(0xFFDDD5C7), amber = Color(0xFFC48A00),
)

val LocalTones = staticCompositionLocalOf { LightTones }

fun resolveTones(theme: AppTheme, systemDark: Boolean): Tones = when (theme) {
    AppTheme.SYSTEM -> if (systemDark) DarkTones else LightTones
    AppTheme.LIGHT -> LightTones
    AppTheme.DARK -> DarkTones
    AppTheme.GRAPHITE -> GraphiteTones
    AppTheme.WARM_PAPER -> WarmPaperTones
}

fun isDarkAppTheme(theme: AppTheme, systemDark: Boolean): Boolean =
    resolveTones(theme, systemDark).dark

@Composable
fun SpaceTheme(theme: AppTheme, content: @Composable () -> Unit) {
    val dark = isDarkAppTheme(theme, isSystemInDarkTheme())
    val t = resolveTones(theme, isSystemInDarkTheme())
    val scheme = if (dark) darkColorScheme(
        primary = t.text, onPrimary = t.bg, background = t.bg, onBackground = t.text,
        surface = t.card, onSurface = t.text, surfaceVariant = t.card2, onSurfaceVariant = t.text2,
        error = Palette.Red, outline = t.border, outlineVariant = t.border,
        surfaceContainerHigh = t.card, surfaceContainer = t.card,
    ) else lightColorScheme(
        primary = t.text, onPrimary = t.bg, background = t.bg, onBackground = t.text,
        surface = t.card, onSurface = t.text, surfaceVariant = t.card2, onSurfaceVariant = t.text2,
        error = Palette.Red, outline = t.border, outlineVariant = t.border,
        surfaceContainerHigh = t.card, surfaceContainer = t.card,
    )
    val f = FontFamily.SansSerif
    // Headings and labels use a technical monospaced face with wide tracking; body text stays sans.
    val mono = FontFamily.Monospace
    val type = Typography(
        headlineSmall = TextStyle(fontFamily = mono, fontWeight = FontWeight.Medium, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = 1.4.sp),
        titleLarge = TextStyle(fontFamily = mono, fontWeight = FontWeight.Medium, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = 1.sp),
        titleMedium = TextStyle(fontFamily = f, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp),
        bodyLarge = TextStyle(fontFamily = f, fontSize = 16.sp, lineHeight = 23.sp),
        bodyMedium = TextStyle(fontFamily = f, fontSize = 14.sp, lineHeight = 20.sp),
        bodySmall = TextStyle(fontFamily = f, fontSize = 12.sp, lineHeight = 16.sp),
        labelLarge = TextStyle(fontFamily = mono, fontWeight = FontWeight.Medium, fontSize = 14.sp, letterSpacing = 0.8.sp),
        labelMedium = TextStyle(fontFamily = mono, fontSize = 12.sp, letterSpacing = 1.2.sp),
        labelSmall = TextStyle(fontFamily = mono, fontSize = 11.sp, letterSpacing = 1.6.sp),
    )
    CompositionLocalProvider(LocalTones provides t) {
        MaterialTheme(colorScheme = scheme, typography = type, content = content)
    }
}

/** A 5x7 dot-matrix alphabet drawn as dots (my own glyph set). */
private val Glyphs: Map<Char, IntArray> = mapOf(
    'A' to intArrayOf(0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11),
    'B' to intArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E),
    'C' to intArrayOf(0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E),
    'D' to intArrayOf(0x1E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x1E),
    'E' to intArrayOf(0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F),
    'F' to intArrayOf(0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10),
    'G' to intArrayOf(0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F),
    'H' to intArrayOf(0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11),
    'I' to intArrayOf(0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E),
    'J' to intArrayOf(0x07, 0x02, 0x02, 0x02, 0x02, 0x12, 0x0C),
    'K' to intArrayOf(0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11),
    'L' to intArrayOf(0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F),
    'M' to intArrayOf(0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11),
    'N' to intArrayOf(0x11, 0x11, 0x19, 0x15, 0x13, 0x11, 0x11),
    'O' to intArrayOf(0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E),
    'P' to intArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10),
    'Q' to intArrayOf(0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D),
    'R' to intArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11),
    'S' to intArrayOf(0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E),
    'T' to intArrayOf(0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04),
    'U' to intArrayOf(0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E),
    'V' to intArrayOf(0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04),
    'W' to intArrayOf(0x11, 0x11, 0x11, 0x15, 0x15, 0x15, 0x0A),
    'X' to intArrayOf(0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11),
    'Y' to intArrayOf(0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04),
    'Z' to intArrayOf(0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F),
    '0' to intArrayOf(0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E),
    '1' to intArrayOf(0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E),
    '2' to intArrayOf(0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F),
    '3' to intArrayOf(0x1F, 0x02, 0x04, 0x02, 0x01, 0x11, 0x0E),
    '4' to intArrayOf(0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02),
    '5' to intArrayOf(0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E),
    '6' to intArrayOf(0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E),
    '7' to intArrayOf(0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08),
    '8' to intArrayOf(0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E),
    '9' to intArrayOf(0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C),
    ' ' to intArrayOf(0, 0, 0, 0, 0, 0, 0),
    '.' to intArrayOf(0, 0, 0, 0, 0, 0x0C, 0x0C),
    '-' to intArrayOf(0, 0, 0, 0x1F, 0, 0, 0),
    ':' to intArrayOf(0, 0x0C, 0x0C, 0, 0x0C, 0x0C, 0),
    '/' to intArrayOf(0x01, 0x01, 0x02, 0x04, 0x08, 0x10, 0x10),
    '&' to intArrayOf(0x0C, 0x12, 0x14, 0x08, 0x15, 0x12, 0x0D),
    '!' to intArrayOf(0x04, 0x04, 0x04, 0x04, 0x04, 0, 0x04),
    '?' to intArrayOf(0x0E, 0x11, 0x01, 0x02, 0x04, 0, 0x04),
)

private val CombiningMarks = Regex("\\p{M}+")

/** Folds accents to their base letters so the 5x7 alphabet never falls back to "?". */
private fun dotGlyphsText(text: String): String =
    Normalizer.normalize(text.uppercase(), Normalizer.Form.NFD).replace(CombiningMarks, "")

/** Text drawn as dots, for headings and empty states. */
@Composable
fun DotText(
    text: String,
    modifier: Modifier = Modifier,
    dot: Dp = 3.dp,
    gap: Dp = 1.3.dp,
    color: Color = LocalTones.current.text,
) {
    val up = dotGlyphsText(text)
    val cols = if (up.isEmpty()) 0 else up.length * 6 - 1
    val step = dot + gap
    Canvas(modifier.size(width = step * cols, height = step * 7)) {
        val s = step.toPx()
        val r = dot.toPx() / 2f
        up.forEachIndexed { i, ch ->
            val g = Glyphs[ch] ?: Glyphs['?']!!
            for (row in 0 until 7) for (c in 0 until 5) {
                if ((g[row] shr (4 - c)) and 1 == 1) {
                    drawCircle(color, r, Offset((i * 6 + c) * s + r, row * s + r))
                }
            }
        }
    }
}
