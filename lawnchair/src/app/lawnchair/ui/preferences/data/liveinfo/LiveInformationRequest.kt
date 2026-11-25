package app.lawnchair.ui.preferences.data.liveinfo

import app.lawnchair.ui.preferences.data.liveinfo.model.LiveInformation

/**
 * Upstream Lawnchair downloads announcements and remote feature defaults ("live information")
 * from https://lawnchair.app/live-information.json every time Settings is opened.
 *
 * Orchard never contacts that server: it is Lawnchair's own news channel, and Orchard makes no
 * network request the user didn't ask for. This always returns `null` (nothing to show) without
 * any network access. [LiveInformationService] is unused and kept only to keep the upstream diff
 * small.
 */
@Suppress("FunctionOnlyReturningConstant", "RedundantSuspendModifier")
suspend fun getLiveInformation(): LiveInformation? = null
