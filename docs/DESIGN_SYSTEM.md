# Design system

All Compose screens share one theme and one small component set, in `app/src/main/java/com/example/workoutpoc/ui/`. A screen describes its content with these components rather than styling its own buttons, cards or colors, so every screen looks and behaves like the same app.

## Foundations (`ui/theme/Theme.kt`)

- **Color.** A fixed brand palette: lime accent `#B4EE80` on a deep green-black surface `#101612` in dark mode, with a light counterpart at accessible contrast (primary `#3D6A1F`). The app follows the system light/dark setting; system-bar icons follow it too (`SystemBarStyle.auto`). Dynamic color is off on purpose, because the notification and floating panel use fixed brand colors.
- **Extended colors.** `AppTheme.extended` adds `success` and `warning` roles, which Material 3 does not name. Charts use `tertiary` for deload weeks.
- **Type.** Roboto with firmer weights for headings and labels. Numbers that change (loads, reps, timers, counts) use `TextStyle.tabular()` so digits do not jitter.
- **Shape.** 6 / 10 / 16 / 20 / 28 dp corners (extra small to extra large). Cards use medium (16), the workout focus card uses extra large (28).
- **Spacing.** A 4 dp grid (`Spacing.xs`…`xxl`), a 16 dp screen gutter, and content capped at 720 dp wide on tablets and in landscape.

## Components (`ui/Components.kt`, `ui/AppIcons.kt`, `ui/Tone.kt`)

| Component | Use |
|---|---|
| `AppScreen` | Every secondary screen: top app bar with an Up arrow and the title, a fixed-height progress track while busy, the screen's status message pinned below the bar (`StatusArea`), and a lazy list with standard gutters. The bar tints when content scrolls under it. |
| `SectionHeader`, `Eyebrow`, `SupportingText` | Heading hierarchy: section titles are announced as headings, eyebrows label groups, supporting text is muted so it never competes with data. |
| `Banner` | Inline messages and the pinned status message. Tone (info, success, warning, error) sets color and icon; announced politely to screen readers. `toneOf` derives the tone from the app's message phrasing ("No se pudo…" is an error, "…guardada" is a success). |
| `EmptyState` | "Nothing yet": an outlined, calm placeholder, never styled as an error. |
| `ContentCard` | Data cards: tonal surface, 16 dp padding. |
| `NavRow` | A row that opens something: optional icon, title, supporting line, optional badge, chevron. |
| `SwitchRow` | A setting that is on or off: optional icon, title, supporting line, switch. The whole row toggles. |
| `StatusPill`, `MetricTile` / `MetricRow` | Colored status labels; at-a-glance numbers. |
| `ChoiceChip`, `ChipGroup` | Multi-option selection that wraps. A selected chip shows a check mark, not only a color. |
| `SectionTabs` | The sections of a tab root (Progreso): equal-width Material tabs with an icon and a label, pinned under the top bar so they stay in reach while the list scrolls. |
| `SegmentedChoice` | Exactly one of a few short options on one line (RIR, rule severity, thresholds, units). |
| `PrimaryAction`, `SecondaryAction`, `TonalAction`, `QuietAction` | Button emphasis levels: one primary per context; quiet actions for low-emphasis or destructive steps (red when destructive). |
| `Breadcrumbs`, `BackLink` | Going up inside a drill-down (program › week › day) without leaving the screen. |
| `AppIcons` | The Material Symbols the app needs, built from path data, so the build needs no icon artifact and works offline. |

## Patterns

