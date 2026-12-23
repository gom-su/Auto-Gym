package com.example.workoutpoc

import androidx.datastore.core.DataStore
import com.example.workoutpoc.agent.*
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.planning.*
import com.example.workoutpoc.planning.LoadBasis.*
import com.example.workoutpoc.planning.LoadUnit.*
import com.example.workoutpoc.proposal.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * A week that passes an exercise between kg and lb because that is the unit its user records in: it is accepted and
 * read as such, its real weight is still checked, and any other change of unit or basis stays a problem.
 */
class PreferredUnitWeekTest {
    private class MemoryStore<T>(initial: T) : DataStore<T> {
        override val data = MutableStateFlow(initial)
        override suspend fun updateData(transform: suspend (T) -> T): T = transform(data.value).also { data.value = it }
    }

    private fun week(n: Int, vararg loads: PrescribedLoad, reps: Int = 10) = WeekPlan("w$n", "Semana $n", 1, listOf(SessionPlan("w$n-A", "Día A", listOf(
        ExercisePrescription("w$n-press", "press", "Press", loads.mapIndexed { i, load -> SetPrescription("w$n-press-$i", reps, 2, load, 90) })))))
    private fun load(value: Double, unit: LoadUnit, basis: LoadBasis = TOTAL) = PrescribedLoad(value, unit, basis)
    private fun library(base: WeekPlan) = ProgramLibrary(1, listOf(TrainingProgram("prog", "Programa", listOf(TrainingBlock("b", "Bloque", listOf(base))))))
    private fun proposal(week: WeekPlan) = WeekProposal("p2", 1, "prog", "b", "Agente ficticio", week, emptyList(), listOf("Press: completaste todas las series."))
    private val lb = mapOf("press" to LB)
    private val kg = mapOf("press" to KG)

    private fun evaluate(from: PrescribedLoad, to: PrescribedLoad, preferred: Map<String, LoadUnit>, rules: RuleSettings = RuleSettings()) =
        ProposalRules.evaluate(proposal(week(2, to, to)), library(week(1, from, from)), setOf("press"), rules, preferredUnits = preferred)
    private fun ProposalEvaluation.codes() = issues.map { it.code to it.severity }
    private fun change(from: List<PrescribedLoad>, to: List<PrescribedLoad>, preferred: Map<String, LoadUnit> = lb, reps: Int = 10): WeekChange {
        val base = week(1, *from.toTypedArray()); val p = proposal(week(2, *to.toTypedArray(), reps = reps))
        return WeekChanges.compare(p, base, ProposalExplain.explain(p, base, emptyList()), preferred).single()
    }

    @Test fun `passing to the unit the person uses is not a finding`() {
        assertEquals(emptyList<ValidationIssue>(), evaluate(load(60.0, KG), load(135.0, LB), lb).issues)
        assertEquals(emptyList<ValidationIssue>(), evaluate(load(135.0, LB), load(60.0, KG), kg).issues)
        assertEquals(emptyList<ValidationIssue>(), evaluate(load(10.0, KG, PER_HAND), load(22.5, LB, PER_HAND), lb).issues)
        // The comparison still tells it, each load in its own unit.
        assertEquals(listOf("Press: carga máxima 60 KG TOTAL → 135 LB TOTAL."), evaluate(load(60.0, KG), load(135.0, LB), lb).differences)
        assertEquals("Press: carga máxima 60 kg → 135 lb.", plainText(evaluate(load(60.0, KG), load(135.0, LB), lb).differences.single()))
    }

