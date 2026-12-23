package com.example.workoutpoc.body

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One value of a visit: a metric in the unit it is read in. [name] is set only for an older "other" measurement. */
@Serializable data class VisitField(val metric: BodyMetric, val unit: MeasureUnit, val name: String? = null) {
    val title: String get() = name ?: when (metric) {
        BodyMetric.BODY_MASS -> "Peso"
        BodyMetric.BODY_FAT -> "Grasa"
        // A percentage of the weight and a measured mass are different readings, so they never share a name.
        BodyMetric.MUSCLE_MASS -> if (unit == MeasureUnit.PERCENT) "Músculo" else "Masa muscular medida"
        else -> metric.label
    }

    companion object {
        val Weight = VisitField(BodyMetric.BODY_MASS, MeasureUnit.KG)
        val Fat = VisitField(BodyMetric.BODY_FAT, MeasureUnit.PERCENT)
        val Muscle = VisitField(BodyMetric.MUSCLE_MASS, MeasureUnit.PERCENT)
        val Visceral = VisitField(BodyMetric.VISCERAL_FAT, MeasureUnit.RATING)
        /** What the form asks for, in its order. */
        val entered = listOf(Weight, Fat, Muscle, Visceral)
    }
}

val BodyMeasurement.field: VisitField get() = VisitField(metric, unit, label)
fun BodyMeasurement.day(zone: ZoneId): LocalDate = Instant.ofEpochMilli(measuredAtMillis).atZone(zone).toLocalDate()

/** A mass worked out from the weight and a percentage of the same visit. */
enum class CalculatedMass(val label: String) { FAT("Masa grasa"), MUSCLE("Masa muscular"), FAT_FREE("Masa libre de grasa") }

/** Only what the inputs allow: without a weight or its percentage a mass is absent, never estimated. */
fun calculateMasses(weight: Double?, fatPercent: Double?, musclePercent: Double?): Map<CalculatedMass, Double> = buildMap {
    if (weight == null) return@buildMap
    fatPercent?.let { put(CalculatedMass.FAT, weight * it / 100) }
    musclePercent?.let { put(CalculatedMass.MUSCLE, weight * it / 100) }
    fatPercent?.let { put(CalculatedMass.FAT_FREE, weight - weight * it / 100) }
}

/** A calculated mass in the unit of the weight it comes from. [method] is the one behind its percentage. It is shown, never stored. */
data class Calculated(val mass: CalculatedMass, val value: Double, val unit: MeasureUnit, val method: MeasureMethod)

/** What was measured on one day; each field appears at most once (see [visits]). */
data class BodyVisit(val date: LocalDate, val measurements: List<BodyMeasurement>) {
    val id: String get() = measurements.first().id
    operator fun get(field: VisitField): BodyMeasurement? = measurements.find { it.field == field }
    val methods: List<MeasureMethod> get() = measurements.map { it.method }.distinct()
    /** The method of the body composition, or of the weight when nothing else was measured. */
    val mainMethod: MeasureMethod get() = (VisitField.entered.drop(1).firstNotNullOfOrNull(::get) ?: measurements.first()).method
    val calculated: List<Calculated> get() {
        // An older weight in lb gives masses in lb: nothing is converted.
        val weight = this[VisitField.Weight] ?: measurements.find { it.metric == BodyMetric.BODY_MASS } ?: return emptyList()
        val fat = this[VisitField.Fat]
        val muscle = this[VisitField.Muscle]
        return calculateMasses(weight.value, fat?.value, muscle?.value).map { (mass, value) ->
            Calculated(mass, value, weight.unit, (if (mass == CalculatedMass.MUSCLE) muscle else fat)!!.method)
        }
    }
}

private val BodyMeasurement.order: Int get() = VisitField.entered.indexOf(field).takeIf { it >= 0 } ?: (VisitField.entered.size + metric.ordinal)

/**
 * Measurements grouped by day, newest first. A day where a field was read more than once is split by method, and then
 * by repetition, so a visit never holds two values for the same thing and a calculation never has to choose one.
 */
