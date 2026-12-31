# EF Mesh for Android

Talk to your squad at Electric Forest. Your Meshtastic radio sends messages and shows where your
friends are, even with no phone signal. This app connects to the radio over Bluetooth, sets it up
the way every radio at Forest is set up, and gives you a festival map, squad chat and plain-words help.

No account, no sign-in. Messages and your location go out through your radio; network-health reports, if
on, go to EF Mesh.

Status (2026-12-26): debug builds only (no signing, no Play upload yet), never run on a real phone with a real radio.
Latest full run (12-27 01:52, after the UX-REVIEW-4 fixes): `:core` 164 tests, 157 pass and 7 skipped (they need the
simulated radio and are opt-in); `:app` 670 pass, 0 fail (logic, parity, session-owner and hardening tests, Paparazzi
screenshots, large-text and accessibility tests); `assembleDebug` OK 12-27 01:52. The review's findings and their fixes are in
efmesh-app `docs/CODE-REVIEW-ANDROID.md`; the parity items with iOS in `docs/PARITY-REVIEW.md` section 5. Every screenshot is also checked for TalkBack labels,
48 dp targets, a heading and cut-off text (efmesh-app `docs/A11Y-ANDROID.md`).

The iPhone app is a separate repository with the same screens, flow and words.
The shared spec, rule vectors, map and simulator live in the `efmesh-app` repository; its
`docs/HANDOVER.md` explains how the three repositories fit together.

## What's here

| Module | What it is |
|---|---|
| `:core` | Pure Kotlin/JVM. Meshtastic protobufs (pinned to the firmware's protobufs commit), the 0x94C3 stream framing, `RadioSession` (config download, texts with delivery state, owner/channel/config writes through admin with the session passkey, phone position, heartbeat, reconnect), and the EF setup rules ported from the setup page (checker, profile, squad links). |
| `:ble` | Android Bluetooth LE transport for the Meshtastic service (FromNum notify + FromRadio drain, MTU 512) and the radio scanner. |
| `:app` | Jetpack Compose UI: first run, permissions, scan, connect, EF check, "Set up for Electric Forest", squads (start, join by QR or link, invite QRs), name, and the Map / Chat / Squad / Help tabs with Advanced. |

The map is MapLibre Android with the offline venue package from the shared map in `efmesh-app/map/package`.
The build copies it into the app's assets (Gradle task `syncMapPackage`, so the app always carries the
current package); the warped official map image stays out (festival artwork, local opt-in only). The app
replaces the styles' `efmap://` token with `asset://map/package/`. On the Map tab:

- Layer chips Stages, Water, Medical, Toilets, Food, Info, Camping, Art, Gates, Transport and Squad. Each
  festival chip switches one layer group of the package (every style layer whose id starts with
  `efm-<group>-`, map/LAYERS.md); Squad switches the live `squad-*` layers. The chips you hide are remembered.
- Search uses the year's `search-index.json`; same-name places ("Water Station") come nearest first, with
  distance and direction.
- Tap a place for a card with its name and what it is, plus "Approximate spot" when the package marks its
  position `confidence: low`.
- "Map: <year> layout" from the package (`metadata["efmap:year"]`).

The chip table is `MapLayers.CHIPS` in `app/src/main/kotlin/com/efmesh/app/model/MapData.kt`.

First run puts the radio name in the same edit transaction as the Electric Forest settings (and squad), so
the radio restarts once (`RadioSession.applySetup`).

Usability review 1 (efmesh-app/docs/UX-REVIEW-1.md), top 10 done on Android: "Is this your radio?" with the
4-character code before connecting; a friend's full code sets up Forest + squad (+ name) in one restart;
Squad > "Who can see where I am" (saved to the radio right away); "Nearest: Water · Toilets · Medical" on
the map; an invite QR that is never covered; plain words instead of channel slots and error codes; Connect
and "Send again" where things go wrong; friends labelled on the map and faded when their spot is old; a
"Setting up your radio…" screen; large-text screenshots.

Usability review 2 (efmesh-app/docs/UX-REVIEW-2.md), Android findings done: the invite warning sits above the QR
at every size; demo messages say "Demo: not really sent"; "Who can see where I am" confirms inside the card you
tapped and stays visible (greyed) with the radio away; the welcome says what leaves the phone; Nearest asks for
location instead of guessing and points with a compass arrow; one permissions screen, a suggested name, a
pick-the-code radio list, and the squad chat opens with the keyboard up after setup.

Usability review 3 (efmesh-app/docs/UX-REVIEW-3.md), Android findings done: the name step asks "What should your squad
call you?" with the field empty and the suggestion as a one-tap "Use Sunny Owl" chip, so no random name is saved by
default; "More below" is its own row and never covers words; joining from a friend's code asks "Join Glowworms?"; the scan
screen shows a named radio's name and its 4-character code; search folds repeats ("Restrooms · nearest 0.1 mi (61 more)");
Nearest goes to Settings when location was refused for good and can show them all on the map; "Connect my radio" on Who
can see; the GPS accuracy circle is explained.