    @Test fun `passing to a unit that is not the preferred one keeps the configured severity`() {
        for (preferred in listOf(emptyMap(), kg, mapOf("squat" to LB))) {
            assertEquals(listOf("UNIT_CHANGE" to Severity.BLOCKING), evaluate(load(60.0, KG), load(135.0, LB), preferred).codes())
            assertEquals(listOf("UNIT_CHANGE" to Severity.WARNING), evaluate(load(60.0, KG), load(135.0, LB), preferred, RuleSettings(unitChange = Severity.WARNING)).codes())
        }
        val issue = evaluate(load(135.0, LB), load(60.0, KG), lb).blocking.single()
        assertEquals("Press: cambia la unidad de carga (LB TOTAL → KG TOTAL) a una que no es la preferida del ejercicio; usa LB.", issue.message)
        assertEquals("La carga pasa de lb a kg, que no es la unidad que usas en este ejercicio.", issue.plain)
        assertTrue(evaluate(load(60.0, KG), load(135.0, LB), emptyMap()).blocking.single().message.endsWith("usa KG TOTAL."))
    }

    @Test fun `a change of basis stays blocked, also to the preferred unit`() {
        for (to in listOf(load(70.0, LB, PER_SIDE), load(30.0, KG, PER_SIDE), load(6.0, LoadUnit.MACHINE_SETTING, LoadBasis.MACHINE_SETTING), load(0.0, LoadUnit.BODYWEIGHT, LoadBasis.BODYWEIGHT))) {
            val evaluation = evaluate(load(60.0, KG), to, lb)
            assertEquals(listOf("UNIT_CHANGE" to Severity.BLOCKING), evaluation.codes())
            assertTrue(evaluation.issues.single().message.contains("las cargas no son comparables"))
        }
        // One of two bases disappears: the unit of the other does not excuse it.
        val both = ProposalRules.evaluate(proposal(week(2, load(135.0, LB))), library(week(1, load(60.0, KG), load(20.0, KG, PER_HAND))), setOf("press"), RuleSettings(), preferredUnits = lb)
        assertEquals(listOf("UNIT_CHANGE"), both.blocking.map { it.code })
    }

    @Test fun `an increase over the limit is caught across units, with each load in its own`() {
        val issue = evaluate(load(60.0, KG), load(200.0, LB), lb).issues.single()
        assertEquals("LOAD_INCREASE" to Severity.WARNING, issue.code to issue.severity)
        assertEquals("Press: carga +51 % (60 KG → 200 LB, comparadas en kg; máximo 10 %).", issue.message)
        assertEquals("La carga sube 51\u00A0% (60 kg → 200 lb) y tu límite es 10\u00A0%.", issue.plain)
        // A smaller number can be a heavier load.
        assertEquals("La carga sube 14\u00A0% (135 lb → 70 kg) y tu límite es 10\u00A0%.", evaluate(load(135.0, LB), load(70.0, KG), kg).issues.single().plain)
        // Whatever the unit rule says about it.
        assertEquals(setOf("UNIT_CHANGE", "LOAD_INCREASE"), evaluate(load(60.0, KG), load(200.0, LB), emptyMap()).issues.map { it.code }.toSet())
        assertEquals(Severity.BLOCKING, evaluate(load(60.0, KG), load(200.0, LB), lb, RuleSettings(loadIncrease = Severity.BLOCKING)).issues.single().severity)
    }

    @Test fun `an increase within the limit or a decrease is not a finding`() {
        // 145 lb are 65.8 kg, +9.6 %; 100 lb are 45.4 kg although the number is larger.
        for (value in listOf(145.0, 132.5, 100.0)) assertEquals("$value lb", emptyList<ValidationIssue>(), evaluate(load(60.0, KG), load(value, LB), lb).issues)
        assertEquals(emptyList<ValidationIssue>(), evaluate(load(0.0, KG, PER_SIDE), load(0.0, LB, PER_SIDE), lb).issues)
    }

    @Test fun `sets in both units are compared by the heaviest real weight`() {
        fun codes(from: List<PrescribedLoad>, to: List<PrescribedLoad>) = ProposalRules.evaluate(proposal(week(2, *to.toTypedArray())), library(week(1, *from.toTypedArray())),
            setOf("press"), RuleSettings(), preferredUnits = lb).issues.map { it.code }
        assertEquals(emptyList<String>(), codes(listOf(load(60.0, KG), load(100.0, LB)), listOf(load(135.0, LB), load(135.0, LB))))
        assertEquals(emptyList<String>(), codes(listOf(load(60.0, KG), load(60.0, KG)), listOf(load(60.0, KG), load(135.0, LB))))
        assertEquals(listOf("LOAD_INCREASE"), codes(listOf(load(60.0, KG), load(60.0, KG)), listOf(load(60.0, KG), load(200.0, LB))))
        assertEquals("back to kg", listOf("UNIT_CHANGE"), codes(listOf(load(60.0, KG), load(135.0, LB)), listOf(load(60.0, KG), load(60.0, KG))))
    }

