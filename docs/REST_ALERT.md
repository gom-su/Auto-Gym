# The end of a rest

When a planned rest reaches zero the phone vibrates (220 ms every 2 s) until the person continues. It stops at once with **OK**, a pause, a machine wait or the end of the session, on any surface. There is no sound.

The vibration is asked for as an **alarm** (`timer/RestHaptics.kt`), like the watch app does: the person started the countdown and waits for its end. It used to be a notification vibration, which Android drops in silent mode and in Do Not Disturb.

## When the phone vibrates

| Phone | Before (notification) | Now (alarm) | The app says it |
|---|---|---|---|
| Normal or vibrate | yes | yes | – |
| Silent | **no** | yes | – |
| Do Not Disturb, priority only (the usual one) | **no** | yes | – |
| Do Not Disturb, alarms only | **no** | yes | – |
| Do Not Disturb that silences alarms, or total silence | no | no | yes |
| Vibration turned off (Android 13+) | no | no | yes |
| No vibrator | no | no | yes |
| Only the *alarm* vibration turned off | – | no | **cannot be known** |

Every row but "No vibrator" was read from the system's record on the API 36 emulator (see [Verification](#verification)).

## The notice

`RestAlertBlock` decides whether the phone will drop the vibration. If so, the session screen shows a warning with **Abrir ajustes** (Do Not Disturb, or sound and vibration) and **Entendido**. It is checked when the session, a set or a rest starts, and on coming back to the app or closing the quick settings.

It is said once. **Entendido** hides it for later rests and sessions, until the phone could vibrate again or the reason changes. That is remembered on the phone, not in Ajustes or the backup, because it is about this phone. The floating panel and the notification do not repeat it.

## Android facts behind it

- **Usage.** Background apps need the ringtone, notification or alarm usage to vibrate ([`Vibrator`](https://developer.android.com/reference/android/os/Vibrator)). Android 13+ takes it as `VibrationAttributes`, earlier versions as `AudioAttributes`; both ask for an alarm.
- **Silent mode** only drops ringtone and notification vibrations ([`VibrationSettings`](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/vibrator/VibrationSettings.java)). In Android's own code, notifications are included since Android 13.
- **Do Not Disturb.** Total silence mutes all vibrations ([`INTERRUPTION_FILTER_NONE`](https://developer.android.com/reference/android/app/NotificationManager#INTERRUPTION_FILTER_NONE)). Priority mode lets alarms through if its rules allow them, which is the default. Those rules are readable since Android 11 (`getConsolidatedNotificationPolicy`), without any permission.
- **Vibration switch.** Since Android 13, `Settings.System.VIBRATE_ON` turns off every vibration but the accessibility ones. It is a public constant, although its reference text still describes the older use. Before, Android's own code has no switch that affects alarms.
- An app cannot ask whether a vibration was played: `vibrate()` returns nothing, and `FLAG_BYPASS_INTERRUPTION_POLICY` is only for privileged apps.

## What the app cannot know

It says nothing in these cases rather than guess:

- **Only the alarm vibration is off** (Settings › Vibration). Android refuses to let apps read `alarm_vibration_intensity`.
- **Android 9 and 10 with a priority mode that excludes alarms.** Its rules need Do Not Disturb access, which the app does not ask for.
- **Battery saver on Android 8** can drop every vibration except ringtones, depending on the manufacturer.
- **Manufacturer settings**, such as Samsung's vibration intensity, that Android does not define.

## Limits

- Turning the screen off with the power button while it vibrates silences it, like any app's vibration; the rest stays open and it does not start again. With the screen already off, it vibrates.
- An incoming call takes the vibrator over, and the rest's vibration does not come back after it.
- There is no wake lock or exact alarm: on a sleeping phone the vibration can come late (see the [README](../README.md#experiment-limitations)).

## Verification

2026-12-23, API 36 emulator, synthetic data, reading the status of each vibration from `dumpsys vibrator_manager`:

- The previous build in silent mode, in both Do Not Disturb modes that allow alarms and in total silence: `ignored_for_ringer_mode` or `ignored_app_ops`.
- The current build: every row of the table except "No vibrator", continuing with **OK** each time.
- `RestAlertDeviceTest`, 7 of 7 in two runs in a row: ringer modes, Do Not Disturb modes, the screen off, every way to stop it, the notice said once, the unreadable alarm setting, and the request used before Android 13 (sent to the same Android 16 phone).
- By hand: the notice in light and dark themes and with font scale 1.3, both settings pages it opens, the power button and an incoming call.

Not checked: a physical phone, any Samsung device, and Android versions other than 16.
