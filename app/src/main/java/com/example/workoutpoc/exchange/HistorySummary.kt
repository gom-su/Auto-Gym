package com.example.workoutpoc.exchange

import com.example.workoutpoc.domain.*
import com.example.workoutpoc.planning.*
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneOffset

/**
 * What a context says about the weeks it no longer carries session by session. The app computes it from the recorded
 * sessions, without a model and without converting any load (docs/JSON_EXCHANGE.md, "Summarised history").
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class HistorySummary(
    /** How many of the latest trained weeks `history.sessions` carries complete. */
    val completeWeeks: Int,
    /** First and last summarised session, and how many there are. */
    val from: String, val to: String, val sessions: Int,
    /** Says in words that this period is summarised, for a reader that does not know the field. */
    val message: String,
    /** Oldest first, one entry per attempt at a week. */
    val weeks: List<SummaryWeek>,
    val exercises: List<SummaryExercise>,
    /** Programs with weeks that `programs` leaves out, with all the weeks they really have. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val programs: List<SummaryProgram> = emptyList(),
    /** Earlier plans that `previousOutlines` leaves out. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val previousPlans: List<SummaryPlan> = emptyList(),
    /** Comments still in force from before the complete weeks. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val comments: List<SummaryComment> = emptyList(),
    /** Body measurements from before the complete weeks, by month. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val measurements: List<SummaryMeasurement> = emptyList()
)
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class SummaryWeek(
    /** Number the exercises refer to; it has no meaning outside the summary. */
    val n: Int,
    val programId: String, val weekId: String, val name: String,
    /** Position in its program, from 1, and planned days; null when the program is no longer saved. */
    val number: Int?, val days: Int?, val trainedDays: Int,
    val from: String, val to: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val attempt: Int = 1,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cardio: List<SummaryCardio> = emptyList()
)
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class SummaryCardio(
    val modality: String, val sessions: Int,
    /** Null when no session recorded it. */
    val durationSeconds: Int?,
    /** One total per unit recorded. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val distances: List<SummaryDistance> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val notes: List<String> = emptyList()
)
@Serializable data class SummaryDistance(val value: Double, val unit: String)
@Serializable data class SummaryExercise(val exerciseId: String, val name: String, val weeks: List<SummaryExerciseWeek>)
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class SummaryExerciseWeek(
    /** [SummaryWeek.n]. */
    val n: Int,
    /** Start of the last session of that week with the exercise. */
    val date: String,
    /** Work sets done; warm-ups and approach sets never count. */
    val sets: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val omitted: Int = 0,
    /** The top load of each unit and basis recorded. They are different scales: never compared, never converted. */
    val top: List<SummaryLoad>,
    /** What the person wrote on its sets, whatever their kind, also on the omitted ones. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val notes: List<String> = emptyList()
)
@Serializable data class SummaryLoad(
    /** With BODYWEIGHT, the kg added. */
    val value: Double, val unit: LoadUnit,
    /** Null when the prescription did not state it. */
    val basis: LoadBasis?,
    /** Of every work set at this load, in the order they were done. */
    val reps: List<Int>,
    /** The lowest recorded in those sets; null when none was. */
    val rir: Int?
)
@Serializable data class SummaryProgram(val id: String, val name: String, val blocks: List<SummaryBlock>)
/** [weeks] is how many weeks the block has in the app, complete, summarised or never trained. */
@Serializable data class SummaryBlock(val id: String, val name: String, val weeks: Int)
@Serializable data class SummaryPlan(val id: String, val version: Int, val programId: String, val name: String)
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class SummaryComment(val date: String, @EncodeDefault(EncodeDefault.Mode.NEVER) val exerciseId: String? = null, val text: String)
/** One month of one series: measurements that differ in unit, method or label are never averaged together. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class SummaryMeasurement(
    /** Year and month in UTC, such as 2026-03. */
    val month: String,
    val metric: String, val unit: String, val method: String?,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val label: String? = null,
    val count: Int, val mean: Double, val min: Double, val max: Double,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val notes: List<String> = emptyList()
)

/** What the person is told wherever a context is prepared or sent. */
fun completeWeeksLabel(weeks: Int) = "Tus últimas $weeks semanas entrenadas van completas; las anteriores, resumidas."

/**
 * Keeps a context useful and affordable however long the history is: the latest trained weeks go complete and the earlier
 * ones as a [HistorySummary]. Only what is sent changes; nothing stored does.
 */
object HistorySummaries {
    /** Weeks sent complete, and the fewest when a package with that many does not fit. */
    const val COMPLETE_WEEKS = 8
    const val MIN_COMPLETE_WEEKS = 6

    /** A saved week with all its attempts: it is sent complete or summarised, never cut in two. */
    private data class WeekKey(val programId: String, val weekId: String)

