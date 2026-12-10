package ai.fonado.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import ai.fonado.android.R

internal val FonadoGreen = Color(0xFF96B914)
internal val FonadoAnthracite = Color(0xFF373737)
private val Manrope = FontFamily(
    Font(R.font.manrope_regular, FontWeight.Normal),
    Font(R.font.manrope_semibold, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold)
)
private val FonadoTypography = Typography(
    displayLarge = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 42.sp),
    headlineLarge = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 42.sp),
    headlineMedium = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 36.sp),
    headlineSmall = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 24.sp),
    titleSmall = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 25.sp),
    bodyMedium = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 23.sp),
    bodySmall = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 22.sp),
    labelMedium = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp),
    labelSmall = TextStyle(fontFamily = Manrope, fontWeight = FontWeight.Normal, fontSize = 11.sp, lineHeight = 16.sp)
)

@Composable
fun FonadoTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFFC8D741), onPrimary = FonadoAnthracite,
        primaryContainer = Color(0xFF42462A), onPrimaryContainer = Color(0xFFF2F2F2),
        secondary = Color(0xFFC8D741), onSecondary = FonadoAnthracite,
        secondaryContainer = Color(0xFF42462A), onSecondaryContainer = Color(0xFFF2F2F2),
        surfaceContainerLowest = Color(0xFF212121), surfaceContainerLow = FonadoAnthracite,
        surfaceContainer = FonadoAnthracite, surfaceContainerHigh = FonadoAnthracite,
        surfaceContainerHighest = Color(0xFF424242), surfaceBright = Color(0xFF424242), surfaceDim = Color(0xFF212121),
        surfaceTint = Color(0xFFC8D741),
        background = Color(0xFF212121), onBackground = Color(0xFFF2F2F2),
        surface = FonadoAnthracite, onSurface = Color(0xFFF2F2F2),
        surfaceVariant = Color(0xFF424242), onSurfaceVariant = Color(0xFFBDBDBD),
        outline = Color(0xFF666666), error = Color(0xFFFF9E9E)
    ) else lightColorScheme(
        primary = Color(0xFF586F0C), onPrimary = Color.White,
        primaryContainer = Color(0xFFE8EBD9), onPrimaryContainer = FonadoAnthracite,
        secondary = Color(0xFF586F0C), onSecondary = Color.White,
        secondaryContainer = Color(0xFFE8EBD9), onSecondaryContainer = FonadoAnthracite,
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
        surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
        surfaceContainerHighest = Color(0xFFF2F2F2), surfaceBright = Color.White, surfaceDim = Color(0xFFF2F2F2),
        surfaceTint = Color(0xFF586F0C),
        background = Color(0xFFF2F2F2), onBackground = FonadoAnthracite,
        surface = Color.White, onSurface = FonadoAnthracite,
        surfaceVariant = Color(0xFFE8E8E8), onSurfaceVariant = Color(0xFF6C6C6C),
        outline = Color(0xFFAAAAAA), error = Color(0xFFB3261E)
    )
    MaterialTheme(colorScheme = colors, typography = FonadoTypography, content = content)
}
