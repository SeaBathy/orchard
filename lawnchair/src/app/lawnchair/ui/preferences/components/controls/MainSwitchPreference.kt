package app.lawnchair.ui.preferences.components.controls

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.settings.IosSettingsDefaults
import app.lawnchair.ios.settings.IosSwitch
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.iosHeaderColor
import app.lawnchair.preferences.PreferenceAdapter
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.theme.preferenceGroupColor

/**
 * A toggle to enable a list of preferences.
 */
@Composable
fun MainSwitchPreference(
    adapter: PreferenceAdapter<Boolean>,
    label: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    MainSwitchPreference(
        checked = adapter.state.value,
        onCheckedChange = adapter::onChange,
        label = label,
        modifier = modifier,
        description = description,
        enabled = enabled,
        content = content,
    )
}

@Composable
fun MainSwitchPreference(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    MainSwitchPreference(
        checked = checked,
        onCheckedChange = onCheckedChange,
        label = label,
        modifier = modifier,
        enabled = enabled,
    )

    ExpandAndShrink(description != null) {
        if (description != null) {
            // Orchard section footer under the switch card.
            Row(
                modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 7.dp, bottom = 8.dp),
            ) {
                Text(
                    text = description,
                    style = IosTextStyles.Footnote,
                    color = iosHeaderColor(),
                )
            }
        }
    }
    Crossfade(targetState = checked, label = "") { targetState ->
        if (targetState) {
            Column {
                content()
            }
        }
    }
}

@Composable
fun MainSwitchPreference(
    checked: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    // A single-row reference card with a bold title and a reference switch (like "Wi-Fi" in Orchard Settings).
    Surface(
        modifier = modifier
            .padding(top = 12.dp)
            .padding(horizontal = IosSettingsDefaults.CardHorizontalMargin),
        shape = IosSettingsDefaults.CardShape,
        color = preferenceGroupColor(),
    ) {
        PreferenceTemplate(
            modifier = Modifier
                .toggleable(
                    value = checked,
                    interactionSource = null,
                    indication = null,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
            title = {
                Text(
                    text = label,
                    style = IosTextStyles.Body.copy(fontWeight = FontWeight.SemiBold),
                )
            },
            endWidget = {
                IosSwitch(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = enabled,
                )
            },
            enabled = enabled,
            verticalPadding = 7.dp,
        )
    }
}
