# NOVA Smart Mobile Assistant — Android Native

This repository contains the independent Kotlin/Android wrapper for the NOVA web app.

## Build and verification
APK builds are manual only from the Actions tab. Source commits run Kotlin compilation, manifest merge, and Robolectric unit/integration verification workflows; they do not produce or publish an APK. The verification workflows use Gradle 8.7 and Java 17.

## Configure the NOVA web app URL
The app loads the HTTPS URL supplied through the Gradle project property `NOVA_START_URL`.

For GitHub Actions, add a repository **Actions variable** named `NOVA_START_URL` containing the permanent HTTPS URL of the published NOVA web app:

Repository → Settings → Secrets and variables → Actions → Variables.

Do not put a private preview token or credentials in this public repository. Until a URL is configured, the app displays a setup message.

## Native bridge
The Android WebView exposes a JavaScript interface named `NovaNative`. Methods return JSON strings. The web frontend calls these methods for native device features.

Implemented capabilities include battery/device/memory/storage information, network transport, Usage Access status/statistics, installed-app visibility, this app's own traffic counters, validated local Background Guard policy, and guard logs.

## Background Guard VPN
- The VPN is opt-in. The policy defaults to disabled and the user must approve Android's `VpnService.prepare()` consent.
- The VPN uses Android's per-app **allow-list** mode: only package names explicitly selected in the blacklist are routed into the local TUN interface; packets are discarded and not forwarded. Apps outside that list bypass this VPN.
- IPv4 and IPv6 default routes are installed inside the per-app VPN. This is a discard-only filter, not a general VPN, proxy, packet forwarder, firewall for the whole device, or DNS inspection service.
- A persistent foreground-service notification is used. Android 13+ notification permission is requested when the user starts the VPN from the app.
- Boot restoration and WorkManager reconciliation are best-effort. Android 12+ background foreground-service restrictions, user consent, force-stop, Doze, and device-manufacturer policies can prevent automatic restart. An explicit Stop action is persisted and prevents periodic work or boot restoration from silently restarting the VPN; the user must press Start again.
- TCP connections for blocked apps may take time to time out because NOVA discards packets rather than injecting TCP resets.
- The whitelist, sleep window, battery threshold, data budget, and strict-until fields are stored; only the blacklist-based VPN filtering is enforced in this version. Other conditions are telemetry only.
- Android can revoke VPN consent, and another VPN cannot be active concurrently with NOVA's VPN.
- The app requests `QUERY_ALL_PACKAGES` for its installed-app inventory feature. Google Play restricts broad package visibility to qualifying core use cases; distribution approval is not guaranteed.

## Android platform limits
- An ordinary Android app cannot clear another app's cache.
- Usage statistics require the user to grant Usage Access in Android Settings.
- Root detection is heuristic and is not a definitive integrity verdict.
- A successful CI compile/manifest merge is not a substitute for runtime testing on physical Android versions and OEM builds.

## Technical baseline
- Android Gradle Plugin 8.5.0
- Kotlin 1.9.24
- Gradle 8.7
- Java 17
- compileSdk / targetSdk 34
- minSdk 24
