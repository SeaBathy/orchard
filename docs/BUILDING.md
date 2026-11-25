# Building Orchard from source

These steps are written for Windows; on Linux and macOS skip the `subst` part and use `./gradlew`.

## Requirements

- Git (the build reads the commit hash with `git rev-parse`, so build from a git checkout).
- JDK 17 or newer (Android Studio's bundled JDK works).
- Android SDK with platform **android-36.1** and build tools **36.1.0** (Android Studio's SDK
  Manager can install them).

## Get the code

```bat
git clone <orchard-repository-url> C:\src\orchard
```

Everything needed is in this one repository (there are no submodules).

## Work around the Windows path length limit (MAX_PATH)

The build creates very deep folders and file names; under a normal path like
`C:\Users\<you>\Documents\...` it fails with "file name too long" or "cannot find path" errors.
Map the project to a drive letter with `subst` so all paths stay short:

```bat
subst L: C:\src\orchard
L:
```

Always open and build the project from `L:\` (in Android Studio, *File → Open → L:\*).
`subst` lasts until you sign out; run it again after a restart, or remove it with `subst L: /D`.
(Turning on Windows long paths alone isn't enough, because some build tools don't support them.)

Point the build at your SDK in `L:\local.properties` (forward slashes, or escape backslashes):

```properties
sdk.dir=C:/Users/<you>/AppData/Local/Android/Sdk
```

## Build

Debug build (installs as *Orchard (Debug)* next to the release build):

```bat
gradlew.bat assembleLawnWithQuickstepGithubDebug
```

Fast build (not debuggable, so much smoother than the debug build; signed with the debug key and
installs over a debug build):

```bat
gradlew.bat assembleLawnWithQuickstepGithubFast
```

Release build:

```bat
gradlew.bat assembleLawnWithQuickstepGithubRelease
```

The APK is written to
`L:\build\outputs\apk\lawnWithQuickstepGithub\release\Orchard-<version>-github-release.apk`.
The release build is minified with R8 (`proguard.pro` plus the AOSP `proguard.flags` files).

## Signing a release

Release builds are only ever signed with a release key. Without one, a release build stops with
an error instead of quietly using the debug key (people could not update from such a build to a
properly signed one later). For testing, use the Debug or Fast build.

Create a keystore once and keep it **outside the project folder** and backed up; if you lose it,
you can never publish an update that installs over your previous release:

```bat
keytool -genkeypair -v -storetype PKCS12 -keystore C:\keys\orchard-release.p12 -alias orchard -keyalg RSA -keysize 4096 -validity 10000
```

Put its details in a properties file next to it, for example `C:\keys\keystore.properties`:

```properties
storeFile=orchard-release.p12
storePassword=<keystore password>
keyAlias=orchard
keyPassword=<key password>
```

and tell the build where that file is, in `L:\local.properties` (which is never committed):

```properties
orchard.signing.properties=C:/keys/keystore.properties
```

or with the environment variable `ORCHARD_SIGNING_PROPERTIES`. Instead of a properties file you
can also give the single values: `orchard.keystore.path`, `orchard.keystore.password`,
`orchard.key.alias` and `orchard.key.password` in `local.properties`, or `ORCHARD_KEYSTORE_PATH`,
`ORCHARD_KEYSTORE_PASSWORD`, `ORCHARD_KEY_ALIAS` and `ORCHARD_KEY_PASSWORD` in the environment.
Environment variables win over `local.properties`. The build never prints the passwords.

Check the signature with `apksigner verify --print-certs <apk>`.

**The Orchard Switches helper must carry the same signature.** Orchard only talks to a helper
signed with its own key, so after changing the key, re-sign the helper and replace
`lawnchair/assets/orchard-switches.apk` before building (see
[`orchard-switches/README.md`](../orchard-switches/README.md)). The helper in the repository is signed with
Orchard's release key, so Debug and Fast builds, which use the debug key, fall back to Android's own
Wi-Fi and Bluetooth panels.

The version shown in *About* and in the APK name is `orchardVersion` in `build.gradle`. For every
release, bump it and increase `versionCode` (Android only installs updates with a higher
`versionCode`).

