package com.example.workoutpoc.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.data.UnreadableDataException
import com.example.workoutpoc.data.unreadableData
import com.example.workoutpoc.domain.WorkoutEditException
import com.example.workoutpoc.domain.inProgress
import com.example.workoutpoc.exchange.ExchangeType
import com.example.workoutpoc.domain.attemptLabel
import com.example.workoutpoc.planning.DayRef
import com.example.workoutpoc.planning.GoalProgress
import com.example.workoutpoc.planning.findDay
import com.example.workoutpoc.planning.goalProgress
import com.example.workoutpoc.planning.toPlannedCardio
import com.example.workoutpoc.proposal.DecisionStatus
import com.example.workoutpoc.questions.PlanningQuestions
import com.example.workoutpoc.workoutApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Measurements are monthly: Hoy reminds only after this long without one. */
const val MEASUREMENT_REMINDER_DAYS = 30

data class HomeUiState(
    val ready: Boolean = false, val summary: HomeSummary? = null,
    /** Week proposals saved but not yet approved or rejected. */
    val pendingProposals: Int = 0,
    val openQuestions: Int = 0,
    val progress: GoalProgress? = null,
    /** Whole days since the latest body measurement; null when there is none. */
    val daysSinceMeasurement: Int? = null,
    val failed: Boolean = false,
    /** Parts that could not be read. What needs them is left out above, and must not be shown as "none". */
    val unread: Set<DataPart> = emptySet(),
    /** An action of Hoy is being written. */
    val busy: Boolean = false,
    /** Result of the last action; [canUndo] while it can still be taken back. */
    val message: String? = null,
    val canUndo: Boolean = false
) {
    /** What is missing to know the program and its next day. */
    val summaryNeeds: List<DataPart> get() = (unread intersect SUMMARY_PARTS).sorted()

    companion object {
        val SUMMARY_PARTS = setOf(DataPart.PROGRAMS, DataPart.PLAN_OUTLINES, DataPart.SESSION, DataPart.HISTORY, DataPart.WEEK_ANNOTATIONS)
    }
}

/**
 * Everything on Hoy is derived from the other stores. It writes only what the user declares about a planned day without
 * training it here (not performed, or cardio done without the timer) and that a week starts over.
 */