    @Test fun `the review shows both loads and says whose unit it is`() {
        val up = change(listOf(load(60.0, KG), load(60.0, KG)), listOf(load(135.0, LB), load(135.0, LB)))
        assertEquals(listOf(ValueChange(ChangedField.LOAD, "60 kg", "135 lb")), up.values)
        assertEquals("En lb, la unidad que usas en este ejercicio.", up.unitNote)
        assertEquals(Direction.UP, up.direction)
        // Several loads read as a range on each side.
        assertEquals(listOf(ValueChange(ChangedField.LOAD, "10–12 kg", "22,5–27,5 lb", "por mano")),
            change(listOf(load(10.0, KG, PER_HAND), load(12.0, KG, PER_HAND)), listOf(load(22.5, LB, PER_HAND), load(27.5, LB, PER_HAND))).values)
        assertNull("nobody asked for it", change(listOf(load(60.0, KG)), listOf(load(135.0, LB)), emptyMap()).unitNote)
        assertNull("another basis", change(listOf(load(60.0, KG)), listOf(load(70.0, LB, PER_SIDE))).unitNote)
        assertNull("the unit is the same", change(listOf(load(135.0, LB)), listOf(load(140.0, LB))).unitNote)
    }

    @Test fun `the mark follows the real weight and not the number`() {
        fun direction(from: PrescribedLoad, to: PrescribedLoad, reps: Int = 10) = change(listOf(from), listOf(to), reps = reps)
        assertEquals(Direction.DOWN, direction(load(60.0, KG), load(120.0, LB)).direction)
        assertEquals(Direction.UP, direction(load(135.0, LB), load(65.0, KG)).direction)
        assertEquals(Direction.DOWN, direction(load(60.0, KG), load(60.0, LB)).direction)
        // The same weight as near as the plates allow: nothing goes up or down, and there is nothing to explain.
        val same = direction(load(60.0, KG), load(132.5, LB))
        assertEquals(Direction.ADJUST, same.direction); assertTrue(same.onlyUnit)
        assertFalse(direction(load(60.0, KG), load(135.0, LB)).onlyUnit)
        // Then the rest of the prescription decides.
        val reps = direction(load(60.0, KG), load(132.5, LB), reps = 12)
        assertEquals(Direction.UP, reps.direction); assertFalse(reps.onlyUnit)
        assertEquals(Direction.ADJUST, direction(load(60.0, KG), load(70.0, LB, PER_SIDE)).direction)
    }

    private suspend fun repository(preferred: Map<String, LoadUnit>): Pair<ProposalRepository, ProgramRepository> {
        val programs = ProgramRepository(MemoryStore(library(week(1, load(60.0, KG), load(60.0, KG)))))
        val exchanges = ExchangeRepository(MemoryStore(ExchangeArchive(1, emptyList())))
        programs.restore(); exchanges.restore()
        exchanges.save(ExchangePackage(1, ExchangeType.WeekProposal, "import-lb", "2026-12-23T12:00:00Z", proposal = proposal(week(2, load(135.0, LB), load(135.0, LB)))))
        return ProposalRepository(MemoryStore(ProposalState()), programs, exchanges, { setOf("press") }, { 1_800_000_000_000 }, preferredUnits = { preferred })
            .also { it.restore() } to programs
    }