fun visits(log: MeasurementLog, zone: ZoneId): List<BodyVisit> =
    log.measurements.groupBy { it.day(zone) }.toSortedMap(reverseOrder()).flatMap { (date, all) ->
        val groups = if (all.distinctBy { it.field }.size == all.size) listOf(all) else all.groupBy { it.method }.values.flatMap { same ->
            val seen = mutableMapOf<VisitField, Int>()
            same.groupBy { m -> (seen[m.field] ?: 0).also { seen[m.field] = it + 1 } }.values
        }
        groups.map { group -> BodyVisit(date, group.sortedBy { it.order }) }
    }

enum class TrendKind { MEASURED, CALCULATED, OLDER }
data class TrendPoint(val atMillis: Long, val value: Double)

/**
 * One line of the trends: a single quantity, unit and [method], oldest point first. Weight has no [method], since it is
 * one line whatever weighed it; [joinsMethods] tells when more than one did.
 */
data class BodyTrend(val title: String, val kind: TrendKind, val unit: MeasureUnit, val method: MeasureMethod?, val points: List<TrendPoint>,
                     val joinsMethods: Boolean = false)

/** A weight means the same whatever weighed it; body composition does not. */
private val VisitField.sameForEveryMethod: Boolean get() = metric == BodyMetric.BODY_MASS

/**
 * Every series that can be read as a trend. Units are never mixed nor converted, and methods only meet in the weight,
 * which takes the latest reading of each day (the last one stored if their times are equal).
 */
fun trends(log: MeasurementLog, zone: ZoneId): List<BodyTrend> {
    fun <K> Iterable<Pair<K, TrendPoint>>.series(make: (K, List<TrendPoint>) -> BodyTrend) =
        groupBy({ it.first }, { it.second }).map { (key, points) -> make(key, points.sortedBy { it.atMillis }) }
            // Of the methods of one quantity, the one in use now goes first.
            .sortedByDescending { it.points.last().atMillis }
    val measured = log.measurements.sortedBy { it.order }.groupBy { it.field }.flatMap { (field, all) ->
        val kind = if (field in VisitField.entered) TrendKind.MEASURED else TrendKind.OLDER
        if (field.sameForEveryMethod) {
            val daily = all.sortedBy { it.measuredAtMillis }.groupBy { it.day(zone) }.map { (_, day) -> day.last() }
            listOf(BodyTrend(field.title, kind, field.unit, null, daily.map { TrendPoint(it.measuredAtMillis, it.value) },
                joinsMethods = daily.distinctBy { it.method }.size > 1))
        } else all.map { it.method to TrendPoint(it.measuredAtMillis, it.value) }.series { method, points ->
            BodyTrend(field.title, kind, field.unit, method, points)
        }
    }
    val calculated = visits(log, zone).flatMap { v -> v.calculated.map { it to v.measurements.maxOf { m -> m.measuredAtMillis } } }
    val masses = CalculatedMass.entries.flatMap { mass ->
        calculated.filter { it.first.mass == mass }.map { (c, at) -> (c.unit to c.method) to TrendPoint(at, c.value) }
            .series { (unit, method), points -> BodyTrend(mass.label, TrendKind.CALCULATED, unit, method, points) }
    }
    return (measured + masses).sortedBy { it.kind }
}

// --- Text ------------------------------------------------------------------------------------------------------------

private val Spanish = Locale.forLanguageTag("es")
private val DayMonth = DateTimeFormatter.ofPattern("d MMM", Spanish)
private val DayMonthYear = DateTimeFormatter.ofPattern("d MMM yyyy", Spanish)

fun fullDate(date: LocalDate): String = date.format(DayMonthYear)
/** Without the year when it is the one of [near], which the reader already has in view. */
fun shortDate(date: LocalDate, near: LocalDate): String = date.format(if (date.year == near.year) DayMonth else DayMonthYear)

fun numberText(value: Double, decimals: Int = 2): String =
    BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('.', ',')

/** A number never ends a line without its unit. */
const val NBSP = "\u00A0"

