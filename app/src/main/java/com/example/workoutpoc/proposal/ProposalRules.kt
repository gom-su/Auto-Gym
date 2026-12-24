package com.example.workoutpoc.proposal

import com.example.workoutpoc.exchange.PerformanceStatus
import com.example.workoutpoc.exchange.SessionResult
import com.example.workoutpoc.exchange.WeekProposal
import com.example.workoutpoc.planning.*
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable enum class Severity { OFF, WARNING, BLOCKING }

/** User-configurable progression and coherence rules. Integrity rules are always blocking and not configurable. */
@Serializable data class RuleSettings(
    val schemaVersion: Int = 1,
    val maxLoadIncreasePercent: Int = 10, val loadIncrease: Severity = Severity.WARNING,
    val maxSetIncreasePercent: Int = 50, val setIncrease: Severity = Severity.WARNING,
    val unitChange: Severity = Severity.BLOCKING,
    val rirZero: Severity = Severity.WARNING,
    val newExercise: Severity = Severity.WARNING,
    /** A computed change for which the agent gave no reason mentioning the exercise (AG-07), and a load copied between kg and lb without converting it. */
    val unexplainedChange: Severity = Severity.WARNING,
    /** Reps, RIR, sets, exercises or deload volume outside the activated multi-week plan's targets for that week. */
    val outlineTargets: Severity = Severity.WARNING
) {
    fun validate() {
        require(schemaVersion == 1) { "Versión de reglas no compatible." }
        require(maxLoadIncreasePercent in 0..1000 && maxSetIncreasePercent in 0..1000) { "Umbral fuera de rango (0–1000 %)." }
    }
}

data class ValidationIssue(
    val code: String, val severity: Severity,
    /** Exact statement, with identifiers: the agent gets it back to correct the week it just proposed. */
    val message: String,
    /** The same finding for the person: no identifiers, and no exercise or day name because it is read next to it. */
    val plain: String = message,
    /** What it is about; null means the week as a whole. [subject] is its name. */
    val subject: String? = null, val exerciseId: String? = null, val dayId: String? = null,
    /** 1-based set of the exercise, so the same finding on several sets reads as one. */
    val setNumber: Int? = null
)

/** Deterministic review of a proposal against the saved library. The agent's stated differences are shown separately. */
data class ProposalEvaluation(
    val proposal: WeekProposal, val base: WeekPlan?, val issues: List<ValidationIssue>, val differences: List<String>,
    /** The proposed week is already in the program exactly as proposed (an approval whose decision was not yet recorded). */
    val alreadyApplied: Boolean,
    val explanations: List<ExplainedChange> = emptyList(),
    /** What the person sees change, one entry per exercise and day (see [WeekChanges]). */
    val changes: List<WeekChange> = emptyList(),
    /** Name of the target block, and the week of the activated plan this proposal fills. */
    val blockName: String? = null, val plannedWeek: OutlineWeek? = null, val plannedWeeks: Int? = null
) {
    val blocking get() = issues.filter { it.severity == Severity.BLOCKING }
    val warnings get() = issues.filter { it.severity == Severity.WARNING }
    val canApprove get() = blocking.isEmpty()
}

/** Per-exercise aggregate of one week, keyed by stable exercise ID. */
private data class ExerciseSummary(val name: String, val sets: Int, val loads: Map<Pair<LoadUnit, LoadBasis>, Double>,
                                   val minReps: Int?, val maxReps: Int?, val minRir: Int?)

/** Warm-up and approach sets are prescribed apart: they never count as volume, rep range or effort (contract §3). */
internal fun ExercisePrescription.workSets() = sets.filter { it.kind == SetKind.WORK }

private fun WeekPlan.workSetsOf(exerciseId: String) = days.flatMap { it.exercises }.filter { it.exerciseId == exerciseId }.flatMap { it.workSets() }

