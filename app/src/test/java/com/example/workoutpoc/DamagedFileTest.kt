package com.example.workoutpoc

import androidx.datastore.core.*
import androidx.datastore.core.okio.*
import com.example.workoutpoc.backup.*
import com.example.workoutpoc.body.*
import com.example.workoutpoc.catalog.*
import com.example.workoutpoc.data.*
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.migration.*
import com.example.workoutpoc.planning.*
import com.example.workoutpoc.proposal.*
import com.example.workoutpoc.questions.*
import com.example.workoutpoc.settings.*
import com.example.workoutpoc.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import okio.*
import okio.Path.Companion.toPath
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Finding 4 of the December audit: one damaged document blocks neither the app nor its rescue (docs/FULL_BACKUP.md). */
class DamagedFileTest {
    @get:Rule val folder = TemporaryFolder()
    private val time = ClockSnapshot(1_000, 1_800_000_000_000, 5)
    private fun fixture(name: String) = File("src/main/assets/examples/$name").readText()

    /** Something in every store, so that losing or changing any of them shows. */
    private suspend fun sample(): BackupData {
        val program = ProgramCodec.decode(fixture("variable-program-v1.json"))
        val day = program.findDay("week-one", "day-one-a")!!
        val outline = ExchangeCodec.decode(fixture("plan-outline-v1.json")).outline!!
        val pkg = ExchangeCodec.decode(fixture("week-proposal-v1.json"))
        val proposal = pkg.proposal!!
        val live = Device(folder.newFolder()).run {
            workout.load(day.day.toPlannedSets(), day.source)
            workout.dispatch(workout.state.value.command(WorkoutEvent.StartWorkout))
            workout.completeSet()
            workout.dispatch(workout.state.value.command(WorkoutEvent.FinishWorkout))
            workout.state.value.also { close() }
        }
        return BackupData(workout = live, history = WorkoutHistory(sessions = listOf(live.copy(sessionId = "archived"))),
            programs = ProgramLibrary(1, listOf(program)), planOutlines = PlanOutlineStore(active = listOf(outline)),
            exchanges = ExchangeArchive(1, listOf(pkg)),
            proposals = ProposalState(decisions = listOf(ProposalDecision(pkg.importId, proposal.id, proposal.version, DecisionStatus.APPROVED,
                time.wallMillis, proposal.programId, proposal.blockId, proposal.week.id, emptyList(), emptyList(), emptyList(), listOf("Motivo")))),
            measurements = MeasurementLog(measurements = listOf(com.example.workoutpoc.body.BodyMeasurement("mass", time.wallMillis, BodyMetric.BODY_MASS, 75.2, MeasureUnit.KG, MeasureMethod.SCALE))),
            exercises = ExerciseCatalog(exercises = listOf(CatalogExercise("squat", "Sentadilla"))),
            planningAnswers = PlanningAnswers(answers = listOf(PlanningAnswer("goal", "Fuerza", false, time.wallMillis))),
            weekAnnotations = WeekAnnotations(deloads = listOf(WeekRef(program.id, "week-one")), goals = Goals(3, 120)),
            migrations = MigrationArchive(documents = listOf(ObsidianParser.parse(fixture("obsidian-week-v3-w1.md"), "Semana ficticia.md"))),
            settings = AppSettings(loggingMode = LoggingMode.OVERLAY, lockScreenControls = false))
    }

    private class Kept : DamagedCopies {
        override val folder = "Descargas"
        val documents = mutableMapOf<DataPart, ByteArray>()
        var lastBackup = false
        /** As it reads back from its own file. */
        var healthy: BackupData? = null
        var failure: Exception? = null
        override suspend fun keep(documents: Map<DataPart, ByteArray>, healthy: BackupData?, withLastBackup: Boolean): KeptCopies {
            failure?.let { throw it }
            this.documents += documents; lastBackup = withLastBackup
            this.healthy = healthy?.let { BackupCodec.decode(BackupCodec.encode(it, java.time.Instant.EPOCH, BackupApp("1.0.1", 2))).data }
            return KeptCopies("Descargas", documents.keys.map { it.slug })
        }
    }

