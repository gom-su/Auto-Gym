package com.example.workoutpoc

import com.example.workoutpoc.catalog.*
import com.example.workoutpoc.data.WorkoutValidation
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.exchange.WeekProposal
import com.example.workoutpoc.exchange.toSessionResult
import com.example.workoutpoc.history.HistoryCsv
import com.example.workoutpoc.history.history
import com.example.workoutpoc.history.review
import com.example.workoutpoc.planning.*
import com.example.workoutpoc.presentation.panelSnapshot
import com.example.workoutpoc.proposal.*
import com.example.workoutpoc.wearprotocol.WatchLoadUnit
import org.junit.Assert.*
import org.junit.Test

/** Contract §2: whoever reads a recorded load reads it in the unit it was recorded in, never in the planned one. */
class RecordedUnitReadersTest {
    private val day = 86_400_000L
    private val t0 = 1_800_000_000_000L
    private val now = ClockSnapshot(1_000, t0 + 100 * day, 5)
    private val lb = WeightUnit.LB

    private fun planned(number: Int, tenths: Int = 1400, type: SetType = SetType.WORK, basis: String? = "TOTAL") =
        PlannedSet("Prensa ficticia", number, 3, tenths, 12, if (type == SetType.WORK) 2 else null, "p$number", "press", WeightUnit.KG, basis,
            restSeconds = 60, maxWeightTenths = 5000, setType = type)

    private fun done(index: Int, tenths: Int, reps: Int, unit: WeightUnit? = null) =
        SetRecord(index, "Prensa ficticia", index + 1, SetValues(tenths, reps, 2), t0, "p${index + 1}", recordedUnit = unit)

    /** An archived session of one exercise planned in kg, with whatever was really recorded. */
    private fun session(id: String, dayOffset: Int, records: List<SetRecord>, plan: List<PlannedSet> = records.map { planned(it.index + 1) }, week: String = id) =
        WorkoutState(sessionId = id, phase = Phase.Completed, index = plan.lastIndex, plan = plan, records = records,
            source = SessionSource("prog", "Programa", "b", week, "Semana $week", 1, "day-$week", "Día A"),
            startedAtMillis = t0 + dayOffset * day, endedAtMillis = t0 + dayOffset * day + 3_600_000).also(WorkoutValidation::validate)

    /** Planned at 140 kg: two sets corrected to 140 lb and one really done in kg. */
    private val mixed = session("mixed", 0, listOf(done(0, 1400, 12, lb), done(1, 1400, 10, lb), done(2, 600, 8)))

    // --- What the agent receives

    @Test fun `the agent receives each set in its recorded unit`() {
        val loads = mixed.toSessionResult()!!.sets.map { it.load }
        assertEquals(listOf(PrescribedLoad(140.0, LoadUnit.LB, LoadBasis.TOTAL), PrescribedLoad(140.0, LoadUnit.LB, LoadBasis.TOTAL),
            PrescribedLoad(60.0, LoadUnit.KG, LoadBasis.TOTAL)), loads)
    }

    @Test fun `a load without a prescribed base is told to the agent in its recorded unit`() {
        val set = session("s", 0, listOf(done(0, 1400, 12, lb)), listOf(planned(1, basis = null))).toSessionResult()!!.sets.single()
        assertNull(set.load)
        assertTrue(set.notes, set.notes!!.contains("Carga registrada: 140 lb;"))
    }

    // --- CSV

    @Test fun `csv gives the recorded load and the prescribed one, each with its unit`() {
        val rows = HistoryCsv.encode(listOf(mixed), WorkoutState(), now.wallMillis).trim().lines().map { it.split(",") }
        fun column(name: String) = rows.drop(1).map { it[rows[0].indexOf(name)] }
        assertEquals(listOf("140.0", "140.0", "60.0"), column("load"))
        assertEquals(listOf("LB", "LB", "KG"), column("unit"))
        assertEquals(listOf("140.0", "140.0", "140.0"), column("prescribed_load"))
        assertEquals(listOf("KG", "KG", "KG"), column("prescribed_unit"))
        assertTrue("every row has every column", rows.all { it.size == rows[0].size })
        assertEquals("the columns that already existed keep their place", listOf("load", "unit", "basis"), rows[0].subList(12, 15))
        assertEquals(27, rows[0].indexOf("week_attempt"))
    }

