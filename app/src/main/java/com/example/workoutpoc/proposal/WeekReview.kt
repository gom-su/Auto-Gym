package com.example.workoutpoc.proposal

import com.example.workoutpoc.domain.SessionComment
import com.example.workoutpoc.planning.ExercisePrescription
import com.example.workoutpoc.planning.SessionPlan
import com.example.workoutpoc.planning.TrainingProgram
import com.example.workoutpoc.planning.WeekPlan

/** Name and week of a saved day, so a comment written while training it can be shown on the day that continues it. */
data class SavedDay(val name: String, val weekName: String)

/** Names of what is already in the user's programs, by identifier. */
data class SavedNames(val days: Map<String, SavedDay> = emptyMap(), val exercises: Map<String, String> = emptyMap(), val weeks: Map<String, String> = emptyMap()) {
    companion object {
        fun of(programs: List<TrainingProgram>): SavedNames {
            val weeks = programs.flatMap { p -> p.blocks.flatMap { it.weeks } }
            return SavedNames(weeks.flatMap { w -> w.days.map { it.id to SavedDay(it.name, w.name) } }.toMap(),
                weeks.flatMap { w -> w.days.flatMap { it.exercises } }.associate { it.exerciseId to it.name },
                weeks.associate { it.id to it.name })
        }
    }
}

/** A comment of the user, already saying which set and which earlier week it comes from. */
data class ReviewedComment(val text: String, val set: Int? = null, val origin: String? = null)

data class ReviewedExercise(
    val id: String, val name: String,
    /** Null when it stays as in the base week, or when there is no base week. */
    val change: WeekChange?,
    val sets: List<SetGroup>, val reason: String?, val statement: String?,
    /** Day whose entry of this same exercise carries the reason, when it is not repeated here. */
    val reasonOnDay: String?,
    val notices: List<Notice>, val comments: List<ReviewedComment>
)

data class ReviewedDay(
    val id: String, val name: String, val cardio: String?, val cardioChange: WeekChange?,
    val exercises: List<ReviewedExercise>, val notices: List<Notice>, val comments: List<ReviewedComment>
)

/** The whole week in plan order (requirement 2), each finding, reason and comment next to what it is about. */
data class ReviewedWeek(
    val name: String, val days: List<ReviewedDay>,
    /** Exercises of a base day that this week does not have at all. */
    val gone: List<ReviewedExercise>,
    /** Every notice of the week; [ownNotices] are those about the week itself. */
    val notices: List<Notice>, val ownNotices: List<Notice>,
    /** What the agent said that is about no exercise in particular. */
    val agentNotes: List<String>,
    /** Comments that name no day, or a day or exercise the week does not have. */
    val comments: List<ReviewedComment>,
    val tally: Tally
)

/** How many exercises move each way. Only what the list below also shows is counted. */
data class Tally(val counts: Map<Direction, Int>, val same: Int, val compared: Boolean) {
    /** "5 suben, 1 baja y 1 sigue igual". */
    fun sentence(): String {
        if (!compared) return "Sin semana anterior para comparar"
        if (counts.isEmpty()) return "Los ejercicios siguen igual"
        val parts = counts.map { (d, n) -> "$n ${d.label(n)}" } + listOfNotNull(if (same > 0) "$same ${sameLabel(same)}" else null)
        return if (parts.size == 1) parts.single() else parts.dropLast(1).joinToString(", ") + " y " + parts.last()
    }
}

internal fun sameLabel(count: Int) = if (count == 1) "sigue igual" else "siguen igual"

fun Direction.label(count: Int = 1): String = when (this) {
    Direction.UP -> if (count == 1) "sube" else "suben"
    Direction.DOWN -> if (count == 1) "baja" else "bajan"
    Direction.SWAP -> if (count == 1) "se cambia" else "se cambian"
    Direction.NEW -> if (count == 1) "es nuevo" else "son nuevos"
    Direction.REMOVED -> if (count == 1) "sale" else "salen"
    Direction.ADJUST -> if (count == 1) "se ajusta" else "se ajustan"
}

fun tally(week: WeekPlan, changes: List<WeekChange>, compared: Boolean): Tally {
    val exercises = changes.filter { it.exerciseId != null }
    val moved = exercises.mapNotNull { it.prescriptionId }.toSet()
    // Older decisions do not say which prescription changed: their exercises are matched by ID.
    val byId = exercises.filter { it.prescriptionId == null && it.direction != Direction.REMOVED }.mapNotNull { it.exerciseId }.toSet()
    val same = week.days.sumOf { d -> d.exercises.count { it.id !in moved && it.exerciseId !in byId } }
    return Tally(Direction.entries.associateWith { d -> exercises.count { it.direction == d } }.filterValues { it > 0 }, same, compared)
}

/**
 * Builds the review of a proposed week. Comments are anchored by plan day, exercise and set position, so an exercise
 * that appears twice shows a comment only with the occurrence it refers to. A week's days have their own IDs, so a
 * comment from an earlier week is placed through [saved], on the day with the same name. Every notice, reason and
 * comment ends somewhere: what has no place in a day is kept at week level.
 */
