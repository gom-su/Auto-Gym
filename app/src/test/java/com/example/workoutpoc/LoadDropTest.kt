package com.example.workoutpoc

import androidx.datastore.core.DataStore
import com.example.workoutpoc.agent.*
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.planning.*
import com.example.workoutpoc.planning.LoadBasis.PER_HAND
import com.example.workoutpoc.planning.LoadBasis.PER_SIDE
import com.example.workoutpoc.planning.LoadBasis.TOTAL
import com.example.workoutpoc.planning.LoadUnit.KG
import com.example.workoutpoc.planning.LoadUnit.LB
import com.example.workoutpoc.proposal.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * A load that really changes between kg and lb is told like one within a unit, a number copied from one unit to the
 * other gets its own warning, and a planned deload is neither.
 */
class LoadDropTest {
    private class MemoryStore<T>(initial: T) : DataStore<T> {
        override val data = MutableStateFlow(initial)
        override suspend fun updateData(transform: suspend (T) -> T): T = transform(data.value).also { data.value = it }
    }

    private fun load(value: Double, unit: LoadUnit, basis: LoadBasis = TOTAL) = PrescribedLoad(value, unit, basis)
    private fun kg(vararg values: Double) = values.map { load(it, KG) }
    private fun lb(vararg values: Double) = values.map { load(it, LB) }
    private val names = mapOf("press" to "Press", "row" to "Remo", "squat" to "Sentadilla")

    private fun week(n: Int, loads: Map<String, List<PrescribedLoad>>, approach: PrescribedLoad? = null) = WeekPlan("w$n", "Semana $n", 1, listOf(SessionPlan("w$n-A", "Día A", loads.map { (id, l) ->
        ExercisePrescription("w$n-$id", id, names.getValue(id), listOfNotNull(approach?.let { SetPrescription("w$n-$id-ap", 12, null, it, 60, SetKind.APPROACH) }) +
            l.mapIndexed { i, load -> SetPrescription("w$n-$id-$i", 10, 2, load, 90) }) })))
    private fun proposal(week: WeekPlan, vararg reasons: String) = WeekProposal("p2", 1, "prog", "b", "Agente ficticio", week, emptyList(), reasons.toList())
    private fun library(base: WeekPlan) = ProgramLibrary(1, listOf(TrainingProgram("prog", "Programa", listOf(TrainingBlock("b", "Bloque", listOf(base))))))

    private fun recorded(vararg sets: Pair<String, PrescribedLoad>, status: PerformanceStatus = PerformanceStatus.COMPLETED) = SessionResult("s1", "w1-A", PerformanceStatus.COMPLETED, null, null, null,
        sets.mapIndexed { i, (id, load) -> SetResult("r$i", id, "press", status, 10, 2, load, null, null) }, emptyList(), "prog")
    private fun rules(from: List<PrescribedLoad>, to: List<PrescribedLoad>, settings: RuleSettings = RuleSettings(), session: SessionResult? = null, approach: PrescribedLoad? = null, preferred: LoadUnit? = to.first().unit) =
        ProposalRules.evaluate(proposal(week(2, mapOf("press" to to)), "Press: motivo ficticio."), library(week(1, mapOf("press" to from), approach)), setOf("press"), settings,
            sessions = listOfNotNull(session), preferredUnits = preferred?.takeIf { it == KG || it == LB }?.let { mapOf("press" to it) }.orEmpty()).issues
    private fun copied(from: List<PrescribedLoad>, to: List<PrescribedLoad>, session: SessionResult? = null, approach: PrescribedLoad? = null) =
        rules(from, to, session = session, approach = approach).singleOrNull { it.code == "LOAD_COPIED" }?.plain

    /** Every exercise is proposed in the unit its user prefers. */
    private suspend fun repository(base: WeekPlan, next: WeekProposal, outline: PlanOutline? = null, settings: RuleSettings = RuleSettings()): ProposalRepository {
        val programs = ProgramRepository(MemoryStore(library(base)))
        val exchanges = ExchangeRepository(MemoryStore(ExchangeArchive(1, emptyList())))
        programs.restore(); exchanges.restore()
        exchanges.save(ExchangePackage(1, ExchangeType.WeekProposal, "import", "2026-12-23T12:00:00Z", proposal = next))
        return ProposalRepository(MemoryStore(ProposalState(rules = settings)), programs, exchanges, { names.keys }, { 1_800_000_000_000 },
            outlines = { listOfNotNull(outline) }, preferredUnits = {
                next.week.days.flatMap { it.exercises }.associate { it.exerciseId to it.sets.first().load!!.unit }.filterValues { it == KG || it == LB } }).also { it.restore() }
    }
    private suspend fun review(from: List<PrescribedLoad>, to: List<PrescribedLoad>, vararg reasons: String) =
        repository(week(1, mapOf("press" to from)), proposal(week(2, mapOf("press" to to)), *reasons)).evaluate("import")

