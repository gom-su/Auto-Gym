# Body weight and composition (ANA-03)

Open **Progreso > Cuerpo**. It shows the trends, and below them the visits, newest first.

## Recording a visit

**Nueva medición** opens one form for everything read in one go:

| Field | Stored as | Accepted when typed |
|---|---|---|
| Fecha | the day (a calendar; today by default, never a future day) | |
| Peso | `BODY_MASS`, `KG` | 20–300 kg |
| Grasa | `BODY_FAT`, `PERCENT` | 2–75 % |
| Músculo | `MUSCLE_MASS`, `PERCENT` | 5–95 %, and at most 100 % together with fat |
| Grasa visceral | `VISCERAL_FAT`, `RATING` | 1–59 |

- **Typing.** The first field opens selected with the number keyboard up. "Siguiente" selects the next one, and "Listo" on the last one saves. Comma and point both work. The save button stays above the keyboard; on a short window, such as a phone on its side, it ends the form instead so it never covers the field being typed. Any field can be left empty, but not all four.
- **Previous values.** Each field starts with its latest value on or before the chosen date, in grey, with its date. It counts only once it has been typed over or accepted with "Siguiente". If any is left unreviewed, saving asks whether it is still the same, and can leave it out. After typing, the line under the name keeps the previous value and the change in view.
- **Implausible values** are refused with a message that offers the likely number: "812 kg no parece real. ¿Querías decir 81,2?". The ranges are checked on what is typed, never on stored data, so older files always open.
- **Visceral fat** is the rating a home scale shows. It has no physical unit and is not an area, a mass or a percentage; `RATING` says so in the stored data.
- **Método y notas** is folded. The method is the one of the latest visit (bioimpedance the first time). Fasting and a note are optional and never filled in.

A visit is saved in one write: completely or not at all. Its measurements share the date, method, fasting and note. Only the day is asked for, so it is stored at 12:00 local time (or now, if earlier), which keeps the same day when exported in UTC.

Saving on a day that already has values with the same method corrects those instead of duplicating them; the form says so first, and an empty field deletes nothing.

## Calculated masses

The app works out, and always labels as calculated:
- fat mass = weight × fat %;
- muscle mass = weight × muscle %;
- fat-free mass = weight − fat mass.

They use values of one visit only, are missing when an input is missing, and are never stored or exported. The form shows them while typing, and leaves out values still carried over from another day.

## History

Measurements are grouped by day into visits. If a day has the same value twice, it is split by method, and then by repetition, so a visit never holds two values for one thing. Each visit can be corrected in the same form (an emptied field is deleted, with a warning beside it) or deleted after a confirmation. A correction keeps the time, method, fasting, note and device of each measurement unless the user changes them.

Measures from older versions (waist, lean mass, muscle mass in kg, other named measures, lb or inches) can no longer be added, but stay visible in their visit and can be corrected and deleted there. Nothing is converted: a visit with only a weight in lb gets its masses in lb.

## Trends without false comparisons

There is one line per **quantity + unit + method**, except weight, which means the same whatever weighed it: it has one line per unit, without a method. If a day has several weights, the line takes the latest reading, or the last one stored if their times are equal; all of them stay in the history. Each line has its latest value, the change since its first one and a small chart that opens on tap. The time axis is proportional to real dates. Calculated masses have their own group and follow the method of their percentage. When any other quantity has more than one method, each line names its own and a note says that they are not comparable. The note also says when the weight line joins several methods. An older measure taken only once appears only in its visit. Each full chart's accessibility description lists its dated values.

## Storage and compatibility

Measurements live in an independent `measurements-v1.json`, one entry per value. Corrupt files are reported and never reset.

`VISCERAL_FAT` and `RATING` were added without changing the schema version, because everything else reads the same:
- files, full backups and exchange packages from older versions load unchanged;
- a new full backup **without** visceral fat still restores in an older app;
- a new full backup **with** visceral fat is refused by an older app ("esta versión de la aplicación no puede leer las mediciones corporales. No se reemplazó nada"): nothing is lost there, but it must be updated first. Installing an older app over the new data has the same effect: it reports the measurements as unreadable and keeps the file.
- an exchange context with visceral fat is accepted by older apps, which treat metric and unit as text.

