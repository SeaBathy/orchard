# Orchard Switches

A tiny companion app for the Orchard launcher. It lets the Wi-Fi and Bluetooth buttons in
Orchard's Control Center switch with one tap.

## Why it exists

Android only lets an app switch Wi-Fi directly (`WifiManager.setWifiEnabled`) if it targets
Android 9 or older, and switch Bluetooth directly (`BluetoothAdapter.enable` / `disable`) if it
targets Android 12 or older. Orchard targets current Android, so it cannot. This helper targets
Android 9 (`targetSdkVersion 28`) and makes those two calls when Orchard asks.

## What it can and cannot do

- No screen, no launcher icon, no internet permission.
- Permissions: `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, `BLUETOOTH`, `BLUETOOTH_ADMIN`.
- One broadcast receiver (`app.orchard.switches.SET`), guarded by the *signature* permission
  `app.orchard.switches.permission.SWITCH`. Only an app signed with the same key as the helper
  can hold that permission, so only Orchard can ask it to switch anything.

Because it targets an old Android version, Google Play Protect warns before installing it
("Unsafe app blocked" → *More details* → *Install anyway*). That warning is about the target
version, not about what the app does.

## How Orchard uses it

A prebuilt APK ships inside Orchard as `lawnchair/assets/orchard-switches.apk`. When the user
turns on *Wi-Fi & Bluetooth Switches*, Orchard installs it through Android's package installer
(the user confirms) and afterwards sends it an ordered broadcast with the extras `what`
(`"wifi"` or `"bluetooth"`) and `on` (boolean). See
`lawnchair/src/app/lawnchair/ios/system/OrchardSwitchesHelper.kt`.

## Building

The helper has no dependencies and is built with the Android SDK command-line tools. From this
folder, with `ANDROID_JAR` pointing at any `android.jar` (API 28 or newer) and the build tools on
the `PATH`:

```sh
mkdir -p out/classes
javac -source 8 -target 8 -cp "$ANDROID_JAR" -d out/classes src/app/orchard/switches/SwitchReceiver.java
d8 --min-api 26 --lib "$ANDROID_JAR" --output out out/classes/app/orchard/switches/SwitchReceiver.class
aapt2 link -o out/unsigned.apk -I "$ANDROID_JAR" --manifest AndroidManifest.xml
(cd out && zip unsigned.apk classes.dex)
zipalign -f 4 out/unsigned.apk out/aligned.apk
apksigner sign --ks <your keystore> --out out/orchard-switches.apk out/aligned.apk
```

**Sign it with the same key as your Orchard build.** The signature permission only works when
both apps carry the same signature; a helper signed with a different key is ignored by Orchard.
Copy the result to `lawnchair/assets/orchard-switches.apk`.
