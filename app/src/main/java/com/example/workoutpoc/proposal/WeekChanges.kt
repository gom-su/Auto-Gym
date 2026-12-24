package com.example.workoutpoc.proposal

import com.example.workoutpoc.exchange.WeekProposal
import com.example.workoutpoc.planning.CardioPrescription
import com.example.workoutpoc.planning.ExercisePrescription
import com.example.workoutpoc.planning.LoadBasis
import com.example.workoutpoc.planning.LoadUnit
import com.example.workoutpoc.planning.PrescribedLoad
import com.example.workoutpoc.planning.SetKind
import com.example.workoutpoc.planning.WeekPlan
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt

/** Which way something moves against the base week. [ADJUST] changes without clearly asking for more or less. */
@Serializable enum class Direction { UP, DOWN, SWAP, NEW, REMOVED, ADJUST }

@Serializable enum class ChangedField { LOAD, SETS, REPS, RIR, REST, APPROACH, CARDIO }

/** One prescribed value before and after, ready to read: "60 → 65 kg", "RIR 2 → 1". */
@Serializable data class ValueChange(
    val field: ChangedField, val before: String, val after: String, val unit: String = "", val prefix: String = ""
)

/**
 * One difference of the proposed week: an exercise on one day, or that day's cardio when [exerciseId] is null.
 * Everything the review says about it is here, so a decision can keep the entry and still be readable when the base
 * week, the history or the proposal are gone. [reason] is only what the agent wrote; it is null when it gave none.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class WeekChange(
    val direction: Direction, val exerciseId: String?, val name: String,
    /** Day of the proposed week and prescription in it; null for something the week no longer has. */
    val dayId: String? = null, val dayName: String? = null, val prescriptionId: String? = null,
    val values: List<ValueChange> = emptyList(),
    /** What this takes the place of, for a [Direction.SWAP]. */
    val replaces: String? = null,
    /** The whole prescription in the base week, one line per group of equal sets. */
    val before: List<String> = emptyList(),
    val reason: String? = null,
    /** How the agent itself described this change. */
    val statement: String? = null,
    /** What the device has recorded about the exercise. */
    val evidence: String? = null,
    /** Why the load is in another unit, when it is the one the person uses. Written only then, so other decisions stay as older versions know them. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val unitNote: String? = null,
    /** How much the real weight changes, in percent, when the load passes between kg and lb: the numbers do not show it. Written only then. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val realPercent: Int? = null
) {
    /** What the two numbers of a load in kg and lb do not say by themselves. */
    val loadNote: String? get() = listOfNotNull(realPercent?.let { "El peso real ${if (it > 0) "sube" else "baja"} ${abs(it)}\u00A0%." }, unitNote).joinToString(" ").ifEmpty { null }
    /** The same weight written in the unit the person uses: nothing else changes, so there is nothing to give a reason for. */
    val onlyUnit get() = unitNote != null && direction == Direction.ADJUST && values.all { it.field == ChangedField.LOAD }
}

/** Compares the proposed week with its base for reading. The rules and their results do not depend on it. */
object WeekChanges {
    private class Occurrence(val day: Int, val exercise: ExercisePrescription)