    // --- A change of load without a reason

    @Test fun `a real change between kg and lb without a reason is told, up and down and in both directions`() = runTest {
        for ((from, to, kind) in listOf(Triple(kg(60.0), lb(100.0), ChangeKind.REDUCTION), Triple(kg(60.0), lb(140.0), ChangeKind.INCREASE),
            Triple(lb(135.0), kg(45.0), ChangeKind.REDUCTION), Triple(lb(135.0), kg(65.0), ChangeKind.INCREASE))) {
            val silent = review(from, to, "Semana de carga normal.")
            assertEquals("$from → $to", kind, silent.explanations.single().kind)
            assertTrue("$from → $to", silent.issues.any { it.code == "UNEXPLAINED_CHANGE" && it.exerciseId == "press" })
            assertTrue(review(from, to, "Press: motivo ficticio.").issues.none { it.code == "UNEXPLAINED_CHANGE" })
        }
        assertEquals("Press: carga máxima 60 KG TOTAL → 100 LB TOTAL (-24 %).", review(kg(60.0), lb(100.0)).explanations.single().summary)
    }

    @Test fun `the same weight in the other unit is not a change`() = runTest {
        for ((from, to) in listOf(kg(60.0) to lb(132.5), lb(135.0) to kg(61.0))) {
            val review = review(from, to)
            assertEquals(emptyList<ExplainedChange>(), review.explanations); assertEquals(emptyList<ValidationIssue>(), review.issues)
        }
    }

    /** What [kilos] are in pounds. */
    private fun pounds(kilos: Double) = kilos / 0.45359237
    private fun sign(from: PrescribedLoad, to: PrescribedLoad) = UnitSwitch(from, to).sign

    @Test fun `a load converted and rounded to the step of the equipment is the same weight`() = runTest {
        for ((from, to) in listOf(load(60.0, KG) to load(130.0, LB), load(10.0, KG, PER_HAND) to load(20.0, LB, PER_HAND), load(7.5, KG, PER_SIDE) to load(17.5, LB, PER_SIDE),
            load(135.0, LB) to load(60.0, KG), load(130.0, LB) to load(60.0, KG), load(20.0, LB, PER_HAND) to load(10.0, KG, PER_HAND))) {
            val review = review(listOf(from), listOf(to)); val change = review.changes.single()
            assertEquals("$from → $to", emptyList<ExplainedChange>(), review.explanations)
            assertTrue("$from → $to", review.issues.none { it.code == "UNEXPLAINED_CHANGE" })
            assertEquals("$from → $to", Direction.ADJUST, change.direction)
            assertNull("$from → $to", change.realPercent); assertTrue("$from → $to", change.onlyUnit)
        }
        for ((from, to, way) in listOf(Triple(load(60.0, KG), load(135.0, LB), Direction.UP), Triple(load(60.0, KG), load(125.0, LB), Direction.DOWN),
            Triple(load(10.0, KG), load(25.0, LB), Direction.UP), Triple(load(3.0, KG), load(5.0, LB), Direction.DOWN), Triple(load(5.0, LB), load(3.0, KG), Direction.UP),
            Triple(load(135.0, LB), load(62.5, KG), Direction.UP), Triple(load(135.0, LB), load(57.5, KG), Direction.DOWN), Triple(load(25.0, LB), load(10.0, KG), Direction.DOWN))) {
            val review = review(listOf(from), listOf(to)); val change = review.changes.single()
            assertEquals("$from → $to", way, change.direction)
            assertEquals("$from → $to", way == Direction.UP, change.realPercent!! > 0)
            assertTrue("$from → $to", review.issues.any { it.code == "UNEXPLAINED_CHANGE" })
        }
    }

