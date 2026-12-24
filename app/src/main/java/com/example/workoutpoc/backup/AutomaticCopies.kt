package com.example.workoutpoc.backup

import com.example.workoutpoc.domain.Phase
import com.example.workoutpoc.domain.WorkoutState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A published copy that this install owns. [modifiedMillis] is when its content was written; [key] finds it in its storage. */
internal data class StoredCopy(val name: String, val modifiedMillis: Long, val key: Any = name)

/** The folder of the automatic copies. It lists only files this app owns, so no other file can be renamed or removed. */
internal interface CopyStorage {
    fun list(): List<StoredCopy>
    fun read(copy: StoredCopy): ByteArray
    /** Publishes [bytes] as [name] only after reading them back. When that fails it throws and leaves no file. */
    fun publish(name: String, bytes: ByteArray)
    fun rename(copy: StoredCopy, name: String)
    fun delete(copy: StoredCopy)
}

/**
 * `2026-12-23 18h05m09 respaldo Auto-Gym k7f3.json`: the local date and time of the copy, so that the order by name is the
 * order in time, and four characters of the install that made it, so that two installs never write the same name. The date
 * goes first because Android's file picker opens as a grid that cuts a name after some 13 characters.
 */
internal object CopyName {
    private const val WHAT = "respaldo Auto-Gym"
    private const val INSTALL_CHARACTERS = "abcdefghjkmnpqrstuvwxyz23456789"
    /** The farthest a trip or a clock change can move the local time back. A later date than that was a wrong clock. */
    private val LARGEST_SHIFT = Duration.ofHours(26)
    private val stamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH'h'mm'm'ss", Locale.ROOT)
    // Android adds " (1)" to a name that another file already has.
    private val pattern = Regex("""(\d{4}-\d{2}-\d{2} \d{2}h\d{2}m\d{2}) $WHAT ([a-z0-9]{4})(?: \(\d+\))?\.json""")

    fun newInstall(): String = String(CharArray(4) { INSTALL_CHARACTERS.random() })
    fun of(at: LocalDateTime, install: String) = "${stamp.format(at)} $WHAT $install.json"
    fun time(name: String): LocalDateTime? = pattern.matchEntire(name)?.let {
        try { LocalDateTime.parse(it.groupValues[1], stamp) } catch (_: DateTimeParseException) { null }
    }
    fun install(name: String): String? = pattern.matchEntire(name)?.groupValues?.get(2)
    /** The single file of earlier versions, with its provisional names and the ones Android numbered. */
    fun isUndated(name: String) = name.startsWith("auto-gym-respaldo-automatico") && name.endsWith(".json")

    /** The name of a copy made at [now]. It is always later than the ones in [taken], also after a trip or a clock change. */
    fun next(now: LocalDateTime, taken: Collection<String>, install: String): String {
        val last = taken.mapNotNull(::time).maxOrNull()
        val moved = last != null && !now.truncatedTo(ChronoUnit.SECONDS).isAfter(last) && last.isBefore(now.plus(LARGEST_SHIFT))
        return free(if (moved) last!!.plusSeconds(1) else now, taken, install)
    }

    fun free(at: LocalDateTime, taken: Collection<String>, install: String): String =
        generateSequence(at.truncatedTo(ChronoUnit.SECONDS)) { it.plusSeconds(1) }.map { of(it, install) }.first { it !in taken }
}

/**
 * The last [RECENT] copies always stay. An older one stays too, up to [OLDER], while it holds something that no newer copy
 * has: in a row of deletions that is the copy from before the first one, whose content the others only have in part.
 */
internal object CopyRetention {
    const val RECENT = 5
    const val OLDER = 3

