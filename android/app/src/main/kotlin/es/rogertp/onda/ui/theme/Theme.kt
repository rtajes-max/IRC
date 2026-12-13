package es.rogertp.onda.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import es.rogertp.onda.core.irc.Irc
import es.rogertp.onda.core.model.ThemeMode

// Azul de Onda (el del icono) y sus tonos para Material 3.
private val LightScheme = lightColorScheme(
    primary = Color(0xFF1F5FC4),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD9E2FF),
    onPrimaryContainer = Color(0xFF001A43),
    secondary = Color(0xFF565E71),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDAE2F9),
    onSecondaryContainer = Color(0xFF131C2B),
    tertiary = Color(0xFF006874),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFF9EEFFD),
    onTertiaryContainer = Color(0xFF001F24),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF9F9FF),
    onBackground = Color(0xFF191C20),
    surface = Color(0xFFF9F9FF),
    onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFE0E2EC),
    onSurfaceVariant = Color(0xFF44474F),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C6D0),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFF2E3036),
    inverseOnSurface = Color(0xFFF0F0F7),
    inversePrimary = Color(0xFFAFC6FF),
    surfaceDim = Color(0xFFD9D9E0),
    surfaceBright = Color(0xFFF9F9FF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F3FA),
    surfaceContainer = Color(0xFFEDEDF4),
    surfaceContainerHigh = Color(0xFFE7E8EE),
    surfaceContainerHighest = Color(0xFFE2E2E9),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFAFC6FF),
    onPrimary = Color(0xFF002D6C),
    primaryContainer = Color(0xFF1B4595),
    onPrimaryContainer = Color(0xFFD9E2FF),
    secondary = Color(0xFFBEC6DC),
    onSecondary = Color(0xFF283041),
    secondaryContainer = Color(0xFF3E4759),
    onSecondaryContainer = Color(0xFFDAE2F9),
    tertiary = Color(0xFF82D3E0),
    onTertiary = Color(0xFF00363D),
    tertiaryContainer = Color(0xFF004F58),
    onTertiaryContainer = Color(0xFF9EEFFD),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF111318),
    onBackground = Color(0xFFE2E2E9),
    surface = Color(0xFF111318),
    onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF44474F),
    onSurfaceVariant = Color(0xFFC4C6D0),
    outline = Color(0xFF8E9099),
    outlineVariant = Color(0xFF44474F),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFFE2E2E9),
    inverseOnSurface = Color(0xFF2E3036),
    inversePrimary = Color(0xFF1F5FC4),
    surfaceDim = Color(0xFF111318),
    surfaceBright = Color(0xFF37393E),
    surfaceContainerLowest = Color(0xFF0C0E13),
    surfaceContainerLow = Color(0xFF191C20),
    surfaceContainer = Color(0xFF1D2024),
    surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33353A),
)

/** Colores propios de Onda que Material no tiene: burbujas, menciones, estados y apodos. */
@Immutable
data class OndaColors(
    val dark: Boolean,
    val bubbleOther: Color,
    val onBubbleOther: Color,
    val bubbleSelf: Color,
    val onBubbleSelf: Color,
    val mention: Color,
    val mentionContainer: Color,
    val onMentionContainer: Color,
    val online: Color,
    val away: Color,
    val link: Color,
    /** Colores del texto de los apodos (legibles sobre las burbujas del tema). */
    val nicks: List<Color>,
) {
    fun nick(nick: String): Color = nicks[nickIndex(nick)]
}

/** El color de lo que se escribe encima del color de las menciones (el «@» de la lista, el número de la pestaña). */
val OndaColors.onMention: Color get() = if (dark) Color(0xFF2B1700) else Color.White

/** Fondo de los avatares: tonos vivos que funcionan con letra blanca en ambos temas. */
val AvatarColors = listOf(
    Color(0xFFC2364A), Color(0xFFC2185B), Color(0xFF8E24AA), Color(0xFF5E35B1), Color(0xFF3949AB), Color(0xFF1E6FD0),
    Color(0xFF00809B), Color(0xFF00897B), Color(0xFF3D8B40), Color(0xFF6B8200), Color(0xFFB26A00), Color(0xFFD1501F),
)

private val LightNicks = listOf(
    Color(0xFFB3261E), Color(0xFFB0124F), Color(0xFF8E24AA), Color(0xFF5E35B1), Color(0xFF3949AB), Color(0xFF1558B0),
    Color(0xFF006A84), Color(0xFF00695C), Color(0xFF2E7D32), Color(0xFF526B00), Color(0xFF8F5200), Color(0xFFB5360C),
)

private val DarkNicks = listOf(
    Color(0xFFFFB4AB), Color(0xFFFFB0C8), Color(0xFFE7B0FF), Color(0xFFCDBDFF), Color(0xFFB9C3FF), Color(0xFFA8C8FF),
    Color(0xFF86D2EA), Color(0xFF80D5C8), Color(0xFFA5D6A7), Color(0xFFC5D86D), Color(0xFFFFCC80), Color(0xFFFFB59D),
)

/** Cada apodo tiene siempre el mismo color (sin distinguir mayúsculas). */
fun nickIndex(nick: String): Int {
    var h = 7
    for (c in Irc.lower(nick)) h = h * 31 + c.code
    return Math.floorMod(h, AvatarColors.size)
}

fun avatarColor(name: String): Color = AvatarColors[nickIndex(name)]

private fun ondaColors(scheme: ColorScheme, dark: Boolean) = OndaColors(
    dark = dark,
    bubbleOther = scheme.surfaceContainerHigh,
    onBubbleOther = scheme.onSurface,
    bubbleSelf = scheme.primaryContainer,
    onBubbleSelf = scheme.onPrimaryContainer,
    mention = if (dark) Color(0xFFFFB95C) else Color(0xFF9A5B00),
    mentionContainer = if (dark) Color(0xFF4A3508) else Color(0xFFFFE7C2),
    onMentionContainer = if (dark) Color(0xFFFFE7C2) else Color(0xFF2B1700),
    online = if (dark) Color(0xFF7BDB8F) else Color(0xFF1E8E3E),
    away = if (dark) Color(0xFFFFCC80) else Color(0xFFB26A00),
    link = scheme.primary,
    nicks = if (dark) DarkNicks else LightNicks,
)

private val LocalOndaColors = staticCompositionLocalOf { ondaColors(LightScheme, false) }

object Onda {
    val colors: OndaColors
        @Composable @ReadOnlyComposable
        get() = LocalOndaColors.current
}

private val OndaShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun OndaTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val ctx = LocalContext.current
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else if (dark) {
        DarkScheme
    } else {
        LightScheme
    }
    CompositionLocalProvider(LocalOndaColors provides ondaColors(scheme, dark)) {
        MaterialTheme(colorScheme = scheme, shapes = OndaShapes, typography = Typography(), content = content)
    }
}
