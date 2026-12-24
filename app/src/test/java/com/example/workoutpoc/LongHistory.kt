package com.example.workoutpoc

import com.example.workoutpoc.domain.*
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.planning.*
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * Synthetic contexts of any length, with the IDs, dates and notes the app really writes. Every 12 weeks are a cycle with
 * its own program and plan, four days a week; one set of each first exercise is an approach set.
 */
object LongHistory {
    private const val DAY = 86_400_000L
    private val start = Instant.parse("2026-01-05T17:30:00Z").toEpochMilli()
    private val example = ExchangeCodec.decode(File("src/main/assets/examples/plan-outline-v1.json").readText()).outline!!
    private val exercises = listOf("sentadilla-hack" to "Sentadilla hack", "press-inclinado-mancuernas" to "Press inclinado con mancuernas",
        "remo-maquina" to "Remo en máquina", "elevacion-lateral-polea" to "Elevación lateral en polea", "curl-martillo" to "Curl martillo",
        "extension-triceps-polea" to "Extensión de tríceps en polea", "prensa-piernas" to "Prensa de piernas",
        "curl-femoral-sentado" to "Curl femoral sentado", "extension-cuadriceps" to "Extensión de cuádriceps", "peso-muerto-rumano" to "Peso muerto rumano",
        "jalon-al-pecho" to "Jalón al pecho", "press-banca-maquina" to "Press de banca en máquina", "aperturas-polea" to "Aperturas en polea",
        "remo-polea-baja" to "Remo en polea baja", "press-hombro-mancuernas" to "Press de hombro con mancuernas", "elevacion-talones" to "Elevación de talones",
        "hip-thrust" to "Hip thrust", "face-pull" to "Face pull", "curl-predicador" to "Curl predicador", "crunch-polea" to "Crunch en polea")

    /** Every week complete, as a package. */
    fun context(weeks: Int, setsPerWeek: Int) = pack(local(weeks, setsPerWeek).full)
    /** With the older weeks summarised, as the app sends it. */
    fun shortened(weeks: Int, setsPerWeek: Int, complete: Int = HistorySummaries.COMPLETE_WEEKS) =
        local(weeks, setsPerWeek).let { pack(HistorySummaries.shorten(it.full, it.sessions, complete)) }
    fun pack(context: TrainingContext) = ExchangePackage(if (context.historySummary == null) ExchangeCodec.SCHEMA_VERSION else ExchangeCodec.SUMMARY_VERSION,
        ExchangeType.TrainingContext, "long-history", "2027-01-04T12:00:00Z", context = context)

    fun local(weeks: Int, setsPerWeek: Int): LocalContext {
        val cycles = (1..weeks).chunked(12).mapIndexed { i, numbers -> cycle(i + 1, numbers.first(), numbers.size, setsPerWeek) }
        val states = cycles.flatMap { it.second }
        val sessions = states.map { it.toSessionResult()!! }
        val active = outline(cycles.size)
        return LocalContext(TrainingContext(cycles.map { it.first }, "Déficit calórico moderado", TrainingResults(sessions),
                listOf("Sin dolor articular; si una molestia pasa de 3/10, cambia la variante."), listOf("Ganar músculo y bajar grasa."),
                measurements = (0 until weeks).flatMap { w -> listOf("BODY_MASS" to "KG", "BODY_FAT" to "PERCENT", "MUSCLE_MASS" to "PERCENT", "VISCERAL_FAT" to "RATING")
                    .map { (metric, unit) -> BodyMeasurement(uuid("m-$w-$metric"), iso(start + w * 7 * DAY), metric, 24.5, unit, "BIA", null, true, "Mañana", "Báscula", null) } },
                outlines = listOf(active), nextWeeks = listOf(PlanOutlines.brief(active, cycles.last().first, sessions)),
                previousOutlines = (1 until cycles.size).map(::outline), preferredUnits = exercises.map { PreferredUnit(it.first, "KG") },
                comments = states.filterIndexed { i, _ -> i % 2 == 0 }.map { s -> SessionComment(uuid("${s.sessionId}-c"), "Molestia leve en el hombro derecho al bajar, 2/10.",
                    s.endedAtMillis!!, s.source!!.programId, s.source!!.weekId, s.sessionId, exercises[1].first, dayId = s.source!!.dayId) }), states)
    }