    // --- Progreso

    @Test fun `one session in two units is two exposures and their loads are never added or compared`() {
        val groups = exposures("press", listOf(mixed)).associateBy { it.unit }
        assertEquals(setOf(WeightUnit.LB, WeightUnit.KG), groups.keys)
        val pounds = groups.getValue(lb).exposures.single()
        assertEquals(1400, pounds.topLoadTenths); assertEquals(12, pounds.bestRepsAtTopLoad); assertEquals(1400L * 22, pounds.volumeTenths)
        val kilos = groups.getValue(WeightUnit.KG).exposures.single()
        assertEquals(600, kilos.topLoadTenths); assertEquals(600L * 8, kilos.volumeTenths)
        assertEquals(listOf(140.0), chartSeries(groups.getValue(lb), ChartMetric.TOP_LOAD, WeekAnnotations()).map { it.value })
        assertEquals(listOf(60.0), chartSeries(groups.getValue(WeightUnit.KG), ChartMetric.TOP_LOAD, WeekAnnotations()).map { it.value })
    }

    @Test fun `the exercise history lists each set in its recorded unit`() {
        assertEquals(listOf(lb, lb, WeightUnit.KG), exerciseHistory("press", listOf(mixed)).map { it.unit })
    }

    @Test fun `weeks are compared only with weeks recorded in the same unit`() {
        val before = session("w1", -7, listOf(done(0, 1300, 10)))
        val after = session("w2", 7, listOf(done(0, 1500, 10, lb)))
        val groups = phaseComparison("press", listOf(before, mixed, after), emptyList(), WeekAnnotations(), PhaseFilter()).associateBy { it.unit }
        val pounds = groups.getValue(lb).rows
        assertEquals(listOf("mixed", "w2"), pounds.map { it.weekId })
        assertEquals(1400L * 22, pounds[0].volumeTenths)
        assertEquals("150 lb against 140 lb", 100, pounds[1].deltaTopLoadTenths)
        val kilos = groups.getValue(WeightUnit.KG).rows
        assertEquals(listOf("w1", "mixed"), kilos.map { it.weekId })
        assertEquals("60 kg against 130 kg", -700, kilos[1].deltaTopLoadTenths)
    }

    @Test fun `a lighter load in pounds is not taken for progress in kilos`() {
        // 100 kg five times, then 200 "more" that are pounds: 90 kg.
        val kilos = (0..4).map { session("k$it", it * 7, listOf(done(0, 1000, 5))) }
        val report = stagnation(mapOf("press" to "Prensa"), kilos + session("p", 35, listOf(done(0, 2000, 5, lb))), WeekAnnotations())
        assertEquals(WeightUnit.KG, report.alerts.single().unit)
        assertEquals(lb, report.insufficient.single().unit)
    }

    @Test fun `an expectation in kilos is not met by a bigger number in pounds`() {
        val base = session("base", 0, listOf(done(0, 1000, 5)))
        val later = session("later", 7, listOf(done(0, 1400, 5, lb)))
        val e = Expectation("e", "i", "press", "Prensa", ChartMetric.TOP_LOAD, ExpectedDirection.INCREASE, 14, t0 + day)
        // 140 lb are 63.5 kg.
        assertEquals(Outcome.UNFAVORABLE, evaluate(e, listOf(base, later), WeekAnnotations(), t0 + 30 * day).outcome)
        val inPounds = session("base", 0, listOf(done(0, 1300, 5, lb)))
        val result = evaluate(e, listOf(inPounds, later), WeekAnnotations(), t0 + 30 * day)
        assertEquals(Outcome.FAVORABLE, result.outcome)
        assertTrue(result.detail, result.detail.contains("Base 130 lb") && result.detail.contains("observado 140 lb"))
    }

