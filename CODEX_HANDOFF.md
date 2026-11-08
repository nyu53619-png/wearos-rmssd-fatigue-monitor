# RMSSDWatch Codex handoff

> Historical notes from earlier project stages. For the current 2026-11-06 architecture, test counts, requirements, and remaining work, read `project_review/PROJECT_STATUS.md`, `project_review/REQUIREMENTS_GAP_ANALYSIS.md`, and `project_review/STEP_BY_STEP_PLAN.md`. Figures and statements below such as 10 saved readings, no JVM tests, and the Trend screen still being future work are superseded. Preserve this file as a record; do not use its old status claims for the final paper.

Phone URL boundary update: RFC1918 validation is now isolated in pure `phone/PrivateBackendUrl.kt`; `LocalBackend.kt` uses it for both saving and sending. `PrivateBackendUrlTest.kt` covers allowed 10/8, 172.16/12, and 192.168/16 addresses and rejects HTTPS, hostnames, public, loopback, link-local, credentials, paths, queries, fragments, invalid octets, and malformed ports. JUnit is centralized in the version catalog. Fresh `test lint assembleDebug` passes: 48 watch JVM tests and 2 phone JVM tests, all with zero failures.

Compatibility/lint update: `RecordingService.kt` now uses `FOREGROUND_SERVICE_TYPE_HEALTH` only on API 34+, with the compatible foreground call on API 30–33. Alert notifications no longer add the Wear-recent `CLEAR_TOP` flag. The phone manifest's Data Layer filter is expressed as independent attributes and the phone has a local vector launcher icon. Fresh `test lint assembleDebug` passes; 48 watch JVM tests have zero failures. The previous foreground-service, WearRecents, obsolete SDK, intent-filter, and missing-icon warnings are gone.

Phone backend retry update: `phone/EventForwarder.kt` now attempts immediate delivery and schedules a persisted `JobScheduler` retry with network constraint and exponential backoff. `BackendRetryJobService.kt` replays the phone's durable unforwarded event queue when Android runs the job, including after process death or reboot; `LocalBackend.kt` uses the job's network on API 28+. The phone manifest adds the job service and required network/boot permissions. Fresh Gradle `test lint assembleDebug` passes. Retry timing and phone-to-PC behavior remain device-unverified; Android decides when an eligible job runs.

Phone backend retry update: `phone/EventForwarder.kt` now attempts immediate delivery and schedules a persisted `JobScheduler` retry with network constraint and exponential backoff. `BackendRetryJobService.kt` replays the phone's durable unforwarded event queue when Android runs the job, including after process death or reboot; `LocalBackend.kt` uses the job's network on API 28+. The phone manifest adds the job service and required network/boot permissions. Fresh Gradle `test lint assembleDebug` passes. Retry timing and phone-to-PC behavior remain device-unverified; Android decides when an eligible job runs.

Offline delivery update: The 500-event watch outbox now admits transition, feedback, and simulated-fallback events even when full by replacing the oldest unsent ordinary telemetry batch. Ordinary telemetry is rejected at capacity, and the in-memory telemetry batch remains capped at five samples. `EventRetentionPolicyTest.kt` covers the priority rule. `WearSyncClient.kt` now targets only reachable nodes that advertise the phone's `rmssd_event_receiver` capability. Fresh Gradle `test lint assembleDebug` passes. This protects critical events but can reduce telemetry coverage during extended disconnection; record that limitation in any evaluation.

Offline delivery update: The 500-event watch outbox now admits transition, feedback, and simulated-fallback events even when full by replacing the oldest unsent ordinary telemetry batch. Ordinary telemetry is rejected at capacity, and the in-memory telemetry batch remains capped at five samples. `EventRetentionPolicyTest.kt` covers the priority rule. `WearSyncClient.kt` now targets only reachable nodes that advertise the phone's `rmssd_event_receiver` capability. Fresh Gradle `test lint assembleDebug` passes. This protects critical events but can reduce telemetry coverage during extended disconnection; record that limitation in any evaluation.