    /** Which of [copies], oldest first, can be removed. [records] says what a copy holds, or null when it cannot be read. */
    suspend fun expired(copies: List<String>, records: suspend (String) -> Set<String>?): List<String> {
        val older = copies.dropLast(RECENT)
        if (older.isEmpty()) return emptyList()
        val held = copies.takeLast(RECENT).flatMap { records(it).orEmpty() }.toMutableSet()
        // Oldest first: the first of a row of deletions has what the next ones have, never the other way round.
        val unique = older.filter { copy -> records(copy)?.let(held::addAll) ?: true }
        return older - unique.takeLast(OLDER).toSet()
    }
}

/**
 * What the person would miss from a copy, one key each: recorded sessions with their comments, saved weeks, plans and body
 * measurements. A correction keeps its key. Keys are comparable only within one run of the app.
 */
internal fun BackupData.records(): Set<String> = buildSet {
    (history.sessions + workout).filter { it.hasRecords }.forEach { add("session ${it.sessionId}") }
    comments.comments.forEach { add("comment ${it.id}") }
    // A week is replaced under its own ID, so its content is part of the key.
    for (p in programs.programs) for (b in p.blocks) for (w in b.weeks) add("week ${p.id} ${w.id} ${w.hashCode()}")
    (planOutlines.active + planOutlines.replaced + planOutlines.inactive).forEach { add("plan ${it.programId} ${it.id} ${it.version}") }
    measurements.measurements.forEach { add("measurement ${it.id}") }
}

private val WorkoutState.hasRecords get() = startedAtMillis != null || records.isNotEmpty() || cardio.isNotEmpty()

/** Nothing recorded, planned or answered: a copy of it would only be a later date on an empty file. */
private val BackupData.isEmpty get() = !settled().hasUserData

/** Closing the review of a finished session only moves it to the history, and loading a day records nothing. */
private fun BackupData.settled() = when {
    !workout.hasRecords -> copy(workout = WorkoutState())
    workout.phase != Phase.Completed || history.sessions.any { it.sessionId == workout.sessionId } -> this
    else -> copy(workout = WorkoutState(), history = history.copy(sessions = history.sessions + workout))
}

/** What is known about the automatic copies of this install. */
data class AutomaticCopyStatus(
    /** The folder has been read. Until then nothing can be said about the last copy. */
    val checked: Boolean = false,
    /** The latest copy that exists; null when this install has made none. */
    val last: AutomaticCopy? = null,
    /** Why the last attempt left no copy, until one succeeds. */
    val error: String? = null
)
data class AutomaticCopy(val name: String, val madeAtMillis: Long)

/**
 * The automatic copies of the full backup: when one is needed, how it is called and which older ones can go. Everything is
 * read from the folder itself, so a file the person deleted is never taken for a copy that exists.
 */