    @Test fun `an expectation set before a change to pounds is judged by the real weight`() {
        val base = session("base", 0, listOf(done(0, 600, 10)))
        fun result(direction: ExpectedDirection, pounds: Int, metric: ChartMetric = ChartMetric.TOP_LOAD, reps: Int = 10) = evaluate(Expectation("e", "i", "press", "Prensa", metric, direction, 14, t0 + day),
            listOf(base, session("later", 7, listOf(done(0, pounds, reps, lb)))), WeekAnnotations(), t0 + 30 * day)
        val up = result(ExpectedDirection.INCREASE, 1400)
        assertEquals(Outcome.FAVORABLE, up.outcome)
        assertTrue(up.detail, up.detail.contains("Base 60 kg") && up.detail.contains("observado 140 lb"))
        assertEquals("54.4 kg, with twice the number", Outcome.FAVORABLE, result(ExpectedDirection.DECREASE, 1200).outcome)
        assertEquals(Outcome.UNFAVORABLE, result(ExpectedDirection.MAINTAIN, 1200).outcome)
        // 132.5 lb are the same 60 kg: kept, and neither more nor less.
        assertEquals(Outcome.FAVORABLE, result(ExpectedDirection.MAINTAIN, 1325).outcome)
        assertEquals(Outcome.INCONCLUSIVE, result(ExpectedDirection.INCREASE, 1325).outcome)
        assertEquals(Outcome.FAVORABLE, result(ExpectedDirection.INCREASE, 1325, ChartMetric.TOTAL_REPS, 12).outcome)
        val volume = result(ExpectedDirection.INCREASE, 1325, ChartMetric.VOLUME, 12)
        assertEquals(Outcome.FAVORABLE, volume.outcome)
        assertTrue(volume.detail, volume.detail.contains("Base 600 kg") && volume.detail.contains("observado 1590 lb"))
        // Rounded to the step of the equipment it is still the same load, and so is the volume done with it.
        for (metric in listOf(ChartMetric.TOP_LOAD, ChartMetric.VOLUME)) {
            assertEquals(Outcome.INCONCLUSIVE, result(ExpectedDirection.INCREASE, 1300, metric).outcome)
            assertEquals(Outcome.UNFAVORABLE, result(ExpectedDirection.DECREASE, 1300, metric).outcome)
            assertEquals(Outcome.FAVORABLE, result(ExpectedDirection.INCREASE, 1350, metric).outcome)
        }
        assertEquals("a repetition less", Outcome.UNFAVORABLE, result(ExpectedDirection.INCREASE, 1300, ChartMetric.VOLUME, 9).outcome)
        val light = listOf(session("base", 0, listOf(done(0, 100, 10))), session("later", 7, listOf(done(0, 200, 10, lb))))
        assertEquals("10 kg, then 20 lb", Outcome.FAVORABLE, evaluate(Expectation("e", "i", "press", "Prensa", ChartMetric.TOP_LOAD, ExpectedDirection.MAINTAIN, 14, t0 + day), light, WeekAnnotations(), t0 + 30 * day).outcome)
    }

    // --- Proposal review

    private fun evidence(vararg sessions: WorkoutState): String {
        fun week(id: String, kg: Double) = WeekPlan(id, id, 1, listOf(SessionPlan("$id-a", "Día A", listOf(ExercisePrescription("$id-e", "press", "Prensa ficticia",
            listOf(SetPrescription("$id-1", 12, 2, PrescribedLoad(kg, LoadUnit.KG, LoadBasis.TOTAL), 60)))))))
        val proposal = WeekProposal("p", 1, "prog", "b", "Prueba", week("w2", 145.0), emptyList(), emptyList())
        return ProposalExplain.explain(proposal, week("w1", 140.0), sessions.toList()).single().evidence
    }

    @Test fun `the evidence of a change tells the last loads in their unit, both when there were two`() {
        assertTrue(evidence(session("s", 0, listOf(done(0, 1400, 12, lb)))).endsWith("máx. 140 lb × 12 · 1 series · RIR mín. 2"))
        val both = evidence(mixed)
        assertTrue(both, both.contains("máx. 140 lb × 12 · 2 series") && both.contains("máx. 60 kg × 8 · 1 series"))
    }

    @Test fun `a warm-up left in kilos does not hide the work sets corrected to pounds`() {
        val warmup = planned(1, 700, SetType.APPROACH)
        val s = session("s", 0, listOf(done(0, 700, 12).copy(values = SetValues(700, 12, null)), done(1, 1400, 12, lb)), listOf(warmup, planned(2)))
        val text = evidence(s)
        assertTrue(text, text.contains("máx. 140 lb × 12"))
        assertFalse(text, text.contains("sin series de trabajo"))
    }

