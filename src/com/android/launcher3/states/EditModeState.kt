/*
 * Copyright (C) 2023 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.states

import android.content.Context
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.logging.StatsLogManager
import com.android.launcher3.views.ActivityContext

/**
 * Edit mode ("Edit home screen"), Orchard: unlike AOSP's home gardening state, the
 * workspace and the dock stay full size and in place (no shrink, no page panels, no
 * wallpaper zoom/blur or scrim); icons just jiggle and get a "-" badge
 * (see app.lawnchair.ios.EditModeController / JiggleController).
 *
 * Scale, translation, depth and workspace background alpha are intentionally left at the
 * [LauncherState] defaults (same as NORMAL). WorkspaceStateTransitionAnimation keeps the
 * CellLayout spring-loaded background off for this state.
 */
class EditModeState(id: Int) : LauncherState(id, StatsLogManager.LAUNCHER_STATE_HOME, STATE_FLAGS) {

    companion object {
        // FLAG_MULTI_PAGE is kept so the workspace doesn't clip jiggling icons at page edges
        // and side pages are drawn while flipping pages during a drag.
        private val STATE_FLAGS =
            (FLAG_MULTI_PAGE or
                FLAG_WORKSPACE_INACCESSIBLE or
                FLAG_DISABLE_RESTORE or
                FLAG_WORKSPACE_ICONS_CAN_BE_DRAGGED)
    }

    override fun <T> getTransitionDuration(context: T, isToState: Boolean): Int where
    T : Context?,
    T : ActivityContext? {
        return 150
    }

    override fun onLeavingState(launcher: Launcher?, toState: LauncherState?) {
        // cleanup any changes to workspace
    }
}
