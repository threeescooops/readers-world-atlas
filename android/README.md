# Reader’s World Atlas for Android

The app opens the published atlas and includes a copy for offline starts. Use **Add widget** to pin Reading totals or select it in the launcher's widget picker. Tapping the card returns to the atlas.

The widget reads title and author-country columns from the same public Google Sheet as the map. The build takes the sheet ID, country aliases, bundled counts and dragon artwork from the web release. Each valid reading row counts once. The widget displays its saved totals until a successful refresh. Android requests an update about hourly and the app also requests one when reopened.

## Building and signing

With JDK 17+, Android SDK platform 35 and build-tools 35.0.0, run `bash android/build.sh` from the repository root. It writes an aligned unsigned APK to `android/out/ReadersWorldAtlas-unsigned.apk`. The Android workflow also builds instrumentation tests and exercises the widget on an emulator.

For an update, increment the Android version code and sign the aligned APK with the original private release key using the Android SDK's `apksigner sign`. Verify the finished file with `apksigner verify --verbose --print-certs`. Keep the signing key outside the repository.
