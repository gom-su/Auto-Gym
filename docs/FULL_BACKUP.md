# Full local backup and restore

A full backup transfers local training data between Auto-Gym installations. It is independent of [interchange v1](JSON_EXCHANGE.md), which remains unchanged. Interchange is for exchanging context, plans and results with an agent; it does not preserve every local store.

## Automatic copies

Auto-Gym saves the complete backup by itself, in **Downloads → Auto-Gym**:

- when a workout ends, or when closing its review archives corrections;
- before the person deletes a session, a plan with its program, or a body measurement;
- before an approved week replaces the saved one, which is also how a regenerated week takes effect;
- before a backup is restored, unless something on the device cannot be read ([below](#when-a-local-file-cannot-be-read)).

Nothing is written when the last copy already holds the same data, or when there is no data yet: after a reinstall, an empty copy would be the newest file and the wrong one to restore. The last file is read again for this, so a copy that was deleted or damaged does not count.

**The name** is `2026-12-23 18h05m09 respaldo Auto-Gym k7f3.json`: local date and time, then four characters that belong to the install. By name, the last file is the latest. The date goes first because Android's file picker opens as a grid that shows only the first 13 characters or so. If the clock goes back by up to a day (a flight, the end of summer time), the next copy takes the second after the last one, so the order holds.

**Which ones are kept.** The last five copies always stay, and so do up to three older ones that hold a session, comment, saved week, plan version or measurement that no newer copy has. In a row of deletions the copy from before the first one is such a copy, so it stays however many follow, and there are never more than eight.

**Safety.** A new file is written, read back and compared before it gets its final name, and older copies are removed only after that. If the copy fails, none is removed. A copy needs every store to be readable: while one is damaged no partial copy is written.

**When the copy before an action fails**, the app says so before touching anything, and the person chooses between cancelling and going on without it. If the copy after a workout fails, the backup screen says so until one succeeds.

**Ajustes → Respaldo completo** shows when the last copy of this install was made and its name, read from the folder each time, or that there is none yet.

**After a reinstall** Android no longer lets the app see the files of the earlier install. They stay in the folder, the app never touches them, and the new ones have other names. The screen says that they may be there and that the date in the name tells which is the latest.

**The single file of earlier versions**, `auto-gym-respaldo-automatico.json`, is renamed with the date of its content the first time the new version starts, and from then on it is one more copy. Only the files of the current install can be renamed. One left by an earlier install keeps its name. The screen says that such files come from earlier versions, and choosing one shows its date before anything is restored.

On Android 8 and 9 the folder is `Android/data/com.example.workoutpoc/files/Download/Auto-Gym/`, with the same rules. Android deletes it with the app: a manual export to Downloads survives uninstallation on those versions.

Some smaller changes make no copy of their own: corrections of a past session (each set keeps its earlier versions), removing a line of the workout in progress, "no realizado" marks, answers, goals and rules, replacing a proposal that was never approved, and activating a plan (the earlier one is kept as replaced). The API key and the pairing keys are never in a backup, so a copy could not bring them back.

With 1,000 recorded sets (550 KiB) a copy takes about 0.7 s on the emulator. It runs outside the main thread while the screen shows that it is working, and a second tap does nothing.

## User flow

1. Open **Ajustes > Respaldo completo > Exportar respaldo completo**. The app reads all stores under their repository locks, validates a lossless encode/decode round trip, and opens Android `CreateDocument` with MIME `application/json` and the suggested name `auto-gym-respaldo-YYYY-MM-DD.json`. Canceling the picker leaves local data untouched. The snapshot is taken before the picker opens; later edits are not included.
2. Save the file somewhere safe. It contains personal measurements and training data in plain UTF-8 JSON; it is not encrypted. A provider may itself sync the selected destination. Backup and restore add no network permission and do not upload files themselves; the existing in-app agent alone can make user-requested API calls (decision 0009); `android:allowBackup="false"` stays in force.
3. On the target installation, open **Restaurar respaldo** and pick the JSON through Android `OpenDocument`. The reader accepts at most 64 MiB (67,108,864 bytes), checks strict UTF-8, parses and validates all stores, and reads the current device without writing anything.
4. Review the backup date, app version and the counts **respaldo / este dispositivo**. The warning explains that restore replaces all included stores and preferences rather than merging them. Canceling this review does not write any store.
5. Tap **Restaurar y reemplazar datos**, then **Sí, restaurar y reemplazar** in the confirmation dialog. An active or resting session on the target blocks restoration. If local data changed since the comparison, choose the file again to review the current state. Export is allowed during a workout, and a saved in-progress workout can be resumed on a target with no active session.
6. After success, repository flows publish the restored values and derived screens refresh as they are reopened. Runtime rest/pause marks are rebased onto the target device using wall time, even if the source and target boot counts coincide; expired rests then reconcile through the normal workout reducer. Records, edit history and prescribed data are preserved. Recording permissions are Android settings and must be granted separately on the target.

The ordinary **Importar** flow continues to handle programs, interchange and Obsidian files. Picking one as a backup explains that it belongs in Importar and replaces nothing.

## When a local file cannot be read

One file that cannot be read blocks neither the rest of the app nor its rescue. `StoreFile` wraps every DataStore and says why a read failed (`ReadProblem`); `DataHealth` keeps which parts are affected, and the start of the app checks them all.

| Problem | How it is told apart | What the app offers |
| --- | --- | --- |
| Damaged | The file was read, and it is empty, cut, not JSON or fails its validation | Restore a backup over it, or go on without that part |
| Written by a newer version | JSON of the right shape with a higher `schemaVersion`, or with fields or values this version does not know | Update the app. It is never overwritten |
| Not delivered | Any other I/O error. Nothing is known about the content | Try again. It is never overwritten |

`workout.json` has no `schemaVersion`, so only its unknown fields and values give a newer version away. A change of format that an older app cannot read has to raise `schemaVersion` where there is one: otherwise the older app takes it for damage.

**What the person sees.** Each tab starts with a notice that names the part ("No se puede leer la sesión actual") and says that the rest is fine. A screen that would look empty only because of that part says so instead of its empty state; the needs of each screen are in `backup/Rescue.kt`. Hoy and Agente leave out just the pieces that depend on it. What is healthy stays usable, with these limits:

- No day is started while the current session or the history cannot be read: starting one archives the previous one. A session already in progress goes on with a damaged history, and is archived when that can be read again.
- With damaged preferences, the notification shows nothing on the lock screen, because it is not known whether it was turned off.
- No copy is made while any part cannot be read, neither by hand nor automatically, and the earlier ones stay. The backup screen says so and leads to the rescue. Before deleting or replacing something, the usual question about the failed copy names the part and says where the rescue is.

**Ajustes → Recuperar datos**, also reachable from the notice, has the two ways out. Both start by keeping a copy of each damaged file, read back after writing it. If a copy fails, nothing is overwritten.

- **With a backup.** The screen names the last automatic copy and its date. It is the normal restore, with its review and its guarantees: it replaces everything, not only the damaged part. What cannot be read is shown as such in the comparison. With a damaged session it cannot be known whether a workout was half done, and the review says so. If a write fails, a damaged file gets its original bytes back. It is refused while another part was written by a newer version or was not delivered. The full copy that precedes other restores cannot be made here, so what is fine is kept in a backup without the damaged parts.
- **Without a backup.** Only the damaged parts start again from empty, after a confirmation that says what is lost in each. The healthy files are not touched.

The files are in the folder of the automatic copies, which never removes them:

| File | What it is |
| --- | --- |
| `auto-gym-ilegible-<part>-<date>-<time>.json` | The damaged file as it was. The one with the pairing keys stays inside the app (`files/rescued`) instead, because it holds secrets |
| `auto-gym-resto-<date>-<time>.json` | After restoring over damage: a backup of what was fine, with the damaged parts empty |
| `auto-gym-anterior-<date>-<time>.json` | After going on without a part: the last automatic copy, which still has it. The next ones do not, and their retention only looks at sessions, comments, weeks, plans and measurements |

## Format v1

The envelope is deliberately separate from every existing data contract:

```json
{
  "format": "auto-gym-backup",
  "backupVersion": 1,
  "createdAt": "2026-11-11T12:00:00Z",
  "app": { "versionName": "1.0.1", "versionCode": 2 },
  "sha256": "<64 lowercase hexadecimal characters>",
  "stores": { "<store key>": "<the store document, as a JSON object>" }
}
```

This is an illustrative envelope, not an importable fixture. All envelope fields, both app fields and all twelve stores below are required. `createdAt` is an ISO-8601 instant; `versionName` is nonblank (at most 100 characters), and `versionCode` is a positive integer. Unknown envelope fields, store keys and nested data fields are rejected. Store content is encoded and decoded using its own existing DataStore serializer and validation rules, including required/defaulted fields and supported schema versions. The legacy session document has no schemaVersion; its unknown fields are still rejected in a backup.

| Store key | Local file | Preserved data |
| --- | --- | --- |
| `session` | `workout.json` | Live/prepared/completed workout, source and executable plan, set values, records, all revisions, cardio, pauses and rest deadlines |
| `history` | `history-v1.json` | Archived sessions, including local details beyond interchange results |
| `programs` | `programs-v1.json` | Full program library, blocks, weeks, days and prescriptions |
| `planOutlines` | `plan-outlines-v1.json` | Active, inactive and replaced periodization plans |
| `exchanges` | `exchanges-v1.json` | Archived interchange packages |
| `proposals` | `proposals-v1.json` | Rules, approvals/rejections, explanations, expectations and manual outcomes |
| `measurements` | `measurements-v1.json` | Values, units, methods and optional measurement context. A backup with visceral fat needs an app version that knows it ([compatibility](BODY_MEASUREMENTS.md#storage-and-compatibility)) |
| `exercises` | `exercises-v1.json` | Stable exercise IDs, names, aliases, equipment and setup |
| `planningAnswers` | `planning-answers-v1.json` | Answers and explicit unavailable responses |
| `weekAnnotations` | `week-annotations-v1.json` | Deloads, days not performed, repeated weeks and weekly goals |
| `migrations` | `migrations-v1.json` | Original Obsidian documents, parser output and acknowledged issues |
| `settings` | `app-settings-v1.json` | App preferences, including the default logging mode |

**`sync-v1.json` is deliberately excluded.** Its pairing secrets never leave the device in this plain backup. Existing target keys stay unchanged; a clean target needs new pairing. The Claude API key (`no_backup/claude-api-key.bin`) and its Android Keystore encryption key are also excluded and remain on their device; a clean installation needs the API key entered again. Android permissions, generated exports, caches and external source files are also outside the backup.

### Checksum

`sha256` is SHA-256 over a canonical recursive walk of `stores` only; metadata is not covered. The walk writes UTF-8 tokens into the digest, without whitespace or closing delimiters:

- Null: `n`.
- A string: `s<byte-length>:` followed by the unescaped string's UTF-8 bytes.
- Another primitive (number or boolean): `l<byte-length>:` followed by its literal text's UTF-8 bytes. Numbers are not parsed or reformatted.
- An array: `[<element-count>:` followed by each element's walk, preserving order.
- An object: `{<entry-count>:` followed by entries in ascending Kotlin string key order (UTF-16 code units). Each key is `k<byte-length>:` plus its UTF-8 bytes, followed by the value's walk.

Whitespace and object key order do not affect the checksum. Changing a numeric literal's representation does. The checksum detects accidental damage; it is not a signature or an authenticity check. It is checked before any store is decoded. Export rereads its own encoded result and refuses any snapshot that would lose information on restoration.

## Persistence guarantees and limits

- Invalid/truncated JSON, invalid UTF-8, wrong formats, unknown/future backup versions, unknown/missing stores, unknown data fields, checksum mismatches and store validation failures abort before replacement. Future versions ask the user to update the app. No corruption handler resets a file to an empty default.
- Restore rereads **every current store** before any replacement. A damaged one is replaced only if it was already damaged, with the same bytes, in the reviewed comparison, and after its copy is kept. One written by a newer version, or that could not be read, aborts the restore and stays byte-identical ([above](#when-a-local-file-cannot-be-read)).
- Export and restore lock all participating repositories. Proposal decisions are locked before their dependencies; the workout lock is taken last and held throughout the transaction, so timer, overlay, notification and in-app workout commands cannot race the session check or restoration.
- Each DataStore update is an atomic file replacement (temporary file + rename). The write order is proposals, programs, plan outlines, exchanges, measurements, catalog, planning answers, week annotations, migrations, settings, history, then session. The live state is published after history and session writes succeed.
- If a write throws, attempted stores are restored in reverse order from the preflight snapshot, and a damaged one from its original bytes. If the session write fails, its previous history is restored first. Lifecycle cancellation is deferred once replacement starts. Rollback failures are surfaced explicitly and never reported as success or as complete preservation.
- This is **not a single filesystem transaction across twelve files**: process death, power loss, or a persistent storage failure during restore can interrupt the overall operation. Individual files remain atomic; automatic crash recovery of a multi-file restore is not implemented. Keep the backup and restore again before recording new data if restoration was interrupted.
- Files created through Android document providers cannot be guaranteed atomic by the app: a failed export may leave an incomplete destination. Local stores are untouched, and that incomplete file cannot pass backup validation.

## Verification

`AutomaticCopiesTest` checks the rules of the automatic copies without Android: names and their order, clocks that go back, two installs in one folder, what is kept, no copy without changes, failures, and the files without a date. `AutomaticCopyDeviceTest` checks them on Android's Downloads folder, including restoring the copy made before a deletion through the file picker.

`BackupTest` uses rich synthetic data with edited sets and revisions, cardio, measurement methods, aliases, answers, all plan states, archived exchanges, approvals and expectations. It verifies lossless codec round trips and transfer between two independent sets of empty Okio stores, then reads all twelve files independently. It covers invalid formats/versions/fields/checksums, active sessions, stale confirmation, every corrupt current store, injected mid-restore/session-write failures, lifecycle cancellation and explicit rollback-failure reporting. The manifest guard remains in `OfflinePersistenceTest`.

`DamagedFileTest` damages each store in turn and several at once, over real files (cut, empty, zeroed, not JSON, invalid, written by a newer version, not delivered). It checks what is reported, that healthy files stay byte for byte, both ways out, the rollback with an injected write failure and a copy that fails. `RescueTextTest` covers what the screens say. `DamagedFileDeviceTest` starts the app with a damaged `workout.json` and restores a backup from the system picker; `ColdStartRunner` leaves that file before the application starts.

Run `testDebugUnitTest` and `assembleDebug`. After the tests generate the synthetic `app/build/backup-fixture.json`, run this check on a **disposable emulator** (it uninstalls the selected app twice):

```powershell
python scripts/verify_full_backup.py --serial emulator-5560 --adb C:/path/to/sdk/platform-tools/adb.exe --allow-clean-install
```

Prefer a temporary `-read-only -no-snapshot` AVD instance to protect saved emulator data. The check refuses physical devices. It exercises Android document selection, preview/cancel/confirm, export and restore after a clean install, comparing all included stores and reopening after force-stop. Evidence is written under `.local/full-backup` (ignored by Git).

Verified on 2026-11-11: `testDebugUnitTest` passed (201 passed, 1 pre-existing skipped; 11 backup tests), `lintDebug` and `assembleDebug` succeeded, and all 14 MCP tests passed. The document-provider flow preserved all 12 stores, both cancellation paths wrote nothing, and the restored data survived force-stop. Unit coverage also checks transfer of rest/pause marks between devices with coincident boot counts. Emulator evidence does not establish physical-device behavior.
