package com.example.workoutpoc

import androidx.datastore.core.DataStore
import com.example.workoutpoc.backup.BackupApp
import com.example.workoutpoc.backup.BackupCodec
import com.example.workoutpoc.backup.BackupData
import com.example.workoutpoc.catalog.PhaseFilter
import com.example.workoutpoc.catalog.exposures
import com.example.workoutpoc.catalog.phaseComparison
import com.example.workoutpoc.data.*
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.history.HistoryCsv
import com.example.workoutpoc.history.history
import com.example.workoutpoc.home.HomePlanner
import com.example.workoutpoc.home.HomeSummary
import com.example.workoutpoc.planning.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant

/** A repeated week is a new attempt: every day is pending again and the earlier attempt stays as real history. */
class RepeatWeekTest {
    private var time = ClockSnapshot(1_000, 1_799_020_800_000L, 5)
    private var ids = 0
    // Week one has days A and B; weeks two and three have one day each. Week one is trained with 20 kg × 8 · RIR 2 in day A.
    private fun set(id: String, kg: Double = 20.0) = SetPrescription(id, 8, 2, PrescribedLoad(kg, LoadUnit.KG, LoadBasis.TOTAL), 60)
    private fun day(week: String, letter: String, vararg exercises: String, cardio: CardioPrescription? = null) = SessionPlan("$week-$letter", "Día $letter",
        exercises.map { e -> ExercisePrescription("$week-$letter-$e", e, "Ejercicio $e", listOf(set("$week-$letter-$e-1"), set("$week-$letter-$e-2"))) }, cardio)
    private val bike = CardioPrescription("Bicicleta", 1800)
    private val w1 = WeekPlan("w1", "Semana 1", 1, listOf(day("w1", "A", "squat", "press"), day("w1", "B", "squat"), day("w1", "C", cardio = bike)))
    private val w2 = WeekPlan("w2", "Semana 2", 1, listOf(day("w2", "A", "squat", "press")))
    private val w3 = WeekPlan("w3", "Semana 3", 1, listOf(day("w3", "A", "squat")))
    private fun program(vararg weeks: WeekPlan) = TrainingProgram("program", "Programa", listOf(TrainingBlock("block", "Bloque", weeks.toList())))
    private val one = program(w1)
    private val two = program(w1, w2)
    private fun outline(weeks: Int) = PlanOutline("plan", 1, "program", "Programa", "Plan", emptyList(), emptyList(),
        listOf(DayTemplate("a", "Día A", null, listOf(TemplateExercise("squat", "Ejercicio squat")))), listOf(OutlineBlock("block", "Bloque")),
        (1..weeks).map { OutlineWeek(it, "block", "Base", "M$it", false, emptyList()) })

    private class Storage(var saved: WorkoutState = WorkoutState()) : WorkoutStorage {
        var fail = false
        override suspend fun read() = saved
        override suspend fun write(state: WorkoutState) { if (fail) throw IOException("disk full"); WorkoutValidation.validate(state); saved = state }
    }
    private class Store : DataStore<WeekAnnotations> {
        val state = MutableStateFlow(WeekAnnotations())
        override val data: Flow<WeekAnnotations> = state
        override suspend fun updateData(transform: suspend (WeekAnnotations) -> WeekAnnotations) =
            transform(state.value).also { WeekAnnotationsSerializer.validate(it); state.value = it }
    }
    private val storage = Storage()
    private val repo = WorkoutRepository(storage, { time }, { "s-${++ids}" }, MemorySessionHistory())
    private val annotations = WeekAnnotationRepository(Store())
    private val repetition = WeekRepetition(repo, annotations)

