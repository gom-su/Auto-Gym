package com.example.workoutpoc

import com.example.workoutpoc.domain.*
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.planning.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.Instant

/** The latest trained weeks go complete and the earlier ones summarised, without losing or inventing anything. */
class HistorySummaryTest {
    private val day = 86_400_000L
    private fun LocalContext.short(complete: Int = HistorySummaries.COMPLETE_WEEKS) = HistorySummaries.shorten(full, sessions, complete)
    /** The same local data with other recorded sessions, and its brief computed again. */
    private fun LocalContext.recorded(states: List<WorkoutState>): LocalContext {
        val results = states.map { it.toSessionResult()!! }
        val brief = PlanOutlines.brief(full.outlines.single(), full.programs.find { it.id == full.outlines.single().programId }, results)
        return LocalContext(full.copy(history = TrainingResults(results), nextWeeks = listOf(brief)), states)
    }
    private fun WorkoutState.moved(days: Int) = copy(startedAtMillis = startedAtMillis!! + days * day, endedAtMillis = endedAtMillis!! + days * day)
    private fun WorkoutState.isWeek(vararg ids: String) = source!!.weekId in ids
    /** Another attempt at the week of this session, [days] later. */
    private fun WorkoutState.again(attempt: Int, days: Int) = moved(days).copy(sessionId = "$sessionId-$attempt", source = source!!.copy(attempt = attempt))
    private fun TrainingContext.weekIds() = programs.flatMap { PlanOutlines.programWeeks(it) }.map { it.second.id }
    private fun TrainingContext.trainedWeeks(all: LocalContext) =
        history.sessions.map { s -> all.sessions.first { it.sessionId == s.id }.source!!.weekId }.distinct()
    private fun summary(context: TrainingContext) = context.historySummary!!
    private fun roundTrip(context: TrainingContext) = LongHistory.pack(context).let { assertEquals(it, ExchangeCodec.decode(ExchangeCodec.encode(it))) }

    @Test fun `up to eight trained weeks nothing changes in what is sent`() {
        for (weeks in listOf(1, 8)) {
            val local = LongHistory.local(weeks, 60)
            assertSame(local.full, local.short())
            assertFalse(HistorySummaries.summarises(local.sessions, local.full.programs, local.full.nextWeeks))
            val sent = local.toPackage()
            assertEquals(2, sent.schemaVersion)
            // Exactly the text of a package from before summaries existed: no field of theirs is written.
            val text = ExchangeCodec.encode(sent)
            assertFalse(text.contains("historySummary"))
            assertEquals(ExchangeCodec.compact.encodeToString(LongHistory.pack(local.full).copy(importId = sent.importId, createdAt = sent.createdAt)), text)
        }
        val empty = LocalContext(TrainingContext(emptyList(), null, TrainingResults(emptyList()), emptyList(), emptyList()), listOf(WorkoutState()))
        assertSame(empty.full, empty.short())
    }

    @Test fun `the ninth week back is the first one summarised`() {
        val local = LongHistory.local(9, 60)
        val context = local.short()
        assertTrue(HistorySummaries.summarises(local.sessions, local.full.programs, local.full.nextWeeks))
        assertEquals((2..9).map { "c1-s$it" }, context.trainedWeeks(local))
        assertEquals((2..9).map { "c1-s$it" }, context.weekIds())
        // What stays is untouched, and what the next week is planned from does not change.
        assertEquals(local.full.history.sessions.drop(4), context.history.sessions)
        assertEquals(local.full.nextWeeks, context.nextWeeks)
        assertEquals(local.full.outlines, context.outlines)
        val s = summary(context)
        val past = local.sessions.take(4)
        assertEquals(8, s.completeWeeks); assertEquals(4, s.sessions)
        assertEquals(Instant.ofEpochMilli(past.first().startedAtMillis!!).toString(), s.from)
        assertEquals(Instant.ofEpochMilli(past.last().startedAtMillis!!).toString(), s.to)
        assertTrue(s.message, s.message.contains("no faltan datos") && s.message.contains("últimas 8 semanas"))
        val week = s.weeks.single()
        assertEquals(listOf("ciclo-1", "c1-s1", "Semana 1"), listOf(week.programId, week.weekId, week.name))
        assertEquals(listOf(1, 4, 4, 1), listOf(week.number, week.days, week.trainedDays, week.attempt))
        assertEquals(listOf(SummaryProgram("ciclo-1", "Ciclo 1", local.full.programs.single().blocks.map { SummaryBlock(it.id, it.name, it.weeks.size) })), s.programs)
        assertEquals(3, local.toPackage().schemaVersion)
        roundTrip(context)
    }