Watch sensor startup update: `RecordingService.kt` now calls `SamsungSensorController.connect()` when Start or Calibration is requested, waits for Samsung Health Sensor Service's connection callback before calling `getHealthTracker`, and cancels a pending start when the user stops or enters the manual SOS demo. Connection loss/error flushes buffered telemetry and interrupts calibration. A stale feedback prompt is recorded as superseded before a new session/calibration. `MainActivity.kt` says “Sensors idle” before connection. Fresh Gradle `test lint assembleDebug` passes. This is source/build verification only; no watch is attached for Samsung SDK runtime validation.

Backend replay update: `backend/replay_policy.py` reads the exported event CSV, selects approximately 10-second telemetry windows, writes `policy_replay.csv`, and renders per-session RMSSD/heart-rate SVG plots with observed watch transitions. Plots show gaps and an empty state for sessions without values. `backend/test_replay_policy.py` covers persistence, missing signal, gaps, de-escalation, plot output, and threshold parity with `WarningPolicy.kt`. Replay is exploratory because telemetry sampling is independent of watch evaluation. The Python executable is currently unavailable in this shell, so these new tests have not been run; earlier test counts below are historical. `adb devices` currently reports no attached device.

## Current update — 2026-11-06

The older Trend-screen task below is complete. The watch now owns live warning decisions: `SamsungSensorController.kt` supplies a 60-second `TimedIbiWindow`, `BaselineStore.kt` persists the 30-observation resting baseline, and pure `WarningStateMachine.kt` applies the demonstration policy. `RecordingService.kt` drives local vibration and feedback. Watch transition/response events enter `sync/EventOutbox.kt`, are sent by `WearSyncClient.kt`, and are acknowledged after the phone's `PhoneEventStore.kt` commits them. The optional PC backend logs deduplicated events in `watch-events.csv`. The older Python state machine is retained only for isolated legacy demos.

The watch Trend screen now lives in `presentation/TrendScreen.kt`. The Level 1/2 feedback timeout records an unanswered prompt without escalating to SOS; expiry of a Level 3 countdown records a `sos_simulation` fallback event. Active recording, calibration, warning decisions, feedback countdowns, and outbox retry now live in `presentation/RecordingService.kt`, a health foreground service started by an explicit watch action. `MainActivity.kt` binds to its state and no longer stops recording in `onPause()`. Gradle build/tests/lint pass, but this lifecycle behavior has not been verified on a connected Galaxy Watch. Test screen sleep, activity return, explicit stop, permission denial, and notification behavior before claiming unattended reliability.

Fresh Gradle `test`, `lint`, and `assembleDebug` pass; 41 watch JVM tests and 9 Python backend tests pass. `adb devices` currently shows no connected watch, so on-device integration and round-screen behavior remain unverified. The official academic templates/rubric have not yet been supplied. Do not claim the seminar project or experimental evaluation is complete.

Further update: ordinary telemetry is now sampled at most every five seconds and queued in batches of up to five roughly every 20 seconds. The backend stores each batch's `samples_json`; `backend/analyze_events.py` calculates descriptive session summaries and a subjective false-positive proxy. The current backend suite has 13 passing tests. No real experimental dataset has been collected in this workspace.

Sync update: the phone advertises `rmssd_event_receiver` in `phone/src/main/res/values/wear.xml`. The watch `EventAckListenerService` listens for that capability becoming reachable, retries queued events, and advances a bounded 20-event delivery window as UUID acknowledgements arrive. `EventDeliveryWindowTest.kt` has four passing JVM tests for backlog draining, expiry, failure, and reconnect reset. End-to-end reconnect behavior still needs a watch/phone device test.

Backend update: `EventLogger` accepts the watch's Level 3 `sos_simulation` countdown-expiry event, validates its related alert ID, and deduplicates it. Transition events now carry `prompt_requested`, and the Python analysis separates requested prompts from cooldown-suppressed transitions. Older CSVs are accepted with unknown prompt status; response coverage is omitted when that status is unknown. The flag records the prompt decision, not confirmed visibility. The new schema and phone exporter columns have a contract test. Device-delivery validation and real research data are still missing.

Watch alert UI update: Levels 1/2 now use a dedicated round-screen `FeedbackScreen.kt`; Level 3 uses `EmergencySimulationScreen.kt`. `RecordingService.kt` posts a quiet Level-1 notification or a prominent Level-2/3 notification that opens the watch UI, and requests `POST_NOTIFICATIONS` on Android 13+. Local haptics remain separate. The Level-3 simulation is latched until user dismissal so its countdown cannot silently disappear on de-escalation. Build, JVM tests, and lint pass; notification presentation, permission denial, and screen-sleep behavior still require a connected Galaxy Watch test.