    fun compare(proposal: WeekProposal, base: WeekPlan?, explanations: List<ExplainedChange>, preferredUnits: Map<String, LoadUnit> = emptyMap()): List<WeekChange> {
        if (base == null) return emptyList()
        val week = proposal.week
        val baseDay = pairDays(base, week)
        val replaced = ProposalExplain.substitutions(base, week).associate { it.new.exerciseId to it.old.exerciseId }
        val pending = base.days.flatMapIndexed { d, day -> day.exercises.map { Occurrence(d, it) } }.toMutableList()
        fun take(match: (Occurrence) -> Boolean): ExercisePrescription? = pending.firstOrNull(match)?.also { pending -= it }?.exercise

        // The same exercise on the same day is matched first; what is left may have moved to another day.
        val previous = mutableMapOf<String, ExercisePrescription>()
        week.days.forEachIndexed { d, day -> day.exercises.forEach { ex ->
            take { it.exercise.exerciseId == ex.exerciseId && it.day == baseDay[d] }?.let { previous[ex.id] = it }
        } }
        week.days.forEach { day -> day.exercises.filter { it.id !in previous }.forEach { ex ->
            take { it.exercise.exerciseId == ex.exerciseId }?.let { previous[ex.id] = it }
        } }

        val out = mutableListOf<WeekChange>()
        week.days.forEachIndexed { d, day ->
            day.exercises.forEach { ex ->
                val old = previous[ex.id]
                val swapped = if (old == null) replaced[ex.exerciseId]?.let { gone ->
                    take { it.exercise.exerciseId == gone && it.day == baseDay[d] } ?: take { it.exercise.exerciseId == gone } } else null
                val values = if (old == null) emptyList() else compareSets(old, ex)
                val direction = when {
                    swapped != null -> Direction.SWAP
                    old == null -> Direction.NEW
                    values.isEmpty() -> return@forEach
                    else -> overall(old, ex, values)
                }
                out += WeekChange(direction, ex.exerciseId, ex.name, day.id, day.name, ex.id, values, swapped?.name,
                    (old ?: swapped)?.let(::setLines).orEmpty(),
                    realPercent = old?.let { unitSwitches(topWorkLoads(it), topWorkLoads(ex)).singleOrNull() }?.takeIf { it.sign != 0 && it.from.value > 0 }?.increasePercent?.roundToInt()?.takeIf { it != 0 },
                    unitNote = preferredUnits[ex.exerciseId]?.takeIf { old != null && it == switchedUnit(topWorkLoads(old), topWorkLoads(ex)) }
                        ?.let { "En ${unitText(it, LoadBasis.TOTAL)}, la unidad que usas en este ejercicio." })
            }
            // What this day had and the proposal no longer has is listed with the day it leaves.
            pending.filter { it.day == baseDay[d] }.forEach { gone -> out += removed(gone.exercise, day.id, day.name) }
            pending.removeAll { it.day == baseDay[d] }
            baseDay[d]?.let { cardioChange(base.days[it].cardio, day.cardio) }?.let { out += it.copy(dayId = day.id, dayName = day.name) }
        }
        pending.forEach { gone -> out += removed(gone.exercise, null, base.days[gone.day].name) }

        val words = AgentWords(proposal.reasons, proposal.differences, subjects(week, out))
        return explain(out, words, explanations)
    }

    private fun removed(ex: ExercisePrescription, dayId: String?, dayName: String) =
        WeekChange(Direction.REMOVED, ex.exerciseId, ex.name, dayId, dayName, before = setLines(ex))

    /** Reason, statement and evidence go with the first entry of each exercise, so nothing is said twice. */
    private fun explain(changes: List<WeekChange>, words: AgentWords, explanations: List<ExplainedChange>): List<WeekChange> {
        val told = mutableSetOf<String>()
        return changes.map { c ->
            val id = c.exerciseId ?: return@map c
            if (!told.add(id)) return@map c
            val computed = explanations.filter { it.exerciseId == id }
            c.copy(reason = words.reason(id) ?: computed.firstNotNullOfOrNull { it.reason }?.let(::plainText),
                statement = words.statement(id), evidence = computed.firstOrNull()?.evidence?.let(::plainText))
        }
    }

    /** Names the agent may use for each exercise, including the one it replaces. */
    fun subjects(week: WeekPlan, changes: List<WeekChange>): Map<String, List<String>> {
        val names = week.days.flatMap { it.exercises }.map { it.exerciseId to it.name } +
            changes.mapNotNull { c -> c.exerciseId?.let { it to c.name } } +
            changes.mapNotNull { c -> c.replaces?.let { c.exerciseId!! to it } }
        return names.groupBy({ it.first }, { it.second }).mapValues { (id, list) -> (list + id).distinct() }
    }

