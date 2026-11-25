# Contributing to Orchard

Thank you for your interest in Orchard. Bug reports, ideas and pull requests are all welcome.
Please be civil, as outlined in the [Code of Conduct](CODE_OF_CONDUCT.md).

## Reporting a bug

Open an issue and include:

- your phone model and Android version;
- the Orchard version (the release you installed);
- the steps that lead to the problem, and what you expected instead;
- a screenshot or screen recording if it is something you can see.

For problems with the swipe-down gestures or a crash, *Settings → Orchard → Orchard Report* shows
a short troubleshooting log you can copy into the issue. It holds gesture positions and screen
state only: nothing about your apps or what is on screen.

Security problems should not go in a public issue; see [SECURITY.md](SECURITY.md).

## Suggesting a feature

Open an issue that describes what you would like to do and why. A note on how other phones handle the same thing helps.

## Code contributions

1. Build the project first: see [docs/BUILDING.md](docs/BUILDING.md).
2. Keep changes focused; one topic per pull request.
3. Orchard's own code lives in `lawnchair/src/app/lawnchair/ios/` and its resources start with
   `ios_` or `orchard_`. Changes to Lawnchair or Launcher3 files should stay as small as possible
   and be marked with a short `// Orchard:` comment, so it stays clear what Orchard changed.
4. Do not copy code, icons or artwork from other launchers or from Apple. Icons and layouts must
   be original work.
5. Describe in the pull request what you changed and how you tested it (device or emulator,
   Android version).

## Translations

User-visible text is in `lawnchair/res/values/` (files starting with `ios_`, and `strings.xml`).
Translations go in the matching `values-<language>` folders.

## License

By contributing you agree that your contribution is licensed under the Apache License, Version
2.0, like the rest of Orchard's own code (see the License section of the [README](README.md)).
