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

import android.R as AndroidR
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.settings.IosSettingsDefaults
import app.lawnchair.ios.settings.iosAccentColor
import app.lawnchair.preferences.PreferenceAdapter
import app.lawnchair.ui.ModalBottomSheetContent
import app.lawnchair.ui.preferences.components.layout.PreferenceDivider
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.theme.preferenceGroupColor
import app.lawnchair.ui.util.bottomSheetHandler

@Composable
fun <T> ListPreference(
    adapter: PreferenceAdapter<T>,
    entries: List<ListPreferenceEntry<T>>,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    description: String? = null,
    endWidget: (@Composable () -> Unit)? = null,
) {
    ListPreference(
        entries = entries,
        value = adapter.state.value,
        onValueChange = adapter::onChange,
        label = label,
        modifier = modifier,
        enabled = enabled,
        description = description,
        endWidget = endWidget,
    )
}

@Composable
fun <T> ListPreference(
    entries: List<ListPreferenceEntry<T>>,
    value: T,
    onValueChange: (T) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    description: String? = null,
    endWidget: (@Composable () -> Unit)? = null,
) {
    val bottomSheetHandler = bottomSheetHandler
    // Orchard: the current value is shown in grey on the trailing side, followed by a chevron.
    val currentValueLabel = entries
        .firstOrNull { it.value == value }
        ?.label?.invoke()

    PreferenceTemplate(
        title = { Text(text = label) },
        description = { description?.let { Text(text = it) } },
        enabled = enabled,
        endWidget = endWidget,
        value = currentValueLabel,
        showChevron = true,
        modifier = modifier.clickable(enabled) {
            bottomSheetHandler.show {
                ModalBottomSheetContent(
                    title = { Text(label) },
                    buttons = {
                        TextButton(onClick = { bottomSheetHandler.hide() }) {
                            Text(text = stringResource(id = AndroidR.string.cancel))
                        }
                    },
                ) {
                    ListPreferenceChoices(
                        entries = entries,
                        value = value,
                        onSelect = {
                            onValueChange(it)
                            bottomSheetHandler.hide()
                        },
                    )
                }
            }
        },
    )
}

/**
 * The choices of a list preference, shown like a reference selection list: an inset rounded card of
 * rows with a blue checkmark on the selected one.
 */
@Composable
private fun <T> ListPreferenceChoices(
    entries: List<ListPreferenceEntry<T>>,
    value: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = iosAccentColor()
    Surface(
        modifier = modifier.padding(horizontal = IosSettingsDefaults.CardHorizontalMargin),
        shape = IosSettingsDefaults.CardShape,
        color = preferenceGroupColor(),
    ) {
        LazyColumn {
            itemsIndexed(entries) { index, item ->
                if (index > 0) {
                    PreferenceDivider()
                }
                val selected = item.value == value
                PreferenceTemplate(
                    enabled = item.enabled,
                    title = { Text(item.label()) },
                    modifier = Modifier.clickable(item.enabled) {
                        onSelect(item.value)
                    },
                    endWidget = {
                        item.endWidget?.let {
                            it()
                            Spacer(modifier = Modifier.width(12.dp))
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(24.dp),
                        ) {
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = accent,
                                )
                            }
                        }
                    },
                )
            }
        }
    }
}

class ListPreferenceEntry<T>(
    val value: T,
    val enabled: Boolean = true,
    val endWidget: (@Composable () -> Unit)? = null,
    val label: @Composable () -> String,
)
