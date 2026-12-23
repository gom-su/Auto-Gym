package com.example.workoutpoc.presentation

import com.example.workoutpoc.catalog.CatalogExercise
import com.example.workoutpoc.catalog.Equipment
import com.example.workoutpoc.data.activePlan
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.wearprotocol.PanelTimer
import com.example.workoutpoc.wearprotocol.TimerKind
import com.example.workoutpoc.wearprotocol.panelCounterText

/** Shared text and rounding for app, RemoteViews and the floating window. No surface owns time. */
fun counterText(millis: Long, countdown: Boolean = false): String = panelCounterText(millis, countdown)

fun SetType.surfaceLabel(): String = when (this) {
    SetType.WORK -> "Trabajo"
    SetType.WARMUP -> "Calentamiento"
    SetType.APPROACH -> "Aproximación"
}

data class RecordEditorRequest(val sessionId: String, val index: Int)

fun WorkoutState.completionHint(): String? = when {
    paused != null -> "Sesión en pausa"
    runningWait != null -> "Termina la espera"
    values.reps <= 0 -> "Registra al menos 1 repetición"
    activePlan().getOrNull(index)?.setType == SetType.WORK && values.rir !in 0..4 -> "Selecciona el RIR"
    else -> null
}

/** Includes the interval before a delayed reconciliation, so every surface switches at the deadline. */
fun WorkoutState.isWaiting(now: ClockSnapshot): Boolean = runningWait != null || openMachineWait?.pending?.let {
    val at = paused?.let { p -> ClockSnapshot(p.elapsedMillis, p.wallMillis, p.bootCount) } ?: now
    it.signedRemainingMillis(at) <= 0
} == true

data class SurfaceTimer(val label: String, val text: String, val waiting: Boolean)

internal fun WorkoutState.panelTimer(now: ClockSnapshot): PanelTimer? {
    val at = paused?.let { ClockSnapshot(it.elapsedMillis, it.wallMillis, it.bootCount) } ?: now
    if (isWaiting(now)) {
        val wait = openMachineWait ?: return null
        val duration = wait.durationMillis(at) ?: wait.pending?.asMark()?.elapsedSince(at) ?: 0
        return PanelTimer(duration, TimerKind.WAIT, paused == null)
    }
    if (phase == Phase.Resting) {
        val balance = restSignedBalance(now) ?: rest?.signedRemainingMillis(at) ?: 0
        return PanelTimer(balance, TimerKind.REST, paused == null)
    }
    return cardioRemainingMillis(now)?.let { PanelTimer(it, TimerKind.CARDIO, paused == null && it > 0) }
}

fun WorkoutState.surfaceTimer(now: ClockSnapshot): SurfaceTimer? = panelTimer(now)?.let {
    when (it.kind) {
        TimerKind.WAIT -> SurfaceTimer("Espera por máquina", counterText(it.millis), true)
        TimerKind.REST -> SurfaceTimer("Descanso", counterText(it.millis, countdown = true), false)
        TimerKind.CARDIO -> SurfaceTimer("Cardio · tiempo restante", counterText(it.millis, countdown = true), false)
    }
}

/**
 * How the next step differs from the one just done. The surfaces give each level its own look, so that another exercise
 * is recognized without reading and a set that repeats stays quiet (docs/DESIGN_SYSTEM.md).
 */
enum class StepChange {
    NONE, VALUES, EXERCISE, CARDIO;

    /** Something else to go and prepare, not another number on the same bar. */
    val isNewStep: Boolean get() = this == EXERCISE || this == CARDIO
}

/** A load or repetitions as shown, with the difference from the last set of the same exercise when there is one. */
data class StepValue(val text: String, val delta: String? = null, val spokenDelta: String? = null)

/** What comes next (during the rest) or what is different in the set on screen. Every surface takes its words from here. */
data class SeriesNotice(
    val upcoming: Boolean,
    val change: StepChange,
    /** The exercise, or the kind of cardio. */
    val name: String,
    /** "Trabajo 2/3"; null for cardio. */
    val position: String? = null,
    val load: StepValue? = null,
    val reps: StepValue? = null,
    val duration: String? = null,
    /** Equipment and setup of another exercise, in the order they are prepared. Empty while the exercise stays the same. */
    val preparation: List<String> = emptyList(),
) {
    val label: String get() = when {
        change == StepChange.CARDIO -> "Cambia a cardio"
        change == StepChange.EXERCISE -> if (upcoming) "Cambia el ejercicio" else "Otro ejercicio"
        else -> if (upcoming) "Siguiente" else "Ahora"
    }
    /** What to do, without differences: "45 kg total · 10 reps", or the duration of the cardio. */
    val target: String get() = listOfNotNull(load?.text, reps?.text, duration).joinToString(" · ")
    val preparationText: String? get() = preparation.joinToString(" · ").ifEmpty { null }

    /** Plain text for whoever cannot tell the levels apart, such as an older watch. */
    val text: String get() = listOfNotNull(
        "$label: " + if (change.isNewStep) name else position.orEmpty(),
        listOfNotNull(position.takeIf { change.isNewStep }, load?.withDelta(), reps?.withDelta(), duration).joinToString(" · "),
        preparationText,
    ).joinToString("\n")

    /** One sentence for screen readers, with the differences in words. */
    val spoken: String get() {
        val set = position?.replace("/", " de ")
        return (listOfNotNull("$label: " + if (change.isNewStep) name else set.orEmpty(), set.takeIf { change.isNewStep },
            load?.spoken(), reps?.spoken(), duration) + preparation).joinToString(". ")
    }

    private fun StepValue.withDelta() = if (delta == null) text else "$text ($delta)"
    private fun StepValue.spoken() = if (spokenDelta == null) text else "$text, $spokenDelta"
}