    private suspend fun go(e: WorkoutEvent) = repo.dispatch(repo.state.value.command(e))
    private fun later(hours: Long) { time = time.copy(elapsedMillis = time.elapsedMillis + hours * 3_600_000, wallMillis = time.wallMillis + hours * 3_600_000) }
    private suspend fun load(week: String, letter: String, p: TrainingProgram = two) =
        assertEquals(LoadResult.LOADED, repo.loadDay(p.findDay(week, "$week-$letter", repetition.currentAttempt(p.id, week))!!))
    /** Every set of the day, or only the first [sets]; [reps] and [rir] replace the values offered. */
    private suspend fun train(week: String, letter: String, sets: Int = Int.MAX_VALUE, reps: Int? = null, rir: Int? = null, p: TrainingProgram = two): String {
        later(24); load(week, letter, p); go(WorkoutEvent.StartWorkout)
        val id = repo.state.value.sessionId
        repeat(minOf(sets, repo.state.value.plan.size)) {
            repo.completeSet()
            if (reps != null || rir != null) repo.state.value.let { s ->
                val done = s.records.last().values
                repo.edit(s.sessionId, s.revision, s.records.lastIndex, SetStatus.COMPLETED, done.copy(reps = reps ?: done.reps, rir = rir ?: done.rir), null)
            }
            if (repo.state.value.phase == Phase.Resting) go(WorkoutEvent.SkipRest)
        }
        if (repo.state.value.phase.inProgress) go(WorkoutEvent.FinishWorkout)
        return id
    }
    private suspend fun cardio(week: String, letter: String, p: TrainingProgram = two) = p.findDay(week, "$week-$letter", repetition.currentAttempt(p.id, week))!!.let {
        repo.recordCardio(it.source, it.day.toPlannedCardio()!!, it.day.exercises.isEmpty(), it.day.cardio!!.durationSeconds, time.wallMillis)
    }
    private fun sessions() = (repo.archived.value.sessions + repo.state.value).distinctBy { it.sessionId }
    private fun marks() = annotations.annotations.value
    private fun week(id: String = "w1", p: TrainingProgram = two) = adherence(listOf(p), sessions(), marks()).single { it.week.id == id }
    private fun home(p: TrainingProgram = two, weeks: Int = 12, approved: Map<String, Long> = emptyMap()): HomeSummary =
        HomePlanner.summary(listOf(p), listOf(outline(weeks)), sessions(), marks(), approved)
    private fun brief(p: TrainingProgram = two, weeks: Int = 12) =
        PlanOutlines.brief(outline(weeks), p, sessions().mapNotNull { it.toSessionResult() }, weekProgress(p, sessions(), marks()))
    private suspend fun close(p: TrainingProgram = two) = home(p).week!!.let { w -> annotations.setNotPerformed(w.waiting.map { w.ref(it.day) }, true) }
    private suspend fun refused(text: String, block: suspend () -> Unit) = try { block(); fail("Expected: $text") }
        catch (e: WorkoutEditException) { assertTrue(e.message!!, e.message!!.contains(text)) }

    @Test fun `every day is pending again and the first attempt keeps its sessions and marks`() = runTest {
        repo.restore()
        val first = train("w1", "A"); close()
        val before = week()
        assertEquals(listOf(DayStatus.COMPLETED, DayStatus.NOT_PERFORMED, DayStatus.NOT_PERFORMED), before.days.map { it.status })
        val recorded = sessions()

        assertEquals(2, repetition.repeat("program", "w1"))
        assertEquals("nothing recorded was touched", recorded, sessions())
        val again = week()
        assertEquals(2, again.attempt)
        assertTrue(again.days.all { it.waiting }); assertFalse(again.settled); assertTrue(again.cancellable)
        assertEquals(listOf(before), again.earlier)
        // Same week, same number, same prescriptions: the cycle does not lose one.
        val shown = home().week!!
        assertEquals("w1" to 1, shown.week.id to shown.number); assertEquals(2, shown.attempt)
        assertEquals("Día A", shown.next!!.name)

        val second = train("w1", "A")
        assertNotEquals(first, second)
        assertEquals(listOf(DayStatus.COMPLETED, DayStatus.NO_RECORD, DayStatus.NO_RECORD), week().days.map { it.status })
        assertEquals(before, week().earlier.single())
        assertEquals(1 to 2, sessions().first { it.sessionId == first }.source!!.attempt to sessions().first { it.sessionId == second }.source!!.attempt)
        assertEquals("Programa · Semana 1 · intento 2 · Día A", history(repo.archived.value.sessions, repo.state.value, time.wallMillis).first().title)

        // And once more: attempts are not limited to two.
        assertEquals(3, repetition.repeat("program", "w1"))
        assertEquals(listOf(1, 2), week().earlier.map { it.attempt })
        assertEquals(listOf(1, 0, 0), week().earlier[1].days.map { it.sessions })
        assertTrue(week().days.all { it.waiting })
    }

