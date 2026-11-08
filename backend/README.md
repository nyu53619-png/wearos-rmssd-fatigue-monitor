# Local warning-system demo

This is an engineering prototype using relative mock thresholds for statistical and biofeedback evaluation, not a medical device or diagnostic system. Temperature is wrist skin/contact temperature, not core body temperature; mock fluctuations are not fever detection. The configurable thresholds below only demonstrate a data pipeline and must not be used for health decisions. Level 3 is a simulation and never calls or messages anyone.

## Data flow

The watch uses the Samsung Health Sensor SDK for heart rate, inter-beat intervals, wrist skin temperature, and ambient temperature. It calculates RMSSD over a 60-second rolling window, saves its resting baseline locally, and makes real-time warning decisions on the watch. A phone or PC is not required for an alert. Completed readings are stored locally and copied to the phone when connected. Warning transitions and responses enter a bounded watch outbox, along with batches of ordinary telemetry sampled at most every five seconds and queued about every 20 seconds. At outbox capacity, critical transition/feedback/SOS-simulation events replace the oldest unsent ordinary telemetry; ordinary telemetry is skipped until space returns. Thus prolonged disconnection can reduce research telemetry coverage. The 20-event transport window rotates through unacknowledged events after expiry so a blocked first group does not indefinitely hold later events. A newly queued critical event can claim one transport slot for the next send attempt; the displaced event remains in the durable outbox for retry. While a capable phone is reachable, a single 30-second timer also retries pending events if their acknowledgement is lost after recording stops; the timer stops repeating when no phone is reachable. The phone stores events before acknowledging them to the watch. It attempts backend delivery immediately in bounded batches, commits delivered IDs together, and schedules a persisted, network-constrained retry job for unforwarded events; Android decides when that job runs. The optional private-network Python backend logs the events to `backend/watch-events.csv` by event UUID; duplicate delivery does not add duplicate rows. Telemetry batches have a `samples_json` CSV field containing the individual timestamped snapshots. The older `/api/measurements` state machine remains for isolated software demonstrations, but it does not control the watch's live alerts. No cloud service is used.

Completed-reading history now uses one non-urgent Wear Data Layer item rather than individual messages. The watch keeps up to 500 readings, and the phone merges the snapshot after synchronization; this can be delayed after reconnection. The event outbox described above is separate and still carries immediate warning transitions and feedback.

## Run on a trusted private Wi-Fi network

1. On the PC, open PowerShell in `E:\Seminar project` and run:

   ```powershell
   $pythonExe = Join-Path $env:LOCALAPPDATA 'Programs\Python\Python313\python.exe'
   & $pythonExe .\backend\warning_backend.py --host 0.0.0.0 --port 8000
   ```

   The path above is the verified per-user installation on this PC. On another PC, use its Python executable. Keep this terminal open. The server binds to the local network only because the phone must reach the PC; do not use public/untrusted Wi-Fi. Allow Python through Windows Firewall only on a **Private** network if Windows asks.

2. Find the PC's IPv4 address for the same Wi-Fi network (for example `192.168.1.20`). On the phone, open **RMSSD Watch (Synced)**, enter `http://192.168.1.20:8000` with your actual address, then tap **Save local demo backend**. The app accepts only a numeric RFC1918 private IPv4 address. If none is saved, the phone retains events locally for later retry.

3. Tap **Start resting baseline** on the watch and remain seated/resting. Baselines made before the settling fix remain stored but are marked for recalibration and are not used for automatic warnings. After the first usable RMSSD/heart-rate reading with at least 10 valid IBIs, the watch waits 60 seconds for the rolling window to settle; a signal gap over 15 seconds restarts that wait. It then collects 30 accepted observations spaced at least one second apart. Total calibration takes longer than 90 seconds in ideal conditions and can take longer with delayed callbacks. The active session runs in a watch foreground service. The temperature baseline is optional when valid readings are unavailable; verify both timing and temperature availability on the Galaxy Watch.

4. For a safe software demonstration, use the Python tests to verify mocked Level 1/2 inputs. Do not try to provoke abnormal physiology in yourself. The live prototype alerts are illustrative only; real HRV varies with many factors and device/measurement conditions.

