package com.example.workoutpoc

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import com.example.workoutpoc.catalog.*
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.planning.*
import com.example.workoutpoc.questions.PlanningQuestions
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Contract §2: correcting the unit of a set is remembered for its exercise, whether or not the catalog knows it yet. */
class PreferredUnitTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var file: File
    private lateinit var catalog: CatalogRepository
    private val now = ClockSnapshot(1_000, 1_800_000_000_000, 5)
    private val lb = WeightUnit.LB

    @Before fun open() { file = folder.newFolder().resolve("exercises-v1.json"); catalog = CatalogRepository(store(scope)) }
    @After fun close() { scope.cancel() }

    private fun store(scope: CoroutineScope): DataStore<ExerciseCatalog> =
        DataStoreFactory.create(storage = OkioStorage(FileSystem.SYSTEM, object : OkioSerializer<ExerciseCatalog> {
            override val defaultValue = ExerciseCatalogSerializer.defaultValue
            override suspend fun readFrom(source: BufferedSource) = ExerciseCatalogSerializer.readFrom(source.inputStream())
            override suspend fun writeTo(t: ExerciseCatalog, sink: BufferedSink) { ExerciseCatalogSerializer.writeTo(t, sink.outputStream()) }
        }) { file.absolutePath.toPath() }, scope = scope)

    private fun entry(id: String) = catalog.catalog.value.exercises.find { it.id == id }

    /** A program that names the exercise its own way, and other exercises the catalog has not seen. */
    private val program = TrainingProgram("prog", "Programa", listOf(TrainingBlock("b", "Bloque", listOf(WeekPlan("w", "Semana 1", 1, listOf(
        SessionPlan("d", "Día A", listOf("press" to "Prensa del plan", "row" to "Remo", "curl" to "Curl").map { (id, name) ->
            ExercisePrescription("e-$id", id, name, listOf(SetPrescription("s-$id", 12, 2, PrescribedLoad(140.0, LoadUnit.KG, LoadBasis.TOTAL), 60)))
        })))))))

    private fun set(id: String, number: Int, unit: WeightUnit = WeightUnit.KG) =
        PlannedSet("Prensa de la sesión".takeIf { id == "press" } ?: id, number, 2, 1400, 12, 2, "p-$id-$number", id, unit, "TOTAL", maxWeightTenths = 5000)

    private fun session(id: String, dayOffset: Int, plan: List<PlannedSet>, units: Map<Int, WeightUnit> = emptyMap()) = WorkoutState(
        sessionId = id, phase = Phase.Completed, index = plan.lastIndex, plan = plan,
        records = plan.mapIndexed { i, p -> SetRecord(i, p.exercise, p.number, SetValues(1400, 12, 2), now.wallMillis, p.prescriptionId, recordedUnit = units[i]) },
        source = SessionSource("prog", "Programa", "b", "w", "Semana 1", 1, "d", "Día A"),
        startedAtMillis = now.wallMillis + dayOffset * 86_400_000L, endedAtMillis = now.wallMillis + dayOffset * 86_400_000L + 1)

    private val trained = session("s1", 0, listOf(set("press", 1), set("press", 2), set("row", 1)))
    private val reducer = WorkoutReducer(listOf(set("press", 1)))
    private fun WorkoutState.correct(index: Int, unit: WeightUnit?, reps: Int = 12) =
        reducer.edit(this, sessionId, revision, index, SetStatus.COMPLETED, SetValues(1400, reps, 2), null, now, unit)

    private suspend fun remember(before: WorkoutState, after: WorkoutState, others: List<WorkoutState> = emptyList()) =
        catalog.rememberCorrectedUnits(before, after, listOf(program), others + after)

    @Test fun `an exercise the catalog does not know is registered alone with its preference, as a sync would`() = runTest {
        remember(trained, trained.correct(0, lb))
        assertEquals("only the corrected exercise", listOf("press"), catalog.catalog.value.exercises.map { it.id })
        assertEquals(LoadUnit.LB, entry("press")!!.preferredUnit)
        assertEquals("one question more, not one per exercise", 1, PlanningQuestions.questions(catalog.catalog.value).count { it.exerciseId != null })

        // The later sync adds the rest and changes nothing of this one.
        val saved = entry("press")!!
        val references = exerciseReferences(listOf(program), listOf(trained))
        assertEquals(2, catalog.sync(references))
        assertEquals(saved, entry("press"))
        assertNull(entry("row")!!.preferredUnit)

        val synced = CatalogExercise("press", "Prensa del plan", aliases = listOf("Prensa de la sesión"))
        assertEquals("the same entry a sync makes", synced.copy(preferredUnit = LoadUnit.LB), saved)
        // It is on disk, not only in memory.
        assertTrue(file.readText().contains("\"preferredUnit\":\"LB\""))
    }

    @Test fun `an exercise already in the catalog keeps its data and gets the preference`() = runTest {
        catalog.sync(exerciseReferences(listOf(program), listOf(trained)))
        catalog.update(entry("press")!!.copy(name = "Prensa 45°", equipment = Equipment.MACHINE, setup = "Asiento 3"))
        val before = entry("press")!!
        remember(trained, trained.correct(0, lb))
        assertEquals(before.copy(preferredUnit = LoadUnit.LB), entry("press"))
        assertEquals(3, catalog.catalog.value.exercises.size)
        catalog.sync(exerciseReferences(listOf(program), listOf(trained)))
        assertEquals(LoadUnit.LB, entry("press")!!.preferredUnit)
    }

    @Test fun `two exercises with the same name do not stop the preference`() = runTest {
        catalog.sync(listOf(ExerciseReference("press", "Prensa"), ExerciseReference("press-2", "Prensa")))
        remember(trained, trained.correct(0, lb))
        assertEquals(LoadUnit.LB, entry("press")!!.preferredUnit)
        assertNull(entry("press-2")!!.preferredUnit)
    }

    @Test fun `going back to the planned unit is remembered too`() = runTest {
        val pounds = trained.correct(0, lb)
        remember(trained, pounds)
        remember(pounds, pounds.correct(0, null))
        assertEquals(LoadUnit.KG, entry("press")!!.preferredUnit)
    }

    @Test fun `an edit that corrects no unit registers and remembers nothing`() = runTest {
        remember(trained, trained.correct(0, null, reps = 10))
        // Moving a session with a set in pounds to another date touches every record, but not its unit.
        val pounds = session("s1", 0, listOf(set("press", 1), set("press", 2)), mapOf(0 to lb))
        remember(pounds, reducer.editPastSession(pounds, pounds.startedAtMillis!! - 86_400_000, emptyList(), now))
        assertTrue(catalog.catalog.value.exercises.isEmpty())
        // An omitted set says nothing about the unit used.
        assertTrue(correctedUnits(trained, reducer.edit(trained, "s1", trained.revision, 0, SetStatus.SKIPPED, SetValues(1400, 12, 2), null, now, lb)).isEmpty())
    }

    @Test fun `several corrections in one edit are remembered per exercise and the last set decides`() = runTest {
        val after = reducer.editPastSession(trained, null, listOf(PastSetEdit(0, SetStatus.COMPLETED, SetValues(1400, 12, 2), null, lb),
            PastSetEdit(2, SetStatus.COMPLETED, SetValues(900, 12, 2), null, lb)), now)
        assertEquals(mapOf("press" to lb, "row" to lb), correctedUnits(trained, after))
        val mixed = session("s1", 0, listOf(set("press", 1), set("press", 2, lb)))
        assertEquals(mapOf("press" to WeightUnit.KG), correctedUnits(mixed, mixed.correct(0, lb).correct(1, WeightUnit.KG)))
    }

    @Test fun `correcting an old session does not change the unit of an exercise trained since`() = runTest {
        val later = session("s2", 7, listOf(set("press", 1)))
        remember(trained, trained.correct(0, lb).correct(2, lb), listOf(later))
        assertNull(entry("press"))
        assertEquals("not trained since", LoadUnit.LB, entry("row")!!.preferredUnit)
    }

    @Test fun `machine positions and bodyweight are never a preference`() = runTest {
        catalog.rememberPreferredUnit("press", WeightUnit.MACHINE_SETTING, exerciseReferences(listOf(program), emptyList()))
        catalog.rememberPreferredUnit("press", WeightUnit.BODYWEIGHT, exerciseReferences(listOf(program), emptyList()))
        assertTrue(catalog.catalog.value.exercises.isEmpty())
    }
}
