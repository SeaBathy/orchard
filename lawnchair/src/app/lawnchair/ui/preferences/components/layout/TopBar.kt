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

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import app.lawnchair.ios.settings.IosBackButton
import app.lawnchair.ios.settings.IosSettingsDefaults
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.iosAccentColor
import app.lawnchair.ios.settings.iosBarColor
import app.lawnchair.ios.settings.iosGroupedBackground
import app.lawnchair.ios.settings.iosSeparatorColor
import app.lawnchair.ui.preferences.LocalNavController
import com.android.launcher3.R
import kotlin.math.max

/**
 * Titles of the screens on the back stack, keyed by [NavBackStackEntry.id]. Used to label the
 * Orchard back button with the parent screen's title (e.g. "< Settings").
 */
private val screenTitles = object : LinkedHashMap<String, String>() {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 64
}

private const val MAX_BACK_LABEL_LENGTH = 14

/** How far the content has to scroll before a large title collapses into the navigation bar. */
private val LargeTitleCollapseDistance = 40.dp

/**
 * How far (in px) the content of a preference screen is scrolled. Written by [PreferenceColumn] /
 * [PreferenceLazyColumn] from their real scroll state and read by the [TopBar].
 */
@Stable
class NavBarScrollState {
    var contentOffset by mutableFloatStateOf(0f)
}

val LocalNavBarScrollState = staticCompositionLocalOf<NavBarScrollState?> { null }

/**
 * A reference navigation bar: a centered 17sp semibold title, a blue back button (chevron + parent
 * title, or "Back") on the leading side and the [actions] (tinted blue) on the trailing side.
 *
 * When [largeTitle] is true the screen shows its own [LargeTitle] as the first list item (see
 * [PreferenceLayout]) and the small centered title only fades in once that has scrolled away.
 */
@Composable
fun TopBar(
    backArrowVisible: Boolean,
    label: String,
    isExpandedScreen: Boolean,
    modifier: Modifier = Modifier,
    scrollState: NavBarScrollState? = null,
    actions: @Composable RowScope.() -> Unit = {},
    largeTitle: Boolean = false,
) {
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher

    // Remember this screen's title so that child screens can show it in their back button.
    val backStackEntry = LocalViewModelStoreOwner.current as? NavBackStackEntry
    if (backStackEntry != null) {
        SideEffect { screenTitles[backStackEntry.id] = label }
    }

    val collapseDistancePx = with(LocalDensity.current) { LargeTitleCollapseDistance.toPx() }
    val scrolled by remember(scrollState) {
        derivedStateOf { (scrollState?.contentOffset ?: 0f) > 1f }
    }
    val largeTitleCollapsed by remember(scrollState, collapseDistancePx) {
        derivedStateOf { (scrollState?.contentOffset ?: 0f) > collapseDistancePx }
    }
    val showTitle = !largeTitle || largeTitleCollapsed
    val showBarBackground = if (largeTitle) largeTitleCollapsed else scrolled

    val titleAlpha by animateFloatAsState(if (showTitle) 1f else 0f, label = "navTitleAlpha")
    val barProgress by animateFloatAsState(if (showBarBackground) 1f else 0f, label = "navBarBackground")
    val barColor = lerp(iosGroupedBackground(), iosBarColor(), barProgress)
    val separatorColor = iosSeparatorColor()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(barColor)
            .drawBehind {
                if (barProgress > 0f) {
                    drawRect(
                        color = separatorColor,
                        alpha = barProgress,
                        topLeft = Offset(0f, size.height - 1f),
                        size = Size(size.width, 1f),
                    )
                }
            }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
        NavigationBarLayout(
            modifier = Modifier
                .fillMaxWidth()
                .height(IosSettingsDefaults.NavBarHeight),
            navigation = {
                if (backArrowVisible) {
                    IosBackButton(
                        label = rememberBackLabel(),
                        onClick = { backDispatcher?.onBackPressed() },
                    )
                }
            },
            title = {
                Text(
                    text = label,
                    style = IosTextStyles.NavTitle,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(horizontal = 8.dp)
                        .alpha(titleAlpha)
                        .semantics { heading() },
                )
            },
            actions = {
                CompositionLocalProvider(LocalContentColor provides iosAccentColor()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 4.dp),
                        content = actions,
                    )
                }
            },
        )
    }
}

/**
 * Large bold left-aligned title shown as the first item of a screen that uses a reference large title.
 */
@Composable
fun LargeTitle(
    label: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = label,
        style = IosTextStyles.LargeTitle,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

@Composable
private fun rememberBackLabel(): String {
    val fallback = stringResource(id = R.string.ios_settings_back)
    val navController = LocalNavController.current
    // Captured once, when this screen is first composed: at that moment the previous back stack
    // entry is this screen's parent.
    val parentTitle = remember {
        navController.previousBackStackEntry?.id?.let { screenTitles[it] }
    }
    return parentTitle?.takeIf { it.length <= MAX_BACK_LABEL_LENGTH } ?: fallback
}

/**
 * Places [navigation] at the start, [actions] at the end and [title] truly centered, giving the
 * title as much width as possible without overlapping either side.
 */
@Composable
private fun NavigationBarLayout(
    navigation: @Composable () -> Unit,
    title: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        modifier = modifier,
        content = {
            Box { navigation() }
            Box { title() }
            Box { actions() }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val navigationPlaceable = measurables[0].measure(loose)
        val actionsPlaceable = measurables[2].measure(loose)
        val sideWidth = max(navigationPlaceable.width, actionsPlaceable.width)
        val titleMaxWidth = (constraints.maxWidth - sideWidth * 2).coerceAtLeast(0)
        val titlePlaceable = measurables[1].measure(loose.copy(maxWidth = titleMaxWidth))
        val width = constraints.maxWidth
        val height = if (constraints.hasBoundedHeight) {
            constraints.maxHeight
        } else {
            maxOf(navigationPlaceable.height, titlePlaceable.height, actionsPlaceable.height)
        }
        layout(width, height) {
            navigationPlaceable.placeRelative(0, (height - navigationPlaceable.height) / 2)
            titlePlaceable.place((width - titlePlaceable.width) / 2, (height - titlePlaceable.height) / 2)
            actionsPlaceable.placeRelative(width - actionsPlaceable.width, (height - actionsPlaceable.height) / 2)
        }
    }
}
