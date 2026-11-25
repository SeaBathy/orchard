package app.lawnchair.ui.preferences.components.layout

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.lawnchair.ios.settings.IosBackButton
import app.lawnchair.ios.settings.iosAccentColor
import app.lawnchair.ios.settings.iosFillColor
import app.lawnchair.ios.settings.iosGroupedBackground
import app.lawnchair.ios.settings.iosValueColor
import app.lawnchair.ui.theme.LawnchairTheme
import app.lawnchair.ui.util.preview.PreviewLawnchair
import com.android.launcher3.R

@Composable
fun PreferenceSearchScaffold(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: @Composable (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    Scaffold(
        modifier = modifier,
        containerColor = iosGroupedBackground(),
        topBar = {
            Surface(color = iosGroupedBackground()) {
                SearchBar(
                    value,
                    onValueChange,
                    backDispatcher,
                    placeholder = placeholder,
                    actions = actions,
                )
            }
        },
        bottomBar = { BottomSpacer() },
    ) {
        content(it)
    }
}

/**
 * Orchard search bar: blue back chevron, then a rounded grey search field with a magnifier
 * glyph and a clear button.
 */
@Composable
private fun SearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    backDispatcher: OnBackPressedDispatcher?,
    modifier: Modifier = Modifier,
    placeholder: @Composable (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .zIndex(1f)
            .statusBarsPadding()
            .padding(vertical = 6.dp)
            .padding(end = 16.dp)
            .fillMaxWidth()
            .height(44.dp),
    ) {
        IosBackButton(
            label = null,
            onClick = { backDispatcher?.onBackPressed() },
            contentDescription = stringResource(id = R.string.ios_settings_back),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .height(38.dp)
                .background(
                    color = iosFillColor(),
                    shape = RoundedCornerShape(10.dp),
                )
                .padding(start = 8.dp, end = 4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = iosValueColor(),
                modifier = Modifier.size(20.dp),
            )
            Box(modifier = Modifier.weight(1f)) {
                SearchTextField(
                    value,
                    onValueChange,
                ) {
                    if (placeholder != null) {
                        placeholder()
                    }
                }
            }
            Crossfade(value != "", label = "Close button animation") {
                if (it) {
                    Icon(
                        imageVector = Icons.Rounded.Cancel,
                        contentDescription = null,
                        tint = iosValueColor(),
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable { onValueChange("") }
                            .padding(6.dp),
                    )
                }
            }
        }
        CompositionLocalProvider(LocalContentColor provides iosAccentColor()) {
            Row(
                Modifier.fillMaxHeight(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: @Composable (() -> Unit)? = null,
) {
    val textStyle: TextStyle = LocalTextStyle.current

    val textColor = MaterialTheme.colorScheme.onSurface
    val mergedTextStyle = textStyle.merge(TextStyle(color = textColor))

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = @Composable { innerTextField ->
                OutlinedTextFieldDefaults.DecorationBox(
                    value = value,
                    innerTextField = innerTextField,
                    enabled = true,
                    singleLine = true,
                    visualTransformation = VisualTransformation.None,
                    interactionSource = remember { MutableInteractionSource() },
                    placeholder = placeholder,
                    colors = OutlinedTextFieldDefaults.colors(),
                    contentPadding = PaddingValues(4.dp),
                    container = {},
                )
            },
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            textStyle = mergedTextStyle,
        )
    }
}

@PreviewLawnchair
@Composable
private fun SearchTextFieldPreview() {
    LawnchairTheme {
        SearchTextField(
            value = "Example",
            onValueChange = {},
            placeholder = { Text("Example placeholder") },
        )
    }
}
