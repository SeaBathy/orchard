package app.lawnchair.gestures.handlers

import android.content.Context
import app.lawnchair.LawnchairLauncher
import app.lawnchair.ios.spotlight.SpotlightView

/**
 * "Open app search": on the home screen this opens the Orchard Spotlight overlay
 * ([SpotlightView]); elsewhere it falls back to the App Library (all apps) search with the
 * keyboard up. The App Library keeps its own search field either way.
 */
class OpenAppSearchGestureHandler(context: Context) : OpenAppDrawerGestureHandler(context) {

    override suspend fun onTrigger(launcher: LawnchairLauncher) {
        if (SpotlightView.show(launcher)) return
        super.onTrigger(launcher)
        launcher.appsView.searchUiManager.editText?.showKeyboard()
    }
}
