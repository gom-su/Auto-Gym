package com.example.workoutpoc.notification

import android.os.Build
import com.example.workoutpoc.data.activePlan
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.presentation.surfaceLabel
import com.example.workoutpoc.presentation.surfaceTimer
import com.example.workoutpoc.wearprotocol.PanelTimer
import com.example.workoutpoc.wearprotocol.TimerKind

/**
 * What the collapsed notification offers. On a locked phone it is often all there is, so every running phase has its
 * next step and pause in it, and a work set without its RIR asks for the RIR instead of showing a button that cannot work.
 */
internal data class CompactControls(
    val title: String,
    val detail: String? = null,
    /** Null while something is missing that only the expanded view can enter; [primaryText] then says what. */
    val primary: WorkoutEvent?,
    val primaryText: String,
    val chooseRir: Boolean = false,
    /** Demo sessions cannot be paused; a paused one offers Reanudar as its primary. */
    val pause: Boolean,
)

internal fun WorkoutState.compactControls(now: ClockSnapshot): CompactControls {
    val step = activePlan().getOrNull(index)
    val pause = source != null && paused == null
    val timer = surfaceTimer(now)
    return when {
        paused != null -> CompactControls("Sesión en pausa", step?.exercise.takeIf { timer == null },
            WorkoutEvent.ResumeSession, "Reanudar", pause = false)
        timer?.waiting == true -> CompactControls("Espera", null, WorkoutEvent.EndMachineWait, "Terminar espera", pause = pause)
        phase == Phase.ActiveCardio -> CompactControls(currentCardio?.modality ?: "Cardio", null,
            WorkoutEvent.FinishCardio, "Terminar cardio", pause = pause)
        phase == Phase.Resting ->
            if (restNeedsOk(now)) CompactControls("Descanso", null, WorkoutEvent.ConfirmRest, "OK", pause = pause)
            else CompactControls("Descanso", null, WorkoutEvent.SkipRest, "Saltar", pause = pause)
        else -> {
            val work = step?.setType == SetType.WORK
            val rirMissing = work && values.rir !in 0..4
            val load = loadLabel(values.weightTenths, step?.unit ?: WeightUnit.KG)
            CompactControls(
                title = step?.exercise.orEmpty(),
                detail = step?.let { "${it.number}/${it.total} · $load" + if (values.reps > 0) " × ${values.reps}" else "" },
                primary = WorkoutEvent.CompleteSet.takeIf { values.reps > 0 && !rirMissing },
                primaryText = when {
                    values.reps <= 0 -> "Faltan las reps"
                    rirMissing -> "Selecciona el RIR"
                    // The second line says what is about to be recorded: the RIR, or that the set is not a work set.
                    work -> "Completar\nRIR ${rirLabel(values.rir)}"
                    else -> "Completar\n" + step?.setType?.surfaceLabel()?.lowercase().orEmpty()
                },
                chooseRir = values.reps > 0 && rirMissing,
                pause = pause,
            )
        }
    }
}

/** A planned rest that reached its objective waits for OK; the demo's rest ends by itself. */
internal fun WorkoutState.restNeedsOk(now: ClockSnapshot): Boolean =
    source != null && (restSignedBalance(now) ?: rest?.signedRemainingMillis(now))?.let { it <= 0 } == true

/**
 * Base for a system Chronometer that reads the same as `counterText`: a countdown shows whole seconds left and turns
 * negative after a full second, a wait counts whole seconds up. Chronometer truncates until Android 15 and rounds from 16.
 */
internal fun chronometerBase(timer: PanelTimer, nowElapsedMillis: Long, sdk: Int = Build.VERSION.SDK_INT): Long = when {
    timer.kind == TimerKind.WAIT -> nowElapsedMillis - timer.millis + if (sdk >= 36) 500 else 0
    sdk >= 36 -> nowElapsedMillis + timer.millis + 998
    else -> nowElapsedMillis + timer.millis + if (timer.millis > 0) 999 else 0
}

/**
 * Drops the second tap of a double tap that arrives once the notification has already redrawn. Stale taps carry an old
 * revision and are ignored by the reducer, but the next step's button takes the same place on screen, so a slightly
 * later tap would be valid: it would skip the rest that just began, or finish the cardio that just started.
 */
internal class DoubleTapGuard(private val windowMillis: Long = 800) {
    private var steppedAt: Long? = null

    fun accepts(event: WorkoutEvent, atMillis: Long): Boolean =
        event !in steps || steppedAt.let { it == null || atMillis - it !in 0 until windowMillis }

    /** Only a tap that changed the session counts, so a tap on an outdated button never blocks the next one. */
    fun applied(event: WorkoutEvent, atMillis: Long) { if (event in steps) steppedAt = atMillis }

    private companion object {
        val steps = setOf(WorkoutEvent.CompleteSet, WorkoutEvent.SkipRest, WorkoutEvent.ConfirmRest, WorkoutEvent.FinishCardio,
            WorkoutEvent.EndMachineWait, WorkoutEvent.PauseSession, WorkoutEvent.ResumeSession)
    }
}