Usability review 4 (efmesh-app/docs/UX-REVIEW-4-ANDROID.md) and the Lead's decisions after it, done on Android: "Why can't
my squad hear or see me?" leads with the thing to fix, folds the passed checks into "Everything else looks fine (N)", and
"Why?" under a bubble opens on its own card; one privacy sentence everywhere ("Never your squad messages or direct
messages. Forest-chat is public, so it goes too."); the map's round buttons never land on the Nearest chips and the radio
pill becomes a green dot in the search bar while all is well; five message phrases, with "no radio nearby repeated this" as
a quiet note under "sent"; Who can see where I am is the squad's three choices plus one sharing switch; the first-run name
step offers "Use Sunny Owl" as its main button with the keyboard closed (friend's-code path 14 actions, tired ~1:48); and
the review's minors (one What will change, Join without a camera prompt, compass words, search by kind, ...).

Phone uplink (MQTT client proxy): "Share network health through my phone" in Advanced > Sharing (moved from Who can see
where I am after UX-4), on by
default; with the radio on Wi-Fi it says "Your radio sends this over its own Wi-Fi." instead. `-Pefmesh.uplink=false`
builds leave it out (BUILD.md). Advanced shows what it is doing.

Squad: a friend counts as in your squad once your radio heard them on the squad chat in the last 7 days, whatever chat
their latest packet came on; their map dot is the last position from the squad chat (with its age), never the rough
forest-chat copy. The phone remembers this per squad across restarts (`SquadRoster`).

Help > "Why can't I talk?" follows efmesh-app docs/TROUBLESHOOT-AUDIT.md P1-P5: phone-side causes first (Bluetooth off, not
allowed, stale pairing, radio lost N min ago, radio not showing up), then each Forest setting that stops talking by name,
then range vs a different squad (with a squad check code to compare phones), then "they can't see me". One line, the fix,
one button each.

Screen off: connecting to a radio starts a `connectedDevice` foreground service ("Connected to your radio (9f2a). Squad
messages will show here." with Disconnect) for as long as the radio session lasts, so squad messages and direct messages
arrive and show as notifications (one per conversation, grouped; tap opens the chat). forest-chat never notifies. On
Android 13+ the notification permission is asked in the app the first time messages came in while it couldn't show them.

Meet here: long-press the map, or "Meet here" on a place card or on your own dot, to send the squad a meeting point
("Send to Glowworms: Meet at Sherwood Court?", with an optional time like "at 9", one Send button). It goes out as an
ordinary squad text the official app can read, `📍 Meet at Sherwood Court (at 9) efm:43.52775,-86.36333` (exact grammar in
efmesh-app `spec/PROTOCOL.md`, addendum "Meet here"), through the 2 s text queue, never resent by itself. The newest
meeting point on the squad chat shows as a pin and as a chat bubble with Find (distance and the compass arrow) and Done
(hides it on this phone); it expires after 6 hours. Only squad-chat messages count: a "meet" on forest-chat or in a
direct message stays an ordinary text. Notifications read "Alex: Meet at Sherwood Court (at 9)".

"Try without a radio" on the welcome screen opens a demo: a made-up squad and messages on the real map,
with a "Demo" banner on every screen. Advanced > "Source code and licence" shows the GPL text bundled in the app.

## Build and test

See [BUILD.md](BUILD.md). Short version:

```sh
./gradlew :core:test                 # rules, framing, session, shared spec vectors (+ sim test if the sim is up)
./gradlew :app:testDebugUnitTest     # app logic
./gradlew :app:recordPaparazziDebug  # screenshots of every screen, no emulator
./gradlew :app:assembleDebug         # the debug APK
```

`screenshots/` holds the current screenshots (day and night, small and large phone).
`screenshots/map-render/` holds real MapLibre renders of the bundled map taken from the built APK
(`node tools/map-render-check.mjs`, see BUILD.md).

## Safety

- Testing uses the simulated radio (meshtasticd over TCP). The test suite never touches a real radio.
- The real EF MQTT password is never in this repository. Debug builds use the placeholder
  `EF-TEST-NOT-REAL`; release builds inject the real one at build time. The radio takes at most 31 bytes.

## Still to do

- **Needs a real phone and radio** (efmesh-app's bench plan, working repository only): Bluetooth pairing and the PIN,
  the single restart on real EF firmware, reconnect after a reboot or the background, squad messages and
  notifications with the screen off, the forced "Why can't I talk?" diagnoses, Nearest and the compass, battery drain,
  and the phone uplink to the real broker.
- **Waiting for the owner:** the final app id (placeholder `com.efmesh.app`), store accounts and name, whether the
  phone uplink ships in the store build, and the yes to publish the source (then the "Source code" link goes live).
  See efmesh-app `docs/HANDOVER.md` section 6 and `docs/STORE-READINESS.md` section 0.

## Licence

GPL-3.0-or-later ([LICENSE](LICENSE), plain GPL text; attributions in [NOTICE](NOTICE)). Copyright (C) 2026 EF Mesh contributors.
Not made by Electric Forest or Meshtastic.