private fun basisLabel(basis: String?): String? = when (basis) {
    "PER_HAND" -> "por mano"; "PER_SIDE" -> "por lado"; "TOTAL" -> "total"; else -> null
}

private fun equipmentLabel(equipment: Equipment): String = when (equipment) {
    Equipment.BARBELL -> "Barra"; Equipment.DUMBBELL -> "Mancuernas"; Equipment.MACHINE -> "Máquina"
    Equipment.CABLE -> "Polea"; Equipment.BODYWEIGHT -> "Peso corporal"; Equipment.KETTLEBELL -> "Kettlebell"
    Equipment.BAND -> "Banda"; Equipment.OTHER -> "Otro equipo"
}

private fun signed(difference: Int, amount: String): String = (if (difference > 0) "+" else "−") + amount

/** Loads in another unit or basis are not comparable: the notice names the new one instead of subtracting. */
private fun loadValue(target: PlannedSet, tenths: Int, before: SetValues?, beforeUnit: WeightUnit?, beforeBasis: String?): StepValue {
    if (!target.loadPrescribed && tenths == 0) return StepValue("carga sin indicar")
    val text = listOfNotNull(loadLabel(tenths, target.unit), basisLabel(target.basis)).joinToString(" ")
    if (before == null) return StepValue(text)
    if (beforeUnit != target.unit) {
        val unit = when (target.unit) { WeightUnit.KG -> "ahora en kg"; WeightUnit.LB -> "ahora en lb"; else -> "otra medida" }
        return StepValue(text, unit, unit)
    }
    if (beforeBasis != target.basis) return basisLabel(target.basis).let { basis ->
        if (basis == null) StepValue(text) else StepValue(text, "ahora $basis", "ahora $basis")
    }
    val difference = tenths - before.weightTenths
    if (difference == 0) return StepValue(text)
    val size = kotlin.math.abs(difference)
    val amount = when (target.unit) {
        WeightUnit.MACHINE_SETTING -> "${weightLabel(size)} ${if (size == 10) "posición" else "posiciones"}"
        WeightUnit.LB -> "${weightLabel(size)} lb"
        // Bodyweight loads are the kilograms added to it.
        WeightUnit.KG, WeightUnit.BODYWEIGHT -> "${weightLabel(size)} kg"
    }
    return StepValue(text, signed(difference, amount), "$amount ${if (difference > 0) "más" else "menos"} que la serie anterior")
}

private fun repsValue(reps: Int, before: Int?): StepValue {
    if (reps <= 0) return StepValue("reps sin indicar")
    val difference = if (before == null || before <= 0) 0 else reps - before
    if (difference == 0) return StepValue("$reps reps")
    val size = kotlin.math.abs(difference)
    return StepValue("$reps reps", signed(difference, "$size ${if (size == 1) "rep" else "reps"}"),
        "$size ${if (size == 1) "repetición" else "repeticiones"} ${if (difference > 0) "más" else "menos"} que la serie anterior")
}

/**
 * During the rest, what comes next. On a set, only what makes it different from the previous one: null when nothing does,
 * and in the first set of the session. It depends on the session alone, so it stays the same while the clocks run.
 */
fun WorkoutState.seriesNotice(catalog: List<CatalogExercise> = emptyList()): SeriesNotice? {
    val plan = activePlan()
    val resting = phase == Phase.Resting
    if (!resting && phase != Phase.ActiveSet) return null
    val targetIndex = if (resting) index + 1 else index
    if (resting) nextCardio(plan, targetIndex)?.let {
        val duration = if (it.plannedSeconds % 60 == 0) "${it.plannedSeconds / 60} min" else counterText(it.plannedSeconds * 1000L)
        return SeriesNotice(true, StepChange.CARDIO, it.modality, duration = duration)
    }
    val target = plan.getOrNull(targetIndex) ?: return null
    val previous = plan.getOrNull(targetIndex - 1) ?: return null
    val proposed = if (resting) followingSetValues(previous, target) else values
    fun PlannedSet.isTarget() = exerciseId == target.exerciseId && exercise == target.exercise
    val position = "${target.setType.surfaceLabel()} ${target.number}/${target.total}"
    if (!previous.isTarget()) {
        // Another exercise has its own loads, so they are not compared with the previous one's.
        val entry = catalog.firstOrNull { it.id == target.exerciseId }
        return SeriesNotice(resting, StepChange.EXERCISE, target.exercise, position,
            loadValue(target, proposed.weightTenths, null, null, null), repsValue(proposed.reps, null),
            preparation = listOfNotNull(entry?.equipment?.let(::equipmentLabel), entry?.variant, entry?.setup).filter { it.isNotBlank() })
    }
    val last = records.lastOrNull { it.index < targetIndex && it.status == SetStatus.COMPLETED && plan.getOrNull(it.index)?.isTarget() == true }
    val lastPlanned = last?.let { plan[it.index] }
    val load = loadValue(target, proposed.weightTenths, last?.values, lastPlanned?.let { last.realUnit(it.unit) }, lastPlanned?.basis)
    val reps = repsValue(proposed.reps, last?.values?.reps)
    val change = if (load.delta != null || reps.delta != null) StepChange.VALUES else StepChange.NONE
    if (!resting && change == StepChange.NONE) return null
    return SeriesNotice(resting, change, target.exercise, position, load, reps)
}
