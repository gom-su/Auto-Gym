package com.example.workoutpoc.proposal

import com.example.workoutpoc.catalog.ChartMetric
import com.example.workoutpoc.catalog.Exposure
import com.example.workoutpoc.catalog.ExposureGroup
import com.example.workoutpoc.catalog.exposures
import com.example.workoutpoc.domain.WeightUnit
import com.example.workoutpoc.domain.WorkoutState
import com.example.workoutpoc.domain.loadLabel
import com.example.workoutpoc.domain.weightLabel
import com.example.workoutpoc.planning.WeekAnnotations
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable enum class Outcome(val label: String) {
    FAVORABLE("Favorable"), UNFAVORABLE("Desfavorable"), INCONCLUSIVE("Inconclusa"), PENDING("Pendiente")
}
@Serializable enum class ExpectedDirection(val label: String) { INCREASE("aumentar"), MAINTAIN("mantener"), DECREASE("reducir") }

/**
 * What an approved recommendation is expected to achieve for one exercise and metric within [windowDays] after the
 * decision. [manualOutcome] lets the user close it with their own judgement (e.g. an injury); it is labelled manual.
 */
@Serializable data class Expectation(
    val id: String, val importId: String, val exerciseId: String, val exerciseName: String,
    val metric: ChartMetric, val direction: ExpectedDirection, val windowDays: Int,
    val startMillis: Long, val manualOutcome: Outcome? = null, val note: String? = null
) {
    fun validate() {
        require(id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) && exerciseId.isNotBlank()) { "Identificador no válido." }
        require(windowDays in 1..84) { "La ventana de evaluación debe ser de 1 a 84 días." }
        require(metric != ChartMetric.MIN_RIR) { "Usa carga, repeticiones o volumen para evaluar." }
        require(note == null || (note.isNotBlank() && note.length <= 1000)) { "Nota vacía o demasiado larga." }
        require(startMillis > 0)
    }
}

data class EvaluationResult(val outcome: Outcome, val manual: Boolean, val baseline: Double?, val observed: Double?, val detail: String)

private const val MAINTAIN_TOLERANCE = 0.025

/**
 * Contrasts an expectation with observed data. The baseline is the latest exposure before the decision; observations
 * are exposures inside the window in the same unit/basis group, excluding deload weeks; kg and lb with the same basis are
 * compared by their real weight. While the window is open the result stays PENDING; once closed, missing baseline or
 * observations make it INCONCLUSIVE rather than guessing.
 */
fun evaluate(e: Expectation, sessions: List<WorkoutState>, annotations: WeekAnnotations, nowMillis: Long): EvaluationResult {
    val format = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    val end = e.startMillis + e.windowDays * 86_400_000L
    val groups = exposures(e.exerciseId, sessions)
    fun value(ex: Exposure): Double? = if (ex.workSets == 0) null else when (e.metric) {
        ChartMetric.TOP_LOAD -> ex.topLoadTenths?.div(10.0)
        ChartMetric.TOTAL_REPS -> ex.totalReps.toDouble()
        ChartMetric.VOLUME -> ex.volumeTenths / 10.0
        ChartMetric.MIN_RIR -> null
    }
    fun real(g: ExposureGroup, v: Double) = if (e.metric == ChartMetric.TOTAL_REPS) v else kilograms(v, g.unit == WeightUnit.LB)
    // A session with sets in both units has an exposure in each: the larger one speaks for it.
    fun latest(from: List<ExposureGroup>, inTime: (Long) -> Boolean) = from.flatMap { g -> g.exposures.map { g to it } }
        .filter { (_, x) -> inTime(x.startedAtMillis) && value(x) != null && !annotations.isDeload(x.programId, x.weekId) }
        .maxWithOrNull(compareBy({ it.second.startedAtMillis }, { (g, x) -> real(g, value(x)!!) }))
    val weights = setOf(WeightUnit.KG, WeightUnit.LB)
    val before = latest(groups) { it < e.startMillis }
    val after = before?.first?.let { b -> latest(groups.filter { it.basis == b.basis && (it.unit == b.unit || it.unit in weights && b.unit in weights) }) { it in e.startMillis..end } }
    val baseline = before?.second?.let(::value)
    val observed = after?.second?.let(::value)
    val switched = before != null && after != null && before.first.unit != after.first.unit
    fun fmt(g: ExposureGroup, v: Double) = if (e.metric == ChartMetric.TOP_LOAD || switched && e.metric == ChartMetric.VOLUME) loadLabel((v * 10).toInt(), g.unit) else weightLabel((v * 10).toInt())
    val compared = if (baseline != null && observed != null)
        "Base ${fmt(before.first, baseline)} (${format.format(Date(before.second.startedAtMillis))}) → observado ${fmt(after.first, observed)} (${format.format(Date(after.second.startedAtMillis))})."
    else null
    e.manualOutcome?.let { return EvaluationResult(it, true, baseline, observed, "Resultado manual" + (e.note?.let { n -> ": $n" } ?: ".") + (compared?.let { " $it" } ?: "")) }
    val window = "Ventana hasta ${format.format(Date(end))}."
    if (nowMillis < end) return EvaluationResult(Outcome.PENDING, false, baseline, observed,
        "$window Aún abierta" + (compared?.let { ": provisional — $it" } ?: ": sin observaciones todavía."))
    if (baseline == null) return EvaluationResult(Outcome.INCONCLUSIVE, false, null, observed, "$window No hay una exposición anterior comparable como base.")
    if (observed == null) return EvaluationResult(Outcome.INCONCLUSIVE, false, baseline, null, "$window No hubo exposiciones comparables (sin descargas) en la ventana.")
    val old = real(before.first, baseline); val new = real(after.first, observed)
    // A load converted and rounded to the other unit is neither more nor less, nor is the volume done with it.
    fun top(pair: Pair<ExposureGroup, Exposure>) = kilograms((pair.second.topLoadTenths ?: 0) / 10.0, pair.first.unit == WeightUnit.LB)
    val change = if (switched && e.metric != ChartMetric.TOTAL_REPS && sameWeight(old, new, roundingShare(maxOf(top(before), top(after)), after.first.unit == WeightUnit.LB))) 0 else new.compareTo(old)
    val outcome = when (e.direction) {
        ExpectedDirection.INCREASE -> if (change > 0) Outcome.FAVORABLE else if (change < 0) Outcome.UNFAVORABLE else Outcome.INCONCLUSIVE
        ExpectedDirection.MAINTAIN -> if (change >= 0 || new >= old * (1 - MAINTAIN_TOLERANCE)) Outcome.FAVORABLE else Outcome.UNFAVORABLE
        ExpectedDirection.DECREASE -> if (change < 0) Outcome.FAVORABLE else Outcome.UNFAVORABLE
    }
    return EvaluationResult(outcome, false, baseline, observed, "$window $compared")
}
