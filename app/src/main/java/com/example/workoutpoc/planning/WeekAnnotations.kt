package com.example.workoutpoc.planning

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import com.example.workoutpoc.domain.MAX_WEEK_ATTEMPTS
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

@Serializable data class WeekRef(val programId: String, val weekId: String)
/** A planned day of one attempt at its week, from 1. */
@Serializable data class DayRef(val programId: String, val weekId: String, val dayId: String, val attempt: Int = 1)

/**
 * A saved week the user decided to train again (docs/REPEAT_WEEK.md). [attempts] counts all of them, the first included, so
 * it is at least 2; the last one is current. Sessions and marks say which attempt they belong to.
 */
@Serializable data class WeekRepeat(val programId: String, val weekId: String, val attempts: Int)

/** Configurable weekly targets; null means no goal set. Never defaulted to a value the user did not choose. */
@Serializable data class Goals(val sessionsPerWeek: Int? = null, val cardioMinutesPerWeek: Int? = null) {
    fun validate() {
        require(sessionsPerWeek == null || sessionsPerWeek in 1..14) { "Sesiones por semana entre 1 y 14." }
        require(cardioMinutesPerWeek == null || cardioMinutesPerWeek in 1..3000) { "Minutos de cardio entre 1 y 3000." }
    }
}

/**
 * Local, user-declared context for saved weeks. Program v1 has no deload field, and deloads are never inferred
 * from names or loads: a week is a deload only when the user marks it.
 */
@Serializable data class WeekAnnotations(
    val schemaVersion: Int = 1, val deloads: List<WeekRef> = emptyList(),
    /** Planned days the user explicitly declared as not performed (distinct from simply having no record). */
    val notPerformed: List<DayRef> = emptyList(),
    val goals: Goals = Goals(),
    /** Repeated weeks, one entry each; a week without one has a single attempt. */
    val repeats: List<WeekRepeat> = emptyList()
) {
    fun isDeload(programId: String?, weekId: String?) = programId != null && weekId != null && WeekRef(programId, weekId) in deloads
    fun isNotPerformed(programId: String, weekId: String, dayId: String, attempt: Int = 1) = DayRef(programId, weekId, dayId, attempt) in notPerformed
    fun attempts(programId: String, weekId: String): Int = repeats.find { it.programId == programId && it.weekId == weekId }?.attempts ?: 1
}

object WeekAnnotationsSerializer : Serializer<WeekAnnotations> {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    override val defaultValue = WeekAnnotations()
    fun validate(a: WeekAnnotations) {
        require(a.schemaVersion == 1) { "Versión no compatible." }
        require(a.deloads.distinct().size == a.deloads.size) { "Semanas duplicadas." }
        val id = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        require(a.deloads.all { it.programId.matches(id) && it.weekId.matches(id) }) { "Identificador no válido." }
        require(a.notPerformed.distinct().size == a.notPerformed.size) { "Días duplicados." }
        require(a.notPerformed.all { it.programId.matches(id) && it.weekId.matches(id) && it.dayId.matches(id) }) { "Identificador no válido." }
        require(a.repeats.distinctBy { it.programId to it.weekId }.size == a.repeats.size) { "Semanas repetidas duplicadas." }
        require(a.repeats.all { it.programId.matches(id) && it.weekId.matches(id) }) { "Identificador no válido." }
        require(a.repeats.all { it.attempts in 2..MAX_WEEK_ATTEMPTS } && a.notPerformed.all { it.attempt in 1..MAX_WEEK_ATTEMPTS }) { "Intento no válido." }
        a.goals.validate()
    }
    override suspend fun readFrom(input: InputStream): WeekAnnotations = try {
        json.decodeFromString<WeekAnnotations>(input.readBytes().decodeToString()).also(::validate)
    } catch (e: SerializationException) { throw CorruptionException("Anotaciones ilegibles. Se conservan sin reemplazar.", e) }
      catch (e: IllegalArgumentException) { throw CorruptionException("Anotaciones inválidas. Se conservan sin reemplazar.", e) }
    override suspend fun writeTo(t: WeekAnnotations, output: OutputStream) { validate(t); output.write(json.encodeToString(t).encodeToByteArray()) }
}

