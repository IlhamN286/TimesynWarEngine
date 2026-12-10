# TimesynWarEngine 4.6.0 — Dynamic Screen Adaptation

Primary reproduction device: Xiaomi 15T Pro (record exact HyperOS and Android versions). Regression device: Tecno Pova, Android 15.

## NTP clock synchronization
- [ ] Start the app with internet access and wait for NTP sync to finish.
- [ ] Confirm the status reports a valid quorum with at least two independent providers.
- [ ] Confirm offset and RTT are displayed.
- [ ] Compare WIB clock against the manual reference `https://time.is/id/Indonesia`; record observed difference.
- [ ] Without fine-location permission, confirm NTP quorum still succeeds and GNSS is reported as unavailable (no location prompt should appear).
- [ ] If fine-location permission is deliberately granted and a fresh GPS fix exists, confirm GNSS is used only as a cross-check.
- [ ] If NTP and fresh GNSS differ by more than 500 ms, confirm sync is rejected.
- [ ] Disable internet and try to sync again; confirm the app reports failure and does not claim a fresh sync.
- [ ] Confirm WAR cannot be armed after failed sync or after the 15-minute sync-validity window expires.
- [ ] Change device wall clock after a successful sync; confirm the running monotonic countdown does not jump.

## Timing configuration
- [ ] Confirm T1 → T2 delay accepts 50–1200 ms.
- [ ] Confirm repeated click interval accepts 50–1000 ms.
- [ ] Enter 49 ms; confirm it is rejected.
- [ ] Enter 50 ms; confirm it is saved and remains 50 ms after app restart.
- [ ] Confirm the floating HUD delay presets include 50, 75, 100, 125, and 150 ms.
- [ ] Confirm profile timing accepts 50 ms and rejects values below 50 ms.
- [ ] Confirm safe calibration still recommends at least 320 ms and does not silently force a manual value to 50 ms.

## Scheduler / gesture regression
- [ ] Use a harmless test app and non-consequential buttons only.
- [ ] Confirm countdown is anchored to monotonic time and the configured execution offset still uses positive = earlier.
- [ ] Confirm repeat taps do not overlap when configured at 50 ms.
- [ ] Confirm if Accessibility dispatch is still in flight, the next tap waits rather than sending an overlapping gesture.
- [ ] Confirm STOP cancels future scheduled taps.
- [ ] Confirm popup-first handling and node fallback still work.
- [ ] Confirm Auto-Stop and existing profile flows still work.

## Reporting
Record:
- NTP provider quorum, offset, RTT, and independent clock comparison.
- Configured interval and observed tap cadence.
- Android version, device model, network type, and any status/error message.

Important: 50 ms is a requested scheduling interval, not a guarantee that Android physically delivers a tap exactly every 50 ms. Never run this checklist against a real checkout, payment, or purchase action.

## Xiaomi / HyperOS gesture diagnosis (4.5.1)
- [ ] Confirm MainActivity reports Accessibility ON and Service TERHUBUNG; if ON but disconnected, toggle the service off/on and reopen the app.
- [ ] Open the floating overlay and press TES on a harmless test surface (never a purchase/payment button).
- [ ] Record the displayed result: GESTURE_OK, NODE_FALLBACK, DISPATCH_REJECTED, CANCELLED, CALLBACK_TIMEOUT, or EXCEPTION.
- [ ] Capture Logcat entries tagged `TWE_GESTURE`; they include captured screen coordinates, dispatch acceptance, callback outcome, and timeout.
- [ ] Confirm the tap point recorded in Logcat matches the center of the visible crosshair on screen.
- [ ] Verify a missing callback releases the in-flight lock after 1.5 seconds and does not send an automatic second tap.
- [ ] Verify TES reports success only when both T1 and T2 report success.


## Dynamic screen adaptation (4.6.0)
- [ ] Test on at least two devices with different physical resolutions and display densities.
- [ ] Confirm target markers can be dragged to the intended screen locations and remain centered on those locations.
- [ ] Save target positions, restart the overlay, and confirm positions are restored proportionally rather than at the old pixel coordinates.
- [ ] Confirm existing 4.5.1 pixel positions migrate to normalized positions without losing the user's approximate target placement.
- [ ] Rotate the display where supported or change display size/resolution; confirm target markers are repositioned within the safe screen area.
- [ ] Confirm target markers do not overlap the status bar, navigation bar, or display cutout after adaptation.
- [ ] Confirm profile action points map proportionally to the safe screen area and remain in the expected relative locations.
- [ ] Confirm Logcat tag `TWE_SCREEN` reports the safe bounds and display density after adaptation.
- [ ] Re-run the Xiaomi 15T Pro gesture test and Tecno Pova Android 15 regression test.

Compatibility note: Android 11+ uses WindowMetrics and system-bar/display-cutout insets. Android 8–10 uses real display metrics with status/navigation-bar dimension fallback; verify those devices physically because OEM navigation-bar placement can vary.