    /** Index of the base day each proposed day continues: the one with the same name, or else the same position. */
    internal fun pairDays(base: WeekPlan, week: WeekPlan): Map<Int, Int> {
        val out = mutableMapOf<Int, Int>()
        fun key(name: String) = name.trim().lowercase()
        week.days.forEachIndexed { d, day ->
            base.days.indices.firstOrNull { it !in out.values && key(base.days[it].name) == key(day.name) }?.let { out[d] = it }
        }
        week.days.indices.filter { it !in out && it in base.days.indices && it !in out.values }.forEach { out[it] = it }
        return out
    }

    private fun setLines(ex: ExercisePrescription) = groupSets(ex.sets).map { g -> (g.label?.let { "$it: " } ?: "") + g.text }

    /** Empty when the prescription is the same. Volume that only follows from more or fewer sets is not a change of its own. */
    private fun compareSets(old: ExercisePrescription, new: ExercisePrescription): List<ValueChange> {
        val b = old.workSets(); val a = new.workSets()
        val out = mutableListOf<ValueChange>()
        loadChange(b.map { it.load }, a.map { it.load })?.let { out += it }
        if (b.size != a.size) out += ValueChange(ChangedField.SETS, "${b.size}", "${a.size}", if (a.size == 1) "serie" else "series")
        fun values(field: ChangedField, prefix: String, unit: String, before: List<String>, after: List<String>, range: (List<String>) -> String) {
            if (before.isEmpty() || after.isEmpty()) return
            val from = range(before); val to = range(after)
            if (from != to) out += ValueChange(field, from, to, unit, prefix)
            // Same range but shared out differently between the same number of sets: "10/10/8 → 10/8/8".
            else if (before.size == after.size && before != after) out += ValueChange(field, before.joinToString("/"), after.joinToString("/"), unit, prefix)
        }
        fun numbers(list: List<String>): String {
            val n = list.map { it.toIntOrNull() ?: return list.distinct().joinToString("/") }
            return if (n.min() == n.max()) "${n.min()}" else "${n.min()}–${n.max()}"
        }
        values(ChangedField.REPS, "", "reps", b.map { it.reps?.toString() ?: "sin indicar" }, a.map { it.reps?.toString() ?: "sin indicar" }, ::numbers)
        values(ChangedField.RIR, "RIR", "", b.map { rirText(it.rir) }, a.map { rirText(it.rir) }, ::numbers)
        values(ChangedField.REST, "descanso", "", b.map { restText(it.rest) }, a.map { restText(it.rest) }) { l ->
            val seconds = (b + a).associate { restText(it.rest) to (it.rest ?: 0) }
            l.distinct().sortedBy { seconds.getValue(it) }.let { if (it.size == 1) it.single() else "${it.first()}–${it.last()}" }
        }
        if (out.isEmpty()) {
            fun lead(ex: ExercisePrescription) = groupSets(ex.sets.filter { it.kind != SetKind.WORK }).joinToString(", ") { it.text }.ifEmpty { "ninguna" }
            if (lead(old) != lead(new)) out += ValueChange(ChangedField.APPROACH, lead(old), lead(new), prefix = "aproximación")
        }
        return out
    }

    private fun topWorkLoads(ex: ExercisePrescription) = topLoads(ex.workSets().map { it.load })

