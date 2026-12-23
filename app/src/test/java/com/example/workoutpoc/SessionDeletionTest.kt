package com.example.workoutpoc

import androidx.datastore.core.DataStore
import com.example.workoutpoc.catalog.exposures
import com.example.workoutpoc.data.*
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.exchange.ExchangeCodec
import com.example.workoutpoc.exchange.toSessionResult
import com.example.workoutpoc.history.HistoryCsv
import com.example.workoutpoc.history.SessionDeletion
import com.example.workoutpoc.history.contents
import com.example.workoutpoc.history.history
import com.example.workoutpoc.home.HomePlanner
import com.example.workoutpoc.planning.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

/** Deleting one session removes it from every derived view, keeps everything else and never leaves it half deleted. */
class SessionDeletionTest {
    private fun fixture(name: String) = File("src/main/assets/examples/$name.json").readText()
    private val program = ProgramCodec.decode(fixture("variable-program-v1"))
    private var time = ClockSnapshot(1_000, 1_799_020_800_000L, 5)
    private var ids = 0

    private class Storage(var saved: WorkoutState = WorkoutState()) : WorkoutStorage {
        var fail = false
        override suspend fun read() = saved
        override suspend fun write(state: WorkoutState) { if (fail) throw IOException("disk full"); saved = state }
    }
    private class History : SessionHistory {
        private val memory = MemorySessionHistory()
        var fail = false
        override suspend fun read() = memory.read()
        override suspend fun archive(session: WorkoutState) = memory.archive(session)
        override suspend fun replace(history: WorkoutHistory) { if (fail) throw IOException("disk full"); memory.replace(history) }
    }
    private class Store<T>(initial: T) : DataStore<T> {
        var fail = false
        var writes = 0
        override val data = MutableStateFlow(initial)
        override suspend fun updateData(transform: suspend (T) -> T): T {
            if (fail) throw IOException("disk full")
            return transform(data.value).also { data.value = it; writes++ }
        }
    }

    private val storage = Storage()
    private val archive = History()
    private val commentStore = Store(SessionCommentLog())
    private val annotationStore = Store(WeekAnnotations())
    private val programStore = Store(ProgramLibrary(1, listOf(program)))
    private val repo = WorkoutRepository(storage, { time }, { "s-${++ids}" }, archive)
    private val comments = SessionCommentRepository(commentStore)
    private val annotations = WeekAnnotationRepository(annotationStore)
    private val programs = ProgramRepository(programStore)
    private val deletion = SessionDeletion(repo, comments, programs, annotations)

    private suspend fun restore() { repo.restore(); comments.restore(); annotations.restore(); programs.restore() }
    private suspend fun go(event: WorkoutEvent) = repo.dispatch(repo.state.value.command(event))
    /** Loads (which archives the previous finished session), starts and records a day. Returns its session ID. */
    private suspend fun train(week: String, day: String, finish: Boolean = true, steps: suspend () -> Unit = { repo.completeSet() }): String {
        time = time.copy(elapsedMillis = time.elapsedMillis + 3_600_000, wallMillis = time.wallMillis + 3_600_000)
        assertEquals(LoadResult.LOADED, repo.loadDay(program.findDay(week, day)!!))
        go(WorkoutEvent.StartWorkout); steps()
        if (finish && repo.state.value.phase.inProgress) go(WorkoutEvent.FinishWorkout)
        return repo.state.value.sessionId
    }
    private fun sessions() = (repo.archived.value.sessions + repo.state.value).distinctBy { it.sessionId }
    private fun status(week: String, day: String) = adherence(listOf(program), sessions(), annotations.annotations.value)
        .single { it.week.id == week }.days.single { it.day.id == day }.status
    private fun comment(id: String, sessionId: String?) = SessionComment(id, "Comentario $id", 1_000, program.id, "week-one",
        sessionId, "squat", dayId = "day-one-a")

    @Test fun `an archived session is removed without touching the others`() = runTest {
        restore()
        val first = train("week-one", "day-one-a")
        val second = train("week-one", "day-one-b")
        val third = train("week-two", "day-two-c")
        val current = repo.state.value
        assertTrue(repo.deleteSession(first))
        assertEquals(listOf(second), archive.read().sessions.map { it.sessionId })
        assertEquals(archive.read(), repo.archived.value)
        assertEquals(current, storage.saved)
        assertEquals(third, repo.state.value.sessionId)
        assertFalse(repo.deleteSession(first))
        assertFalse(repo.deleteSession("unknown"))
    }