- **Navigation.** A bottom bar holds four tabs: **Hoy** (what to do now), **Plan** (programs and the multi-week plan), **Progreso** (Ejercicios, Sesiones, Adherencia, Cuerpo, switched with icon tabs pinned under the top bar; stagnation alerts are badges on Ejercicios rows) and **Agente** (the weekly cycle as steps with their state, then the exchange, proposal, question and plan screens). One **Importar** in Plan routes any file by its content (`ImportKind`) to the review that can read it. Each tab root has the Ajustes gear and no Up arrow. Other screens (the session, Ajustes, the agent screens, Obsidian migration, Señales de estancamiento) open full screen over the tabs, without the bar; their Up arrow is announced with its destination ("Volver a Agente"). The system Back closes the top screen, then returns to Hoy, then leaves the app; inside a drill-down it first climbs one level (day → week → program → list). Each tab and screen keeps its scroll and drill-down while you are elsewhere. Navigation lives in `navigation/AppNavigation.kt`; `TabRoot` lets an existing `AppScreen` serve as a tab root.
- **Status messages.** A screen's latest message (saved, exported, failed…) is pinned under the top bar, so it is seen whatever the scroll position, and can be hidden. It appears without animation so content never slides under a finger that is about to tap.
- **Data that cannot be read.** Never an empty state: `TabRoot.notice` names the part on top of every tab, and a screen that needs it is replaced by `UnavailableScreen` ([FULL_BACKUP.md](FULL_BACKUP.md#when-a-local-file-cannot-be-read)). A new screen or store adds its line to the needs in `backup/Rescue.kt`.
- **Scroll position.** Each detail (a session, an exercise, a proposal, an exchange or migration review) opens at its top; going back to the list restores where the list was. In Plan, opening a program, week or day brings it to the top, just below the tool grid.
- **Hoy.** One card says what to do now: the running session, or the next day with **Entrenar**. Day status in the week strip is spelled out (Hecho, Parcial, Siguiente…), never colour alone. Pendiente only appears when something waits. What was not trained in the app is settled with quiet text actions that never compete with **Entrenar**: cardio without the timer (in the card), one day not performed and **Cerrar semana** (under the strip). When the week has more than one action (**Repetir semana**, **Cancelar la repetición**, **Cerrar semana**) they go in one quiet **Opciones** menu instead of more lines. Only closing and repeating the week ask first; every one of them reports in the pinned status with **Deshacer** (`AppScreen(message, messageAction)`).
- **Session screen.** Before a session, the two logging modes are the main calls to action, the default one from Ajustes first. During a set, they shrink into a compact switch so the set card, including **Completar serie**, fits above the fold. Rest is shown as a countdown ring that animates between ticks. If the phone will not vibrate when it ends, one warning says why and how to change it, until the person closes it ([REST_ALERT.md](REST_ALERT.md)).
- **What changes next.** See [Change notices](#change-notices).
- **Choices.** Use `SegmentedChoice` when exactly one short option applies and the options fit on one line; use `ChoiceChip` otherwise.
- **Destructive actions.** Deleting a session, deleting a body measurement visit and resetting a demo with recorded sets ask for confirmation and say what will be lost. Closing a planned session needs no confirmation because its sets are archived first. The action sits at the end of the detail, in red and away from the editing ones; when it is not available (a session in progress), a line in its place says why.
- **Editing a past session.** The editor takes the whole screen instead of a dialog. The date is picked from a calendar. Sets are grouped by exercise, one line each; tapping a set (there or in the session detail) opens only that set's fields: state, unit, load and repetitions as a typed number with − / + beside it, RIR and notes. Changed sets carry a "Modificada" pill and can be restored one by one. **Guardar cambios** and **Cancelar** stay pinned at the bottom with a count of what changed; saving with a problem opens the first set to fix, and leaving with unsaved changes asks first.
- **Reviewing a generated week.** The first screen says which week it is, how it differs from the last one in counts, and what needs attention. Then each exercise appears once: a mark whose shape gives the direction (up, down, swap, new, equal), the values as before → after with the new one stronger, the prescription and the reason. What did not change is quieter, and evidence opens on tap. **Aprobar semana** and **Regenerar con feedback** stay pinned at the bottom, and the feedback is written there, over the week. The proposals list and the decision history use the same words.
- **Forms.** Numeric fields open a number keyboard. Fields state their valid range and explain why a save button is disabled when that is not obvious. A form that is filled in one go (**Nueva medición**) has one line per value, opens with the keyboard on the first one, starts each field selected so typing replaces the previous value, and keeps its only save button above the keyboard. Values carried over from an earlier record are muted until the user types over or accepts them, and saving asks about the rest.
- **Accessibility.** Touch targets are at least 48 dp. Steppers announce their new value and their − / + buttons have descriptive labels. Charts carry a content description listing their points. Status is never shown by color alone: pills have text and selected chips have a check mark.

## Change notices

While training, the user has to notice what is different in the next set without reading a list. There are two levels, and a set that repeats has none. `seriesNotice()` (`presentation/WorkoutSurfaceModel.kt`) decides the level and holds every text, so all surfaces say the same.

| Level | When | Look | Words |
|---|---|---|---|
| **Another step** | another exercise, or cardio | the only tinted block: icon, label and the name in the largest type, then set, load × reps, and equipment with its setup | during the rest **Cambia el ejercicio** or **Cambia a cardio**; on its first set **Otro ejercicio** |
| **Another value** | load or repetitions of the same exercise | an accent on that value only: the new value, and the difference below it or beside it | `+5 kg`, `−2 reps`; another unit or basis is named, not subtracted: `ahora en lb`, `ahora por mano` |
| **Nothing** | the set repeats | the rest shows a muted line with the next set; the set itself shows nothing | **Siguiente: Trabajo 2/3** |

- **Moments.** The first level appears in the rest, when there is something to prepare, and again as the heading of the first set. It goes when that set is done. The first set of a session has no notice.
- **No old value.** Show what to use and, second, the difference: never the old value struck out or an arrow between two values. Loads of two different exercises are not compared.
- **Differences** are from the last completed set of the exercise, so they follow the − / + buttons and disappear at the same value.
- **Restraint.** One accent color, no red, no blinking, no dialog and no extra tap. The block enters once (260 ms, fade and a short rise), not when the panel is reopened, and without motion when Android's animations are off. There is no vibration: in a session it only means that the rest is over.
- **Accessibility.** Color is never the only sign: the first level has an icon and a label, the second a sign or a word. Screen readers hear one sentence per change ("Cambia el ejercicio: …") from a polite live region whose description does not contain the clock, and "5 kg más que la serie anterior" instead of `+5 kg`.

| Surface | Another step | Another value |
|---|---|---|
| Floating panel | tinted card; on the first set it replaces the title | under the value |
| Bubble | badge on its corner (⇄, or a runner for cardio) and the same words in its description | – |
| Notification, expanded | block with the accent label; it replaces the title on the first set | after or under the value |
| Notification, collapsed | the icon and the next name in place of "Descanso"; the buttons do not change | – |
| Session screen | tinted card | beside the label in the stepper, so the buttons do not move |
| Watch | accent label over the name | in place of the unit under the value |

The watch receives the level and the differences in `PanelSnapshot.change`. It is optional: an older watch shows `notice`, which has the same words as plain text, and a newer watch falls back to it with an older phone.

## Native surfaces

The notification (RemoteViews) keeps its tested expanded layout and colors; its collapsed row fits 48 dp and carries the next step and pause, because it is what a locked phone shows ([LOCK_SCREEN.md](LOCK_SCREEN.md)); OEMs clip it differently and its control latency is measured ([NOTIFICATION_LATENCY.md](NOTIFICATION_LATENCY.md)). The floating panel uses rounded tonal controls with a pressed state and a lime primary action. The launcher icon is adaptive (brand background, lime dumbbell) with a monochrome layer for themed icons.

## Tests

Device tests find controls by visible text. Icon-only controls expose their label as a content description, and the shared `clickText` helper (and `WorkoutDeviceTest.button`) fall back to it, so `click("Volver a Agente")` still taps the Up arrow. Keep tested strings when restyling a screen, and keep each planning question's field and buttons inside the card that holds its text ([DEVICE_TESTS.md](DEVICE_TESTS.md)).
