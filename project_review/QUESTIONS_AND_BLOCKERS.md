# Questions and Blockers

**Updated:** 2026-11-06  
This file distinguishes information needed from the owner/supervisor from technical work that can continue independently.

## Answers needed for academic completion

1. **Research claim:** The working claim is technical feasibility of watch-local biofeedback and descriptive event logging. Any claim of alert effectiveness or clinical accuracy needs stronger evidence and explicit approval.
2. **Participants and approvals:** May human-participant data be collected? If so, what consent, school/guardian approval, retention period, anonymization, and safety rules apply?
3. **Baseline method decided:** The owner selected a fixed baseline from 30 accepted resting observations after a 60-second settling period. The first baseline was inflated by startup RMSSD and triggered Level 2 with a Normal response. A corrected schema-2 baseline was saved at about 21:37 on 2026-11-06; RMSSD was 84.8 ms and the first post-calibration sample 85.0 ms. Confirm repeatability, longer-term stability, and temperature coverage before participant testing.
4. **Target devices:** Confirm the intended Galaxy Watch model/OS and phone model/Android version for the final test matrix.

The owner explicitly authorized Python installation and chose to continue the code and final workup without waiting for official Vorlagen. The current Kotlin/watch/Python scope is the working basis; the April C#/fall-detection plan is not treated as a required implementation target unless new instructions say otherwise.

## Current technical blockers and evidence