    private fun loadChange(before: List<PrescribedLoad?>, after: List<PrescribedLoad?>): ValueChange? {
        if (before.isEmpty() || after.isEmpty() || before == after) return null
        fun words(l: List<PrescribedLoad?>) = l.distinct().joinToString("/", transform = ::loadText)
        val inWords = ValueChange(ChangedField.LOAD, words(before), words(after)).takeIf { it.before != it.after }
        // Sets without a load are left to the prescription beside it; the ones that have it can still be compared.
        val from = before.filterNotNull(); val to = after.filterNotNull()
        fun range(l: List<PrescribedLoad>): String { val v = l.map { it.value }
            return if (v.min() == v.max()) amountText(v.min()) else "${amountText(v.min())}–${amountText(v.max())}" }
        fun units(l: List<PrescribedLoad>) = l.map { it.unit to it.basis }.distinct()
        // All from kg to lb, or back: each side in its own unit and the basis once, "10–12 kg → 22,5–27,5 lb por mano".
        if (null !in before + after && units(from).size == 1 && units(to).size == 1 && switchedUnit(topLoads(from), topLoads(to)) != null) {
            fun inUnit(l: List<PrescribedLoad>) = "${range(l)} ${unitText(l.first().unit, LoadBasis.TOTAL)}"
            val basis = to.first().let { unitText(it.unit, it.basis).removePrefix(unitText(it.unit, LoadBasis.TOTAL)).trim() }
            return ValueChange(ChangedField.LOAD, inUnit(from), inUnit(to), basis)
        }
        val (unit, basis) = units(from + to).singleOrNull() ?: return inWords
        if (from.isEmpty() || to.isEmpty() || unit == LoadUnit.BODYWEIGHT) return inWords
        fun each(l: List<PrescribedLoad>) = l.joinToString("/") { amountText(it.value) }
        val (old, new) = when {
            range(from) != range(to) -> range(from) to range(to)
            before.size != after.size -> return null
            from.size == to.size && each(from) != each(to) -> each(from) to each(to)
            else -> return inWords
        }
        return if (unit == LoadUnit.MACHINE_SETTING) ValueChange(ChangedField.LOAD, old, new, prefix = "posición")
            else ValueChange(ChangedField.LOAD, old, new, unitText(unit, basis))
    }

    /**
     * The load decides when it changes: fewer reps with more weight is still a step up. Between kg and lb it is the real
     * weight that counts, not the number. Otherwise every value has to point the same way, with a lower RIR counting as
     * more effort.
     */
    private fun overall(old: ExercisePrescription, new: ExercisePrescription, values: List<ValueChange>): Direction {
        val b = old.workSets(); val a = new.workSets()
        fun sign(from: Double?, to: Double?) = if (from == null || to == null || from == to) 0 else if (to > from) 1 else -1
        val fields = values.map { it.field }
        if (ChangedField.LOAD in fields) {
            val before = topWorkLoads(old); val after = topWorkLoads(new)
            if (before.keys != after.keys && switchedUnit(before, after) == null) return Direction.ADJUST
            val switches = unitSwitches(before, after)
            val signs = (after.filterKeys { key -> switches.none { it.covers(key) } }.map { (k, v) -> sign(before[k], v) } + switches.map { it.sign })
                .filter { it != 0 }.distinct()
            if (signs.size == 1) return if (signs.single() > 0) Direction.UP else Direction.DOWN
        }
        val signs = fields.mapNotNull { f -> when (f) {
            ChangedField.SETS -> listOf(a.size.compareTo(b.size))
            ChangedField.REPS -> trend(b.mapNotNull { it.reps }, a.mapNotNull { it.reps })
            ChangedField.RIR -> trend(b.mapNotNull { it.rir }, a.mapNotNull { it.rir }).map { -it }
            else -> null
        } }.flatten().filter { it != 0 }.distinct()
        return when (signs.singleOrNull()) { 1 -> Direction.UP; -1 -> Direction.DOWN; else -> Direction.ADJUST }
    }

    /** Which way both ends of a range move: "9–10 → 10" goes up, "10 → 9–11" goes both ways. */
    private fun trend(before: List<Int>, after: List<Int>): List<Int> {
        if (before.isEmpty() || after.isEmpty()) return emptyList()
        val ends = listOf(after.min().compareTo(before.min()), after.max().compareTo(before.max()))
        return if (ends.any { it != 0 } || before.size != after.size) ends else listOf(after.sum().compareTo(before.sum()))
    }

