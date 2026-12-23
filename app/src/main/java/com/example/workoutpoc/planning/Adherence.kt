package com.example.workoutpoc.planning

import com.example.workoutpoc.domain.Phase
import com.example.workoutpoc.domain.SetStatus
import com.example.workoutpoc.domain.SetType
import com.example.workoutpoc.domain.WorkoutState
import com.example.workoutpoc.domain.inProgress
import com.example.workoutpoc.domain.plannedCardioComplete
import com.example.workoutpoc.domain.measuredDurationMillis
import com.example.workoutpoc.domain.sessionMissingCardio
import java.util.Calendar
import java.util.TimeZone

/** The four reporting categories are never merged: "not performed" is a fact, "no record" is the absence of one. */
enum class DayStatus(val label: String) {
    COMPLETED("Completado"), PARTIAL("Parcial"), NOT_PERFORMED("No realizado"), NO_RECORD("Sin registro")
}

/**
 * Adherence of one planned day. Set counts refer to the day's prescribed sets in its most complete session:
 * completed, explicitly omitted, and never reached (no record). Extra work sets are counted apart.
 */
data class DayAdherence(
    val day: SessionPlan, val status: DayStatus, val prescribedSets: Int, val completedSets: Int, val omittedSets: Int,
    val unrecordedSets: Int, val extraSets: Int, val cardioMinutes: Int, val sessions: Int, val inProgress: Boolean,
    /** Strength finished in one session with every prescribed work set completed. */
    val strengthDone: Boolean = false,
    /** The day prescribes cardio, and it was not done (below the 95% threshold) in any session. */
    val cardioPending: Boolean = false,
    /** The day prescribes cardio at all. */
    val cardioPlanned: Boolean = false,
    /** Its pending cardio can be recorded without the timer: a cardio-only day, or a trained day that only lacks it. */
    val cardioRecordable: Boolean = false,
    /** When the session that cardio would complete started; null when it gets a session of its own. */
    val cardioSessionStart: Long? = null
) {
    /** Nothing recorded and not declared as not performed: the week still waits for this day. */
    val waiting: Boolean get() = status == DayStatus.NO_RECORD
    /** Label for a day that is not fully completed, saying which part is done and which is not. */
    val partialLabel: String get() = partialText(prescribedSets > 0, inProgress, strengthDone, cardioPlanned, cardioPending)
    /** [partialLabel] in two words at most, for the week strip on Hoy. */
    val partialShortLabel: String get() = partialShortText(prescribedSets > 0, inProgress, strengthDone, cardioPlanned, cardioPending)
}

/**
 * Whether one of [sessions] did the day's planned cardio (95% rule). A session that carries no planned cardio (strength
 * only, or recorded before the day had cardio) proves nothing, although its cardio check is vacuously true.
 */
fun cardioDoneIn(sessions: List<WorkoutState>): Boolean = sessions.any { it.cardioPlan.isNotEmpty() && it.plannedCardioComplete }

/** Short form of [partialText] for narrow places such as the week strip on Hoy. */
fun partialShortText(hasStrength: Boolean, inProgress: Boolean, strengthDone: Boolean, cardioPlanned: Boolean, cardioPending: Boolean): String = when {
    inProgress -> "En curso"
    strengthDone && cardioPending -> "Falta cardio"
    cardioPlanned && cardioPending && !hasStrength -> "Falta cardio"
    hasStrength && !strengthDone && cardioPlanned && !cardioPending -> "Falta fuerza"
    else -> "Parcial"
}

/** Text for a PARTIAL day or session: says which part (strength or cardio) is done and which is not. */
fun partialText(hasStrength: Boolean, inProgress: Boolean, strengthDone: Boolean, cardioPlanned: Boolean, cardioPending: Boolean): String = when {
    inProgress -> "En curso"
    strengthDone && cardioPending -> "Fuerza completada · Cardio sin completar"
    cardioPlanned && cardioPending && !hasStrength -> "Cardio sin completar"
    hasStrength && !strengthDone && cardioPlanned && !cardioPending -> "Cardio completado · Fuerza sin completar"
    else -> "Parcial"
}

