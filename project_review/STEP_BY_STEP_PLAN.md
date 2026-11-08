# Step-by-Step Completion Plan

**Root:** `E:\Seminar project`  
**Updated:** 2026-11-06  
**Priority:** Finish the watch-centric technical and academic core before optional polish. The official rubric is unavailable by owner choice; reconcile it if later supplied.

## 1. Verify repeatable live Samsung sensor acquisition

- **Why:** The first short recording lacked physiological values; a later worn-watch recording delivered heart rate, RMSSD, wrist temperature, and up to 22 valid IBIs. Repeatability, timestamp handling, and screen-off behavior remain unverified.
- **Files:** `E:\Seminar project\app\src\main\java\com\example\rmssdwatch\health\SamsungSensorController.kt`; `...\presentation\RecordingService.kt`; device evidence in `E:\Seminar project\project_review\PROJECT_STATUS.md`.
- **Implementation:** Wear the Galaxy Watch7 snugly at rest; confirm Samsung Health Sensor Service developer mode and watch permissions. Inspect the watch's connection/error text and filtered SDK logs during a short session. Check tracker availability, callback values/status codes, SDK timestamp basis, and screen-off batches. Fix only an observed cause. Stop sensing afterward. Do not run Gradle connected instrumentation.
- **Difficulty:** High. **Depends on:** Worn watch and local device access.
- **Verify:** Repeated saved, timestamped readings have valid heart rate, at least 10 valid IBIs, positive RMSSD, and a documented skin-temperature availability result; no sensor listener remains after Stop.

## 2. Validate the 30-reading fixed resting baseline

- **Why:** The first 30-observation watch calibration produced an inflated RMSSD baseline and a Level 2 prototype alert with a Normal response. The corrected 60-second settling period has now completed once on device, yielding a new 84.8-ms baseline and an initial 85.0-ms post-calibration sample. Repeatability and long-term stability remain open.
- **Files:** `E:\Seminar project\app\src\main\java\com\example\rmssdwatch\health\BaselineStore.kt`; `...\presentation\RecordingService.kt`; their JVM tests; `E:\Seminar project\SEMINAR_REPORT_DRAFT.md`.
- **Implementation:** Start a new calibration while seated and resting. The watch waits 60 seconds after the first usable RMSSD, then collects 30 accepted readings at least one second apart; a >15-second valid-reading gap restarts settling. Record elapsed time, accepted count, valid IBI counts, and temperature availability. Compare the saved median with stable post-calibration RMSSD and confirm it remains fixed. Do not use the prior inflated baseline as research evidence.
- **Difficulty:** Medium. **Depends on:** 1.
- **Verify:** UI reaches 30/30, saved baseline survives app restart, and repeated evaluation retains the same baseline values. Resolve whether the protocol requires 30 valid temperature observations as well; current code uses any available temperature values.

## 3. Exercise local warning and feedback behavior

- **Why:** Pure JVM tests cover thresholds, hysteresis, cooldown, and insufficient signal; visual and haptic behavior needs device evidence.
- **Files:** `E:\Seminar project\app\src\main\java\com\example\rmssdwatch\health\WarningPolicy.kt`, `WarningStateMachine.kt`; `...\presentation\FeedbackScreen.kt`, `EmergencySimulationScreen.kt`, `RecordingService.kt`.
- **Implementation:** Use safe synthetic policy tests for Levels 1–3. On the watch, verify manual SOS countdown, cancellation, timeout, feedback prompt, notification behavior, and round-screen layout. Do not induce physiological distress. Record whether Level 1/2 haptics and cooldown behave as designed when controlled inputs are available.
- **Difficulty:** High. **Depends on:** 1–2 for physiological alerts; manual SOS can be checked independently.
- **Verify:** Dated device matrix with observed screen/haptic/timing outcomes and matching event records. The simulated fallback never contacts emergency services.

## 4. Test transport recovery, export, and deduplication

- **Why:** Eighty-three events crossed watch → phone → Python with matching UUIDs and an empty watch outbox; offline behavior is untested.
- **Files:** `E:\Seminar project\app\src\main\java\com\example\rmssdwatch\sync\EventOutbox.kt`, `WearSyncClient.kt`; `E:\Seminar project\phone\src\main\java\com\example\rmssdwatch\phone\PhoneEventStore.kt`, `EventForwarder.kt`, `BackendRetryJobService.kt`, `PhoneEventCsvExporter.kt`; `E:\Seminar project\backend\warning_backend.py`.
- **Implementation:** With safe test events, disconnect/reconnect phone and pause/restart backend. Observe retained watch outbox, phone pending events, retries, ACKs, and one backend row per UUID. Export phone CSV without clearing history. Keep test events labeled separately from study data.
- **Difficulty:** High. **Depends on:** Device pairing and backend; Task 1 for physiological telemetry.
- **Verify:** UUID trace across three stores; retry completes after reconnection; duplicates do not add rows; CSV matches stored events.

## 5. Agree on the evaluation protocol

- **Why:** There is no approved participant dataset, and a subjective Normal response is not clinical ground truth.
- **Files:** Protocol document to be created with school approval; `E:\Seminar project\backend\README.md`; methods section of `E:\Seminar project\SEMINAR_REPORT_DRAFT.md`.
- **Implementation:** Define participant/guardian consent as applicable, pseudonyms, resting and ordinary activity conditions, timing, exclusions, missing-signal handling, stopping rules, storage, and retention. Use descriptive feasibility claims. Establish how false-alert proxies and response coverage are counted.
- **Difficulty:** High. **Depends on:** 1–4 and supervisor guidance.
- **Verify:** A dated approved protocol and a pilot session that yields complete event and response linkage.

## 6. Generate reproducible results

- **Why:** Analysis scripts have only synthetic fixture validation.
- **Files:** `E:\Seminar project\backend\analyze_events.py`, `replay_policy.py`, their tests; approved raw CSV and generated figures; final report.
- **Implementation:** Preserve raw exports. Run analysis on approved pseudonymized sessions, report denominators and missingness, and inspect figures. Keep replay estimates distinct from observed watch decisions. Do not calculate sensitivity or specificity without independent reference labels.
- **Difficulty:** Medium to high. **Depends on:** 5.
- **Verify:** Documented commands regenerate every table and plot from immutable raw inputs.

## 7. Finish paper and presentation

- **Why:** The current report and slide outline are drafts, and official formatting instructions are unavailable.
- **Files:** `E:\Seminar project\SEMINAR_REPORT_DRAFT.md`; `E:\Seminar project\presentation-output\SEMINAR_SLIDE_OUTLINE.md`; later final deliverables.
- **Implementation:** Describe the fixed 30-reading median baseline, actual device observations, limitations, and real study results only. Reconcile official Vorlagen if provided. Prepare a live or recorded demonstration with the simulated SOS clearly labeled.
- **Difficulty:** Medium. **Depends on:** 1–6.
- **Verify:** Every claim points to source, device evidence, or approved data; paper and slides agree on counts and limitations.