class WeekAnnotationRepository(private val store: DataStore<WeekAnnotations>) {
    suspend fun setNotPerformed(day: DayRef, value: Boolean) = setNotPerformed(listOf(day), value)
    /** Marks or unmarks several days in one write, so a week is closed (or reopened) whole or not at all. */
    suspend fun setNotPerformed(days: List<DayRef>, value: Boolean) = mutex.withLock {
        mutable.value = store.updateData { a ->
            a.copy(notPerformed = if (value) (a.notPerformed + days).distinct() else a.notPerformed - days.toSet())
        }
    }
    /**
     * Leaves a week with [attempts] attempts: one more opens a repeat, one less cancels it. The marks of an attempt that no
     * longer exists go in the same write.
     */
    suspend fun setAttempts(programId: String, weekId: String, attempts: Int) = mutex.withLock {
        require(attempts in 1..MAX_WEEK_ATTEMPTS) { "Una semana admite hasta $MAX_WEEK_ATTEMPTS intentos." }
        mutable.value = store.updateData { a ->
            a.copy(repeats = a.repeats.filterNot { it.programId == programId && it.weekId == weekId } +
                    listOfNotNull(WeekRepeat(programId, weekId, attempts).takeIf { attempts > 1 }),
                notPerformed = a.notPerformed.filterNot { it.programId == programId && it.weekId == weekId && it.attempt > attempts })
        }
    }
    /** Forgets what was declared about how a week was trained: its marks and its repeats. Returns them for [restoreWeek]. */
    suspend fun clearWeek(programId: String, weekId: String): WeekAnnotations = mutex.withLock {
        val current = store.data.first()
        val (marks, otherMarks) = current.notPerformed.partition { it.programId == programId && it.weekId == weekId }
        val (repeats, otherRepeats) = current.repeats.partition { it.programId == programId && it.weekId == weekId }
        if (marks.isNotEmpty() || repeats.isNotEmpty()) replaceAllLocked(current.copy(notPerformed = otherMarks, repeats = otherRepeats))
        WeekAnnotations(notPerformed = marks, repeats = repeats)
    }
    /** Puts back what [clearWeek] returned. */
    suspend fun restoreWeek(cleared: WeekAnnotations) = mutex.withLock {
        mutable.value = store.updateData { a ->
            a.copy(notPerformed = (a.notPerformed + cleared.notPerformed).distinct(), repeats = (a.repeats + cleared.repeats).distinctBy { it.programId to it.weekId })
        }
    }
    suspend fun setGoals(goals: Goals) = mutex.withLock {
        goals.validate()
        mutable.value = store.updateData { it.copy(goals = goals) }
    }
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(WeekAnnotations())
    val annotations = mutable.asStateFlow()
    suspend fun restore() = mutex.withLock { mutable.value = store.data.first() }
    /** Replaces the whole store with a restored backup (see docs/FULL_BACKUP.md). The serializer validates it. */
    suspend fun replaceAll(annotations: WeekAnnotations) = mutex.withLock { replaceAllLocked(annotations) }
    private suspend fun replaceAllLocked(annotations: WeekAnnotations) { WeekAnnotationsSerializer.validate(annotations); mutable.value = store.updateData { annotations } }
    internal val backupStore get() = com.example.workoutpoc.backup.BackupStore(mutex, { it.copy(weekAnnotations = store.data.first()) }, store,
        reload = { mutable.value = store.data.first() }) { replaceAllLocked(it.weekAnnotations) }
    /** Returns the total of removed annotations: deloads, not-performed marks and repeats. */
    suspend fun removeProgram(programId: String): Int = mutex.withLock {
        val current = store.data.first()
        val deloads = current.deloads.filterNot { it.programId == programId }
        val notPerformed = current.notPerformed.filterNot { it.programId == programId }
        val repeats = current.repeats.filterNot { it.programId == programId }
        val removed = current.deloads.size - deloads.size + current.notPerformed.size - notPerformed.size + current.repeats.size - repeats.size
        if (removed > 0) replaceAllLocked(current.copy(deloads = deloads, notPerformed = notPerformed, repeats = repeats))
        removed
    }

    suspend fun setDeload(programId: String, weekId: String, deload: Boolean) = mutex.withLock {
        val ref = WeekRef(programId, weekId)
        mutable.value = store.updateData { a ->
            if (deload == (ref in a.deloads)) a
            else a.copy(deloads = if (deload) a.deloads + ref else a.deloads - ref)
        }
    }
}