    private val WorkoutState.week get() = WeekKey(source!!.programId, source.weekId)
    private val WorkoutState.at get() = startedAtMillis ?: records.firstOrNull()?.completedAtMillis ?: cardio.firstOrNull()?.recordedAtMillis ?: 0
    private val WorkoutState.trained get() = cardio.isNotEmpty() || records.any { it.status == SetStatus.COMPLETED }
    /** The sessions an agent gets, as [toSessionResult] maps them, oldest first. */
    private fun recorded(sessions: List<WorkoutState>) =
        sessions.filter { it.source != null && (it.records.isNotEmpty() || it.cardio.isNotEmpty()) }.sortedBy { it.at }

    /** [older]: the weeks to summarise. [since]: when the recent ones begin; a week kept for the next one can be much older. */
    private class Split(val older: Set<WeekKey>, val since: Long)

    /**
     * Which weeks to summarise; null when there are none. The complete ones are counted among the weeks trained, latest first, not on the calendar: after
     * a break of months the last weeks trained are still the ones that say where to resume. What [nextWeeks] refers to and the
     * week before it always stay complete, because the next week is planned from them.
     */
    private fun split(recorded: List<WorkoutState>, programs: List<TrainingProgram>, nextWeeks: List<NextWeekBrief>, complete: Int): Split? {
        val latest = recorded.groupBy { it.week }.entries.sortedByDescending { (_, sessions) -> sessions.maxOf { it.at } }
        val last = latest.filter { (_, sessions) -> sessions.any { it.trained } }.getOrNull(complete - 1) ?: return null
        val recent = latest.take(latest.indexOf(last) + 1)
        val used = nextWeeks.flatMap { b -> b.referenceSessionIds + b.referenceAttempts.orEmpty().flatMap { it.sessionIds } }.toSet()
        val reference = nextWeeks.flatMap { b ->
            val weeks = PlanOutlines.programWeeks(programs.find { it.id == b.programId }).map { it.second.id }
            val index = weeks.indexOf(b.referenceWeekId)
            listOfNotNull(weeks.getOrNull(index), weeks.getOrNull(index - 1)).map { WeekKey(b.programId, it) }
        }.toSet()
        val older = latest.drop(recent.size).filter { (week, sessions) -> week !in reference && sessions.none { it.sessionId in used } }.map { it.key }.toSet()
        return if (older.isEmpty()) null else Split(older, recent.minOf { (_, sessions) -> sessions.first().at })
    }

    /** Whether a context with [COMPLETE_WEEKS] complete weeks summarises any other. */
    fun summarises(sessions: List<WorkoutState>, programs: List<TrainingProgram>, nextWeeks: List<NextWeekBrief>): Boolean =
        split(recorded(sessions), programs, nextWeeks, COMPLETE_WEEKS) != null

    /**
     * [full] with its last [complete] trained weeks complete and the earlier ones summarised; [full] itself when there are
     * none. [sessions] are the ones its history was made from: a result does not say which sets were work sets.
     */
    fun shorten(full: TrainingContext, sessions: List<WorkoutState>, complete: Int = COMPLETE_WEEKS): TrainingContext {
        val recorded = recorded(sessions)
        val split = split(recorded, full.programs, full.nextWeeks, complete) ?: return full
        val older = split.older
        val (past, kept) = recorded.partition { it.week in older }
        val pastIds = past.map { it.sessionId }.toSet()
        // Programs still in use keep every week that is not summarised, also the ones never trained.
        val live = (kept.map { it.source!!.programId } + full.outlines.map { it.programId }).toSet()
        val finished = past.map { it.source!!.programId }.toSet() - live
        val programs = full.programs.filter { it.id !in finished }.mapNotNull { p ->
            val blocks = p.blocks.mapNotNull { b -> b.weeks.filter { WeekKey(p.id, it.id) !in older }.ifEmpty { null }?.let { b.copy(weeks = it) } }
            p.copy(blocks = blocks).takeIf { blocks.isNotEmpty() }
        }
        val (plans, oldPlans) = full.previousOutlines.partition { it.programId !in finished }
        val inUse = kept.map { it.week }.toSet()
        val (comments, oldComments) = full.comments.partition { c -> c.createdAtMillis >= split.since || c.weekId?.let { WeekKey(c.programId, it) } in inUse }
        val (measurements, oldMeasurements) = full.measurements.partition { Instant.parse(it.measuredAt).toEpochMilli() >= split.since }
        val saved = full.programs.associateBy { it.id }
        val attempts = past.groupBy { it.week to it.source!!.attempt }.values.toList()
        val from = iso(past.first().at)
        val to = iso(past.last().at)
        return full.copy(
            programs = programs,
            history = full.history.copy(sessions = full.history.sessions.filter { it.id !in pastIds }),
            previousOutlines = plans, measurements = measurements, comments = comments,
            historySummary = HistorySummary(complete, from, to, past.size,
                "Las sesiones de ${from.take(10)} a ${to.take(10)} van resumidas aquí por semana y ejercicio: no faltan datos. " +
                    "history.sessions trae completas las últimas $complete semanas entrenadas y las que usa nextWeeks.",
                attempts.mapIndexed { i, own -> week(i + 1, own, saved[own.first().source!!.programId]) },
                exercises(attempts),
                full.programs.filter { it !in programs }.map { p -> SummaryProgram(p.id, p.name, p.blocks.map { SummaryBlock(it.id, it.name, it.weeks.size) }) },
                oldPlans.map { SummaryPlan(it.id, it.version, it.programId, it.name) },
                oldComments.map { SummaryComment(iso(it.createdAtMillis), it.exerciseId, it.text) },
                measurements(oldMeasurements)))
    }

