package com.example.workoutpoc.data

import com.example.workoutpoc.backup.BackupStore
import com.example.workoutpoc.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext

enum class LoadResult { LOADED, SESSION_IN_PROGRESS }

/**
 * Serializes restore, timer ticks and UI commands under the same lock.
 *
 * The session and the history are two documents, and each is of use without the other: recording goes on with a damaged
 * history, and a readable history is shown next to a damaged session. Whatever joins them (loading another day, deleting, cardio
 * of a day already trained) needs both, and fails without changing anything.
 */
class WorkoutRepository(
    private val storage: WorkoutStorage,
    private val clock: () -> ClockSnapshot,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val history: SessionHistory = MemorySessionHistory(),
    private val onWorkoutFinished: () -> Unit = {},
) {
    private val reducer = WorkoutReducer(DemoWorkout.sets)
    private val mutex = Mutex()
    private var historyLoaded: Boolean = false
    private var historyTried: Boolean = false
    private val mutableState = MutableStateFlow(WorkoutState())
    val state: StateFlow<WorkoutState> = mutableState.asStateFlow()
    private val mutableReady = MutableStateFlow(false)
    /** [state] is the stored session, not the empty one it has until that was read. */
    val ready: StateFlow<Boolean> = mutableReady.asStateFlow()
    private val mutableHistory = MutableStateFlow(WorkoutHistory())
    val archived: StateFlow<WorkoutHistory> = mutableHistory.asStateFlow()

    suspend fun restore(): Unit = mutex.withLock { loadLocked() }

    /** Loads what can be read, for screens that show each half on its own. [DataHealth] says what is missing. */
    suspend fun restoreReadable(): Unit = mutex.withLock {
        try { loadHistoryLocked() } catch (_: UnreadableDataException) { }
        try { loadSessionLocked() } catch (_: UnreadableDataException) { }
    }

    private suspend fun loadLocked() {
        val failure = try { loadHistoryLocked(); null } catch (e: CancellationException) { throw e } catch (e: Exception) { e }
        loadSessionLocked()
        failure?.let { throw it }
    }

    /** For commands on the session alone. A history that cannot be read is tried once, not again with every set. */
    private suspend fun loadForSessionLocked() {
        if (!historyTried) try { loadHistoryLocked() } catch (_: UnreadableDataException) { }
        loadSessionLocked()
    }

    private suspend fun loadHistoryLocked() {
        if (historyLoaded) return
        historyTried = true
        showHistory(history.read())
    }

    private suspend fun loadSessionLocked() {
        if (ready.value) return
        val saved: WorkoutState = storage.read()
        val restored: WorkoutState = reducer.reduce(saved, saved.command(WorkoutEvent.RestFinished), clock(), idFactory())
        if (restored != saved) persistTransition(saved, restored)
        showSession(restored)
    }

    private fun showHistory(archive: WorkoutHistory) { mutableHistory.value = archive; historyLoaded = true }
    private fun showSession(session: WorkoutState) { mutableState.value = session; mutableReady.value = true }

    suspend fun dispatch(command: WorkoutCommand) {
        mutex.withLock {
            loadForSessionLocked()
            dispatchLocked(command, clock())
        }
    }

    private suspend fun dispatchLocked(command: WorkoutCommand, now: ClockSnapshot): Boolean {
        val previous: WorkoutState = mutableState.value
        val next: WorkoutState = reducer.reduce(previous, command, now, idFactory())
        if (next == previous) return false
        persistTransition(previous, next, archivePrevious = command.event == WorkoutEvent.ResetDemo)
        return true
    }

    private suspend fun persistTransition(previous: WorkoutState, next: WorkoutState, archivePrevious: Boolean = false) {
        val finished = previous.phase.inProgress && next.phase == Phase.Completed
        // Keep a finished write and its backup request together if a UI or service scope closes.
        withContext(if (finished || archivePrevious) NonCancellable else EmptyCoroutineContext) {
            val archived = archivePrevious && archiveLocked(previous)
            storage.write(next)
            mutableState.value = next
            // Closing the review can archive corrections made after the session first reached Completed.
            if (finished || archived) onWorkoutFinished()
        }
    }

    internal suspend fun readLiveState(): Pair<WorkoutState, ClockSnapshot> = mutex.withLock {
        loadForSessionLocked()
        val now = clock()
        dispatchLocked(mutableState.value.command(WorkoutEvent.RestFinished), now)
        mutableState.value to now
    }

    /** Reconcile deadlines before validating a remote control against the same state the reducer will use. */
    internal suspend fun dispatchPanelAction(
        command: WorkoutCommand,
        allowed: (WorkoutState, ClockSnapshot) -> Boolean,
    ): Boolean = mutex.withLock {
        loadForSessionLocked()
        val now = clock()
        dispatchLocked(mutableState.value.command(WorkoutEvent.RestFinished), now)
        allowed(mutableState.value, now) && dispatchLocked(command, now)
    }

    /**
     * Loads a planned day as the next session. Never replaces a session in progress. Its previous values come from the last
     * time that same day was trained in an earlier attempt at the week, and otherwise from [previousWeekId].
     */
    suspend fun load(plan: List<PlannedSet>, source: SessionSource, previousWeekId: String? = null,
                     cardioPlan: List<PlannedCardio> = emptyList()): LoadResult = mutex.withLock {
        loadLocked()
        val previous = mutableState.value
        if (previous.phase.inProgress) return@withLock LoadResult.SESSION_IN_PROGRESS
        val references = previousWorkSets(mutableHistory.value.sessions + previous, source, previousWeekId, plan)
        val next = reducer.load(previous, plan, source, idFactory(), references, cardioPlan)
        WorkoutValidation.validate(next)
        archiveLocked(previous)
        storage.write(next)
        mutableState.value = next
        LoadResult.LOADED
    }

    /** Edits one confirmed set of the current planned session. Returns false for a stale snapshot. */
    suspend fun edit(sessionId: String, revision: Long, index: Int, status: SetStatus, values: SetValues, notes: String?,
                     recordedUnit: WeightUnit? = null): Boolean =
        mutex.withLock {
            loadForSessionLocked()
            val previous = mutableState.value
            val next = reducer.edit(previous, sessionId, revision, index, status, values, notes, clock(), recordedUnit)
            if (next == previous) return@withLock false
            WorkoutValidation.validate(next)
            storage.write(next)
            mutableState.value = next
            true
        }

    /**
     * Corrects an archived planned session: its date and time, recorded set values, times and cardio (requirement 9).
     * Returns false when the session is not archived or nothing changed.
     */
    suspend fun editArchivedSession(sessionId: String, edit: com.example.workoutpoc.domain.PastSessionEdit): Boolean = mutex.withLock {
        val archive = history.read()
        val target = archive.sessions.firstOrNull { it.sessionId == sessionId } ?: return@withLock false
        val edited = reducer.editPastSession(target, edit, clock())
        if (edited == target) return@withLock false
        WorkoutValidation.validate(edited)
        history.replace(archive.copy(sessions = archive.sessions.map { if (it.sessionId == sessionId) edited else it }))
        mutableHistory.value = history.read()
        true
    }

    /**
     * Records a day's planned cardio as done without the timer (see [withCardioDone]). A day already trained gets it in that
     * session, archived or still open for review; a [cardioOnly] day with none gets a finished session of its own. Only the
     * sessions of the same attempt at the week count: a repeated day gets its own cardio.
     * Returns null, changing nothing, when the day is being trained, its cardio is already done or it has no session to
     * complete.
     */
    suspend fun recordCardio(source: SessionSource, step: PlannedCardio, cardioOnly: Boolean, seconds: Int, atMillis: Long): CardioReceipt? =
        mutex.withLock {
            loadLocked()
            val sessions = (history.read().sessions + mutableState.value).distinctBy { it.sessionId }.filter {
                it.belongsTo(source.programId, source.weekId) && it.source?.dayId == source.dayId && it.source.attempt == source.attempt
            }
            if (sessions.any { it.phase.inProgress || (it.cardioPlan.isNotEmpty() && it.plannedCardioComplete) }) return@withLock null
            val previous = sessionMissingCardio(sessions)
            val now = clock().wallMillis
            val saved = previous?.withCardioDone(seconds, now)
                ?: if (cardioOnly) cardioSession(source, step, seconds, atMillis.coerceAtMost(now), idFactory()) else return@withLock null
            replaceSessionLocked(saved.sessionId, saved)
            // That day was loaded but never started: with its cardio recorded, there is nothing left to start.
            val loaded = mutableState.value
            if (previous == null && loaded.phase == Phase.Idle && sessions.any { it.sessionId == loaded.sessionId }) {
                storage.write(WorkoutState())
                mutableState.value = WorkoutState()
            }
            CardioReceipt(saved, previous)
        }

    /** Takes back [recordCardio]. Returns false, changing nothing, when that session changed or was deleted since. */
    suspend fun undoCardio(receipt: CardioReceipt): Boolean = mutex.withLock {
        loadLocked()
        val id = receipt.saved.sessionId
        val copies = history.read().sessions.filter { it.sessionId == id } + listOf(mutableState.value).filter { it.sessionId == id }
        if (copies.isEmpty() || copies.any { it != receipt.saved }) return@withLock false
        replaceSessionLocked(id, receipt.previous)
        true
    }

    /** Writes [next] wherever session [id] is kept, archive or live snapshot; a new one is archived, and null removes it. */
    private suspend fun replaceSessionLocked(id: String, next: WorkoutState?) {
        next?.let(WorkoutValidation::validate)
        val archive = history.read()
        val live = mutableState.value.sessionId == id
        val archived = archive.sessions.any { it.sessionId == id }
        withContext(NonCancellable) {
            if (archived) history.replace(archive.copy(sessions = archive.sessions.mapNotNull { if (it.sessionId == id) next else it }))
            else if (!live && next != null) history.archive(next)
            mutableHistory.value = history.read()
            if (live) {
                val state = next ?: WorkoutState()
                storage.write(state)
                mutableState.value = state
            }
            onWorkoutFinished()
        }
    }

    /** Adds cardio to the current planned session. Returns false for a stale snapshot. */
    suspend fun addCardio(sessionId: String, revision: Long, entry: CardioEntry): Boolean =
        mutate { reducer.addCardio(it, sessionId, revision, entry) }

    suspend fun removeCardio(sessionId: String, revision: Long, id: String): Boolean =
        mutate { reducer.removeCardio(it, sessionId, revision, id) }

    private suspend fun mutate(change: (WorkoutState) -> WorkoutState): Boolean = mutex.withLock {
        loadForSessionLocked()
        val previous = mutableState.value
        val next = change(previous)
        if (next == previous) return@withLock false
        WorkoutValidation.validate(next)
        storage.write(next)
        mutableState.value = next
        true
    }

    /** Holds off timer, notification and UI commands for the complete backup transaction.
     * Reads raw validated storage without reconciling a rest or writing anything during preflight. */
    suspend fun <T> withBackupAccess(block: suspend (BackupAccess) -> T): T = mutex.withLock {
        block(BackupAccess(storage.read(), history.read()))
    }

    /**
     * Holds off the same commands and hands out the two documents as stores of a backup, so that a transaction can go on when one
     * of them cannot be read.
     */
    internal suspend fun <T> withBackupStores(block: suspend (history: BackupStore, session: BackupStore) -> T): T = mutex.withLock {
        block(
            BackupStore(mutex, { it.copy(history = history.read()) }, history.store, reload = { showHistory(history.read()) }) {
                history.replace(it.history); showHistory(it.history) },
            BackupStore(mutex, { it.copy(workout = storage.read()) }, storage.store, reload = { showSession(storage.read()) },
                prepare = { it.copy(workout = onThisDevice(it.workout)) }) { storage.write(it.workout); showSession(it.workout) })
    }

    inner class BackupAccess internal constructor(val workout: WorkoutState, val archive: WorkoutHistory) {
        suspend fun replace(state: WorkoutState, archive: WorkoutHistory) = replaceLocked(state, archive)
    }

    /** Only backup rollback may replace an in-progress session. */
    suspend fun replaceAll(state: WorkoutState, archive: WorkoutHistory, allowInProgress: Boolean = false): LoadResult =
        withBackupAccess { access ->
            if (!allowInProgress && access.workout.phase.inProgress)
                LoadResult.SESSION_IN_PROGRESS
            else { access.replace(state, archive); LoadResult.LOADED }
        }

    /**
     * Elapsed time and boot count belong to the source device. Rebase runtime marks using wall time, even when both devices
     * happen to have the same boot count, then reconcile before either write.
     */
    private fun onThisDevice(state: WorkoutState): WorkoutState {
        WorkoutValidation.validate(state)
        val now = clock()
        fun elapsedAt(wallMillis: Long): Long = Math.addExact(now.elapsedMillis, Math.subtractExact(wallMillis, now.wallMillis))
        val portable = state.copy(
            rest = state.rest?.let { it.copy(elapsedMillis = elapsedAt(it.wallMillis), bootCount = now.bootCount) },
            restSegments = state.restSegments.map { segment ->
                if (segment.id == state.openRestSegment?.id)
                    segment.copy(startedAtElapsedMillis = elapsedAt(segment.startedAtMillis), bootCount = now.bootCount)
                else segment
            },
            cardioRun = state.cardioRun?.let { run ->
                run.copy(started = run.started.copy(elapsedMillis = elapsedAt(run.started.wallMillis), bootCount = now.bootCount))
            },
            timing = state.timing?.let { timing ->
                timing.copy(open = timing.open?.let { segment ->
                    segment.copy(start = segment.start.copy(elapsedMillis = elapsedAt(segment.start.wallMillis), bootCount = now.bootCount))
                })
            },
            machineWaits = state.machineWaits.map { wait ->
                if (wait.endedAtMillis != null || wait.cancelled) wait
                else wait.copy(
                    pending = wait.pending?.let { it.copy(elapsedMillis = elapsedAt(it.wallMillis), bootCount = now.bootCount) },
                    startedAtElapsedMillis = wait.startedAtMillis?.let { elapsedAt(it) },
                    bootCount = now.bootCount)
            },
            paused = state.paused?.let { it.copy(elapsedMillis = elapsedAt(it.wallMillis), bootCount = now.bootCount) })
        return reducer.reduce(portable, portable.command(WorkoutEvent.RestFinished), now, idFactory()).also(WorkoutValidation::validate)
    }

    private suspend fun replaceLocked(state: WorkoutState, archive: WorkoutHistory) {
        val restored = onThisDevice(state)
        WorkoutHistorySerializer.validate(archive)
        val previousArchive = history.read()
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            history.replace(archive)
            try { storage.write(restored) }
            catch (e: Exception) {
                try { history.replace(previousArchive) }
                catch (rollback: Exception) {
                    throw com.example.workoutpoc.backup.BackupException("No se pudo revertir el historial tras un fallo de escritura.", e, listOf(rollback))
                }
                throw e
            }
            showHistory(archive)
            showSession(restored)
        }
    }

    private suspend fun archiveLocked(session: WorkoutState): Boolean {
        if (session.records.isEmpty() && session.cardio.isEmpty() && session.cardioRun == null &&
            session.timing?.open == null && session.timing?.segments.isNullOrEmpty()) return false
        // A session reset mid-way is archived as ended early, exactly as recorded so far.
        val now = clock()
        // An open pause is closed at archive time so its duration is not lost.
        val closed = reducer.reduce(session, session.command(WorkoutEvent.FinishWorkout), now, session.sessionId)
        if (!history.archive(closed)) return false
        mutableHistory.value = history.read()
        return true
    }

    private fun WorkoutState.belongsTo(programId: String, weekId: String) =
        source?.programId == programId && source?.weekId == weekId

    /** Archived sessions and the current session that were recorded in one week of a program (contract §2). */
    suspend fun weekRecordCount(programId: String, weekId: String): Int = mutex.withLock {
        loadLocked()
        val archived = mutableHistory.value.sessions.count { it.belongsTo(programId, weekId) }
        archived + if (mutableState.value.belongsTo(programId, weekId)) 1 else 0
    }

    /**
     * Deletes every record of one week, in all its attempts: its archived sessions and the current session when it belongs to that week.
     * Refused while that week's session is in progress. Returns how many sessions were removed.
     */
    suspend fun deleteWeekRecords(programId: String, weekId: String): Int = mutex.withLock {
        loadLocked()
        val current = mutableState.value
        val currentMatches = current.belongsTo(programId, weekId)
        if (currentMatches && current.phase.inProgress)
            throw IllegalStateException("Hay una sesión en curso de esa semana. Termínala antes de reemplazarla.")
        deleteRecordsLocked(currentMatches) { it.belongsTo(programId, weekId) }.size
    }

    /**
     * Drops a day of one week that was loaded but never started, so a session is not recorded in an attempt that is no
     * longer the current one. Returns false, changing nothing, while any session is in progress.
     */
    suspend fun discardPrepared(programId: String, weekId: String): Boolean = mutex.withLock {
        loadForSessionLocked()
        val current = mutableState.value
        if (current.phase.inProgress) return@withLock false
        if (current.phase == Phase.Idle && current.belongsTo(programId, weekId)) {
            storage.write(WorkoutState())
            mutableState.value = WorkoutState()
        }
        true
    }

    /** Deletes a program's saved sessions and returns the count and session IDs. */
    suspend fun deleteProgramRecords(programId: String): Pair<Int, List<String>> = mutex.withLock {
        loadLocked()
        val current = mutableState.value
        val currentMatches = current.source?.programId == programId
        check(!currentMatches || !current.phase.inProgress) {
            "Hay una sesión en curso de ese programa. Termínala antes de borrarlo."
        }
        val removed = deleteRecordsLocked(currentMatches) { it.source?.programId == programId }
        removed.size to removed
    }

    /**
     * Deletes one recorded session: its archived copy and, when it is still loaded after finishing, the current one, so
     * a later archive cannot bring it back. Refused while it is in progress. Returns false when it no longer exists.
     */
    suspend fun deleteSession(sessionId: String): Boolean = mutex.withLock {
        loadLocked()
        val current = mutableState.value
        val currentMatches = current.sessionId == sessionId
        check(!currentMatches || !current.phase.inProgress) { "Esta sesión está en curso. Termínala antes de borrarla." }
        deleteRecordsLocked(currentMatches) { it.sessionId == sessionId }.isNotEmpty()
    }

    private suspend fun deleteRecordsLocked(
        currentMatches: Boolean,
        matches: (WorkoutState) -> Boolean
    ): List<String> {
        val current = mutableState.value
        val archive = mutableHistory.value
        val (removed, kept) = archive.sessions.partition(matches)
        if (removed.isEmpty() && !currentMatches) return emptyList()
        val nextArchive = archive.copy(sessions = kept)
        val cleared = WorkoutState()
        withContext(NonCancellable) {
            if (removed.isNotEmpty()) history.replace(nextArchive)
            if (currentMatches) {
                try {
                    storage.write(cleared)
                } catch (failure: Exception) {
                    if (removed.isNotEmpty()) {
                        try {
                            history.replace(archive)
                        } catch (rollbackFailure: Exception) {
                            failure.addSuppressed(rollbackFailure)
                            try {
                                mutableHistory.value = history.read()
                            } catch (readFailure: Exception) {
                                failure.addSuppressed(readFailure)
                            }
                        }
                    }
                    throw failure
                }
                mutableState.value = cleared
            }
            mutableHistory.value = nextArchive
        }
        return removed.map { it.sessionId } + listOfNotNull(current.sessionId.takeIf { currentMatches })
    }

    suspend fun reconcileRest() {
        dispatch(state.value.command(WorkoutEvent.RestFinished))
    }
}