    @Test fun `a break of months never leaves the recent part empty`() {
        val base = LongHistory.local(10, 60)
        // Seven weeks, five months without training, and three weeks more.
        val local = base.recorded(base.sessions.map { if (it.isWeek("c1-s8", "c1-s9", "c1-s10")) it.moved(150) else it })
        val context = local.short()
        assertEquals((3..10).map { "c1-s$it" }, context.trainedWeeks(local))
        assertEquals(listOf("c1-s1", "c1-s2"), summary(context).weeks.map { it.weekId })
        // Only omitted sets is not training: such a week does not use up one of the eight.
        val skipped = local.recorded(local.sessions.map { s -> if (!s.isWeek("c1-s9")) s else
            s.copy(cardio = emptyList(), records = s.records.map { it.copy(status = SetStatus.SKIPPED) }) })
        assertEquals((2..10).map { "c1-s$it" }, skipped.short().trainedWeeks(skipped))
    }

    @Test fun `a repeated week is never cut in two`() {
        val base = LongHistory.local(10, 60)
        // Week 3 is the eighth from the end, week 2 the ninth; both were done twice before going on.
        val local = base.recorded(base.sessions.flatMap { s ->
            val moved = if (s.isWeek("c1-s1", "c1-s2")) s else if (s.isWeek("c1-s3")) s.moved(7) else s.moved(14)
            if (s.isWeek("c1-s2", "c1-s3")) listOf(moved, moved.again(2, 7)) else listOf(moved)
        }.sortedBy { it.startedAtMillis })
        val context = local.short()
        val third = context.history.sessions.filter { it.sessionPlanId!!.startsWith("c1-s3-") }
        assertEquals(listOf(4, 4), listOf(1, 2).map { n -> third.count { it.weekAttempt == n } })
        // One entry per attempt, with its own dates, and no attempt of a summarised week left among the complete sessions.
        assertEquals(listOf("c1-s1" to 1, "c1-s2" to 1, "c1-s2" to 2), summary(context).weeks.map { it.weekId to it.attempt })
        assertEquals(12, summary(context).sessions)
        assertTrue(summary(context).weeks.let { it[1].to < it[2].from })
        assertTrue(context.history.sessions.none { it.sessionPlanId!!.startsWith("c1-s2-") })
        assertEquals(listOf(1, 2, 3), summary(context).exercises.first().weeks.map { it.n })
        val text = ExchangeCodec.encode(LongHistory.pack(context))
        assertEquals("written only for a repeat", 1, Regex("\"attempt\":").findAll(text).count())
        roundTrip(context)
    }

    @Test fun `what the next week is planned from stays complete however old it is`() {
        val base = LongHistory.local(22, 60)
        // Back to the first cycle's plan after ten weeks of the second one; its last week had been repeated.
        val plan = base.full.previousOutlines.single()
        val first = base.full.programs.first()
        val states = (base.sessions + base.sessions.filter { it.isWeek("c1-s12") }.map { it.again(2, 3) }).sortedBy { it.startedAtMillis }
        val results = states.map { it.toSessionResult()!! }
        val brief = PlanOutlines.brief(plan, first, results)
        assertEquals(2, brief.referenceAttempts!!.size)
        val local = LocalContext(base.full.copy(outlines = listOf(plan), previousOutlines = base.full.outlines, history = TrainingResults(results), nextWeeks = listOf(brief)), states)
        val context = local.short()
        val ids = context.history.sessions.map { it.id }.toSet()
        assertTrue(ids.containsAll(brief.referenceSessionIds + brief.referenceAttempts!!.flatMap { it.sessionIds }))
        assertEquals(listOf("c1-s11", "c1-s12") + (3..10).map { "c2-s$it" }, context.weekIds())
        assertEquals(context.weekIds().toSet(), context.trainedWeeks(local).toSet())
        // A week generated again has its own reference: that one stays, and the week before it.
        val fourth = first.copy(blocks = first.blocks.map { b -> b.copy(weeks = b.weeks.filter { it.id.removePrefix("c1-s").toInt() <= 4 }) }.filter { it.weeks.isNotEmpty() })
        val again = PlanOutlines.regenerationBrief(plan, fourth, results, "c1-s4")
        assertEquals("c1-s3", again.referenceWeekId)
        val sent = local.toPackage(listOf(again)).context!!
        assertEquals(listOf(again), sent.nextWeeks)
        assertEquals(listOf("c1-s2", "c1-s3") + (3..10).map { "c2-s$it" }, sent.weekIds())
    }