    @Test fun `a finished session still loaded is removed and never archived later`() = runTest {
        restore()
        val finished = train("week-one", "day-one-a")
        val stale = repo.state.value
        assertTrue(repo.archived.value.sessions.isEmpty())
        assertTrue(repo.deleteSession(finished))
        assertEquals(WorkoutState(), storage.saved)
        assertEquals(WorkoutState(), repo.state.value)
        // Every way the old snapshot could come back: closing or undoing from a stale surface, and loading the next day.
        repo.dispatch(stale.command(WorkoutEvent.ResetDemo))
        repo.dispatch(stale.command(WorkoutEvent.UndoLastSet))
        assertEquals(WorkoutState(), repo.state.value)
        val next = train("week-one", "day-one-a")
        go(WorkoutEvent.ResetDemo)
        assertEquals(listOf(next), archive.read().sessions.map { it.sessionId })
    }

    @Test fun `both copies of a session archived but still loaded are removed together or not at all`() = runTest {
        restore()
        val id = train("week-one", "day-one-a")
        // Archiving succeeds and writing the next snapshot fails: the session stays in both files.
        storage.fail = true
        assertTrue(runCatching { go(WorkoutEvent.ResetDemo) }.exceptionOrNull() is IOException)
        assertEquals(id, repo.state.value.sessionId)
        assertEquals(id, archive.read().sessions.single().sessionId)
        val before = repo.state.value to archive.read()

        assertTrue(runCatching { repo.deleteSession(id) }.exceptionOrNull() is IOException)
        assertEquals(before, repo.state.value to archive.read())
        assertEquals(before.second, repo.archived.value)
        assertEquals(before.first, storage.saved)

        storage.fail = false
        assertTrue(repo.deleteSession(id))
        assertTrue(archive.read().sessions.isEmpty())
        assertEquals(WorkoutState(), storage.saved)
    }

    @Test fun `a session in progress is refused in every phase and others can still be deleted`() = runTest {
        restore()
        for (phase in listOf(Phase.ActiveSet, Phase.Resting, Phase.ActiveCardio)) {
            val archived = train("week-one", "day-one-a")
            val running = if (phase == Phase.ActiveCardio) {
                val source = program.findDay("week-one", "day-one-b")!!.source
                repo.load(emptyList(), source, cardioPlan = listOf(PlannedCardio("bike", "Bici", 60)))
                go(WorkoutEvent.StartWorkout); repo.state.value.sessionId
            } else train("week-one", "day-one-a", finish = false) { if (phase == Phase.Resting) repo.completeSet() }
            val before = repo.state.value
            assertEquals(phase, before.phase)
            comments.add(comment("c-$phase", running))
            val refusal = runCatching { deletion.delete(running) }.exceptionOrNull()
            assertTrue(refusal is IllegalStateException)
            assertEquals("Esta sesión está en curso. Termínala antes de borrarla.", refusal!!.message)
            assertEquals(before, repo.state.value)
            assertEquals(running, comments.log.value.comments.single { it.id == "c-$phase" }.sessionId)
            assertTrue(deletion.delete(archived))
            assertEquals(before, repo.state.value)
            go(WorkoutEvent.FinishWorkout)
        }
    }

    @Test fun `comments stay in force for the agent without the link`() = runTest {
        restore()
        val id = train("week-one", "day-one-a")
        val kept = train("week-one", "day-one-b")
        val general = comment("general", id).copy(exerciseId = null)
        val other = comment("other", kept)
        listOf(comment("mine", id), general, other).forEach { comments.add(it) }
        assertEquals(2, deletion.preview(id)!!.comments)
        assertTrue(deletion.delete(id))
        assertEquals(listOf(comment("mine", null), general.copy(sessionId = null), other), commentStore.data.value.comments)
        assertEquals(commentStore.data.value, comments.log.value)
        assertEquals(3, SessionComments.forGeneration(comments.log.value.comments, program.id, setOf("squat")).size)
    }

