package cz.sperlich.soubory.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.Nastaveni
import cz.sperlich.soubory.Vzhled

private val Svetle = lightColorScheme(
    primary = Color(0xFF0B6B62), onPrimary = Color.White,
    primaryContainer = Color(0xFFB9EDE4), onPrimaryContainer = Color(0xFF00201C),
    secondary = Color(0xFF4A635F), onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCE8E2), onSecondaryContainer = Color(0xFF05201C),
    tertiary = Color(0xFF7A5900), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDEA1), onTertiaryContainer = Color(0xFF261900),
    background = Color(0xFFF5FAF8), onBackground = Color(0xFF171D1B),
    surface = Color(0xFFF5FAF8), onSurface = Color(0xFF171D1B),
    surfaceVariant = Color(0xFFDAE5E1), onSurfaceVariant = Color(0xFF3F4946),
    outline = Color(0xFF6F7976), outlineVariant = Color(0xFFBEC9C5),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEFF5F2),
    surfaceContainer = Color(0xFFE9EFEC), surfaceContainerHigh = Color(0xFFE3EAE7), surfaceContainerHighest = Color(0xFFDEE4E1),
)

private val Tmave = darkColorScheme(
    primary = Color(0xFF83D5C8), onPrimary = Color(0xFF003731),
    primaryContainer = Color(0xFF005048), onPrimaryContainer = Color(0xFFA0F2E4),
    secondary = Color(0xFFB1CCC6), onSecondary = Color(0xFF1C3531),
    secondaryContainer = Color(0xFF334B47), onSecondaryContainer = Color(0xFFCCE8E2),
    tertiary = Color(0xFFF1C04A), onTertiary = Color(0xFF402D00),
    tertiaryContainer = Color(0xFF5C4300), onTertiaryContainer = Color(0xFFFFDEA1),
    background = Color(0xFF0E1513), onBackground = Color(0xFFDDE4E1),
    surface = Color(0xFF0E1513), onSurface = Color(0xFFDDE4E1),
    surfaceVariant = Color(0xFF3F4946), onSurfaceVariant = Color(0xFFBEC9C5),
    outline = Color(0xFF899390), outlineVariant = Color(0xFF3F4946),
    surfaceContainerLowest = Color(0xFF090F0E), surfaceContainerLow = Color(0xFF171D1B),
    surfaceContainer = Color(0xFF1B211F), surfaceContainerHigh = Color(0xFF252B2A), surfaceContainerHighest = Color(0xFF303634),
)

private fun ColorScheme.cerne() = copy(
    background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0C100F), surfaceContainer = Color(0xFF121716), surfaceContainerHigh = Color(0xFF1A201E),
)

private val Tvary = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(28.dp)
)

private val Pismo = Typography().let {
    it.copy(
        headlineMedium = it.headlineMedium.copy(fontWeight = FontWeight.Bold),
        titleLarge = it.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = it.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun jeTmavy(): Boolean = when (Nastaveni.vzhled) {
    Vzhled.SYSTEM -> isSystemInDarkTheme()
    Vzhled.SVETLY -> false
    else -> true
}

@Composable
fun Tema(obsah: @Composable () -> Unit) {
    val tmave = jeTmavy()
    val ctx = LocalContext.current
    val z = when {
        Nastaveni.tapeta && Build.VERSION.SDK_INT >= 31 -> if (tmave) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        tmave -> Tmave
        else -> Svetle
    }
    MaterialTheme(if (Nastaveni.vzhled == Vzhled.CERNY) z.cerne() else z, Tvary, Pismo, obsah)
}