    @Test fun `closing a repeat marks only that attempt and moves on`() = runTest {
        repo.restore(); train("w1", "A"); repetition.repeat("program", "w1"); train("w1", "B")
        close()
        assertEquals(listOf(DayRef("program", "w1", "w1-A", 2), DayRef("program", "w1", "w1-C", 2)), marks().notPerformed)
        assertTrue(week().settled)
        assertEquals("w2", home().week!!.week.id)
        assertEquals(listOf(DayStatus.COMPLETED, DayStatus.NO_RECORD, DayStatus.NO_RECORD), week().earlier.single().days.map { it.status })
    }

    @Test fun `a repeat can be taken back only while nothing is recorded in it`() = runTest {
        repo.restore(); train("w1", "A"); close()
        val before = week(); val marked = marks()
        repetition.repeat("program", "w1")
        annotations.setNotPerformed(home().week!!.ref(w1.days[1]), true)
        load("w1", "A")
        assertTrue(home().repeatable!!.canCancel)
        assertTrue(repetition.cancel("program", "w1", 2))
        assertEquals("the marks of the repeat went with it", marked, marks())
        assertEquals(before, week())
        assertNull("the day prepared for the repeat is not left behind", repo.state.value.source)
        assertFalse("already taken back", repetition.cancel("program", "w1", 2))

        repetition.repeat("program", "w1"); train("w1", "B", sets = 1)
        val kept = sessions() to marks()
        assertFalse(home().repeatable!!.canCancel)
        assertFalse(repetition.cancel("program", "w1", 2))
        assertEquals(kept, sessions() to marks())
    }

    @Test fun `deleting the only session of a repeat leaves it pending and cancellable`() = runTest {
        repo.restore(); train("w1", "A"); repetition.repeat("program", "w1")
        val id = train("w1", "A")
        assertTrue(repo.deleteSession(id))
        assertEquals(2, week().attempt); assertTrue(week().cancellable)
        assertEquals(DayStatus.COMPLETED, week().earlier.single().days.first().status)
        assertTrue(repetition.cancel("program", "w1", 2))
        assertEquals(DayStatus.COMPLETED, week().days.first().status)
    }

    @Test fun `nothing repeats while a session runs or before there is something to repeat`() = runTest {
        repo.restore()
        refused("nada que repetir") { repetition.repeat("program", "w1") }
        load("w1", "A")
        refused("nada que repetir") { repetition.repeat("program", "w1") }
        train("w1", "A"); load("w1", "B"); go(WorkoutEvent.StartWorkout)
        val running = repo.state.value
        refused("Termina primero") { repetition.repeat("program", "w1") }
        assertFalse(home().repeatable!!.canRepeat)
        assertEquals(running, repo.state.value); assertEquals(1, week().attempt)
        go(WorkoutEvent.FinishWorkout)
        // A day prepared before the repeat would be recorded in the attempt that just ended.
        load("w1", "C"); assertNotNull(repo.state.value.source)
        repetition.repeat("program", "w1")
        assertNull(repo.state.value.source)
        refused("nada que repetir") { repetition.repeat("program", "w1") }
    }

