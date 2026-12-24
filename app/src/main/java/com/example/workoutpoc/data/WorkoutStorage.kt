package com.example.workoutpoc.data

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import com.example.workoutpoc.domain.Phase
import com.example.workoutpoc.domain.PlannedSet
import com.example.workoutpoc.domain.SetStatus
import com.example.workoutpoc.domain.SetValues
import com.example.workoutpoc.domain.MAX_NOTE_LENGTH
import com.example.workoutpoc.domain.MAX_SET_REVISIONS
import com.example.workoutpoc.domain.MAX_WEEK_ATTEMPTS
import com.example.workoutpoc.domain.WeightUnit
import com.example.workoutpoc.domain.WorkoutState
import com.example.workoutpoc.domain.currentCardio
import com.example.workoutpoc.domain.inProgress
import com.example.workoutpoc.domain.nextCardio
import com.example.workoutpoc.domain.realUnit
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

interface WorkoutStorage {
    /** The document behind it, when there is one. */
    val store: DataStore<*>? get() = null
    suspend fun read(): WorkoutState
    suspend fun write(state: WorkoutState)
}

/** Atomic DataStore snapshot; the repository publishes only after a successful write. */
class DataStoreWorkoutStorage(override val store: DataStore<WorkoutState>) : WorkoutStorage {
    override suspend fun read(): WorkoutState = store.data.first()
    override suspend fun write(state: WorkoutState) { store.updateData { state } }
}

fun WorkoutState.activePlan(): List<PlannedSet> = if (source == null) DemoWorkout.sets else plan

/** Invariants shared by the live snapshot and archived sessions. Throws IllegalArgumentException. */
object WorkoutValidation {
    fun validate(s: WorkoutState) {
        val plan = s.activePlan()
        require(plan.size <= 1000)
        plan.forEach { p ->
            require(p.exercise.isNotBlank() && p.exercise.length <= 200 && p.total >= 1 && p.number >= 1 && (p.extra || p.number <= p.total))
            require(p.weightStepTenths > 0 && p.maxWeightTenths in 0..1_000_000 && p.weightTenths in 0..p.maxWeightTenths)
            require(p.maxReps in 1..1000 && p.reps in 0..p.maxReps && (p.rir == null || p.rir in 0..4))
            require(p.restSeconds in 0..86400)
            require(!p.extra || (p.prescriptionId == null && !p.loadPrescribed))
            require(!p.warmup || p.extra)
        }
        require(if (s.source == null) s.plan.isEmpty() && s.cardioPlan.isEmpty() else plan.isNotEmpty() || s.cardioPlan.isNotEmpty())
        require(s.source == null || s.source.attempt in 1..MAX_WEEK_ATTEMPTS)
        require(s.index in 0..if (s.phase == Phase.ActiveCardio) plan.size else plan.lastIndex.coerceAtLeast(0))
        require((s.phase != Phase.ActiveSet && s.phase != Phase.Resting) || s.index in plan.indices)
        if (s.phase != Phase.ActiveCardio) plan.getOrNull(s.index)?.let { values(s.values, it, allowZeroReps = true) }
        val cardioIds = s.cardioPlan.map { it.stepId }
        require(cardioIds.size <= 100 && cardioIds.distinct().size == cardioIds.size)
        val strengthIds = plan.mapNotNull { it.prescriptionId }.toSet()
        require(s.cardioPlan.all { step ->
            step.stepId.matches(Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) && step.stepId !in strengthIds &&
                step.modality.isNotBlank() && step.modality == step.modality.trim() && step.modality.length <= 200 &&
                step.plannedSeconds in 1..604_800 && (step.beforeSetId == null || step.beforeSetId in strengthIds)
        })
        require((s.phase == Phase.ActiveCardio) == (s.cardioRun != null))
        require(s.cardioRun == null || (s.cardioRun.pausedMillis >= 0 && s.currentCardio != null &&
            s.currentCardio == s.nextCardio(plan, s.index)))
        require(s.records.map { it.index } == (0 until s.records.size).toList())
        require(s.records.size <= plan.size)
        // Machine waits (requirement 8): at most one open at a time, a rest wait names its rest, and spans are ordered.
        require(s.machineWaits.size <= 500 && s.machineWaits.count { it.endedAtMillis == null && !it.cancelled } <= 1)
        require(s.machineWaits.all { w ->
            (w.origin == com.example.workoutpoc.domain.WaitOrigin.EXERCISE || w.restSegmentId != null) &&
                w.pausedMillis >= 0 && (w.measuredMillis == null || w.measuredMillis >= 0) &&
                (w.pending == null || w.startedAtMillis == null) &&
                (w.endedAtMillis == null || w.startedAtMillis != null || w.cancelled)
        })
        require(s.machineWaits.count { it.pending != null } <= 1)
        s.records.forEach { r ->
            values(r.values, plan[r.index], allowZeroReps = r.status == SetStatus.SKIPPED, unit = r.realUnit(plan[r.index].unit))
            require(r.prescriptionId == plan[r.index].prescriptionId)
            require(r.notes == null || (r.notes.isNotBlank() && r.notes.length <= MAX_NOTE_LENGTH))
            // Deviations exist only for planned sessions; the legacy demo shape stays exportable.
            require(s.source != null || (r.status == SetStatus.COMPLETED && r.notes == null && r.editedAtMillis == null && r.revisions.isEmpty()))
            require(r.revisions.size <= MAX_SET_REVISIONS && (r.revisions.isEmpty() || r.editedAtMillis == r.revisions.last().replacedAtMillis))
            require(r.revisions.zipWithNext().all { (a, b) -> a.replacedAtMillis <= b.replacedAtMillis })
            r.revisions.forEach { v ->
                values(v.values, plan[r.index], allowZeroReps = v.status == SetStatus.SKIPPED, unit = v.realUnit(plan[r.index].unit))
                require(v.notes == null || (v.notes.isNotBlank() && v.notes.length <= MAX_NOTE_LENGTH))
            }
        }
        require((s.phase == Phase.Resting) == (s.rest != null))
        require(s.paused == null || s.phase.inProgress)
        require(s.pausedMillis >= 0)
        require(s.timing == null || (s.source != null && (s.timing.open != null) == s.phase.inProgress &&
            s.timing.segments.all { it.durationMillis >= 0 }))
        require(s.previousWorkSets.size <= 1000 && (s.source != null || s.previousWorkSets.isEmpty()))
        require(s.previousWorkSets.values.all { it.weightTenths in 0..1_000_000 && it.reps in 1..1000 &&
            (it.rir == null || it.rir in 0..4) })
        require(s.cardio.size <= 100 && s.cardio.map { it.id }.distinct().size == s.cardio.size)
        require(s.cardio.count { it.plannedCardioId == null } + s.cardioPlan.size <= 100)
        val recordedCardioIds = s.cardio.mapNotNull { it.plannedCardioId }
        require(recordedCardioIds.distinct().size == recordedCardioIds.size && cardioIds.containsAll(recordedCardioIds))
        s.cardio.forEach { c ->
            try { com.example.workoutpoc.domain.validateCardio(c) }
            catch (e: com.example.workoutpoc.domain.WorkoutEditException) { throw IllegalArgumentException(e.message) }
            require(c.modality == c.modality.trim() && (c.notes == null || c.notes.isNotBlank()))
        }
        // Pauses, cardio and warm-ups exist only for planned sessions; the legacy demo shape stays exportable.
        require(s.source != null || (s.cardio.isEmpty() && s.paused == null && s.pausedMillis == 0L))
    }
    private fun values(v: SetValues, p: PlannedSet, allowZeroReps: Boolean, unit: WeightUnit = p.unit) {
        require(v.weightTenths in 0..p.maxTenthsIn(unit))
        require(v.reps in (if (allowZeroReps) 0 else 1)..p.maxReps)
        require(v.rir == null || v.rir in 0..4)
    }
}

