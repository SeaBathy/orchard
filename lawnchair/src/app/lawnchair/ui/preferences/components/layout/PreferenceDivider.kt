package app.lawnchair.ui.preferences.components.layout

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lawnchair.ui.theme.dividerColor

@Composable
fun PreferenceDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = 0.dp,
    endIndent: Dp = 0.dp,
) {
    // reference separators: hairline, inset by the row's leading padding, running to the trailing edge.
    HorizontalDivider(
        modifier = modifier
            .padding(start = startIndent + 16.dp, end = endIndent),
        thickness = with(LocalDensity.current) { 1.toDp() },
        color = dividerColor(),
    )
}
