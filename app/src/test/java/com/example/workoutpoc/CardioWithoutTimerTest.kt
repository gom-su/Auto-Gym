package com.example.workoutpoc

import com.example.workoutpoc.backup.BackupApp
import com.example.workoutpoc.backup.BackupCodec
import com.example.workoutpoc.backup.BackupData
import com.example.workoutpoc.data.*
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.history.HistoryCsv
import com.example.workoutpoc.history.PastSessionEditorState
import com.example.workoutpoc.history.summarize
import com.example.workoutpoc.home.HomePlanner
import com.example.workoutpoc.planning.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.TimeZone

/** Cardio done without the timer counts like timed cardio, and nothing in it looks measured. */
class CardioWithoutTimerTest {
    private fun sets(id: String) = listOf(ExercisePrescription("ex-$id", "press", "Press ficticio",
        List(2) { SetPrescription("$id-set-$it", 10, 2, PrescribedLoad(20.0, LoadUnit.KG, LoadBasis.TOTAL), 60) }))
    private val dayA = SessionPlan("day-a", "Día A", sets("a"), CardioPrescription("Caminadora", 900))
    private val dayB = SessionPlan("day-b", "Día B", sets("b"))
    private val dayD = SessionPlan("day-d", "Día D", emptyList(), CardioPrescription("Bicicleta", 2700))
    private val program = TrainingProgram("program", "Programa", listOf(TrainingBlock("block", "Bloque",
        listOf(WeekPlan("week-1", "Semana 1", 1, listOf(dayA, dayB, dayD)),
            WeekPlan("week-2", "Semana 2", 1, listOf(SessionPlan("day-a2", "Día A", sets("a2"))))))))

    private class MemoryStorage(var saved: WorkoutState = WorkoutState()) : WorkoutStorage {
        override suspend fun read() = saved
        override suspend fun write(state: WorkoutState) { WorkoutValidation.validate(state); saved = state }
    }
    private var ids = 0
    private var finished = 0
    private var now = 0L
    private fun clock() = ClockSnapshot(now, START + now, 1)
    private val repo = WorkoutRepository(MemoryStorage(), ::clock, { "s-${++ids}" }, MemorySessionHistory(), { finished++ })

    private suspend fun go(e: WorkoutEvent) = repo.dispatch(repo.state.value.command(e))
    private fun at(seconds: Long) { now = seconds * 1000 }
    private fun day(d: SessionPlan) = program.findDay("week-1", d.id)!!
    private suspend fun load(d: SessionPlan) { assertEquals(LoadResult.LOADED, repo.loadDay(day(d))); go(WorkoutEvent.StartWorkout) }
    /** Both sets of a day; its cardio step, when it has one, is then running. */
    private suspend fun trainSets(d: SessionPlan) {
        load(d)
        now += 30_000; repo.completeSet(); now += 60_000; go(WorkoutEvent.SkipRest)
        now += 30_000; repo.completeSet()
        if (repo.state.value.phase == Phase.Resting) go(WorkoutEvent.SkipRest)
    }
    private suspend fun record(d: SessionPlan, seconds: Int = d.cardio!!.durationSeconds, atMillis: Long = START + now) =
        repo.recordCardio(day(d).source, day(d).day.toPlannedCardio()!!, d.exercises.isEmpty(), seconds, atMillis)
    private fun sessions() = (repo.archived.value.sessions + repo.state.value).distinctBy { it.sessionId }
    private fun status(d: SessionPlan) = adherence(listOf(program), sessions(), WeekAnnotations()).first().days.single { it.day.id == d.id }

    @Test fun `a cardio-only day is completed by a real session with no made-up times`() = runTest {
        repo.restore(); at(3 * 86_400)
        assertTrue(status(dayD).cardioRecordable)
        val yesterday = START + now - 86_400_000
        val receipt = record(dayD, atMillis = yesterday)!!
        assertNull(receipt.previous)
        val s = repo.archived.value.sessions.single()
        assertEquals(receipt.saved, s)
        assertEquals(Phase.Completed to yesterday, s.phase to s.startedAtMillis)
        assertNull(s.endedAtMillis); assertNull(s.timing); assertFalse(s.endedEarly)
        val entry = s.cardio.single()
        assertTrue(entry.withoutTimer); assertFalse(entry.partial); assertNull(entry.editedAtMillis)
        assertEquals(2700 to "Bicicleta", entry.durationSeconds to entry.modality)
        assertTrue(s.plannedCardioComplete)
        assertEquals(1, finished)

        val d = status(dayD)
        assertEquals(DayStatus.COMPLETED, d.status); assertEquals(45, d.cardioMinutes); assertFalse(d.cardioRecordable)
        val summary = summarize(s, START + now)
        assertEquals(DayStatus.COMPLETED, summary.status)
        assertNull(summary.activeMillis)
        val week = adherence(listOf(program), sessions(), WeekAnnotations()).first()
        assertEquals(0, week.measuredSessions); assertNull(week.averageSessionMillis)
        val goal = goalProgress(sessions(), Goals(3, 60), START + now, TimeZone.getTimeZone("UTC"))
        assertEquals(1 to 45, goal.sessions to goal.cardioMinutes)
        assertNull("the day is already done", record(dayD))
        assertEquals(1, repo.archived.value.sessions.size)
    }

