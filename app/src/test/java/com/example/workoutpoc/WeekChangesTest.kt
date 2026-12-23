package com.example.workoutpoc

import com.example.workoutpoc.exchange.WeekProposal
import com.example.workoutpoc.planning.*
import com.example.workoutpoc.proposal.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** The review shows one change per exercise with its values, and loses nothing that the rules or the agent said. */
class WeekChangesTest {
    private fun ex(day: String, id: String, name: String, sets: Int = 3, reps: Int = 10, rir: Int = 2, kg: Double? = 60.0, basis: LoadBasis = LoadBasis.TOTAL,
                   unit: LoadUnit = LoadUnit.KG, rest: Int = 90, approach: Double? = null) =
        ExercisePrescription("$day-$id", id, name, listOfNotNull(approach?.let { SetPrescription("$day-$id-ap", 12, null, PrescribedLoad(it, unit, basis), 60, SetKind.APPROACH) }) +
            (1..sets).map { SetPrescription("$day-$id-$it", reps, rir, kg?.let { k -> PrescribedLoad(k, unit, basis) }, rest) })
    private fun week(n: Int, vararg days: SessionPlan) = WeekPlan("w$n", "Semana $n", 1, days.toList())
    private fun day(id: String, name: String, vararg exercises: ExercisePrescription, cardio: CardioPrescription? = null) = SessionPlan(id, name, exercises.toList(), cardio)
    private fun proposal(week: WeekPlan, reasons: List<String> = emptyList(), statements: List<String> = emptyList()) =
        WeekProposal("p", 1, "prog", "b", "Agente ficticio", week, statements, reasons)
    private fun compare(base: WeekPlan, p: WeekProposal) = WeekChanges.compare(p, base, ProposalExplain.explain(p, base, emptyList()))
    private fun List<ValueChange>.text() = map { listOf(it.prefix, "${it.before} → ${it.after}", it.unit).filter { t -> t.isNotEmpty() }.joinToString(" ") }

    private val base = week(1, day("1A", "Día A",
        ex("1A", "squat", "Sentadilla", approach = 30.0), ex("1A", "press", "Press", kg = 18.0, basis = LoadBasis.PER_HAND), ex("1A", "lateral", "Elevación", reps = 15, kg = 7.5),
        ex("1A", "row", "Remo"), ex("1A", "curl", "Curl")), day("1B", "Día B", ex("1B", "calf", "Gemelo"), cardio = CardioPrescription("Bicicleta", 1200)))

    @Test fun `each exercise has one change with its real values and direction`() {
        val next = week(2, day("2A", "Día A",
            ex("2A", "squat", "Sentadilla", kg = 65.0, approach = 32.5), ex("2A", "press", "Press", reps = 8, kg = 20.0, basis = LoadBasis.PER_HAND), ex("2A", "lateral", "Elevación", sets = 4, reps = 15, kg = 7.5),
            ex("2A", "row", "Remo"), ex("2A", "cable", "Curl en polea")), day("2B", "Día B", cardio = CardioPrescription("Bicicleta", 1500)))
        val changes = compare(base, proposal(next))
        assertEquals(listOf("squat", "press", "lateral", "cable", "calf", null), changes.map { it.exerciseId })
        assertEquals(listOf(Direction.UP, Direction.UP, Direction.UP, Direction.SWAP, Direction.REMOVED, Direction.UP), changes.map { it.direction })
        assertEquals(listOf("60 → 65 kg"), changes[0].values.text())
        // Fewer reps with more weight is one step up, not an increase and a reduction.
        assertEquals(listOf("18 → 20 kg por mano", "10 → 8 reps"), changes[1].values.text())
        // The 45 → 60 total reps of the extra set are not a second change.
        assertEquals(listOf("3 → 4 series"), changes[2].values.text())
        assertEquals("Curl", changes[3].replaces)
        assertEquals("Día B", changes[4].dayName)
        assertEquals(listOf("20 → 25 min"), changes[5].values.text())
        assertEquals(listOf("Aproximación: 1 × 12 · 30 kg · descanso 1 min", "3 × 10 · 60 kg · RIR 2 · descanso 90 s"), changes[0].before)
        assertEquals("3 suben, 1 se cambia, 1 sale y 1 sigue igual", tally(next, changes, true).sentence())
    }

