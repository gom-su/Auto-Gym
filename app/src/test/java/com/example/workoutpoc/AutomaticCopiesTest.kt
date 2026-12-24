package com.example.workoutpoc

import com.example.workoutpoc.backup.*
import com.example.workoutpoc.body.BodyMeasurement
import com.example.workoutpoc.body.BodyMetric
import com.example.workoutpoc.body.MeasureMethod
import com.example.workoutpoc.body.MeasureUnit
import com.example.workoutpoc.body.MeasurementLog
import com.example.workoutpoc.data.WorkoutHistory
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.planning.*
import com.example.workoutpoc.settings.AppSettings
import com.example.workoutpoc.settings.LoggingMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The rules of the automatic copies over real files, without Android. */
class AutomaticCopiesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val madrid = ZoneId.of("Europe/Madrid")
    private val app = BackupApp("1.0.1", 2)
    private val program = ProgramCodec.decode(File("src/main/assets/examples/variable-program-v1.json").readText())

    private fun session(id: String): WorkoutState {
        val day = program.findDay("week-one", "day-one-a")!!
        return WorkoutState(sessionId = id, phase = Phase.Completed, plan = day.day.toPlannedSets(), source = day.source,
            endedEarly = true, startedAtMillis = 1_800_000_000_000, endedAtMillis = 1_800_000_600_000)
    }
    private fun measurement(id: String) = BodyMeasurement(id, 1_800_000_000_000, BodyMetric.BODY_MASS, 75.0, MeasureUnit.KG, MeasureMethod.SCALE)
    private fun BackupData.with(id: String) = copy(history = WorkoutHistory(sessions = history.sessions + session(id)))
    private fun BackupData.without(id: String) = copy(history = WorkoutHistory(sessions = history.sessions.filter { it.sessionId != id }))
    private val BackupData.ids get() = history.sessions.map { it.sessionId }

    /** One install of the app: as on Android, it lists only the files it wrote, although other installs share the folder. */
    private inner class Install(val folder: File = temporary.newFolder(), first: String = "2026-12-23T18:05:09") {
        val files = FolderCopyStorage { folder }
        private val own = mutableSetOf<String>()
        var failPublish = false; var failRename = false; var failSnapshot = false; var failList = false
        var data = BackupData()
        var now: ZonedDateTime = LocalDateTime.parse(first).atZone(madrid)
        val copies = AutomaticCopies(object : CopyStorage {
            override fun list() = if (failList) throw IOException("list") else files.list().filter { it.name in own }
            override fun read(copy: StoredCopy) = files.read(copy)
            override fun publish(name: String, bytes: ByteArray) {
                if (failPublish) throw IOException("ENOSPC"); files.publish(name, bytes); own += name
            }
            override fun rename(copy: StoredCopy, name: String) {
                if (failRename) throw IOException("rename"); files.rename(copy, name); own -= copy.name; own += name
            }
            override fun delete(copy: StoredCopy) = files.delete(copy)
        }, { app }, { if (failSnapshot) throw IOException("damaged store") else data }, { now })
        /** What the app does: a copy, and the older ones are only tidied when there is a new one. */
        suspend fun copy(): Boolean { now = now.plusMinutes(1); return copies.make().also { if (it) copies.prune() } }
        suspend fun delete(id: String) { copy(); data = data.without(id) }
        fun earlierVersionWrote(name: String, text: String, modified: Long = 0) {
            File(folder, name).apply { writeText(text); if (modified > 0) setLastModified(modified) }; own += name
        }
        val names get() = files.list().map { it.name }.sorted()
        suspend fun read(name: String) = BackupCodec.decodeBytes(File(folder, name).readBytes()).data
        suspend fun all() = names.map { read(it).ids }
    }

    @Test fun `the name says when the copy was made and sorts by date`() = runTest {
        assertEquals("2026-12-23 18h05m09 respaldo Auto-Gym k7f3.json", CopyName.of(LocalDateTime.parse("2026-12-23T18:05:09.700"), "k7f3"))
        val dates = listOf("2026-02-09T23:59:59", "2026-02-10T00:00:00", "2026-10-01T09:00:00", "2026-10-01T10:00:00", "2027-01-01T00:00:00").map(LocalDateTime::parse)
        val names = dates.map { CopyName.of(it, listOf("zzzz", "2222").random()) }
        assertEquals(names, names.shuffled().sorted())
        assertEquals(dates, names.map(CopyName::time))
        assertEquals(dates[0], CopyName.time("2026-02-09 23h59m59 respaldo Auto-Gym k7f3 (1).json"))
        // What the person exports by hand, and anything else, is not an automatic copy.
        for (other in listOf("auto-gym-respaldo-2026-12-23.json", "2026-13-40 18h05m09 respaldo Auto-Gym k7f3.json", "notas.json"))
            assertTrue(other, CopyName.time(other) == null && !CopyName.isUndated(other))
    }

    @Test fun `a later copy always has a later name`() {
        fun next(now: String, vararg taken: String) = CopyName.next(LocalDateTime.parse(now), taken.toList(), "k7f3").substringBefore(" respaldo")
        fun name(at: String) = CopyName.of(LocalDateTime.parse(at), "k7f3")
        assertEquals("2026-12-23 18h05m09", next("2026-12-23T18:05:09"))
        assertEquals("twice in one second", "2026-12-23 18h05m10", next("2026-12-23T18:05:09.900", name("2026-12-23T18:05:09")))
        assertEquals("the hour that repeats in October", "2026-10-25 02h50m01", next("2026-10-25T02:10:00", name("2026-10-25T02:50:00")))
        assertEquals("a flight to the west", "2026-12-23 22h00m01", next("2026-12-23T14:00:00", name("2026-12-23T22:00:00")))
        assertEquals("a clock that was years ahead is not followed", "2026-12-23 18h05m09", next("2026-12-23T18:05:09", name("2031-01-01T00:00:00")))
    }

    @Test fun `two installs in the same folder never write the same name nor touch each other's files`() = runTest {
        val folder = temporary.newFolder()
        val before = Install(folder); val after = Install(folder)
        before.data = BackupData().with("old"); after.data = BackupData().with("new")
        repeat(7) { i -> before.data = before.data.with("old-$i"); before.copy() }
        val old = before.names
        after.now = before.now.minusMinutes(1)
        after.copy()
        assertEquals(old.size + 1, after.names.size)
        repeat(7) { i -> after.data = after.data.with("new-$i"); after.copy() }
        assertTrue(after.names.containsAll(old))
        assertEquals("each install keeps its own last five", 10, after.names.size)
        assertEquals("one code per install", 2, after.names.map(CopyName::install).distinct().size)
    }

    @Test fun `a copy is made only when something changed since the last one`() = runTest {
        val phone = Install()
        assertFalse("nothing recorded yet", phone.copy())
        phone.data = phone.data.copy(settings = AppSettings(loggingMode = LoggingMode.OVERLAY), workout = WorkoutState(sessionId = "prepared"))
        assertFalse("an empty copy would only be a newer date to restore by mistake", phone.copy())
        assertEquals(AutomaticCopyStatus(checked = true), phone.copies.status.value)

        phone.data = phone.data.with("s1")
        assertTrue(phone.copy())
        val only = phone.names.single()
        assertEquals(phone.data, phone.read(only))
        assertEquals(AutomaticCopyStatus(true, AutomaticCopy(only, phone.now.toInstant().toEpochMilli())), phone.copies.status.value)
        assertFalse(phone.copy()); assertEquals(listOf(only), phone.names)
        assertEquals("the screen still names the copy that has it", only, phone.copies.status.value.last?.name)

        // The last file no longer has what it had, or is gone: it cannot stand for the copy that was promised.
        File(phone.folder, only).apply { writeText(readText().dropLast(20)) }
        assertTrue(phone.copy()); assertEquals(2, phone.names.size)
        File(phone.folder, phone.names.last()).delete()
        assertTrue(phone.copy()); assertEquals(phone.data, phone.read(phone.names.last()))
    }

    @Test fun `closing the review of a workout that was just copied needs no other copy`() = runTest {
        val phone = Install()
        phone.data = BackupData(workout = session("s1")); assertTrue(phone.copy())
        val closed = BackupData(workout = WorkoutState(sessionId = "next")).with("s1")
        phone.data = closed; assertFalse(phone.copy())
        // A correction made in the review is a change.
        phone.data = closed.copy(history = WorkoutHistory(sessions = listOf(session("s1").copy(endedAtMillis = 1_800_000_700_000))))
        assertTrue(phone.copy()); assertEquals(phone.data, phone.read(phone.names.last()))
    }

    @Test fun `the last five copies stay`() = runTest {
        val phone = Install()
        for (i in 1..8) { phone.data = phone.data.with("s$i"); phone.copy(); assertEquals(minOf(i, 5), phone.names.size) }
        assertEquals((4..8).map { n -> (1..n).map { "s$it" } }, phone.all())
    }

    @Test fun `deleting many sessions in a row keeps the copy that had them all`() = runTest {
        val phone = Install()
        for (i in 1..20) phone.data = phone.data.with("s$i")
        phone.copy() // The workout ended.
        val complete = phone.names.single()
        for (i in 1..12) phone.delete("s$i")
        assertEquals("the first one and the last five", 6, phone.names.size)
        assertEquals(complete, phone.names.first())
        assertEquals((1..20).map { "s$it" }, phone.read(complete).ids)
        assertEquals((7..11).map { n -> (n + 1..20).map { "s$it" } }, phone.all().drop(1))
        // Training goes on for weeks and it is still there.
        for (i in 21..40) { phone.data = phone.data.with("s$i"); phone.copy() }
        assertEquals(complete, phone.names.first()); assertEquals(6, phone.names.size)
    }

    @Test fun `the copy from before a damaged history was set aside stays`() = runTest {
        val phone = Install()
        for (i in 1..12) phone.data = phone.data.with("s$i")
        phone.copy()
        val complete = phone.names.single()
        // While it cannot be read there is no new copy, and the ones there are stay.
        phone.failSnapshot = true
        repeat(3) { try { phone.copy(); fail("The copy must fail") } catch (_: IOException) { } }
        assertEquals(listOf(complete), phone.names)
        phone.failSnapshot = false
        // Set aside: the history starts again, and the next copies no longer have the old one.
        phone.data = phone.data.copy(history = WorkoutHistory())
        for (i in 21..40) { phone.data = phone.data.with("s$i"); phone.copy() }
        assertEquals(complete, phone.names.first()); assertEquals(6, phone.names.size)
        assertEquals((1..12).map { "s$it" }, phone.read(complete).ids)
        assertEquals(phone.names.last(), phone.files.list().lastCopy()?.name)
    }

    @Test fun `what was measured between two deletions is kept too`() = runTest {
        val phone = Install()
        for (i in 1..12) phone.data = phone.data.with("s$i")
        phone.delete("s1")
        phone.data = phone.data.copy(measurements = MeasurementLog(measurements = listOf(measurement("m1"))))
        phone.copy(); phone.data = phone.data.copy(measurements = MeasurementLog())
        for (i in 2..10) phone.delete("s$i")
        assertTrue(phone.names.any { "s1" in phone.read(it).ids })
        assertTrue(phone.names.any { phone.read(it).measurements.measurements.isNotEmpty() })
        assertEquals(7, phone.names.size)
    }

    @Test fun `a replaced week stays in its copy although the new one has the same ID`() = runTest {
        val phone = Install()
        phone.data = BackupData(programs = ProgramLibrary(1, listOf(program)))
        phone.copy()
        val week = program.blocks.first().weeks.first()
        val replaced = program.copy(blocks = listOf(program.blocks.first().copy(weeks = listOf(week.copy(name = "Otra semana")) + program.blocks.first().weeks.drop(1))) + program.blocks.drop(1))
        phone.data = phone.data.copy(programs = ProgramLibrary(1, listOf(replaced)))
        for (i in 1..9) { phone.data = phone.data.with("s$i"); phone.copy() }
        assertEquals(6, phone.names.size)
        assertEquals(program, phone.read(phone.names.first()).programs.programs.single())
    }

    @Test fun `there are never more than eight copies`() = runTest {
        val phone = Install()
        // The worst case: every copy has something that no other one has.
        for (i in 1..15) { phone.data = BackupData().with("only-$i"); phone.copy(); assertTrue(phone.names.size <= 8) }
        assertEquals((8..15).map { listOf("only-$it") }, phone.all())
    }

    @Test fun `without a new verified copy nothing is removed and the failure is told`() = runTest {
        val phone = Install()
        for (i in 1..5) { phone.data = phone.data.with("s$i"); phone.copy() }
        val good = phone.names; val last = phone.copies.status.value.last
        phone.data = phone.data.with("s6")
        suspend fun fails() {
            try { phone.copy(); fail("The copy must fail") } catch (_: IOException) { }
            assertEquals(good, phone.names)
            assertEquals(last, phone.copies.status.value.last)
            assertTrue(phone.copies.status.value.error!!.startsWith("La última copia automática falló."))
        }
        phone.failSnapshot = true; fails(); phone.failSnapshot = false
        phone.failPublish = true; fails(); phone.failPublish = false
        phone.failList = true; fails(); phone.failList = false
        phone.copy()
        assertNull(phone.copies.status.value.error)
        assertEquals(5, phone.names.size); assertEquals(phone.data, phone.read(phone.names.last()))
    }

    @Test fun `a folder that cannot be read is not shown as having no copies`() = runTest {
        val phone = Install()
        phone.failList = true; phone.copies.refresh()
        assertFalse(phone.copies.status.value.checked); assertNotNull(phone.copies.status.value.error)
        phone.failList = false; phone.copies.refresh()
        assertEquals(AutomaticCopyStatus(checked = true), phone.copies.status.value)
    }

    @Test fun `the files without a date get the one of their content and none is lost`() = runTest {
        val phone = Install()
        fun at(day: Int) = LocalDateTime.of(2026, 11, day, 8, 0, 0).atZone(madrid).toInstant()
        phone.earlierVersionWrote("auto-gym-respaldo-automatico.json", BackupCodec.encode(BackupData().with("s1"), at(3), app))
        phone.earlierVersionWrote("auto-gym-respaldo-automatico (1).json", BackupCodec.encode(BackupData().with("s2"), at(2), app))
        phone.earlierVersionWrote("auto-gym-respaldo-automatico-0b9d.json", BackupCodec.encode(BackupData().with("s3"), at(3), app))
        phone.earlierVersionWrote("auto-gym-respaldo-automatico (2).json", "{ damaged", modified = at(1).toEpochMilli())
        val stranger = File(phone.folder, "auto-gym-respaldo-automatico (3).json").apply { writeText("of another install") }

        phone.failRename = true; phone.copies.refresh()
        assertEquals("a file that cannot be renamed stays as it was", 5, phone.names.size)
        assertNull(phone.copies.status.value.last)
        phone.failRename = false; phone.copies.refresh()

        assertEquals("of another install", stranger.readText())
        val dated = phone.names - stranger.name
        assertEquals(listOf("2026-11-01 08h00m00", "2026-11-02 08h00m00", "2026-11-03 08h00m00", "2026-11-03 08h00m01"),
            dated.map { it.substringBefore(" respaldo") })
        assertEquals(1, dated.map(CopyName::install).distinct().size)
        assertEquals(dated.last(), phone.copies.status.value.last?.name)
        assertEquals(setOf(listOf("s1"), listOf("s2"), listOf("s3")), dated.drop(1).map { phone.read(it).ids }.toSet())
        // From here on they are copies like the others.
        phone.data = BackupData().with("s4"); phone.copy()
        assertEquals(dated.size + 2, phone.names.size)
    }

    @Test fun `a file already at the new name is never replaced`() {
        val folder = temporary.newFolder(); val files = FolderCopyStorage { folder }
        files.publish("a.json", "first".encodeToByteArray())
        assertThrows(IOException::class.java) { files.publish("a.json", "second".encodeToByteArray()) }
        files.publish("b.json", "other".encodeToByteArray())
        assertThrows(IOException::class.java) { files.rename(files.list().single { it.name == "b.json" }, "a.json") }
        assertEquals(mapOf("a.json" to "first", "b.json" to "other"), folder.listFiles()!!.associate { it.name to it.readText() })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `an action goes on with its copy and asks the person when it fails`() = runTest {
        var broken: Exception? = null; var made = 0
        val guard = CopyGuard { broken?.let { throw it }; made++ }
        assertTrue(guard.allows(CopiedAction.DeleteSession)); assertEquals(1, made); assertNull(guard.failed.value)

        broken = IOException("ENOSPC")
        for (goOn in listOf(false, true)) {
            val action = async { guard.allows(CopiedAction.DeletePlan) }
            runCurrent()
            assertEquals(FailedCopy(CopiedAction.DeletePlan, "Revisa si queda espacio en el teléfono."), guard.failed.value)
            assertTrue("it waits for the answer", action.isActive)
            guard.answer(goOn)
            assertEquals(goOn, action.await()); assertNull(guard.failed.value)
        }
        broken = BackupException("No se puede leer la sesión actual.")
        val left = launch { guard.allows(CopiedAction.Restore) }
        runCurrent()
        assertEquals("No se puede leer la sesión actual.", guard.failed.value?.hint)
        left.cancel(); runCurrent()
        assertNull("closing the screen withdraws the question", guard.failed.value)
        broken = null
        assertTrue(guard.allows(CopiedAction.Restore))
    }
}
