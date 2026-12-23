# Repeating a week

When a week did not go as planned, **Repetir semana** starts it over. It is the same saved week, with the same number and prescriptions, so the 12-week plan does not lose one. Every day is pending again, also the ones already done. What was trained before is kept as history.

## On Hoy

- **Repetir semana** is in the week's **Opciones** menu, once the current week has a record or a "no realizado" mark. After the week is over it stays available for that week (**Repetir Semana 1**) while the next one has no records, whether that one is saved, still to be generated, or the cycle has ended.
- The confirmation says that all days are pending again, that what was trained is kept, and which later week waits. **Deshacer** takes it back.
- Later, **Cancelar la repetición** (Hoy or Adherencia) does the same while the new attempt has no session. Marks made in it go with it. Once something is recorded it is history: delete the session first ([deleting a session](SESSION_DELETION.md)).
- A week can be repeated several times. It is refused while a session is in progress. It is not offered when a later week has records.
- If the next week was already saved, it waits until the repeat is over. Then **Regenerar Semana 2 con lo que repetiste** asks the agent for it again with the new data. It is optional, and only offered when there is an active plan, something was completed in the repeat after that week was approved, that week has no records and it is the last one saved in its block, the only one the app can replace.

## Model

An **attempt** is a number, 1 for the first time. It is stored, never derived:

| Where | Field |
| --- | --- |
| Session (`workout.json`, `history-v1.json`) | `source.attempt`, set when the day is loaded or its cardio is recorded |
| "No realizado" mark (`week-annotations-v1.json`) | `notPerformed[].attempt` |
| Week (`week-annotations-v1.json`) | `repeats[]`: program, week and number of attempts, only for repeated weeks |

All default to the first attempt, so data and backups from before weeks could be repeated need no migration. The current attempt is the highest number found in the week's `repeats` entry, sessions or marks.

Dates were the alternative: attempt 2 would be whatever was trained after the repeat. They are not a reliable link. A past session's date can be edited, cardio can be recorded with a past date, and a session can be deleted, so a session could change attempt, or an attempt disappear, without anyone asking for it.

Copying the week under a new ID was the other one. It would shift the number of every later week, which the plan fixes by position, and break the exercises' link to the same prescription.

## What each reader does

| Reader | With a repeated week |
| --- | --- |
| Hoy, [adherence](ADHERENCE.md) | Status of the latest attempt; earlier ones listed in Adherencia |
| [Next-week brief](PLAN_OUTLINE.md#week-numbering-and-the-next-week-brief), exports, MCP | All attempts, with the reference one. See below |
| Values suggested when training a day | The same day in the latest earlier attempt, then the week before |
| Cardio without the timer | Completes or adds the session of the current attempt only |
| History, exposures | The label says **Semana 1 · intento 2**; the first attempt has no suffix |
| [CSV](SESSION_HISTORY_CSV.md) | Last column `week_attempt` |
| [Phase comparison](PHASE_COMPARISON.md) | One row per attempt, never added up |
| [Stagnation](STAGNATION_SIGNALS.md) | A day repeated counts once, with its best result |
| [Deleting a session](SESSION_DELETION.md) | Changes the status of its own attempt only |
| Replacing a week (approving a regeneration) | Deletes the sessions, marks and repeats of all attempts |
| Deleting a plan | Removes and counts its repeats |
| [Full backup](FULL_BACKUP.md) | Included. A backup with repeats needs an app that knows them; an older one refuses it and asks to update |
| Obsidian migration | Imported data has no attempts: always the first |
| Recommendation evaluation | Every session counts by date, as before |

## What the agent receives

- `nextWeeks[].message` says the week was repeated, how many attempts there were, which days were trained in each and which one is the reference.
- `referenceAttempts` lists each attempt with its sessions, days and first and last dates. `referenceAttempt` is the latest one with real records.
- `referenceSessionIds` has, for each day, the sessions of the latest attempt in which it was trained. A day trained only the first time is still evidence for its exercises.
- Each session of a repeat carries `weekAttempt`.

The [weekly prompt](AGENT_PROMPTS.md#2-semana-a-semana) tells it how to use this: two exposures at one prescription are not a progression already applied, attempts are not added up, repeating is neither a failure nor a stall, and the time between attempts matters. Compatibility with older apps and MCP servers is in [JSON exchange](JSON_EXCHANGE.md).

## Verification

`RepeatWeekTest` covers the rules above, including old data, storage failures and every mix of trained, closed and untouched days in both attempts (Hoy and the brief agree). `HomeWeekDeviceTest.a_week_is_repeated_undone_and_trained_again` runs it through the real screen (API 36 emulator).
