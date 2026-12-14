# Reader’s World Atlas for Android

The app opens the published atlas and includes a copy for offline starts. Use **Add widget** to pin Reading totals or select it in the launcher's widget picker. Tapping the compact 2×1 card returns to the atlas.

## Automatic synchronization

Version 1.2 connects the live map to the native widget. A successful app refresh or **Add book** save publishes validated rows to the widget immediately, including widget instances already on the home screen. Rows use the same title/country trimming and country aliases as the website. The private widget cache is committed before the display changes. Older in-flight responses cannot replace newer data.

A separate, persisted Android `JobScheduler` job requests a background refresh every 15 minutes while at least one widget exists. Opening the app also refreshes the map and requests native refresh when its saved data is old. A separate one-shot job handles immediate retries without resetting the periodic schedule. Reboots, app updates and widget restoration restore the schedule. Android may defer background work while offline or saving power; the last successful totals remain visible.

The reader checks the website's `sheet-config.json` for the current read endpoint. An accepted live bridge update also shares its validated public endpoint, so a one-time connection made in the app works before a public configuration update. When configured, it reads fresh rows from the same Apps Script service as the map. A temporary configuration outage or an unconfigured public file retains the last connected endpoint; a published non-empty endpoint can update it. Before a service is connected it uses an uncached Google Visualization request for columns A–E. A failed live request never replaces good data with the bundled snapshot. The offline snapshot is only an initial display when no successful data has been saved yet.

The JavaScript bridge accepts versioned live rows for this sheet only; it exposes no write credentials. The WebView permits atlas page navigation only, blocks mixed content and serves bundled HTML/JS/CSS/configuration assets from the app's HTTPS asset origin. Book-writing credentials belong to the owner's app/browser storage and are not shipped in the APK or source repository.

## Updating an installed app

Install the signed version 1.2 APK once over the existing app. Keep the same application ID, signing key and home-screen widget. Future book and country totals update automatically; adding a book does not require another APK download or replacing the widget.

## Building and signing

With JDK 17+, Android SDK platform 35 and build-tools 35.0.0, run `bash android/build.sh` from the repository root. It writes an aligned unsigned APK to `android/out/ReadersWorldAtlas-unsigned.apk`. The Android workflow also builds instrumentation tests and exercises the widget on an emulator.

For an update, increment the Android version code and sign the aligned APK with the original private release key using the Android SDK's `apksigner sign`. Verify the finished file with `apksigner verify --verbose --print-certs`. Keep the signing key outside the repository.

The instrumentation checks the actual provider and bound widget, consistent row counting, timestamp races, invalid bridge messages, offline bundled assets, immediate bridge-driven updates, resume refresh, schedule restoration, a real native sheet refresh and the unchanged compact layout. Tests use a disposable emulator and never add test rows to the live sheet.
