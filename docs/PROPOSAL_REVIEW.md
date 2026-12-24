# Week proposal review: validate, compare, approve (AG-02, AG-05, AG-06)

The AI proposes, the deterministic rules validate, and the user decides. Nothing an agent sends changes the program without an explicit approval.

## Cycle without MCP (AG-06)

1. **Agente > Intercambio JSON > Preparar contexto local**: copy or export the v1 `TrainingContext` (programs, archived sessions as typed results) for an external agent.
2. The agent returns a v1 `WeekProposal` package. Paste or import it in **Intercambio JSON** and save it. Saving only archives it: the program is unchanged.
3. **Agente > Propuestas de semana**: every saved proposal is listed with its status. A proposal stays **Pendiente de tu decisión** until you explicitly approve or reject it (AG-02).
4. Open it. The review is one list, described in [The review screen](#the-review-screen).
5. **Aprobar semana** re-validates at decision time, then appends the week to the saved program through the ENT-09 merge (never replacing or reordering saved weeks). The week can then be trained with **Entrenar este día**. **Rechazar propuesta**, at the end of the list, changes nothing.

## The review screen

It is made to be understood in seconds, in the gym. Each exercise appears once, with everything that concerns it.

- **Header:** the week, its place in the plan, and how it differs from the base week in counts ("5 suben", "1 baja", "1 se cambia", "1 sigue igual"). Each count carries the mark its exercises have below, so the direction never depends on color alone.
- **What needs attention:** blocks first, then warnings, grouped by kind. Tapping one goes to the exercise. Problems of the week as a whole are explained there.
- **Lo que dice el agente:** the agent's general notes, once. A sentence about one exercise is shown with that exercise instead.
- **The week, day by day (requirement 2):** the change as before → after (load, sets, reps, RIR, rest, approach sets), the prescription with identical sets grouped ("3 × 10 · 65 kg · RIR 2 · descanso 2 min"), the reason, its warnings with what can be done, and your comments with their set. A load that passes to the unit you use reads "60 kg → 100 lb", with a short note that says how much the real weight moves ("El peso real baja 24 %") and that it is your unit. Unchanged exercises and cardio-only days are there too, quieter. Tapping an exercise shows the previous prescription, the agent's words in full and the last recorded exposure.
- **Pinned actions:** **Aprobar semana** and **Regenerar con feedback** are always in reach. The feedback is written over the week it is about; **Pedir un cambio** inside an exercise starts it with that exercise's name. Claude's questions, the progress and any error appear in the same review, and the new version opens when it arrives. The generation is the one of [IN_APP_AGENT.md](IN_APP_AGENT.md), with the same guarantees.

The rule results are the ones of `ProposalRules`; the screen only words them. Every `ValidationIssue` has a `plain` text and a subject for the person, next to the exact `message` (with identifiers) that goes back to the agent. `ProposalNotices` merges repeated issues, for example one per set, into one notice and never drops one.

## Focused planning questions (AG-01)

Every question offers three predefined radio-button choices plus **Otra**, which reveals a free-text field. Select an answer and save explicitly; choosing a radio never saves by itself. A blank custom answer cannot be saved. The same control is used by dynamic AI questions for weeks and 12-week cycles. Equipment questions also use three choices; **Otra** accepts remaining equipment types or a description. Existing enum-based equipment answers remain compatible.

**Agente > Preguntas de planificación** lists the gaps that matter for planning:
- the current goal and phase;
- injuries or restrictions;
- availability;
- for each catalogued exercise whose equipment is unknown, which equipment it uses.

Each question says why it matters. Answer what you know, or tap **No disponible**. A blank answer is rejected, and nothing is filled in by assumption. An equipment answer also completes the catalog entry, so that gap closes at its source. **Cambiar respuesta** reopens a question.

Nothing blocks. Context export works with any number of open questions. The exported v1 `TrainingContext` takes its **phase**, **goals** and **rules** only from the answers:
- answered questions become the phase, goals or rules;
- "not available" items are passed as explicit rules ("Dato no disponible (indicado por el usuario): …"), so the agent does not assume them;
- unanswered questions are simply absent.

Answers are stored in a validated `planning-answers-v1.json`: each answer is either a value or "not available", never both or neither.

## Rules (AG-05)

Rules run as pure Kotlin over the proposal and the saved library. The **base week** is the last saved week of the target block, or with an active plan [the previous week of the plan](PLAN_OUTLINE.md#plan-aware-proposal-rules). A proposal for a week that is already saved is checked in the place of that week, and compared with the one before it, not with the version it would replace. Comparisons are per stable exercise ID across the whole week.

| Rule | Default | Configurable |
| --- | --- | --- |
| Program and block exist; week ID is new; no reuse of saved IDs; the program stays valid | Block | No (integrity) |
| Load increase over the base (same basis; same unit, or [between kg and lb](#kg-and-lb)) above N % (default 10 %) | Warning | Severity and N |
| Set increase per exercise above N % (default 50 %) | Warning | Severity and N |
| Unit or load-basis change for an exercise, except [to its preferred unit](#kg-and-lb) | **Block** | Severity |
| A number [copied from kg to lb](#kg-and-lb), or back, without converting it | Warning | Severity, shared with the changes without a reason |
| Sets prescribed at RIR 0 | Warning | Severity |
| Exercise ID unknown to programs, catalog and history | Warning | Severity |
| With an active plan: week in the plan's block, no week beyond the plan | **Block** | No |
| With an active plan: reps, RIR, sets, exercises or deload volume off the plan week's targets; previous week without records | Warning | Severity ([details](PLAN_OUTLINE.md#plan-aware-proposal-rules)) |

Each rule can be set to off, warning or block. Settings are stored in `proposals-v1.json`, and every proposal is re-evaluated with the current settings.

- **Blocking issues:** a proposal with any blocking issue cannot be approved. Resolve it with a corrected proposal (new version or import ID) or, for configurable rules, by deliberately changing the rule.
- **Warnings** allow approval; they are recorded as accepted in the decision.

The rules are edited in **Reglas de validación**, at the end of the proposals list.

### kg and lb

Correcting a set to kg or lb saves that unit as the exercise's preference in the [catalog](EXERCISE_CATALOG.md), and the next week has to prescribe it. So a change between kg and lb **to the preferred unit and with the same basis** is not a finding: it neither blocks nor warns, in the review, at approval and in the check of a generated week. Any other change of unit keeps the configured severity: to a unit that is not the preferred one, without a preference, to or from a machine setting or body weight, or with another basis.

The size of the load is still checked. For a change between kg and lb with the same basis, preferred or not, the heaviest work loads are compared by exact conversion (1 lb = 0.45359237 kg), so 60 kg → 200 lb is an increase of 51 %. The message gives each load in its own unit. The changes explained below compare the real weight too, so one without a reason is flagged when it goes up or down, as within a unit.

**The same weight.** A converted load is rounded to the step of the equipment, so it is never exact. When the unit changes, a difference is only rounding, and nothing goes up or down, if it is at most **half the usual step** of the unit the load passes to: 2.5 lb, or 1.25 kg. In a light load that would be a real change, so it is never more than 10 % of the larger of the two loads; in a heavy one it is never less than 1 %.

| Same weight | Goes up | Goes down |
| --- | --- | --- |
| 60 kg → 130 lb (−1.7 %) | 60 kg → 135 lb (+2.1 %) | 60 kg → 125 lb (−5.5 %) |
| 10 kg → 20 lb (−9.3 %) | 10 kg → 25 lb (+13 %) | 3 kg → 5 lb (−24 %) |
| 135 lb → 60 kg (−2.0 %) | 135 lb → 62.5 kg (+2.1 %) | 135 lb → 57.5 kg (−6.1 %) |

- The explained changes, the direction, the percentage shown and **Evaluación posterior** use this margin. The limit of load increase does not: it checks the exact percentage.
- Rounding does not add up over the weeks. Within one unit every difference counts, and going back to the first unit with the usual steps returns to the same load.

**A copied number.** 60 kg → 60 lb is almost surely a mistake: 60 lb are 27 kg. It has its own warning, "Pasa de 60 kg a 60 lb, que son 27 kg: parece que se copió el número sin convertirlo", also when the agent gave a reason, because reasons are matched by the exercise's name and may be about something else.

- **Which numbers:** a work load whose number is within 10 % of one of the base week in the other unit, with the same basis. That leaves room for a step of progress or a small cut on top of the copied number. A converted number is 2.2 times larger or smaller, so it is never close.
- **What it is not:** a weight the exercise already has in the base week, such as a lighter set well converted, or in what was recorded for its work sets. In that case the plan had the wrong unit, the person corrected it, and the new week goes on from the right one.
- **In a generated week,** the warning goes back to Claude once before you see the week ([details](IN_APP_AGENT.md)).
- When the copied number weighs more, the limit of load increase does not say it again, unless that rule is the stricter one.

Converted loads are only for comparing: none is stored, and the only one shown is the one in that warning.

Computed changes cover:
- days added or removed;
- exercises added or removed;
- set counts;
- repetition ranges;
- minimum RIR;
- maximum load per unit and basis.

## Explained changes (AG-07)

Two layers describe the same comparison:

- `ProposalExplain` classifies each relevant change against the base week (`ExplainedChange`). The rule about missing reasons and the stored decisions use it.
- `WeekChanges` turns the comparison into what the person reads: **one change per exercise and day** (`WeekChange`), with structured before and after values. A consequence is not a second change: more total reps because of an extra set is only the extra set.

| Direction | When |
| --- | --- |
| **Sube** / **Baja** | The load goes up or down (same basis; between kg and lb, the real weight and not the number). With the same load: more or fewer sets or reps, or a lower or higher RIR (closer to failure is more effort). |
| **Se ajusta** | Values that move in opposite directions, or have none: rest, approach sets, another basis, or [the same weight in the other unit](#kg-and-lb). |
| **Se cambia** | A removed exercise is replaced at the same day and position by a new one. |
| **Nuevo** / **Sale** | The remaining additions and removals. |

Each change carries:
- **Agent's reason:** the proposal reasons that mention the exercise by name or ID. When none does, the review says so ("Sin motivo del agente") and nothing is inferred.
- **Evidence, on demand:** the exercise's most recent recorded exposure on the device (date, top load × reps, sets, minimum RIR), or that there is none. For a substitution, it is the replaced exercise's history.

A configurable rule, **Cambio sin motivo o carga sin convertir** (warning by default), flags each unexplained change. In a week that the plan marks as deload, the plan is the reason for what goes down (loads, sets, reps or a higher RIR), so only what goes up needs one of the agent.

## Later evaluation of recommendations (AG-04)

On an **approved** proposal, **Evaluación posterior** records what the recommendation should achieve:
- an exercise from the proposed week;
- a metric: top load, reps or volume;
- a direction: increase, maintain or reduce;
- a window of 1–84 days.

The window starts at the decision time; expectations cannot be added to pending or rejected proposals.

Each expectation is evaluated against data recorded on the device. The **baseline** is the latest exposure before the decision; the **observation** is the latest exposure inside the window. Both must be in the same unit and basis group and outside deload weeks; kg and lb with the same basis are compared by their real weight, with the [margin for rounding](#kg-and-lb) (for volume, the share it is of the top load), and the text gives each in its own unit.

| Outcome | When |
| --- | --- |
| **Pendiente** | The window is still open. Any observation so far is shown as provisional. |
| **Inconclusa** | The window closed without a comparable baseline or observation, or the value is unchanged when an increase was expected. It is never guessed. |
| **Favorable** / **Desfavorable** | Increase: the observation is above / below the baseline. Maintain: it stays within 2.5 % below the baseline, or does not. Reduce: it is below the baseline, or is not. |

You can close an expectation manually as favorable, unfavorable or inconclusive (for example after an injury), with a note. A manual outcome is labelled "manual"; **Automático** returns it to the computed result. The proposals list summarizes all expectations by outcome. Expectations are stored with the decisions in `proposals-v1.json` and validated on restore; each must belong to an approved decision.

## Decisions and traceability

`proposals-v1.json` stores one decision per import ID and per proposal ID and version. Each decision records:
- its status, time, program, block and week;
- the computed changes;
- the agent's stated changes and reasons;
- the warnings accepted.

Decisions also store the explained changes (AG-03) and, since the review redesign, the changes as they were shown (`changes`) the names of the week and its base (`weekName`, `baseName`), and in a change the note about the preferred unit and how much the real weight moves (`unitNote` and `realPercent`, written only when there is one). These fields have defaults, so decisions and backups written before still load; for them the screen derives the changes from the stored explanations.

**Historial de decisiones** on the proposals list shows every decision newest first: week, date, status and how it differed. Opening one shows the week with the changes, reasons and accepted warnings recorded at decision time, followed by its validation under the current rules. If the proposal itself is no longer stored, the record opens in place.

- **Idempotency:** decisions are final; approving twice returns the same decision. If the app stops after the week was appended but before the decision was saved, the next approval detects the identical week and only records the decision, so nothing is duplicated.
- **Durability:** corrupt or future files are reported and never reset. Interchange v1 contracts are unchanged.

## Verification (2026-11-06, API 36 emulator)

- Unit tests: 82 run, 0 failures, 1 skipped (the opt-in private test). `ProposalReviewTest` adds 5 cases:
  - pending evaluation with differences and warnings, with no change to the program;
  - explicit approval appending once, with a traceable decision and the new week trainable;
  - a blocking rule preventing approval until a corrected version, plus configurable severities;
  - integrity always blocking (existing week, missing program, reused IDs);
  - rejection, and an interrupted approval completing without duplication and surviving a restart.
- `assembleDebug` passes. `lintDebug`: 0 errors, 65 warnings.
- `ProposalDeviceTest` runs through the real UI: paste a proposal → save the exchange (program unchanged) → **Propuestas de semana** → pending with the load warning → **Aprobar y añadir semana** → decision saved and the week present in the program file read from disk.
- In two full runs of the 7 device cases (proposal, catalog, deviations, session lifecycle, planned session, program, workout), the first passed all 7. The second passed 6; `ProgramDeviceTest` hit a stale-node error in its own helper, an intermittent failure seen before this change.
- Device tests were made independent of each other: the proposal test uses its own synthetic program, and the scroll helper re-finds the tallest container.

### AG-01 (2026-11-06)

- Unit tests: 101 run, 0 failures, 1 skipped. `PlanningQuestionsTest` adds 3 cases:
  - gaps open until answered or marked unavailable, with nothing invented and only answers in the context; blank answers rejected; reopening works;
  - answers producing a valid v1 `TrainingContext`;
  - answer validation, and corrupt files never reset.
- `assembleDebug` passes. `lintDebug`: 0 errors, 65 warnings.
- `QuestionsDeviceTest`: through the real screen, it answers the phase question and marks restrictions "No disponible". It verifies both in the file read from disk, then checks that the context the export uses carries the phase and the explicit unknown.

### AG-04 (2026-11-06)

- Unit tests: 98 run, 0 failures, 1 skipped. `RecommendationEvaluationTest` adds 2 cases:
  - **Outcomes:** all four are reached, deload weeks are excluded as observations, the manual override and its note are kept, and other metrics are evaluated.
  - **Repository rules:** expectations only for approved recommendations, start at the decision, validation, manual outcomes and persistence.
- `assembleDebug` passes. `lintDebug`: 0 errors, 65 warnings.
- `EvaluationDeviceTest` adds an expected result to an approved proposal through the real screen. The expectation is in the file read from disk and shows "Pendiente (automático)".

### AG-07 / AG-03 (2026-11-06)

- Unit tests: 96 run, 0 failures, 1 skipped. `ProposalExplainTest` adds 2 cases:
  - classification of increases, reductions, a substitution and a removal, with no invented reasons and "no history" evidence;
  - reasons attached only to the changes they mention, with evidence from a recorded session.
- `ProposalReviewTest` expectations now include the unexplained-change warning, and decisions keep their explanations.
- `assembleDebug` passes. `lintDebug`: 0 errors, 65 warnings.
- `ProposalDeviceTest` now also checks the explained "Aumento · Press ficticio: carga máxima 3 → 4" card and the approved decision in **Historial de decisiones**. It passed, but took 9.5 minutes, mostly scrolling a decision history that grew across repeated emulator runs.

### Review redesign (2026-12-23, API 36 emulator)

- `WeekChangesTest` adds cases for one change per exercise with its values and direction, changes the rules do not explain, every sentence of the agent and every rule result ending in exactly one place, and decisions written by earlier versions still loading and reading in the same words. `WeekApprovalTest` covers grouped sets, approach sets without RIR and comments beside their day, exercise and set.
- `PlanOutlineTest` covers replacing the last week of a block, the last week of the plan and a week inside a block, each in its own place; an earlier week that still cannot be replaced; and the next week, unchanged. `WeekGenerationTest` proves that a full week and 2,000 characters of feedback reach the request whole.
- `ProposalDeviceTest`, `ReviewFeedbackDeviceTest`, `WeekApprovalSurfaceDeviceTest`, `EvaluationDeviceTest`, `HomeWeekDeviceTest` and `RegenerateSavedWeekDeviceTest` pass.
- Generating and regenerating a week, with questions and the new version opening by itself, was run on the real screens with a stand-in for the agent. The Claude API was not called.
- Looked at in light and dark, at font scale 1.3, with blocks, without a base week, with long names, replacing a saved week, and in the decision history.

Physical-device testing was not performed.

## Límites conocidos del reemplazo de semana

- **Atomicidad:** aprobar un reemplazo escribe primero el programa y después borra los registros de la semana en el historial y en la sesión actual. Son almacenes distintos en disco y no hay una transacción común. Si la app se cierra entre ambas escrituras, puede quedar la semana nueva con registros antiguos. Si el borrado falla sin cerrarse la app, el programa anterior se restaura.
- **Mitigación actual:** la revisión muestra cuántas sesiones se borrarán y, si la semana se repitió, de cuántos intentos son, y la confirmación es explícita. Un diario de recuperación queda como mejora futura.
