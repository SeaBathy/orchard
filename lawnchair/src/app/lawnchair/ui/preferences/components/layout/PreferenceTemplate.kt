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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.settings.IosChevron
import app.lawnchair.ios.settings.IosSettingsDefaults
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.iosValueColor
import app.lawnchair.ui.util.addIf

/***
 * A template used to create most preference-related components in the Preference UI.
 *
 * Styled like an Orchard Settings cell: at least 48dp tall (reference points), 17sp title, optional grey subtitle,
 * optional grey [value] on the trailing side and an optional disclosure chevron ([showChevron]).
 */
@Suppress("ktlint:compose:modifier-not-used-at-root")
@Composable
fun PreferenceTemplate(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    enabled: Boolean = true,
    applyPaddings: Boolean = true,
    horizontalPadding: Dp = IosSettingsDefaults.RowHorizontalPadding,
    verticalPadding: Dp = IosSettingsDefaults.RowVerticalPadding,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    description: @Composable () -> Unit = {},
    startWidget: (@Composable () -> Unit)? = null,
    endWidget: (@Composable () -> Unit)? = null,
    value: String? = null,
    showChevron: Boolean = false,
) {
    Column {
        Row(
            verticalAlignment = verticalAlignment,
            modifier = modifier
                .heightIn(min = IosSettingsDefaults.RowMinHeight)
                .height(IntrinsicSize.Min)
                .semantics(mergeDescendants = true) {}
                .fillMaxWidth()
                .addIf(applyPaddings) {
                    padding(horizontal = horizontalPadding, vertical = verticalPadding)
                },
        ) {
            startWidget?.let {
                startWidget()
                if (applyPaddings) {
                    Spacer(modifier = Modifier.requiredWidth(IosSettingsDefaults.LeadingGap))
                }
            }
            Row(
                modifier = contentModifier
                    .weight(1f)
                    .addIf(!enabled) {
                        alpha(0.38f)
                    },
                verticalAlignment = verticalAlignment,
            ) {
                Column(Modifier.weight(1f)) {
                    CompositionLocalProvider(
                        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                        LocalTextStyle provides IosTextStyles.Body,
                    ) {
                        title()
                    }
                    CompositionLocalProvider(
                        LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
                        LocalTextStyle provides IosTextStyles.Subtitle,
                    ) {
                        description()
                    }
                }
            }
            if (value != null || endWidget != null || showChevron) {
                if (applyPaddings) {
                    Spacer(modifier = Modifier.requiredWidth(12.dp))
                }
                if (value != null) {
                    Text(
                        text = value,
                        style = IosTextStyles.Body,
                        color = iosValueColor(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .widthIn(max = 180.dp)
                            .addIf(!enabled) { alpha(0.38f) },
                    )
                    if (endWidget != null) {
                        Spacer(modifier = Modifier.requiredWidth(8.dp))
                    }
                }
                endWidget?.let {
                    endWidget()
                }
                if (showChevron) {
                    Spacer(modifier = Modifier.requiredWidth(if (value != null || endWidget != null) 10.dp else 0.dp))
                    IosChevron(
                        modifier = Modifier
                            .requiredWidth(8.dp)
                            .height(14.dp)
                            .addIf(!enabled) { alpha(0.38f) },
                    )
                    if (!applyPaddings) {
                        Spacer(modifier = Modifier.requiredWidth(IosSettingsDefaults.RowHorizontalPadding))
                    }
                }
            }
        }
    }
}
