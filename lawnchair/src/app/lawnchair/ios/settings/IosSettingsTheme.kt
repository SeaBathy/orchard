package app.lawnchair.ios.settings

import app.lawnchair.ui.theme.InterFontFamily
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Design tokens used to make the launcher's own settings UI look like the reference Settings.
 */
object IosColors {
    // System tint colors (light appearance), used for icon tiles and accents.
    val Blue = Color(0xFF007AFF)
    val BlueDark = Color(0xFF0A84FF)
    val Green = Color(0xFF34C759)
    val Orange = Color(0xFFFF9500)
    val Red = Color(0xFFFF3B30)
    val RedDark = Color(0xFFFF453A)
    val Purple = Color(0xFFAF52DE)
    val Indigo = Color(0xFF5856D6)
    val Teal = Color(0xFF30B0C7)
    val Cyan = Color(0xFF32ADE6)
    val Pink = Color(0xFFFF2D55)
    val Yellow = Color(0xFFFFCC00)
    val Gray = Color(0xFF8E8E93)

    val GroupedBackgroundLight = Color(0xFFF2F2F7)
    val GroupedBackgroundDark = Color(0xFF000000)
    val CardLight = Color(0xFFFFFFFF)
    val CardDark = Color(0xFF1C1C1E)
    val SeparatorLight = Color(0xFFC6C6C8)
    val SeparatorDark = Color(0xFF38383A)
    val HeaderLight = Color(0xFF6D6D72)
    val HeaderDark = Color(0xFF8D8D93)
    val ValueLight = Color(0xFF8A8A8E)
    val ValueDark = Color(0xFF8D8D93)
    val ChevronLight = Color(0xFFC4C4C7)
    val ChevronDark = Color(0xFF5A5A5F)
    val SwitchOffLight = Color(0xFFE9E9EA)
    val SwitchOffDark = Color(0xFF39393D)
    val SliderTrackLight = Color(0xFFE3E3E6)
    val SliderTrackDark = Color(0xFF3A3A3D)
    val HighlightLight = Color(0xFFD1D1D6)
    val HighlightDark = Color(0xFF3A3A3C)
    val FillLight = Color(0xFFE3E3E8)
    val FillDark = Color(0xFF1C1C1F)
    val SegmentSelectedLight = Color(0xFFFFFFFF)
    val SegmentSelectedDark = Color(0xFF636366)
    val BarLight = Color(0xF7F9F9F9)
    val BarDark = Color(0xF71D1D1D)
}

object IosSettingsDefaults {
    /** reference cells are 44pt tall; 1pt ≈ 1.086dp on our reference screen, so 48dp. */
    val RowMinHeight = 48.dp
    val RowVerticalPadding = 11.dp
    val RowHorizontalPadding = 16.dp
    val CardHorizontalMargin = 16.dp
    val CardCornerRadius = 12.dp
    val CardShape = RoundedCornerShape(CardCornerRadius)
    val IconTileSize = 29.dp
    val IconTileCornerRadius = 7.dp

    /** Gap between a leading widget (e.g. an icon tile) and the row text. */
    val LeadingGap = 16.dp

    /** Separator inset (on top of the default 16dp row padding) for rows with a 29dp icon tile. */
    val IconTileDividerIndent = IconTileSize + LeadingGap
    val NavBarHeight = 44.dp
}

object IosTextStyles {
    val LargeTitle = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 34.sp,
        lineHeight = 41.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.sp,
    )
    val NavTitle = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    )
    val Body = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    )
    val Subtitle = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    )
    val Footnote = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    )
    val Segment = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    )
}

/**
 * Whether the current Material color scheme is dark. Derived from the scheme itself so that the
 * reference tokens always follow whichever theme is actually applied (including previews).
 */
val isIosDark: Boolean
    @Composable
    @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.background.luminance() < 0.5f

@Composable
@ReadOnlyComposable
private fun pick(light: Color, dark: Color) = if (isIosDark) dark else light

@Composable
@ReadOnlyComposable
fun iosGroupedBackground() = pick(IosColors.GroupedBackgroundLight, IosColors.GroupedBackgroundDark)

@Composable
@ReadOnlyComposable
fun iosCardColor() = pick(IosColors.CardLight, IosColors.CardDark)

@Composable
@ReadOnlyComposable
fun iosSeparatorColor() = pick(IosColors.SeparatorLight, IosColors.SeparatorDark)