class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.workoutApp
    private val mutableUi = MutableStateFlow(HomeUiState())
    val ui = mutableUi.asStateFlow()
    private var job: Job? = null
    /** Takes back the last action. It returns null, or why it could not. */
    private var undo: (suspend () -> String?)? = null
    init { refresh() }

    /** A newer request replaces one still loading, so Hoy always ends on the latest data. */
    fun refresh() {
        job?.cancel()
        job = viewModelScope.launch { load() }
    }

    /** Declares every waiting day of [week] not performed. Recorded days, whole or partial, are not touched. */
    fun closeWeek(week: CurrentWeek) = act {
        val days = week.waiting.map { week.ref(it.day) }
        app.weekAnnotations.setNotPerformed(days, true)
        done("${week.week.name} cerrada.") { app.weekAnnotations.setNotPerformed(days, false); null }
    }

    fun setNotPerformed(day: DayRef, name: String, value: Boolean) = act {
        app.weekAnnotations.setNotPerformed(day, value)
        if (value) done("$name marcado como no realizado.") { app.weekAnnotations.setNotPerformed(day, false); null }
        else done("$name vuelve a estar pendiente.")
    }

    /** Starts [target] over as a new attempt: all its days are pending again, and what was recorded stays in the earlier one. */
    fun repeatWeek(target: RepeatableWeek) = act {
        val attempt = app.repetition.repeat(target.program.id, target.week.id)
        done("${target.week.name} empieza de nuevo: intento $attempt.") {
            if (app.repetition.cancel(target.program.id, target.week.id, attempt)) null else keptRepeat(attempt)
        }
    }

    /** Takes back a repeat nobody trained in yet, however long ago it was started. */
    fun cancelRepeat(target: RepeatableWeek) = act {
        val cancelled = app.repetition.cancel(target.program.id, target.week.id, target.attempt)
        done(if (cancelled) "Repetición cancelada. ${attemptLabel(target.week.name, target.attempt - 1)} vuelve a como estaba." else keptRepeat(target.attempt))
    }

    private fun keptRepeat(attempt: Int) = "Ya registraste algo en el intento $attempt; la repetición se conserva."

    /** Records the planned cardio of a day as done without the timer; [atMillis] dates it when it gets its own session. */
    fun recordCardio(pending: PendingCardio, seconds: Int, atMillis: Long) = act {
        val selection = pending.program.findDay(pending.week.id, pending.day.day.id, pending.attempt)
        val step = selection?.day?.toPlannedCardio()
        val receipt = if (step == null) null
            else app.repository.recordCardio(selection.source, step, cardioOnly = selection.day.exercises.isEmpty(), seconds, atMillis)
        if (receipt == null) done("No se guardó nada: el cardio de ese día ya estaba registrado o su sesión cambió.")
        else done("Cardio de ${selection!!.day.name} guardado.") {
            if (app.repository.undoCardio(receipt)) null else "No se pudo deshacer: esa sesión cambió después."
        }
    }

    /** The last result is old news once the user moves on from Hoy, and so is taking it back. */
    fun clearMessage() {
        if (ui.value.busy) return
        undo = null
        mutableUi.value = mutableUi.value.copy(message = null, canUndo = false)
    }

    fun undoLast() {
        val action = undo ?: return
        act { done(action() ?: "Cambio deshecho.") }
    }

    private fun done(message: String, undo: (suspend () -> String?)? = null) {
        this.undo = undo
        mutableUi.value = mutableUi.value.copy(message = message, canUndo = undo != null)
    }

    /** Writes first, then reloads in the same operation, so Hoy never shows a state from before the write. */
    private fun act(block: suspend () -> Unit) {
        if (ui.value.busy) return
        undo = null
        mutableUi.value = mutableUi.value.copy(busy = true, message = null, canUndo = false)
        viewModelScope.launch {
            try {
                app.repository.restore()
                if (app.repository.state.value.phase.inProgress) done("Termina primero la sesión en curso. No se guardó nada.") else block()
            } catch (e: CancellationException) { throw e }
            catch (e: WorkoutEditException) { done(e.message ?: "Revisa los datos.") }
            catch (e: Exception) { done(e.unreadableData()?.message ?: "No se pudo guardar. Tus datos se conservan. Reintenta.") }
            job?.cancel()
            load()
            mutableUi.value = mutableUi.value.copy(busy = false)
        }
    }

    private suspend fun load() {
        try {
            val unread = mutableSetOf<DataPart>()
            // Each part on its own: one that cannot be read hides only what depends on it.
            for (restore in listOf<suspend () -> Unit>(app.programs::restore, app.outlines::restore, app.weekAnnotations::restore, app.exchanges::restore,
                app.proposals::restore, app.planningAnswers::restore, app.catalog::restore, app.measurements::restore))
                try { restore() } catch (e: UnreadableDataException) { unread += e.part }
            app.repository.restoreReadable()
            unread += app.health.problems.value.keys intersect setOf(DataPart.SESSION, DataPart.HISTORY)
            fun read(vararg parts: DataPart) = parts.none { it in unread }
            val sessions = (app.repository.archived.value.sessions + app.repository.state.value).distinctBy { it.sessionId }
            val annotations = app.weekAnnotations.annotations.value
            val decisions = app.proposals.state.value.decisions
            val decided = decisions.map { it.importId }.toSet()
            val active = app.outlines.outlines.value.active
            val approvedAt = decisions.filter { d -> d.status == DecisionStatus.APPROVED && active.any { it.programId == d.programId } }
                .groupBy { it.weekId }.mapValues { (_, d) -> d.maxOf { it.decidedAtMillis } }
            val pending = app.exchanges.archive.value.packages.count { it.type == ExchangeType.WeekProposal && it.importId !in decided }
            val questions = PlanningQuestions.open(PlanningQuestions.questions(app.catalog.catalog.value), app.planningAnswers.answers.value)
            val now = System.currentTimeMillis()
            val latest = app.measurements.log.value.measurements.maxOfOrNull { it.measuredAtMillis }
            mutableUi.value = mutableUi.value.copy(ready = true, failed = false, unread = unread,
                summary = if (unread.any { it in HomeUiState.SUMMARY_PARTS }) null
                    else HomePlanner.summary(app.programs.library.value.programs, active, sessions, annotations, approvedAt)
                        // Without the approvals, a week planned again after a repeat would look outdated.
                        .let { if (read(DataPart.PROPOSALS)) it else it.copy(outdated = null) },
                pendingProposals = if (read(DataPart.EXCHANGES, DataPart.PROPOSALS)) pending else 0,
                openQuestions = if (read(DataPart.EXERCISES, DataPart.PLANNING_ANSWERS)) questions.size else 0,
                progress = if (read(DataPart.SESSION, DataPart.HISTORY, DataPart.WEEK_ANNOTATIONS)) goalProgress(sessions, annotations.goals, now) else null,
                daysSinceMeasurement = latest?.let { ((now - it) / 86_400_000L).toInt().coerceAtLeast(0) })
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { mutableUi.value = mutableUi.value.copy(ready = true, failed = true) }
    }
}