    private fun cardioChange(old: CardioPrescription?, new: CardioPrescription?): WeekChange? = when {
        old == new -> null
        old == null -> WeekChange(Direction.NEW, null, new!!.modality)
        new == null -> WeekChange(Direction.REMOVED, null, old.modality, before = listOf(cardioText(old)))
        else -> {
            val time = if (old.durationSeconds == new.durationSeconds) emptyList()
                else if (old.durationSeconds % 60 == 0 && new.durationSeconds % 60 == 0)
                    listOf(ValueChange(ChangedField.CARDIO, "${old.durationSeconds / 60}", "${new.durationSeconds / 60}", "min"))
                else listOf(ValueChange(ChangedField.CARDIO, cardioTimeText(old.durationSeconds), cardioTimeText(new.durationSeconds)))
            val other = old.modality != new.modality
            WeekChange(when { other -> Direction.SWAP; new.durationSeconds > old.durationSeconds -> Direction.UP; else -> Direction.DOWN },
                null, new.modality, values = time, replaces = old.modality.takeIf { other }, before = listOf(cardioText(old)))
        }
    }

    private val SETS = Regex("""series (\d+) → (\d+) \(""")
    private val LOAD = Regex("""carga máxima (\S+) → (\S+) ([A-Z_]+) ([A-Z_]+) \(""")
    private val REPS = Regex("""repeticiones prescritas (\d+) → (\d+) en total""")
    private val RIR = Regex("""RIR mínimo (\d+) → (\d+) \(""")
    private val SWAP = Regex("""^(.+) sustituye a (.+) \((.+)\)\.$""")

    /**
     * The changes of a decision taken before [ProposalDecision.changes] existed, read back from its explained changes.
     * Those had one entry per value, so they are joined into one per exercise; a sentence that does not have the
     * known form is kept as it was written.
     */
    fun fromExplanations(explanations: List<ExplainedChange>): List<WeekChange> = explanations.groupBy { it.exerciseId }.map { (id, list) ->
        val values = mutableListOf<ValueChange>(); val signs = mutableMapOf<ChangedField, ChangeKind>(); val other = mutableListOf<String>()
        var replaces: String? = null; var day: String? = null
        list.forEach { e ->
            fun add(value: ValueChange) { values += value; signs[value.field] = e.kind }
            val text = e.summary.removePrefix("${e.exercise}: ")
            SETS.find(text)?.let { add(ValueChange(ChangedField.SETS, it.groupValues[1], it.groupValues[2], "series")) }
                ?: LOAD.find(text)?.takeIf { m -> LoadUnit.entries.any { it.name == m.groupValues[3] } }?.let { m ->
                    val (from, to, unit, basis) = m.destructured
                    val machine = unit == LoadUnit.MACHINE_SETTING.name
                    add(ValueChange(ChangedField.LOAD, from.replace('.', ','), to.replace('.', ','),
                        if (machine) "" else recordedUnitText(unit, basis), if (machine) "posición" else "")) }
                ?: REPS.find(text)?.let { add(ValueChange(ChangedField.REPS, it.groupValues[1], it.groupValues[2], "reps en total")) }
                ?: RIR.find(text)?.let { add(ValueChange(ChangedField.RIR, it.groupValues[1], it.groupValues[2], prefix = "RIR")) }
                ?: SWAP.find(text)?.takeIf { e.kind == ChangeKind.SUBSTITUTION }?.let { replaces = it.groupValues[2]; day = it.groupValues[3] }
                ?: run { if (e.kind != ChangeKind.ADDITION && e.kind != ChangeKind.REMOVAL) other += plainText(e.summary) }
        }
        // The total of reps grew or shrank with the sets: it says nothing new.
        val sets = values.find { it.field == ChangedField.SETS }; val reps = values.find { it.field == ChangedField.REPS }
        if (sets != null && reps != null && reps.before.toInt() * sets.after.toInt() == reps.after.toInt() * sets.before.toInt()) { values -= reps; signs -= ChangedField.REPS }
        val kinds = list.map { it.kind }
        val direction = when {
            ChangeKind.SUBSTITUTION in kinds -> Direction.SWAP
            ChangeKind.ADDITION in kinds -> Direction.NEW
            ChangeKind.REMOVAL in kinds -> Direction.REMOVED
            else -> when (signs[ChangedField.LOAD] ?: signs.values.distinct().singleOrNull() ?: kinds.distinct().singleOrNull().takeIf { signs.isEmpty() }) {
                ChangeKind.INCREASE -> Direction.UP; ChangeKind.REDUCTION -> Direction.DOWN; else -> Direction.ADJUST
            }
        }
        val first = list.first()
        WeekChange(direction, id, first.exercise, dayName = day, values = values.sortedBy { it.field.ordinal }, replaces = replaces,
            reason = list.firstNotNullOfOrNull { it.reason }?.let { AgentWords.withoutLead(it, listOf(first.exercise)) },
            statement = other.joinToString(" ").ifEmpty { null }, evidence = plainText(first.evidence))
    }
}