    @Test fun `each unit and base has its own top load and nothing is converted`() {
        val base = LongHistory.local(12, 60)
        val id = "sentadilla-hack"
        // Week 2 was recorded in lb; in week 3 only the second set was.
        val local = base.recorded(base.sessions.map { s -> s.copy(records = s.records.map { r ->
            if (s.plan[r.index].exerciseId != id) r
            else if (s.isWeek("c1-s2")) r.copy(recordedUnit = WeightUnit.LB, values = r.values.copy(weightTenths = 1400))
            else if (s.isWeek("c1-s3") && r.number == 2) r.copy(recordedUnit = WeightUnit.LB, values = SetValues(1350, 7, 4)) else r }) })
        val weeks = summary(local.short()).exercises.single { it.exerciseId == id }.weeks
        fun loads(n: Int) = weeks.single { it.n == n }.top.map { Triple(it.value, it.unit, it.basis) }
        assertEquals(listOf(Triple(62.5, LoadUnit.KG, LoadBasis.TOTAL)), loads(1))
        assertEquals(listOf(Triple(140.0, LoadUnit.LB, LoadBasis.TOTAL)), loads(2))
        assertEquals(setOf(Triple(135.0, LoadUnit.LB, LoadBasis.TOTAL), Triple(62.5, LoadUnit.KG, LoadBasis.TOTAL)), loads(3).toSet())
        assertEquals(SummaryLoad(135.0, LoadUnit.LB, LoadBasis.TOTAL, listOf(7), 4), weeks[2].top.single { it.unit == LoadUnit.LB })
        roundTrip(local.short())
    }

    @Test fun `the top load has the reps of its own sets, their lowest RIR and what was written`() {
        val set = PlannedSet("Dominadas", 1, 4, 0, 8, 2, "p", "dominadas", WeightUnit.BODYWEIGHT, "BODYWEIGHT")
        val plan = listOf(set.copy(setType = SetType.APPROACH), set, set, set, set.copy(extra = true),
            set.copy(exercise = "Prensa", exerciseId = "prensa", unit = WeightUnit.MACHINE_SETTING, basis = "MACHINE_SETTING"),
            set.copy(exercise = "Curl", exerciseId = "curl", unit = WeightUnit.KG, basis = null), set.copy(exercise = "Press", exerciseId = "press"),
            set.copy(exercise = "Remo", exerciseId = "remo", setType = SetType.WARMUP))
        val base = LongHistory.local(9, 60)
        fun record(i: Int, tenths: Int, reps: Int, rir: Int?, status: SetStatus = SetStatus.COMPLETED, notes: String? = null) =
            SetRecord(i, plan[i].exercise, 1, SetValues(tenths, reps, rir), base.sessions[0].startedAtMillis!! + i, status = status, notes = notes)
        val first = base.sessions[0].copy(plan = plan, records = listOf(record(0, 500, 3, null, notes = "Hombro cargado."), record(1, 50, 8, 2), record(2, 100, 6, 1),
            record(3, 100, 5, null, notes = "Dolor 3/10 en el codo."), record(4, 0, 12, 0), record(5, 70, 10, 3), record(6, 125, 9, null),
            record(7, 0, 8, 2, SetStatus.SKIPPED, "Omitida por dolor."), record(8, 0, 10, null)))
        val local = base.recorded(listOf(first) + base.sessions.drop(4))
        val s = summary(local.short())
        val when1 = Instant.ofEpochMilli(first.startedAtMillis!!).toString()
        fun of(id: String) = s.exercises.single { it.exerciseId == id }.weeks.single()
        // The approach set is heavier: its load never counts, its note does. The extra set is work done.
        assertEquals(SummaryExerciseWeek(1, when1, 4, 0, listOf(SummaryLoad(10.0, LoadUnit.BODYWEIGHT, LoadBasis.BODYWEIGHT, listOf(6, 5), 1)),
            listOf("Hombro cargado.", "Dolor 3/10 en el codo.")), of("dominadas"))
        assertEquals(listOf(SummaryLoad(7.0, LoadUnit.MACHINE_SETTING, LoadBasis.MACHINE_SETTING, listOf(10), 3)), of("prensa").top)
        assertEquals("the base was never stated", listOf(SummaryLoad(12.5, LoadUnit.KG, null, listOf(9), null)), of("curl").top)
        assertEquals(SummaryExerciseWeek(1, when1, 0, 1, emptyList(), listOf("Omitida por dolor.")), of("press"))
        assertTrue("a warm-up alone is not work", s.exercises.none { it.exerciseId == "remo" })
        assertEquals("one of its four days", listOf(4, 1), s.weeks.single().let { listOf(it.days, it.trainedDays) })
        roundTrip(local.short())
    }

