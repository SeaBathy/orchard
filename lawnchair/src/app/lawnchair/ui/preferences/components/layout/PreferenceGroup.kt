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

package app.lawnchair.ui.preferences.components.layout

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.settings.IosSettingsDefaults
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.iosHeaderColor
import app.lawnchair.ui.theme.dividerColor
import app.lawnchair.ui.theme.preferenceGroupColor
import java.util.Locale

/**
 * A reference "inset grouped" section: optional uppercase grey header, a rounded card holding the
 * rows (separated by hairlines that start after the row's leading padding) and an optional
 * grey footer.
 */
@Composable
fun PreferenceGroup(
    modifier: Modifier = Modifier,
    heading: String? = null,
    description: String? = null,
    showDescription: Boolean = true,
    showDividers: Boolean = true,
    dividerStartIndent: Dp = 0.dp,
    dividerEndIndent: Dp = 0.dp,
    dividersToSkip: Int = 0,
    dividerColor: Color = dividerColor(),
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier,
    ) {
        PreferenceGroupHeading(heading)
        Surface(
            modifier = Modifier.padding(horizontal = IosSettingsDefaults.CardHorizontalMargin),
            shape = IosSettingsDefaults.CardShape,
            color = preferenceGroupColor(),
        ) {
            if (showDividers) {
                DividerColumn(
                    startIndent = dividerStartIndent,
                    endIndent = dividerEndIndent,
                    content = content,
                    dividersToSkip = dividersToSkip,
                    color = dividerColor,
                )
            } else {
                Column {
                    content()
                }
            }
        }
        PreferenceGroupDescription(description = description, showDescription = showDescription)
    }
}

@Composable
fun PreferenceGroupHeading(
    heading: String?,
    modifier: Modifier = Modifier,
) {
    if (heading != null) {
        Column(
            modifier = modifier
                .padding(start = 32.dp, end = 32.dp, top = 18.dp, bottom = 7.dp)
                .fillMaxWidth(),
        ) {
            Text(
                text = heading.uppercase(Locale.getDefault()),
                style = IosTextStyles.Footnote,
                color = iosHeaderColor(),
                modifier = Modifier.semantics { this.heading() },
            )
        }
    } else {
        Spacer(modifier = modifier.requiredHeight(20.dp))
    }
}

@Composable
fun PreferenceGroupDescription(
    modifier: Modifier = Modifier,
    description: String? = null,
    showDescription: Boolean = true,
) {
    description?.let {
        ExpandAndShrink(
            modifier = modifier,
            visible = showDescription,
        ) {
            Row(modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 7.dp)) {
                Text(
                    text = it,
                    style = IosTextStyles.Footnote,
                    color = iosHeaderColor(),
                )
            }
        }
    }
}
