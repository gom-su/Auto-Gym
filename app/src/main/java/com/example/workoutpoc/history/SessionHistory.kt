package com.example.workoutpoc.history

import com.example.workoutpoc.data.activePlan
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.planning.DayStatus
import com.example.workoutpoc.planning.partialShortText
import com.example.workoutpoc.planning.partialText

/** One recorded set as shown in history, with its prescription context. */
data class HistorySet(val exercise: String, val number: Int, val unit: WeightUnit, val values: SetValues, val status: SetStatus,
                      val warmup: Boolean, val extra: Boolean, val notes: String?, val edited: Boolean,
                      val revisions: List<SetRevision> = emptyList(), val prescribedUnit: WeightUnit = unit,
                      /** Limits of the planned set, for correcting the record: load step and accepted maximums. */
                      val weightStepTenths: Int = 25, val maxWeightTenths: Int = 3000, val maxReps: Int = 30) {
    fun maxTenthsIn(unit: WeightUnit): Int = maxTenthsIn(unit, prescribedUnit, maxWeightTenths)
}

/**
 * Summary of one recorded session. Status uses the adherence categories: completed only when every prescribed set was
 * completed in a finished session; partial when some was or it is still running; not performed when nothing was.
 */
data class SessionSummary(
    val sessionId: String, val title: String, val startedAtMillis: Long?, val endedAtMillis: Long?, val activeMillis: Long?,
    val status: DayStatus, val inProgress: Boolean, val endedEarly: Boolean,
    val completedSets: Int, val omittedSets: Int, val unreachedSets: Int, val extraSets: Int, val warmupSets: Int,
    val cardio: List<CardioEntry>, val sets: List<HistorySet>, val demo: Boolean,
    val programId: String? = null, val programName: String? = null,
    val review: SessionReview? = null,
    /** Times item by item, for the past-session editor; null for the demo. */
    val times: SessionTimes? = null,
    /** What a partial session got done, for the status text: strength finished, cardio planned and cardio not done. */
    val strengthDone: Boolean = false, val cardioPlanned: Boolean = false, val cardioPending: Boolean = false
) {
    private val hasStrength get() = completedSets + omittedSets + unreachedSets > 0
    /** Full status, for the detail line: says which part is done and which is not. */
    val statusLabel: String get() = if (status == DayStatus.PARTIAL)
        partialText(hasStrength, inProgress, strengthDone, cardioPlanned, cardioPending)
    else status.label
    /** Short status for the list badge, so it does not squeeze the row title; the full text is in the detail line. */
    val badgeLabel: String get() = if (status == DayStatus.PARTIAL)
        partialShortText(hasStrength, inProgress, strengthDone, cardioPlanned, cardioPending)
    else status.label
}

fun summarize(s: WorkoutState, nowWallMillis: Long, nowElapsed: Long = 0, boot: Int = 0): SessionSummary {
    val plan = s.activePlan()
    val sets = s.records.map { r ->
        val p = plan[r.index]
        HistorySet(p.exercise, p.number, r.realUnit(p.unit), r.values, r.status,
            p.setType != SetType.WORK, p.extra, r.notes, r.editedAtMillis != null, r.revisions, p.unit,
            p.weightStepTenths, p.maxWeightTenths, p.maxReps)
    }
    val prescribed = plan.count { !it.extra }
    val completed = s.records.count { !plan[it.index].extra && it.status == SetStatus.COMPLETED }
    val omitted = s.records.count { !plan[it.index].extra && it.status == SetStatus.SKIPPED }
    val inProgress = s.phase.inProgress
    val status = when {
        s.phase == Phase.Completed && !s.endedEarly && completed == prescribed && s.plannedCardioComplete -> DayStatus.COMPLETED
        completed > 0 || inProgress || s.cardio.any { it.plannedCardioId != null } -> DayStatus.PARTIAL
        else -> DayStatus.NOT_PERFORMED
    }
    val title = s.source?.let { "${it.programName} · ${it.weekLabel} · ${it.dayName}" } ?: "Demo"
    return SessionSummary(s.sessionId, title, s.startedAtMillis, s.endedAtMillis,
        s.activeMillis(ClockSnapshot(nowElapsed, nowWallMillis, boot)), status, inProgress, s.endedEarly,
        completed, omitted, (prescribed - completed - omitted).coerceAtLeast(0),
        s.records.count { plan[it.index].extra && !plan[it.index].warmup && it.status == SetStatus.COMPLETED },
        s.records.count { plan[it.index].warmup && it.status == SetStatus.COMPLETED },
        s.cardio, sets, s.source == null, s.source?.programId, s.source?.programName, s.takeIf { it.source != null }?.review(),
        s.takeIf { it.source != null }?.sessionTimes(),
        strengthDone = prescribed > 0 && completed == prescribed && s.phase == Phase.Completed && !s.endedEarly,
        cardioPlanned = s.cardioPlan.isNotEmpty(), cardioPending = s.cardioPlan.isNotEmpty() && !s.plannedCardioComplete)
}

/** All sessions with at least one record or cardio entry, newest first; the current one is included if started. */
fun history(archived: List<WorkoutState>, current: WorkoutState, nowWallMillis: Long): List<SessionSummary> =
    recordedSessions(archived, current).map { summarize(it, nowWallMillis) }

/** Sessions with something recorded (or started), each once, newest first. */
fun recordedSessions(archived: List<WorkoutState>, current: WorkoutState): List<WorkoutState> =
    (archived + current).distinctBy { it.sessionId }
        .filter { it.records.isNotEmpty() || it.cardio.isNotEmpty() || (it.phase != Phase.Idle && it.startedAtMillis != null) }
        .sortedByDescending { s -> s.startedAtMillis ?: s.records.minOfOrNull { it.completedAtMillis } ?: 0L }

/** Programs present in [sessions] as (id, name), in first-seen order; the demo is listed with a null ID. */
fun programsIn(sessions: List<SessionSummary>): List<Pair<String?, String>> =
    sessions.map { it.programId to (it.programName ?: "Demo") }.distinctBy { it.first }

/** Totals shown above the list, computed only from what is listed. */
data class HistoryTotals(val sessions: Int, val completedSets: Int, val omittedSets: Int, val cardio: Int, val activeMillis: Long)

fun totals(sessions: List<SessionSummary>) = HistoryTotals(sessions.size, sessions.sumOf { it.completedSets + it.extraSets },
    sessions.sumOf { it.omittedSets }, sessions.sumOf { it.cardio.size }, sessions.sumOf { it.activeMillis ?: 0L })