/** One attempt at a saved week. Everything that plans ahead reads the current one; [earlier] keeps how the others went. */
data class WeekAdherence(val program: TrainingProgram, val week: WeekPlan, val days: List<DayAdherence>,
                         val measuredSessions: Int = 0, val averageSessionMillis: Long? = null,
                         /** From 1. */
                         val attempt: Int = 1,
                         /** The attempts before this one, oldest first; empty for a week that was never repeated. */
                         val earlier: List<WeekAdherence> = emptyList()) {
    fun count(status: DayStatus) = days.count { it.status == status }
    /** A repeat where nothing was trained yet: it can still be cancelled. */
    val cancellable: Boolean get() = attempt > 1 && days.all { it.sessions == 0 }
    /**
     * Nothing is left to wait for: every day has a record or was declared not performed, and no session is running. The
     * program moves on to the next week. Hoy and the next-week brief both read it here, so they never disagree.
     */
    val settled: Boolean get() = days.isNotEmpty() && days.none { it.waiting || it.inProgress }
}

/**
 * What the next-week brief needs to know about a program's weeks and the recorded results do not say: which are
 * [settled][WeekAdherence.settled] and which were repeated, with their current attempt.
 */
data class WeekProgress(val settled: Set<String> = emptySet(), val attempts: Map<String, Int> = emptyMap())

fun weekProgress(program: TrainingProgram?, sessions: List<WorkoutState>, annotations: WeekAnnotations): WeekProgress =
    adherence(listOfNotNull(program), sessions, annotations).let { weeks ->
        WeekProgress(weeks.filter { it.settled }.map { it.week.id }.toSet(), weeks.filter { it.attempt > 1 }.associate { it.week.id to it.attempt })
    }

/**
 * The attempt at a week the user is on. A recorded session counts even when its repeat is not among the annotations, so no
 * session ever belongs to an attempt that is not shown.
 */
fun currentAttempt(programId: String, weekId: String, sessions: List<WorkoutState>, annotations: WeekAnnotations): Int = maxOf(
    annotations.attempts(programId, weekId),
    sessions.maxOfOrNull { s -> s.source?.takeIf { it.programId == programId && it.weekId == weekId && s.startedAtMillis != null }?.attempt ?: 1 } ?: 1)

private data class DayKey(val programId: String, val weekId: String, val dayId: String, val attempt: Int)

/**
 * Computes adherence for every saved week, one entry each: its current attempt, with the earlier ones inside. Only the
 * sessions and marks of an attempt count for it. A day is COMPLETED when a finished session completed every prescribed
 * set; PARTIAL when some prescribed set was completed (or a session is still in progress); NOT_PERFORMED when the
 * user declared it or its sessions completed nothing; NO_RECORD when nothing at all exists for it.
 */
