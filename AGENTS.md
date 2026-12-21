# AeroCam agent guidance

## What’s new checklist for every stable release

Before requesting release approval, complete these checks in the release commit.

- [ ] Summarize the matching `CHANGELOG.md` entry in one or two short sentences for riders.
- [ ] Prepend a `## VERSION` heading matching Android `versionName` and the translated summary to
  `app/src/main/assets/help/<language>/whats-new.md` in English (en), German (de),
  Spanish (es), French (fr), Italian (it) and Portuguese (pt).
- [ ] Keep all previous stable versions newest first. Exclude prereleases and Unreleased.
- [ ] Run `HelpLocalizationTest` and verify offline reading and Back navigation from the first Help card on Karoo.

## FIT automation replay tool

A local production-code replay harness is available for debugging automatic video
and photo capture. See [scripts/ride-replay/README.md](scripts/ride-replay/README.md)
and `app/src/test/kotlin/com/karoopoc/dji/RideReplayTest.kt`.

Prefer this harness to independently reimplementing automation rules: it feeds
serialized Karoo SDK events through the actual integration, service, camera
command queue, protocol encoder, and status parser, and logs emitted commands.
Use explicit settings and preserve FIT auto-pause events by default. Include the
source commit, settings, simulated-camera assumptions, and command counts in results.

The harness is opt-in via `AEROCAM_REPLAY_DIR` and skips normal CI runs when unset.
Never commit FIT files, decoded sensor/location data, private replay logs, or
location-bearing maps. Store them outside the repository. Do not upload route
coordinates or request third-party map data without user authorization. Physical
Bluetooth/camera validation remains a separate test.
