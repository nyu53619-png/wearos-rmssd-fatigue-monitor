# RMSSDWatch Seminar Presentation Outline

**Draft:** 6 November 2026. Eight slides for a seminar examiner. This is source-checked slide content, not a generated PowerPoint deck. Official formatting templates have not been supplied. All source paths are relative to `E:\Seminar project`.

## Slide 1 — Question and scope

**Title:** Can a Wear OS watch make local RMSSD biofeedback decisions?

- Watch-local warning decisions; phone and Python provide optional research logging.
- Engineering prototype, not diagnosis or an emergency service.
- Evidence categories: source/unit tests, device smoke test, and future participant evaluation.

**Speaker note:** The present work tests technical feasibility. Do not claim fatigue detection accuracy.

## Slide 2 — Three-part architecture

```text
Galaxy Watch7 sensors → local IBI/RMSSD + fixed baseline + warning state
                         ↓ durable UUID events
Galaxy A54 phone       → deduplication + retry + CSV export
                         ↓ private Wi-Fi
Python backend         → idempotent log + descriptive analysis + replay
```

**Source:** `app/src/main/java/com/example/rmssdwatch/health/`, `app/src/main/java/com/example/rmssdwatch/sync/`, `phone/src/main/java/com/example/rmssdwatch/phone/`, `backend/`.

## Slide 3 — Measurement and calibration

- Parse valid Samsung IBIs and compute RMSSD over a rolling 60-second window.
- Refuse warning evaluation below 10 valid IBIs or with missing required values.
- Fixed resting baseline: 60-second settling period after first usable RMSSD, then 30 accepted observations at least one second apart; median RMSSD, heart rate, and available wrist temperature.
- Saved baseline changes only after explicit recalibration.

**Speaker note:** The earliest completion is roughly 90 seconds after usable RMSSD appears, and actual calibration may take longer. The first device calibration lacked settling and produced an unstable baseline. A corrected 30-reading run saved RMSSD 84.8 ms with a first post-calibration sample of 85.0 ms. Temperature may be unavailable, making its threshold inactive. [Samsung data specifications](https://developer.samsung.com/health/sensor/guide/data-specifications.html)

## Slide 4 — Local feedback hierarchy

| Level | Illustrative watch response |
|---|---|
| 0 | Normal display |
| 1 | Mild deviation, gentle haptic, self-assessment prompt |
| 2 | Sustained/greater deviation, stronger haptic and alert |
| 3 | Extreme simulation or manual SOS, red countdown, cancellable simulated fallback |

Consecutive windows, hysteresis, missing-signal rejection, and a 60-second repeat cooldown reduce noisy repeated alerts. Level 3 is a demonstration and makes no emergency contact. **Source:** `health/WarningPolicy.kt`, `WarningStateMachine.kt`, `presentation/RecordingService.kt`.

## Slide 5 — Reliable event flow

- Watch outbox persists transitions, feedback, and telemetry batches.
- Phone commits by UUID before acknowledging the watch.
- Phone retries delivery to the private Python backend; backend deduplicates by UUID.
- A full watch outbox may drop ordinary telemetry after prolonged disconnection; document missingness.

**Source:** `sync/EventOutbox.kt`, `sync/WearSyncClient.kt`, `phone/PhoneEventStore.kt`, `phone/EventForwarder.kt`, `backend/warning_backend.py`.

## Slide 6 — Verification results

- Gradle `test lint assembleDebug` passed: 67 watch JVM and 11 phone JVM tests.
- Python 3.13.17 backend suite passed 29 tests.
- Four older watch parser/calculator instrumentation tests passed; their Gradle task unexpectedly removed the watch app and private data, so connected instrumentation was not rerun.
- After redeployment, nine UUID events matched across phone and backend, all were marked forwarded, and the watch outbox was empty.
- The first five telemetry batches contained 18 snapshots without physiological values. A later worn-watch recording delivered heart rate, RMSSD, wrist temperature, and up to 22 valid IBIs.
- The first 30-reading calibration produced an inflated baseline RMSSD of about 273.7 ms; the watch entered Level 2 while the user answered Normal. After a 60-second settling period was added, a corrected 30-reading run saved RMSSD 84.8 ms and the first post-calibration sample was 85.0 ms. Longer-term warning behavior remains unverified.
- One subsequent ordinary recording kept the baseline timestamp fixed and produced Level 2 at RMSSD 43.6 ms. The user answered Normal. All 83 phone event IDs matched the backend, and the watch outbox was empty. This is a subjective response, not ground truth for alert accuracy.

**Speaker note:** `backend/device-smoke-events.csv` is a device smoke log, not participant data.

## Slide 7 — Evaluation plan and limitations

- Diagnose sensor availability while the watch is worn; complete and time the 30-reading calibration.
- Test screen sleep, haptics, notifications, feedback, disconnection, retry, and CSV export.
- Obtain an approved participant protocol before collection. Report alert counts, response coverage, missingness, and subjective responses with denominators.
- A Normal response is not clinical ground truth. No effectiveness or accuracy claim is currently supported.

## Slide 8 — Conclusion and next step

The event architecture works in a paired-device smoke test. Worn-watch telemetry yielded physiological values. The first calibration exposed a likely startup-window artifact and a likely false prototype Level 2 alert; a settling period was added and one corrected baseline was saved. The next task is to check repeatability and sustained post-calibration behavior. Final conclusions must come from later verified device and approved study observations.