    @Test fun `an exercise not done lately keeps its name and its last known load`() {
        val base = LongHistory.local(20, 60)
        val old = "remo-gironda"
        val local = base.recorded(base.sessions.map { s -> if (!s.isWeek("c1-s1", "c1-s2")) s else s.copy(plan = s.plan.mapIndexed { i, p ->
            if (i in 1..3) p.copy(exercise = "Remo Gironda", exerciseId = old) else p },
            records = s.records.map { if (s.isWeek("c1-s2") && it.index in 1..3) it.copy(values = SetValues(700, 9, 1)) else it }) })
        val context = local.short()
        assertTrue(context.history.sessions.none { s -> s.sets.any { it.exerciseId == old } })
        val exercise = summary(context).exercises.single { it.exerciseId == old }
        assertEquals("Remo Gironda", exercise.name)
        assertEquals(listOf(62.5, 70.0), exercise.weeks.map { it.top.single().value })
        assertEquals("the latest one is the last", "c1-s2", summary(context).weeks[exercise.weeks.last().n - 1].weekId)
    }

    @Test fun `the summary adds up to the sessions it replaces`() {
        val local = LongHistory.local(30, 100)
        val context = local.short()
        val s = summary(context)
        val kept = context.history.sessions.map { it.id }.toSet()
        val past = local.full.history.sessions.filter { it.id !in kept }
        assertEquals(local.full.history.sessions.size, kept.size + s.sessions); assertEquals(past.size, s.sessions)
        // Work sets as the exported results have them: every set except the ones prescribed as approach sets.
        val approach = local.full.programs.flatMap { p -> p.blocks.flatMap { b -> b.weeks.flatMap { w -> w.days.flatMap { d -> d.exercises.flatMap { it.sets } } } } }
            .filter { it.kind != SetKind.WORK }.map { it.id }.toSet()
        val work = past.flatMap { it.sets }.filter { it.prescriptionId !in approach }
        assertEquals(work.groupingBy { it.exerciseId }.eachCount(), s.exercises.associate { e -> e.exerciseId to e.weeks.sumOf { it.sets } })
        assertEquals(work.groupBy { it.exerciseId }.mapValues { (_, sets) -> sets.sumOf { it.reps!! } },
            s.exercises.associate { e -> e.exerciseId to e.weeks.sumOf { w -> w.top.sumOf { it.reps.sum() } } })
        assertEquals(past.flatMap { it.cardio }.sumOf { it.durationSeconds!! }, s.weeks.sumOf { w -> w.cardio.sumOf { it.durationSeconds!! } })
        assertEquals(past.flatMap { it.cardio }.sumOf { it.distance!! }, s.weeks.sumOf { w -> w.cardio.sumOf { c -> c.distances.single().value } }, 0.001)
        assertEquals(past.mapNotNull { it.startedAt }.min() to past.mapNotNull { it.startedAt }.max(), s.from to s.to)
        // Every week of every program is in one place and only one.
        assertEquals(local.full.weekIds().toSet(), context.weekIds().toSet() + s.weeks.map { it.weekId })
        assertEquals(local.full.weekIds().size, context.weekIds().size + s.weeks.size)
        // And the stored data was only read.
        assertEquals(LongHistory.local(30, 100).full, local.full)
    }

