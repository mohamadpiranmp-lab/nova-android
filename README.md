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
- In normal mode, the VPN uses Android's per-app **allow-list** mode: only installed packages selected in the blacklist are routed into the local TUN interface; packets are discarded and not forwarded. Other apps bypass the VPN.
- When the sleep window, low-battery threshold, or strict-until timer is active, the VPN switches to per-app **disallow-list** mode: packages in the whitelist bypass the tunnel and retain internet access; all other apps (except NOVA itself) are routed into the discard-only tunnel. An empty whitelist therefore blocks network access for all other apps while this restriction mode is active.
- The service reevaluates sleep time, battery level, strict-until and the package lists every 60 seconds while running. WorkManager and boot restoration remain best-effort; exact timing is not guaranteed. If the battery level cannot be read, the battery trigger fails open.
- If a routing change cannot be configured or the tunnel cannot be established, NOVA closes its tunnel and falls back to Android's normal network rather than leaving a partially configured restriction in place.
- IPv4 and IPv6 default routes are installed inside the per-app VPN. This is a discard-only filter, not a general VPN, proxy, packet forwarder, firewall for the whole device, or DNS inspection service.
- A persistent foreground-service notification is used. Android 13+ notification permission is requested when the user starts the VPN from the app.
- Boot restoration and WorkManager reconciliation are best-effort. Android 12+ background foreground-service restrictions, user consent, force-stop, Doze, and device-manufacturer policies can prevent automatic restart. An explicit Stop action is persisted and prevents periodic work or boot restoration from silently restarting the VPN; the user must press Start again.
- TCP connections for blocked apps may take time to time out because NOVA discards packets rather than injecting TCP resets.
- The whitelist, sleep window, battery threshold and strict-until timer are enforced as described above. `budgetMB` and `budgetUsedMB` are still stored only; data-budget enforcement is not implemented.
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
