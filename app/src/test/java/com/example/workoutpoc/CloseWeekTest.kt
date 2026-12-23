package com.example.workoutpoc

import androidx.datastore.core.DataStore
import com.example.workoutpoc.data.*
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.exchange.ExchangeCodec
import com.example.workoutpoc.exchange.toSessionResult
import com.example.workoutpoc.home.HomePlanner
import com.example.workoutpoc.home.HomeSummary
import com.example.workoutpoc.planning.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Closing a week declares its waiting days not performed; Hoy and the agent then agree on the week that follows. */
class CloseWeekTest {
    private var time = ClockSnapshot(1_000, 1_799_020_800_000L, 5)
    private var ids = 0
    // Week one has days A and B; weeks two and three have one day each.
    private val program = ProgramCodec.decode(File("src/main/assets/examples/variable-program-v1.json").readText())
    private val weeks = program.blocks.flatMap { it.weeks }
    private val outline = ExchangeCodec.decode(File("src/main/assets/examples/plan-outline-v1.json").readText()).outline!!
        .copy(programId = program.id)
    private val threeWeeks = outline.copy(weeks = outline.weeks.take(3), blocks = outline.blocks.take(1))

    private class MemoryStorage(var saved: WorkoutState = WorkoutState()) : WorkoutStorage {
        override suspend fun read() = saved
        override suspend fun write(state: WorkoutState) { saved = state }
    }
    private class MemoryStore : DataStore<WeekAnnotations> {
        val state = MutableStateFlow(WeekAnnotations())
        var writes = 0
        override val data: Flow<WeekAnnotations> = state
        override suspend fun updateData(transform: suspend (WeekAnnotations) -> WeekAnnotations): WeekAnnotations {
            writes++
            return transform(state.value).also { WeekAnnotationsSerializer.validate(it); state.value = it }
        }
    }
    private suspend fun repo() = WorkoutRepository(MemoryStorage(), { time }, { "s-${++ids}" }).apply { restore() }
    private suspend fun WorkoutRepository.go(e: WorkoutEvent) = dispatch(state.value.command(e))
    private suspend fun WorkoutRepository.train(week: String, day: String, finish: Boolean = true) {
        val d = program.findDay(week, day)!!
        time = time.copy(elapsedMillis = time.elapsedMillis + 60_000, wallMillis = time.wallMillis + 60_000)
        load(d.day.toPlannedSets(), d.source); go(WorkoutEvent.StartWorkout); completeSet()
        if (finish) go(WorkoutEvent.FinishWorkout)
    }
    private fun WorkoutRepository.sessions() = archived.value.sessions + state.value
    private fun mark(vararg days: Pair<String, String>) =
        WeekAnnotations(notPerformed = days.map { (week, day) -> DayRef(program.id, week, day) })
    private fun HomeSummary.waitingDays() = week!!.waiting.map { DayRef(program!!.id, week!!.week.id, it.day.id) }
    private fun brief(o: PlanOutline, p: TrainingProgram, sessions: List<WorkoutState>, marks: WeekAnnotations) =
        PlanOutlines.brief(o, p, sessions.mapNotNull { it.toSessionResult() }, weekProgress(p, sessions, marks))

    @Test fun `closing a partly trained week keeps its records, moves Hoy on and can be undone`() = runTest {
        val r = repo(); r.train("week-one", "day-one-a")
        val annotations = WeekAnnotationRepository(MemoryStore())
        fun summary() = HomePlanner.summary(listOf(program), listOf(threeWeeks), r.sessions(), annotations.annotations.value)
        val open = summary()
        assertEquals("week-one", open.week!!.week.id)
        assertEquals("week-two", open.week!!.following!!.id)
        val waiting = open.waitingDays()
        assertEquals(listOf("day-one-b"), waiting.map { it.dayId })
        val before = r.sessions()

        annotations.setNotPerformed(waiting, true)
        assertEquals("week-two", summary().week!!.week.id)
        assertEquals(before, r.sessions())
        val closed = adherence(listOf(program), r.sessions(), annotations.annotations.value).first()
        assertTrue(closed.settled)
        // One set of two: the partly trained day stays partial, never "no realizado".
        assertEquals(listOf(DayStatus.PARTIAL, DayStatus.NOT_PERFORMED), closed.days.map { it.status })

        annotations.setNotPerformed(waiting, false)
        assertEquals(open, summary())
    }

    @Test fun `several days are marked in one write, without duplicates, and only those are unmarked`() = runTest {
        val store = MemoryStore(); val repo = WeekAnnotationRepository(store)
        val a = DayRef(program.id, "week-one", "day-one-a"); val b = DayRef(program.id, "week-one", "day-one-b")
        val other = DayRef(program.id, "week-two", "day-two-c")
        repo.setNotPerformed(other, true)
        repo.setNotPerformed(listOf(a, b), true)
        assertEquals(2, store.writes)
        repo.setNotPerformed(listOf(a, b), true)
        assertEquals(listOf(other, a, b), repo.annotations.value.notPerformed)
        repo.setNotPerformed(listOf(a, b), false)
        assertEquals(listOf(other), repo.annotations.value.notPerformed)
    }