    @Test fun `a storage failure leaves the session and its comments as they were`() = runTest {
        restore()
        val id = train("week-one", "day-one-a")
        train("week-one", "day-one-b")
        comments.add(comment("mine", id))
        val before = Triple(archive.read(), repo.state.value, commentStore.data.value)
        fun unchanged() {
            assertEquals(before.first, repo.archived.value)
            assertEquals(before.second, repo.state.value)
            assertEquals(before.third, commentStore.data.value)
            assertEquals(before.third, comments.log.value)
        }
        archive.fail = true
        assertTrue(runCatching { deletion.delete(id) }.exceptionOrNull() is IOException)
        unchanged(); assertEquals(before.first, archive.read())
        archive.fail = false; commentStore.fail = true
        assertTrue(runCatching { deletion.delete(id) }.exceptionOrNull() is IOException)
        unchanged(); assertEquals(before.first, archive.read())
        commentStore.fail = false
        assertTrue(deletion.delete(id))
        assertNull(deletion.preview(id))
    }

    @Test fun `every derived view forgets the session`() = runTest {
        restore()
        val outline = ExchangeCodec.decode(fixture("plan-outline-v1")).outline!!.copy(programId = program.id)
        fun brief() = PlanOutlines.brief(outline, program, sessions().mapNotNull { it.toSessionResult() })
        val first = train("week-one", "day-one-a")
        train("week-one", "day-one-b")
        val last = train("week-two", "day-two-c")
        assertEquals(3, brief().weekNumber)
        assertTrue(exposures("squat", sessions()).flatMap { it.exposures }.any { it.sessionId == first })

        assertTrue(deletion.delete(last)); assertTrue(deletion.delete(first))
        assertEquals(DayStatus.NO_RECORD, status("week-two", "day-two-c"))
        assertEquals(DayStatus.NO_RECORD, status("week-one", "day-one-a"))
        assertTrue(exposures("squat", sessions()).isEmpty())
        // Hoy goes back to the first day without a record, and the next-week brief to the week no longer trained.
        val home = HomePlanner.summary(listOf(program), emptyList(), sessions(), annotations.annotations.value).week!!
        assertEquals("week-one" to "day-one-a", home.week.id to home.next!!.id)
        assertEquals(2, brief().weekNumber)
        assertEquals(1, history(repo.archived.value.sessions, repo.state.value, time.wallMillis).size)
        val csv = HistoryCsv.encode(repo.archived.value.sessions, repo.state.value, time.wallMillis)
        assertFalse(csv.contains(first)); assertFalse(csv.contains(last))
        // The values suggested from the previous week come only from the sessions that remain.
        repo.loadDay(program.findDay("week-two", "day-two-c")!!)
        assertTrue(repo.state.value.previousWorkSets.isEmpty())
        // The plan and the marks were never written.
        assertEquals(listOf(program), programStore.data.value.programs)
        assertEquals(0, programStore.writes); assertEquals(0, annotationStore.writes)
    }

    @Test fun `the confirmation says how the plan day will look`() = runTest {
        restore()
        val partial = train("week-one", "day-one-a")
        // Same day again, complete this time.
        val complete = train("week-one", "day-one-a") { repo.completeSet(); go(WorkoutEvent.SkipRest); repo.completeSet() }
        val single = train("week-one", "day-one-b")
        assertEquals("Completado", deletion.preview(partial)!!.dayStatusAfter)
        assertEquals("Parcial", deletion.preview(complete)!!.dayStatusAfter)
        val preview = deletion.preview(single)!!
        assertEquals("Sin registro", preview.dayStatusAfter)
        assertEquals(listOf("Semana 1", "Día B", 1, 0, 0), preview.run { listOf(weekName, dayName, sets, cardio, comments) })
        // A mark is the user's own statement about the day: it survives and shows again.
        annotations.setNotPerformed(DayRef(program.id, "week-one", "day-one-b"), true)
        assertEquals("No realizado", deletion.preview(single)!!.dayStatusAfter)
        val marks = annotationStore.data.value
        assertTrue(deletion.delete(single))
        assertEquals(DayStatus.NOT_PERFORMED, status("week-one", "day-one-b"))
        assertEquals(marks, annotationStore.data.value)
        // Without its program there is no plan day to describe.
        programs.removeProgram(program.id)
        assertNull(deletion.preview(partial)!!.dayStatusAfter)
        assertTrue(deletion.delete(partial))
        assertNull(deletion.preview("unknown"))
    }

