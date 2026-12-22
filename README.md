<img src="art/icon.png" width="96" align="right">

# Žiū

Bare-bones PDF viewer for Android. Scroll, pinch or double-tap to zoom, follows device rotation, save a copy. Nothing else.

- Uses the platform `PdfRenderer`, no third-party libraries, no permissions.
- Opens PDFs from other apps ("Open with"), or from the system file picker.
- "Save" copies the PDF to Downloads (on Android 8-9 it asks where to save).
- Android 8.0+.

## Install

Download `Ziu.apk` from [Releases](../../releases/latest).

## Build

CI builds on every push (APK under the run's artifacts) and publishes a release for `v*` tags.
Locally: `gradle assembleRelease` with Android SDK 35 (unsigned config falls back to the debug key).
