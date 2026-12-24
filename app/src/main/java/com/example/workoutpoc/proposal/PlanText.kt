package com.example.workoutpoc.proposal

import com.example.workoutpoc.domain.rirLabel
import com.example.workoutpoc.planning.CardioPrescription
import com.example.workoutpoc.planning.DEFAULT_REST_SECONDS
import com.example.workoutpoc.planning.LoadBasis
import com.example.workoutpoc.planning.LoadUnit
import com.example.workoutpoc.planning.PrescribedLoad
import com.example.workoutpoc.planning.SetKind
import com.example.workoutpoc.planning.SetPrescription
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/*
 * How a prescription is written for the person in the proposal review: "3 × 10 · 65 kg · RIR 2 · descanso 2 min".
 * Enum names and identifiers never appear, and numbers use a decimal comma whatever the device language.
 */

internal fun amountText(value: Double): String =
    BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('.', ',')

/** A converted weight, only to give an idea of it: whole, or with one decimal below 10. */
internal fun roundedText(value: Double): String =
    amountText(BigDecimal.valueOf(value).setScale(if (value < 10) 1 else 0, RoundingMode.HALF_UP).toDouble())

/** Unit and basis of a load, for after the number. The total weight is the ordinary case, so it is not spelled out. */
internal fun unitText(unit: LoadUnit, basis: LoadBasis): String = when (unit) {
    LoadUnit.KG, LoadUnit.LB -> (if (unit == LoadUnit.KG) "kg" else "lb") + when (basis) {
        LoadBasis.PER_SIDE -> " por lado"; LoadBasis.PER_HAND -> " por mano"; else -> ""
    }
    LoadUnit.MACHINE_SETTING -> "posición de máquina"
    LoadUnit.BODYWEIGHT -> "peso corporal"
}

internal fun loadText(load: PrescribedLoad?): String = when {
    load == null -> "sin carga indicada"
    load.unit == LoadUnit.MACHINE_SETTING -> "posición ${amountText(load.value)}"
    load.unit == LoadUnit.BODYWEIGHT -> if (load.value == 0.0) "peso corporal" else "peso corporal + ${amountText(load.value)} kg"
    else -> "${amountText(load.value)} ${unitText(load.unit, load.basis)}"
}

/** Whole minutes as minutes; shorter or uneven rests stay in seconds, as they are said in the gym. */
internal fun restText(seconds: Int): String =
    if (seconds >= 60 && seconds % 60 == 0) "${seconds / 60} min" else "$seconds s"

internal fun cardioTimeText(seconds: Int): String = if (seconds % 60 == 0) "${seconds / 60} min" else "$seconds s"

internal fun cardioText(cardio: CardioPrescription): String = "${cardio.modality} · ${cardioTimeText(cardio.durationSeconds)}"

internal fun rirText(rir: Int?): String = rir?.let { rirLabel(it) } ?: "sin indicar"

internal val SetPrescription.rest get() = restSeconds ?: DEFAULT_REST_SECONDS

/** Consecutive identical sets as one line. Only work sets show RIR: warm-up and approach sets are not taken near failure. */
data class SetGroup(val kind: SetKind, val firstSet: Int, val count: Int, val text: String) {
    val lastSet get() = firstSet + count - 1
    /** "Aproximación" or "Calentamiento"; null for work sets, which need no name. */
    val label get() = when (kind) { SetKind.WORK -> null; SetKind.WARMUP -> "Calentamiento"; SetKind.APPROACH -> "Aproximación" }
}

fun groupSets(sets: List<SetPrescription>): List<SetGroup> {
    fun key(s: SetPrescription) = listOf(s.kind, s.reps, s.rir, s.load, s.rest)
    val out = mutableListOf<SetGroup>()
    var start = 0
    while (start < sets.size) {
        val set = sets[start]
        var end = start
        while (end + 1 < sets.size && key(sets[end + 1]) == key(set)) end++
        val count = end - start + 1
        out += SetGroup(set.kind, start + 1, count, listOfNotNull(
            "$count × ${set.reps ?: "repeticiones sin indicar"}", loadText(set.load),
            if (set.kind == SetKind.WORK) "RIR ${rirText(set.rir)}" else null,
            if (set.rest == 0) "sin descanso" else "descanso ${restText(set.rest)}").joinToString(" · "))
        start = end + 1
    }
    return out
}

private val SPANISH = Locale.forLanguageTag("es")
private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", SPANISH)
private val DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", SPANISH)

internal fun dateText(millis: Long): String = DATE.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
internal fun dateTimeText(millis: Long): String = DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
/** Date of an ISO-8601 instant with zone, as exchange packages carry it; null when it is written some other way. */
internal fun isoDateText(iso: String): String? = try { DATE.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME.parse(iso, Instant::from).atZone(ZoneId.systemDefault())) }
    catch (_: DateTimeParseException) { null }

private val RECORDED_UNIT = Regex("""\b(KG|LB|MACHINE_SETTING|BODYWEIGHT) (TOTAL|PER_SIDE|PER_HAND|BODYWEIGHT|MACHINE_SETTING)\b""")
private val UNKNOWN_EXERCISE_ID = Regex(""" \([A-Za-z0-9][A-Za-z0-9._:-]{0,127}\)(?= no (?:aparece|está) en)""")
private val LAST_EXPOSURE = Regex("""Última exposición (\d{4}-\d{2}-\d{2}): (?:máx\. )?""")

internal fun recordedUnitText(unit: String, basis: String): String = unitText(LoadUnit.valueOf(unit), LoadBasis.valueOf(basis))

/**
 * A sentence recorded by the rules or the comparison, for the person: decisions keep these strings forever, so the
 * units, identifiers and dates an older version wrote into them are translated when shown, never in the stored data.
 */
internal fun plainText(recorded: String): String = recorded
    .replace(RECORDED_UNIT) { recordedUnitText(it.groupValues[1], it.groupValues[2]) }
    .replace(Regex("""\bKG\b"""), "kg").replace(Regex("""\bLB\b"""), "lb")
    .replace(UNKNOWN_EXERCISE_ID, "")
    .replace(LAST_EXPOSURE) { m -> "Última vez (${DATE.format(LocalDate.parse(m.groupValues[1]))}): " }
    .replace("RIR mín.", "RIR mínimo")
    .replace("Sin historial registrado para este ejercicio en el dispositivo.", "Sin registros de este ejercicio en el dispositivo.")
    .replace(Regex("""(?<!\.)\.\.(?!\.)"""), ".")
    .trim()

/** Keeps each number with its unit when a prescription needs two lines: "RIR 2" or "90 s" never split. */
internal fun unbroken(text: String): String = text.replace(Regex("(?<=\\d) (?=[a-z×])|(?<=×) (?=\\d)|(?<=RIR|descanso) (?=\\d)"), "\u00A0")