Signal/storage update: `RecordingService.kt` now reports missing RMSSD/HR or weak IBI windows to `WarningStateMachine.onInsufficientSignal()` and resets pending escalation after a long callback gap. This preserves the current warning level but prevents separated valid windows from counting as consecutive; a JVM regression test covers it. `MeasurementStore.kt` and `AlertFeedbackStore.kt` now refuse to overwrite unreadable prior JSON, use durable commits, and surface failure to the watch UI. Watch completed-measurement history remains bounded to 10 entries; widening it requires revisiting the current history resend, which sends every saved entry when the service starts.

Updated: 2026-09-01

## How to continue

Open `E:\Seminar project` as the workspace in VS Code and use the Codex extension, or open the VS Code integrated terminal and run Codex CLI from this directory. The Codex VS Code extension is supported, and the CLI can also be used from an IDE terminal.

Start with this prompt:

> Read `AGENTS.md` and `CODEX_HANDOFF.md`. Continue the RMSSDWatch project from its current state. Implement the Trend screen using local history: show RMSSD and heart-rate line charts, average values, and a not-enough-data state. Preserve existing data and the Samsung Health Sensor SDK setup. Run test, lint, assembleDebug, and connectedDebugAndroidTest when a watch is connected.

## Completed

- Located the real project at `E:\Seminar project`.
- Confirmed the local Samsung Health Sensor SDK AAR is present:
  `app\libs\samsung-health-sensor-api-1.4.1.aar`
- Connected `HealthTrackingService` and continuous heart-rate tracking.
- Added API 36 heart-rate permission support:
  `android.permission.health.READ_HEART_RATE`
- Added legacy `BODY_SENSORS` fallback for API 35 and lower.
- Displayed live heart rate and RMSSD from IBI samples.
- Added lifecycle cleanup for the tracker and sensor service.
- Added valid IBI filtering: status must be `0` and value must be nonzero.
- Added local measurement history with timestamp, heart rate, and RMSSD.
- Added history display for the latest 10 readings.
- Added instrumentation tests for RMSSD calculation and IBI filtering.

## Important source files

- `app\src\main\java\com\example\rmssdwatch\presentation\MainActivity.kt`
  - Activity lifecycle, Samsung tracker connection, live state, Start/Stop, and current UI.
- `app\src\main\java\com\example\rmssdwatch\health\RmssdCalculator.kt`
  - Pure RMSSD calculation.
- `app\src\main\java\com\example\rmssdwatch\health\IbiDataParser.kt`
  - Samsung IBI status/value filtering.
- `app\src\main\java\com\example\rmssdwatch\health\MeasurementStore.kt`
  - Offline SharedPreferences history storage.
- `app\src\main\AndroidManifest.xml`
  - Wear OS and health permissions.
- `app\src\androidTest\java\com\example\rmssdwatch\health\RmssdCalculatorTest.kt`
- `app\src\androidTest\java\com\example\rmssdwatch\health\IbiDataParserTest.kt`

## Verified commands

- `gradlew.bat test` — passed; the project currently has no JVM unit-test source.
- `gradlew.bat lint` — passed.
- `gradlew.bat assembleDebug` — passed.
- `gradlew.bat connectedDebugAndroidTest` — passed previously with 4 tests on `SM-L300 - 16`.
- Real-watch smoke test — live heart rate, RMSSD, and history were observed.

## Known constraints

- No Git repository is present at the project root, so review changes carefully and create a backup before large edits.
- Instrumentation tests require the connected Galaxy Watch; no emulator is configured.
- Do not claim sensor behavior from JVM tests alone.
- The app is intended for fitness/wellness measurement, not medical diagnosis.

## Roadmap

1. Trend screen using existing local history.
2. Improve history presentation and session details.
3. Add permission, disconnected, unsupported-tracker, and no-valid-reading UI states.
4. Add broader tests for storage and Compose UI behavior.
5. Add optional CSV export or phone transfer only if required by the seminar.