## Interchange

Local context includes the recorded measurements since the first week that goes complete, and the earlier ones [as monthly averages](JSON_EXCHANGE.md#summarised-history) per metric, unit and method. With up to eight trained weeks, that is all of them. Each keeps its date, metric, value, unit, method and optional conditions, device and notes. Muscle mass (`MUSCLE_MASS`) is separate from lean mass (`LEAN_MASS`), and visceral fat is `VISCERAL_FAT` in `RATING`. The calculated masses are not in the context; the prompt gives their formulas, so the agent treats them as calculations. Both weekly and next-12-week-plan generation receive these measurements. The prompts compare matching metrics, units and methods (weight across methods too) and do not invent missing data.

Interchange v1 now accepts optional `method`, `label`, `fasted`, `timeOfDay`, `device` and `notes` fields; old contexts without them still decode with null values. Manual copying/exporting retains the explicit measurements checkbox, off by default. In-app generation includes measurements and explains this on its screen.

## Verification (single form, 2026-12-22, API 36 emulator)

Run on the branch merged with `main` at `076b605`:

- Unit tests: 402 app and 7 Wear tests run, 0 failures, 1 skipped (the opt-in private test). `BodyVisitTest` (18 cases) covers parsing, ranges, prefill, review, calculated masses, grouping by visit, corrections and trends, with weight on one line across methods and one point per day. `BodyMeasurementTest`, `BackupTest` and `MeasurementContextTest` cover an older file, a backup with and without visceral fat, an unknown metric, and the export and prompt.
- MCP: 24 tests pass, including visceral fat returned as exported.
- `assembleDebug` passes. `lintDebug`: 0 errors, 90 warnings, none in `body/`.
- On a clean install, `BodyMeasurementDeviceTest` (2 cases), `HomeDeviceTest` and `HomeWeekDeviceTest` pass, none skipped. The first case fills a visit with the keyboard alone, checks that Save is above the keyboard, reads the visit from disk and finds one weight line across two methods and the note about separate lines for the rest. The second one answers the question about unreviewed values, corrects the visit and deletes it.
- Reviewed by eye with synthetic data: light theme; dark theme with font scale 1.3; trends with mixed methods; a 360 × 640 dp window; landscape; rotation with a draft; the date picker, the implausible-value message, a correction with older measures and the delete confirmation. At font scale 1.3 the calculated masses start under the save button while the keyboard is open, and are reached by scrolling.
- `ExchangeDeviceTest.documentExportReimportIntoCleanStoreAndPreserveSession` fails with and without this change, after its export and import succeed: the test looks for the JSON field without scrolling back up to it. It is fixed separately.

Not checked: a physical device, TalkBack, and restoring a new backup in an actual older build (the refusal is tested with an unknown metric).

## Verification of the first version (2026-11-06, API 36 emulator)

- Unit tests: 89 run, 0 failures, 1 skipped (the opt-in private test). `BodyMeasurementTest` adds 3 cases:
  - separate series for different methods and units, with mixed flags and no conversion;
  - validation of incoherent measurements;
  - repository idempotency, deletion, durability and corrupt-file handling.
- `assembleDebug` passes. `lintDebug`: 0 errors, 65 warnings.
- `BodyMeasurementDeviceTest`: with a synthetic DEXA body-fat reading present, a bioimpedance reading entered through the real form is saved with metric, value, unit and method, read from disk. The screen shows the mixed-method warning and separate "Bioimpedancia" and "DEXA" series.
- Device-test helper: drags now start clear of text fields, because a slow drag on a field is a long press that opens the selection toolbar. Tests that start from the main screen wait for it before the first tap.
- Combined run of 9 device cases: 8 passed, including `WorkoutDeviceTest`. `ProgramDeviceTest` hit its intermittent assertion failure, seen in earlier runs before this change.

Physical-device testing was not performed.
