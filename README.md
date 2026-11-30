# Timesyn War Engine

Android application project (v4.5-WarEdition).

## Precision timing update (4.5)

- NTP synchronization uses independent BMKG, Cloudflare, and NIST providers; at least two providers must agree within 100 ms. A fresh GNSS fix is an optional cross-check (only when fine-location permission is already granted); manual comparison reference: time.is/id/Indonesia.
- The corrected clock is anchored to Android `elapsedRealtime`, so later wall-clock changes do not move an armed target.
- WAR is blocked when a valid NTP quorum is unavailable, the optional GNSS check disagrees by more than 500 ms, or the last sync is older than 15 minutes.
- Target 1 → Target 2 delay is configurable from 50–1200 ms; repeated click interval is configurable from 50–1000 ms.
- Repeated taps are scheduled start-to-start against monotonic time and wait for the previous Accessibility gesture to finish, preventing overlapping dispatches.
- Safe calibration remains conservative (recommended delay floor 320 ms); 50 ms is an explicit manual setting, not a promise of 50 ms physical-device response.

## Project setup

- Android Gradle Plugin: 8.4.2
- Kotlin: 1.9.24
- Compile SDK: 34
- Minimum SDK: 26
- Target SDK: 34
- JDK: 17
- Gradle: 8.7

Open the repository in Android Studio with Android SDK 34 installed. The GitHub Actions workflow installs Gradle 8.7 and JDK 17 automatically.

## Run unit tests

```bash
gradle testDebugUnitTest
```

## Build debug APK

```bash
gradle assembleDebug
```

## Unit-test coverage

Eight local JVM tests cover the extracted `TimeSyncMath` helper:

- HTTP Date parsing (valid, missing, invalid)
- Server offset estimation, including negative RTT input
- Median selection for odd, even, and empty samples
- Ping lead clamping

The Android UI, accessibility service, overlay interactions, and live network requests are not covered by these JVM tests.

## Continuous integration

GitHub Actions runs `testDebugUnitTest` first, then `assembleDebug`, on pushes to `main`, `master`, or `setup/**`, and on pull requests targeting `main` or `master`. The generated debug APK is uploaded as the `TimesynWarEngine-Debug-APK` workflow artifact.
