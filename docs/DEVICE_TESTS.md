# Device (instrumented) tests

Run them on the API 36 emulator (`Workout_API_36`) with the project JDK and SDK, for example:

```bash
./gradlew.bat connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.example.workoutpoc.ProgramDeviceTest"
```

## Shared UI helpers (`UiScroll.kt`)

Compose screens are long lazy lists, so tests must not assume a target is on screen.

- **`scrollToText(text, contains)`** searches down to the end, then back up.
  - Drags are slow, so the list doesn't keep moving after a match, and each drag starts clear of text fields: a slow drag that starts on a field is a long press, which opens the selection toolbar.
  - The keyboard is dismissed if a drag opens it.
  - A match is re-found once the list has settled, and the search stops at the end of the content.
- **`clickText(text)`** taps the node's *position*, retrying quickly. A focused text field (blinking cursor) keeps refreshing the accessibility tree, so node references go stale between finding and clicking.
  - When no text matches, it taps a control whose content description is `text`: the top bar's Up arrow is icon-only and is described by its destination, such as "Volver a Agente" ([design system](DESIGN_SYSTEM.md)).
- **`freshTree()`** clears UiAutomation's node cache (API 34+) before `clickText` and each `scrollToText` check. Otherwise a Compose list item whose state changes after it scrolled in (a button re-enabled when loading ends) could stay cached without its label, and drags at the end of the list send no event that refreshes it.
- **`setFieldText(value, index)`** re-finds the text field on every attempt, confirms the value applied, and dismisses the keyboard if it opened. Setting text on a held field reference can hit a stale node.
- **The system document picker** must not be driven with these drags: it treats slow drags as long presses and enters selection mode. Tests tap picker items directly with the shared `pickerClick`, scrolling only with the picker's own list and confirming with **Select** if the picker entered selection mode.
- **Status messages** are pinned under the top bar (not in the list), so they are on screen whatever the scroll position.

## Lock screen (`LockScreenDeviceTest`)

It sets the PIN `1234` on the device, locks it, taps the real buttons and checks the stored state while the phone stays locked ([behavior](LOCK_SCREEN.md)). The PIN is removed afterwards even when a test fails; if the run is killed, remove it with `adb shell locksettings clear --old 1234`. Run it only on an emulator without a screen lock of its own.

## Rest alert (`RestAlertDeviceTest`)

It changes the ringer, Do Not Disturb and vibration settings and reads what the system did with each vibration ([behavior](REST_ALERT.md)). They are restored afterwards; if the run is killed, use `adb shell cmd audio set-ringer-mode NORMAL`, `cmd notification set_dnd off` and `settings delete system vibrate_on`. Run it only on an emulator.

## Week review (`ProposalDeviceTest`, `ReviewFeedbackDeviceTest`, `WeekApprovalSurfaceDeviceTest`, `RegenerateSavedWeekDeviceTest`)