    @Test fun `Hoy offers the current week, or the last one while the next has no records`() = runTest {
        repo.restore()
        assertNull("nothing recorded yet", home().repeatable)
        train("w1", "A")
        assertEquals("w1", home().repeatable!!.week.id); assertTrue(home().repeatable!!.canRepeat)
        assertEquals(listOf("Día A"), home().repeatable!!.trained)
        assertEquals("w2", home().repeatable!!.following!!.id); assertTrue(home().repeatable!!.followingRegenerable)
        close()
        // The next week is saved but not started: the last trained one can still start over, and then it is current.
        assertEquals("w2", home().week!!.week.id); assertEquals("w1", home().repeatable!!.week.id)
        repetition.repeat("program", "w1")
        assertEquals("w1", home().week!!.week.id); assertEquals("w2", home().week!!.following!!.id)
        train("w1", "A"); close(); train("w2", "A")
        assertEquals("a week with records after it is not offered", "w2", home().repeatable!!.week.id)
        // Hoy is asking for the next week, or for the next cycle: same offer.
        assertNull(home().week); assertEquals(3, home().weekToPlan); assertTrue(home().repeatable!!.canRepeat)
        assertTrue(home(weeks = 2).cycleComplete); assertEquals("w2", home(weeks = 2).repeatable!!.week.id)
        repetition.repeat("program", "w2")
        assertFalse(home(weeks = 2).cycleComplete); assertEquals("w2" to 2, home(weeks = 2).week!!.let { it.week.id to it.attempt })
        assertTrue(home(weeks = 2).week!!.endsCycle)
        assertEquals(BriefStatus.ALREADY_PLANNED, brief(weeks = 2).status)
    }

    @Test fun `a next week planned before the repeat can be planned again with the new data`() = runTest {
        repo.restore(); train("w1", "A"); close()
        val approved = mapOf("w2" to time.wallMillis)
        assertNull("nothing was repeated", home(approved = approved).outdated)
        repetition.repeat("program", "w1")
        assertNull("the repeat comes first", home(approved = approved).outdated)
        close()
        assertNull("the repeat brought no data", home(approved = approved).outdated)
        repetition.repeat("program", "w1"); val empty = train("w1", "A", sets = 0); close()
        assertNull("opened and left without a set", home(approved = approved).outdated)
        repo.deleteSession(empty); train("w1", "A")
        assertEquals("w2", home(approved = approved).outdated!!.week.id)
        assertEquals("w2", home().outdated!!.week.id)
        assertNull("planned again since", home(approved = mapOf("w2" to time.wallMillis + 1)).outdated)
        assertNull("later weeks are built on it", home(program(w1, w2, w3), approved = approved).outdated)
        assertNull("no agent in the app without a plan", HomePlanner.summary(listOf(two), emptyList(), sessions(), marks()).outdated)
        val b = PlanOutlines.regenerationBrief(outline(12), two, sessions().mapNotNull { it.toSessionResult() }, "w2", weekProgress(two, sessions(), marks()))
        assertEquals(BriefStatus.READY, b.status); assertEquals(3, b.referenceAttempt)
        assertTrue(b.message, b.message.contains("repetida: 3 intentos"))
        train("w2", "A", sets = 1)
        assertNull("under way", home(approved = approved).outdated)
    }

    @Test fun `the brief says how each attempt went and which one is the reference`() = runTest {
        repo.restore()
        val a1 = train("w1", "A", p = one); val b1 = train("w1", "B", p = one); close(one)
        assertNull(brief(one).referenceAttempts); assertNull(brief(one).referenceAttempt)
        assertEquals(listOf(a1, b1), brief(one).referenceSessionIds)
        repetition.repeat("program", "w1")
        // Under way again: the agent waits, as Hoy does.
        val waiting = brief(one)
        assertEquals(BriefStatus.ALREADY_PLANNED to 1, waiting.status to waiting.weekNumber)
        assertTrue(waiting.message, waiting.message.contains("la estás repitiendo: el intento 2 no tiene registros todavía"))

        val a2 = train("w1", "A", p = one); close(one)
        val b = brief(one)
        assertEquals(BriefStatus.READY to 2, b.status to b.weekNumber)
        assertEquals(1 to 2, b.referenceWeekNumber to b.referenceAttempt)
        // One source per day: the repeat for A, the only time it was trained for B.
        assertEquals(listOf(b1, a2), b.referenceSessionIds)
        assertEquals(listOf("Día C"), b.referenceDaysWithoutData)
        val (first, second) = b.referenceAttempts!!
        assertEquals(listOf(a1, b1) to listOf("Día A", "Día B"), first.sessionIds to first.trainedDays)
        assertEquals(listOf(a2) to listOf("Día B", "Día C"), second.sessionIds to second.daysWithoutData)
        assertTrue(first.firstSessionAt!! < first.lastSessionAt!! && first.lastSessionAt!! < second.firstSessionAt!!)
        assertEquals("Referencia: semana 1 (Semana 1), repetida: 2 intentos. Intento 1: Día A y Día B. Intento 2: Día A. " +
            "La referencia es el intento 2; para Día B, uno anterior. Se planifica la semana 2. Bloque Bloque, semana 2 de 12; Base · M2. " +
            "Días sin registros en ningún intento: Día C.", b.message)

        // A repeat closed without training is told, and the attempt before it is the reference.
        repetition.repeat("program", "w1"); close(one)
        val empty = brief(one)
        assertEquals(BriefStatus.READY to 2, empty.status to empty.weekNumber)
        assertEquals(2, empty.referenceAttempt); assertEquals(3, empty.referenceAttempts!!.size)
        assertTrue(empty.message, empty.message.contains("Intento 3: sin registros. La referencia es el intento 2;"))
    }

