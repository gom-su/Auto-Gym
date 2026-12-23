package com.example.workoutpoc.timer

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.RequiresApi
import com.example.workoutpoc.domain.ClockSnapshot
import com.example.workoutpoc.domain.Phase
import com.example.workoutpoc.domain.WorkoutState
import com.example.workoutpoc.domain.openRestSegment
import com.example.workoutpoc.domain.restSignedBalance
import com.example.workoutpoc.presentation.isWaiting

/** Vibrates from the end of a rest until the person continues. What can still silence it: [RestAlertBlock]. */
internal class RestHaptics(private val context: Context) {
    private val vibrator = context.phoneVibrator()
    private var activeRest: Pair<String, String>? = null

    @Suppress("DEPRECATION")
    fun update(state: WorkoutState) {
        val next = state.restToAnnounce(clockSnapshot(context))
        if (next == activeRest) return
        stop()
        if (next == null || vibrator?.hasVibrator() != true) return
        activeRest = next
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 220, 1800), 0)
        if (Build.VERSION.SDK_INT >= 33) vibrator.vibrate(effect, restVibrationAttributes())
        else vibrator.vibrate(effect, restAudioAttributes())
    }

    fun stop() {
        if (activeRest != null) vibrator?.cancel()
        activeRest = null
    }
}

/** The session and rest that are over and wait for the person; null while resting, paused, waiting for a machine or done. */
internal fun WorkoutState.restToAnnounce(now: ClockSnapshot): Pair<String, String>? {
    val expired = phase == Phase.Resting && paused == null && !isWaiting(now) && (restSignedBalance(now) ?: 1) <= 0
    return openRestSegment?.takeIf { expired }?.let { sessionId to it.id }
}

/**
 * An alarm, as on the watch: the person started this countdown and waits for its end. In silent mode and in the usual
 * Do Not Disturb, Android drops the vibrations of notifications and lets those of alarms through (docs/REST_ALERT.md).
 */
@RequiresApi(33)
internal fun restVibrationAttributes(): VibrationAttributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)

/** The same for Android 8 to 12, where a vibration's usage is given as audio attributes. It plays no sound. */
internal fun restAudioAttributes(): AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()

@Suppress("DEPRECATION")
internal fun Context.phoneVibrator(): Vibrator? = if (Build.VERSION.SDK_INT >= 31)
    getSystemService(VibratorManager::class.java)?.defaultVibrator
else getSystemService(Vibrator::class.java)
