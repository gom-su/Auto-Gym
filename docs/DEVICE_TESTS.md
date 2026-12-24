# Device (instrumented) tests

The tests in `app/src/androidTest` use the real screens, notifications, floating panel, lock screen and file picker of an emulator. Each class needs a clean install: what one class leaves behind can break another, and some skip themselves when a plan is active.

## On GitHub

[`device-tests.yml`](../.github/workflows/device-tests.yml) runs every class on six emulators at once, in 8 to 12 minutes, without using this computer. It starts:

- on each pull request and each push to `main`, unless only documentation or `mcp/` changed;
- by hand, on any branch and with some classes only: **Actions > Device tests > Run workflow**, or

```bash
gh workflow run device-tests.yml --ref my-branch -f classes=HomeDeviceTest,HomeWeekDeviceTest
```

A newer push cancels the older run of its branch. It is separate from the Firebase delivery: a red run does not stop the APK from reaching the testers.

**Reading a run.** The summary has one row per class. The run is green only if every class ran and none failed:

- `skipped` means that no test of the class ran, so it counts as not green.
- `not run` means that its emulator stopped before reaching it.
- Single tests that skipped themselves are listed with their reason. Two always do, in `SessionSurfaceDeviceTest`, because they need a watch.

For each failed class, the `failures-<shard>` artifact (7 days) has the output, logcat and, in `device-test-failures/`, the screen and its node tree at the moment of the failure, before `@After` closes the app. Artifacts are public: tests must use made-up data only.

**How it works.**

- [`scripts/device_tests.py`](../scripts/device_tests.py) finds the classes in the sources, so a new one needs no registration. It splits them by the seconds in `scripts/device_test_seconds.json`; a class missing there still runs. When the shards drift apart, copy the JSON at the end of the **Results** log to that file.
- Each class starts by removing the app and emptying Downloads. No test is retried: one that fails sometimes shows as failed. Only the download of the emulator is.
- The instrumentation runner is `ColdStartRunner`. It only acts for `DamagedFileDeviceTest`, whose files must be there before the application starts.
- `ExchangeFreshInstallTest` runs too, right after `ExchangeDeviceTest`, with the file that class exports and in an app with its own ID.
- The emulator is the API 36 one with Google APIs, as here, with animations off. It runs in English and in UTC.
- It has no access to secrets, and a pull request from a fork gets a read-only token.
- The watch tests in `wear/src/androidTest` are not part of it: they need a Wear OS emulator.

**Limits** ([runners](https://docs.github.com/en/actions/reference/runners/github-hosted-runners), [limits](https://docs.github.com/en/actions/reference/limits), checked on 2026-12-23). Standard runners are free and unlimited for public repositories, with 4 cores and 16 GB, and Linux ones support hardware acceleration for the emulator. The free plan runs 20 jobs at a time for the whole account, and the Firebase delivery shares them. That is why there are six shards and not more: three full runs fit beside a delivery.

### What was measured

| Tried in real runs on 2026-12-23 | Result | Kept |
|---|---|---|
| Classes one after another | 27 minutes of tests on one emulator, plus installing and starting it | |
| Gradle dependency cache (570 MB) | Build of both APKs: 234 s without it, 128 s with it | Yes |
| Gradle build cache (`--build-cache`, 60 MB more) | Same build: 185 s with both caches empty, 51 s when only tests had changed. A change in the app still compiles it | Yes |
| More shards | Longest shard by the measured seconds: 273 s with six, 205 s with eight | Six, for the job limit |
| Emulator snapshot and SDK in the Actions cache | Ready in 49 to 100 s instead of 71 to 124 s, but takes 4.9 GB of the 10 GB of cache | No |
| Two emulators on one runner | One job of nine passed. The processor is at its limit just after starting, and Android closes the app because it takes too long to open ("failed to complete startup", shown as "Process crashed") | No |
| Google ATD image, API 36 | Has no lock screen or usable notification shade: `LockScreenDeviceTest`, `SessionSurfaceDeviceTest`, `WorkoutDeviceTest` and `BodyMeasurementDeviceTest` fail | No |
| AOSP image (`default`), API 36 | Installs about 20 s faster; one keyboard case fails, and it is not the image used here | No |

### Other ways to depend less on the emulator here

- **More emulators here.** Each takes about 3.9 GB of memory (4.5 GB reserved without a window, 5.4 GB with one) and each Gradle daemon about 1.9 GB, of 31 GB; 3.5 GB were free with one emulator and two daemons running. A second one fits only if other programs are closed. `-no-window` saves about 0.9 GB. The emulator accepts several instances of one AVD with `-read-only`, but when two were started at the same moment on GitHub only one appeared, in three of three tries; two separate AVDs both started.
- **ATD images** save memory, but these tests need what they leave out.
- **[Gradle managed devices](https://developer.android.com/studio/test/gradle-managed-devices)** start the same emulators, with the same memory. Their shards do not give each class a clean install.
- **Tests on the JVM** (Robolectric with Compose) need no emulator. About 20 of the 32 classes only look at the app's own screens, but they are written with UI Automator and would have to be rewritten. Worth it for new tests of a single screen, not to convert these.
- **Firebase Test Lab** gives [10 runs a day on virtual devices and 5 on physical ones](https://firebase.google.com/docs/test-lab/usage-quotas-pricing) in the free plan the project uses. It adds nothing for the emulator, but it is a way to try a physical phone, which has not been done.

## On an emulator here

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

**On GitHub**, the first complete runs failed in four classes. No failure was an app bug; the tests assumed something about the state or the speed of the device, and were corrected:

- **Notification permission.** On a clean install, training a day opens the permission dialog, and Back closed only that dialog. `HomeWeekDeviceTest` now grants the permission first.
- **A tap before the screen settled.** A change is stored before Hoy draws it, and its message moves what is under it. `HomeWeekDeviceTest` tapped where the control had been. It now waits for each message.
- **The wrong text field.** `DeviationDeviceTest` typed the note in the session's comment when the set editor had not opened yet. It now takes the field by its label.
- **An item below the fold.** `ExchangeFreshInstallTest` used its own scrolling, which did not reach the item. It uses the shared helpers.
- **No rest after the last set.** `RestAlertDeviceTest` expected an alert after the last set of its plan. The plan has one more set now.

**On the emulator here:**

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
