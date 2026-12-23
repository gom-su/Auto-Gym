package com.example.workoutpoc.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.example.workoutpoc.workoutApp

/**
 * What the phone does with the workout notification while locked, as far as an app can tell. [ALLOWED] is not a promise:
 * some manufacturers have settings of their own that apps cannot read, such as Samsung's icons-only style.
 */
enum class LockScreenNotices { ALLOWED, CHANNEL_HIDDEN, PHONE_HIDDEN }

/** A null flag is a setting this phone does not have or does not let apps read; it is never reported as hidden. */
internal fun lockScreenNotices(channelImportance: Int?, channelVisibility: Int?, showsNotifications: Boolean?,
                               showsSilent: Boolean?): LockScreenNotices = when {
    showsNotifications == false -> LockScreenNotices.PHONE_HIDDEN
    channelImportance == NotificationManager.IMPORTANCE_NONE -> LockScreenNotices.CHANNEL_HIDDEN
    channelVisibility == Notification.VISIBILITY_SECRET || channelVisibility == Notification.VISIBILITY_PRIVATE ->
        LockScreenNotices.CHANNEL_HIDDEN
    // The user made the channel silent, and this phone hides silent notifications while locked.
    channelImportance != null && channelImportance < NotificationManager.IMPORTANCE_DEFAULT && showsSilent == false ->
        LockScreenNotices.CHANNEL_HIDDEN
    else -> LockScreenNotices.ALLOWED
}

fun lockScreenNotices(context: Context): LockScreenNotices {
    context.workoutApp.notifications // creates the channel
    val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(WorkoutNotificationManager.CHANNEL)
    // Not public constants: absent on some phones, and a phone may refuse to read them.
    fun flag(name: String): Boolean? = try { Settings.Secure.getInt(context.contentResolver, name) != 0 }
        catch (_: Settings.SettingNotFoundException) { null } catch (_: SecurityException) { null }
    return lockScreenNotices(channel?.importance, channel?.lockscreenVisibility,
        flag("lock_screen_show_notifications"), flag("lock_screen_show_silent_notifications"))
}

/** The channel's own page when that is what hides it; otherwise the phone's notification settings, which hold the lock-screen ones. */
fun openLockScreenSettings(context: Context) {
    val app = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    val preferred = if (lockScreenNotices(context) == LockScreenNotices.CHANNEL_HIDDEN)
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, WorkoutNotificationManager.CHANNEL)
    else Intent("android.settings.NOTIFICATION_SETTINGS")
    try { context.startActivity(preferred) }
    catch (_: ActivityNotFoundException) { context.startActivity(app) }
    catch (_: SecurityException) { context.startActivity(app) }
}
