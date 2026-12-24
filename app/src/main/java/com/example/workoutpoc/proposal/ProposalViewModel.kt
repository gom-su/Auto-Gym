package com.example.workoutpoc.proposal

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.workoutpoc.backup.CopiedAction
import com.example.workoutpoc.data.messageOr
import com.example.workoutpoc.exchange.ExchangePackage
import com.example.workoutpoc.exchange.ExchangeType
import com.example.workoutpoc.workoutApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ProposalUiState(
    val ready: Boolean = false, val busy: Boolean = false, val message: String? = null,
    val proposals: List<ExchangePackage> = emptyList(), val selected: String? = null, val evaluation: ProposalEvaluation? = null,
    /** Proposal [evaluation] belongs to, since [selected] changes before its evaluation is ready. */
    val evaluatedId: String? = null,
    /** One line per pending proposal: how it differs and whether something needs attention. */
    val digests: Map<String, String> = emptyMap(),
    /** Current evaluation of every expectation, by expectation ID (AG-04). */
    val results: Map<String, EvaluationResult> = emptyMap(),
    /** The user asked to replace the saved week; the evaluation shows what that approval deletes (§2). */
    val replacePreview: Boolean = false,
    /** Saved training comments, so the approval view can anchor them to days, exercises and sets (requirement 2). */
    val comments: List<com.example.workoutpoc.domain.SessionComment> = emptyList(),
    /** Names of the saved days, weeks and exercises those comments and older decisions refer to. */
    val saved: SavedNames = SavedNames()
)

class ProposalViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.workoutApp
    val state = app.proposals.state
    private val mutableUi = MutableStateFlow(ProposalUiState())
    val ui = mutableUi.asStateFlow()
    private var job: Job? = null
    private var followed: String? = null
    init { refresh() }

    private suspend fun evaluateAll() {
        app.repository.restore(); app.weekAnnotations.restore(); app.comments.restore()
        val sessions = app.repository.archived.value.sessions + app.repository.state.value
        val now = System.currentTimeMillis()
        mutableUi.value = mutableUi.value.copy(comments = app.comments.log.value.comments,
            results = app.proposals.state.value.expectations.associate {
                it.id to evaluate(it, sessions, app.weekAnnotations.annotations.value, now) })
    }

    fun addExpectation(e: Expectation) = operation {
        app.proposals.addExpectation(e); evaluateAll()
        mutableUi.value = mutableUi.value.copy(message = "Resultado esperado guardado. Se evaluará al cerrar la ventana.")
    }

    fun setManualOutcome(id: String, outcome: Outcome?, note: String?) = operation { app.proposals.setManualOutcome(id, outcome, note); evaluateAll() }

    fun refresh() = operation {
        load()
        // A regenerated proposal is removed when its new version is saved: its review has nothing to show any more.
        mutableUi.value.selected?.let { id -> if (mutableUi.value.proposals.none { it.importId == id }) show(null) else show(id, mutableUi.value.replacePreview) }
    }

    private suspend fun load() {
        app.proposals.restore(); app.exchanges.restore(); app.programs.restore(); evaluateAll()
        val packages = app.exchanges.archive.value.packages.filter { it.type == ExchangeType.WeekProposal }
        mutableUi.value = mutableUi.value.copy(ready = true, proposals = packages, saved = SavedNames.of(app.programs.library.value.programs),
            digests = packages.filter { app.proposals.decisionFor(it.importId) == null }.associate { it.importId to app.proposals.evaluate(it.importId).digest() })
    }

    private suspend fun show(importId: String?, replacing: Boolean = false) {
        val evaluation = importId?.let { app.proposals.evaluate(it, replacing) }
        mutableUi.value = mutableUi.value.copy(selected = importId, evaluatedId = importId, replacePreview = replacing, evaluation = evaluation)
    }

    fun select(importId: String?) = operation { show(importId) }

    /** Opens a proposal that was just generated, which the loaded list may not have yet. */
    fun open(importId: String, message: String? = null) {
        followed = importId
        viewModelScope.launch {
            // An operation in progress is let finish: starting another one meanwhile would be ignored.
            while (ui.value.busy) job?.join()
            operation { load(); show(importId); mutableUi.value = mutableUi.value.copy(message = message) }
        }
    }

    /** Follows a regeneration started from the review to its new version, once per version. */
    fun follow(importId: String) {
        if (importId == followed) return
        if (mutableUi.value.selected != null) open(importId, "Nueva versión lista. Revisa qué cambia.")
        else { followed = importId; refresh() }
    }

    /** Another request starts from the review: what it reports is read there, so an earlier result must not cover it. */
    fun clearMessage() { mutableUi.value = mutableUi.value.copy(message = null) }

    /** Shows the evaluation of replacing the saved week, or returns to the normal one. Nothing is written here. */
    fun previewReplacement(on: Boolean) = operation {
        val id = mutableUi.value.selected ?: return@operation
        show(id, replacing = on)
    }

    fun approve() = operation {
        val id = mutableUi.value.selected ?: return@operation
        val replacing = mutableUi.value.replacePreview
        if (replacing && !app.copyGuard.allows(CopiedAction.ReplaceWeek)) {
            mutableUi.value = mutableUi.value.copy(message = "No se reemplazó la semana.")
            return@operation
        }
        val decision = app.proposals.approve(id, replaceWeek = replacing)
        val week = decision.weekName ?: "La semana"
        val message = if (decision.replacedWeek) "$week aprobada: reemplaza la anterior" + when (decision.deletedRecords) {
            0 -> "."; 1 -> ", y se borró 1 sesión registrada."; else -> ", y se borraron ${decision.deletedRecords} sesiones registradas." }
        else "$week aprobada. Ya está en tu programa: puedes entrenarla desde Plan."
        mutableUi.value = mutableUi.value.copy(evaluation = app.proposals.evaluate(id), replacePreview = false, message = message)
    }

    fun reject() = operation {
        val id = mutableUi.value.selected ?: return@operation
        app.proposals.reject(id)
        mutableUi.value = mutableUi.value.copy(message = "Propuesta rechazada. El programa no cambió.")
    }

    fun saveRules(rules: RuleSettings) = operation {
        app.proposals.updateRules(rules); load()
        mutableUi.value.selected?.let { show(it) }
        mutableUi.value = mutableUi.value.copy(message = "Reglas guardadas. Las propuestas se vuelven a validar con ellas.")
    }

    private fun operation(block: suspend () -> Unit) {
        if (ui.value.busy) return
        mutableUi.value = mutableUi.value.copy(busy = true, message = null)
        job = viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { mutableUi.value = mutableUi.value.copy(message = e.message) }
            catch (e: Exception) { mutableUi.value = mutableUi.value.copy(message = e.messageOr("No se pudo leer o guardar la decisión. Tus datos se conservan. Reintenta.")) }
            finally { mutableUi.value = mutableUi.value.copy(busy = false) }
        }
    }
}
