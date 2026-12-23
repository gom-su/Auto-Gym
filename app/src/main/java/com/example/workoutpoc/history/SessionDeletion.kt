package com.example.workoutpoc.history

import com.example.workoutpoc.data.SessionCommentRepository
import com.example.workoutpoc.data.WorkoutRepository
import com.example.workoutpoc.planning.DayStatus
import com.example.workoutpoc.planning.ProgramRepository
import com.example.workoutpoc.planning.WeekAnnotationRepository
import com.example.workoutpoc.planning.adherence
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What the confirmation says before a session is deleted. */
data class SessionDeletionPreview(
    val sessionId: String, val weekName: String?, val dayName: String, val startedAtMillis: Long?, val sets: Int, val cardio: Int,
    /** Status its plan day will show without this session, in the attempt it belongs to; null when the day is not in a saved program. */
    val dayStatusAfter: String?,
    /** Comments written in the session. They are kept for the agent. */
    val comments: Int,
    /** Which attempt it belongs to, only when its week was repeated. */
    val attempt: Int? = null
)

/**
 * Deletes one recorded session. Everything shown about training (Hoy, adherence, exposures, charts, stagnation, exports,
 * the next-week brief) is derived from the recorded sessions, so nothing else holds a copy to clean. The plan and the
 * "no realizado" marks are never touched. Comments written in the session stay in force for the agent, as when a week is
 * replaced (contract §7), but lose their link to it so they never point to a session that is gone.
 */
class SessionDeletion(private val workout: WorkoutRepository, private val comments: SessionCommentRepository,
                      private val programs: ProgramRepository, private val annotations: WeekAnnotationRepository) {
    /** What [delete] would do now, from the restored repositories and without writing. Null when the session is gone. */
    fun preview(sessionId: String): SessionDeletionPreview? {
        val sessions = recordedSessions(workout.archived.value.sessions, workout.state.value)
        val session = sessions.find { it.sessionId == sessionId } ?: return null
        val source = session.source
        val week = source?.let {
            adherence(programs.library.value.programs.filter { it.id == source.programId }, sessions - session, annotations.annotations.value)
                .find { it.week.id == source.weekId }
        }
        val day = week?.let { w -> (w.earlier + w).find { it.attempt == source.attempt } }?.days?.find { it.day.id == source.dayId }
        return SessionDeletionPreview(sessionId, source?.weekLabel, source?.dayName ?: "Demo", session.startedAtMillis,
            session.records.size, session.cardio.size,
            day?.let { if (it.status == DayStatus.PARTIAL) it.partialLabel else it.status.label },
            comments.log.value.comments.count { it.sessionId == sessionId }, source?.attempt?.takeIf { week != null && week.attempt > 1 })
    }

    /**
     * Deletes the session, or leaves every store as it was and throws. The comments go first because their change can be
     * undone; the sessions repository rolls itself back. Returns false when the session no longer exists.
     */
    suspend fun delete(sessionId: String): Boolean = withContext(NonCancellable) {
        val unlinked = comments.unlinkSession(sessionId)
        try {
            workout.deleteSession(sessionId)
        } catch (failure: Exception) {
            try { comments.linkSession(unlinked, sessionId) } catch (rollback: Exception) { failure.addSuppressed(rollback) }
            throw failure
        }
    }
}
