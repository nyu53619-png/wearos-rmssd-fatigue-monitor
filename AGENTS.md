# RMSSDWatch project instructions

## Project

- Platform: Android Wear OS
- Language: Kotlin
- UI: Jetpack Compose for Wear OS
- Package: `com.example.rmssdwatch`
- Project root: `E:\Seminar project`
- Sensor SDK: local `app/libs/samsung-health-sensor-api-1.4.1.aar`
- Device tested: Samsung Galaxy Watch, model `SM-L300`, API 36

## Working rules

- Preserve existing files and local measurement history. Do not reset app data, delete signing keys, or install SDK packages without explicit approval.
- Keep the app offline unless a phone-sync or cloud feature is explicitly requested.
- Keep Samsung Health Sensor SDK calls behind small, testable helpers when expanding the app.
- Support round screens, lifecycle interruptions, permission denial, disconnected sensors, and missing readings.
- Use the Gradle wrapper from the project root.

## Verification commands

```powershell
.\gradlew.bat test
.\gradlew.bat lint
.\gradlew.bat assembleDebug
adb devices
.\gradlew.bat connectedDebugAndroidTest
```

The instrumentation test command requires a connected Galaxy Watch. The Samsung Health Sensor SDK does not provide emulator coverage for this project.

## Current next objective

Implement a Trend screen using the locally saved measurements. Show RMSSD and heart-rate trends, averages, and a not-enough-data state. Avoid adding a chart dependency; use Compose Canvas or another existing Compose primitive.
