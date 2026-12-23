package com.example.workoutpoc.home

import com.example.workoutpoc.domain.WorkoutState
import com.example.workoutpoc.planning.*

/** The saved week Hoy is about: its place in the program and its days, in order, with their status. */
data class CurrentWeek(
    val program: TrainingProgram, val block: TrainingBlock, val week: WeekPlan,
    /** 1-based position of the week in the program (blocks in order, weeks in order), like plan week numbers. */
    val number: Int,
    /** Weeks in the active plan, when the program has one. */
    val planWeeks: Int?,
    val days: List<DayAdherence>,
    val deload: Boolean,
    /** The saved week after this one, if there is one. */
    val following: WeekPlan? = null
) {
    /** Days still waiting for a record, in order; closing the week declares them not performed. */
    val waiting: List<DayAdherence> get() = days.filter { it.waiting }
    /** The first day of the week, in order, with nothing recorded; null when every day has something. */
    val next: SessionPlan? get() = waiting.firstOrNull()?.day
    /** Closing this week ends the cycle: no week follows it in the plan. */
    val endsCycle: Boolean get() = following == null && planWeeks != null && number >= planWeeks
}

/** A day whose planned cardio is still to be recorded, with the week it belongs to. */
data class PendingCardio(val program: TrainingProgram, val week: WeekPlan, val day: DayAdherence)

/** What Hoy shows besides the session card. Every field is derived; nothing here is stored. */
data class HomeSummary(
    val program: TrainingProgram?,
    val week: CurrentWeek?,
    /** Every saved week is settled: the next week has to come from the agent (plan week number when known). */
    val weekToPlan: Int?,
    val outline: PlanOutline?,
    val cycleComplete: Boolean = false,
    /** The latest day that only lacks its cardio: of this week, or of the one just finished until the next has records. */
    val pendingCardio: PendingCardio? = null
) {
    val lastWeek get() = outline != null && week?.number == outline.weeks.size
    val cycleNotice: String? get() = when {
        cycleComplete -> "Terminaste el ciclo de ${outline!!.weeks.size} semanas. Genera un nuevo plan de 12 semanas con tu historial y mediciones corporales."
        lastWeek -> "Esta es la última semana de tu plan (${outline!!.weeks.size} de ${outline.weeks.size}). Al terminar, debes generar un nuevo plan de 12 semanas."
        else -> null
    }
}

object HomePlanner {
    /**
     * The program Hoy is about: the one with the active plan; without a plan, the program of the most recent planned
     * session; otherwise the most recently saved program.
     */
    fun currentProgram(programs: List<TrainingProgram>, active: List<PlanOutline>, sessions: List<WorkoutState>): TrainingProgram? {
        // A newly activated cycle has no program until week 1 is approved. Never fall back to the old cycle.
        active.firstOrNull()?.let { o -> return programs.find { it.id == o.programId } }
        val recent = sessions.filter { it.source != null }.maxByOrNull { it.startedAtMillis ?: 0L }?.source?.programId
        return programs.find { it.id == recent } ?: programs.lastOrNull()
    }

    /**
     * Days are trained in order. The current week is the last week with any record or not-performed mark, until it is
     * [settled][WeekAdherence.settled]; then it is the week after it. With nothing recorded yet, the first week.
     */
    fun summary(programs: List<TrainingProgram>, active: List<PlanOutline>, sessions: List<WorkoutState>,
                annotations: WeekAnnotations): HomeSummary {
        val program = currentProgram(programs, active, sessions)
        val outline = active.find { it.programId == (program?.id ?: it.programId) }
        if (program == null) return HomeSummary(null, null, if (outline != null) 1 else null, outline)
        val weeks = program.blocks.flatMap { b -> b.weeks.map { b to it } }
        if (weeks.isEmpty()) return HomeSummary(program, null, 1, outline)
        val byWeek = adherence(listOf(program), sessions, annotations).associateBy { it.week.id }
        val last = weeks.indexOfLast { (_, w) -> byWeek[w.id]?.days?.any { !it.waiting } == true }
        val index = if (last >= 0 && byWeek[weeks[last].second.id]?.settled == true) last + 1 else last.coerceAtLeast(0)
        val cardio = weeks.getOrNull(last)?.second?.let { week -> pendingCardio(program, week, byWeek[week.id]?.days.orEmpty()) }
        if (index >= weeks.size) {
            val complete = outline != null && weeks.size >= outline.weeks.size
            return HomeSummary(program, null, if (complete) null else weeks.size + 1, outline, complete, cardio)
        }
        val (block, week) = weeks[index]
        val planDeload = outline?.weeks?.find { it.number == index + 1 }?.deload == true
        return HomeSummary(program, CurrentWeek(program, block, week, index + 1, outline?.weeks?.size, byWeek[week.id]?.days.orEmpty(),
            planDeload || annotations.isDeload(program.id, week.id), weeks.getOrNull(index + 1)?.second), null, outline, pendingCardio = cardio)
    }

    /**
     * Only a day whose sets are all recorded and that has no cardio yet: a shorter one was a choice. Nothing in a week the
     * user closed by hand either: closing it says that what is missing will not be done.
     */
    private fun pendingCardio(program: TrainingProgram, week: WeekPlan, days: List<DayAdherence>): PendingCardio? =
        days.lastOrNull { it.status == DayStatus.PARTIAL && it.cardioRecordable && it.unrecordedSets == 0 && it.cardioMinutes == 0 }
            ?.takeIf { days.any { it.waiting } || days.none { it.status == DayStatus.NOT_PERFORMED && it.sessions == 0 } }
            ?.let { PendingCardio(program, week, it) }
}
