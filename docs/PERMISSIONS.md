# Permissions

Orchard asks for a permission only when you use the feature that needs it, and everything it
reads stays on your phone. This is every permission in the app's merged manifest
(`AndroidManifest-common.xml`, `lawnchair/AndroidManifest.xml`, `quickstep/AndroidManifest.xml`,
`github/AndroidManifest.xml` and the libraries).

**Asked only when you use the feature (runtime permissions)**

| Permission | Why |
|---|---|
| `READ_CONTACTS` | Contacts in Spotlight results, after you tap *Allow Contacts in Search*. |
| `READ_CALENDAR` | The next event in the Calendar widget, asked when you tap the widget. |
| `ACCESS_COARSE_LOCATION` | *My Location* in the Weather widget (approximate location only, never precise). |
| `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_MEDIA_AUDIO`, `READ_EXTERNAL_STORAGE` | Optional file and media results in search (off by default). |
| `POST_NOTIFICATIONS` | Crash-report notifications and the "Recording the screen" notification (Android 13+). |
| `RECORD_AUDIO` | Sound from the microphone in a screen recording, asked the first time you record. Screen recordings are saved on the phone only. |
| `BLUETOOTH_CONNECT` | Bluetooth on/off state in Control Center and Android's own "turn on Bluetooth?" dialog (Android 12+). |
| `CALL_PHONE` | Inherited from Launcher3, for old "direct call" shortcuts made by other apps. Orchard never asks for it; Spotlight opens the dialer instead of calling. |

**Special access you turn on yourself in Android Settings**

| Permission / access | Why |
|---|---|
| Notification access (notification listener) | Notification Center, notifications on the lock screen, notification dots. |
| Accessibility service *Orchard Lock Screen & Gestures* | Showing Orchard's lock screen and edge swipe gestures. It receives no events and can't read the screen. Two exceptions, both off unless you turn them on: *Press Android's Switches for Me* looks for Android's own switch for about a second when you tap Wi-Fi, Mobile Data, Bluetooth or Airplane Mode in Control Center, and the Locked Apps settings *Lock From Everywhere* / *Lock Settings and Uninstalling* make Android tell the service which app comes to the front (its name only). |
| Accessibility service *Orchard* (from Lawnchair) | Only for gestures you set up: double-tap to lock, open Recents. Receives no events. |
| Device admin (optional) | The older way to lock the screen with double-tap to sleep. |
| `PACKAGE_USAGE_STATS` (Usage access) | App suggestions based on the apps you use. |
| `WRITE_SETTINGS` (Modify system settings) | The brightness slider in Control Center. |
| `ACCESS_NOTIFICATION_POLICY` (Do Not Disturb access) | Silent mode / Do Not Disturb in Control Center. |
| `MANAGE_EXTERNAL_STORAGE` (All files access, GitHub build only) | Optional "all files" results in search. |

**Granted automatically at install (normal permissions)**