    /** The stores of the app over real files. A write or the read of one part can be made to fail. */
    private inner class Device(val dir: File, val copies: Kept = Kept()) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val health = DataHealth()
        val written = mutableListOf<DataPart>()
        var failWriting: DataPart? = null
        var failReading: DataPart? = null
        /** Fails also when the failed write is undone. */
        var keepFailing = false
        private fun attempt(part: DataPart) {
            written += part
            if (part == failWriting) { if (!keepFailing) failWriting = null; throw IOException("Injected write failure") }
        }
        private fun <T> store(part: DataPart, serializer: Serializer<T>, document: KSerializer<T>): DataStore<T> {
            val file = file(part)
            val real = DataStoreFactory.create(storage = OkioStorage(FileSystem.SYSTEM, object : OkioSerializer<T> {
                override val defaultValue = serializer.defaultValue
                override suspend fun readFrom(source: BufferedSource): T = serializer.readFrom(source.inputStream())
                override suspend fun writeTo(t: T, sink: BufferedSink) { serializer.writeTo(t, sink.outputStream()) }
            }) { file.absolutePath.toPath() }, scope = scope)
            return StoreFile(part, object : DataStore<T> {
                override val data = flow { if (part == failReading) throw IOException("Injected read failure"); emit(real.data.first()) }
                override suspend fun updateData(transform: suspend (T) -> T): T { attempt(part); return real.updateData(transform) }
            }, document.descriptor, object : DocumentFile {
                private val onDevice = DeviceDocumentFile(file)
                override suspend fun read() = onDevice.read()
                override suspend fun write(bytes: ByteArray) { attempt(part); onDevice.write(bytes) }
            }, health)
        }
        val workout = WorkoutRepository(DataStoreWorkoutStorage(store(DataPart.SESSION, WorkoutSerializer, WorkoutState.serializer())), { time },
            history = DataStoreSessionHistory(store(DataPart.HISTORY, WorkoutHistorySerializer, WorkoutHistory.serializer())))
        val programs = ProgramRepository(store(DataPart.PROGRAMS, ProgramLibrarySerializer, ProgramLibrary.serializer()))
        val outlines = PlanOutlineRepository(store(DataPart.PLAN_OUTLINES, PlanOutlineStoreSerializer, PlanOutlineStore.serializer()))
        val exchanges = ExchangeRepository(store(DataPart.EXCHANGES, ExchangeArchiveSerializer, ExchangeArchive.serializer()))
        val proposals = ProposalRepository(store(DataPart.PROPOSALS, ProposalStateSerializer, ProposalState.serializer()), programs, exchanges, { emptySet() })
        val measurements = MeasurementRepository(store(DataPart.MEASUREMENTS, MeasurementLogSerializer, MeasurementLog.serializer()))
        val catalog = CatalogRepository(store(DataPart.EXERCISES, ExerciseCatalogSerializer, ExerciseCatalog.serializer()))
        val answers = PlanningAnswerRepository(store(DataPart.PLANNING_ANSWERS, PlanningAnswersSerializer, PlanningAnswers.serializer()))
        val annotations = WeekAnnotationRepository(store(DataPart.WEEK_ANNOTATIONS, WeekAnnotationsSerializer, WeekAnnotations.serializer()))
        val migrations = MigrationRepository(store(DataPart.MIGRATIONS, MigrationArchiveSerializer, MigrationArchive.serializer()))
        val settings = AppSettingsRepository(store(DataPart.SETTINGS, AppSettingsSerializer, AppSettings.serializer()))
        val comments = SessionCommentRepository(store(DataPart.COMMENTS, SessionCommentLogSerializer, SessionCommentLog.serializer()))
        val sync = SyncRepository(store(DataPart.SYNC, SyncStateSerializer, SyncState.serializer()), { time.wallMillis })
        val backup = BackupRepository(workout, programs, outlines, exchanges, proposals, measurements, catalog, answers, annotations, migrations,
            settings, comments, sync, copies)

