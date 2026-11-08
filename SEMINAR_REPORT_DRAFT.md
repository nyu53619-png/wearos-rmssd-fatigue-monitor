# RMSSDWatch: Watch-Local Biofeedback from Heart-Rate Intervals

**Seminar report draft — 6 November 2026**  
**Status:** Technical draft. Local checks, device transport, physiological telemetry, one failed-quality calibration, and one corrected calibration are documented below. Participant evaluation and longitudinal warning validation remain open. The owner chose to proceed without official formatting templates for now.

## Abstract

RMSSDWatch is a Wear OS prototype for local heart-rate variability feedback. The watch acquires Samsung sensor data, filters inter-beat intervals (IBIs), computes a rolling root mean square of successive differences (RMSSD), and compares it with a personal fixed resting baseline. A pure Kotlin warning state machine assigns demonstration Levels 0–3. The phone stores watch events and forwards them to an optional Python backend on a private network for research analysis. The system is a software demonstration, not a diagnostic or emergency-response device. The watch-to-phone-to-backend event path passed a smoke test, and a worn-watch recording delivered physiological values. A corrected 30-reading baseline was saved; participant outcomes and longer-term warning behavior remain unverified.

## Question and scope

The working question is whether a watch can make time-sensitive biofeedback decisions locally while the phone and Python backend provide durable research logging. This report evaluates implementation feasibility, event reliability, and reproducibility. It does not claim clinical accuracy or fatigue detection effectiveness. Official seminar assessment criteria are not available; `info Project  Yu .doc` is a probe essay.

## Architecture

The authoritative real-time layer is the watch. `app/src/main/java/com/example/rmssdwatch/health/SamsungSensorController.kt` wraps the local Samsung Health Sensor SDK AAR. `IbiDataParser.kt`, `TimedIbiWindow.kt`, `RmssdCalculator.kt`, and `SensorTimestampMapper.kt` filter and time readings. `BaselineStore.kt` persists the personal baseline. Pure Kotlin `WarningPolicy.kt` and `WarningStateMachine.kt` evaluate deviations. `presentation/RecordingService.kt` owns sensing, calibration, local feedback, telemetry batching, and lifecycle. Compose watch screens show live values, feedback, a simulated emergency countdown, and trends.

The phone is a durable bridge, not part of the immediate alert decision. `phone/src/main/java/com/example/rmssdwatch/phone/MeasurementListenerService.kt` receives events and acknowledges after local storage. `PhoneEventStore.kt` deduplicates event UUIDs. `EventForwarder.kt` and `BackendRetryJobService.kt` send pending records to the private-network backend. The Python `backend/warning_backend.py` logs event UUIDs idempotently. `analyze_events.py` and `replay_policy.py` produce descriptive summaries and approximate policy replay.

## Measurement and fixed baseline

