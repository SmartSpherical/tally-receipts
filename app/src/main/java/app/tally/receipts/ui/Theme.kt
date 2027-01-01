package app.tally.receipts.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

private val Light = lightColorScheme(
    primary = Color(0xFF0E4F42), onPrimary = Color.White, primaryContainer = Color(0xFFD3E8E1), onPrimaryContainer = Color(0xFF06302A),
    background = Color(0xFFF3F5F4), onBackground = Color(0xFF121816), surface = Color(0xFFF3F5F4), onSurface = Color(0xFF121816),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFE9EDEB), surfaceContainerHighest = Color(0xFFE1E6E4),
    onSurfaceVariant = Color(0xFF5A6662), outline = Color(0xFFB9C3BF), outlineVariant = Color(0xFFDDE3E0), secondaryContainer = Color(0xFFD3E8E1), onSecondaryContainer = Color(0xFF06302A),
    inverseSurface = Color(0xFF1B2421), inverseOnSurface = Color(0xFFEEF2F0), inversePrimary = Color(0xFF8FD3BF),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8FD3BF), onPrimary = Color(0xFF04261F), primaryContainer = Color(0xFF17443A), onPrimaryContainer = Color(0xFFCDEBE1),
    background = Color(0xFF0E1211), onBackground = Color(0xFFE8EDEB), surface = Color(0xFF0E1211), onSurface = Color(0xFFE8EDEB),
    surfaceContainerLowest = Color(0xFF181E1C), surfaceContainerLow = Color(0xFF181E1C), surfaceContainer = Color(0xFF181E1C), surfaceContainerHigh = Color(0xFF232B28), surfaceContainerHighest = Color(0xFF2C3532),
    onSurfaceVariant = Color(0xFF9CA9A4), outline = Color(0xFF47534F), outlineVariant = Color(0xFF29322F), secondaryContainer = Color(0xFF17443A), onSecondaryContainer = Color(0xFFCDEBE1),
    inverseSurface = Color(0xFFE8EDEB), inverseOnSurface = Color(0xFF121816), inversePrimary = Color(0xFF0E4F42),
)

/** Digits of equal width, so amounts line up and don't jitter while typing. */
private const val TABULAR = "tnum"

private val Type = Typography().run {
    copy(
        displayMedium = TextStyle(fontSize = 46.sp, lineHeight = 52.sp, fontWeight = FontWeight.Medium, letterSpacing = (-1.4).sp, fontFeatureSettings = TABULAR),
        headlineLarge = TextStyle(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.9).sp),
        headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
        titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontFeatureSettings = TABULAR),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = TABULAR),
        labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    )
}

@Composable
fun TallyTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) Dark else Light, typography = Type,
    shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(28.dp)),
    content = content,
)

/** Rounded at the top, torn off at the bottom. */
object ReceiptShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val r = 22.dp.toPx(); val tooth = 7.dp.toPx(); val n = (size.width / 14.dp.toPx()).toInt().coerceAtLeast(1); val step = size.width / n
        Outline.Generic(Path().apply {
            moveTo(0f, r); quadraticTo(0f, 0f, r, 0f); lineTo(size.width - r, 0f); quadraticTo(size.width, 0f, size.width, r)
            lineTo(size.width, size.height - tooth)
            for (i in n downTo 1) { lineTo((i - 0.5f) * step, size.height); lineTo((i - 1) * step, size.height - tooth) }
            close()
        })
    }
}