5. On a new alert, the watch asks whether you feel well. Choose **Normal** or **Not really**. The watch stores feedback locally and queues a correlated feedback event. When the app is away, a watch notification opens the feedback screen; Level 1 uses a quiet channel, and Levels 2/3 use a more prominent channel. Android 13+ requires notification permission for these alert cards, while local haptics and sensing can continue if it is denied. With a connected phone and configured backend, the backend appends transition and response rows to `backend/watch-events.csv`. An unanswered Level 1/2 prompt is recorded as a timeout; it does not cause Level 3. The Level 3 simulation remains visible until dismissed. An expired 30-second countdown records a simulated fallback event. No emergency services are contacted. **Simulate SOS (demo)** exercises Level 3 manually.

The watch's illustrative policy is defined in `app/src/main/java/com/example/rmssdwatch/health/WarningPolicy.kt`. It uses a saved fixed baseline from 30 accepted resting observations, three consecutive evaluation windows for escalation, and a 60-second vibration cooldown. Zero RMSSD is skipped during baseline calibration because the baseline must be positive, but after calibration it is a valid mathematical result and represents a 100% relative drop. The Python replay follows the same rule. Its default Level 1 threshold is a 20% RMSSD decrease or 1.5 °C wrist skin-temperature difference; Level 2 includes a 40% decrease or combined deviations. Level 3 is simulated. The backend accepts `sos_simulation` countdown-expiry events and deduplicates them by UUID. The separate Python `DemoThresholds` apply only to legacy backend demonstrations. None of these thresholds is a clinical standard.

Run backend unit tests from the project root:

```powershell
$pythonExe = Join-Path $env:LOCALAPPDATA 'Programs\Python\Python313\python.exe'
& $pythonExe -m unittest discover -s backend -v
```

The verified local environment uses per-user Python 3.13.17 at that path because `python` is not on this shell's PATH. Use `& $pythonExe` for the analysis and replay commands below on this PC; on another PC, a working `python` command is equivalent. The backend uses only the standard library. The local run passed 29 tests and both CLIs on a temporary synthetic fixture; those fixture outputs are not participant results.

The phone JVM CSV handoff test writes a synthetic fixture under `phone/build/test-output/watch-event-handoff.csv`. After running the Gradle `test` task, verify the actual phone export format with:

```powershell
& $pythonExe .\backend\analyze_events.py .\phone\build\test-output\watch-event-handoff.csv
```

This checks schema and CSV escaping across the phone and Python code. Its alert and response are invented test data, not study findings.

After collecting real sessions, create a descriptive summary without changing the input CSV:

```powershell
& $pythonExe .\backend\analyze_events.py .\backend\watch-events.csv --output-dir .\backend\analysis-output
```

The command writes `summary.json` and `sessions.csv`. It reports physiological transitions, prompts requested, cooldown-suppressed transitions, response coverage, exported samples with no RMSSD, gaps over 10 seconds between exported timestamps, and the proportion of answered physiological alerts followed by **Normal** as a subjective false-positive proxy. A gap is an indicator of sparse recorded telemetry, not an exact count of dropped samples; the script cannot observe a batch that never entered the event log. `prompt_requested` records the watch's decision to start a prompt; it does not prove the user saw it. Older CSVs without this field remain readable, but their prompt status is unknown and response coverage is left blank rather than guessed. An existing older event log keeps its original columns to preserve data; choose a new `--event-log` path to retain `prompt_requested` in future backend rows. Manual/timeout SOS simulations and unanswered alerts are excluded from the proxy denominator. This does not estimate clinical accuracy, sensitivity, or specificity. Keep participant identities out of the CSV; use generated session UUIDs and document any experimental scenario labels separately.

For an exploratory replay and one SVG plot per session, run:

```powershell
& $pythonExe .\backend\replay_policy.py .\backend\watch-events.csv --output-dir .\backend\analysis-output
```

`policy_replay.csv` records accepted windows, candidate levels, and approximate replay states. `trend_<session UUID>.svg` plots exported RMSSD and heart rate with dashed lines for actual watch transitions; gaps remain visible, and sessions without plottable telemetry show an explicit empty state. The command requires only Python's standard library and does not alter the source CSV. The replay selects at most one exported telemetry snapshot per 10 seconds and applies the watch's current default thresholds, persistence, and signal-quality rule. A test checks these threshold defaults against the Kotlin source so future policy changes cannot silently diverge. **It cannot reconstruct the watch's exact evaluation schedule, notification cooldown, manual SOS, or missed telemetry. Do not treat replay/watch differences as false positives or policy validation.** Compare results only within the same session; keep raw exports and policy version with your study records.