For accepted IBI values, RMSSD is `sqrt(sum((IBI[i+1] - IBI[i])^2)/(N - 1))`. The watch retains a timestamp-based rolling 60-second IBI window. It refuses warning evaluation when fewer than 10 valid IBI samples or required heart-rate/RMSSD values are available. A zero RMSSD is mathematically valid during evaluation, but calibration skips it because percentage comparison needs a positive baseline. The Samsung SDK specifies data-point timestamps in milliseconds without fully documenting the clock domain; `SensorTimestampMapper.kt` handles epoch or elapsed forms, pending real-device validation. [Samsung data specifications](https://developer.samsung.com/health/sensor/guide/data-specifications.html), [Samsung DataPoint reference](https://developer.samsung.com/health/sensor/api-reference/com/samsung/android/service/health/tracking/data/DataPoint.html)

The owner selected a fixed baseline. After the first usable RMSSD/heart-rate reading with at least 10 valid IBIs, `BaselineWarmup` now waits 60 seconds for startup IBIs to leave the rolling window; a gap over 15 seconds restarts that wait. `BaselineCalibrator` then accepts 30 resting observations spaced at least one second apart. It stores median RMSSD and heart rate and median wrist skin/ambient temperature when valid readings exist. `RecordingService.kt` saves that baseline and keeps it constant until explicit recalibration. The minimum after the first usable reading is approximately 90 seconds, and SDK callback timing can extend it. If no wrist temperature is available, its warning threshold is inactive. The protocol must decide whether 30 valid temperature observations are mandatory before participant collection.

## Demonstration warning policy

Level 0 is normal. Level 1 represents an illustrative RMSSD decrease or wrist temperature deviation, with a gentle vibration and Normal/Not really prompt. Level 2 represents sustained or larger deviation, with stronger feedback. Level 3 is a simulated extreme state or manual SOS: the watch displays a red countdown and records a simulated fallback if unanswered. No call or message is sent to emergency services. The state machine uses consecutive-window persistence, hysteresis, a 60-second repeat-notification cooldown, and immediate escalation bypass. These are engineering parameters, not medical thresholds. Missing/low-quality signals do not count as recovery or escalation. Wrist skin temperature is not core body temperature. [Samsung sensor documentation](https://developer.samsung.com/health/sensor/guide/data-specifications.html)

## Event reliability and privacy

Each event contains session and event UUIDs, measurement timestamp, warning level/transition, available measurements and baseline context, valid IBI count, optional temperatures, and response linkage. The watch retains a bounded local outbox and queues ordinary telemetry in batches. Transitions and feedback are sent promptly; the phone commits before ACK. The Python event logger deduplicates by UUID. The backend accepts only a configured private IPv4 URL on the phone and is optional for watch alerts. Test logs and participant data must be kept distinct, pseudonymized, and subject to an approved retention plan. An outbox can fill during prolonged disconnection, so telemetry coverage is not guaranteed to be complete.

## Verification to date

| Check | Observed result | Limit |
|---|---|---|
| Gradle wrapper `test lint assembleDebug` | Passed; 67 watch JVM and 11 phone JVM tests | Source-level/unit verification, not live sensor evidence |
| Python backend unit tests | 29 passed with Python 3.13.17 | Backend and synthetic analysis behaviors only |
| Four older watch instrumentation tests | Passed IBI parser/calculator tests on Galaxy Watch SM-L300, API 36 | Run occurred before the latest baseline change and unexpectedly removed watch app/private data; do not rerun connected instrumentation |
| Current watch/phone redeployment | Debug APKs reinstalled; phone's two previous saved measurements retained | Does not restore lost watch-only history |
| Manual SOS and initial short recording | Nine event UUIDs matched between phone and `backend/device-smoke-events.csv`; phone marked all forwarded; watch outbox emptied | First five telemetry batches contained 18 snapshots without physiological values. |
| Later worn-watch recording | Backend received heart rate, RMSSD, wrist temperature, and up to 22 valid IBIs; the user observed BPM around 15 seconds and RMSSD/IBI around 50 seconds | Fixed baseline, long-term sensing, and warning outcomes remain unverified. |
| First 30-reading calibration | Baseline RMSSD was about 273.7 ms; next stable readings were about 45–55 ms. The watch entered Level 2, and the user answered Normal. | Calibration included much higher startup RMSSD values that aged out of the rolling window. The alert is a quality warning for this prototype, not evidence of a health state. |
| Corrected calibration build and device run | Added 60-second settling after first usable RMSSD and two pure JVM tests; 67 watch JVM tests, lint, and debug build pass. The watch saved a schema-2 baseline from 30 observations at about 21:37: RMSSD 84.8 ms, heart rate 83 bpm, and wrist skin temperature 28.55 °C. The first post-calibration RMSSD sample was 85.0 ms. | One corrected run supports basic calibration operation; repeatability and longer-term warning behavior remain unverified. |
| Ordinary session after corrected calibration | The baseline timestamp remained fixed. One new completed reading synced to the phone. A Level 2 transition occurred at RMSSD 43.6 ms against baseline 84.8 ms; the user answered Normal. Phone and backend held 83 matching unique event IDs, and the watch outbox was empty. | Normal is a subjective response, not proof that the alert was physiologically false. No independent reference measurement was collected. |

The Python server was reachable from the Samsung Galaxy A54 over private Wi-Fi. The first nine backend rows comprise two transitions, one unanswered feedback event, one simulated fallback, and five telemetry batches. Later telemetry demonstrated physiological acquisition when the watch was worn. These are smoke-test data, not participant observations. Device haptics, Level 1/2 warning presentation, repeated sensor reliability, and disconnected retry need further tests.

## Proposed evaluation method

First, diagnose sensor acquisition on a snugly worn, resting watch and document Samsung Health Sensor Service developer mode, permissions, tracker availability, callback status, and timestamp behavior. Next, complete the 30-reading calibration and confirm the baseline remains unchanged across subsequent measurements and app restart. Test manual SOS and offline transport with safe software inputs. With school approval, define consent, pseudonyms, session conditions, missing-data exclusions, stopping rules, and response timing before collecting participants. Analyze response coverage, warning counts, telemetry gaps, and subjective Normal responses with denominators. A Normal answer is a perceived false-alert proxy, not independent ground truth. Do not report sensitivity or specificity without reference labels.

## Current limitations and conclusion

The present implementation supports watch-local decisions and a working three-tier event transport. A worn-watch recording produced physiological input. The first 30-reading baseline was unstable and led to a Level 2 alert with a Normal response; a corrected run saved a lower baseline with a close first post-calibration reading. A later ordinary recording kept that baseline fixed and produced another Level 2 alert with a Normal response. These runs do not establish alert correctness, battery efficiency, user benefit, or clinical performance. The final academic conclusion must be updated from actual approved results.