| Permission | Why |
|---|---|
| `INTERNET` | Weather forecasts, web suggestions (if you turn them on) and crash-report upload (if you tap it). |
| `ACCESS_NETWORK_STATE` | Not trying to download forecasts while offline; network state in the status bar. |
| `ACCESS_WIFI_STATE` | Wi-Fi bars in the status bar and Wi-Fi state in Control Center. |
| `BLUETOOTH`, `BLUETOOTH_ADMIN` (Android 11 and older only) | Bluetooth on/off state and switch in Control Center. |
| `CHANGE_WIFI_STATE` (Android 9 and older only) | The Wi-Fi switch in Control Center. |
| `REQUEST_INSTALL_PACKAGES` | Only for *Wi-Fi & Bluetooth Switches*: installing the optional Orchard Switches helper that ships inside the app, after you tap *Turn On*. Android still asks you to confirm. |
| `QUERY_ALL_PACKAGES` | Seeing all installed apps, which a home screen has to do. |
| `SET_WALLPAPER`, `SET_WALLPAPER_HINTS` | Applying Orchard's wallpapers. |
| `REQUEST_DELETE_PACKAGES` | *Remove App*: opens Android's uninstall confirmation. |
| `EXPAND_STATUS_BAR` | Opening Android's notification shade / quick settings from gestures. |
| `VIBRATE` | Haptic feedback. |
| `POST_NOTIFICATIONS` | *Verification Codes*: Orchard's own small "Copy" banner when a message with a code arrives. Asked only when you turn the banner on. |
| `USE_BIOMETRIC` | *Locked Apps*: showing Android's own fingerprint, face or screen lock prompt before a locked app opens. Orchard never sees your fingerprint or PIN; Android only reports whether it matched. |
| `RECEIVE_BOOT_COMPLETED` | Launcher3: re-checks apps installed on an SD card after a restart. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | The crash-report upload you started, so Android doesn't stop it halfway. |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `FOREGROUND_SERVICE_MICROPHONE` | Screen Recording from Control Center, while a recording you started is running. Android shows its own consent dialog before every recording. |
| `com.android.alarm.permission.SET_ALARM` | Tapping the Clock widget opens your alarms. |
| `app.orchard.launcher.permission.READ_SETTINGS` / `WRITE_SETTINGS` | Access to Orchard's own home screen database (Launcher3). |
| `app.orchard.launcher.permission.START_WIDGET_PICKER_ACTIVITY` | Launcher3's own permission that guards its widget picker screen (the name follows the package name). |
| `app.orchard.switches.permission.SWITCH` | Lets Orchard talk to the optional Orchard Switches helper. It is a *signature* permission: only an app signed with the same key as the helper can hold it. |
| `ACCESS_HIDDEN_PROFILES` | Android 15+: lets the default home app show the Private space. Android grants it only to the app you chose as home app. |
| `com.google.android.apps.nexuslauncher.permission.QSB`, `com.kieronquinn.app.smartspacer.permission.ACCESS_SMARTSPACER` | Optional integrations with the Google search bar and the Smartspacer app, if installed. |

**System-only permissions (no effect on a normal install)**

`INTERACT_ACROSS_USERS`, `INTERACT_ACROSS_USERS_FULL`, `MANAGE_USERS`, `FORCE_STOP_PACKAGES`, `STATUS_BAR`,
`STATUS_BAR_SERVICE`, `SUSPEND_APPS`, `WRITE_SECURE_SETTINGS`, `BROADCAST_CLOSE_SYSTEM_DIALOGS`,
`CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS`, `START_TASKS_FROM_RECENTS`, `REMOVE_TASKS`,
`MANAGE_ACTIVITY_TASKS`, `INTERNAL_SYSTEM_WINDOW`, `STOP_APP_SWITCHES`, `SET_ORIENTATION`,
`READ_FRAME_BUFFER`, `MANAGE_ACCESSIBILITY`, `MONITOR_INPUT`, `ALLOW_SLIPPERY_TOUCHES`,
`ACCESS_SHORTCUTS`, `SYSTEM_APPLICATION_OVERLAY`, `ACCESS_HIDDEN_PROFILES_FULL`,
`ACCESS_RESTRICTED_SETTINGS`, `ROTATE_SURFACE_FLINGER`, `WAKEUP_SURFACE_FLINGER`,
`CAPTURE_BLACKOUT_CONTENT`, `READ_DEVICE_CONFIG`, `BIND_APPWIDGET`: Android only grants these to
system apps. They're there for the Recents integration (QuickSwitch, root only) and Launcher3's
system-app code; on a normal install Android simply doesn't grant them. (Without
`BIND_APPWIDGET`, Android asks you, with an *Always allow* option, before Orchard may add a
widget from another app.)


## Orchard Switches (optional helper app)

Current Android no longer lets a normal app switch Wi-Fi or Bluetooth directly. If you turn on
*Wi-Fi & Bluetooth Switches* in the setup, Orchard installs a tiny second app, **Orchard
Switches** (`app.orchard.switches`, source in [`orchard-switches/`](../orchard-switches)). It is
built for an older Android version, where those two calls are still allowed, and it has:

- no screen and no internet permission;
- `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, `BLUETOOTH` and `BLUETOOTH_ADMIN` only;
- one receiver, protected by a *signature* permission, so only an app signed with the same key
  (Orchard) can ask it to switch.

Without it, tapping Wi-Fi or Bluetooth in Control Center opens Android's own panel with the
switch on it.
