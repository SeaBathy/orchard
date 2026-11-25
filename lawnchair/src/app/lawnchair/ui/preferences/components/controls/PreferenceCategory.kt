/*
 * Copyright 2021, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.ui.preferences.components.controls

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosIconTile
import app.lawnchair.ios.settings.iosAccentColor
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.theme.LawnchairTheme
import app.lawnchair.ui.util.preview.PreviewLawnchair
import com.android.launcher3.R

/**
 * A navigation row of the settings dashboard, styled like the reference Settings: a white glyph on a
 * colored rounded-square tile, the title and a disclosure chevron. When [isSelected] (two-pane
 * layout) the row is highlighted in blue like the iPad Settings sidebar.
 */
@Composable
fun PreferenceCategory(
    label: String,
    @DrawableRes iconResource: Int,
    onNavigate: () -> Unit,
    modifier: Modifier = Modifier,
    isSelected: Boolean = false,
    description: String? = null,
    iconColor: Color = IosColors.Gray,
) {
    PreferenceTemplate(
        modifier = modifier
            .background(if (isSelected) iosAccentColor() else Color.Transparent)
            .clickable { onNavigate() },
        verticalPadding = 7.5.dp,
        title = {
            Text(
                text = label,
                color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
            )
        },
        description = {
            if (description != null) {
                Text(
                    text = description,
                    color = if (isSelected) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        startWidget = {
            IosIconTile(
                painter = painterResource(id = iconResource),
                color = iconColor,
            )
        },
        showChevron = !isSelected,
    )
}

@PreviewLawnchair
@Composable
private fun PreferenceCategoryPreview() {
    LawnchairTheme {
        PreferenceCategory(
            label = "Example",
            description = "Example description here",
            iconResource = R.drawable.ic_general,
            onNavigate = {},
            iconColor = IosColors.Blue,
        )
    }
}