They cover the [review screen](PROPOSAL_REVIEW.md#the-review-screen): importing and approving a proposal, asking for another version without leaving it (with a stand-in for the agent, so no key or network is needed), and comments beside their day, exercise and set.

`RegenerateSavedWeekDeviceTest` generates the last week of a block again from Hoy, corrects it with feedback, cancels, and replaces the saved week. It uses the real stores with a made-up API key and removes everything afterwards, so it is skipped on a device with a key or an active plan of its own.

## Status (2026-12-23)

Every class was run on its own clean install (API 36 emulator) with `main` at `076b605`; the classes changed since then, by `main` or by these fixes, were run again with `main` at `2a205e0`. All cases pass, except three that are opt-in and skip themselves: `ExchangeFreshInstallTest` and the two watch cases of `SessionSurfaceDeviceTest`. No failure was an app bug. The tests were corrected:

- **RIR.** Since 2026-11-12 a completed work set needs a RIR, and the app does not record one without it. `PlannedSessionDeviceTest`, `DeviationDeviceTest`, `CatalogDeviceTest`, `PerformanceChartDeviceTest` and `StagnationDeviceTest` still completed sets without it, and `HomeDeviceTest` prepared an empty session without noticing. A test that records a work set must send `SelectRir` first, or choose it on screen.
- **List position.** Closing a review returns to where the list was. `ExchangeDeviceTest` expected the field at the top to be on screen, which was only true with a short archive: it failed after `ProposalDeviceTest`, which leaves a package saved.
- **Slow first start.** `openDemo()` pressed Back when the app had not drawn within 1.5 s, which closed it on the first start after installing (2.6 s in the failing run). It now waits for the first screen. This affected `WorkoutDeviceTest` and `NotificationLatencyTest`, not on every run.
- **Bubble.** One `SessionSurfaceDeviceTest` case took the panel's card for the bubble, because both name the next exercise. It now waits for the bubble itself.
- **Text that changes in place.** `RegenerateSavedWeekDeviceTest` sometimes timed out waiting for a banner that was already on screen: `wait(Until…)` kept reading the old text from UiAutomation's node cache. Wait for a status, a replaced banner or a live value with `awaitFresh` (`UiScroll.kt`), which clears that cache on each try.

`HomeDeviceTest`, `HomeWeekDeviceTest` and one `PlannedSessionDeviceTest` case skip themselves when a plan is active. Run them on a clean install: with seeded data the run ends in OK without having checked them.

## Status (2026-11-07)

- **After the design-system update ([DESIGN_SYSTEM.md](DESIGN_SYSTEM.md)):** a full run on a warm emulator passed 20 of 21, including the picker classes and `WorkoutDeviceTest`. The one failure, `ExchangeDeviceTest.contextPrivacyClipboardAndLocalGeneration`, read the clipboard before the asynchronous copy finished; it now waits for the new copy and passed 4 runs of 4 alone. `AdherenceDeviceTest` needed the `freshTree()` cache refresh described above.

Regular suite: 21 cases in 19 classes. It excludes `NotificationLatencyTest` and `ExchangeFreshInstallTest`, which are run on their own ([latency](NOTIFICATION_LATENCY.md), [exchange](JSON_EXCHANGE.md)).

- **Latest full run on a warm emulator:** 16 of 21 passed, including every test added on 2026-11-06/07 (`HistoryDeviceTest` ×2, `MigrationConversionDeviceTest`, the edit-trail checks). The failures were in the system file picker (`ProgramDeviceTest`, `ExchangeDeviceTest`, `MigrationDeviceTest` ×2) and the overlay bubble drag in `WorkoutDeviceTest`.
- **Picker fix:** on a freshly booted emulator the picker can treat a tap on a file as a selection, leaving a **Select** button instead of opening it. The shared `pickerClick` in `UiScroll.kt` now presses that button, and `ProgramDeviceTest` indexes its copied file like the other picker tests. Afterwards the picker classes passed 4 of 5; the remaining case is the long `MigrationDeviceTest` file review, which fails intermittently at the warning checkbox and passes alone.
- **`WorkoutDeviceTest`:** its overlay and notification controls redraw on every state change. `control()` now retries stale nodes, and the bubble is tapped only after its window has settled at the dragged position (earlier, the tap could land on the old position). On a loaded emulator it still fails intermittently at a different step each time (a notification tap not applied, the rest countdown not yet in the shade). With leftover Clock/Settings tasks closed it passed one of the last two runs.
- **Run on a warm emulator.** Right after a reboot the app may not come to the front at the first launch; taps then land on the home screen, open other apps (Clock, Settings) and cascade into most of the run failing. A long session (hours) can also crash the emulator's system process (`INSTRUMENTATION_ABORTED: System has crashed`). Neither is an app failure: reboot, wait a few minutes, run one short test, then run the suite.
- **Physical-device testing** was not performed. The user waived it for ENT-01 on 2026-11-07, as for ENT-02; all requirements are closed with emulator-only evidence.