fun measureText(value: Double, unit: MeasureUnit, decimals: Int = 2): String =
    if (unit == MeasureUnit.RATING) "${unit.label}$NBSP${numberText(value, decimals)}" else "${numberText(value, decimals)}$NBSP${unit.label}"

fun signedText(change: Double, decimals: Int = 2): String = (if (change > 0) "+" else "−") + numberText(kotlin.math.abs(change), decimals)

/** A signed difference with its unit. Between two percentages it is in points, so it does not read as a relative change. */
fun changeText(change: Double, unit: MeasureUnit, decimals: Int = 2): String {
    val number = numberText(kotlin.math.abs(change), decimals)
    if (number == "0") return "sin cambio"
    return signedText(change, decimals) + NBSP + when (unit) {
        MeasureUnit.PERCENT -> if (number == "1") "punto" else "puntos"
        MeasureUnit.RATING -> if (number == "1") "nivel" else "niveles"
        else -> unit.label
    }
}

/** The number typed with a comma or a point; null when it is not one. */
fun parseNumber(text: String): Double? =
    text.trim().takeIf { it.matches(Regex("""\d{1,5}([.,]\d{0,2})?""")) }?.replace(',', '.')?.toDouble()

// --- Form ------------------------------------------------------------------------------------------------------------

/** The latest value on or before a new visit's date. Not [comparable] when another method was used. */
data class Reference(val value: Double, val date: LocalDate, val method: MeasureMethod, val comparable: Boolean)

/**
 * What the user did in the form, as plain values so it survives rotation and process death. A field missing from
 * [typed] still shows its starting value; [confirmed] fields were left as they were on purpose.
 */
@Serializable data class VisitDraft(
    val date: String, val method: MeasureMethod?, val fasted: Boolean? = null, val notes: String = "",
    val typed: Map<VisitField, String> = emptyMap(), val confirmed: Set<VisitField> = emptySet()
)

/** The method of the latest visit, or bioimpedance, which is what a home composition scale uses. */
fun lastMethod(log: MeasurementLog, zone: ZoneId): MeasureMethod =
    visits(log, zone).firstOrNull { v -> v.measurements.any { it.field in VisitField.entered } }?.mainMethod ?: MeasureMethod.BIA

fun startingDraft(log: MeasurementLog, zone: ZoneId, editing: BodyVisit?, today: LocalDate): VisitDraft =
    if (editing == null) VisitDraft(today.toString(), lastMethod(log, zone))
    else VisitDraft(editing.date.toString(), editing.methods.singleOrNull(), editing.measurements.map { it.fasted }.distinct().singleOrNull(),
        editing.measurements.mapNotNull { it.notes }.distinct().joinToString("\n"))

/**
 * The rules of the visit form, apart from its layout. A new visit starts from the previous values, which only count
 * once the user has typed or confirmed them ([isReviewed]). Correcting a visit ([editing]) starts from its own values
 * and also offers whatever an older version of the app recorded that day.
 */
class VisitForm(private val log: MeasurementLog, private val zone: ZoneId, val editing: BodyVisit?, val draft: VisitDraft, today: LocalDate) {
    private val start = startingDraft(log, zone, editing, today)
    val date: LocalDate = LocalDate.parse(draft.date)
    val fields: List<VisitField> = VisitField.entered + editing?.measurements.orEmpty().map { it.field }.filterNot { it in VisitField.entered }

    fun reference(field: VisitField): Reference? {
        val earlier = log.measurements.filter { it.field == field && !it.day(zone).isAfter(date) }.sortedBy { it.measuredAtMillis }
        val comparable = earlier.lastOrNull { field.sameForEveryMethod || it.method == draft.method }
        return (comparable ?: earlier.lastOrNull())?.let { Reference(it.value, it.day(zone), it.method, comparable != null) }
    }

    /** The value a new visit would correct: the same field, day and method, already stored. */
    private fun stored(field: VisitField): BodyMeasurement? =
        log.measurements.lastOrNull { editing == null && it.field == field && it.method == draft.method && it.day(zone) == date }
    val correctsStored: Boolean get() = fields.any { stored(it) != null }