        fun file(part: DataPart) = dir.resolve(part.file)
        fun bytes() = DataPart.entries.associateWith { file(it).takeIf(File::exists)?.readBytes()?.toList() }
        suspend fun onDisk() = BackupData().let { empty -> BackupCodec.sections.fold(empty) { data, s ->
            s.decode(data, kotlinx.serialization.json.JsonObject(mapOf(s.key to kotlinx.serialization.json.Json.parseToJsonElement(file(s.part).readText())))) } }
        suspend fun close() { scope.cancel(); scope.coroutineContext[Job]!!.join() }
    }

    /** The files of a device holding [data], as an earlier run of the app left them. */
    private suspend fun files(data: BackupData): File = folder.newFolder().also { dir ->
        DataPart.entries.forEach { dir.resolve(it.file).writeBytes(BackupCodec.document(it, data)) }
        val key = SignedSync.newKey(time.wallMillis)
        dir.resolve(DataPart.SYNC.file).outputStream().use { SyncStateSerializer.writeTo(SyncState(keys = listOf(key)), it) }
    }

    private val damages: Map<String, (DataPart, ByteArray) -> ByteArray> = mapOf(
        "truncated" to { _, bytes -> bytes.copyOf(bytes.size - 7) },
        "empty" to { _, _ -> ByteArray(0) },
        "zeroed" to { _, bytes -> ByteArray(bytes.size) },
        "not JSON" to { _, _ -> "esto no es JSON".encodeToByteArray() },
        "invalid" to { part, bytes -> if (part == DataPart.SESSION) """{"phase":"Resting"}""".encodeToByteArray()
            else bytes.decodeToString().replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":0").encodeToByteArray() })

    private fun File.damage(part: DataPart, how: (DataPart, ByteArray) -> ByteArray = damages.getValue("truncated")): ByteArray =
        how(part, resolve(part.file).readBytes()).also { resolve(part.file).writeBytes(it) }

    private fun newer(part: DataPart, bytes: ByteArray): ByteArray = bytes.decodeToString().let {
        if (part == DataPart.SESSION) it.replaceFirst("\"phase\":\"Completed\"", "\"phase\":\"Stretching\",\"stretches\":[{\"seconds\":30}]")
        else it.replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":2,\"addedLater\":{\"a\":1}")
    }.encodeToByteArray()

    private suspend fun rejected(block: suspend () -> Unit): BackupException {
        try { block() } catch (e: BackupException) { return e }
        throw AssertionError("Expected a refusal")
    }

    @Test fun `each part damaged in each way is reported alone and set aside without touching the rest`() = runTest {
        val data = sample()
        for ((name, how) in damages) for (part in DataPart.entries) {
            val dir = files(data)
            val damaged = dir.damage(part, how)
            val device = Device(dir)
            val before = device.bytes()
            device.backup.diagnose()
            assertEquals("$part $name", mapOf(part to ReadProblem.DAMAGED), device.health.problems.value)
            // An automatic or manual backup without it would pass for a complete one. The pairing keys are never in one.
            if (part == DataPart.SYNC) assertEquals(data, device.backup.snapshot())
            else assertTrue(rejected { device.backup.snapshot() }.message!!.contains(part.label))
            assertEquals("$part $name", before, device.bytes())

            val reviewed = device.backup.inspect()
            assertEquals(listOf(part), reviewed.parts(ReadProblem.DAMAGED))
            assertNotNull(device.backup.setAside(reviewed))
            assertArrayEquals(damaged, device.copies.documents.getValue(part))
            assertEquals(part != DataPart.SYNC, device.copies.lastBackup)
            assertNull("nothing healthy is replaced", device.copies.healthy)
            assertEquals("$part $name", listOf(part), device.written)
            assertEquals("$part $name", before - part, device.bytes() - part)
            assertEquals(emptyMap<DataPart, ReadProblem>(), device.health.problems.value)
            // The store works again in the same process, with nothing in it.
            val section = BackupCodec.sections.find { it.part == part }
            if (section != null) assertArrayEquals(section.document(BackupData()), section.document(device.backup.snapshot()))
            else { assertTrue(device.sync.state.value.keys.isEmpty()); device.sync.pair(); assertEquals(1, device.sync.state.value.keys.size) }
            device.close()
        }
    }

    @Test fun `a backup is restored over each damaged part`() = runTest {
        val data = sample()
        val backup = data.copy(measurements = MeasurementLog(), settings = AppSettings())
        for (part in DataPart.entries - DataPart.SYNC) {
            val dir = files(data)
            val damaged = dir.damage(part)
            val device = Device(dir)
            val keys = device.bytes().getValue(DataPart.SYNC)
            val reviewed = device.backup.inspect()
            assertNotNull(device.backup.restore(backup, reviewed))
            assertEquals(setOf(part), device.copies.documents.keys)
            assertArrayEquals(damaged, device.copies.documents.getValue(part))
            assertFalse(device.copies.lastBackup)
            // What was fine is replaced too, so it is kept as well: everything but the damaged part.
            val section = BackupCodec.sections.single { it.part == part }
            assertEquals("$part", reviewed.data, device.copies.healthy)
            for (other in BackupCodec.sections) assertArrayEquals("$part $other",
                other.document(if (other === section) BackupData() else data), other.document(device.copies.healthy!!))
            assertEquals("$part", backup, device.onDisk())
            assertEquals("$part", backup, device.backup.snapshot())
            assertEquals(emptyMap<DataPart, ReadProblem>(), device.health.problems.value)
            assertEquals(keys, device.bytes().getValue(DataPart.SYNC))
            // Shown at once, without restarting the app.
            assertEquals(backup.workout to backup.history, device.workout.state.value to device.workout.archived.value)
            assertTrue(device.workout.ready.value)
            device.close()
        }
    }

    @Test fun `several damaged parts are restored together, with settings, session and history among them`() = runTest {
        val data = sample()
        val dir = files(data)
        val damaged = mapOf(DataPart.SESSION to "truncated", DataPart.HISTORY to "empty", DataPart.SETTINGS to "not JSON", DataPart.PROGRAMS to "invalid", DataPart.SYNC to "zeroed")
            .mapValues { (part, how) -> dir.damage(part, damages.getValue(how)) }
        val device = Device(dir)
        device.backup.diagnose()
        assertEquals(damaged.keys, device.health.problems.value.keys)
        device.backup.restore(data, device.backup.inspect())
        assertEquals(damaged.keys - DataPart.SYNC, device.copies.documents.keys)
        assertEquals(data, device.onDisk())
        assertEquals(data.settings, device.settings.settings.value)
        assertEquals(data.programs, device.programs.library.value)
        // A backup knows nothing about the pairing keys, so they wait for their own answer.
        assertEquals(mapOf(DataPart.SYNC to ReadProblem.DAMAGED), device.health.problems.value)
        assertArrayEquals(damaged[DataPart.SYNC], device.file(DataPart.SYNC).readBytes())
        device.backup.setAside(device.backup.inspect())
        assertEquals(emptyMap<DataPart, ReadProblem>(), device.health.problems.value)
        assertEquals(data, device.onDisk())
        device.close()
    }

    @Test fun `a failed write puts the original bytes of the damaged parts back`() = runTest {
        val data = sample()
        val parts = listOf(DataPart.PROGRAMS, DataPart.SETTINGS, DataPart.HISTORY, DataPart.SESSION)
        for (failing in DataPart.entries - DataPart.SYNC) {
            val dir = files(data)
            parts.forEach { dir.damage(it) }
            val device = Device(dir)
            val before = device.bytes()
            val reviewed = device.backup.inspect()
            device.failWriting = failing
            assertTrue(rejected { device.backup.restore(BackupData(settings = AppSettings(loggingMode = LoggingMode.OVERLAY)), reviewed) }.message!!.contains("Se revirtieron"))
            assertEquals("$failing", before, device.bytes())
            assertEquals(parts.toSet(), device.backup.inspect().unreadable.keys)
            assertFalse(device.workout.ready.value)
            // The failure was in writing: the same restore works afterwards.
            device.backup.restore(data, device.backup.inspect())
            assertEquals(data, device.onDisk())
            device.close()
        }
        for (failing in parts) {
            val dir = files(data)
            parts.forEach { dir.damage(it) }
            val device = Device(dir)
            val before = device.bytes()
            val reviewed = device.backup.inspect()
            device.failWriting = failing
            assertTrue(rejected { device.backup.setAside(reviewed) }.message!!.contains("como estaba"))
            assertEquals("$failing", before, device.bytes())
            device.close()
        }
    }

    @Test fun `a rollback that fails too is said`() = runTest {
        val dir = files(sample())
        dir.damage(DataPart.SESSION)
        val device = Device(dir)
        val reviewed = device.backup.inspect()
        device.failWriting = DataPart.SESSION; device.keepFailing = true
        val failure = rejected { device.backup.restore(BackupData(), reviewed) }
        assertTrue(failure.message!!.contains("ni revertir"))
        assertEquals(1, failure.rollbackFailures.size)
        device.close()
    }

    @Test fun `nothing is written when the copy of the damaged files fails`() = runTest {
        val data = sample()
        val dir = files(data)
        dir.damage(DataPart.SESSION); dir.damage(DataPart.MEASUREMENTS)
        val device = Device(dir)
        val before = device.bytes()
        val reviewed = device.backup.inspect()
        device.copies.failure = IOException("No space left")
        assertTrue(rejected { device.backup.restore(data, reviewed) }.message!!.contains("No se reemplazó nada"))
        assertTrue(rejected { device.backup.setAside(reviewed) }.message!!.contains("No se reemplazó nada"))
        assertTrue(device.written.isEmpty())
        assertEquals(before, device.bytes())
        device.close()
    }

    @Test fun `a part of a newer version is told apart and never written`() = runTest {
        val data = sample()
        for (part in DataPart.entries) {
            val dir = files(data)
            dir.damage(part, ::newer)
            val other = if (part == DataPart.MEASUREMENTS) DataPart.SETTINGS else DataPart.MEASUREMENTS
            dir.damage(other)
            val device = Device(dir)
            val before = device.bytes()
            device.backup.diagnose()
            assertEquals("$part", mapOf(part to ReadProblem.NEWER, other to ReadProblem.DAMAGED), device.health.problems.value)
            if (part != DataPart.SYNC) {
                assertTrue(rejected { device.backup.restore(data, device.backup.inspect()) }.message!!.contains("Actualiza la aplicación"))
                assertEquals(before, device.bytes())
            }
            // The damaged one next to it can still be set aside.
            device.backup.setAside(device.backup.inspect())
            assertEquals(setOf(other), device.copies.documents.keys)
            assertEquals(before - other, device.bytes() - other)
            assertEquals(mapOf(part to ReadProblem.NEWER), device.health.problems.value)
            assertNull(device.backup.setAside(device.backup.inspect()))
            device.close()
        }
    }

    @Test fun `only additions pass for a newer version`() {
        val type = AppSettings.serializer().descriptor
        fun newer(text: String) = isNewerDocument(text.encodeToByteArray(), type)
        assertTrue(newer("""{"schemaVersion":1,"loggingMode":"NOTIFICATION","lockScreenControls":true,"theme":"DARK"}"""))
        assertTrue(newer("""{"schemaVersion":1,"loggingMode":"WATCH","lockScreenControls":true}"""))
        assertTrue(newer("""{"schemaVersion":7}"""))
        assertFalse(newer("""{"schemaVersion":7"""))
        assertFalse(newer("""{"schemaVersion":"7"}"""))
        assertFalse(newer("""{"schemaVersion":1,"loggingMode":"NOTIFICATION","lockScreenCxntrols":true}"""))
        assertFalse(newer("""{"schemaVersion":1,"loggingMode":"","lockScreenControls":true,"theme":"DARK"}"""))
        assertFalse(newer("""{"schemaVersion":1,"loggingMode":"NOTIFICATION","lockScreenControls":3,"theme":"DARK"}"""))
        assertFalse(newer("[]"))
        // A version number inside the document counts like the one at its root.
        val archive = kotlinx.serialization.json.Json.encodeToString(ExchangeArchive(1, listOf(ExchangeCodec.decode(fixture("week-proposal-v1.json")))))
        assertFalse(isNewerDocument(archive.encodeToByteArray(), ExchangeArchive.serializer().descriptor))
        val packages = archive.replaceFirst(Regex("(\"packages\":\\[\\{\"schemaVersion\":)\\d"), "$1${ExchangeCodec.SCHEMA_VERSION + 1}")
        assertNotEquals(archive, packages)
        assertTrue(isNewerDocument(packages.encodeToByteArray(), ExchangeArchive.serializer().descriptor))
    }

    @Test fun `a file the device does not deliver is retried and never replaced`() = runTest {
        val data = sample()
        val dir = files(data)
        val device = Device(dir)
        val before = device.bytes()
        device.failReading = DataPart.SESSION
        device.backup.diagnose()
        assertEquals(mapOf(DataPart.SESSION to ReadProblem.UNREADABLE), device.health.problems.value)
        assertTrue(rejected { device.backup.restore(data, device.backup.inspect()) }.message!!.contains("No se reemplazó nada"))
        assertNull(device.backup.setAside(device.backup.inspect()))
        assertTrue(device.written.isEmpty())
        // Trying again is enough.
        device.failReading = null
        device.backup.diagnose()
        assertEquals(emptyMap<DataPart, ReadProblem>(), device.health.problems.value)
        assertEquals(data.workout, device.workout.state.value)
        assertEquals(before, device.bytes())
        device.close()
    }

    @Test fun `what was reviewed is what gets replaced`() = runTest {
        val data = sample()
        val dir = files(data)
        dir.damage(DataPart.SESSION)
        val device = Device(dir)
        val reviewed = device.backup.inspect()
        device.file(DataPart.SESSION).writeText("otro daño")
        val before = device.bytes()
        assertTrue(rejected { device.backup.restore(data, reviewed) }.message!!.contains("cambiaron"))
        assertTrue(rejected { device.backup.setAside(reviewed) }.message!!.contains("cambiaron"))
        assertEquals(before, device.bytes())
        device.close()
    }

    @Test fun `a session in progress goes on with a damaged history`() = runTest {
        val data = sample()
        val dir = files(data)
        val damaged = dir.damage(DataPart.HISTORY)
        val device = Device(dir)
        val day = data.programs.programs.single().findDay("week-one", "day-one-a")!!
        val repo = device.workout
        // Closing the finished one would archive it, and a new day would start from an incomplete past.
        try { repo.load(day.day.toPlannedSets(), day.source); fail() } catch (e: UnreadableDataException) { assertEquals(DataPart.HISTORY, e.part) }
        try { repo.dispatch(repo.state.value.command(WorkoutEvent.ResetDemo)); fail() } catch (e: UnreadableDataException) { assertEquals(DataPart.HISTORY, e.part) }
        assertEquals(data.workout, repo.state.value)
        assertTrue(repo.ready.value)
        device.close()

        val training = data.workout.copy(phase = Phase.ActiveSet, index = 0, records = emptyList(), timing = null, endedAtMillis = null)
        dir.resolve(DataPart.SESSION.file).outputStream().use { WorkoutSerializer.writeTo(training, it) }
        val second = Device(dir)
        second.workout.dispatch(training.command(WorkoutEvent.SelectRir, 2))
        second.workout.completeSet()
        assertEquals(1, second.workout.state.value.records.size)
        assertArrayEquals(damaged, second.file(DataPart.HISTORY).readBytes())
        assertTrue(rejected { second.backup.restore(data, second.backup.inspect()) }.message!!.contains("sesión en curso"))
        // Without the old history the session is still there.
        second.backup.setAside(second.backup.inspect())
        assertEquals(1, second.workout.state.value.records.size)
        assertEquals(WorkoutHistory(), second.workout.archived.value)
        second.close()
    }

    @Test fun `a damaged session shows the history and records nothing`() = runTest {
        val data = sample()
        val dir = files(data)
        val damaged = dir.damage(DataPart.SESSION)
        val device = Device(dir)
        val repo = device.workout
        repo.restoreReadable()
        assertEquals(data.history, repo.archived.value)
        assertFalse(repo.ready.value)
        for (attempt in listOf<suspend () -> Unit>({ repo.restore() }, { repo.dispatch(WorkoutState().command(WorkoutEvent.StartWorkout)) }, { repo.readLiveState() },
                { repo.deleteSession("archived") }, { repo.reconcileRest() }))
            try { attempt(); fail() } catch (e: UnreadableDataException) { assertEquals(DataPart.SESSION, e.part) }
        assertArrayEquals(damaged, device.file(DataPart.SESSION).readBytes())
        assertTrue(device.written.isEmpty())
        device.close()
    }

    @Test fun `the parts are named in plain words`() {
        assertEquals("No se puede leer la sesión actual", cannotRead(listOf(DataPart.SESSION)))
        assertEquals("No se pueden leer los ajustes", cannotRead(listOf(DataPart.SETTINGS)))
        assertEquals("No se pueden leer la sesión actual, el historial de sesiones ni los ajustes", cannotRead(listOf(DataPart.SESSION, DataPart.HISTORY, DataPart.SETTINGS)))
        for (part in DataPart.entries) for (problem in ReadProblem.entries) assertFalse(unreadableMessage(part, problem).contains(".json"))
        assertEquals(BackupCodec.sections.map { it.part }, DataPart.entries - DataPart.SYNC)
    }
}