private fun WeekPlan.summary(): Map<String, ExerciseSummary> =
    days.flatMap { it.exercises }.groupBy { it.exerciseId }.mapValues { (_, list) ->
        val sets = list.flatMap { it.workSets() }
        ExerciseSummary(list.first().name, sets.size,
            sets.mapNotNull { it.load }.groupBy { it.unit to it.basis }.mapValues { (_, l) -> l.maxOf { it.value } },
            sets.mapNotNull { it.reps }.minOrNull(), sets.mapNotNull { it.reps }.maxOrNull(), sets.mapNotNull { it.rir }.minOrNull())
    }

object ProposalRules {
    /** Most warm-up and approach sets one exercise may carry (blocking). */
    const val MAX_NON_WORK_SETS = 4
    /** Rest the person can adjust during a session (WorkoutReducer clamps to the same range). */
    val REST_RANGE_SECONDS = 45..120

    /**
     * The program as it would be after approving [p]: the week appended to its block. With an activated [outline],
     * a block the plan defines is created when its first week arrives, and so is the program itself for week 1.
     * Null when the target program or block is unknown.
     */
    fun appliedProgram(p: WeekProposal, program: TrainingProgram?, outline: PlanOutline?): TrainingProgram? {
        val planned = outline?.takeIf { it.programId == p.programId }?.blocks?.find { it.id == p.blockId }
        return when {
            program == null -> planned?.let { TrainingProgram(p.programId, outline.programName, listOf(TrainingBlock(it.id, it.name, listOf(p.week)))) }
            program.blocks.any { it.id == p.blockId } -> program.copy(blocks = program.blocks.map { if (it.id == p.blockId) it.copy(weeks = it.weeks + p.week) else it })
            planned != null -> program.copy(blocks = program.blocks + TrainingBlock(planned.id, planned.name, listOf(p.week)))
            else -> null
        }
    }

    /** The program with the proposed week replacing the saved week of the same ID in its block (contract §2). */
    fun appliedReplacement(p: WeekProposal, program: TrainingProgram): TrainingProgram =
        program.copy(blocks = program.blocks.map { b ->
            if (b.id == p.blockId) b.copy(weeks = b.weeks.map { if (it.id == p.week.id) p.week else it }) else b
        })