    @Test fun `old programs, plans, measurements and comments are shortened with the weeks they belong to`() {
        val local = LongHistory.local(30, 60)
        val context = local.short(); val s = summary(context)
        assertEquals(listOf("ciclo-2", "ciclo-3"), context.programs.map { it.id })
        assertEquals("the active program keeps all it has", local.full.programs.last(), context.programs.last())
        assertEquals(listOf("ciclo-1" to 12, "ciclo-2" to 12), s.programs.map { p -> p.id to p.blocks.sumOf { it.weeks } })
        assertEquals(listOf("plan-ciclo-2"), context.previousOutlines.map { it.id })
        assertEquals(listOf("plan-ciclo-1"), s.previousPlans.map { it.id })
        assertEquals(local.full.comments.size, context.comments.size + s.comments.size)
        assertEquals(s.comments.map { it.text }, local.full.comments.take(s.comments.size).map { it.text })
        val since = context.history.sessions.first().startedAt!!
        assertTrue(context.measurements.isNotEmpty() && context.measurements.all { it.measuredAt >= since })
        assertEquals(local.full.measurements.size, context.measurements.size + s.measurements.sumOf { it.count })
        val january = s.measurements.filter { it.month == "2026-01" }
        assertEquals(listOf("BODY_MASS KG BIA", "BODY_FAT PERCENT BIA", "MUSCLE_MASS PERCENT BIA", "VISCERAL_FAT RATING BIA"), january.map { "${it.metric} ${it.unit} ${it.method}" })
        assertEquals(listOf(4, 24.5, 24.5, 24.5), january.first().let { listOf(it.count, it.mean, it.min, it.max) })
        // A plan never started is not an old one.
        val unused = local.full.previousOutlines.first().copy(id = "nuevo", programId = "nuevo")
        assertTrue(unused in HistorySummaries.shorten(local.full.copy(previousOutlines = local.full.previousOutlines + unused), local.sessions).previousOutlines)
    }

    @Test fun `measurements of different methods are not averaged together`() {
        val base = LongHistory.local(9, 60)
        fun weight(id: String, value: Double, method: String, notes: String? = null) = BodyMeasurement(id, "2026-01-06T07:00:00Z", "BODY_MASS", value, "KG", method, notes = notes)
        val context = HistorySummaries.shorten(base.full.copy(measurements = listOf(weight("a", 80.0, "BIA"), weight("b", 81.25, "BIA", "Tras viaje."), weight("c", 79.0, "SCALE"))), base.sessions)
        assertTrue(context.measurements.isEmpty())
        assertEquals(listOf(SummaryMeasurement("2026-01", "BODY_MASS", "KG", "BIA", null, 2, 80.63, 80.0, 81.25, listOf("Tras viaje.")),
            SummaryMeasurement("2026-01", "BODY_MASS", "KG", "SCALE", null, 1, 79.0, 79.0, 79.0)), summary(context).measurements)
        // They are still body measurements: without permission neither form leaves the app.
        assertTrue(context.hasMeasurements)
        val pkg = LongHistory.pack(context)
        val redacted = ExchangePrivacy.forExport(pkg, false)
        assertFalse(redacted.context!!.hasMeasurements)
        assertFalse(ExchangeCodec.encode(redacted).contains("BODY_MASS"))
        assertNotEquals(pkg.importId, redacted.importId)
        assertEquals(redacted, ExchangePrivacy.forExport(pkg, false))
        assertEquals(redacted.context!!.copy(historySummary = null), context.copy(historySummary = null))
        assertEquals(pkg, ExchangePrivacy.forExport(pkg, true))
    }