    @Test fun `changes the rules do not explain are still shown`() {
        val next = week(2, day("2A", "Día A",
            ex("2A", "squat", "Sentadilla", approach = 40.0), ex("2A", "press", "Press", kg = 18.0, basis = LoadBasis.PER_HAND, rest = 120), ex("2A", "lateral", "Elevación", reps = 15, kg = 16.5, unit = LoadUnit.LB),
            ex("2A", "row", "Remo").let { r -> r.copy(sets = r.sets.mapIndexed { i, s -> s.copy(reps = 11 - i) }) }, ex("2A", "curl", "Curl")),
            day("2B", "Día B", ex("2B", "calf", "Gemelo", rir = 1), cardio = CardioPrescription("Bicicleta", 1200)))
        val changes = compare(base, proposal(next)).associateBy { it.exerciseId }
        assertEquals(listOf("aproximación 1 × 12 · 30 kg · descanso 1 min → 1 × 12 · 40 kg · descanso 1 min"), changes.getValue("squat").values.text())
        assertEquals(listOf("descanso 90 s → 2 min"), changes.getValue("press").values.text())
        assertEquals(listOf("7,5 kg → 16,5 lb"), changes.getValue("lateral").values.text())
        assertEquals(listOf("10 → 9–11 reps"), changes.getValue("row").values.text())
        assertEquals(listOf(Direction.ADJUST, Direction.ADJUST, Direction.ADJUST), listOf("squat", "press", "lateral").map { changes.getValue(it).direction })
        // Some sets more and others fewer: neither up nor down.
        assertEquals(Direction.ADJUST, changes.getValue("row").direction)
        // Closer to failure asks for more effort.
        assertEquals(Direction.UP, changes.getValue("calf").direction)
        assertFalse("curl" in changes)
    }

    @Test fun `a range moves up or down with its ends`() {
        fun one(id: String, vararg sets: Pair<Int, Int>) = ExercisePrescription(id, "row", "Remo", sets.mapIndexed { i, (reps, rest) -> SetPrescription("$id-$i", reps, 2, PrescribedLoad(40.0, LoadUnit.KG, LoadBasis.TOTAL), rest) })
        fun change(before: ExercisePrescription, after: ExercisePrescription) = compare(week(1, day("1A", "Día A", before)), proposal(week(2, day("2A", "Día A", after)))).single()
        val up = change(one("a", 9 to 90, 10 to 90), one("b", 10 to 90, 10 to 90))
        assertEquals(Direction.UP, up.direction); assertEquals(listOf("9–10 → 10 reps"), up.values.text())
        val down = change(one("a", 10 to 90, 10 to 90, 8 to 90), one("b", 10 to 90, 8 to 90, 8 to 90))
        assertEquals(Direction.DOWN, down.direction); assertEquals(listOf("10/10/8 → 10/8/8 reps"), down.values.text())
        assertEquals(listOf("descanso 90 s → 90 s–3 min"), change(one("a", 10 to 90, 10 to 90), one("b", 10 to 180, 10 to 90)).values.text())
    }

    @Test fun `sets without a load do not hide the change of the ones that have it`() {
        fun one(id: String, vararg loads: Double?) = ExercisePrescription(id, "press", "Press", loads.mapIndexed { i, v ->
            SetPrescription("$id-$i", 10, 2, v?.let { PrescribedLoad(it, LoadUnit.MACHINE_SETTING, LoadBasis.MACHINE_SETTING) }, 90) })
        fun change(before: ExercisePrescription, after: ExercisePrescription) = compare(week(1, day("1A", "Día A", before)), proposal(week(2, day("2A", "Día A", after)))).single()
        val up = change(one("a", 3.0, null), one("b", 4.0, 4.0))
        assertEquals(Direction.UP, up.direction); assertEquals(listOf("posición 3 → 4"), up.values.text())
        assertEquals(listOf("sin carga indicada → posición 4"), change(one("a", null, null), one("b", 4.0, 4.0)).values.text())
        assertEquals(listOf("posición 4 → posición 4/sin carga indicada"), change(one("a", 4.0, 4.0), one("b", 4.0, null)).values.text())
    }

