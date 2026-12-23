# Recording planned days (ENT-04)

Open the **Plan** tab, pick a saved program, a week and a day, then tap **Entrenar este día**. The day is loaded as the next session, the session screen opens and the session starts in the default logging mode (**Ajustes › Registrar con**). **Hoy** offers the same with **Entrenar** for the next day. The screen shows the program, week and day; **Iniciar — Notificación** / **Iniciar — Burbuja flotante** switch modes. The floating panel and the notification show the current exercise, its set number and the prefilled load and repetitions. A set without deviations is recorded with a single **Completar** tap, which is written to the session file before the UI reflects it.

The built-in demo is unchanged and remains the default whenever no planned day is loaded.

## Executable plan

A day is flattened, in prescription order, into `PlannedSet` entries that are snapshotted into the session (`WorkoutState.plan`) together with a `SessionSource` (program, block, week and version, day; IDs plus display names). Later edits to the library cannot change a session in progress.

| Prescription | Prefill / behavior |
| --- | --- |
| `reps` | Prefilled. Missing → 0, so the user must enter at least one repetition. |
| `rir` 0–4 | Prefilled. 5–10 → prefilled as 4+ (the recording scale). Missing → unrecorded (`null`), never a default. |
| `load` KG/LB | Prefilled in its own unit, no conversion. Steps: 2.5 kg, 5 lb. |
| `load` MACHINE_SETTING | Machine position, step 1. |
| `load` BODYWEIGHT | Bodyweight; only added external load (kg) is editable. |
| Missing `load` | Starts at 0 kg, shown as "carga sin indicar". |
| `restSeconds` | Rest timer. 0 → next set immediately. Missing → 90 s timer default, shown as such. |

The prescription is stored separately from what is recorded. Each `SetRecord` keeps its `prescriptionId`, and the screen shows "Real" next to "Prescrito". The last recorded load carries to the next set only when that set prescribes the same exercise, unit and load. A set that prescribes a different load prefills the new prescription.

## Deviations (ENT-05)

Planned sessions support deviations. The demo keeps its fixed proof-of-concept plan and rejects them.

| Action | Effect |
| --- | --- |
| **Omitir serie** (active set) | Records the position as `SKIPPED` and moves to the next set without rest. The prescription stays in the plan. |
| **Añadir serie extra de …** (any started phase) | Inserts an unprescribed set of the last recorded exercise as the next position. It is prefilled from that exercise's last real values, in the unit they were recorded in. After the end, it reopens the session. |
| **Quitar serie extra** (unrecorded extra) | Removes it again; the next prescribed set is prefilled from its prescription. |
| **Posponer …** (first set of an exercise only) | For when the machine is busy. Moves all of that exercise's unrecorded sets, including unrecorded warm-ups, to right after the next exercise, which becomes current and is prefilled from its prescription. Tapping it again on that exercise's first set pushes it back once more. It is offered only while nothing of the exercise has been recorded (not after a recorded warm-up), not during rest or a pause, and not on the last exercise. It is available on the main screen and in the floating panel. Prescriptions are unchanged; only the order of positions not yet performed changes, and records and v1 export follow the order sets were actually done. |
| **Editar serie N** (recorded set) | Changes real load and its unit (kg or lb), reps, RIR, omitted/completed status and notes (≤ 1,000 characters). The edit is bound to the snapshot it was opened from, so a stale save is rejected. Out-of-range values report an error. |

Recorded values never modify the prescription: the session plan keeps each prescribed set unchanged. Extra sets have no prescription ID and are marked `extra`. Edited records carry `editedAtMillis` and a full audit trail: every edit appends the replaced version (status, values, notes and the time it was replaced) to `revisions`, oldest first. A save that changes nothing adds no revision. The trail is capped at 50 versions per set; a further edit is refused rather than dropping old versions. Restore also checks that the trail is ordered, that its last time matches `editedAtMillis` and that each version's values are in range. **Historial de sesiones** shows the previous versions under each edited set. Interchange v1 does not export the trail (its contract is frozen). Restore validates that each record's prescription ID matches its position, that a completed set has at least one repetition, that notes are non-blank and within the limit, and that the demo has no deviations.

### Unit of a recorded load

The plan's unit belongs to the prescribed load. A record corrected to another unit stores it in `recordedUnit`, and everything that reads a recorded load takes its unit from `SetRecord.realUnit`: session, summary, history, watch, charts, comparisons, stagnation, evaluation, [CSV](SESSION_HISTORY_CSV.md) and the context for the agent.

