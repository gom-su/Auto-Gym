# Workout controls on the lock screen

The workout notification can be used on a phone locked with a PIN, without unlocking it: pause and resume, complete a set, choose its RIR, skip or confirm a rest, finish cardio and end a machine wait.

## What the user sees

Many phones show lock-screen notifications collapsed, so the collapsed row alone is enough to run a session (`CompactControls.kt`):

| Phase | Row shows | Main button | Pause |
|---|---|---|---|
| Work set without RIR | the five RIR values | tap one to choose it | yes |
| Set ready | exercise, set, load × reps | **Completar**, with the RIR (or "aproximación") that will be recorded | yes |
| Set without repetitions | the same | "Faltan las reps", not a button: they are entered in the expanded view | yes |
| Rest | countdown; when the exercise changes or cardio follows, also an icon and its name | **Saltar** | yes |
| Rest over | negative time, with the same icon and name | **OK** | yes |
| Machine wait | elapsed time | **Terminar espera** | yes |
| Cardio | countdown | **Terminar cardio** | yes |
| Paused | what was left, stopped | **Reanudar** | – |

- The expanded view keeps weight, reps, RIR and +10 s, and now offers **Pausar** in every running phase.
- **Editar última serie** and tapping the notification itself open the app, so Android asks for the PIN first. They are not needed to move the session forward.
- Demo sessions have no pause (the domain does not support it); their collapsed row keeps **Editar**.
- **Ajustes › Controles al bloquear** is on by default. When off, the notification is not shown on the lock screen at all (`VISIBILITY_SECRET`); it is unchanged when the phone is unlocked. The value is `lockScreenControls` in `app-settings-v1.json`; files and backups without it load as on.
- If the phone hides the notification, the row below the switch says so and opens the system setting. There is no dialog, badge or reminder.

## Android facts behind the design

- **Silent notifications are hidden on the lock screen by default.** SystemUI hides anything below `IMPORTANCE_DEFAULT` there unless the user turned on silent notifications ([`KeyguardNotificationVisibilityProvider`](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/packages/SystemUI/src/com/android/systemui/statusbar/notification/interruption/KeyguardNotificationVisibilityProvider.kt)). The previous LOW channel was therefore absent from a locked phone, not just collapsed.
- **An app cannot raise the importance of an existing channel** ([channels](https://developer.android.com/develop/ui/views/notifications/channels)). `workout_controls` replaces `workout_interactive`, which is deleted. It is `IMPORTANCE_DEFAULT` with no sound and no vibration, and the notification stays `setSilent(true)`. If the user had blocked the old channel, the new one is created blocked.
- **Collapsed custom views can be cut to 48 dp** ([custom notifications](https://developer.android.com/develop/ui/views/notifications/custom-notification)). The row is designed at 48 dp; the earlier 64 dp one lost part of its buttons.
- **Broadcast actions run while locked; actions that open an activity ask to unlock.** `setAuthenticationRequired` (API 31) is opt-in and is not used. The buttons are RemoteViews clicks with the same immutable broadcast PendingIntents as before.
- Standard notification actions were not used: they are hidden in the collapsed view, which is the case that matters here.

## Accidental and lost taps

- **Immediate double tap:** both taps carry the same revision, so the second is stale and the reducer ignores it.
- **Slower double tap:** the next step's button takes the same place, so the second tap would be valid and could skip the rest that just began. `DoubleTapGuard` ignores step and pause taps from the notification for 800 ms after one was applied. Weight, reps, RIR and +10 s are not limited. Ignored taps are logged as `double tap ignored`.
- **Lost taps:** the countdown used to be posted every second, and SystemUI rebuilt the buttons each time. The running clock is now a system `Chronometer`, so the notification is posted only when something else changes. `chronometerBase` keeps the reading equal to the app's; `Chronometer` rounds differently from Android 16 on.

## Verification

2026-12-22, API 36 emulator with a PIN, synthetic data:

- `LockScreenDeviceTest` runs a whole session (set, rest, second set, cardio) with pauses from the collapsed row while `isDeviceLocked` stays true; checks double taps 120 and 550 ms apart; the switch off; the channel; and the 48 dp row at font scale 1.3.
- By hand: rest over and its OK, machine wait, dark theme, expanded view, no repetitions, and an update over the previous version during a session.
- Lost taps with 80 ms presses during cardio: about 3 of 120 before the system clock (the two that were timed came about 200 ms after a repost), 0 of 80 after. The sample is small.
- `NotificationLatencyTest`: notification mean 421 ms and overlay 193 ms over 24 taps each, in line with [the earlier figures](NOTIFICATION_LATENCY.md).

Not checked: a physical phone, any Samsung device, and Android versions other than 16. From One UI 7, Samsung shows lock-screen notifications as icons only unless the user chooses cards; an app cannot read that choice, so on Samsung the row in Ajustes says how to change it.