    @Test fun `days are matched by name and a moved exercise is compared with its own prescription`() {
        val before = week(1, day("1A", "Día A", ex("1A", "row", "Remo", kg = 40.0)), day("1B", "Día B", ex("1B", "row", "Remo", kg = 50.0)), day("1C", "Día C", ex("1C", "calf", "Gemelo")))
        val next = week(2, day("2B", "Día B", ex("2B", "row", "Remo", kg = 55.0)), day("2A", "Día A", ex("2A", "row", "Remo", kg = 40.0), ex("2A", "calf", "Gemelo")))
        val changes = compare(before, proposal(next))
        assertEquals(listOf("50 → 55 kg"), changes.single().values.text())
        assertEquals("2B-row", changes.single().prescriptionId)
    }

    @Test fun `every sentence of the agent ends in one place`() {
        val next = week(2, day("2A", "Día A", ex("2A", "squat", "Sentadilla", kg = 65.0), ex("2A", "press", "Press", kg = 18.0, basis = LoadBasis.PER_HAND),
            ex("2A", "lateral", "Elevación", reps = 15, kg = 7.5), ex("2A", "row", "Remo"), ex("2A", "cable", "Curl en polea")), day("2B", "Día B", ex("2B", "calf", "Gemelo", sets = 4)))
        val p = proposal(next, listOf("Sentadilla: completaste 3x10 con RIR 2.. ", "Remo: mantiene 60 kg hasta llegar a 12.", "Curl en polea: molesta menos que el Curl.", "Semana de carga normal."),
            listOf("Progresaron Sentadilla y Remo; dormiste poco.", "Sentadilla: 60 → 65 kg."))
        val changes = compare(base, p)
        val review = buildReviewedWeek(next, "prog", emptyList(), changes, reasons = p.reasons, statements = p.differences)
        val rows = review.days.flatMap { it.exercises }.associateBy { it.name }
        // The name is not repeated under the exercise, and the agent's double period is not shown.
        assertEquals("Completaste 3x10 con RIR 2.", rows.getValue("Sentadilla").reason)
        assertEquals("60 → 65 kg.", rows.getValue("Sentadilla").statement)
        // An unchanged exercise keeps what the agent said about it.
        assertNull(rows.getValue("Remo").change); assertEquals("Mantiene 60 kg hasta llegar a 12.", rows.getValue("Remo").reason)
        assertEquals("Molesta menos que el Curl.", rows.getValue("Curl en polea").reason)
        // No reason is made up for the exercise the agent did not mention.
        assertNull(rows.getValue("Gemelo").reason)
        assertEquals(listOf("Progresaron Sentadilla y Remo; dormiste poco.", "Semana de carga normal."), review.agentNotes)
    }

    @Test fun `every rule result is one notice next to its exercise, and none is lost`() {
        val next = week(2, day("2A", "Día A", ex("2A", "squat", "Sentadilla", kg = 90.0), ex("2A", "press", "Press", kg = null), ex("2A", "nuevo", "Hip thrust", rest = 200)))
        val program = TrainingProgram("prog", "Programa", listOf(TrainingBlock("b", "Bloque", listOf(base))))
        val evaluation = ProposalRules.evaluate(proposal(next), ProgramLibrary(1, listOf(program)), setOf("squat", "press"), RuleSettings())
        val changes = compare(base, evaluation.proposal)
        val review = buildReviewedWeek(next, "prog", emptyList(), changes, evaluation.issues)
        val placed = review.ownNotices + review.days.flatMap { d -> d.notices + d.exercises.flatMap { it.notices } } + review.gone.flatMap { it.notices }
        assertEquals(review.notices.toSet(), placed.toSet()); assertEquals(review.notices.size, placed.size)
        assertEquals(evaluation.issues.map { it.code to it.exerciseId }.toSet(), placed.map { it.code to it.exerciseId }.toSet())
        val rows = review.days.single().exercises.associateBy { it.name }
        assertEquals("La carga sube 50\u00A0% y tu límite es 10\u00A0%.", rows.getValue("Sentadilla").notices.single { it.code == "LOAD_INCREASE" }.text)
        assertEquals("Series 1, 2 y 3: falta la carga.", rows.getValue("Press").notices.single { it.code == "LOAD_MISSING" }.text)
        assertEquals(setOf("REST_RANGE", "NEW_EXERCISE"), rows.getValue("Hip thrust").notices.map { it.code }.toSet())
        // What the person reads has no identifiers or enum names; what the agent gets back keeps them.
        placed.forEach { n -> listOf("KG", "PER_HAND", "nuevo", "2A").forEach { assertFalse(n.record, it in n.record) } }
        assertTrue(evaluation.issues.any { "(nuevo)" in it.message })
        assertEquals(Severity.BLOCKING, review.notices.first().severity)
    }