@Composable
@ReadOnlyComposable
fun iosHeaderColor() = pick(IosColors.HeaderLight, IosColors.HeaderDark)

@Composable
@ReadOnlyComposable
fun iosValueColor() = pick(IosColors.ValueLight, IosColors.ValueDark)

@Composable
@ReadOnlyComposable
fun iosChevronColor() = pick(IosColors.ChevronLight, IosColors.ChevronDark)

@Composable
@ReadOnlyComposable
fun iosAccentColor() = pick(IosColors.Blue, IosColors.BlueDark)

@Composable
@ReadOnlyComposable
fun iosLabelColor() = pick(Color.Black, Color.White)

@Composable
@ReadOnlyComposable
fun iosSwitchOffTrackColor() = pick(IosColors.SwitchOffLight, IosColors.SwitchOffDark)

@Composable
@ReadOnlyComposable
fun iosSliderTrackColor() = pick(IosColors.SliderTrackLight, IosColors.SliderTrackDark)

@Composable
@ReadOnlyComposable
fun iosFillColor() = pick(IosColors.FillLight, IosColors.FillDark)

@Composable
@ReadOnlyComposable
fun iosSegmentSelectedColor() = pick(IosColors.SegmentSelectedLight, IosColors.SegmentSelectedDark)

@Composable
@ReadOnlyComposable
fun iosBarColor() = pick(IosColors.BarLight, IosColors.BarDark)

/**
 * Re-maps a Material color scheme onto reference system colors (grouped backgrounds, white/#1C1C1E
 * cards, reference blue accent, reference separators) so that every Material component used by the settings
 * screens picks up the reference look.
 */
fun ColorScheme.toIosColorScheme(dark: Boolean): ColorScheme = if (dark) {
    copy(
        primary = IosColors.BlueDark,
        onPrimary = Color.White,
        primaryContainer = Color(0xFF0B3A6E),
        onPrimaryContainer = Color(0xFFD9EAFF),
        inversePrimary = IosColors.Blue,
        secondary = IosColors.BlueDark,
        onSecondary = Color.White,
        secondaryContainer = Color(0xFF2C2C2E),
        onSecondaryContainer = Color.White,
        background = IosColors.GroupedBackgroundDark,
        onBackground = Color.White,
        surface = IosColors.GroupedBackgroundDark,
        onSurface = Color.White,
        surfaceVariant = Color(0xFF2C2C2E),
        onSurfaceVariant = IosColors.HeaderDark,
        surfaceTint = Color.Transparent,
        error = IosColors.RedDark,
        onError = Color.White,
        errorContainer = Color(0xFF3B1512),
        onErrorContainer = Color(0xFFFFDAD6),
        outline = Color(0xFF545458),
        outlineVariant = IosColors.SeparatorDark,
        surfaceBright = IosColors.CardDark,
        surfaceDim = IosColors.GroupedBackgroundDark,
        surfaceContainerLowest = IosColors.CardDark,
        surfaceContainerLow = IosColors.CardDark,
        surfaceContainer = IosColors.CardDark,
        surfaceContainerHigh = IosColors.CardDark,
        surfaceContainerHighest = Color(0xFF2C2C2E),
    )
} else {
    copy(
        primary = IosColors.Blue,
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD9EAFF),
        onPrimaryContainer = Color(0xFF00316B),
        inversePrimary = IosColors.BlueDark,
        secondary = IosColors.Blue,
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE5E5EA),
        onSecondaryContainer = Color.Black,
        background = IosColors.GroupedBackgroundLight,
        onBackground = Color.Black,
        surface = IosColors.GroupedBackgroundLight,
        onSurface = Color.Black,
        surfaceVariant = Color(0xFFE5E5EA),
        onSurfaceVariant = IosColors.HeaderLight,
        surfaceTint = Color.Transparent,
        error = IosColors.Red,
        onError = Color.White,
        errorContainer = Color(0xFFFFE5E3),
        onErrorContainer = Color(0xFF7A1A14),
        outline = Color(0xFFC7C7CC),
        outlineVariant = IosColors.SeparatorLight,
        surfaceBright = IosColors.CardLight,
        surfaceDim = IosColors.GroupedBackgroundLight,
        surfaceContainerLowest = IosColors.CardLight,
        surfaceContainerLow = IosColors.CardLight,
        surfaceContainer = IosColors.CardLight,
        surfaceContainerHigh = IosColors.CardLight,
        surfaceContainerHighest = Color(0xFFE5E5EA),
    )
}
