# AGENTS.md: efmesh-app-android (EF Mesh for Android)

For people and AI agents. Contributing rules for every EF Mesh repo: `CONTRIBUTING.md` in the `efmesh/.github`
repo. Exact toolchain versions: `BUILD.md` here (it wins over this file).

## What this repo is

The Android EF Mesh app (Kotlin, Jetpack Compose): connects to a Meshtastic radio over Bluetooth, sets it up
for the festival in one tap, squads by QR, squad chat, an offline festival map with an on-phone stage busy
estimate, "Why can't my squad hear or see me?", and an optional phone uplink for network-health reports.
Modules: `:core` (pure JVM: protobufs, framing, `RadioSession`, EF rules, phone uplink), `:ble` (BLE transport),
`:app` (UI).

## How it fits

- The iPhone app (`efmesh-app-ios`) has the same screens, flow and words; keep them in step.
- `efmesh-app` must be checked out next to this repo: the build copies `../efmesh-app/map/package` into the
  app's assets and `:core:test` reads `../efmesh-app/spec/vectors` (rules from `efmesh-setup`).
- The phone uplink publishes to the EF broker (`efmesh-broker`) with the shared write-only gateway login.

## Commands

```sh
export JAVA_HOME=<JDK 21 home>  ANDROID_HOME=<Android SDK>
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew --no-daemon :core:test               # verified 2026-12-30: 164 tests, 0 failed, 7 skipped (sim-only)
./gradlew --no-daemon :app:testDebugUnitTest   # logic + Paparazzi screenshots (latest log: 707/0)
./gradlew --no-daemon :app:recordPaparazziDebug   # re-record screenshots after a UI change
./gradlew --no-daemon :app:assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

Only `:core:test` was rerun for this file; `:app` numbers are from the project log. Against the simulated
radios (writes to them, so only when asked): `(cd ../efmesh-app && sim/up.sh)`, then
`./gradlew --no-daemon :core:test --tests '*SimIntegrationTest*' -Pefmesh.sim=true`, then `sim/down.sh`.
Real-phone and real-radio checks are not automated (efmesh-app `docs/HANDOVER.md`, "What needs a real phone").
`gradle.properties` keeps Gradle small (`-Xmx2g`, two workers): keep it that way on shared machines.

## Rules that must not break

- EF rules are ported from `efmesh-setup`, never invented here: change setup, regenerate the vectors in
  efmesh-app, then port (efmesh-app `docs/HANDOVER.md` section 4).
- Privacy: `core/.../mqtt/PhoneUplink.kt` uplinks only the three EF public channels matched by name and key
  (`isEfPublic`), never a squad or a DM; off when the radio has its own Wi-Fi uplink; one switch turns it off.
  Public positions at most 19 bits (`rules/Squad.kt`). The busy estimate stays on the phone.
- The real gateway login is never in git: release builds read `efmesh.mqttPassword`; debug uses
  `EF-TEST-NOT-REAL`. Never commit `local.properties`.
- Plain words on screens ("radio", "squad", "nearby"); same words as iOS. UI changes need new screenshots.
- The official map artwork stays out of the app; the manifest check (`check<Variant>MergedManifest`) must pass.
- Protobufs stay byte-identical to the pinned commit.
- No real radio, no transmissions in tests: simulated radios over TCP only.

## Taking a contribution

`main` is the public history: it tracks `main` of https://github.com/efmesh/app-android (remote `efmesh`; in a fresh clone
`origin` plays that role). A pull request merges like any other branch:

```sh
git fetch efmesh pull/<n>/head:pr-<n>   # the pull request's commits, as local branch pr-<n>
git switch pr-<n>                       # then run the tests: :core:test and :app:testDebugUnitTest
git switch main && git merge --no-ff pr-<n>
sh ../efmesh-app/scripts/prepush-scan.sh .   # maintainers, before every push: scans the tree and the new commits
git push efmesh main                    # maintainer step
```

Keep the contributor's commits (no squash or rebase unless they ask). Files the maintainers keep out of git stay
out: nothing merged may add home paths, personal names or e-mail addresses, or the official map artwork.

## Where to start reading

1. `README.md`, `BUILD.md`.
2. efmesh-app `docs/HANDOVER.md` and `docs/PRODUCT.md`.
3. `core/src/main/kotlin/com/efmesh/core/radio/RadioSession.kt`, `rules/`, `mqtt/PhoneUplink.kt`.
4. `app/src/main/kotlin/com/efmesh/app/model/AppModel.kt`, `model/PlainWords.kt`, `screens/`.