    @Test fun `the margin ends at half a step, with 10 percent at most and 1 percent at least`() {
        for (side in listOf(-1, 1)) {
            // Half a step: 2.5 lb when passing to lb, 1.25 kg when passing to kg.
            assertEquals(0, sign(load(60.0, KG), load(pounds(60.0) + side * 2.5, LB)))
            assertEquals(side, sign(load(60.0, KG), load(pounds(60.0) + side * 2.51, LB)))
            assertEquals(0, sign(load(pounds(60.0), LB), load(60.0 + side * 1.25, KG)))
            assertEquals(side, sign(load(pounds(60.0), LB), load(60.0 + side * 1.26, KG)))
        }
        // Light loads: 10 % of the larger one.
        assertEquals(0, sign(load(5.0, KG), load(pounds(4.5), LB))); assertEquals(-1, sign(load(5.0, KG), load(pounds(4.49), LB)))
        assertEquals(0, sign(load(pounds(4.5), LB), load(5.0, KG))); assertEquals(1, sign(load(pounds(4.49), LB), load(5.0, KG)))
        // Heavy ones: 1 %, more than half a step.
        assertEquals(0, sign(load(200.0, KG), load(pounds(198.0), LB))); assertEquals(-1, sign(load(200.0, KG), load(pounds(197.9), LB)))
        assertEquals(0, sign(load(pounds(198.0), LB), load(200.0, KG))); assertEquals(1, sign(load(pounds(197.9), LB), load(200.0, KG)))
        assertEquals(1, sign(load(0.0, KG), load(2.5, LB))); assertEquals(0, sign(load(0.0, KG), load(0.0, LB)))
    }

    @Test fun `the limit of load increase keeps its exact percentage`() {
        // 24 lb are 10.9 kg: rounding for the review, 9 % for the limit.
        assertEquals(0, sign(load(10.0, KG), load(24.0, LB)))
        assertEquals(listOf("LOAD_INCREASE"), rules(kg(10.0), lb(24.0), RuleSettings(maxLoadIncreasePercent = 5)).map { it.code })
        assertEquals(emptyList<String>(), rules(kg(10.0), lb(24.0)).map { it.code })
    }

    @Test fun `what rounding leaves out does not add up over the weeks`() = runTest {
        // After the change of unit every week is compared in lb, to the exact number.
        assertEquals(emptyList<ExplainedChange>(), review(kg(60.0), lb(130.0)).explanations)
        assertEquals(ChangeKind.REDUCTION, review(lb(130.0), lb(129.0)).explanations.single().kind)
        // Also in a week where a lighter set is still in kg, or comes back to it.
        assertEquals(ChangeKind.REDUCTION, review(lb(130.0, 130.0), lb(129.0) + kg(40.0)).explanations.single().kind)
        assertEquals(ChangeKind.INCREASE, review(kg(60.0) + lb(90.0), kg(60.5, 60.5)).explanations.single().kind)
        // Going back and forth with the usual steps returns to the same load and to no other, up to where 1 % is the margin.
        for (n in 2..44) {
            val start = n * 2.5
            for (p in 1..60) if (sign(load(start, KG), load(p * 5.0, LB)) == 0)
                assertEquals("$start kg, ${p * 5} lb", emptyList<Double>(), (1..60).map { it * 2.5 }.filter { it != start && sign(load(p * 5.0, LB), load(it, KG)) == 0 })
        }
    }

    @Test fun `another basis, a machine setting and body weight are not compared`() = runTest {
        for (to in listOf(load(60.0, LB, PER_SIDE), load(60.0, LoadUnit.MACHINE_SETTING, LoadBasis.MACHINE_SETTING), load(60.0, LoadUnit.BODYWEIGHT, LoadBasis.BODYWEIGHT))) {
            for ((from, next) in listOf(load(60.0, KG) to to, to to load(60.0, KG))) {
                val review = review(listOf(from), listOf(next))
                assertEquals("$from → $next", emptyList<ExplainedChange>(), review.explanations)
                assertEquals("$from → $next", listOf("UNIT_CHANGE"), review.issues.map { it.code })
                assertNull(review.changes.single().loadNote)
            }
        }
    }

    // --- A number copied from one unit to the other