    private fun startingValue(field: VisitField): Double? = if (editing != null) editing[field]?.value else reference(field)?.value
    fun text(field: VisitField): String = draft.typed[field] ?: startingValue(field)?.let { numberText(it) }.orEmpty()
    fun value(field: VisitField): Double? = draft.typed[field].let { if (it == null) startingValue(field) else parseNumber(it) }
    fun isReviewed(field: VisitField): Boolean =
        editing != null || field in draft.typed || field in draft.confirmed || stored(field) != null
    /** Values carried over from the previous visit that the user has not looked at. */
    val unreviewed: List<VisitField> get() = fields.filter { value(it) != null && !isReviewed(it) }

    val dirty: Boolean get() = draft.date != start.date || draft.method != start.method || draft.fasted != start.fasted ||
        draft.notes.trim() != start.notes || draft.typed.any { (field, text) -> text != startingValue(field)?.let { numberText(it) }.orEmpty() }

    /** Why a field cannot be saved. While [typing] only what more digits cannot fix is reported. */
    fun problem(field: VisitField, typing: Boolean = false): String? {
        val text = text(field)
        if (text.isBlank()) return null
        val value = value(field) ?: return if (typing) null else "Escribe un número, por ejemplo 81,2."
        // A stored value nobody is changing never blocks the correction of another.
        if (editing != null && editing[field]?.value == value) return shareProblem(field)
        val range = PLAUSIBLE[field] ?: return when {
            field.unit == MeasureUnit.PERCENT && value > 100 -> "Un porcentaje no puede superar 100."
            value > 10_000 -> "Es demasiado alto."
            else -> null
        }
        return when {
            value > range.endInclusive -> {
                val meant = listOf(10, 100).map { value / it }.find { it in range }
                if (meant != null) "${measureText(value, field.unit)} no parece real. ¿Querías decir ${numberText(meant)}?" else limits(field, range)
            }
            value < range.start -> if (typing) null else limits(field, range)
            else -> shareProblem(field)
        }
    }

    private fun limits(field: VisitField, range: ClosedFloatingPointRange<Double>) =
        "Debe estar entre ${numberText(range.start)} y ${numberText(range.endInclusive)}${if (field.unit == MeasureUnit.RATING) "" else " " + field.unit.label}."

    /** Fat and muscle are parts of one body: together they cannot exceed it. */
    private fun shareProblem(field: VisitField): String? {
        val shares = listOf(VisitField.Fat, VisitField.Muscle)
        if (field !in shares || (editing != null && shares.all { value(it) == editing[it]?.value })) return null
        val sum = (value(VisitField.Fat) ?: return null) + (value(VisitField.Muscle) ?: return null)
        return if (sum > 100) "Grasa y músculo suman ${numberText(sum)} %. Revisa los dos." else null
    }

    val firstProblem: VisitField? get() = fields.firstOrNull { problem(it) != null }

    /** What keeps the visit as a whole from being saved, once each field is right. */
    val visitProblem: String? get() = when {
        fields.all { text(it).isBlank() } -> if (editing == null) "Escribe al menos un valor." else "Deja al menos un valor. Para borrarlo todo, elimina la medición."
        clashes() -> "Ya hay otra medición del ${fullDate(date)} con ese método. Corrige esa o elige otra fecha."
        else -> null
    }

    private fun clashes(): Boolean {
        if (editing == null) return false
        fun key(m: BodyMeasurement) = Triple(m.day(zone), m.field, m.method)
        val own = editing.measurements.associateBy { it.id }
        val others = log.measurements.filterNot { it.id in own }.map(::key).toSet()
        return change(Long.MAX_VALUE, { "new" }).save.any { m -> key(m) in others && own[m.id]?.let(::key) != key(m) }
    }