    // --- Session, summary and watch

    @Test fun `the summary and the history keep the plan in its unit and what was done in its own`() {
        val set = mixed.review().exercises.single().sets.first()
        assertEquals("140 kg", set.targetWeight); assertEquals("140 lb", set.actualWeight)
        val shown = history(listOf(mixed), WorkoutState(), now.wallMillis).single().sets.first()
        assertEquals(lb, shown.unit); assertEquals(WeightUnit.KG, shown.prescribedUnit)
    }

    private fun resting(record: SetRecord, plan: List<PlannedSet> = listOf(planned(1), planned(2))) = mixed.copy(phase = Phase.Resting, index = 0, plan = plan,
        records = listOf(record), values = SetValues(1400, 12, 2), rest = RestDeadline(61_000, t0 + 60_000, 5), endedAtMillis = null,
        restSegments = listOf(RestSegment("r", "p1", t0, 5, 60, startedAtElapsedMillis = 1_000)))

    @Test fun `the watch corrects the last set in its unit and within the limit of that unit`() {
        val last = resting(done(0, 6000, 12, lb)).panelSnapshot(now).watch!!.lastSet!!
        assertEquals(WatchLoadUnit.LB, last.loadUnit)
        assertEquals(10_000, last.maxWeightTenths)
        assertEquals(5000, resting(done(0, 1400, 12)).panelSnapshot(now).watch!!.lastSet!!.maxWeightTenths)
    }

    // --- The next set to do

    private val reducer = WorkoutReducer(listOf(planned(1)))

    @Test fun `an extra set continues in the unit really used`() {
        val s = resting(done(0, 1400, 12, lb))
        val extra = reducer.reduce(s, s.command(WorkoutEvent.AddSet), now, "x").plan[1]
        assertTrue(extra.extra)
        assertEquals("140 lb", loadLabel(extra.weightTenths, extra.unit))
        assertEquals(50, extra.weightStepTenths); assertEquals(10_000, extra.maxWeightTenths)
        val same = resting(done(0, 1400, 12))
        assertEquals(planned(1).copy(number = 3, prescriptionId = null, extra = true, loadPrescribed = false),
            reducer.reduce(same, same.command(WorkoutEvent.AddSet), now, "x").plan[1])
    }

    @Test fun `undoing a corrected set goes back to the load entered in the planned unit`() {
        val s = resting(done(0, 635, 12))
        val corrected = reducer.edit(s, s.sessionId, s.revision, 0, SetStatus.COMPLETED, SetValues(1400, 12, 2), null, now, lb)
        val twice = reducer.edit(corrected, s.sessionId, corrected.revision, 0, SetStatus.COMPLETED, SetValues(1450, 12, 2), null, now, lb)
        val undone = reducer.reduce(twice, twice.command(WorkoutEvent.UndoLastSet), now, "x")
        assertEquals("63,5 kg", loadLabel(undone.values.weightTenths, undone.plan[undone.index].unit))
        val plain = reducer.edit(s, s.sessionId, s.revision, 0, SetStatus.COMPLETED, SetValues(650, 12, 2), null, now)
        assertEquals(650, reducer.reduce(plain, plain.command(WorkoutEvent.UndoLastSet), now, "x").values.weightTenths)
    }

    // --- Limits

    @Test fun `the load limit is the one of the recorded unit`() {
        val s = resting(done(0, 2700, 12))
        fun edit(tenths: Int, unit: WeightUnit?) = reducer.edit(s, s.sessionId, s.revision, 0, SetStatus.COMPLETED, SetValues(tenths, 12, 2), null, now, unit)
        val heavy = edit(6000, lb)
        WorkoutValidation.validate(heavy)
        assertEquals(lb, heavy.records.single().recordedUnit)
        assertThrows(WorkoutEditException::class.java) { edit(6000, null) }
        assertThrows(WorkoutEditException::class.java) { edit(10_005, lb) }
        // The replaced version is validated in its own unit too.
        WorkoutValidation.validate(reducer.edit(heavy, s.sessionId, heavy.revision, 0, SetStatus.COMPLETED, SetValues(2700, 12, 2), null, now))
        assertThrows(IllegalArgumentException::class.java) { WorkoutValidation.validate(s.copy(records = listOf(done(0, 6000, 12)))) }
    }
}
