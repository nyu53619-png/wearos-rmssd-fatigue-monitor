# Project Structure

**Root:** `E:\Seminar project`  
**Updated:** 2026-11-06

```text
E:\Seminar project\
├── app/                         Wear OS application
│   ├── libs/samsung-health-sensor-api-1.4.1.aar
│   └── src/
│       ├── main/java/com/example/rmssdwatch/
│       │   ├── health/           Sensor adapters, IBI/RMSSD, fixed baseline, warning policy, history
│       │   ├── presentation/     RecordingService and Compose watch screens
│       │   └── sync/             Durable event outbox and Wear Data Layer client
│       ├── test/                 Watch JVM unit tests
│       └── androidTest/          Four parser/calculator device tests; avoid rerunning on retained data
├── phone/                       Android companion application
│   └── src/
│       ├── main/java/com/example/rmssdwatch/phone/
│       │                        Data Layer listener, UUID store, backend forwarding, CSV export
│       └── test/                 Phone JVM unit tests
├── backend/                     Standard-library Python server and research scripts
│   ├── warning_backend.py       Optional private-network event API and legacy demo policy
│   ├── analyze_events.py        Descriptive event analysis
│   ├── replay_policy.py         Approximate policy replay
│   ├── test_*.py                Backend unit tests
│   ├── README.md                Run and demonstration instructions
│   └── device-smoke-events.csv  Nine device smoke-test events, not study data
├── project_review/              Five analysis documents
├── presentation-output/         Slide outline and older progress deck
├── SEMINAR_REPORT_DRAFT.md       Evidence-labeled paper draft
├── gradlew.bat                   Windows Gradle wrapper
├── settings.gradle.kts          Android module inclusion
└── build.gradle.kts             Root Gradle configuration
```

Key watch files: `app/src/main/java/com/example/rmssdwatch/health/SamsungSensorController.kt` owns Samsung SDK access; `IbiDataParser.kt`, `TimedIbiWindow.kt`, and `RmssdCalculator.kt` form the RMSSD pipeline. `BaselineStore.kt` saves the fixed 30-reading median baseline. `WarningPolicy.kt` and `WarningStateMachine.kt` are pure Kotlin. `presentation/RecordingService.kt` owns sensing lifecycle, calibration spacing, warning evaluation, local feedback, and telemetry batching. `presentation/MainActivity.kt`, `LiveMeasurementScreen.kt`, `FeedbackScreen.kt`, `EmergencySimulationScreen.kt`, and `TrendScreen.kt` provide watch UI. `sync/EventOutbox.kt` persists unsent events, and `WearSyncClient.kt` sends them to the phone.

Key phone files: `phone/src/main/java/com/example/rmssdwatch/phone/MeasurementListenerService.kt` receives Wear Data Layer messages and acknowledges after storage. `PhoneEventStore.kt` deduplicates UUIDs. `EventForwarder.kt` and `BackendRetryJobService.kt` deliver to the optional local backend. `PhoneMainActivity.kt` configures the private address and exports CSV. `PhoneMeasurementStore.kt` retains completed readings.

The local SDK AAR is a project dependency. Gradle test, lint, and assembleDebug pass. The latest test reports show 67 watch JVM, 11 phone JVM, and 29 Python backend tests passing. Four older instrumentation tests passed before the current baseline change, but their Gradle task unexpectedly removed the watch app and private data; it must not be rerun for this check. The reinstalled watch and phone exchanged nine initial test events with the local Python backend and an empty watch outbox. Later worn-watch recording delivered heart rate, RMSSD, wrist temperature, and up to 22 valid IBIs. A corrected 30-reading baseline was saved once on device; long-term validity remains open.