internal class AutomaticCopies(
    private val storage: CopyStorage, private val app: () -> BackupApp, private val snapshot: suspend () -> BackupData,
    private val clock: () -> ZonedDateTime = ZonedDateTime::now, private val log: (String, Exception) -> Unit = { _, _ -> }
) {
    private val lock = Mutex()
    private val mutableStatus = MutableStateFlow(AutomaticCopyStatus())
    val status = mutableStatus.asStateFlow()
    /** What each copy holds, by name: a published copy never changes. */
    private val held = mutableMapOf<String, Set<String>?>()
    private val newInstall by lazy(CopyName::newInstall)

    /**
     * Leaves a verified copy of the current data in the folder, or throws. Returns false when no file was needed: the last
     * copy already holds the same data, or there is none to lose. Nothing is removed here; see [prune].
     */
    suspend fun make(): Boolean = lock.withLock {
        try {
            val data = snapshot()
            val copies = dated()
            val last = copies.lastOrNull()
            if (data.isEmpty) { report(last); return false }
            val now = clock()
            val text = BackupCodec.encode(data, now.toInstant(), app())
            if (last != null && holds(last, data, text)) { report(last); return false }
            val name = CopyName.next(now.toLocalDateTime(), copies.map { it.name }, installOf(copies))
            storage.publish(name, text.encodeToByteArray())
            held[name] = data.records()
            report(StoredCopy(name, now.toInstant().toEpochMilli()))
            true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            mutableStatus.value = mutableStatus.value.run { copy(error = if (last == null) FAILED else "$FAILED Las anteriores se conservan.") }
            throw e
        }
    }

    /** Removes what [CopyRetention] no longer keeps. Only called once a newer copy is published and verified. */
    suspend fun prune() {
        // With a long history each one takes a while to read: a copy somebody waits for gets its turn in between.
        val unread = lock.withLock { dated().takeIf { it.size > CopyRetention.RECENT }.orEmpty() }
        for (copy in unread) lock.withLock { recordsIn(copy) }
        lock.withLock {
            val copies = dated().associateBy { it.name }
            for (name in CopyRetention.expired(copies.keys.toList(), { recordsIn(copies.getValue(it)) })) {
                storage.delete(copies.getValue(name))
                held -= name
            }
        }
    }

    /** Reads which copy is the last one, for the backup screen. */
    suspend fun refresh() = lock.withLock {
        try { report(dated().lastOrNull(), mutableStatus.value.error.takeIf { it != UNREADABLE }) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { log("No se pudo leer la carpeta de copias", e); report(null, UNREADABLE, checked = false) }
    }

    private fun report(last: StoredCopy?, error: String? = null, checked: Boolean = true) {
        mutableStatus.value = AutomaticCopyStatus(checked, last?.let { AutomaticCopy(it.name, it.modifiedMillis) }, error)
    }

    /** The copies of this install by date, oldest first, once the files of earlier versions have theirs. */
    private fun dated(): List<StoredCopy> {
        val files = storage.list()
        val undated = files.filter { CopyName.isUndated(it.name) }
        if (undated.isEmpty()) return files.byDate()
        val names = files.map { it.name }.toMutableSet()
        val install = installOf(files)
        val zone = clock().zone
        for (old in undated) try {
            val name = CopyName.free(writtenAt(old).atZone(zone).toLocalDateTime(), names, install)
            storage.rename(old, name)
            names += name
        } catch (e: Exception) { log("Un respaldo anterior conserva su nombre sin fecha", e) } // It is still a copy: the next one tries again.
        return storage.list().byDate()
    }
    private fun List<StoredCopy>.byDate() = filter { CopyName.time(it.name) != null }.sortedBy { it.name }

    private fun installOf(copies: List<StoredCopy>) = copies.firstNotNullOfOrNull { CopyName.install(it.name) } ?: newInstall

    private fun writtenAt(copy: StoredCopy): Instant = try {
        Instant.parse(CREATED_AT.find(storage.read(copy).decodeToString())!!.groupValues[1])
    } catch (_: Exception) { Instant.ofEpochMilli(copy.modifiedMillis) }

    /** Whether [copy] still has, whole and readable, what [text] would save: [data]. */
    private suspend fun holds(copy: StoredCopy, data: BackupData, text: String): Boolean = try {
        val saved = storage.read(copy).decodeToString()
        saved.content() == text.content() ||
            held[copy.name].let { it == null || it == data.records() } && BackupCodec.decode(saved).data.settled() == data.settled()
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { log("No se pudo releer la última copia", e); false }

    private suspend fun recordsIn(copy: StoredCopy): Set<String>? = held.getOrPut(copy.name) {
        try { BackupCodec.decodeBytes(storage.read(copy)).data.records() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { log("No se pudo leer la copia ${copy.name}", e); null }
    }

    /** The envelope from its checksum on, as [BackupCodec] writes it: after the date and the app version. */
    private fun String.content() = substring(indexOf("\"sha256\":").also { require(it > 0) })

    private companion object {
        val CREATED_AT = Regex(""""createdAt":"([^"]+)"""")
        const val UNREADABLE = "No se pudo leer la carpeta de las copias automáticas."
        const val FAILED = "La última copia automática falló. Puedes exportar una desde aquí."
    }
}
