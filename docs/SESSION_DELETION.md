# Deleting a session

**Progreso > Sesiones >** a session **> Borrar sesión** (red, at the end of the detail) removes one recorded session. The confirmation names it (week, day, date, sets and cardio) and says what changes: the status its plan day will show without it, what happens to its comments, and that a copy of all the data is saved first. If that copy fails, nothing is deleted until the person decides ([automatic copies](FULL_BACKUP.md#automatic-copies)). Afterwards the list shows "Sesión borrada: …".

Any finished session can be deleted: complete, partial, cardio only, the demo, or of a program that no longer exists. A session **in progress** cannot; its detail says to finish it first, and the repository refuses it too.

## What it removes

The session is stored in `history-v1.json` once archived, and in `workout.json` until it is closed or another day is loaded. Both copies are removed, so a finished session deleted before it was archived cannot be archived later. In that case the app is left with no loaded session, and the "Entrenamiento terminado" notification is dismissed. The floating panel and the watch follow the stored session, and commands from a stale surface name the old session ID, so they do nothing.

Hoy, Adherencia, exposures, charts, stagnation, phase comparison, CSV, exchange export and the next-week brief are computed from the recorded sessions each time they open. None keeps a copy, so all of them are right without a restart. An exchange review that was already open with the session is closed, so an old export cannot be shared by mistake.

## What it keeps

| Data | After deleting |
| --- | --- |
| Plan and program | Unchanged. The day can be trained again. |
| Attempts of a [repeated week](REPEAT_WEEK.md) | Only the attempt the session belongs to changes, and the confirmation says which one. The number of attempts stays, even without its only session; an attempt left empty can be cancelled. |
| "No realizado" mark | Unchanged, so a marked day shows it again. Otherwise the day shows the status its other sessions give it, or **Sin registro**. |
| Comments written in the session | Stay in force for the agent, as when a week is replaced (contract §7), with `sessionId = null`. They keep their program, week, day and exercise. |
| Values suggested from earlier sessions | Taken from the remaining sessions the next time a day is loaded. A day already loaded, and past sessions, keep the reference they were recorded with. |
| Proposal decisions, expectations and manual results | Unchanged. An expectation is evaluated again without the session: it can go back to pending or inconclusive. |
| Exercise catalog | Unchanged, including exercises first seen in that session. |
| A context open for review in **Intercambio JSON** | Closed if it carries the session, or a [summary](JSON_EXCHANGE.md#summarised-history), which does not say which sessions it was made from. |
| Archived exchange packages, exported files | Unchanged: they are records of what was shared. Importing them never creates sessions. |
| Week generation with questions waiting | Continues with the context already sent. Cancel it and generate again to leave the session out. |
| Backups | Unchanged. The automatic copy made before the deletion has the session, and stays however many deletions follow ([automatic copies](FULL_BACKUP.md#automatic-copies)). Restoring it brings the session back, and replaces what was recorded since. Signed deliveries carry only proposals and plans, so sync cannot. |

## Failures

`WorkoutRepository.deleteSession` uses the same path as deleting a week or a program: if clearing `workout.json` fails, the history is written back. `SessionDeletion` unlinks the comments first and links them again if the session could not be deleted. After a storage error everything is as it was, and the message says so.

Verified by `SessionDeletionTest` (unit, including a failure of each store) and by the two deletion cases of `HistoryDeviceTest` (API 36 emulator).
