package com.example.workoutpoc.planning

import com.example.workoutpoc.data.WorkoutRepository
import com.example.workoutpoc.domain.WorkoutEditException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Trains a saved week again (docs/REPEAT_WEEK.md). A repeat is a new attempt at the same week: same number, same
 * prescriptions, every day pending. Nothing recorded is copied, moved or deleted: earlier sessions and marks keep the number
 * of the attempt they belong to.
 */
class WeekRepetition(private val workout: WorkoutRepository, private val annotations: WeekAnnotationRepository) {
    /** The attempt a session loaded now for that week belongs to. */
    suspend fun currentAttempt(programId: String, weekId: String): Int {
        workout.restore(); annotations.restore()
        return currentAttempt(programId, weekId, sessions(), annotations.annotations.value)
    }

    /**
     * Opens the next attempt at the week and returns its number. Refused, changing nothing, while a session is in progress
     * or when the current attempt has nothing recorded or declared yet, so there is nothing to repeat.
     */
    suspend fun repeat(programId: String, weekId: String): Int {
        val current = currentAttempt(programId, weekId)
        if (!trained(programId, weekId, current) && annotations.annotations.value.notPerformed.none {
            it.programId == programId && it.weekId == weekId && it.attempt == current }) throw WorkoutEditException("Esta semana todavía no tiene nada que repetir.")
        // A day prepared for the attempt that ends here would otherwise be recorded in it.
        if (!workout.discardPrepared(programId, weekId)) throw WorkoutEditException("Termina primero la sesión en curso; después puedes repetir la semana.")
        annotations.setAttempts(programId, weekId, current + 1)
        return current + 1
    }

    /**
     * Takes back a repeat, with the marks made in it. Returns false, changing nothing, once [attempt] has a session or is
     * not the current one. Refused while a session is in progress.
     */
    suspend fun cancel(programId: String, weekId: String, attempt: Int): Boolean {
        if (attempt < 2 || attempt != currentAttempt(programId, weekId) || trained(programId, weekId, attempt)) return false
        if (!workout.discardPrepared(programId, weekId)) throw WorkoutEditException("Termina primero la sesión en curso.")
        annotations.setAttempts(programId, weekId, attempt - 1)
        return true
    }

    /**
     * Deletes everything recorded in a week that is being replaced: the sessions of all its attempts, its marks and its
     * repeats, so the new week starts clean. All or nothing. Returns how many sessions were removed.
     */
    suspend fun deleteRecords(programId: String, weekId: String): Int = withContext(NonCancellable) {
        workout.restore()
        val cleared = annotations.clearWeek(programId, weekId)
        try {
            workout.deleteWeekRecords(programId, weekId)
        } catch (failure: Exception) {
            try { annotations.restoreWeek(cleared) } catch (rollback: Exception) { failure.addSuppressed(rollback) }
            throw failure
        }
    }

    private fun sessions() = (workout.archived.value.sessions + workout.state.value).distinctBy { it.sessionId }
    /** Whether any session was started in that attempt. A day only prepared is not a record. */
    private fun trained(programId: String, weekId: String, attempt: Int) = sessions().any { s ->
        s.startedAtMillis != null && s.source?.let { it.programId == programId && it.weekId == weekId && it.attempt == attempt } == true
    }
}
