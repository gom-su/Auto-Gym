package com.example.workoutpoc.exchange

import com.example.workoutpoc.WorkoutApplication
import com.example.workoutpoc.domain.WorkoutState
import com.example.workoutpoc.planning.NextWeekBrief
import com.example.workoutpoc.planning.PlanOutlines
import com.example.workoutpoc.planning.weekProgress
import com.example.workoutpoc.questions.PlanningQuestions
import java.time.Instant
import java.util.UUID

/** The context or results package the user exports, built from the local stores. Results are always complete. */
suspend fun WorkoutApplication.localExchange(type: ExchangeType): ExchangePackage {
    if (type == ExchangeType.TrainingContext) return localContext().toPackage()
    repository.restore()
    val state = repository.state.value
    // Archived and current planned sessions are typed v1 results; the demo keeps its frozen legacy snapshot.
    val sessions = (repository.archived.value.sessions + state).distinctBy { it.sessionId }.mapNotNull { it.toSessionResult() }
    return ExchangePackage(ExchangeCodec.SCHEMA_VERSION, type, UUID.randomUUID().toString(), Instant.now().toString(),
        results = TrainingResults(sessions, state.toDemoV1()?.let { DemoSnapshot(it) })).also { ExchangeCodec.encode(it) }
}

/**
 * Everything the local stores have for an agent, including dated body measurements with their method and original units.
 * [full] is what the app itself reads; what leaves the app is [toPackage], where the older weeks are summarised.
 */
class LocalContext(val full: TrainingContext, val sessions: List<WorkoutState>) {
    /** As many complete weeks as fit, from [HistorySummaries.COMPLETE_WEEKS] down. [nextWeeks] can be the brief of a week to regenerate. */
    fun toPackage(nextWeeks: List<NextWeekBrief> = full.nextWeeks): ExchangePackage {
        val id = UUID.randomUUID().toString()
        val now = Instant.now().toString()
        val sizes = (HistorySummaries.COMPLETE_WEEKS downTo HistorySummaries.MIN_COMPLETE_WEEKS).asSequence().map { weeks ->
            val context = HistorySummaries.shorten(full.copy(nextWeeks = nextWeeks), sessions, weeks)
            ExchangePackage(if (context.historySummary == null) ExchangeCodec.SCHEMA_VERSION else ExchangeCodec.SUMMARY_VERSION, ExchangeType.TrainingContext, id, now, context = context)
        }
        return (sizes.firstOrNull(ExchangeCodec::fits) ?: sizes.last()).also { ExchangeCodec.encode(it) }
    }
}

suspend fun WorkoutApplication.localContext(): LocalContext {
    programs.restore(); repository.restore()
    val states = (repository.archived.value.sessions + repository.state.value).distinctBy { it.sessionId }
    // The demo is synthetic proof-of-concept data and has no result here: the agent only gets real sessions.
    val sessions = states.mapNotNull { it.toSessionResult() }
    // Phase, goals and rules come only from the user's answers to the planning questions (AG-01); never invented.
    catalog.restore(); planningAnswers.restore()
    val (phase, goals, rules) = PlanningQuestions.context(PlanningQuestions.questions(catalog.catalog.value), planningAnswers.answers.value)
    outlines.restore(); measurements.restore(); comments.restore(); weekAnnotations.restore()
    val active = outlines.outlines.value.active
    val saved = programs.library.value.programs
    val inForce = comments.log.value.comments.filter { c -> c.resolvedAtMillis == null && saved.any { it.id == c.programId } }
    // The next week of each plan is computed here, deterministically, so the agent never guesses it.
    return LocalContext(TrainingContext(saved, phase, TrainingResults(sessions), rules, goals,
        measurements = measurements.log.value.measurements.sortedBy { it.measuredAtMillis }.map { it.toContextMeasurement() },
        outlines = active,
        nextWeeks = active.map { o ->
            val program = saved.find { it.id == o.programId }
            PlanOutlines.brief(o, program, sessions, weekProgress(program, states, weekAnnotations.annotations.value))
        },
        previousOutlines = (outlines.outlines.value.inactive + outlines.outlines.value.replaced).distinctBy { it.id to it.version },
        comments = inForce,
        preferredUnits = catalog.catalog.value.exercises.mapNotNull { e ->
            e.preferredUnit?.let { PreferredUnit(e.id, it.name) } }), states)
}

/** Preserve provenance: muscle and lean mass are different metrics, and different methods stay distinguishable. */
fun com.example.workoutpoc.body.BodyMeasurement.toContextMeasurement() = BodyMeasurement(
    id, Instant.ofEpochMilli(measuredAtMillis).toString(), metric.name, value, unit.name,
    method.name, label, fasted, timeOfDay, device, notes
)