    @Test fun `the previous values of a repeated day come from the same day before, then from the week before`() = runTest {
        repo.restore()
        train("w1", "A", rir = 1); train("w1", "B", rir = 3); close()
        // Without a repeat, week two looks at week one, whatever the day.
        load("w2", "A")
        assertEquals(1, repo.state.value.previousWorkSets.getValue("squat").rir)
        repetition.repeat("program", "w1")
        load("w1", "B")
        assertEquals("the same day, not another one with the exercise", 3, repo.state.value.previousWorkSets.getValue("squat").rir)
        go(WorkoutEvent.StartWorkout)
        assertEquals("same load and repetitions, so it is offered", 3, repo.state.value.values.rir)
        go(WorkoutEvent.FinishWorkout)
        train("w1", "A", rir = 4)
        repetition.repeat("program", "w1"); load("w1", "A")
        assertEquals("the latest attempt first", 4, repo.state.value.previousWorkSets.getValue("press").rir)
        repo.state.value.let { assertEquals(3, it.source!!.attempt) }
        close(); load("w2", "A")
        assertEquals("the week before is seen through its latest attempt too", 4, repo.state.value.previousWorkSets.getValue("press").rir)

        // A day skipped in the attempt before is looked up further back, and the week before fills the rest.
        train("w2", "A", rir = 0); repetition.repeat("program", "w2"); load("w2", "A")
        assertEquals(0, repo.state.value.previousWorkSets.getValue("squat").rir)
        repo.deleteWeekRecords("program", "w2"); load("w2", "A")
        assertEquals(4, repo.state.value.previousWorkSets.getValue("squat").rir)
    }

    @Test fun `cardio without the timer is recorded in the attempt under way`() = runTest {
        repo.restore()
        assertNotNull(cardio("w1", "C")); assertNull("already done", cardio("w1", "C"))
        repetition.repeat("program", "w1")
        assertTrue(week().days[2].cardioRecordable)
        val again = cardio("w1", "C")!!
        assertEquals(2, again.saved.source!!.attempt)
        assertEquals(DayStatus.COMPLETED to DayStatus.COMPLETED, week().days[2].status to week().earlier.single().days[2].status)
        assertTrue(repo.undoCardio(again)); assertTrue(week().cancellable)
    }

    @Test fun `replacing the week deletes every attempt and starts it clean, or changes nothing`() = runTest {
        repo.restore()
        annotations.setDeload("program", "w1", true)
        train("w1", "A"); repetition.repeat("program", "w1"); train("w1", "A"); close(); train("w2", "A")
        annotations.setNotPerformed(DayRef("program", "w3", "w3-A"), true)
        assertEquals(2, repo.weekRecordCount("program", "w1"))
        load("w1", "A")   // still loaded, so its deletion needs a write that fails
        fun everything() = listOf(sessions(), repo.state.value, marks().repeats, marks().notPerformed.toSet(), marks().deloads)
        val before = everything()
        storage.fail = true
        try { repetition.deleteRecords("program", "w1"); fail("Expected IO error") } catch (_: IOException) { }
        assertEquals(before, everything())
        storage.fail = false
        repetition.deleteRecords("program", "w1")
        assertEquals(listOf("w2"), sessions().mapNotNull { it.source?.weekId })
        assertEquals(1, week().attempt); assertTrue(week().earlier.isEmpty()); assertTrue(week().days.all { it.waiting })
        assertTrue("the deload is about the plan, not about how it went", marks().isDeload("program", "w1"))
        assertEquals(listOf("w3"), marks().notPerformed.map { it.weekId })
    }