    @Test fun `a copied number is told even with a reason, with what it really weighs`() {
        val down = rules(kg(60.0, 60.0), lb(60.0, 60.0)).single()
        assertEquals("LOAD_COPIED" to Severity.WARNING, down.code to down.severity)
        assertEquals("Pasa de 60 kg a 60 lb, que son 27 kg: parece que se copió el número sin convertirlo.", down.plain)
        assertEquals("Press: la carga pasa de 60 KG a 60 LB, que son 27.2 KG. Parece que se copió el número sin convertirlo: 60 KG son 132.3 LB.", down.message)
        // The other way it weighs more than double: one finding, not two.
        val up = rules(lb(60.0), kg(60.0)).single()
        assertEquals("Pasa de 60 lb a 60 kg, que son 132 lb: parece que se copió el número sin convertirlo.", up.plain)
        assertEquals("Pasa de 7,5 kg a 7,5 lb por lado, que son 3,4 kg: parece que se copió el número sin convertirlo.",
            copied(listOf(load(7.5, KG, PER_SIDE)), listOf(load(7.5, LB, PER_SIDE))))
        // Without a preference the unit is a second finding.
        assertEquals(setOf("UNIT_CHANGE", "LOAD_COPIED"), rules(kg(60.0), lb(60.0), preferred = null).map { it.code }.toSet())
    }

    @Test fun `a step on top of the copied number is still a copy, and a converted load never is`() {
        for (value in listOf(54.0, 57.5, 62.5, 66.0)) { assertNotNull("$value lb", copied(kg(60.0), lb(value))); assertNotNull("$value kg", copied(lb(60.0), kg(value))) }
        for (value in listOf(50.0, 70.0, 100.0, 120.0, 132.5, 145.0)) assertNull("$value lb", copied(kg(60.0), lb(value)))
        for (value in listOf(20.0, 27.5, 30.0, 40.0)) assertNull("$value kg", copied(lb(60.0), kg(value)))
        assertNull("the same unit", copied(kg(60.0), kg(60.0)))
        assertNull("nothing to convert", copied(listOf(load(0.0, KG, PER_SIDE)), listOf(load(0.0, LB, PER_SIDE))))
        assertNull(copied(kg(60.0), listOf(load(60.0, LB, PER_HAND))))
        assertNull(copied(kg(60.0), listOf(load(60.0, LoadUnit.MACHINE_SETTING, LoadBasis.MACHINE_SETTING))))
        assertNull(copied(listOf(load(10.0, LoadUnit.BODYWEIGHT, LoadBasis.BODYWEIGHT)), lb(10.0)))
    }

    @Test fun `every load counts, not only the heaviest, and a lighter set well converted is no copy`() {
        assertEquals("Pasa de 40 kg a 40 lb, que son 18 kg: parece que se copió el número sin convertirlo.", copied(kg(60.0, 40.0), lb(132.5, 40.0)))
        // 100 lb are the 45 kg of the second set, although 100 is also the number of the first.
        assertNull(copied(kg(100.0, 45.0), lb(220.0, 100.0)))
    }

    @Test fun `it is no copy when the person already trained with that weight`() {
        // The plan had the wrong unit: 60 was in lb, the person corrected it and the next week goes on from there.
        assertNull(copied(kg(60.0, 60.0), lb(62.5, 62.5), recorded("w1-press-0" to load(60.0, LB), "w1-press-1" to load(60.0, LB))))
        assertNull(copied(lb(60.0), kg(60.0), recorded("w1-press-0" to load(60.0, KG))))
        // It is when the records say otherwise, or do not say: another set, a set not done or the approach before the work.
        assertNotNull(copied(kg(60.0), lb(60.0), recorded("w1-press-0" to load(135.0, LB))))
        assertNotNull(copied(kg(60.0), lb(60.0), recorded("w1-press-0" to load(60.0, LB), status = PerformanceStatus.OMITTED)))
        assertNotNull(copied(kg(60.0), lb(60.0), recorded("w1-press-ap" to load(30.0, KG), "w1-press-0" to load(60.0, KG)), approach = load(30.0, KG)))
    }

    @Test fun `it follows the setting of changes without a reason, and never hides a stricter limit`() {
        assertEquals(emptyList<ValidationIssue>(), rules(kg(60.0), lb(60.0), RuleSettings(unexplainedChange = Severity.OFF)))
        assertEquals(Severity.BLOCKING, rules(kg(60.0), lb(60.0), RuleSettings(unexplainedChange = Severity.BLOCKING)).single().severity)
        assertEquals(setOf("LOAD_COPIED" to Severity.WARNING, "LOAD_INCREASE" to Severity.BLOCKING),
            rules(lb(60.0), kg(60.0), RuleSettings(loadIncrease = Severity.BLOCKING)).map { it.code to it.severity }.toSet())
        assertEquals(listOf("LOAD_INCREASE"), rules(lb(60.0), kg(60.0), RuleSettings(unexplainedChange = Severity.OFF)).map { it.code })
    }

