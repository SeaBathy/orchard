package app.lawnchair.ui.preferences.data.liveinfo

import androidx.compose.runtime.Composable

/**
 * Upstream Lawnchair fetches its announcements ("live information") from lawnchair.app here,
 * whenever the Settings start screen is shown.
 *
 * Orchard doesn't: opening Settings makes no network request (see [getLiveInformation]). Kept as
 * a no-op so the Settings screen that calls it doesn't need to change.
 */
@Composable
fun SyncLiveInformation() {
    // Intentionally empty: no network access.
}
