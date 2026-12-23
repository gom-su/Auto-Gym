package com.example.workoutpoc.timer

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit

/**
 * Why the phone will drop the vibration that ends a rest, as far as an app can tell; its text is what the person reads.
 * Silent mode is not here: alarms vibrate in it (see [RestHaptics]). No block is not a promise: the alarm vibration has
 * a setting of its own on some phones, and apps may not read it.
 */
enum class RestAlertBlock(val message: String) {
    NO_VIBRATOR("Este teléfono no puede vibrar. Mira la cuenta para saber cuándo termina el descanso."),
    VIBRATION_OFF("Tu teléfono tiene la vibración apagada: no te avisará al terminar el descanso."),
    DO_NOT_DISTURB("El modo No molestar silencia las alarmas: el fin del descanso no vibrará.")
}

/** A null flag is something this Android version does not tell apps; it is never reported as a block. */
internal fun restAlertBlock(hasVibrator: Boolean, vibrationOn: Boolean?, interruptionFilter: Int, alarmsAllowed: Boolean?): RestAlertBlock? = when {
    !hasVibrator -> RestAlertBlock.NO_VIBRATOR
    vibrationOn == false -> RestAlertBlock.VIBRATION_OFF
    interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE -> RestAlertBlock.DO_NOT_DISTURB
    interruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY && alarmsAllowed == false -> RestAlertBlock.DO_NOT_DISTURB
    else -> null
}

fun restAlertBlock(context: Context): RestAlertBlock? {
    val notifications = context.getSystemService(NotificationManager::class.java)
    return restAlertBlock(
        hasVibrator = context.phoneVibrator()?.hasVibrator() == true,
        // The phone's own switch from Android 13 on. Before, the same name held something else and alarms ignored it.
        vibrationOn = if (Build.VERSION.SDK_INT >= 33)
            ifTold { Settings.System.getInt(context.contentResolver, Settings.System.VIBRATE_ON, 1) != 0 } else null,
        interruptionFilter = notifications.currentInterruptionFilter,
        // The rules in force, with every active mode. Android 9 and 10 only give them to apps with Do Not Disturb access.
        alarmsAllowed = if (Build.VERSION.SDK_INT >= 30) ifTold { notifications.consolidatedNotificationPolicy.priorityCategories and
            NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS != 0 } else null)
}

/** A phone that refuses to answer must not stop the session. */
private fun ifTold(read: () -> Boolean): Boolean? = try { read() } catch (_: SecurityException) { null }

/**
 * Says it once: a block the person has read stays quiet until the phone could vibrate again or the reason changes.
 * It is about this phone, so it is kept apart from Ajustes and is not in the backup.
 */
internal class RestAlertNotice(private val read: () -> String?, private val write: (String?) -> Unit) {
    constructor(context: Context) : this(
        { context.preferences().getString(READ, null) }, { reason -> context.preferences().edit { putString(READ, reason) } })

    fun toShow(block: RestAlertBlock?): RestAlertBlock? {
        val known = read()
        if (block != null && block.name == known) return null
        if (known != null) write(null)
        return block
    }

    fun markRead(block: RestAlertBlock) = write(block.name)

    private companion object {
        const val READ = "read"
        fun Context.preferences() = getSharedPreferences("rest-alert", Context.MODE_PRIVATE)
    }
}

/** Where [block] is fixed: Do Not Disturb's own page, or the phone's sound and vibration settings, which hold both. */
fun openRestAlertSettings(context: Context, block: RestAlertBlock) {
    val sound = Intent(Settings.ACTION_SOUND_SETTINGS)
    val preferred = if (block == RestAlertBlock.DO_NOT_DISTURB) Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS) else sound
    for (intent in listOf(preferred, sound, Intent(Settings.ACTION_SETTINGS))) {
        try { context.startActivity(intent); return }
        catch (_: ActivityNotFoundException) { } catch (_: SecurityException) { }
    }
}
