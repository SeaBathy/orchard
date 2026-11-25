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
 *
 * Modified for Orchard: text only (no profile photos downloaded from the internet).
 */

package app.lawnchair.ui.preferences.about

import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate

/**
 * A row crediting a Lawnchair team member: name and role. Tapping it opens the member's page in
 * the browser.
 *
 * @param member The [TeamMember] data for the contributor.
 * @param modifier Optional [Modifier] for customization.
 */
@Composable
fun ContributorRow(
    member: TeamMember,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    PreferenceTemplate(
        title = { Text(text = member.name) },
        modifier = modifier.clickable { openUrl(context, member.socialUrl) },
        description = { Text(text = stringResource(member.role.descriptionResId)) },
    )
}