- **Connected devices, live checks pending:** On 2026-11-06 ADB connected the Galaxy Watch SM-L300 (API 36) and phone SM-A546B (API 34); four watch parser/calculation instrumentation tests passed. Samsung sensor behavior, SDK timestamp basis and screen-off batch ordering, watch round-screen UI, haptics, notifications, manual SOS with heart-rate permission denied, restored Level 3 countdown after service restart, delayed Data Layer history sync, and persisted backend retry remain unverified end to end. Basic event transport across watch, phone, and Python is verified. Confirm Health Sensor Service developer mode on the watch before sensor tests. Samsung says an unregistered Sensor SDK app needs that mode for testing; distribution would require a partner request. https://developer.samsung.com/health/sensor/process.html
- **Watch app redeployed:** The successful Gradle instrumentation run unexpectedly left `com.example.rmssdwatch` uninstalled on the watch, and its private app-data directory was absent afterward. The phone app still has two completed readings in `phone_measurements.xml`, but they may not represent all watch history. The current watch debug APK is `E:\Seminar project\app\build\outputs\apk\debug\app-debug.apk`. The owner authorized redeployment, and the current watch and phone debug APKs were installed with `adb install -r`. No data was cleared; the two phone measurements remain. Avoid rerunning `connectedDebugAndroidTest` on a watch with retained data. Google documents Gradle instrumentation uninstall behavior in its [Android Gradle Plugin issue tracker](https://issuetracker.google.com/issues/295039976).
- **Owner decision and device result:** The owner reversed the earlier stop request and authorized redeployment and non-destructive end-to-end testing. The watch app was reinstalled. One manual SOS cycle produced four UUID-bearing events, durably saved on the phone. The backend address was saved in the previously empty local phone setting via debug access. Nine initial events reached the Python backend with matching UUIDs, and the watch outbox emptied after ACKs. A later worn-watch recording delivered heart rate, RMSSD, wrist temperature, and up to 22 valid IBIs. One corrected fixed-baseline calibration completed; repeatability and long-session reliability remain open.
- **Python verification completed:** Python 3.13.17 was installed for the current Windows user after explicit approval. All 29 backend unit tests passed. Both backend CLIs ran against a synthetic event CSV in a temporary folder and produced summary, replay CSV, and SVG output. This removes the local Python blocker but does not substitute for real study data.
- **No study dataset:** The workspace has one sample measurement export, no approved protocol, no scenario-labeled sessions, and no real-session backend event CSV. Statistical results cannot be produced honestly.
- **Official rubric missing by choice for now:** The owner asked to bypass the template request and proceed using the current project logic. Exact school formatting and grading coverage remain CANNOT VERIFY, but do not block code and general final writeup.
- **Presentation authoring runtime missing:** The available Presentations workflow requires `@oai/artifact-tool` and `load_workspace_dependencies`; neither is exposed in this session. An eight-slide source-checked outline was written instead, and no new PPTX was claimed. The older progress deck was preserved.
- **No repository history:** The root has no Git repository. Existing data and files must be preserved; if version control is added later, exclude health exports, local properties, build outputs, and signing material.

## Known limitations to record in the method/results

- Watch alerts are local engineering demonstrations. Level 3 records a simulated fallback only; no emergency contact is made.
- Wrist skin temperature is not core body temperature. Demonstration thresholds are not clinical standards.
- A Normal self-assessment is a subjective response, not independent ground truth. Unanswered prompts are missing responses, not negative cases.
- Telemetry can be skipped after the bounded watch outbox fills offline, even while warning/feedback events retain priority. The analysis now counts empty RMSSD values in exported samples and gaps over ten seconds between exported timestamps; neither field gives an exact count of samples that never entered the outbox.
- A fully saturated outbox containing only critical events cannot accept another feedback or fallback event. The Level 3 timeout keeps a retryable local state while the simulation remains open; dismissing before queue capacity returns can still lose that pending fallback event. This needs a capacity policy decision and device stress test before claiming loss-free delivery.
- The new 30-second watch retry timer is in process memory. If Android kills the watch process while the phone stays reachable, an outstanding event waits for a later app start, a new event, or a capability-change callback. Test that recovery path before claiming unattended delivery.
- The Python replay samples exported telemetry independently of the watch's real evaluation instants. It is exploratory and cannot validate exact watch decisions.
- The optional phone-to-PC connection uses cleartext HTTP restricted by the app to a numeric private IPv4 address. Use a trusted private network and document data handling.
- The phone stores up to 5,000 events in SharedPreferences JSON. Check volume and export regularly during a study; do not erase local history to “fix” capacity.

## Work that can continue without these answers

- Run existing Gradle checks and inspect source without changing saved data.
- Prepare a device test matrix and safe software-only fixtures.
- Rerun the now available Python test suite after backend changes.
- Improve code reliability and tests without inventing study results or changing the research claim.

## Device verification matrix to execute when the devices are available

These are **planned checks, not passed tests**. Record the actual watch/phone model, OS versions, app build, date, exact steps, result, and a screenshot or redacted log for each row. Preserve app storage throughout.

| Check | Safe procedure | Expected evidence |
|---|---|
| Watch permission denial | Deny heart-rate permission, open the app, start manual SOS; dismiss it. Then try recording. | Manual 30-second simulation opens without sensor data; recording reports the missing permission; no call/message leaves the watch. |
| Foreground countdown restoration | Start manual SOS, leave the app, return before expiry and again after expiry. Repeat with normal screen sleep. | Countdown resumes from its saved deadline; one simulated fallback event is retained; the short foreground service ends after completion. |
| Sensor recording lifecycle | Grant permissions, calibrate and record while the screen sleeps; stop explicitly. | Live HR/IBI/RMSSD resume in the activity, no tracker listener remains after stop, and a completed reading appears in the local Trend screen. |
| Missing/invalid IBI | Under ordinary use, inspect naturally occurring poor-contact or missing readings; never induce distress. | No warning escalation or recovery is counted from insufficient signal; RMSSD becomes unavailable after 15 seconds without a fresh valid IBI. |
| Local alert UI | Use a safe software-controlled fixture or manual SOS for Level 3; observe Levels 1–2 only if the normal prototype data permits them. | Round-screen text/buttons remain visible; vibration strength and prompt response/timeout are logged at the intended level. |
| Completed-reading history sync | Save a reading while phone disconnected, reconnect, and inspect phone history/CSV. | The delayed Data Layer snapshot merges by timestamp without duplicate rows; watch local history remains intact. |
| Event ACK and retry | With paired devices, generate a manual SOS event offline, reconnect, then export phone events. | Phone saves the event before ACK; watch outbox removes it after ACK; repeated delivery yields one phone UUID row. |
| Lost ACK while still connected | In a controlled debug build, suppress one phone ACK after committing its event, keep both devices connected, and observe the next watch send without starting another session. | The watch retries after roughly 30 seconds and phone UUID deduplication preserves one row; the ACK then clears the watch outbox. Restore the normal build afterward without clearing app data. |
| Backend retry | Configure an approved private PC address, stop the backend briefly, generate an event, restart it, and inspect exports. | The phone retains and retries the UUID; backend records it once, including response linkage. |
