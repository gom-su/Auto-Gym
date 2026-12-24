package com.example.workoutpoc.exchange

import com.example.workoutpoc.domain.MAX_WEEK_ATTEMPTS
import com.example.workoutpoc.domain.SessionComment
import com.example.workoutpoc.planning.*
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Instant

@Serializable enum class ExchangeType { TrainingContext, WeekProposal, TrainingResults, PlanOutline }
@Serializable data class ExchangePackage(
    val schemaVersion: Int, val type: ExchangeType, val importId: String, val createdAt: String,
    val context: TrainingContext? = null, val proposal: WeekProposal? = null, val results: TrainingResults? = null,
    /** General multi-week plan (periodization) the agent follows week by week. */
    val outline: PlanOutline? = null
)
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class TrainingContext(
    val programs: List<TrainingProgram>, val phase: String?, val history: TrainingResults,
    val rules: List<String>, val goals: List<String>, val measurements: List<BodyMeasurement> = emptyList(),
    /** Activated multi-week plans, one per program. */
    val outlines: List<PlanOutline> = emptyList(),
    /** For each plan: which week to plan next and its targets, computed by the app from programs and history. */
    val nextWeeks: List<NextWeekBrief> = emptyList(),
    /** Earlier cycles retained for planning the next one; never treated as active plans. */
    val previousOutlines: List<PlanOutline> = emptyList(),
    /** Unit the user recorded each exercise in, when it is kg or lb (contract §2). */
    val preferredUnits: List<PreferredUnit> = emptyList(),
    /** Comments still in force for the saved programs; the agent uses them when generating a week (contract §7). */
    val comments: List<SessionComment> = emptyList(),
    /**
     * The older weeks, when there are more than are sent complete: then the lists above only have the recent part. Written
     * only in that case, so the context of a shorter history stays as older readers know it.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val historySummary: HistorySummary? = null
) {
    val hasMeasurements get() = measurements.isNotEmpty() || historySummary?.measurements?.isNotEmpty() == true
}
@Serializable data class PreferredUnit(val exerciseId: String, val unit: String)
@Serializable data class BodyMeasurement(
    val id: String, val measuredAt: String, val metric: String, val value: Double, val unit: String,
    val method: String? = null, val label: String? = null, val fasted: Boolean? = null,
    val timeOfDay: String? = null, val device: String? = null, val notes: String? = null
)
@Serializable data class WeekProposal(
    val id: String, val version: Int, val programId: String, val blockId: String,
    val source: String, val week: WeekPlan, val differences: List<String>, val reasons: List<String>
)
@Serializable data class TrainingResults(val sessions: List<SessionResult>, val demo: DemoSnapshot? = null)
/** Legacy demo values are integer tenths of kg. Its load basis was never captured. */
@Serializable data class DemoSnapshot(val state: DemoStateV1, val loadUnit: String = "KG", val loadBasis: String = "UNSPECIFIED", val loadScale: Int = 10)
@Serializable enum class PerformanceStatus { COMPLETED, PARTIAL, NOT_PERFORMED, OMITTED }
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class SessionResult(
    val id: String, val sessionPlanId: String?, val status: PerformanceStatus,
    val startedAt: String?, val endedAt: String?, val notes: String?,
    val sets: List<SetResult>, val cardio: List<CardioResult>,
    /** Day IDs are only unique within a program; retain the cycle identity when exporting local history. */
    val programId: String? = null,
    /**
     * Which attempt at its week the session belongs to, from 1. Written only for a repeat, so a package without repeats
     * stays as older readers know it (docs/JSON_EXCHANGE.md).
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val weekAttempt: Int = 1
)
@Serializable data class SetResult(
    val id: String, val prescriptionId: String?, val exerciseId: String,
    val status: PerformanceStatus, val reps: Int?, val rir: Int?, val load: PrescribedLoad?,
    val completedAt: String?, val notes: String?
)
@Serializable data class CardioResult(
    val id: String, val status: PerformanceStatus, val durationSeconds: Int?,
    val distance: Double?, val distanceUnit: String?, val notes: String?
)

object ExchangeCodec {
    /**
     * Largest package, measured by [contentBytes]: its UTF-8 JSON without the whitespace between tokens, which is how the
     * app sends, exports and stores it. The MCP server measures the same way, so both take the same packages.
     */
    const val MAX_BYTES = 1_048_576
    /**
     * Largest text read, whitespace included. It has to be larger than [MAX_BYTES] because indentation alone makes a long
     * history about four times bigger, and a package that another tool indented is still the same package.
     */
    const val MAX_TEXT_BYTES = 8 * MAX_BYTES
    private const val FILE_TOO_LARGE = "El archivo es demasiado grande: supera 1 MiB. Comprueba que elegiste el correcto."
    /** Even with the older weeks summarised: after years of training, only fewer old weeks make it shorter. */
    private const val CONTEXT_TOO_LARGE = "El contexto supera 1 MiB incluso con las semanas antiguas resumidas. " +
        "Guarda un respaldo completo en Ajustes y borra tu plan más antiguo con sus entrenamientos."
    private const val RESULTS_TOO_LARGE = "Tus resultados superan 1 MiB, lo máximo de un archivo de intercambio. " +
        "Para guardarlos completos usa Exportar CSV en el historial o el respaldo de Ajustes."
    /** Version written by this app: packages carry comments, preferred units, set kinds and cardio days (v2). */
    const val SCHEMA_VERSION = 2
    /**
     * Version of a context with a [HistorySummary], and only of that. A reader that does not know the summary would take the
     * weeks left out for weeks not trained, or look for them by position, so it has to refuse the package and not just skip a field.
     */
    const val SUMMARY_VERSION = 3
    /** Versions this app reads. v1 packages stay valid; an older app reading a later one reports the version it does not know. */
    val READABLE_VERSIONS = setOf(1, SCHEMA_VERSION, SUMMARY_VERSION)
    /** Indented, to review on screen. It also gives redacted exports their stable identity ([ExchangePrivacy]). */
    val json = Json { encodeDefaults = true; ignoreUnknownKeys = false; prettyPrint = true }
    /** The same content without the indentation: what is sent, exported and stored. */
    val compact = Json(json) { prettyPrint = false }

    /** UTF-8 bytes of a JSON [text] without the whitespace between tokens, so the layout does not count. */
    fun contentBytes(text: String): Int {
        var bytes = 0
        var quoted = false
        var escaped = false
        for (c in text) {
            if (!quoted && (c == ' ' || c == '\n' || c == '\r' || c == '\t')) continue
            bytes += if (c.code < 0x80) 1 else if (c.code < 0x800 || c.isSurrogate()) 2 else 3
            if (escaped) escaped = false
            else if (c == '"') quoted = !quoted
            else if (c == '\\') escaped = quoted
        }
        return bytes
    }

    /** Refuses a huge text before anything parses it. */
    fun checkSize(text: String) = requireValid(text.length <= MAX_TEXT_BYTES && contentBytes(text) <= MAX_BYTES, FILE_TOO_LARGE)

    /** The text of a picked file: strict UTF-8, within the limits, and never more than one byte read past them. */
    fun readText(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (output.size() <= MAX_TEXT_BYTES) {
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_TEXT_BYTES + 1 - output.size()))
            if (count == -1) break
            output.write(buffer, 0, count)
        }
        requireValid(output.size() <= MAX_TEXT_BYTES, FILE_TOO_LARGE)
        val text = try { output.toByteArray().decodeToString(throwOnInvalidSequence = true) }
            catch (_: Exception) { invalid("El archivo debe estar codificado en UTF-8.") }
        checkSize(text)
        return text
    }

    fun decode(text: String): ExchangePackage {
        checkSize(text)
        val result = try { json.decodeFromString<ExchangePackage>(text) }
        catch (_: SerializationException) { throw ProgramValidationException("JSON incompatible: revisa campos, tipos y formato de intercambio v1.") }
        catch (_: IllegalArgumentException) { throw ProgramValidationException("JSON de intercambio no válido.") }
        validate(result)
        // The app writes optional fields out, so what it would save and export can be larger than this text.
        requireValid(contentBytes(compact.encodeToString(result)) <= MAX_BYTES, FILE_TOO_LARGE)
        return result
    }
    fun encode(data: ExchangePackage): String {
        validate(data)
        return compact.encodeToString(data).also {
            requireValid(contentBytes(it) <= MAX_BYTES, when (data.type) {
                ExchangeType.TrainingContext -> CONTEXT_TOO_LARGE
                ExchangeType.TrainingResults -> RESULTS_TOO_LARGE
                else -> FILE_TOO_LARGE
            })
        }
    }
    fun fits(data: ExchangePackage) = contentBytes(compact.encodeToString(data)) <= MAX_BYTES
    fun validate(data: ExchangePackage) {
        requireValid(data.schemaVersion in READABLE_VERSIONS, "Versión de intercambio no compatible: ${data.schemaVersion}. Se aceptan ${READABLE_VERSIONS.map { "$it" }.joinNames()}. Actualiza la aplicación.")
        id(data.importId); date(data.createdAt)
        requireValid(listOfNotNull(data.context, data.proposal, data.results, data.outline).size == 1, "Incluye exactamente un contenido: contexto, propuesta, resultados o plan.")
        requireValid((data.schemaVersion == SUMMARY_VERSION) == (data.context?.historySummary != null),
            "La versión $SUMMARY_VERSION es solo la de un contexto con historial resumido.")
        when (data.type) {
            ExchangeType.TrainingContext -> {
                val c = data.context ?: invalid("Falta el contexto.")
                ProgramCodec.validateLibrary(ProgramLibrary(1, c.programs))
                c.phase?.let(::note); c.rules.forEach(::note); c.goals.forEach(::note)
                results(c.history)
                unique(c.measurements.map { it.id })
                c.measurements.forEach { m ->
                    id(m.id); date(m.measuredAt); note(m.metric); note(m.unit); number(m.value)
                    listOfNotNull(m.method, m.label, m.timeOfDay, m.device, m.notes).forEach(::note)
                    requireValid(m.unit != "PERCENT" || m.value <= 100, "Un porcentaje no puede superar 100.")
                }
                c.outlines.forEach(PlanOutlines::validate)
                c.previousOutlines.forEach(PlanOutlines::validate)
                requireValid(c.outlines.map { it.programId }.distinct().size == c.outlines.size, "Dos planes para el mismo programa.")
                c.nextWeeks.forEach { b ->
                    requireValid(c.outlines.any { it.id == b.outlineId && it.version == b.outlineVersion && it.programId == b.programId },
                        "La próxima semana se refiere a un plan que no está en el contexto.")
                    note(b.message); b.target?.let { t -> requireValid(t.number == b.weekNumber, "Próxima semana incoherente.") }
                    val attempts = b.referenceAttempts
                    requireValid(if (attempts == null) b.referenceAttempt == null else attempts.size in 2..MAX_WEEK_ATTEMPTS &&
                        attempts.map { it.number } == (1..attempts.size).toList() && b.referenceAttempt in 1..attempts.size, "Intentos de la semana de referencia incoherentes.")
                    attempts?.forEach { a -> a.sessionIds.forEach(::id); a.firstSessionAt?.let(::date); a.lastSessionAt?.let(::date) }
                }
                c.historySummary?.let(::summary)
            }
            ExchangeType.WeekProposal -> {
                val p = data.proposal ?: invalid("Falta la propuesta.")
                id(p.id); id(p.programId); id(p.blockId); note(p.source)
                requireValid(p.version > 0, "La versión de propuesta debe ser positiva.")
                p.differences.forEach(::note); p.reasons.forEach(::note)
                ProgramCodec.validate(TrainingProgram(p.programId, "Propuesta", listOf(TrainingBlock(p.blockId, "Bloque", listOf(p.week)))))
            }
            ExchangeType.TrainingResults -> results(data.results ?: invalid("Faltan los resultados."))
            ExchangeType.PlanOutline -> PlanOutlines.validate(data.outline ?: invalid("Falta el plan."))
        }
    }
    private fun summary(s: HistorySummary) {
        fun ok(valid: Boolean) = requireValid(valid, "Resumen del historial incoherente.")
        fun period(from: String, to: String) { date(from); date(to); ok(Instant.parse(from) <= Instant.parse(to)) }
        ok(s.completeWeeks > 0 && s.sessions > 0 && s.weeks.isNotEmpty()); period(s.from, s.to); note(s.message)
        ok(s.weeks.map { it.n } == (1..s.weeks.size).toList())
        s.weeks.forEach { w ->
            id(w.programId); id(w.weekId); note(w.name); period(w.from, w.to)
            ok((w.number ?: 1) > 0 && (w.days ?: 1) > 0 && w.trainedDays >= 0 && w.attempt in 1..MAX_WEEK_ATTEMPTS)
            w.cardio.forEach { c ->
                note(c.modality); c.notes.forEach(::note); ok(c.sessions > 0 && (c.durationSeconds ?: 0) >= 0)
                c.distances.forEach { d -> number(d.value); ok(d.unit in listOf("M", "KM", "MI")) }
                unique(c.distances.map { it.unit })
            }
        }
        unique(s.exercises.map { it.exerciseId })
        s.exercises.forEach { e ->
            id(e.exerciseId); note(e.name); unique(e.weeks.map { "${it.n}" })
            e.weeks.forEach { w ->
                ok(w.n in 1..s.weeks.size && w.sets >= 0 && w.omitted >= 0); date(w.date); w.notes.forEach(::note)
                unique(w.top.map { "${it.unit} ${it.basis}" })
                w.top.forEach { t ->
                    number(t.value); ok(t.reps.isNotEmpty() && t.reps.all { it in 0..1000 } && (t.rir ?: 0) in 0..10)
                    ok(when (t.unit) {
                        LoadUnit.KG, LoadUnit.LB -> t.basis != LoadBasis.MACHINE_SETTING && t.basis != LoadBasis.BODYWEIGHT
                        LoadUnit.MACHINE_SETTING -> t.basis == LoadBasis.MACHINE_SETTING
                        LoadUnit.BODYWEIGHT -> t.basis == LoadBasis.BODYWEIGHT
                    })
                }
            }
        }
        unique(s.programs.map { it.id })
        s.programs.forEach { p -> id(p.id); note(p.name); p.blocks.forEach { b -> id(b.id); note(b.name); ok(b.weeks > 0) } }
        s.previousPlans.forEach { p -> id(p.id); id(p.programId); note(p.name); ok(p.version > 0) }
        s.comments.forEach { c -> date(c.date); c.exerciseId?.let(::id); note(c.text) }
        s.measurements.forEach { m ->
            ok(m.month.matches(MONTH) && m.count > 0 && m.min <= m.max); note(m.metric); note(m.unit)
            listOf(m.mean, m.min, m.max).forEach(::number); (listOfNotNull(m.method, m.label) + m.notes).forEach(::note)
        }
    }
    private fun results(r: TrainingResults) {
        unique(r.sessions.map { it.id })
        r.sessions.forEach { s ->
            id(s.id); s.sessionPlanId?.let(::id); s.programId?.let(::id); s.startedAt?.let(::date); s.endedAt?.let(::date); s.notes?.let(::note)
            requireValid(s.weekAttempt in 1..MAX_WEEK_ATTEMPTS, "Intento de semana fuera de rango.")
            if (s.startedAt != null && s.endedAt != null) requireValid(Instant.parse(s.startedAt) <= Instant.parse(s.endedAt), "Fechas de sesión invertidas.")
            unique(s.sets.map { it.id } + s.cardio.map { it.id })
            s.sets.forEach { set ->
                id(set.id); id(set.exerciseId); set.prescriptionId?.let(::id); set.completedAt?.let(::date); set.notes?.let(::note)
                // Reuse prescription ranges and unit/basis invariants without mixing performed and prescribed data.
                ProgramCodec.validate(TrainingProgram("validation-program", "Resultado", listOf(TrainingBlock("validation-block", "Bloque", listOf(
                    WeekPlan("validation-week", "Semana", 1, listOf(SessionPlan("validation-day", "Día", listOf(
                        ExercisePrescription("validation-exercise", "exercise", "Ejercicio", listOf(SetPrescription("validation-set", set.reps?.takeIf { it != 0 }, set.rir, set.load)))
                    ))))
                )))))
                requireValid(set.reps == null || set.reps in 0..1000, "Repeticiones de resultado fuera de rango.")
            }
            s.cardio.forEach { c ->
                id(c.id); c.notes?.let(::note)
                requireValid(c.durationSeconds == null || c.durationSeconds in 0..604800, "Duración de cardio fuera de rango.")
                requireValid((c.distance == null) == (c.distanceUnit == null), "La distancia necesita valor y unidad.")
                c.distance?.let(::number)
                requireValid(c.distanceUnit == null || c.distanceUnit in listOf("M", "KM", "MI"), "Unidad de distancia no compatible.")
            }
        }
        r.demo?.let { d ->
            requireValid(d.loadUnit == "KG" && d.loadBasis == "UNSPECIFIED" && d.loadScale == 10, "Unidades de demo incompatibles.")
            val s = d.state
            requireValid(s.phase != com.example.workoutpoc.domain.Phase.ActiveCardio, "El demo v1 no contiene pasos de cardio.")
            requireValid(s.index in 0..7 && s.revision >= 0, "Estado de demo fuera de rango.")
            fun values(v: DemoSetValuesV1) {
                requireValid(v.weightTenths in 0..20000 && v.reps in 0..1000 && v.rir in 0..4, "Valores de demo fuera de rango.")
            }
            values(s.values)
            unique(s.records.map { it.index.toString() })
            s.records.forEach { record ->
                requireValid(record.index in 0..6 && record.number in 1..7 && record.completedAtMillis >= 0, "Registro de demo fuera de rango.")
                note(record.exercise); values(record.values)
            }
        }
    }
    /** Compiled once: a long history has thousands of IDs. */
    private val ID = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    private val MONTH = Regex("\\d{4}-(0[1-9]|1[0-2])")
    private fun id(value: String) = requireValid(value.matches(ID), "ID de intercambio no válido.")
    private fun unique(ids: List<String>) = requireValid(ids.distinct().size == ids.size, "IDs duplicados en el intercambio.")
    private fun note(value: String) = requireValid(value.isNotBlank() && value.length <= 10000, "Texto vacío o demasiado largo.")
    private fun number(value: Double) = requireValid(value.isFinite() && value >= 0 && value <= 1e9, "Valor numérico fuera de rango.")
    private fun date(value: String) { try { Instant.parse(value) } catch (_: Exception) { invalid("Fecha no válida: usa ISO-8601 con zona horaria.") } }
    private fun requireValid(ok: Boolean, message: String) { if (!ok) invalid(message) }
    private fun invalid(message: String): Nothing = throw ProgramValidationException(message)
}

/** Redaction is a different package; stable derived identity makes repeated exports idempotent. */
object ExchangePrivacy {
    fun forExport(data: ExchangePackage, includeMeasurements: Boolean): ExchangePackage {
        val context = data.context ?: return data
        if (includeMeasurements || !context.hasMeasurements) return data
        val redacted = data.copy(context = context.copy(measurements = emptyList(), historySummary = context.historySummary?.copy(measurements = emptyList())))
        return redacted.copy(importId = java.util.UUID.nameUUIDFromBytes(
            ExchangeCodec.json.encodeToString(redacted).toByteArray(Charsets.UTF_8)).toString())
    }
}