    @Test fun `the review tells a copied number once, and does not stop the approval`() = runTest {
        val silent = review(kg(60.0), lb(60.0))
        assertEquals(listOf("LOAD_COPIED"), silent.issues.map { it.code })
        assertTrue(silent.canApprove)
        val notice = notices(silent.issues).single()
        assertEquals("Regenera pidiendo la carga convertida.", notice.advice)
        assertEquals("Carga sin convertir", groupNotices(listOf(notice)).single().title)
    }

    // --- What the review shows

    @Test fun `the review says how much the real weight moves`() = runTest {
        val down = review(kg(60.0), lb(100.0)).changes.single()
        assertEquals(Direction.DOWN, down.direction)
        assertEquals(listOf(ValueChange(ChangedField.LOAD, "60 kg", "100 lb")), down.values)
        assertEquals("El peso real baja 24\u00A0%. En lb, la unidad que usas en este ejercicio.", down.loadNote)
        assertTrue(review(kg(60.0), lb(140.0)).changes.single().loadNote!!.startsWith("El peso real sube 6\u00A0%."))
        assertEquals("the same weight", "En lb, la unidad que usas en este ejercicio.", review(kg(60.0), lb(132.5)).changes.single().loadNote)
        assertNull("the numbers already say it", review(kg(60.0), kg(50.0)).changes.single().loadNote)
    }

    @Test fun `the percentage is stored only when there is one, and earlier decisions still load`() = runTest {
        val old = """{"schemaVersion":1,"rules":{"schemaVersion":1,"unexplainedChange":"OFF"},"decisions":[{"importId":"i","proposalId":"p","version":1,"status":"APPROVED","decidedAtMillis":1,
            "programId":"prog","blockId":"b","weekId":"w2","warnings":[],"differences":[],"statedDifferences":[],"reasons":[],"changes":[{"direction":"DOWN","exerciseId":"press","name":"Press",
            "values":[{"field":"LOAD","before":"60 kg","after":"100 lb"}],"unitNote":"En lb, la unidad que usas en este ejercicio."}]}]}"""
        val state = ProposalStateSerializer.readFrom(ByteArrayInputStream(old.toByteArray()))
        assertEquals(Severity.OFF, state.rules.unexplainedChange)
        suspend fun write(s: ProposalState) = ByteArrayOutputStream().also { ProposalStateSerializer.writeTo(s, it) }.toString("UTF-8")
        assertFalse(write(state).contains("realPercent"))
        val saved = state.copy(decisions = state.decisions.map { it.copy(changes = review(kg(60.0), lb(100.0)).changes) })
        assertTrue(write(saved).contains("\"realPercent\":-24"))
        assertEquals(saved, ProposalStateSerializer.readFrom(ByteArrayInputStream(write(saved).toByteArray())))
    }

    // --- Deload

    private fun plan(deload: Boolean) = PlanOutline("plan", 1, "prog", "Programa", "Plan ficticio", emptyList(), emptyList(),
        listOf(DayTemplate("a", "Día A", exercises = names.map { (id, name) -> TemplateExercise(id, name) })), listOf(OutlineBlock("b", "Bloque")),
        (1..4).map { OutlineWeek(it, "b", "Base", if (it == 2 && deload) "Descarga" else "Carga", it == 2 && deload, emptyList()) })