object WorkoutSerializer : Serializer<WorkoutState> {
    internal val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    override val defaultValue: WorkoutState = WorkoutState()
    override suspend fun readFrom(input: InputStream): WorkoutState = try {
        json.decodeFromString<WorkoutState>(input.readBytes().decodeToString()).also(WorkoutValidation::validate)
    } catch (e: SerializationException) { throw CorruptionException("Sesión ilegible", e) }
      catch (e: IllegalArgumentException) { throw CorruptionException("Sesión inválida", e) }

    override suspend fun writeTo(t: WorkoutState, output: OutputStream) {
        output.write(json.encodeToString(t).encodeToByteArray())
    }
}

/** Finished or replaced sessions, newest last. Identity is the session ID; archiving is idempotent. */
@Serializable
data class WorkoutHistory(val schemaVersion: Int = 1, val sessions: List<WorkoutState> = emptyList())

interface SessionHistory {
    /** The document behind it, when there is one. */
    val store: DataStore<*>? get() = null
    suspend fun read(): WorkoutHistory
    /** Returns false when the session was already archived. */
    suspend fun archive(session: WorkoutState): Boolean
    /** Replaces the whole archive with a restored backup. An unreadable current archive is never overwritten. */
    suspend fun replace(history: WorkoutHistory)
}

class MemorySessionHistory : SessionHistory {
    private var history = WorkoutHistory()
    override suspend fun read() = history
    override suspend fun archive(session: WorkoutState): Boolean {
        if (history.sessions.any { it.sessionId == session.sessionId }) return false
        history = history.copy(sessions = history.sessions + session); return true
    }
    override suspend fun replace(history: WorkoutHistory) { WorkoutHistorySerializer.validate(history); this.history = history }
}

class DataStoreSessionHistory(override val store: DataStore<WorkoutHistory>) : SessionHistory {
    override suspend fun read(): WorkoutHistory = store.data.first()
    override suspend fun archive(session: WorkoutState): Boolean {
        WorkoutValidation.validate(session)
        var added = false
        store.updateData { current ->
            if (current.sessions.any { it.sessionId == session.sessionId }) current
            else current.copy(sessions = current.sessions + session).also { added = true }
        }
        return added
    }
    // updateData reads the current file first, so a corrupt or future-version archive fails here instead of being replaced.
    override suspend fun replace(history: WorkoutHistory) {
        WorkoutHistorySerializer.validate(history)
        store.updateData { history }
    }
}

object WorkoutHistorySerializer : Serializer<WorkoutHistory> {
    override val defaultValue = WorkoutHistory()
    /** Throws IllegalArgumentException. */
    fun validate(h: WorkoutHistory) {
        require(h.schemaVersion == 1)
        require(h.sessions.map { it.sessionId }.distinct().size == h.sessions.size)
        h.sessions.forEach(WorkoutValidation::validate)
    }
    override suspend fun readFrom(input: InputStream): WorkoutHistory = try {
        WorkoutSerializer.json.decodeFromString<WorkoutHistory>(input.readBytes().decodeToString()).also(::validate)
    } catch (e: SerializationException) { throw CorruptionException("Historial ilegible. Se conserva sin reemplazar.", e) }
      catch (e: IllegalArgumentException) { throw CorruptionException("Historial inválido. Se conserva sin reemplazar.", e) }
    override suspend fun writeTo(t: WorkoutHistory, output: OutputStream) {
        output.write(WorkoutSerializer.json.encodeToString(t).encodeToByteArray())
    }
}