/** The first completed work set of each exercise: from this same day in an earlier attempt, latest first, then from the week before. */
private fun previousWorkSets(sessions: List<WorkoutState>, source: SessionSource, previousWeekId: String?,
                             plan: List<PlannedSet>): Map<String, PreviousWorkSet> = buildMap {
    val exerciseIds = plan.mapNotNull { it.exerciseId }.toSet()
    val order = compareByDescending<WorkoutState> { it.source!!.attempt }.thenBy { it.startedAtMillis ?: Long.MAX_VALUE }
    val ofProgram = sessions.filter { it.source?.programId == source.programId }.distinctBy { it.sessionId }.sortedWith(order)
    val sameDay = ofProgram.filter { it.source!!.weekId == source.weekId && it.source.dayId == source.dayId && it.source.attempt < source.attempt }
    val weekBefore = ofProgram.filter { it.source!!.weekId == previousWeekId }
    for (session in sameDay + weekBefore) {
        val firstWorkSets = session.plan.withIndex()
            .filter { it.value.setType == SetType.WORK && it.value.exerciseId in exerciseIds }
            .distinctBy { it.value.exerciseId }
        for ((index, step) in firstWorkSets) {
            val exerciseId = step.exerciseId ?: continue
            val record = session.records.getOrNull(index)?.takeIf { it.status == SetStatus.COMPLETED } ?: continue
            putIfAbsent(exerciseId, PreviousWorkSet(record.values.weightTenths, record.realUnit(step.unit),
                step.basis, record.values.reps, record.values.rir))
        }
    }
}
