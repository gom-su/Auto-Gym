package com.example.workoutpoc.domain

/** What recording cardio without the timer changed, so it can be undone. [previous] is null when the session is new. */
data class CardioReceipt(val saved: WorkoutState, val previous: WorkoutState?)

/**
 * The finished session that a day's pending cardio belongs to: one of the day's [sessions] whose planned cardio is still
 * not done and, when it had strength, with some set completed. The one with most completed sets wins, then the latest.
 * Null when the day has no such session.
 */
fun sessionMissingCardio(sessions: List<WorkoutState>): WorkoutState? {
    fun completed(s: WorkoutState) = s.records.count { it.status == SetStatus.COMPLETED && !s.plan[it.index].extra }
    return sessions.filter { s ->
        s.phase == Phase.Completed && s.cardioPlan.isNotEmpty() && !s.plannedCardioComplete && (s.plan.isEmpty() || completed(s) > 0)
    }.maxWithOrNull(compareBy({ completed(it) }, { it.startedAtMillis ?: 0L }))
}

/**
 * The session of a cardio-only day done without the timer. It says when and how long, as entered: with no end and no
 * timeline, nothing in it looks measured.
 */
fun cardioSession(source: SessionSource, step: PlannedCardio, seconds: Int, atMillis: Long, sessionId: String): WorkoutState =
    WorkoutState(sessionId = sessionId, phase = Phase.Completed, source = source, startedAtMillis = atMillis,
        cardioPlan = listOf(step)).withCardioDone(seconds, atMillis)

/**
 * Fills the planned cardio step this finished session was missing with the [seconds] the user did, by the same 95% rule
 * as the timer. A shorter entry of that step is replaced and marked as edited. The recorded sets, the end and the measured
 * times stay as they were.
 */
fun WorkoutState.withCardioDone(seconds: Int, nowMillis: Long): WorkoutState {
    if (seconds < 1) throw WorkoutEditException("Indica cuántos minutos hiciste.")
    fun entryOf(step: PlannedCardio) = cardio.find { it.plannedCardioId == step.stepId }
    val step = cardioPlan.firstOrNull { !cardioIsDone(entryOf(it)?.durationSeconds, it.plannedSeconds) } ?: return this
    val recorded = entryOf(step)
    val entry = (recorded ?: CardioEntry(id = newCardioId(), modality = step.modality, durationSeconds = null, distanceTenths = null,
        distanceUnit = null, notes = null, recordedAtMillis = nowMillis, plannedCardioId = step.stepId))
        .copy(durationSeconds = seconds, partial = !cardioIsDone(seconds, step.plannedSeconds), withoutTimer = true,
            editedAtMillis = nowMillis.takeIf { recorded != null })
    validateCardio(entry)
    val next = copy(cardio = if (recorded == null) cardio + entry else cardio.map { if (it.id == recorded.id) entry else it },
        revision = revision + 1)
    // A session closed at its cardio step ended early only because of it: with every step recorded, nothing is left out.
    return if (next.endedEarly && next.records.size == next.plan.size && next.plannedCardioComplete) next.copy(endedEarly = false) else next
}

/** An ID no cardio entry of this session uses. */
internal fun WorkoutState.newCardioId(): String =
    generateSequence(revision) { it + 1 }.map { "cardio-$it" }.first { id -> cardio.none { it.id == id } }
