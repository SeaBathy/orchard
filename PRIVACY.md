# Orchard Privacy Policy

*Last updated: November 2026*

Orchard is a home screen (launcher) app. It's free and open source, and it is built so that your
data stays on your phone.

**In short:** Orchard collects no data. There are no ads, no analytics, no tracking, no
advertising ID, no account and no Orchard servers. With the default settings, Orchard only
connects to the internet when you ask it to.

## What stays on your phone

Everything Orchard stores is kept in its private app storage on your phone and is never sent to
the developers or anyone else:

- your home screen layout, folders, dock and widgets, and the Today View;
- your settings (including the places you chose for Weather widgets);
- your recent Spotlight searches;
- downloaded weather forecasts (cached so the widget works offline);
- crash reports: when Orchard crashes, a report is saved in its cache folder and shown in a
  notification; after you dismiss the notification, the report is deleted the next time Orchard
  starts;
- the groups you move apps into in the App Library, and your Control Center layout;
- screen recordings you make from Control Center, saved in your phone's Movies folder like any
  other video (with sound from the microphone only if you allow it);
- a short troubleshooting log (*Settings → Orchard → Orchard Report*): positions of your last
  swipes from the top edge and when the Home Screen was shown or rebuilt, kept in memory only
  and gone when Orchard restarts, plus the name and code location of the last crash, kept in a
  small file in Orchard's private storage. Neither is ever sent anywhere;
- backups you create yourself, saved where you choose.

## What Orchard reads on your phone, and only with your permission

| Data | Used for | When |
|---|---|---|
| Your list of installed apps | Showing your apps, App Library categories and Orchard's icons | Always (every home screen app needs this) |
| Notifications | Notification Center, lock screen notifications, notification dots | Only if you turn on Notification access |
| Contacts | Contact results in Spotlight | Only if you allow contacts in search |
| Calendar | The next event in the Calendar widget | Only if you allow it from the widget |
| Approximate location | *My Location* in the Weather widget | Only if you choose *Use Current Location* |
| App usage | App suggestions | Only if you grant Usage access |
| Files and media | File results in search | Only if you turn this on and allow it |
| Accessibility | Showing Orchard's lock screen, edge gestures, double-tap to lock | Only if you turn the service on. It receives no events and can't read your screen or what you type |
| Which app is in front | *Lock From Everywhere* and *Lock Settings and Uninstalling* for Locked Apps | Only while you have one of those two settings on (both are off by default). The accessibility service is then told which app comes to the front, never what is in it. Nothing is stored |
| Verification codes | The "Copy" banner and button | Found in notification text Orchard already receives. The code is only kept in Orchard's banner, which goes away with the message or after ten minutes. Copied codes are marked sensitive, so Android hides them in its clipboard preview |
| PINs for Locked Apps | Checking the PIN you chose | Only if you set one. The PIN itself is not stored, only a salted hash, in Orchard's private storage |

None of this leaves your phone, except as described in the next section.

## Internet connections

This is the complete list of internet connections Orchard can make.

| What | Where to | When | What is sent |
|---|---|---|---|
| Weather forecast | `api.open-meteo.com` ([Open-Meteo](https://open-meteo.com/en/terms)) | Only after you add a Weather widget **and** choose its place. Then about once an hour while the widget exists (every 3 hours in Battery Saver). | The place's coordinates, rounded to 2 decimals (about 1 km), and a generic app name. No identifiers. |
| City search | `geocoding-api.open-meteo.com` | While you type a city name in a Weather widget's settings | The text you typed and your language |
| Web suggestions | Your search provider (Google by default; or DuckDuckGo, Startpage, Kagi, or a custom one you set) | **Off by default.** Only if you turn on *Web suggestions* in Search settings: then what you type in search is sent while you type | What you type in the search field |
| Web search | Your browser or search app | When you tap *Search Web* | Orchard passes your query to that app, which does the search under its own privacy policy |
| Crash report upload | `katb.in` (a public paste site, not run by Orchard) | **Only** when you tap *Upload (public link)* in a crash notification | The crash report: app version, phone model and Android version/build, and the error's technical details. Anyone with the link can read it. Never sent automatically. |
| Downloadable fonts | Google, through Google Play services | Only if you choose a Google font in font settings | Handled by Google Play services under Google's privacy policy |
| Links | Your browser | When you tap a link (for example in *About*) | — |

Orchard does **not** check for updates, download announcements or news, load remote settings, or
load images from the internet. (Lawnchair, which Orchard is based on, does some of these; Orchard
removes them.)

## Orchard Switches

If you turn on *Wi-Fi & Bluetooth Switches*, Orchard installs a small helper app that ships inside
it, **Orchard Switches**. It only switches Wi-Fi and Bluetooth when Orchard asks, has no internet
permission and no screen, and collects nothing. Uninstall it at any time from Android *Settings →
Apps*.

## Other apps

If you choose to use them, Orchard can show content from other apps on your phone: Android
widgets, the Google search bar or Google feed, and the Smartspacer app. Those apps work under
their own privacy policies.

## Android backup

If you turned on Android's own device backup, Android may include Orchard's home screen layout and
settings in it, like other apps' data. This is controlled by Android and your Google account, not
by Orchard.

## Children

Orchard collects no data from anyone, including children.

## Changes

Changes to this policy are published in this file in Orchard's source code repository.

## Contact

Questions about privacy: open an issue in Orchard's source code repository.
