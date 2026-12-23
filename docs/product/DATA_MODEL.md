# Data model and integrity

Status: proposed overall design from product definition 1.0; not an implemented relational database schema. ENT-01 implements the planning aggregate described in [decision 0001](../architecture/decisions/0001-variable-program-library.md).
The complete requirements remain in [product definition section 6](PRODUCT_DEFINITION.md#6-modelo-de-datos-y-reglas-de-integridad).

| Domain | Proposed entities |
| --- | --- |
| Planning | Program, TrainingBlock, WeekPlan, SessionPlan |
| Exercise identity | Exercise, ExerciseVariant, EquipmentProfile |
| Prescription | ExercisePrescription, SetPrescription, CardioPrescription |
| Execution | WorkoutSession, ExercisePerformance, SetPerformance, CardioPerformance |
| Progress | BodyMeasurement, TrainingGoal |
| Proposals and audit | WeekProposal, ValidationIssue, Approval, TrainingDecision, RecommendationEvaluation |

## Required invariants

- Keep prescribed and performed values separate.
- Use stable IDs independent of display names.
- Store load magnitude, unit, and basis (total, per side, per hand, bodyweight, machine setting).
- Distinguish missing, omitted, not performed, and zero values.
- Version weeks and proposals; approval applies only to the reviewed version.
- Keep provenance and rule IDs/versions for validation and decisions.
- Importing the same package twice must not duplicate weeks or sets.

## Proposed state transitions

Proposal: draft/imported → validation → requires correction or ready for review → approved/rejected. Only approved proposals can become active weeks.

Session: planned → in progress → completed/partial/not performed. Deliberate corrections preserve relevant history.

## Implementation boundary

ENT-08 adds an independent `exercises-v1.json` catalog keyed by the existing stable `exerciseId`; names are labels with aliases, so history, prescriptions and exports keep referencing the ID. See [catalog](../EXERCISE_CATALOG.md).

ENT-04 snapshots a planned day into the executable session (`WorkoutState.plan` + `SessionSource`, which names the program, week, day and [attempt at the week](../REPEAT_WEEK.md)) and archives finished sessions to an independent `history-v1.json`; recorded values stay separate from the prescription and keep its ID. See [planned recording](../PLANNED_RECORDING.md).

ENT-03 adds an independent [Obsidian migration archive](../OBSIDIAN_MIGRATION.md) with immutable source/interpretation and mutable warning acknowledgements. Ranges, unknown bases and ambiguous result associations remain represented without forcing them into executable prescriptions or session history. Program and exchange v1 contracts are unchanged.

The prototype uses DataStore for a single fixed demo session. ENT-01 adds an independent versioned DataStore program library and a strict [ProgramPackage v1 import contract](../PROGRAM_IMPORT.md). The planning aggregate has ordered blocks/weeks/days/exercises/sets with stable identity and variable counts; it is separate from executed workout state. Room, relational schema migrations, the remaining entities above remain future work. ENT-02 adds [versioned context/proposal/results interchange](../JSON_EXCHANGE.md) and an independent atomic archive; it preserves imported results without activating proposals or replacing executable state. Do not interpret the illustrative JSON in the product definition as an accepted schema.
