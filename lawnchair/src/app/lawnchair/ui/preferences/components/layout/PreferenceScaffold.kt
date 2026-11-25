
/*
 * Copyright 2022, Lawnchair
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

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import app.lawnchair.ios.settings.iosGroupedBackground

@Composable
fun PreferenceScaffold(
    label: String,
    isExpandedScreen: Boolean,
    modifier: Modifier = Modifier,
    backArrowVisible: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = { BottomSpacer() },
    largeTitle: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    // The reference navigation bar never collapses; the scroll containers report how far the content
    // has scrolled so the bar can show its background/separator and collapse a large title.
    val navBarScrollState = remember { NavBarScrollState() }
    Scaffold(
        modifier = modifier,
        containerColor = iosGroupedBackground(),
        topBar = {
            TopBar(
                backArrowVisible = backArrowVisible,
                label = label,
                isExpandedScreen = isExpandedScreen,
                actions = actions,
                scrollState = navBarScrollState,
                largeTitle = largeTitle,
            )
        },
        bottomBar = bottomBar,
    ) {
        CompositionLocalProvider(LocalNavBarScrollState provides navBarScrollState) {
            content(it)
        }
    }
}