fun buildReviewedWeek(
    week: WeekPlan, programId: String, comments: List<SessionComment>, changes: List<WeekChange> = emptyList(),
    issues: List<ValidationIssue> = emptyList(), reasons: List<String> = emptyList(), statements: List<String> = emptyList(),
    saved: SavedNames = SavedNames(), compared: Boolean = true
): ReviewedWeek {
    val words = AgentWords(reasons, statements, WeekChanges.subjects(week, changes))
    val notices = notices(issues)
    val pendingNotices = notices.toMutableList()
    val pendingChanges = changes.toMutableList()
    val inForce = comments.filter { it.programId == programId && it.resolvedAtMillis == null }.sortedBy { it.createdAtMillis }
    val pendingComments = inForce.toMutableList()

    fun <T> MutableList<T>.takeAll(match: (T) -> Boolean): List<T> = filter(match).also { removeAll(it) }
    fun dayOf(c: SessionComment): SessionPlan? = c.dayId?.let { id ->
        week.days.find { it.id == id } ?: saved.days[id]?.let { old -> week.days.singleOrNull { it.name.equals(old.name, ignoreCase = true) } } }
    fun origin(c: SessionComment) = c.dayId?.takeIf { id -> week.days.none { it.id == id } }?.let { saved.days[it]?.weekName }

    // An exercise that appears on several days has one reason and one set of notices: they go with its first change,
    // or with its first appearance when nothing changes.
    val lead = changes.filter { it.exerciseId != null }.groupBy { it.exerciseId!! }.mapValues { it.value.first() }
    val seen = mutableSetOf<String>()
    fun review(day: SessionPlan, ex: ExercisePrescription): ReviewedExercise {
        val change = pendingChanges.firstOrNull { it.prescriptionId == ex.id }
            ?: pendingChanges.firstOrNull { it.prescriptionId == null && it.exerciseId == ex.exerciseId && it.direction != Direction.REMOVED }
        change?.let { pendingChanges -= it }
        val first = seen.add(ex.exerciseId)
        val leading = lead[ex.exerciseId]
        val leads = if (leading == null) first else change == leading
        return ReviewedExercise(ex.id, ex.name, change, groupSets(ex.sets),
            if (leading == null && first) words.reason(ex.exerciseId) else change?.reason,
            if (leading == null && first) words.statement(ex.exerciseId) else change?.statement,
            leading?.takeIf { change != null && !leads && it.reason != null }?.dayName,
            pendingNotices.takeAll { it.exerciseId == ex.exerciseId && (it.dayId == day.id || it.dayId == null && leads) },
            pendingComments.takeAll { it.exerciseId == ex.exerciseId && dayOf(it)?.id == day.id }
                .map { c -> ReviewedComment(c.text, c.setIndex?.let { it + 1 }, origin(c)) })
    }
    fun removed(c: WeekChange) = ReviewedExercise("gone-${c.dayName}-${c.exerciseId}", c.name, c, emptyList(), c.reason, c.statement,
        lead[c.exerciseId]?.takeIf { it != c && it.reason != null }?.dayName,
        if (lead[c.exerciseId] == c) pendingNotices.takeAll { it.exerciseId == c.exerciseId && it.dayId == null } else emptyList(), emptyList())

    val days = week.days.map { day ->
        val kept = day.exercises.map { review(day, it) }
        val left = pendingChanges.takeAll { it.direction == Direction.REMOVED && it.exerciseId != null && it.dayId == day.id }.map(::removed)
        ReviewedDay(day.id, day.name, day.cardio?.let(::cardioText), pendingChanges.takeAll { it.exerciseId == null && it.dayId == day.id }.firstOrNull(),
            kept + left, pendingNotices.takeAll { it.exerciseId == null && it.dayId == day.id },
            pendingComments.takeAll { it.exerciseId == null && dayOf(it)?.id == day.id }.map { c -> ReviewedComment(c.text, origin = origin(c)) })
    }
    val gone = pendingChanges.filter { it.exerciseId != null }.map(::removed)
    // Anything not shown under a day is kept here with the words that place it: a day the proposal does not have, an
    // exercise without a day, or a comment written before days existed.
    val names = week.days.flatMap { it.exercises }.associate { it.exerciseId to it.name } + changes.filter { it.exerciseId != null }.associate { it.exerciseId!! to it.name }
    val rest = pendingComments.map { c ->
        val day = c.dayId?.let { dayOf(c)?.name ?: saved.days[it]?.name ?: "Un día que no está en esta propuesta" }
        val exercise = c.exerciseId?.let { names[it] ?: saved.exercises[it] ?: "un ejercicio que no está en esta propuesta" }
        val where = listOfNotNull(day, exercise, c.setIndex?.let { "serie ${it + 1}" }).joinToString(", ").replaceFirstChar { it.uppercase() }
        ReviewedComment(if (where.isEmpty()) c.text else "$where: ${c.text}", origin = origin(c))
    }
    return ReviewedWeek(week.name, days, gone, notices, pendingNotices, words.general, rest, tally(week, changes, compared))
}