    @Test fun `data from before weeks could be repeated is the first attempt`() = runTest {
        repo.restore(); train("w1", "A")
        val now = Json { encodeDefaults = true }
        val state = repo.state.value
        val old = now.encodeToString(state).replace(",\"attempt\":1", "")
        assertFalse(old.contains("attempt"))
        assertEquals(state, WorkoutSerializer.readFrom(ByteArrayInputStream(old.toByteArray())))
        val saved = """{"schemaVersion":1,"deloads":[],"notPerformed":[{"programId":"program","weekId":"w1","dayId":"w1-B"}],"goals":{"sessionsPerWeek":3,"cardioMinutesPerWeek":null}}"""
        val a = WeekAnnotationsSerializer.readFrom(ByteArrayInputStream(saved.toByteArray()))
        assertEquals(listOf(DayRef("program", "w1", "w1-B", 1)), a.notPerformed); assertEquals(1, a.attempts("program", "w1"))
        assertTrue(a.isNotPerformed("program", "w1", "w1-B")); assertFalse(a.isNotPerformed("program", "w1", "w1-B", 2))
    }

    @Test fun `repeats survive storage and a full backup, and damaged ones are refused`() = runTest {
        repo.restore(); train("w1", "A"); repetition.repeat("program", "w1"); train("w1", "B"); close()
        val bytes = ByteArrayOutputStream().also { WeekAnnotationsSerializer.writeTo(marks(), it) }.toByteArray()
        assertEquals(marks(), WeekAnnotationsSerializer.readFrom(ByteArrayInputStream(bytes)))
        val data = BackupData(workout = repo.state.value, history = repo.archived.value, programs = ProgramLibrary(1, listOf(two)), weekAnnotations = marks())
        val restored = BackupCodec.decode(BackupCodec.encode(data, Instant.EPOCH, BackupApp("1", 1))).data
        assertEquals(data, restored)
        assertEquals(week(), adherence(listOf(two), restored.history.sessions + restored.workout, restored.weekAnnotations).first())
        for (bad in listOf(WeekAnnotations(repeats = listOf(WeekRepeat("program", "w1", 1))), WeekAnnotations(repeats = listOf(WeekRepeat("program", "w1", 1_000_000))),
            WeekAnnotations(repeats = List(2) { WeekRepeat("program", "w1", 2 + it) }), WeekAnnotations(notPerformed = listOf(DayRef("program", "w1", "w1-A", 0)))))
            try { WeekAnnotationsSerializer.validate(bad); fail("Accepted $bad") } catch (_: IllegalArgumentException) { }
        // A session whose repeat is missing from the annotations still shows its attempt.
        assertEquals(2, adherence(listOf(two), sessions(), WeekAnnotations()).first().attempt)
    }

    @Test fun `packages carry the attempts, and stay as they were without a repeat`() = runTest {
        repo.restore(); train("w1", "A", p = one); close(one)
        fun context() = ExchangePackage(2, ExchangeType.TrainingContext, "context", "2027-01-04T12:00:00Z", context = TrainingContext(listOf(one), null,
            TrainingResults(sessions().mapNotNull { it.toSessionResult() }), emptyList(), emptyList(), outlines = listOf(outline(12)), nextWeeks = listOf(brief(one))))
        val plain = ExchangeCodec.encode(context())
        for (field in listOf("weekAttempt", "referenceAttempt")) assertFalse("an older app still reads it", plain.contains(field))
        assertEquals(context(), ExchangeCodec.decode(plain))

        repetition.repeat("program", "w1"); train("w1", "A", p = one); close(one)
        val repeated = ExchangeCodec.encode(context())
        assertEquals(context(), ExchangeCodec.decode(repeated))
        assertEquals("only the session of the repeat says so", 1, Regex("\"weekAttempt\": 2").findAll(repeated).count())
        assertTrue(repeated.contains("\"referenceAttempt\": 2"))
        for (bad in listOf(repeated.replace("\"weekAttempt\": 2", "\"weekAttempt\": 0"), repeated.replace("\"referenceAttempt\": 2", "\"referenceAttempt\": 3")))
            try { ExchangeCodec.decode(bad); fail("Accepted an impossible attempt") } catch (_: ProgramValidationException) { }
    }

