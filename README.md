# Orchard

Orchard is a free, open-source home screen (launcher) for Android with a clean, classic layout:
a Dock, pages of app icons, an App Library, a Control Center and one search for everything. It is
made for people who want a phone that is simple to find their way around.

- Free. No ads, no in-app purchases, no account.
- No tracking and no analytics. Orchard sends no data about you anywhere (see [PRIVACY.md](PRIVACY.md)).
- Open source, based on [Lawnchair](https://lawnchair.app) and on Launcher3 from the
  [Android Open Source Project](https://source.android.com).

![Home Screen, App Library, Control Center and Search](docs/screenshots/overview.png)

Orchard is an independent project. It is not affiliated with or endorsed by Apple, Google or the
Lawnchair team.

## Features

- **A Home Screen that is ready to use.** On first start Orchard sets up the Dock, a first page
  with the everyday apps, and the rest of your apps on the next pages. Nothing is hidden:
  every app stays in the App Library.
- **Orchard icons** for the common apps, with light and dark versions.
- **Search** pill that opens Spotlight-style search: apps, contacts (if you allow it), settings,
  calculations and unit conversions, the conversations and shortcuts apps share with the Home
  Screen, "Search in" rows that pass your text to an app's own search, and web search.
- **App Library** with apps grouped by category and its own search. Touch and hold an app and
  drag it onto another group to move it there, or to the side of the screen to put it on the
  Home Screen.
- **Control Center** (swipe down from the top right, also inside apps): Wi-Fi, Bluetooth,
  Airplane Mode, Focus, brightness, volume, Now Playing, flashlight with brightness levels,
  Screen Recording and more than twenty other controls. Add, remove, move and resize them.
- **Notification Center** (swipe down from the top left), optional.
- **Today View**: swipe right on the first page for your widgets, and drag to reorder them.
- **Widgets**: Clock, Calendar, Batteries, Weather (forecasts from
  [Open-Meteo](https://open-meteo.com)), Photos, Music, Contacts and a Smart Stack, plus all your
  Android widgets in one gallery.
- **Edit mode** ("jiggle mode"), folders, touch-and-hold menus and dialogs.
- **Its own status bar** on the Home Screen, a frosted-glass Dock and "Liquid Glass" surfaces.
- **Locked Apps**: chosen apps ask for your fingerprint, face or screen lock before Orchard
  opens them, or for a PIN you choose in Orchard (one for all, or a different one per app).
  Optionally they also ask when opened from outside Orchard, and Android's Settings and
  uninstalling can be put behind the same lock.
- **Verification codes**: when a message with a code arrives, one tap on Orchard's small banner
  (or on the card in Notification Center) copies it.
- **Optional Orchard lock screen**, shown on top of Android's own. Your PIN, pattern,
  password, fingerprint or face unlock keep protecting the phone: unlocking always goes through
  Android.
- **Orchard wallpapers**, including the "Orchard Dynamic" live wallpaper.
- **One Settings app** for Orchard, with every Android setting still one tap away.
- **Guided setup** that walks through each permission Android asks for.
- Everything from Lawnchair is still there under *Settings → Home Screen & App Library* for
  those who want to customise further.

| Today View | Settings | Setup |
|---|---|---|
| ![Today View](docs/screenshots/today-view.png) | ![Settings](docs/screenshots/settings.png) | ![Setup](docs/screenshots/setup.png) |

## Installing

Orchard is not in an app store yet; you install the APK file yourself.

1. On your phone, download the newest Orchard APK from the
   [Releases](https://github.com/SeaBathy/orchard/releases) page.
2. Open it. Android asks whether your browser or file manager may install apps: tap *Settings*,
   turn on *Allow from this source*, go back and tap *Install*.
3. Open Orchard. *Set Up Orchard* appears and walks you through making it your Home Screen and
   turning on the features you want.

To go back to your previous home screen, choose it again in Android *Settings → Apps → Default
apps → Home app*, or uninstall Orchard.

Orchard installs as its own app (`app.orchard.launcher`), next to any other launcher you have.

### "Restricted setting" on Android 13 and newer

Android blocks two kinds of special access for apps that were installed from a file:
**Accessibility** (used for the swipe-down gestures inside apps and Orchard's lock screen)
and **Notification access** (used for Notification Center and notification badges). *Set Up
Orchard* guides you through lifting that block in three short steps. Done by hand it is:

1. Try to turn the setting on once. Android says *App was denied access* or *Restricted setting*.
2. Open Android *Settings → Apps → Orchard*, tap **⋮** in the top right corner and choose
   **Allow restricted settings**.
3. Turn the setting on again.

Both are optional: Orchard works without them, just without those features.

## Privacy

- No ads, no analytics, no trackers, no account, no Orchard servers.
- With the default settings Orchard connects to the internet only when you ask it to: a web
  search, the forecast for a Weather widget you added, web suggestions if you turn them on, or a
  crash report you choose to upload.
- No update checks, announcements or remote settings.

Details are in [PRIVACY.md](PRIVACY.md), and every permission is explained in
[docs/PERMISSIONS.md](docs/PERMISSIONS.md).

## Building from source

See [docs/BUILDING.md](docs/BUILDING.md).

## Project layout

Orchard keeps the folder structure of Lawnchair, the launcher it is built on.

| Path | Contents |
|---|---|
| `lawnchair/src/app/lawnchair/ios/` | Orchard's own features: Control Center, Notification Center, Spotlight, App Library, Today View, widgets, lock screen, status bar, wallpapers, setup |
| `lawnchair/res/` | Orchard and Lawnchair resources (Orchard's start with `ios_` or `orchard_`) |
| `lawnchair/` | Lawnchair's code and settings screens |
| `src/`, `quickstep/`, `res/` | Launcher3 from the Android Open Source Project, with Lawnchair's and Orchard's changes |
| `platform_frameworks_libs_systemui/` | AOSP's icon loader and animation libraries as used by Lawnchair, with a few Orchard changes |
| `orchard-switches/` | Source of the optional Orchard Switches helper app |
| `docs/` | Build guide, permissions and screenshots |

## Changes from Lawnchair

Orchard is built on Lawnchair 15, with the features above added. It also:

- removes Lawnchair's announcement download, update checker, GitHub contributor requests and
  remotely controlled defaults;
- turns web suggestions off by default;
- shows its own About screen, with credits to Lawnchair and the Android Open Source Project.

In the source, package and class names are kept from Lawnchair (`app.lawnchair.*`); the installed
app has its own id, `app.orchard.launcher`.

## Contributing

Bug reports and pull requests are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md). To report a
security problem, see [SECURITY.md](SECURITY.md).

## Credits

- [Lawnchair](https://lawnchair.app) ([source](https://github.com/LawnchairLauncher/lawnchair))
  and its contributors: Orchard is built on their launcher.
- The [Android Open Source Project](https://source.android.com): Launcher3, the base of Lawnchair.
- [Open-Meteo](https://open-meteo.com) for the free weather data.
- The open-source libraries listed in *Settings → About → Acknowledgements*.

## License

Orchard's source code is distributed under the **Apache License, Version 2.0**
([LICENSE.txt](LICENSE.txt)), the license of AOSP's Launcher3 and of the Lawnchair repository it
is based on.

Some files that come from Lawnchair carry **GNU GPL version 3 or later** headers (for example
`lawnchair/src/app/lawnchair/flowerpot/*`, `font/FontCache.kt`,
`font/googlefonts/GoogleFontsListing.kt`, `icons/shape/IconShape*.kt` and a few drawables and
layouts). Those files are compiled into the app, so **the Orchard app (the APK) as a whole is
distributed under the terms of the GPL v3 or later** (full text in [COPYING](COPYING)). You may use, study, share and change
Orchard; if you distribute the APK, or a modified one, you must also offer its complete source
code under the same terms.

The Inter typeface in `lawnchair/res/font/` is under the SIL Open Font License 1.1
([LICENSE-Inter-OFL.txt](LICENSE-Inter-OFL.txt)).

Orchard comes with no warranty, to the extent permitted by law.