    @Test fun `a planned deload does not fill the review with warnings`() = runTest {
        val base = week(1, mapOf("press" to kg(60.0, 60.0, 60.0), "row" to kg(50.0, 50.0, 50.0), "squat" to kg(100.0, 100.0, 100.0)))
        // Two exercises in lb and one in kg, all about 20 % lighter and with a set less, and one reason for the whole week.
        val easy = mapOf("press" to lb(105.0, 105.0), "row" to kg(40.0, 40.0), "squat" to lb(175.0, 175.0))
        fun codes(e: ProposalEvaluation) = e.issues.map { it.code }.filter { it != "OUTLINE_NO_DATA" }
        val planned = repository(base, proposal(week(2, easy), "Semana de descarga: menos series y menos carga."), plan(true)).evaluate("import")
        assertEquals(emptyList<String>(), codes(planned))
        assertEquals(List(3) { Direction.DOWN }, planned.changes.map { it.direction })
        // The same week when the plan does not ask for it, unless each exercise has its reason.
        val unplanned = repository(base, proposal(week(2, easy), "Semana de descarga: menos series y menos carga."), plan(false)).evaluate("import")
        assertEquals(names.keys, unplanned.issues.filter { it.code == "UNEXPLAINED_CHANGE" }.map { it.exerciseId }.toSet())
        assertEquals(emptyList<String>(), codes(repository(base, proposal(week(2, easy), "Press, Remo y Sentadilla bajan por la molestia que anotaste."), plan(false)).evaluate("import")))
        // What goes up and a copied number are told in a deload too.
        val wrong = repository(base, proposal(week(2, easy + mapOf("press" to lb(60.0, 60.0), "row" to kg(52.5, 52.5)))), plan(true)).evaluate("import")
        assertEquals(setOf("LOAD_COPIED" to "press", "UNEXPLAINED_CHANGE" to "row"), wrong.issues.filter { it.code != "OUTLINE_NO_DATA" }.map { it.code to it.exerciseId }.toSet())
    }

    // --- The correction round of the generation

    private val brief = NextWeekBrief("prog", "plan", 1, BriefStatus.READY, 4, 1, 1, "w1", emptyList(), emptyList(), 2, "b", "Bloque", 2, 4, null, "")
    private class Chat(private vararg val replies: () -> String) : AgentChat {
        val sent = mutableListOf<String>()
        override suspend fun send(text: String): AgentReply { sent += text; return AgentReply(replies[sent.size - 1]()) }
    }
    private fun answer(loads: List<PrescribedLoad>, block: String = "b") = { ExchangeCodec.encode(ExchangePackage(2, ExchangeType.WeekProposal, "any", "2026-12-23T12:00:00Z",
        proposal = proposal(week(2, mapOf("press" to loads)), "Press: motivo ficticio.").copy(blockId = block))) }
    private suspend fun generate(chat: Chat): List<PrescribedLoad?> {
        val proposals = repository(week(1, mapOf("press" to kg(60.0))), proposal(week(2, mapOf("press" to lb(60.0)))))
        val step = WeekGeneration(chat, brief, emptySet(), { p -> proposals.check(p).blocking.map { it.message } },
            doubts = { p -> proposals.check(p).warnings.filter { it.code == "LOAD_COPIED" }.map { it.message } }).start("{}", "2026-12-23", null)
        return (step as GenerationStep.Proposal).pkg.proposal!!.week.days.single().exercises.single().sets.map { it.load }
    }

    @Test fun `a copied number goes back to Claude once, and the corrected week is the one saved`() = runTest {
        val chat = Chat(answer(lb(60.0)), answer(lb(130.0)))
        assertEquals(lb(130.0), generate(chat))
        assertTrue(chat.sent[1], chat.sent[1].contains("60 KG son 132.3 LB") && chat.sent[1].contains("La semana es válida"))
        val right = Chat(answer(lb(130.0)))
        assertEquals(lb(130.0), generate(right)); assertEquals(1, right.sent.size)
    }

    @Test fun `asking about a copied number never loses a week that could be reviewed`() = runTest {
        // It says the same again, answers with something else, or does not answer.
        val question = """{"questions":[{"topic":"Carga","text":"¿Son 60 lb?","options":["Sí","No","No lo sé"]}]}"""
        for (second in listOf(answer(lb(60.0)), answer(lb(130.0), "otro"), { "Lo siento" }, { question }, { throw AgentException("Sin conexión.") })) {
            val chat = Chat(answer(lb(60.0)), second)
            assertEquals(lb(60.0), generate(chat)); assertEquals(2, chat.sent.size)
        }
        try { generate(Chat(answer(lb(60.0)), { throw CancellationException("stop") })); fail() } catch (_: CancellationException) { }
        // The only correction was for a block: the doubt goes with it and the second answer is accepted as it is.
        val blocked = Chat(answer(listOf(load(60.0, LB), load(20.0, LB, PER_SIDE))), answer(lb(60.0)))
        assertEquals(lb(60.0), generate(blocked)); assertEquals(2, blocked.sent.size)
        assertTrue(blocked.sent[1], blocked.sent[1].contains("no son comparables") && blocked.sent[1].contains("60 KG son 132.3 LB"))
    }
}