    private fun outline(cycle: Int) = example.copy(id = "plan-ciclo-$cycle", programId = "ciclo-$cycle", programName = "Ciclo $cycle")

    private fun cycle(cycle: Int, firstWeek: Int, count: Int, setsPerWeek: Int): Pair<TrainingProgram, List<WorkoutState>> {
        val plan = outline(cycle)
        val weeks = (1..count).map { n -> WeekPlan("c$cycle-s$n", "Semana $n", 1, listOf("A", "B", "C", "D").mapIndexed { d, day -> day(cycle, n, day, setsPerWeek / 4, d) }) }
        val program = TrainingProgram(plan.programId, plan.programName, plan.blocks.mapNotNull { b ->
            weeks.filterIndexed { i, _ -> plan.weeks[i].blockId == b.id }.ifEmpty { null }?.let { TrainingBlock(b.id, b.name, it) } })
        return program to weeks.flatMapIndexed { w, week -> week.days.mapIndexed { d, day ->
            session(program.id, week, day, start + ((firstWeek - 1 + w) * 7 + d * 2) * DAY) } }
    }

    private fun day(cycle: Int, week: Int, day: String, sets: Int, shift: Int): SessionPlan {
        val id = "c$cycle-s$week-$day"
        val perExercise = (0 until sets).chunked(4)
        return SessionPlan(id, "Día $day", perExercise.mapIndexed { e, positions ->
            val (exerciseId, name) = exercises[(shift * perExercise.size + e) % exercises.size]
            ExercisePrescription("$id-$exerciseId", exerciseId, name, positions.indices.map { s ->
                val approach = e == 0 && s == 0
                SetPrescription("$id-$exerciseId-${s + 1}", if (approach) 4 else 10, if (approach) null else 2,
                    PrescribedLoad(if (approach) 45.0 else 62.5, LoadUnit.KG, LoadBasis.TOTAL), if (approach) 45 else 105,
                    if (approach) SetKind.APPROACH else SetKind.WORK)
            })
        }, CardioPrescription("Bicicleta", 1200))
    }

    /** The day as the app archives it once done; what is exported comes from the app's own mapping. */
    private fun session(programId: String, week: WeekPlan, day: SessionPlan, at: Long): WorkoutState {
        val plan = day.exercises.flatMap { e -> e.sets.mapIndexed { i, s -> PlannedSet(e.name, i + 1, e.sets.size, (s.load!!.value * 10).toInt(), s.reps!!, s.rir,
            s.id, e.exerciseId, WeightUnit.KG, s.load!!.basis.name, restSeconds = s.restSeconds!!, setType = SetType.valueOf(s.kind.name)) } }
        return WorkoutState(uuid(day.id), Phase.Completed, plan.lastIndex, plan.size + 1L,
            records = plan.mapIndexed { i, p -> SetRecord(i, p.exercise, p.number, SetValues(p.weightTenths, p.reps, p.rir), at + (i + 1) * 153_417L, p.prescriptionId,
                notes = if (i % 12 == 5) "Última repetición lenta, técnica estable." else null) },
            plan = plan, source = SessionSource(programId, programId, "b1", week.id, week.name, 1, day.id, day.name),
            startedAtMillis = at, endedAtMillis = at + 4_512_345L,
            cardio = listOf(CardioEntry(uuid("${day.id}-cardio"), "Bicicleta", 1200, 65, DistanceUnit.KM, null, at + 4_400_000L)))
    }

    private fun uuid(seed: String) = UUID.nameUUIDFromBytes(seed.toByteArray()).toString()
    private fun iso(millis: Long) = Instant.ofEpochMilli(millis).toString()
}