    @Test fun `the week in the preferred unit is reviewed, summarized and approved`() = runTest {
        val (proposals, programs) = repository(lb)
        val evaluation = proposals.evaluate("import-lb")
        assertEquals(emptyList<ValidationIssue>(), evaluation.issues)
        assertEquals("1 sube.", evaluation.digest())
        val decision = proposals.approve("import-lb")
        assertEquals(emptyList<String>(), decision.warnings)
        assertEquals("En lb, la unidad que usas en este ejercicio.", decision.changes.single().unitNote)
        // What is saved is what the agent prescribed.
        assertEquals(load(135.0, LB), programs.library.value.programs.single().blocks.single().weeks.last().days.single().exercises.single().sets.first().load)
        val (blocked, untouched) = repository(emptyMap())
        try { blocked.approve("import-lb"); fail() } catch (e: ProposalException) { assertTrue(e.message!!.contains("bloqueos")) }
        assertEquals(1, untouched.library.value.programs.single().blocks.single().weeks.size)
    }

    @Test fun `the generation accepts the week in the preferred unit at the first answer, and sends back any other`() = runTest {
        val brief = NextWeekBrief("prog", "plan", 1, BriefStatus.READY, 4, 1, 1, "w1", emptyList(), emptyList(), 2, "b", "Bloque", 2, 4, null, "")
        class Chat(vararg replies: String) : AgentChat {
            val sent = mutableListOf<String>(); private val queue = ArrayDeque(replies.toList())
            override suspend fun send(text: String): AgentReply { sent += text; return AgentReply(queue.removeFirst()) }
        }
        fun answer(value: Double, unit: LoadUnit) = ExchangeCodec.encode(ExchangePackage(2, ExchangeType.WeekProposal, "any", "2026-12-23T12:00:00Z",
            proposal = proposal(week(2, load(value, unit), load(value, unit)))))
        suspend fun generate(chat: Chat, preferred: Map<String, LoadUnit>): WeekPlan {
            val (proposals, _) = repository(preferred)
            val step = WeekGeneration(chat, brief, emptySet(), { p -> proposals.check(p).blocking.map { it.message } }).start("{}", "2026-12-23", null)
            return (step as GenerationStep.Proposal).pkg.proposal!!.week
        }
        val accepted = Chat(answer(135.0, LB))
        assertEquals(load(135.0, LB), generate(accepted, lb).days.single().exercises.single().sets.first().load)
        assertEquals(1, accepted.sent.size)
        val corrected = Chat(answer(135.0, LB), answer(60.0, KG))
        assertEquals(load(60.0, KG), generate(corrected, emptyMap()).days.single().exercises.single().sets.first().load)
        assertTrue(corrected.sent[1], corrected.sent[1].contains("a una que no es la preferida del ejercicio; usa KG TOTAL."))
    }

    @Test fun `saved rules and decisions still load, and only a decision with the note writes it`() = runTest {
        val old = """{"schemaVersion":1,"rules":{"schemaVersion":1,"maxLoadIncreasePercent":5,"unitChange":"WARNING"},"decisions":[{"importId":"i","proposalId":"p","version":1,"status":"APPROVED",
            "decidedAtMillis":1,"programId":"prog","blockId":"b","weekId":"w2","warnings":[],"differences":[],"statedDifferences":[],"reasons":[],
            "changes":[{"direction":"UP","exerciseId":"press","name":"Press","values":[{"field":"LOAD","before":"60","after":"65","unit":"kg"}]}]}]}"""
        val state = ProposalStateSerializer.readFrom(ByteArrayInputStream(old.toByteArray()))
        assertEquals(Severity.WARNING, state.rules.unitChange); assertEquals(5, state.rules.maxLoadIncreasePercent)
        suspend fun write(s: ProposalState) = ByteArrayOutputStream().also { ProposalStateSerializer.writeTo(s, it) }.toString("UTF-8")
        assertFalse(write(state).contains("unitNote"))
        val noted = state.copy(decisions = state.decisions.map { d -> d.copy(changes = listOf(change(listOf(load(60.0, KG)), listOf(load(135.0, LB))))) })
        assertTrue(write(noted).contains("\"unitNote\":\"En lb"))
        assertEquals(noted, ProposalStateSerializer.readFrom(ByteArrayInputStream(write(noted).toByteArray())))
    }
}