    /** Weight behind the calculated masses: kg, or lb in a visit that only has that. */
    private val weightField: VisitField get() = fields.filter { it.metric == BodyMetric.BODY_MASS }.let { all -> all.find { value(it) != null } ?: all.first() }
    val massUnit: MeasureUnit get() = weightField.unit
    /** Follows what is typed. A value still carried over from another day is left out, so dates are never mixed. */
    val masses: Map<CalculatedMass, Double> get() {
        fun usable(field: VisitField) = value(field)?.takeIf { isReviewed(field) && problem(field) == null }
        return calculateMasses(usable(weightField), usable(VisitField.Fat), usable(VisitField.Muscle))
    }

    /** The line under a field's name: where its value comes from and how it compares with the previous one. */
    fun note(field: VisitField): String? {
        val value = value(field)
        if (editing != null) {
            val before = editing[field] ?: return hint(field)
            return when (value) {
                null -> "Había ${measureText(before.value, field.unit)}. Se eliminará al guardar."
                before.value -> before.method.label.takeIf { draft.method == null }
                else -> "Antes: ${measureText(before.value, field.unit)}"
            }
        }
        stored(field)?.let { old ->
            return when (value) {
                null -> "Se conserva ${measureText(old.value, field.unit)}"
                old.value -> "Ya guardado ese día"
                else -> "Guardado: ${measureText(old.value, field.unit)}. Se corregirá."
            }
        }
        val ref = reference(field) ?: return hint(field)
        val day = if (ref.date == date) "Ese día" else shortDate(ref.date, date)
        val before = "$day: ${measureText(ref.value, field.unit)}"
        return when {
            value == null -> before
            !isReviewed(field) -> "Valor del ${shortDate(ref.date, date)}, sin revisar"
            !ref.comparable -> "$before con ${ref.method.label}"
            value == ref.value -> "Igual que el ${shortDate(ref.date, date)}"
            // The unit is already in the value beside it.
            else -> "$before (${signedText(value - ref.value)})"
        }
    }

    private fun hint(field: VisitField) = if (field == VisitField.Visceral) "Nivel de la báscula (1 a 59)" else null

    /**
     * The store change that saves this form at [now], leaving out the [skip] fields. In a new visit an empty field
     * changes nothing; only a correction deletes, for the values the user emptied. Date, method, fasting and notes of a
     * stored measurement change only when the user changed them.
     */
    fun change(now: Long, newId: () -> String, skip: Set<VisitField> = emptySet()): VisitChange {
        val remove = mutableSetOf<String>()
        val notes = draft.notes.trim().ifEmpty { null }
        val save = fields.filterNot { it in skip }.mapNotNull { field ->
            val old = if (editing != null) editing[field] else stored(field)
            val value = value(field)
            if (value == null) { if (editing != null && old != null) remove += old.id; return@mapNotNull null }
            val new = if (old == null) {
                val at = if (editing != null && draft.date == start.date) editing.measurements.first().measuredAtMillis else timeOf(now)
                BodyMeasurement(newId(), at, field.metric, value, field.unit, draft.method ?: editing!!.mainMethod, field.name, draft.fasted, notes = notes)
            } else old.copy(value = value,
                measuredAtMillis = if (draft.date != start.date && editing != null) timeOf(now) else old.measuredAtMillis,
                method = if (draft.method != start.method) draft.method ?: old.method else old.method,
                fasted = if (draft.fasted != start.fasted) draft.fasted else old.fasted,
                notes = if (draft.notes.trim() != start.notes) notes else old.notes)
            new.takeIf { it != old }
        }
        return VisitChange(save, remove)
    }

    /** Only the day is asked for. Noon keeps that day when the time is exported in UTC; it is never later than [now]. */
    private fun timeOf(now: Long): Long = minOf(date.atTime(LocalTime.NOON).atZone(zone).toInstant().toEpochMilli(), now)

    companion object {
        /**
         * What a home scale can plausibly show. Checked on what is typed, never on what is stored, so existing files
         * always stay readable.
         */
        private val PLAUSIBLE = mapOf(VisitField.Weight to 20.0..300.0, VisitField.Fat to 2.0..75.0, VisitField.Muscle to 5.0..95.0,
            VisitField.Visceral to 1.0..59.0)
    }
}