    /**
     * Evaluates [proposal] against the saved [library]. Comparisons use the base week: with an activated plan, the week
     * before in the plan; without one, the week before in the target block. [knownExerciseIds] are IDs seen in programs,
     * history or the catalog. [preferredUnits] is the unit the catalog keeps for each exercise, kg or lb: a week that
     * passes to it does what the person asked for, so only the size of the load is checked.
     */
    fun evaluate(proposal: WeekProposal, library: ProgramLibrary, knownExerciseIds: Set<String>, settings: RuleSettings,
                 outline: PlanOutline? = null, sessions: List<SessionResult> = emptyList(),
                 /** The user asked to replace the saved week; [replacedRecords] is what its approval deletes, in all its attempts. */
                 replacing: Boolean = false, replacedRecords: Int = 0, replacedAttempts: Int = 1,
                 preferredUnits: Map<String, LoadUnit> = emptyMap()): ProposalEvaluation {
        val issues = mutableListOf<ValidationIssue>()
        fun add(issue: ValidationIssue) { if (issue.severity != Severity.OFF) issues += issue }
        fun add(code: String, severity: Severity, message: String, plain: String) = add(ValidationIssue(code, severity, message, plain))
        fun add(code: String, severity: Severity, message: String, plain: String, exerciseId: String, name: String) =
            add(ValidationIssue(code, severity, message, plain, name, exerciseId))
        val week = proposal.week
        val program = library.programs.find { it.id == proposal.programId }
        val block = program?.blocks?.find { it.id == proposal.blockId }
        val plan = outline?.takeIf { it.programId == proposal.programId }
        val plannedBlock = plan?.blocks?.find { it.id == proposal.blockId }
        var alreadyApplied = false
        val differences = mutableListOf<String>()
        when {
            program == null && plannedBlock == null -> add("PROGRAM_MISSING", Severity.BLOCKING, "El programa ${proposal.programId} no está guardado en este dispositivo" +
                (if (plan != null) " y el bloque ${proposal.blockId} no está en su plan." else "."),
                "Esta semana es de un programa que no está en este dispositivo.")
            program != null && block == null && plannedBlock == null -> add("BLOCK_MISSING", Severity.BLOCKING, "El bloque ${proposal.blockId} no existe en ${program.name}" +
                (if (plan != null) " ni en su plan." else "."),
                "Esta semana es de un bloque que no existe en ${program.name}.")
            else -> {
                val existing = program?.blocks?.flatMap { it.weeks }?.find { it.id == week.id }
                if (existing != null && existing == week && block?.weeks?.any { it.id == week.id } == true) alreadyApplied = true
                else if (existing != null && replacing && block?.weeks?.lastOrNull()?.id != week.id) {
                    // Only the latest week of a block can be regenerated: later weeks are built on this one (decision §2).
                    add("WEEK_NOT_LAST", Severity.BLOCKING, "Solo se puede regenerar la última semana del bloque. La semana ${week.id} tiene semanas posteriores que dependen de ella.",
                        "Solo se puede reemplazar la última semana de un bloque, y ya hay semanas posteriores a ${existing.name}.")
                }
                else if (existing != null && replacing && block?.weeks?.any { it.id == week.id } == true) {
                    val repeated = replacedAttempts > 1
                    add("WEEK_REPLACEMENT", Severity.WARNING,
                        "Reemplaza la semana ${existing.name} (${week.id}) de este bloque y borra $replacedRecords sesión(es) registrada(s) de esa semana" +
                            (if (repeated) ", de sus $replacedAttempts intentos" else "") + ". Esta acción no se puede deshacer.",
                        "Reemplaza ${existing.name}" + (when (replacedRecords) {
                            0 -> if (repeated) ", que no tiene sesiones registradas en ninguno de sus $replacedAttempts intentos." else ", que no tiene sesiones registradas."
                            1 -> if (repeated) " y borra la única sesión registrada en sus $replacedAttempts intentos." else " y borra su sesión registrada."
                            else -> if (repeated) " y borra las $replacedRecords sesiones registradas en sus $replacedAttempts intentos." else " y borra sus $replacedRecords sesiones registradas."
                        }) + " Antes se guarda una copia de todos tus datos.")
                    differences += "Sustituye la semana ${existing.name} guardada."
                    val applied = appliedReplacement(proposal, program!!)
                    try { ProgramCodec.validate(applied) } catch (e: ProgramValidationException) {
                        add("INTEGRITY", Severity.BLOCKING, "La semana propuesta no es válida: ${e.message}", INTEGRITY_PLAIN)
                    }
                }
                else if (existing != null) add("WEEK_EXISTS", Severity.BLOCKING,
                    "La semana ${week.id} ya existe en el programa con otro contenido. Una propuesta no reemplaza semanas guardadas; usa un ID nuevo o pide el reemplazo explícito.",
                    "${existing.name} ya está en tu programa con otro contenido.")
                else {
                    // Appending must keep the program valid, e.g. no proposal ID may reuse a saved day or set ID.
                    val applied = appliedProgram(proposal, program, plan)!!
                    if (program == null) differences += "Crea el programa ${applied.name} con el ${blockLabel(plannedBlock!!.name, "bloque")}."
                    else if (block == null) differences += "Empieza el ${blockLabel(plannedBlock!!.name, "bloque")} del plan."
                    try {
                        if (program == null) ProgramCodec.validate(applied)
                        else ProgramMerge.plan(program, applied).conflicts.forEach { add("INTEGRITY", Severity.BLOCKING, it, INTEGRITY_PLAIN) }
                    } catch (e: ProgramValidationException) {
                        add("INTEGRITY", Severity.BLOCKING, "La semana propuesta reutiliza identificadores guardados: ${e.message}", INTEGRITY_PLAIN)
                    }
                }
            }
        }
        val position = planPosition(proposal, program)
        val base = if (plan != null) outlineChecks(proposal, program, plan, position, alreadyApplied,
            sessions.filter { it.programId == null || it.programId == proposal.programId }, settings, ::add)
            else block?.weeks?.takeWhile { it.id != week.id }?.lastOrNull()
        val proposed = week.summary()
        week.days.flatMap { it.exercises }.filter { e -> e.workSets().any { it.rir == 0 } }.distinctBy { it.name }.forEach {
            add("RIR_ZERO", settings.rirZero, "${it.name}: prescribe series al fallo (RIR 0).", "Tiene series al fallo (RIR 0).", it.exerciseId, it.name)
        }
        // Contract §1: every strength set carries an explicit load before the proposal can be approved, and warm-up or
        // approach sets come before the work sets of their exercise.
        week.days.forEach { day -> day.exercises.forEach { exercise ->
            fun block(code: String, message: String, plain: String, set: Int? = null) =
                add(ValidationIssue(code, Severity.BLOCKING, "${day.name} · ${exercise.name}$message", plain, exercise.name, exercise.exerciseId, day.id, set))
            exercise.sets.forEachIndexed { index, set ->
                if (set.load == null) block("LOAD_MISSING",
                    ", serie ${index + 1}: falta la carga prescrita (valor, unidad y base; 0 solo si es la carga prescrita).", "Falta la carga.", index + 1)
                // 0 is the app's own "no rest" value (WorkoutReducer skips the timer) and the shipped examples use it.
                set.restSeconds?.takeIf { it != 0 && it !in REST_RANGE_SECONDS }?.let {
                    block("REST_RANGE", ", serie ${index + 1}: descanso $it s fuera de ${REST_RANGE_SECONDS.first}–${REST_RANGE_SECONDS.last} s, el rango que la persona puede ajustar durante la sesión.",
                        "Descanso de ${restText(it)}, fuera del rango que puedes ajustar en la sesión (${restText(REST_RANGE_SECONDS.first)} a ${restText(REST_RANGE_SECONDS.last)}).", index + 1)
                }
            }
            val firstWork = exercise.sets.indexOfFirst { it.kind == SetKind.WORK }
            if (firstWork >= 0 && exercise.sets.drop(firstWork).any { it.kind != SetKind.WORK })
                block("WARMUP_ORDER", ": las series de calentamiento o aproximación deben ir antes de las de trabajo.",
                    "El calentamiento o la aproximación está después de las series de trabajo.")
            // Warm-up and approach sets are outside the volume and load checks, so they get their own bounds: an exercise
            // needs work sets to be judged at all, a warm-up cannot be heavier than the work it leads into, and their number is capped.
            if (exercise.workSets().isEmpty())
                block("NO_WORK_SETS", ": no tiene series de trabajo; solo calentamientos o aproximaciones no se pueden revisar.",
                    "No tiene series de trabajo, solo calentamiento o aproximación.")
            val nonWork = exercise.sets.filter { it.kind != SetKind.WORK }
            if (nonWork.size > MAX_NON_WORK_SETS)
                block("NON_WORK_CAP", ": ${nonWork.size} series de calentamiento o aproximación; el máximo es $MAX_NON_WORK_SETS.",
                    "Tiene ${nonWork.size} series de calentamiento o aproximación; el máximo es $MAX_NON_WORK_SETS.")
            val topWork = exercise.workSets().mapNotNull { it.load }.groupBy { it.unit to it.basis }.mapValues { (_, l) -> l.maxOf { it.value } }
            nonWork.forEach { set ->
                val load = set.load ?: return@forEach
                val number = exercise.sets.indexOf(set) + 1
                val label = if (set.kind == SetKind.WARMUP) "calentamiento" else "aproximación"
                val top = topWork[load.unit to load.basis]
                if (top == null) {
                    // Different unit or basis cannot be compared with the work load, so it is blocked rather than skipped.
                    if (topWork.isNotEmpty()) block("NON_WORK_LOAD",
                        ": una serie de $label usa ${load.unit} ${load.basis}, distinta de la carga de trabajo (${topWork.keys.label()}); no se puede comparar.",
                        "La carga de $label está en ${unitText(load.unit, load.basis)} y la de trabajo en ${topWork.keys.plainLabel()}: no se pueden comparar.", number)
                    return@forEach
                }
                if (load.value > top) block("NON_WORK_LOAD",
                    ": una serie de $label pesa ${load.value.fmt()} ${load.unit} ${load.basis}, más que la carga de trabajo máxima (${top.fmt()}).",
                    "La carga de $label (${loadText(load)}) es mayor que la de trabajo (${loadText(load.copy(value = top))}).", number)
            }
        } }
        // Contract §8: the distribution the program prescribes (A/B/C with 30 min, D with 60 min and no strength) must hold.
        val cardioRules = program?.cardioRules.orEmpty().map { CardioDayRule(it.dayId, it.requiredSeconds, it.strengthAllowed) }
        cardioRules.forEach { rule ->
            val day = week.days.firstOrNull { it.id == rule.dayId }
            cardioDistributionViolations(week, listOf(rule)).forEach {
                add(ValidationIssue("CARDIO_DISTRIBUTION", Severity.BLOCKING, it,
                    if (day == null) "Falta un día que tu programa exige, con ${rule.requiredSeconds / 60} min de cardio."
                    else it.removePrefix("${day.name}: ").replaceFirstChar(Char::uppercase), day?.name, dayId = day?.id))
            }
        }
        proposed.forEach { (id, p) -> if (id !in knownExerciseIds) add("NEW_EXERCISE", settings.newExercise, "${p.name} ($id) no aparece en programas, historial ni catálogo.",
            "No está en tus programas, historial ni catálogo.", id, p.name) }
        if (base == null) {
            differences += "Sin semana base guardada en el bloque: no hay comparación de progresión."
        } else {
            val before = base.summary()
            if (base.days.size != week.days.size) differences += "Días: ${base.days.size} → ${week.days.size}."
            (before.keys - proposed.keys).forEach { differences += "Se elimina ${before.getValue(it).name}." }
            (proposed.keys - before.keys).forEach { differences += "Se añade ${proposed.getValue(it).name}: ${proposed.getValue(it).sets} series." }
            proposed.keys.intersect(before.keys).forEach { id ->
                val b = before.getValue(id); val p = proposed.getValue(id)
                if (b.sets != p.sets) differences += "${p.name}: series ${b.sets} → ${p.sets}."
                if (b.minReps != p.minReps || b.maxReps != p.maxReps) differences += "${p.name}: repeticiones ${range(b.minReps, b.maxReps)} → ${range(p.minReps, p.maxReps)}."
                if (b.minRir != p.minRir) differences += "${p.name}: RIR mínimo ${b.minRir ?: "—"} → ${p.minRir ?: "—"}."
                if (b.sets > 0 && p.sets > b.sets) {
                    val pct = ((p.sets - b.sets) * 100.0 / b.sets).roundToInt()
                    if (pct > settings.maxSetIncreasePercent) add("SET_INCREASE", settings.setIncrease, "${p.name}: +$pct % de series (máximo ${settings.maxSetIncreasePercent} %).",
                        "Las series suben $pct\u00A0% (${b.sets} → ${p.sets}) y tu límite es ${settings.maxSetIncreasePercent}\u00A0%.", id, p.name)
                }
                if (b.loads.isNotEmpty() && p.loads.isNotEmpty() && b.loads.keys != p.loads.keys) {
                    val labels = "${b.loads.keys.label()} → ${p.loads.keys.label()}"
                    val plain = "La carga pasa de ${b.loads.keys.plainLabel()} a ${p.loads.keys.plainLabel()}"
                    val unit = switchedUnit(b.loads, p.loads); val preferred = preferredUnits[id]
                    if (unit == null) add("UNIT_CHANGE", settings.unitChange, "${p.name}: cambia unidad o base de carga ($labels); las cargas no son comparables.",
                        "$plain: no se puede comparar con la semana anterior.", id, p.name)
                    // Between kg and lb the loads are compared below: only the unit can be wrong, and not when it is the person's.
                    else if (unit != preferred) add("UNIT_CHANGE", settings.unitChange,
                        "${p.name}: cambia la unidad de carga ($labels) a una que no es la preferida del ejercicio; usa ${preferred ?: b.loads.keys.label()}.",
                        "$plain, que no es la unidad que usas en este ejercicio.", id, p.name)
                }
                // The number of one unit written in the other. A reason does not excuse it: it is matched by the exercise's name and may be about something else.
                val workSets = base.workSetsOf(id)
                val copied = if (settings.unexplainedChange == Severity.OFF) null else copiedNumber(workSets.mapNotNull { it.load }, week.workSetsOf(id).mapNotNull { it.load },
                    sessions.filter { it.programId == null || it.programId == proposal.programId }.flatMap { it.sets }
                        .filter { s -> s.status == PerformanceStatus.COMPLETED && workSets.any { it.id == s.prescriptionId } }.mapNotNull { it.load })
                copied?.let { c ->
                    fun tenths(value: Double) = ((value * 10).roundToInt() / 10.0).fmt()
                    add("LOAD_COPIED", settings.unexplainedChange, "${p.name}: la carga pasa de ${c.from.value.fmt()} ${c.from.unit} a ${c.to.value.fmt()} ${c.to.unit}, que son ${tenths(c.toInOldUnit)} ${c.from.unit}. " +
                        "Parece que se copió el número sin convertirlo: ${c.from.value.fmt()} ${c.from.unit} son ${tenths(c.fromInNewUnit)} ${c.to.unit}.",
                        "Pasa de ${loadText(c.from.copy(basis = LoadBasis.TOTAL))} a ${loadText(c.to)}, que son ${roundedText(c.toInOldUnit)} ${unitText(c.from.unit, LoadBasis.TOTAL)}: parece que se copió el número sin convertirlo.", id, p.name)
                }
                fun checkIncrease(percent: Double, exact: String, plain: String = "") {
                    val pct = percent.roundToInt()
                    if (pct > settings.maxLoadIncreasePercent) add("LOAD_INCREASE", settings.loadIncrease,
                        "${p.name}: carga +$pct % ($exact; máximo ${settings.maxLoadIncreasePercent} %).",
                        "La carga sube $pct\u00A0%$plain y tu límite es ${settings.maxLoadIncreasePercent}\u00A0%.", id, p.name)
                }
                val switches = unitSwitches(b.loads, p.loads)
                p.loads.filterKeys { key -> switches.none { it.covers(key) } }.forEach { (key, value) ->
                    val old = b.loads[key] ?: return@forEach
                    if (old != value) differences += "${p.name}: carga máxima ${old.fmt()} → ${value.fmt()} ${key.first} ${key.second}."
                    if (old > 0) checkIncrease((value - old) * 100 / old, "${old.fmt()} → ${value.fmt()} ${key.first}")
                }
                switches.forEach { s ->
                    if (s.from != s.to) differences += "${p.name}: carga máxima ${s.from.value.fmt()} ${s.from.unit} ${s.from.basis} → ${s.to.value.fmt()} ${s.to.unit} ${s.to.basis}."
                    // A copied number that weighs more is one finding, unless the limit is the stricter of the two rules.
                    val told = s.to == copied?.to && settings.unexplainedChange >= settings.loadIncrease
                    if (s.from.value > 0 && !told) checkIncrease(s.increasePercent, "${s.from.value.fmt()} ${s.from.unit} → ${s.to.value.fmt()} ${s.to.unit}, comparadas en kg",
                        " (${loadText(s.from)} → ${loadText(s.to)})")
                }
            }
            if (differences.isEmpty()) differences += "Sin cambios respecto a ${base.name}."
        }
        return ProposalEvaluation(proposal, base, issues, differences, alreadyApplied, blockName = block?.name ?: plannedBlock?.name,
            plannedWeek = plan?.weeks?.getOrNull(position - 1), plannedWeeks = plan?.weeks?.size)
    }