    @Test fun `fewer complete weeks go only when more do not fit`() {
        val base = LongHistory.local(12, 100)
        // Text that is always sent leaves less room for the weeks.
        fun with(texts: Int) = LocalContext(base.full.copy(goals = List(texts) { "x".repeat(10_000) }), base.sessions)
        for ((texts, weeks) in listOf(0 to 8, 64 to 7, 69 to 6)) {
            val sent = with(texts).toPackage()
            assertEquals(weeks, sent.context!!.historySummary!!.completeWeeks)
            assertEquals(weeks * 4, sent.context!!.history.sessions.size)
            assertTrue(sent.context!!.historySummary!!.message.contains("últimas $weeks semanas"))
            if (weeks < 8) assertFalse("$texts", ExchangeCodec.fits(LongHistory.pack(with(texts).short(weeks + 1))))
        }
        val error = assertThrows(ProgramValidationException::class.java) { with(75).toPackage() }
        assertTrue(error.message, error.message!!.contains("incluso con las semanas antiguas resumidas"))
    }

    @Test fun `two years of 100 sets a week fit with eight complete weeks`() {
        val sent = LongHistory.local(104, 100).toPackage()
        assertEquals(8, sent.context!!.historySummary!!.completeWeeks)
        assertEquals(96, sent.context!!.historySummary!!.weeks.size)
        assertEquals(sent, ExchangeCodec.decode(ExchangeCodec.encode(sent)))
    }

    @Test fun `a summary needs its own version and has to be coherent`() {
        val pkg = LongHistory.pack(LongHistory.local(10, 60).short())
        fun refused(message: String, data: ExchangePackage) {
            val error = assertThrows(ProgramValidationException::class.java) { ExchangeCodec.encode(data) }
            assertTrue(error.message, error.message!!.contains(message))
        }
        refused("La versión 3 es solo", pkg.copy(schemaVersion = 2))
        refused("La versión 3 es solo", pkg.copy(context = pkg.context!!.copy(historySummary = null)))
        fun with(change: (HistorySummary) -> HistorySummary) = pkg.copy(context = pkg.context!!.copy(historySummary = change(pkg.context!!.historySummary!!)))
        refused("incoherente", with { it.copy(completeWeeks = 0) })
        refused("incoherente", with { it.copy(from = it.to, to = it.from) })
        refused("incoherente", with { it.copy(weeks = it.weeks.drop(1)) })
        refused("incoherente", with { s -> s.copy(exercises = s.exercises.map { e -> e.copy(weeks = e.weeks.map { it.copy(n = it.n + 5) }) }) })
        refused("incoherente", with { s -> s.copy(exercises = s.exercises.map { e -> e.copy(weeks = e.weeks.map { w -> w.copy(top = w.top.map { it.copy(basis = LoadBasis.BODYWEIGHT) }) }) }) })
        refused("Texto vacío", with { it.copy(message = "") })
        // Strict as the rest: an unknown field inside it is not dropped in silence.
        val text = ExchangeCodec.encode(pkg)
        assertThrows(ProgramValidationException::class.java) { ExchangeCodec.decode(text.replaceFirst("\"completeWeeks\":", "\"extra\":1,\"completeWeeks\":")) }
    }

    @Test fun `the server's example is what the app exports`() {
        val file = File("../mcp/examples/training-context-summarised.json")
        val expected = LongHistory.pack(LongHistory.local(4, 8).let { l -> HistorySummaries.shorten(l.full.copy(measurements = l.full.measurements.take(4)), l.sessions, 1) })
        assertEquals(expected, ExchangeCodec.decode(file.readText()))
    }

    @Test fun `both prompts explain the summary by the names it is exported with`() {
        val text = ExchangeCodec.encode(LongHistory.pack(LongHistory.local(30, 60).short()))
        for (name in listOf("week-proposal", "next-cycle")) {
            val prompt = File("src/main/assets/prompts/$name.txt").readText()
            for (field in listOf("historySummary", "completeWeeks", "exercises", "weeks", "sets", "top", "measurements", "programs", "comments")) {
                assertTrue("$name: $field", prompt.contains(field)); assertTrue(field, text.contains("\"$field\":"))
            }
            assertTrue(name, prompt.contains("sí tiene historial"))
        }
        assertTrue(com.example.workoutpoc.agent.WeekPrompts.MEASUREMENTS.contains("historySummary.measurements"))
    }
}