    private fun week(n: Int, sessions: List<WorkoutState>, program: TrainingProgram?): SummaryWeek {
        val source = sessions.last().source!!
        val index = PlanOutlines.programWeeks(program).indexOfFirst { it.second.id == source.weekId }
        return SummaryWeek(n, source.programId, source.weekId, source.weekName, (index + 1).takeIf { it > 0 },
            PlanOutlines.programWeeks(program).getOrNull(index)?.second?.days?.size, sessions.filter { it.trained }.distinctBy { it.source!!.dayId }.size,
            iso(sessions.first().at), iso(sessions.last().at), source.attempt,
            sessions.flatMap { it.cardio }.groupBy { it.modality }.map { (modality, entries) ->
                SummaryCardio(modality, entries.size, entries.mapNotNull { it.durationSeconds }.ifEmpty { null }?.sum(),
                    entries.filter { it.distanceTenths != null && it.distanceUnit != null }.groupBy { it.distanceUnit!! }
                        .map { (unit, own) -> SummaryDistance(own.sumOf { it.distanceTenths!! } / 10.0, unit.name) },
                    entries.mapNotNull { it.notes }.distinct())
            })
    }

    private class Performed(val at: Long, val planned: PlannedSet, val record: SetRecord) {
        val id = planned.exerciseId ?: "unknown-exercise"
        val done = planned.setType == SetType.WORK && record.status == SetStatus.COMPLETED
        val omitted = planned.setType == SetType.WORK && record.status == SetStatus.SKIPPED
    }

    /** [weeks] in the order of [HistorySummary.weeks]. */
    private fun exercises(weeks: List<List<WorkoutState>>): List<SummaryExercise> = weeks.flatMapIndexed { i, sessions ->
        sessions.flatMap { s -> s.records.map { Performed(s.at, s.plan[it.index], it) } }.groupBy { it.id }.map { (id, sets) ->
            val notes = sets.mapNotNull { it.record.notes }.distinct()
            Triple(id, sets.last().planned.exercise, SummaryExerciseWeek(i + 1, iso(sets.last().at), sets.count { it.done }, sets.count { it.omitted }, top(sets), notes))
        }.filter { (_, _, week) -> week.sets > 0 || week.omitted > 0 || week.notes.isNotEmpty() }
    }.groupBy { it.first }.map { (id, own) -> SummaryExercise(id, own.last().second, own.map { it.third }) }

    private fun top(sets: List<Performed>): List<SummaryLoad> = sets.filter { it.done }
        .groupBy { s -> s.record.realUnit(s.planned.unit).let { it to basis(it, s.planned.basis) } }
        .map { (scale, own) ->
            val tenths = own.maxOf { it.record.values.weightTenths }
            val best = own.map { it.record.values }.filter { it.weightTenths == tenths }
            SummaryLoad(tenths / 10.0, LoadUnit.valueOf(scale.first.name), scale.second, best.map { it.reps }, best.mapNotNull { it.rir }.minOrNull())
        }

    private fun basis(unit: WeightUnit, planned: String?): LoadBasis? = when (unit) {
        WeightUnit.KG, WeightUnit.LB -> LoadBasis.entries.find { it.name == planned && it != LoadBasis.BODYWEIGHT && it != LoadBasis.MACHINE_SETTING }
        WeightUnit.MACHINE_SETTING -> LoadBasis.MACHINE_SETTING
        WeightUnit.BODYWEIGHT -> LoadBasis.BODYWEIGHT
    }

    private fun measurements(old: List<BodyMeasurement>): List<SummaryMeasurement> =
        old.groupBy { listOf(Instant.parse(it.measuredAt).atOffset(ZoneOffset.UTC).toString().take(7), it.metric, it.unit, it.method, it.label) }.values.map { own ->
            val first = own.first()
            SummaryMeasurement(Instant.parse(first.measuredAt).atOffset(ZoneOffset.UTC).toString().take(7), first.metric, first.unit, first.method, first.label,
                own.size, Math.round(own.sumOf { it.value } / own.size * 100) / 100.0, own.minOf { it.value }, own.maxOf { it.value }, own.mapNotNull { it.notes }.distinct())
        }

    private fun iso(millis: Long) = Instant.ofEpochMilli(millis).toString()
}