fun adherence(programs: List<TrainingProgram>, sessions: List<WorkoutState>, annotations: WeekAnnotations): List<WeekAdherence> {
    val byDay = sessions.filter { it.source != null && it.startedAtMillis != null }.distinctBy { it.sessionId }
        .groupBy { DayKey(it.source!!.programId, it.source.weekId, it.source.dayId, it.source.attempt) }
    fun attempt(program: TrainingProgram, week: WeekPlan, number: Int, earlier: List<WeekAdherence>): WeekAdherence {
        val durations = week.days.flatMap { day -> byDay[DayKey(program.id, week.id, day.id, number)].orEmpty() }
            .mapNotNull { it.measuredDurationMillis }
        return WeekAdherence(program, week, week.days.map { day ->
            val list = byDay[DayKey(program.id, week.id, day.id, number)].orEmpty()
            val prescriptions = day.exercises.flatMap { it.sets }
            val prescribed = prescriptions.count { it.kind == SetKind.WORK }
            // Older session snapshots did not preserve the kind of prescribed warm-ups or approaches.
            val nonWorkIds = prescriptions.filter { it.kind != SetKind.WORK }.map { it.id }.toSet()
            fun workRecords(s: WorkoutState, status: SetStatus) = s.records.count { record ->
                val set = s.plan[record.index]
                record.status == status && !set.extra && set.setType == SetType.WORK && set.prescriptionId !in nonWorkIds
            }
            fun completed(s: WorkoutState) = workRecords(s, SetStatus.COMPLETED)
            val best = list.maxByOrNull { completed(it) }
            val done = best?.let(::completed) ?: 0
            val omitted = best?.let { workRecords(it, SetStatus.SKIPPED) } ?: 0
            val inProgress = list.any { it.phase.inProgress }
            val fullyDone = list.any { s ->
                val hasWorkOrPlannedCardio = prescribed > 0 || (day.cardio != null && s.cardioPlan.isNotEmpty())
                hasWorkOrPlannedCardio && s.phase == Phase.Completed && !s.endedEarly &&
                    completed(s) == prescribed && s.plannedCardioComplete
            }
            val status = when {
                fullyDone -> DayStatus.COMPLETED
                done > 0 || inProgress || list.any { s -> s.cardio.any { it.plannedCardioId != null } } -> DayStatus.PARTIAL
                list.isNotEmpty() -> DayStatus.NOT_PERFORMED
                annotations.isNotPerformed(program.id, week.id, day.id, number) -> DayStatus.NOT_PERFORMED
                else -> DayStatus.NO_RECORD
            }
            val strengthDone = prescribed > 0 && list.any { s -> s.phase == Phase.Completed && !s.endedEarly && completed(s) == prescribed }
            val cardioPlanned = day.cardio != null
            val cardioDone = cardioDoneIn(list)
            val cardioPending = cardioPlanned && !cardioDone
            val missingCardio = if (cardioPending && !inProgress) sessionMissingCardio(list) else null
            DayAdherence(day, status, prescribed, done, omitted, (prescribed - done - omitted).coerceAtLeast(0),
                best?.records?.count { best.plan[it.index].extra && it.status == SetStatus.COMPLETED } ?: 0,
                list.sumOf { s -> s.cardio.sumOf { it.durationSeconds ?: 0 } } / 60, list.size, inProgress,
                strengthDone = strengthDone, cardioPlanned = cardioPlanned, cardioPending = cardioPending,
                cardioRecordable = cardioPending && !inProgress && (day.exercises.isEmpty() || missingCardio != null),
                cardioSessionStart = missingCardio?.startedAtMillis)
        }, durations.size, durations.takeIf { it.isNotEmpty() }?.let { it.sum() / it.size }, number, earlier)
    }
    return programs.flatMap { program -> program.blocks.flatMap { it.weeks }.map { week ->
        val current = currentAttempt(program.id, week.id, sessions, annotations)
        attempt(program, week, current, (1 until current).map { attempt(program, week, it, emptyList()) })
    } }
}

/** Progress toward the weekly goals in the calendar week (Monday start) containing [nowMillis]. */
data class GoalProgress(val sessions: Int, val sessionsGoal: Int?, val cardioMinutes: Int, val cardioGoal: Int?, val weekStartMillis: Long)

fun goalProgress(sessions: List<WorkoutState>, goals: Goals, nowMillis: Long, zone: TimeZone = TimeZone.getDefault()): GoalProgress {
    val cal = Calendar.getInstance(zone).apply {
        timeInMillis = nowMillis; firstDayOfWeek = Calendar.MONDAY
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        while (get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY) add(Calendar.DAY_OF_MONTH, -1)
    }
    val start = cal.timeInMillis
    val end = cal.apply { add(Calendar.DAY_OF_MONTH, 7) }.timeInMillis
    val inWeek = sessions.distinctBy { it.sessionId }.filter { s -> s.startedAtMillis?.let { it in start until end } == true }
    val trained = inWeek.count { s -> s.records.any { it.status == SetStatus.COMPLETED } ||
        s.cardio.any { it.plannedCardioId != null && (it.durationSeconds ?: 0) > 0 } }
    val cardio = inWeek.sumOf { s -> s.cardio.sumOf { it.durationSeconds ?: 0 } } / 60
    return GoalProgress(trained, goals.sessionsPerWeek, cardio, goals.cardioMinutesPerWeek, start)
}