    @Test fun `a week closed without any record is followed by the next one, in Hoy and for the agent`() = runTest {
        val r = repo()
        val one = program.copy(blocks = program.blocks.map { it.copy(weeks = it.weeks.filter { w -> w.id == "week-one" }) }.filter { it.weeks.isNotEmpty() })
        val marks = mark("week-one" to "day-one-a", "week-one" to "day-one-b")
        val s = HomePlanner.summary(listOf(one), listOf(outline), r.sessions(), marks)
        assertNull(s.week)
        assertEquals(2, s.weekToPlan)
        val b = brief(outline, one, r.sessions(), marks)
        assertEquals(BriefStatus.READY, b.status)
        assertEquals(2, b.weekNumber)
        assertEquals(outline.weeks[1], b.target)
        // It was closed, not trained: it is never offered as a reference.
        assertNull(b.referenceWeekNumber)
        assertTrue(b.referenceSessionIds.isEmpty())
        assertTrue(b.message, b.message.contains("La semana 1 quedó sin registros.") && b.message.contains("Se planifica la semana 2."))
        // Reopened, the agent waits for it again.
        assertEquals(BriefStatus.ALREADY_PLANNED, brief(outline, one, r.sessions(), WeekAnnotations()).status)
    }

    @Test fun `the reference stays on the last trained week when a later one was closed empty`() = runTest {
        val r = repo(); r.train("week-one", "day-one-a")
        val marks = mark("week-one" to "day-one-b", "week-two" to "day-two-c", "week-three" to "day-three-a")
        val b = brief(outline, program, r.sessions(), marks)
        assertEquals(BriefStatus.READY, b.status)
        assertEquals(4, b.weekNumber)
        assertEquals(1, b.referenceWeekNumber)
        assertEquals(listOf("Día B"), b.referenceDaysWithoutData)
        assertTrue(b.message, b.message.contains("Las semanas 2 y 3 quedaron sin registros."))
    }

    @Test fun `closing the last week ends the cycle even when nobody trained it`() = runTest {
        val r = repo(); r.train("week-one", "day-one-a"); r.train("week-one", "day-one-b"); r.train("week-two", "day-two-c")
        val last = HomePlanner.summary(listOf(program), listOf(threeWeeks), r.sessions(), WeekAnnotations()).week!!
        assertTrue(last.endsCycle)
        assertNull(last.following)
        val marks = mark("week-three" to "day-three-a")
        val done = HomePlanner.summary(listOf(program), listOf(threeWeeks), r.sessions(), marks)
        assertTrue(done.cycleComplete)
        assertNull(done.weekToPlan)
        val b = brief(threeWeeks, program, r.sessions(), marks)
        assertEquals(BriefStatus.CYCLE_COMPLETE, b.status)
        assertTrue(b.message, b.message.contains("quedó sin registros"))
    }

    @Test fun `a running session keeps its week open`() = runTest {
        val r = repo(); r.train("week-one", "day-one-a", finish = false)
        val marks = mark("week-one" to "day-one-b")
        assertEquals("week-one", HomePlanner.summary(listOf(program), listOf(threeWeeks), r.sessions(), marks).week!!.week.id)
        assertTrue(weekProgress(program, r.sessions(), marks).settled.isEmpty())
        r.go(WorkoutEvent.FinishWorkout)
        assertEquals("week-two", HomePlanner.summary(listOf(program), listOf(threeWeeks), r.sessions(), marks).week!!.week.id)
    }

    /** Every mix of trained, closed and untouched days: when Hoy says "generate", the agent never refuses. */
    @Test fun `Hoy never sends the user to an agent that refuses`() = runTest {
        val days = weeks.flatMap { w -> w.days.map { w.id to it.id } }
        val states = 3
        var asked = 0; var cycles = 0
        for (mix in 0 until generateSequence(1) { it * states }.elementAt(days.size)) {
            val digits = days.indices.map { i -> generateSequence(mix) { it / states }.elementAt(i) % states }
            val r = repo()
            days.forEachIndexed { i, (week, day) -> if (digits[i] == 1) r.train(week, day) }
            val marks = mark(*days.filterIndexed { i, _ -> digits[i] == 2 }.toTypedArray())
            for (o in listOf(outline, threeWeeks)) {
                val s = HomePlanner.summary(listOf(program), listOf(o), r.sessions(), marks)
                val b = brief(o, program, r.sessions(), marks)
                s.weekToPlan?.let { asked++; assertEquals("$digits", BriefStatus.READY to it, b.status to b.weekNumber) }
                if (s.cycleComplete) { cycles++; assertEquals("$digits", BriefStatus.CYCLE_COMPLETE, b.status) }
                // A week that still waits can always be closed: there is something to declare.
                s.week?.let { assertTrue("$digits", it.waiting.isNotEmpty()) }
            }
        }
        assertTrue(asked > 0 && cycles > 0)
    }
}