    @Test fun `it reaches CSV, exchange and backup like any session`() = runTest {
        repo.restore(); at(100); record(dayD)
        val s = repo.archived.value.sessions.single()
        val row = HistoryCsv.encode(listOf(s), repo.state.value, START + now).trim().lines().last()
        assertTrue(row, row.contains(",COMPLETED,cardio,") && row.endsWith(",Bicicleta,2700,,,1,"))

        val result = s.toSessionResult()!!
        assertEquals(PerformanceStatus.COMPLETED, result.status)
        assertNull(result.endedAt)
        assertEquals(PerformanceStatus.COMPLETED to 2700, result.cardio.single().status to result.cardio.single().durationSeconds)
        assertTrue(result.cardio.single().notes!!.contains("sin cronómetro"))
        val exported = ExchangePackage(1, ExchangeType.TrainingResults, "results", "2027-01-04T12:00:00Z", results = TrainingResults(listOf(result)))
        assertEquals(exported, ExchangeCodec.decode(ExchangeCodec.encode(exported)))
        assertTrue(PlanOutlines.hasRealData(result))

        val data = BackupData(workout = repo.state.value, history = repo.archived.value)
        assertEquals(data, BackupCodec.decode(BackupCodec.encode(data, Instant.EPOCH, BackupApp("1.0.1", 2))).data)
    }

    @Test fun `less than 95 percent is a partial, and a longer entry later completes the same session`() = runTest {
        repo.restore(); at(100); record(dayD, seconds = 1200)
        assertEquals(DayStatus.PARTIAL, status(dayD).status)
        assertTrue(repo.archived.value.sessions.single().cardio.single().partial)
        assertTrue(status(dayD).cardioRecordable)
        assertEquals(START + now, status(dayD).cardioSessionStart)
        at(200); record(dayD, seconds = 2565)
        val s = repo.archived.value.sessions.single()
        assertEquals(DayStatus.COMPLETED, status(dayD).status)
        assertFalse(s.cardio.single().partial)
        assertEquals(START + now, s.cardio.single().editedAtMillis)
    }

    @Test fun `pending cardio joins the archived session of its day and leaves its sets and times alone`() = runTest {
        repo.restore(); trainSets(dayA)
        assertEquals(Phase.ActiveCardio, repo.state.value.phase)
        // The way out today: closing the session at its cardio step.
        now += 2_000; go(WorkoutEvent.FinishWorkout)
        go(WorkoutEvent.ResetDemo)
        val before = repo.archived.value.sessions.single()
        assertTrue(before.endedEarly)
        assertEquals(DayStatus.PARTIAL, status(dayA).status)
        now += 3_600_000
        val receipt = record(dayA)!!
        assertEquals(before, receipt.previous)
        val after = repo.archived.value.sessions.single()
        assertEquals(before.records, after.records); assertEquals(before.timing, after.timing)
        assertEquals(before.startedAtMillis to before.endedAtMillis, after.startedAtMillis to after.endedAtMillis)
        assertFalse(after.endedEarly)
        assertEquals(900, after.cardio.single { it.plannedCardioId != null }.durationSeconds)
        val d = status(dayA)
        assertEquals(DayStatus.COMPLETED, d.status); assertEquals(1, d.sessions)
        assertEquals(PerformanceStatus.COMPLETED, after.toSessionResult()!!.status)

        assertTrue(repo.undoCardio(receipt))
        assertEquals(before, repo.archived.value.sessions.single())
    }

    @Test fun `the session still open for review takes the cardio, in memory and once archived`() = runTest {
        repo.restore(); trainSets(dayA); now += 2_000; go(WorkoutEvent.FinishWorkout)
        assertTrue(repo.archived.value.sessions.isEmpty())
        record(dayA)
        assertTrue(repo.archived.value.sessions.isEmpty())
        val live = repo.state.value
        assertEquals(Phase.Completed, live.phase); assertTrue(live.plannedCardioComplete)
        assertEquals(DayStatus.COMPLETED, status(dayA).status)
        go(WorkoutEvent.ResetDemo)
        assertEquals(live, repo.archived.value.sessions.single())
    }

    @Test fun `sets left out keep the day partial even with its cardio done`() = runTest {
        repo.restore(); load(dayA); now += 30_000; repo.completeSet(); go(WorkoutEvent.FinishWorkout)
        record(dayA)
        assertTrue(repo.state.value.endedEarly)
        val d = status(dayA)
        assertEquals(DayStatus.PARTIAL, d.status); assertFalse(d.cardioPending); assertFalse(d.strengthDone)
    }