    @Test fun `a findings only about the week stays at week level`() {
        val evaluation = ProposalRules.evaluate(proposal(week(2, day("2A", "Día A", ex("2A", "row", "Remo")))), ProgramLibrary(1, emptyList()), setOf("row"), RuleSettings())
        val review = buildReviewedWeek(evaluation.proposal.week, "prog", emptyList(), issues = evaluation.issues, compared = false)
        assertEquals(listOf("PROGRAM_MISSING"), review.ownNotices.map { it.code })
        assertTrue(review.ownNotices.single().technical!!.contains("prog"))
        assertEquals("Sin semana anterior para comparar", review.tally.sentence())
    }

    private val oldDecision = """{"schemaVersion":1,"rules":{"schemaVersion":1},"decisions":[{"importId":"i","proposalId":"p","version":1,"status":"APPROVED","decidedAtMillis":1,
        "programId":"prog","blockId":"b","weekId":"w2","warnings":["Curl en polea (cable-curl) no aparece en programas, historial ni catálogo.","Press: carga +11 % (18 → 20 KG; máximo 10 %)."],
        "differences":["Press: carga máxima 18 → 20 KG PER_HAND."],"statedDifferences":[],"reasons":["Press: llegaste a 10."],"explanations":[
        {"kind":"INCREASE","exerciseId":"press","exercise":"Press","summary":"Press: carga máxima 18 → 20 KG PER_HAND (+11 %).","evidence":"Última exposición 2026-12-17: máx. 18 kg × 10 · 3 series · RIR mín. 2","reason":"Press: llegaste a 10.."},
        {"kind":"REDUCTION","exerciseId":"press","exercise":"Press","summary":"Press: repeticiones prescritas 30 → 24 en total.","evidence":"Sin historial registrado para este ejercicio en el dispositivo.","reason":"Press: llegaste a 10.."},
        {"kind":"INCREASE","exerciseId":"lat","exercise":"Elevación","summary":"Elevación: series 3 → 4 (+33 %).","evidence":"Sin historial registrado para este ejercicio en el dispositivo.","reason":null},
        {"kind":"INCREASE","exerciseId":"lat","exercise":"Elevación","summary":"Elevación: repeticiones prescritas 45 → 60 en total.","evidence":"Sin historial registrado para este ejercicio en el dispositivo.","reason":null},
        {"kind":"SUBSTITUTION","exerciseId":"cable-curl","exercise":"Curl en polea","summary":"Curl en polea sustituye a Curl martillo (Día B).","evidence":"Curl martillo: Sin historial registrado para este ejercicio en el dispositivo.","reason":null}]}]}"""

    @Test fun `decisions stored by earlier versions still load and read in the same words`() = runTest {
        val state = ProposalStateSerializer.readFrom(ByteArrayInputStream(oldDecision.toByteArray()))
        val decision = state.decisions.single()
        assertTrue(decision.changes.isEmpty()); assertNull(decision.weekName)
        val changes = WeekChanges.fromExplanations(decision.explanations)
        assertEquals(listOf(Direction.UP, Direction.UP, Direction.SWAP), changes.map { it.direction })
        assertEquals(listOf("18 → 20 kg por mano", "30 → 24 reps en total"), changes[0].values.text())
        assertEquals("Llegaste a 10.", changes[0].reason)
        assertEquals("Última vez (17 dic 2026): 18 kg × 10 · 3 series · RIR mínimo 2", changes[0].evidence)
        assertEquals(listOf("3 → 4 series"), changes[1].values.text())
        assertEquals("Curl martillo", changes[2].replaces)
        assertEquals("Curl en polea no aparece en programas, historial ni catálogo.", plainText(decision.warnings.first()))
        assertEquals("Press: carga +11 % (18 → 20 kg; máximo 10 %).", plainText(decision.warnings.last()))
        // A new decision keeps what was shown, and survives a round trip with the strict serializer.
        val saved = state.copy(decisions = state.decisions.map { it.copy(changes = changes, weekName = "Semana 2", baseName = "Semana 1") })
        val out = ByteArrayOutputStream().also { ProposalStateSerializer.writeTo(saved, it) }
        assertEquals(saved, ProposalStateSerializer.readFrom(ByteArrayInputStream(out.toByteArray())))
    }
}