    /**
     * 1-based place of the proposed week in its plan. A week already saved keeps its own place, whether this is its approved
     * version or one that would replace it; any other week is the next one. The rules and the review both use this.
     */
    private fun planPosition(p: WeekProposal, program: TrainingProgram?): Int {
        val weeks = PlanOutlines.programWeeks(program)
        return weeks.indexOfFirst { it.second.id == p.week.id }.let { if (it >= 0) it else weeks.size } + 1
    }

    /**
     * Checks against the activated plan and returns the base week for comparisons: the previous week of the plan,
     * skipping deloads unless there is nothing else, so progression after a deload is measured against real work.
     */
    private fun outlineChecks(p: WeekProposal, program: TrainingProgram?, plan: PlanOutline, position: Int, alreadyApplied: Boolean,
                              sessions: List<SessionResult>, settings: RuleSettings,
                              add: (ValidationIssue) -> Unit): WeekPlan? {
        fun add(code: String, severity: Severity, message: String, plain: String) = add(ValidationIssue(code, severity, message, plain))
        fun target(code: String, exerciseId: String, name: String, message: String, plain: String) =
            add(ValidationIssue(code, settings.outlineTargets, message, plain, name, exerciseId))
        val weeks = PlanOutlines.programWeeks(program)
        PlanOutlines.conflicts(plan, program).forEach { add("OUTLINE_PROGRAM", Severity.BLOCKING, it, "Las semanas guardadas de tu programa no coinciden con tu plan.") }
        if (position > plan.weeks.size) {
            add("OUTLINE_COMPLETE", Severity.BLOCKING, "El plan ${plan.name} tiene ${plan.weeks.size} semanas; no se añade una semana $position. El ciclo requiere evaluación.",
                "${plan.name} ya tiene sus ${plan.weeks.size} semanas. El siguiente paso es un plan nuevo.")
            return weeks.lastOrNull()?.second
        }
        val target = plan.weeks[position - 1]
        if (target.blockId != p.blockId) add("OUTLINE_BLOCK", Severity.BLOCKING,
            "La semana $position del plan pertenece al bloque ${target.blockId}, no a ${p.blockId}.",
            "La semana $position de tu plan va en otro bloque" + (plan.blocks.find { it.id == target.blockId }?.let { " (${it.name})." } ?: "."))
        val previous = weeks.take(position - 1).map { it.second }
        if (!alreadyApplied && previous.isNotEmpty()) {
            val last = previous.last()
            if (last.days.none { d -> sessions.any { it.sessionPlanId == d.id && PlanOutlines.hasRealData(it) } })
                add("OUTLINE_NO_DATA", settings.outlineTargets, "La semana ${position - 1} (${last.name}) aún no tiene registros reales; la semana $position se planifica sin evidencia.",
                    "${last.name} aún no tiene registros, así que esta semana se planificó sin saber cómo te fue.")
        }
        val templateIds = plan.days.flatMap { d -> d.exercises.map { it.exerciseId } }.toSet()
        val exercises = p.week.days.flatMap { it.exercises }
        exercises.map { it.exerciseId to it.name }.distinctBy { it.first }.filter { it.first !in templateIds }.forEach { (id, name) ->
            target("OUTLINE_EXERCISE", id, name, "$name ($id) no está en la distribución de días del plan.", "No está entre los ejercicios de tu plan.")
        }
        // The plan's rest per exercise applies only when every template entry of that exercise fixes the same value; an
        // open entry (null) or conflicting entries leave the exercise unchecked rather than guessing which day it is.
        val planRest = plan.days.flatMap { it.exercises }.groupBy { it.exerciseId }
            .mapNotNull { (id, entries) -> entries.map { it.restSeconds }.let { r -> if (r.all { it != null } && r.distinct().size == 1) id to r.first()!! else null } }.toMap()
        exercises.forEach { e ->
            val rest = planRest[e.exerciseId] ?: return@forEach
            val off = e.workSets().count { it.restSeconds != rest }
            if (off > 0) target("OUTLINE_REST", e.exerciseId, e.name,
                "${e.name}: $off serie(s) de trabajo con descanso distinto de $rest s, que fija el plan (semana $position).",
                (if (off == 1) "1 serie tiene" else "$off series tienen") + " un descanso distinto del que fija tu plan (${restText(rest)}).")
        }
        fun targetFor(exerciseId: String) = target.targets.find { exerciseId in it.exerciseIds } ?: target.targets.find { it.exerciseIds.isEmpty() }
        exercises.groupBy { it.exerciseId }.forEach { (id, list) ->
            val t = targetFor(id) ?: return@forEach
            val name = list.first().name
            val sets = list.flatMap { it.workSets() }
            val reps = sets.mapNotNull { it.reps }
            val rirs = sets.mapNotNull { it.rir }
            if ((t.repsMin != null && reps.any { it < t.repsMin }) || (t.repsMax != null && reps.any { it > t.repsMax }))
                target("OUTLINE_REPS", id, name, "$name: repeticiones ${range(reps.minOrNull(), reps.maxOrNull())} fuera del objetivo ${range(t.repsMin, t.repsMax)} de ${t.label} (semana $position).",
                    "Hace ${range(reps.minOrNull(), reps.maxOrNull())} repeticiones y tu plan pide ${range(t.repsMin, t.repsMax)} esta semana.")
            if (t.rirMin != null && rirs.any { it < t.rirMin })
                target("OUTLINE_RIR", id, name, "$name: RIR ${rirs.min()} por debajo del mínimo ${t.rirMin} de ${t.label} (semana $position).",
                    "Llega a RIR ${rirs.min()} y tu plan pide al menos RIR ${t.rirMin} esta semana.")
            if (t.sets != null && list.any { it.workSets().size > t.sets })
                target("OUTLINE_SETS", id, name, "$name: ${list.maxOf { it.workSets().size }} series; el plan indica ${t.sets} en ${t.label} (semana $position).",
                    "Tiene ${list.maxOf { it.workSets().size }} series y tu plan pide ${t.sets} esta semana.")
        }
        val base = previous.withIndex().lastOrNull { (i, _) -> !plan.weeks[i].deload }?.value ?: previous.lastOrNull()
        if (target.deload && base != null) {
            val before = base.days.sumOf { d -> d.exercises.sumOf { it.workSets().size } }
            val now = p.week.days.sumOf { d -> d.exercises.sumOf { it.workSets().size } }
            if (now > before) add("OUTLINE_DELOAD", settings.outlineTargets, "La semana $position es de descarga y tiene $now series frente a $before de ${base.name}.",
                "Es una semana de descarga y tiene $now series, más que las $before de ${base.name}.")
        }
        return base
    }

    private fun range(a: Int?, b: Int?) = if (a == null && b == null) "—" else if (a == b) "$a" else "${a ?: "—"}–${b ?: "—"}"
    private fun Double.fmt() = if (this == toLong().toDouble()) toLong().toString() else toString()
    private fun Set<Pair<LoadUnit, LoadBasis>>.label() = joinToString(", ") { "${it.first} ${it.second}" }
    private fun Set<Pair<LoadUnit, LoadBasis>>.plainLabel() = joinToString(" y ") { unitText(it.first, it.second) }
    private const val INTEGRITY_PLAIN = "Tiene datos internos que chocan con los de tu programa, y añadirla podría dañarlo."
}