    @Test fun `nothing is written for a day with no session, without cardio or being trained`() = runTest {
        repo.restore()
        assertNull("strength day with no session", record(dayA))
        assertFalse(status(dayA).cardioRecordable); assertFalse(status(dayB).cardioRecordable)
        load(dayD)
        assertNull(record(dayD)); assertFalse(status(dayD).cardioRecordable)
        assertEquals(Phase.ActiveCardio, repo.state.value.phase)
        assertTrue(repo.archived.value.sessions.isEmpty())
        try { cardioSession(day(dayD).source, dayD.toPlannedCardio()!!, 0, START, "x"); fail() } catch (_: WorkoutEditException) { }
    }

    @Test fun `a day loaded but not started gives way to its recorded cardio`() = runTest {
        repo.restore(); repo.loadDay(day(dayD))
        assertNotNull(repo.state.value.source)
        record(dayD)
        assertNull(repo.state.value.source)
        assertEquals(DayStatus.COMPLETED, status(dayD).status)
        // Another day waiting to start is not touched.
        repo.loadDay(day(dayB)); val prepared = repo.state.value
        repo.undoCardio(CardioReceipt(repo.archived.value.sessions.single(), null))
        record(dayD)
        assertEquals(prepared, repo.state.value)
    }

    @Test fun `undo removes the new session, and refuses once it changed`() = runTest {
        repo.restore(); at(100)
        val first = record(dayD)!!
        assertTrue(repo.undoCardio(first))
        assertTrue(repo.archived.value.sessions.isEmpty())
        assertEquals(DayStatus.NO_RECORD, status(dayD).status)
        assertFalse("already undone", repo.undoCardio(first))

        val second = record(dayD)!!
        val entry = second.saved.cardio.single()
        assertTrue(repo.editArchivedSession(second.saved.sessionId, PastSessionEdit(cardio = listOf(entry.copy(durationSeconds = 2600)))))
        assertFalse(repo.undoCardio(second))
        assertEquals(2600, repo.archived.value.sessions.single().cardio.single().durationSeconds)
    }

    @Test fun `correcting it later never adds a span to the timeline`() = runTest {
        repo.restore(); trainSets(dayA); now += 2_000; go(WorkoutEvent.FinishWorkout); go(WorkoutEvent.ResetDemo)
        record(dayA)
        val s = repo.archived.value.sessions.single()
        val entry = s.cardio.single { it.plannedCardioId != null }
        repo.editArchivedSession(s.sessionId, PastSessionEdit(cardio = listOf(entry.copy(durationSeconds = 1200))))
        val edited = repo.archived.value.sessions.single()
        assertEquals(1200, edited.cardio.single { it.plannedCardioId != null }.durationSeconds)
        assertEquals(s.timing, edited.timing); assertEquals(s.endedAtMillis, edited.endedAtMillis)
    }

    @Test fun `the editor's preview adds the time that saving will add, so none for cardio without the timer`() = runTest {
        repo.restore(); trainSets(dayA); now += 2_000; go(WorkoutEvent.FinishWorkout); go(WorkoutEvent.ResetDemo)
        record(dayA)
        fun preview(s: WorkoutState) = PastSessionEditorState(summarize(s, now), ZoneOffset.UTC, null).apply {
            cardio[0] = cardio[0].copy(duration = "20:00")
        }.totalsDelta().activity
        val s = repo.archived.value.sessions.single()
        assertTrue(s.timing!!.segments.isNotEmpty())
        assertEquals(0L, preview(s))
        val timed = s.copy(cardio = s.cardio.map { it.copy(withoutTimer = false) })
        assertEquals((1200 - timed.cardio.single().durationSeconds!!) * 1000L, preview(timed))
    }

    @Test fun `Hoy offers the missing cardio of the week just finished until the next one starts or it was closed`() = runTest {
        fun summary(marks: WeekAnnotations = WeekAnnotations()) = HomePlanner.summary(listOf(program), emptyList(), sessions(), marks)
        val closed = WeekAnnotations(notPerformed = listOf(DayRef("program", "week-1", "day-b"), DayRef("program", "week-1", "day-d")))
        repo.restore(); trainSets(dayA); now += 2_000; go(WorkoutEvent.FinishWorkout)
        assertEquals("day-a", summary().pendingCardio?.day?.day?.id)
        assertNull("the week was closed without it", summary(closed).pendingCardio)
        trainSets(dayB); record(dayD)
        assertEquals("week-2", summary().week!!.week.id)
        assertEquals("week-1" to "day-a", summary().pendingCardio?.let { it.week.id to it.day.day.id })
        val done = record(dayA, seconds = 600)!!
        assertNull("a shorter one was a choice, so it is not asked for again", summary().pendingCardio)
        repo.undoCardio(done)
        assertNotNull(summary().pendingCardio)
        val next = program.findDay("week-2", "day-a2")!!
        repo.loadDay(next); go(WorkoutEvent.StartWorkout); repo.completeSet(); go(WorkoutEvent.FinishWorkout)
        assertNull("the next week is under way", summary().pendingCardio)
    }

    companion object { private const val START = 1_799_020_800_000L }
}
