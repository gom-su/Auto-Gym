package com.example.workoutpoc.catalog

import com.example.workoutpoc.WorkoutApplication
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.planning.TrainingProgram
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The unit each exercise was left in by an edit of its session, for the sets whose correction says something about it: they
 * are completed, the edit touched them, and their unit changed or is not the prescribed one. The last such set decides.
 */
fun correctedUnits(before: WorkoutState, after: WorkoutState): Map<String, WeightUnit> = buildMap {
    if (before.sessionId != after.sessionId) return@buildMap
    after.records.zip(before.records).forEach { (now, old) ->
        val step = after.plan.getOrNull(now.index) ?: return@forEach
        val exerciseId = step.exerciseId ?: return@forEach
        // Moving the session to another date shifts the time of every record, which corrects no unit.
        if (now.status != SetStatus.COMPLETED || now.copy(completedAtMillis = old.completedAtMillis) == old) return@forEach
        val unit = now.realUnit(step.unit)
        if (unit != step.unit || unit != old.realUnit(step.unit)) put(exerciseId, unit)
    }
}

/**
 * Saves as preferences the units that the edit [before] → [after] corrected. An exercise trained again in a later session
 * keeps its preference: a correction of older sets does not say which unit is used now.
 */
suspend fun CatalogRepository.rememberCorrectedUnits(before: WorkoutState, after: WorkoutState,
                                                     programs: List<TrainingProgram>, sessions: List<WorkoutState>) {
    fun trainedLater(exerciseId: String) = sessions.any { s ->
        s.sessionId != after.sessionId && (s.startedAtMillis ?: 0) > (after.startedAtMillis ?: 0) &&
            s.records.any { it.status == SetStatus.COMPLETED && s.plan.getOrNull(it.index)?.exerciseId == exerciseId }
    }
    val units = correctedUnits(before, after).filterKeys { !trainedLater(it) }
    if (units.isEmpty()) return
    val references = exerciseReferences(programs, sessions)
    units.forEach { (exerciseId, unit) -> rememberPreferredUnit(exerciseId, unit, references) }
}

enum class UnitEdit { REJECTED, SAVED, SAVED_WITHOUT_PREFERENCE }

/**
 * Runs [edit] on the session that [read] gives and remembers the units it corrected. Once started it runs to the end even if
 * the screen closes, so a stored correction does not lose its preference. A failure to remember it never undoes the edit.
 */
suspend fun WorkoutApplication.editRememberingUnits(read: () -> WorkoutState?, edit: suspend () -> Boolean): UnitEdit = withContext(NonCancellable) {
    // The edit fails by itself when the document it needs cannot be read; the other one is not its business.
    repository.restoreReadable()
    val before = read()
    if (!edit()) return@withContext UnitEdit.REJECTED
    val after = read()
    if (before == null || after == null || correctedUnits(before, after).isEmpty()) return@withContext UnitEdit.SAVED
    try {
        // Whether the exercise was trained again later takes every session.
        repository.restore(); programs.restore()
        catalog.rememberCorrectedUnits(before, after, programs.library.value.programs,
            (repository.archived.value.sessions + repository.state.value).distinctBy { it.sessionId })
        UnitEdit.SAVED
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { UnitEdit.SAVED_WITHOUT_PREFERENCE }
}