    @Test fun `in a repeated week the confirmation is about the attempt of the session`() = runTest {
        restore()
        val first = train("week-one", "day-one-a")
        assertNull(deletion.preview(first)!!.attempt)
        annotations.setAttempts(program.id, "week-one", 2)
        repo.loadDay(program.findDay("week-one", "day-one-a", 2)!!)
        go(WorkoutEvent.StartWorkout); repo.completeSet(); go(WorkoutEvent.SkipRest); repo.completeSet()
        val second = repo.state.value.sessionId
        deletion.preview(first)!!.let { assertEquals(listOf("Semana 1", 1, "Sin registro"), listOf(it.weekName, it.attempt, it.dayStatusAfter)) }
        deletion.preview(second)!!.let { assertEquals(listOf("Semana 1 · intento 2", 2, "Sin registro"), listOf(it.weekName, it.attempt, it.dayStatusAfter)) }
        assertTrue(deletion.delete(second))
        assertEquals("the repeat stays open", DayStatus.NO_RECORD, status("week-one", "day-one-a"))
        assertEquals(listOf(first), sessions().filter { it.source != null }.map { it.sessionId })
    }

    @Test fun `deleting a session of one attempt leaves the other attempt as it was`() = runTest {
        restore()
        suspend fun trainIn(attempt: Int, day: String): String {
            time = time.copy(elapsedMillis = time.elapsedMillis + 3_600_000, wallMillis = time.wallMillis + 3_600_000)
            assertEquals(LoadResult.LOADED, repo.loadDay(program.findDay("week-one", day, attempt)!!))
            go(WorkoutEvent.StartWorkout); repo.completeSet(); go(WorkoutEvent.FinishWorkout)
            return repo.state.value.sessionId
        }
        fun week() = adherence(listOf(program), sessions(), annotations.annotations.value).single { it.week.id == "week-one" }
        val firstA = trainIn(1, "day-one-a")
        annotations.setNotPerformed(DayRef(program.id, "week-one", "day-one-b"), true)
        annotations.setAttempts(program.id, "week-one", 2)
        val secondA = trainIn(2, "day-one-a"); val secondB = trainIn(2, "day-one-b")
        val current = week(); val marks = annotationStore.data.value
        assertEquals(2, current.attempt)

        // The only session of the first attempt: the repeat is still the second one, with the same status.
        assertTrue(deletion.delete(firstA))
        assertEquals(current.days, week().days); assertEquals(2, week().attempt)
        assertEquals(listOf(DayStatus.NO_RECORD, DayStatus.NOT_PERFORMED), week().earlier.single().days.map { it.status })

        // And sessions of the current attempt, archived or still loaded: the first one keeps its status and marks.
        val again = trainIn(1, "day-one-a")
        val earlier = week().earlier
        assertTrue(deletion.delete(secondA)); assertTrue(deletion.delete(secondB))
        assertEquals(earlier, week().earlier); assertEquals(2, week().attempt)
        assertTrue(week().days.all { it.status == DayStatus.NO_RECORD })
        assertEquals(listOf(again), sessions().filter { it.source != null }.map { it.sessionId })
        assertEquals(marks, annotationStore.data.value)
    }

    @Test fun `cardio only and demo sessions can be deleted`() = runTest {
        restore()
        go(WorkoutEvent.StartWorkout); repo.completeSet(); go(WorkoutEvent.FinishWorkout)
        val demo = repo.state.value.sessionId
        assertEquals("Demo", deletion.preview(demo)!!.dayName)
        repo.load(emptyList(), program.findDay("week-one", "day-one-b")!!.source, cardioPlan = listOf(PlannedCardio("bike", "Bici", 60)))
        go(WorkoutEvent.StartWorkout)
        time = time.copy(elapsedMillis = time.elapsedMillis + 60_000, wallMillis = time.wallMillis + 60_000)
        go(WorkoutEvent.FinishCardio)
        val cardio = repo.state.value.sessionId
        assertEquals("1 cardio", deletion.preview(cardio)!!.contents())
        assertEquals("1 serie", deletion.preview(demo)!!.contents())
        assertEquals("9 series y 2 cardios", deletion.preview(cardio)!!.copy(sets = 9, cardio = 2).contents())
        assertTrue(deletion.delete(demo)); assertTrue(deletion.delete(cardio))
        assertTrue(archive.read().sessions.isEmpty())
        assertEquals(WorkoutState(), storage.saved)
    }
}
