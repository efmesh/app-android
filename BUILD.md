# Building EF Mesh for Android

Everything here is user-local: no system installs, no admin rights, no Homebrew, no emulator.

## Toolchain

| Tool | Version | Where | Notes |
|---|---|---|---|
| JDK | Temurin 21.0.13.1+2 (aarch64) | `~/.local/share/jdk/jdk-21.0.13.1+2/Contents/Home` | tarball from adoptium.net, sha256 checked |
| Android SDK | cmdline-tools 22.0, platform-tools 37.0.1, platforms;android-36 (rev 2), build-tools;35.0.0 | `~/Library/Android/sdk` | licences accepted with `sdkmanager --licenses` |
| Gradle | 8.14.3 (wrapper, `-all` distribution) | `~/.gradle/wrapper` | |
| Android Gradle Plugin | 8.13.0 | Maven | |
| Kotlin | 2.2.20 | Maven | compiler runs in-process (no Kotlin daemon) |

Main libraries (all in `gradle/libs.versions.toml`): protobuf-javalite 4.32.1 + protobuf Gradle plugin
0.9.5, Compose BOM 2025.10.01, CameraX 1.5.1, ZXing core 3.5.3 (no Google Play Services), MapLibre
Android 12.3.1, Paparazzi 2.0.0-alpha02 (screenshots on the JVM), JUnit 4.13.2.

minSdk is 26 (Android 8.0): `java.util.Base64` and `java.time` without desugaring, adaptive icons, and a
BLE stack that behaves, and it still covers nearly every phone in use. compileSdk/targetSdk 36.

### Downloads (2026-12-26)

| What | Size |
|---|---|
| Temurin JDK 21 tarball | 199.8 MB (335 MB unpacked) |
| meshtastic/protobufs source tarball at the pinned commit | 0.6 MB |
| Android SDK packages | 0 B (copied from an existing local SDK; 530 MB on disk) |
| Maven/Gradle artifacts (403 files: AGP, Kotlin, Compose, MapLibre, CameraX, Paparazzi + layoutlib, protoc, ...) | 350 MB |
| Gradle 8.14.3 distribution | 0 B (already in the local Gradle cache) |
| **Total downloaded** | **about 551 MB** |

The biggest single artifacts are Paparazzi's layoutlib (about 166 MB in three jars), the Kotlin compiler
(57 MB) and MapLibre (18.5 MB).

### macOS note: JDK crash at start (SIGBUS)

On a Mac with System Integrity Protection off and `amfi_get_out_of_my_way` in boot-args, every JDK 21
launcher dies with SIGBUS in `CodeHeap::allocate` (JDK-8326663: the signed launcher asks for a JIT
mapping the kernel then refuses). Fix: strip the signature from the launchers only, once after unpacking:

```sh
for f in "$JAVA_HOME"/bin/*; do codesign --remove-signature "$f"; done
```

Ordinary Macs don't need this.

## Build

```sh
export JAVA_HOME=~/.local/share/jdk/jdk-21.0.13.1+2/Contents/Home
export ANDROID_HOME=~/Library/Android/sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties

./gradlew --no-daemon :core:test                 # JVM tests (needs ../efmesh-app/spec/vectors)
./gradlew --no-daemon :app:testDebugUnitTest     # app logic + screenshot rendering
./gradlew --no-daemon :app:recordPaparazziDebug  # (re)record screenshots
./gradlew --no-daemon :app:assembleDebug         # app/build/outputs/apk/debug/app-debug.apk
```

The build needs the `efmesh-app` repository checked out next to this one: the venue map package is copied
from `../efmesh-app/map/package` into the app's assets at build time (task `syncMapPackage`, output
`app/build/generated/efmap/`), together with `LICENSE` for the in-app licence screen. Use
`-Pefmesh.mapDir=/path/to/map/package` for another location. The task leaves out the warped official map
image and the old landmark list, and fails if a style was built with the official overlay (`EFMAP_OVERLAY=1`).
The JVM tests read the same package from disk (system property `efmesh.mapDir`).

Every `assemble` and unit-test run also checks the merged manifest (`check<Variant>MergedManifest`):
`:ble` declares `ACCESS_FINE_LOCATION` with `maxSdkVersion 30` for scanning on Android 8-11, and the app
removes that cap (`tools:remove`) so Android 12+ still gets precise location. The check fails if the cap
comes back.

`gradle.properties` keeps the build small for a shared machine: `-Xmx2g`, two workers, no parallel
project builds, in-process Kotlin.

The debug APK is about 67 MB because it carries MapLibre's native code for four CPU types; a release
App Bundle splits that per phone.

### Integration test against the simulated radio

`SimIntegrationTest` talks to two meshtasticd nodes (simulated radio, no RF) from `efmesh-app/sim`. It
writes to them (Forest LoRa settings, owner name, a test squad) and restarts them, so it only runs when
asked:

```sh
(cd ../efmesh-app && sim/up.sh)
./gradlew --no-daemon :core:test --tests '*SimIntegrationTest*' -Pefmesh.sim=true
(cd ../efmesh-app && sim/down.sh)
```

Without `-Pefmesh.sim=true` it is skipped and never connects. Host and ports: `-Defmesh.sim.host`,
`-Defmesh.sim.portA` (4403), `-Defmesh.sim.portB` (4404).

### Release builds: the EF MQTT login

The real login is never in the repository. A release build reads it from the Gradle property
`efmesh.mqttPassword` (in `~/.gradle/gradle.properties` or `-Pefmesh.mqttPassword=...`). Debug builds
use the placeholder `EF-TEST-NOT-REAL` (`EfMqtt.TEST_PLACEHOLDER`).

### Phone uplink on or off: `UPLINK_AVAILABLE`

The phone uplink ("Share network health through my phone", Meshtastic's MQTT client proxy, `:core`
`com.efmesh.core.mqtt.PhoneUplink`) is in every build by default (owner decision: on, opt-out). Any uplink means the
store privacy forms must list Location (efmesh-app docs/STORE-READINESS.md, D2). For a store build that wants "Data
Not Collected", leave it out:

```sh
./gradlew --no-daemon :app:bundleRelease -Pefmesh.uplink=false   # BuildConfig.UPLINK_AVAILABLE = false
```

That build never creates the uplink and hides its switch in Who can see where I am. The uplink talks only to EF
Mesh's broker (`EfMqtt.ADDRESS`, TLS with the phone's normal certificate checks), only while the person leaves it on,
and never while the radio is set up on Wi-Fi (efmesh-setup's `wifiSet`). It has no library: `MiniMqtt.kt` is a
minimal MQTT 3.1.1 client (QoS 0), because Paho's last release is from 2020 and HiveMQ's client brings Netty and
RxJava (several MB).

## Map render check (no emulator)

Paparazzi can't run MapLibre's OpenGL view, so `tools/map-render-check.mjs` checks the real map another way.
It unzips `assets/map/package` from the built debug APK, rewrites the style's `efmap://` token to the app's
`asset://map/package/` (as `MapPackage` does) and renders it with MapLibre GL JS in headless Chromium, with
`asset://` requests answered from the APK copy. It renders the app's default camera (manifest centre, zoom
14.6), the minimum zoom, the place-focus zoom (16.5) in day and night, and the focus zoom with four groups
hidden. It fails on any 404, any request that isn't `asset://`, any MapLibre error, a chip prefix with no
layers, no festival features drawn, or a hidden group that still draws.

```sh
./gradlew --no-daemon :app:assembleDebug
node tools/map-render-check.mjs        # screenshots/map-render/*.png + report.txt
```

It needs Node, `unzip`, playwright-core (`PLAYWRIGHT_CORE=...`, default: the global `@playwright/test` copy) and
maplibre-gl's `dist` folder (`MAPLIBRE_DIST=...`, default `../efmesh-app/map/.cache/maplibre-gl/dist`, which
`map/tools/preview.mjs` fetches). It closes its browser and server when done. MapLibre GL JS is not MapLibre
Android, so this proves the bundled paths resolve and the style draws; tap handling and the Android
renderer still want a device.

## Screenshots

`ScreenshotTest` renders every screen with Paparazzi (layoutlib on the JVM): day and night, on a small
phone (Nexus 5, 360x640 dp) and a large one (Pixel 6 Pro, 412x892 dp), plus two large-text runs: the
small phone at Android font size 150% (`small-day-text150`) and the large phone at 200% (`large-day-text200`).
`LargeTextSmallPhoneTest` adds the Why and notification-ask screens on the small phone at 200%
(`small-day-text200`). The raw Paparazzi output (`app/src/test/snapshots/`, git-ignored, long test names) is copied
to the committed `screenshots/<variant>/<screen>.png` with `tools/copy-screenshots.sh` after every re-record; the script
replaces the variant folders, so removed screens go too, and leaves `screenshots/map-render/` alone.

Every shot also runs `A11yAudit` (it reads the Compose semantics tree inside Paparazzi): every control has a
TalkBack label, targets are at least 48 dp, each screen has a heading, and no text is cut off. A screen that
breaks one fails the test with a list of what's wrong. `A11yTest` checks the TalkBack details (map summary,
live regions, switch and radio semantics), reduce motion and theme contrast. Notes: `docs/A11Y-ANDROID.md`
in the efmesh-app repo.

Two things look different from a phone. The map in the screenshots is a flat stand-in drawing of the
package's own shapes (areas, camp streets and places up to the default zoom): layoutlib can't run MapLibre's
OpenGL view. The real render is in `screenshots/map-render/` (above). The camera
viewfinder is a grey placeholder for the same reason.
