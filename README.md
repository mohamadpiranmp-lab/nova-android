# NOVA Smart Mobile Assistant — Android Native

This repository contains the independent Kotlin/Android wrapper for the NOVA web app.

## Build
APK builds are manual only from the Actions tab. Commits and source-code changes do not automatically build an APK while development continues. The workflow uses Gradle 8.7 and Java 17.

## Configure the NOVA web app URL
The app loads the HTTPS URL supplied through the Gradle project property `NOVA_START_URL`.

For GitHub Actions, add a repository **Actions variable** named `NOVA_START_URL` containing the permanent HTTPS URL of the published NOVA web app:

Repository → Settings → Secrets and variables → Actions → Variables.

Do not put a private preview token or credentials in this public repository. Until a URL is configured, the app displays a setup message.

## Native bridge
The Android WebView exposes a JavaScript interface named `NovaNative`. Methods return JSON strings. The web frontend must explicitly call these methods before native features appear in the UI.

Implemented read-only capabilities include battery level, device information, memory information, network transport, usage access status/statistics (after the user grants special access), and this app's own traffic counters.

## Android platform limits
- An ordinary Android app cannot clear another app's cache.
- Usage statistics require the user to grant Usage Access in Android Settings.
- Package visibility is limited by Android policy; this app does not request broad package visibility.
- This starter does not claim to block other apps' network traffic. VPN traffic filtering is not implemented.
- Root detection is heuristic and not a definitive integrity verdict.

## Technical baseline
- Android Gradle Plugin 8.5.0
- Kotlin 1.9.24
- Gradle 8.7
- Java 17
- compileSdk / targetSdk 34
- minSdk 24
