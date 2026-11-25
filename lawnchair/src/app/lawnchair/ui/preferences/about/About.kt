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
 *
 * Modified for Orchard: rewritten as Orchard's About screen (privacy summary, credits, license),
 * without Lawnchair's update checker, GitHub requests and remote images.
 */

package app.lawnchair.ui.preferences.about

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.lawnchair.ios.settings.IosOwnAppIcon
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.NavigationActionPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.preferences.navigation.AboutLicenses
import com.android.launcher3.BuildConfig
import com.android.launcher3.R

/**
 * Orchard's About screen: app icon, name and version, a plain-language privacy summary, credits
 * (Orchard is based on Lawnchair and the Android Open Source Project, both credited with links)
 * and the license.
 *
 * Opening this screen makes no network request. Links only open the browser when tapped.
 */
@Composable
fun About(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showLicense by rememberSaveable { mutableStateOf(false) }
    val sourceUrl = stringResource(id = R.string.orchard_source_url)

    PreferenceLayout(
        label = stringResource(id = R.string.about_label),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        AboutHeader()

        PreferenceGroup(heading = stringResource(id = R.string.about_privacy_heading)) {
            AboutInfoRow(
                title = stringResource(id = R.string.about_privacy_no_data_title),
                summary = stringResource(id = R.string.about_privacy_no_data_summary),
            )
            AboutInfoRow(
                title = stringResource(id = R.string.about_privacy_network_title),
                summary = stringResource(id = R.string.about_privacy_network_summary),
            )
            AboutInfoRow(
                title = stringResource(id = R.string.about_privacy_crash_title),
                summary = stringResource(id = R.string.about_privacy_crash_summary),
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.about_credits_heading),
            description = stringResource(id = R.string.about_credits_footer),
        ) {
            AboutLinkRow(
                label = stringResource(id = R.string.about_credit_lawnchair),
                value = stringResource(id = R.string.about_credit_lawnchair_value),
                url = LAWNCHAIR_URL,
            )
            AboutLinkRow(
                label = stringResource(id = R.string.about_credit_lawnchair_source),
                value = stringResource(id = R.string.github),
                url = LAWNCHAIR_SOURCE_URL,
            )
            AboutLinkRow(
                label = stringResource(id = R.string.about_credit_aosp),
                value = stringResource(id = R.string.about_credit_aosp_value),
                url = AOSP_URL,
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.about_lawnchair_team_heading),
            description = stringResource(id = R.string.about_lawnchair_team_footer),
        ) {
            lawnchairTeam.forEach { member ->
                ContributorRow(member = member)
            }
        }

        PreferenceGroup(heading = stringResource(id = R.string.legal)) {
            PreferenceTemplate(
                title = { Text(text = stringResource(id = R.string.about_license)) },
                modifier = Modifier.clickable { showLicense = true },
                value = stringResource(id = R.string.about_license_value),
                showChevron = true,
            )
            NavigationActionPreference(
                label = stringResource(id = R.string.acknowledgements),
                destination = AboutLicenses,
            )
            if (sourceUrl.isNotBlank()) {
                AboutLinkRow(
                    label = stringResource(id = R.string.about_source_code),
                    url = sourceUrl,
                )
            }
        }
    }

    if (showLicense) {
        LicenseDialog(
            onDismiss = { showLicense = false },
            onOpenFullText = { openUrl(context, APACHE_LICENSE_URL) },
        )
    }
}

@Composable
private fun AboutHeader(
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top,
    ) {
        IosOwnAppIcon(size = 72.dp)
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(id = R.string.derived_app_name),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(id = R.string.about_version, BuildConfig.VERSION_DISPLAY_NAME),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(id = R.string.about_orchard_tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** A row that only shows information (title and a longer explanation). */
@Composable
private fun AboutInfoRow(
    title: String,
    summary: String,
    modifier: Modifier = Modifier,
) {
    PreferenceTemplate(
        title = { Text(text = title) },
        modifier = modifier,
        description = { Text(text = summary) },
    )
}

/** A row that opens [url] in the browser when tapped (and only then). */
@Composable
private fun AboutLinkRow(
    label: String,
    url: String,
    modifier: Modifier = Modifier,
    value: String? = null,
) {
    val context = LocalContext.current
    PreferenceTemplate(
        title = { Text(text = label) },
        modifier = modifier.clickable { openUrl(context, url) },
        value = value,
        showChevron = true,
    )
}

@Composable
private fun LicenseDialog(
    onDismiss: () -> Unit,
    onOpenFullText: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(id = android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onOpenFullText) {
                Text(text = stringResource(id = R.string.about_license_full_text))
            }
        },
        title = { Text(text = stringResource(id = R.string.about_license)) },
        text = {
            Text(
                text = stringResource(id = R.string.about_license_notice),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
    )
}

/** Opens [url] in the user's browser. Never called without a tap. */
internal fun openUrl(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "No app can open $url", e)
    }
}

private const val TAG = "OrchardAbout"
private const val LAWNCHAIR_URL = "https://lawnchair.app/"
private const val LAWNCHAIR_SOURCE_URL = "https://github.com/LawnchairLauncher/lawnchair"
private const val AOSP_URL = "https://source.android.com/"
private const val APACHE_LICENSE_URL = "https://www.apache.org/licenses/LICENSE-2.0"