    @Test fun `history, exposures and phases keep the attempts apart`() = runTest {
        repo.restore(); train("w1", "A", reps = 8); repetition.repeat("program", "w1"); train("w1", "A", reps = 9)
        val rows = HistoryCsv.encode(repo.archived.value.sessions, repo.state.value, time.wallMillis).trim().lines()
        assertEquals("week_attempt", rows.first().split(",").last())
        assertEquals(List(4) { "2" } + List(4) { "1" }, rows.drop(1).map { it.split(",").last() })
        val group = exposures("squat", sessions()).single()
        assertEquals(listOf("Programa · Semana 1 · intento 2 · Día A", "Programa · Semana 1 · Día A"), group.exposures.map { it.label })
        val weeks = phaseComparison("squat", sessions(), listOf(two), marks(), PhaseFilter()).single().rows
        assertEquals(listOf("Semana 1", "Semana 1 · intento 2"), weeks.map { it.weekName })
        assertEquals("compared, not added up", listOf(16, 18), weeks.map { it.reps })
        assertEquals("Semana 1 (Bloque)", weeks[1].comparedWith)
    }

    /** Every mix of trained, closed and untouched days in the first attempt and in the repeat: Hoy and the agent agree. */
    @Test fun `Hoy and the agent agree on the week after a repeat`() = runTest {
        val days = listOf("A", "B")
        var asked = 0; var cycles = 0
        for (saved in listOf(one, two)) for (first in 1 until 9) for (second in 0 until 9) for (weeks in listOf(12, saved.blocks.single().weeks.size)) {
            val r = WorkoutRepository(Storage(), { time }, { "s-${++ids}" }, MemorySessionHistory()).apply { restore() }
            val a = WeekAnnotationRepository(Store()); val again = WeekRepetition(r, a)
            suspend fun play(mix: Int) = days.forEachIndexed { i, d ->
                val n = again.currentAttempt("program", "w1")
                when (if (i == 0) mix % 3 else mix / 3) {
                    1 -> { later(1); r.loadDay(saved.findDay("w1", "w1-$d", n)!!); r.dispatch(r.state.value.command(WorkoutEvent.StartWorkout)); r.completeSet()
                        r.dispatch(r.state.value.command(WorkoutEvent.FinishWorkout)) }
                    2 -> a.setNotPerformed(DayRef("program", "w1", "w1-$d", n), true)
                }
            }
            a.setNotPerformed(DayRef("program", "w1", "w1-C"), true)
            play(first); again.repeat("program", "w1"); a.setNotPerformed(DayRef("program", "w1", "w1-C", 2), true); play(second)
            val states = r.archived.value.sessions + r.state.value
            val s = HomePlanner.summary(listOf(saved), listOf(outline(weeks)), states, a.annotations.value)
            val b = PlanOutlines.brief(outline(weeks), saved, states.mapNotNull { it.toSessionResult() }, weekProgress(saved, states, a.annotations.value))
            val case = "$first/$second of ${saved.blocks.single().weeks.size} in $weeks"
            s.weekToPlan?.let { asked++; assertEquals(case, BriefStatus.READY to it, b.status to b.weekNumber) }
            if (s.cycleComplete) { cycles++; assertEquals(case, BriefStatus.CYCLE_COMPLETE, b.status) }
            // Nothing trained in the repeat and days left: neither moves on.
            if (second % 3 != 1 && second / 3 != 1 && (second % 3 == 0 || second / 3 == 0)) {
                assertEquals(case, "w1", s.week!!.week.id); assertEquals(case, BriefStatus.ALREADY_PLANNED to 1, b.status to b.weekNumber)
            }
        }
        assertTrue(asked > 0 && cycles > 0)
    }
}