- Changing the unit keeps the number, and both editors say so. Nothing is converted, so 140 kg becomes 140 lb until the number is changed too.
- The accepted maximum is the one of the recorded unit: 500 kg or 1000 lb, or the prescribed load if it is higher.
- **Deshacer última serie** puts the set back in its planned unit, with the load it had before its unit was corrected.
- The unit is remembered for the exercise ([preferred unit](EXERCISE_CATALOG.md#behavior)).

In v1 results:
- Omitted sets export as `OMITTED`, with no reps, RIR, load or completion time.
- Extra sets have a null `prescriptionId` and a note saying so.
- Notes and the edit marker go in the set notes.
- A session is `COMPLETED` only when every position was completed and the session wasn't ended early.

## Real sessions: warm-ups, pauses and cardio (ENT-06)

These features apply to planned sessions only; the demo rejects them.

- **Añadir aproximación de …** inserts a warm-up set before the next set to perform. During rest, it goes before the next set.
  - The warm-up is unprescribed and is prefilled from that set's prescription for the user to lower.
  - It is marked `warmup`, can be removed while unrecorded, and its load never carries into work sets.
  - It exports with a note, since v1 has no warm-up flag.
- **Pausar / Reanudar sesión:**
  - While paused, nothing advances: overlay and notification taps are inert, the notification shows "Sesión en pausa" without controls, and the rest timer does not run out.
  - On resume, the pause length is measured on the monotonic clock (wall clock after a reboot). The pending rest deadline is shifted by exactly that length, and `pausedMillis` accumulates.
  - Finishing or closing while paused closes the pause first.
  - The screen shows active time with pauses excluded.
- **Cardio** (any started phase, including after the end): modality, optional duration, optional distance with M/KM/MI, and notes.
  - At least one of duration, distance or notes is required.
  - Nothing is estimated or defaulted.
  - Entries are bound to their snapshot (stale adds are rejected) and can be removed.
  - They export as v1 `CardioResult` with the modality in the notes.
- **Partial sessions:** **Terminar entrenamiento** ends early. Status is `PARTIAL` unless every position was completed.

### Planned cardio without the timer

**Registrar cardio sin cronómetro** on **Hoy** records a day's planned cardio that was already done. The planned duration is filled in, so the usual case is one tap on **Guardar**. It is offered for a cardio-only day, and for a day whose sets were trained but whose cardio is missing (in the day's card, and as **Falta el cardio de Día A** under Pendiente, also after the week is over and until the next one has records).

| Day | What is stored |
| --- | --- |
| Cardio only, no session yet | A new archived session that starts at the chosen date (today by default). It has no end and no timeline, because neither was measured. |
| Already has a finished session without its cardio | The planned step is filled in that same session, archived or still open for review. Its sets, start, end and measured times do not change. A shorter entry of the step is replaced and marked as edited. |

- One session per training day keeps adherence, history and the weekly session count as they are with the timer. If the session was closed early only because of its cardio, it stops counting as ended early.
- The entry carries `withoutTimer: true` (false in older files). The 95% rule applies: a shorter duration is saved as partial. Correcting it later in **Progreso › Sesiones** never adds time to the measured timeline. Distance and notes can be added there.
- History shows the date and the duration. Active time and end are empty for a session of this kind. In v1 results the cardio notes say "Registrado sin cronómetro".
- **Deshacer** restores the previous session, or removes the new one, unless it changed since.

An interruption at any point restores from `workout.json` exactly (sets, cardio, pause mark, rest deadline). Restore validates cardio ranges and identities, that a pause exists only during an active set or rest, and that warm-ups are extra sets.

## Session safety and archive

- A session in progress (active set or rest) is never replaced. **Entrenar este día** refuses with a message until it is finished or closed.
- Before a finished session is replaced by another day, or any session with confirmed sets is closed or reset, it is archived to `history-v1.json`. A session closed before completion is archived as ended early. Archiving happens before the live snapshot is replaced. It is idempotent by session ID, so a crash between the two steps can never duplicate or lose a session. Only the user can remove one, with **Borrar sesión** in its detail ([deleting a session](SESSION_DELETION.md)).
- `workout.json` keeps its pre-ENT-04 shape as a subset, so older demo snapshots restore unchanged. Both files are validated against their own plan (indices, ranges, units, RIR) on restore. Corrupt files report errors and are never reset to empty.

History browsing, warmups, cardio and pauses are separate requirements (ENT-06); archiving guarantees that confirmed sets are kept.

## Offline durability (ENT-07)

Recording never touches the network: the app declares no network permission. Every confirmed set is written atomically before the UI shows it, and corrupt files are reported, never reset. The storage decision and why Room is deferred to queryable history (analytics) are in [decision 0005](architecture/decisions/0005-offline-persistence.md).

## Interchange

The v1 JSON contract is unchanged. The legacy `demo` snapshot is now a frozen `DemoStateV1` type that mirrors the original fields exactly, so it can't drift with the recording model. It is exported only for the built-in demo. Archived and current planned sessions are exported as v1 `SessionResult`s:

- `sessionPlanId` is the day ID, and each set carries its `prescriptionId` and `exerciseId`.
- Status is `COMPLETED` only when every planned set was recorded without an early finish; otherwise it is `PARTIAL`.
- Loads are reported in the recorded unit. A load with no prescribed base gets no invented base: the typed load is omitted and the value is stated in the set notes. RIR 4 is noted as "4 o más".

## Verification (2026-11-06, API 36 emulator)

- Unit tests: 49 run, 0 failures, 1 skipped (the opt-in private Obsidian test). `RecordingTest` adds 10 cases:
  - conversion, one-tap recording, and restore from a new DataStore instance;
  - unstated reps and RIR, zero rest and unit steps;
  - repeated-deviation carry-over;
  - never replacing an in-progress session, plus archiving;
  - history idempotency and tamper rejection;
  - legacy snapshot restore;
  - v1 export validity and the frozen demo field set.
- `assembleDebug` passes. `lintDebug`: 0 errors, 65 warnings (previously 67), none new in kind.
- `PlannedSessionDeviceTest` passed in all 5 runs. The flow goes Plan → day → **Entrenar este día** → floating panel → one **Completar** tap with the overlay over the launcher. The test then reads `workout.json` from disk to check that the record and its prescription ID are already persisted.
- Existing device tests on this emulator are flaky, with or without this change:
  - With this change, every existing case passed at least once in combined or isolated runs, except `ExchangeDeviceTest.documentExportReimportIntoCleanStoreAndPreserveSession`.
  - That case fails the same way on unmodified `main`: its picker file does not appear. Unmodified `main` failed 2 of 6 cases in a comparable combined run.
  - Failures seen were picker files not appearing, scroll targets not found, and a button below the fold.
  - The device tests were made independent of each other: the new test resets its session and reuses `ProgramDeviceTest`'s fixture identity, and one `ProgramDeviceTest` assertion now scrolls.

### ENT-05 (2026-11-06, same emulator)

- Unit tests: 56 run, 0 failures, 1 skipped (the opt-in private test). `DeviationTest` adds 7 cases:
  - omission and extra-set insertion and removal;
  - reopening after the end;
  - edits, including stale-edit and range rejection;
  - demo isolation;
  - storage invariants;
  - v1 export of omitted and extra sets.
- `assembleDebug` passes. `lintDebug`: 0 errors, 65 warnings.
- `DeviationDeviceTest` runs through the real Activity: omit, complete, add an extra after the end, record it, then edit a set with a note, and compare the result with `workout.json` read from disk.
  - Two combined runs of `DeviationDeviceTest`, `PlannedSessionDeviceTest`, `ProgramDeviceTest` and `WorkoutDeviceTest` passed all 4 tests both times.
  - A separate exchange/migration run gave the same results as unmodified `main` (two known picker/flaky failures).

### ENT-06 (2026-11-06, same emulator)

- Unit tests: 63 run, 0 failures, 1 skipped (the opt-in private test). `SessionLifecycleTest` adds 7 cases:
  - a paused session surviving a new process across a 10-minute gap, with exact rest/active time on resume and inert stale taps;
  - a pause across a reboot;
  - warm-up insertion and the no-carry rule;
  - cardio validation and stale safety;
  - demo isolation;
  - finishing or closing while paused;
  - v1 export.
- `assembleDebug` passes. `lintDebug`: 0 errors, 65 warnings.
- `SessionLifecycleDeviceTest` passes through the real UI: warm-up, set, cardio dialog, pause, resume, pause.
- `scripts/verify_session_restore.py --serial emulator-5554`: PASS.
  - It force-stops the process for real and confirms it is dead.
  - After 2 s it relaunches; the persisted session is identical and the UI shows "Sesión en pausa".
  - **Reanudar sesión** keeps the set, the cardio and the position, and shifts the rest deadline by exactly the measured pause (22.7 s in that run).
- Combined run of 7 device cases: 6 passed. `DeviationDeviceTest` missed a scroll target in that run and then passed alone twice. The program, workout, planned-session and both migration cases passed.

### ENT-07 (2026-11-06, same emulator)

- Unit tests: 67 run, 0 failures, 1 skipped (the opt-in private test). `OfflinePersistenceTest` adds 4 cases:
  - no network permission and backup disabled;
  - a corrupt `workout.json` reported and left byte-for-byte unchanged by restore and by a later command;
  - a future-version `history-v1.json` reported and left untouched;
  - the on-disk snapshot, read independently, equal to every published set.
- `assembleDebug` passes. `lintDebug`: 0 errors, 65 warnings.
- `scripts/verify_offline_durability.py --serial emulator-5554`: PASS, in airplane mode.
  - It ran 7 rounds over the whole demo session through the real Activity, alternating a force-stop right after the tap with a force-stop after the UI confirmed the set.
  - After every relaunch, all confirmed sets were present (1→7) and no storage error was shown.
  - The immediate kills also kept the tapped set, because the write precedes the UI update.

### Postpone an exercise (2026-11-07, same emulator)

- Unit tests: 130 run, 0 failures, 1 skipped (the opt-in private test). `PostponeTest` adds 6 cases:
  - the first-set move and next-exercise prefill;
  - reordering after recorded sets;
  - availability only on a first set with another exercise after it (not on later sets, during rest or on the last exercise);
  - paused, recorded-warm-up, stale and demo states ignoring the command;
  - an unrecorded warm-up moving with its exercise;
  - completion and v1 export in performed order.
- `assembleDebug` passes. `lintDebug`: 0 errors, 67 warnings (unchanged).
- One combined run of `DeviationDeviceTest` and `PlannedSessionDeviceTest`: 4 of 4 passed. That includes postponing from the main screen and from the floating panel, with `workout.json` checked on disk and the button hidden on the second set.

Physical-device testing was not performed.