/**
 * The agent's sentences, each placed with the exercise it talks about. Its reasons and statements are free text, so
 * a sentence belongs to the exercise it starts with ("Remo: …"), or else to those it mentions; the rest is [general].
 * Nothing is dropped and nothing is attributed to an exercise that the agent did not name.
 */
internal class AgentWords(reasons: List<String>, statements: List<String>, private val names: Map<String, List<String>>) {
    private val byReason = mutableMapOf<String, MutableList<String>>()
    private val byStatement = mutableMapOf<String, MutableList<String>>()
    val general: List<String>

    init {
        val rest = mutableListOf<String>()
        // A summary that covers several exercises describes the week, so it stays whole with the general notes.
        statements.forEach { s -> place(s).singleOrNull()?.let { byStatement.getOrPut(it) { mutableListOf() } += clean(s, it) } ?: run { rest += plainText(s) } }
        reasons.forEach { r -> val ids = place(r)
            if (ids.isEmpty()) rest += plainText(r) else ids.forEach { byReason.getOrPut(it) { mutableListOf() } += clean(r, it) } }
        general = rest.distinct()
    }

    fun reason(exerciseId: String): String? = byReason[exerciseId]?.joinToString(" ")
    fun statement(exerciseId: String): String? = byStatement[exerciseId]?.joinToString(" ")

    private fun clean(text: String, exerciseId: String) = withoutLead(text, names.getValue(exerciseId))

    private fun place(text: String): List<String> {
        val all = names.flatMap { (id, list) -> list.filter { it.isNotBlank() }.map { it to id } }.sortedByDescending { it.first.length }
        val lead = all.filter { (name, _) -> leads(text, name) }
        if (lead.isNotEmpty()) return lead.filter { it.first.length == lead.first().first.length }.map { it.second }.distinct()
        // Longer names first, blanking each match, so "Curl" is not found inside "Curl en polea".
        var left = text
        val found = mutableListOf<String>()
        all.groupBy({ it.first.lowercase() }, { it.second }).forEach { (name, ids) ->
            if (left.contains(name, ignoreCase = true)) { found += ids; left = left.replace(name, " ".repeat(name.length), ignoreCase = true) }
        }
        return names.keys.filter { it in found }
    }

    companion object {
        private fun leads(text: String, name: String) =
            text.trimStart().startsWith(name, ignoreCase = true) && text.trimStart().drop(name.length).trimStart().startsWith(":")

        /** "Remo: sube 5 kg." → "Sube 5 kg.", since it is read under the exercise's own name. */
        fun withoutLead(text: String, names: List<String>): String {
            val name = names.filter { leads(text, it) }.maxByOrNull { it.length } ?: return plainText(text)
            return plainText(text.trimStart().drop(name.length).trimStart().drop(1)).replaceFirstChar { it.uppercase() }
        }
    }
}
