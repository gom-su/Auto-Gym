package com.example.workoutpoc.agent

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.workoutpoc.data.unreadableData
import com.example.workoutpoc.exchange.ExchangeCodec
import com.example.workoutpoc.exchange.HistorySummaries
import com.example.workoutpoc.exchange.WeekProposal
import com.example.workoutpoc.exchange.localContext
import com.example.workoutpoc.exchange.toSessionResult
import com.example.workoutpoc.home.HomePlanner
import com.example.workoutpoc.planning.BriefStatus
import com.example.workoutpoc.planning.NextWeekBrief
import com.example.workoutpoc.planning.PlanOutline
import com.example.workoutpoc.planning.PlanOutlines
import com.example.workoutpoc.planning.weekProgress
import com.example.workoutpoc.proposal.digest
import com.example.workoutpoc.workoutApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

data class GenerateUiState(
    val ready: Boolean = false, val busy: Boolean = false, val message: String? = null,
    /** Pending proposal the next generation regenerates with the feedback typed here; null for a new week. */
    val regeneratingId: String? = null,
    /** Saved week the next generation regenerates (latest week of its block); null otherwise. */
    val regeneratingWeekId: String? = null,
    val key: ApiKeyStatus = ApiKeyStatus(),
    /** The active plan and the week the app says comes next; null without an active plan. */
    val outline: PlanOutline? = null, val brief: NextWeekBrief? = null,
    /** Saved proposals of this program still waiting for a decision. */
    val pending: Int = 0,
    /** A call to the model is in flight. */
    val generating: Boolean = false,
    /** Questions the model asked; the generation continues when they are answered. */
    val questions: List<AgentQuestion>? = null,
    /** Week number of the proposal this screen just saved. */
    val savedWeek: Int? = null,
    /** That proposal, and how it differs from the previous week in one line. */
    val savedImportId: String? = null, val savedDigest: String? = null,
    val savedPlan: String? = null,
    /** How many weeks are sent complete when the history has more and the earlier ones go summarised; null when all go complete. */
    val completeWeeks: Int? = null,
    /** All days of the final week have records or an explicit not-performed mark. */
    val cycleReady: Boolean = false
) {
    val newCycle get() = cycleReady || brief?.status == BriefStatus.CYCLE_COMPLETE
    val canGenerate get() = ready && !busy && key.present && questions == null &&
        (brief?.status == BriefStatus.READY || (newCycle && cycleReady))
}

/**
 * Sends local context to Claude for the next week or the next 12-week cycle. Results are archived for explicit
 * review: weeks in Propuestas de semana and cycles in Planes de periodización. Never approves or activates.
 */
class GenerateViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.workoutApp
    private val mutableUi = MutableStateFlow(GenerateUiState())
    val ui = mutableUi.asStateFlow()
    /** Replaced in tests; production talks to the Claude API. */
    var chats: AgentChatFactory = ClaudeChatFactory()
    private var job: Job? = null
    private var chat: AgentChat? = null
    private var generation: WeekGeneration? = null
    private var planGeneration: PlanGeneration? = null
    /** The pending proposal this generation regenerates; it is removed once the new version is saved. */
    private var replacing: String? = null
    /** Program and saved week of a regeneration requested from the approved week (§2). */
    private var regenerationWeek: Pair<String, String>? = null
    private var week: Int? = null

    init { refresh() }

    fun refresh() = operation { load() }

    fun saveKey(raw: String) = operation {
        app.apiKey.save(raw)
        mutableUi.value = mutableUi.value.copy(key = app.apiKey.status.value, message = "Llave guardada en este dispositivo, cifrada.")
    }

    fun clearKey() = operation {
        app.apiKey.clear()
        mutableUi.value = mutableUi.value.copy(key = app.apiKey.status.value, message = "Llave eliminada de este dispositivo.")
    }

    fun generate(note: String) = operation(generating = true) {
        val regenerating = mutableUi.value.regeneratingId
        val week = regenerationWeek
        when {
            regenerating != null -> regenerateNow(regenerating, note)
            week != null -> startGeneration(note, supersedes = null, regenerates = week)
            else -> startGeneration(note, supersedes = null, regenerates = null)
        }
    }

    /** Opens the generation for a pending proposal: the next request is a regeneration of it. */
    fun prepareRegeneration(importId: String) {
        regenerationWeek = null
        mutableUi.value = mutableUi.value.copy(regeneratingId = importId, regeneratingWeekId = null, message = null)
    }

    /** Opens the generation for the latest saved week of a block; its new version replaces the week on approval (§2). */
    fun prepareWeekRegeneration(programId: String, weekId: String) {
        regenerationWeek = programId to weekId
        mutableUi.value = mutableUi.value.copy(regeneratingId = null, regeneratingWeekId = weekId, message = null)
    }

    fun cancelRegeneration() {
        val ofWeek = regenerationWeek != null
        regenerationWeek = null
        mutableUi.value = mutableUi.value.copy(regeneratingId = null, regeneratingWeekId = null)
        // The screen was showing that week's own brief: it goes back to the next one.
        if (ofWeek) refresh()
    }

    /**
     * Regenerates a pending proposal with the user's feedback (§2). The previous version goes to the agent as the
     * reference to correct. It is removed only after the new version is saved, so a failure keeps it available.
     */
    fun regenerate(importId: String, feedback: String) = operation(generating = true) { regenerateNow(importId, feedback) }

    private suspend fun regenerateNow(importId: String, feedback: String) {
        app.proposals.restore(); app.exchanges.restore(); app.programs.restore()
        if (app.proposals.decisionFor(importId) != null) throw AgentException("Solo se regenera una propuesta pendiente.")
        val previous = app.exchanges.archive.value.packages.find { it.importId == importId && it.proposal != null }
            ?: throw AgentException("La propuesta ya no está guardada.")
        val proposal = previous.proposal!!
        // A version of a week that is already saved is made again as that week: the next one of the plan is another.
        val saved = PlanOutlines.programWeeks(app.programs.library.value.programs.find { it.id == proposal.programId }).any { it.second.id == proposal.week.id }
        startGeneration(feedback, supersedes = importId, regenerates = if (saved) proposal.programId to proposal.week.id else null, previous = proposal)
    }

    private suspend fun startGeneration(note: String, supersedes: String?, regenerates: Pair<String, String>?, previous: WeekProposal? = null) {
        discard()
        replacing = supersedes
        mutableUi.value = mutableUi.value.copy(savedWeek = null, savedImportId = null, savedDigest = null, savedPlan = null, questions = null)
        val key = app.apiKey.key() ?: throw AgentException("Guarda primero tu llave API de Claude.")
        // Everything here is decided with the whole history; only what is sent has its older weeks summarised.
        val local = withContext(Dispatchers.Default) { app.localContext() }
        val context = local.full
        app.weekAnnotations.restore()
        val annotations = app.weekAnnotations.annotations.value
        // A regeneration asks for one saved week: its brief replaces the next-week brief the context would otherwise carry.
        val brief = if (regenerates == null) context.nextWeeks.firstOrNull()
            ?: throw AgentException("No hay plan activo. Activa uno en Planes de periodización.")
            else {
                val outline = context.outlines.firstOrNull { it.programId == regenerates.first }
                    ?: throw AgentException("El plan de esta semana ya no está activo.")
                val program = context.programs.find { it.id == regenerates.first }
                PlanOutlines.regenerationBrief(outline, program, context.history.sessions, regenerates.second, weekProgress(program, local.sessions, annotations))
            }
        // Another version of a week is never a new plan, even when the cycle ended meanwhile.
        val newCycle = regenerates == null && previous == null && HomePlanner.summary(context.programs, context.outlines, local.sessions, annotations).cycleComplete
        if (!newCycle && previous == null && brief.status == BriefStatus.CYCLE_COMPLETE)
            throw AgentException("Termina de registrar los días de la última semana antes de generar el nuevo plan.")
        if (!newCycle && brief.status != BriefStatus.READY) throw AgentException(brief.message)
        // Building and encoding a long history is kept off the main thread.
        val (contextJson, completeWeeks) = withContext(Dispatchers.Default) {
            val data = local.toPackage(if (regenerates == null) context.nextWeeks else listOf(brief))
            ExchangeCodec.compact.encodeToString(data) to data.context!!.historySummary?.completeWeeks
        }
        mutableUi.value = mutableUi.value.copy(completeWeeks = completeWeeks)
        app.proposals.restore(); app.exchanges.restore()
        val taken = (app.exchanges.archive.value.packages.mapNotNull { it.proposal }.map { it.id to it.version } +
            app.proposals.state.value.decisions.map { it.proposalId to it.version }).toSet()
        val prompt = withContext(Dispatchers.IO) { app.assets.open(if (newCycle) PLAN_PROMPT_ASSET else PROMPT_ASSET).use { it.readBytes().decodeToString() } }
        val opened = chats.open(key, if (newCycle) PlanPrompts.system(prompt) else WeekPrompts.system(prompt))
        chat = opened; week = brief.weekNumber
        if (newCycle) {
            val archived = app.exchanges.archive.value.packages.mapNotNull { it.outline }
            val started = PlanGeneration(opened, context, archived, cycleComplete = newCycle)
            planGeneration = started
            show(started.start(contextJson, LocalDate.now().toString(), note))
        } else {
            // Regenerating is asking to replace the saved week, so finding it in the program is expected. Approving still asks.
            val started = WeekGeneration(opened, brief, taken, { p -> app.proposals.check(p).blocking
                .filterNot { it.code == "WEEK_EXISTS" && p.week.id == regenerates?.second }.map { it.message } }, replaces = regenerates?.second,
                doubts = { p -> app.proposals.check(p).warnings.filter { it.code == "LOAD_COPIED" }.map { it.message } })
            generation = started
            show(started.start(contextJson, LocalDate.now().toString(), note, previous))
        }
    }

    /** [answers] are in the order of the questions shown. */
    fun answer(answers: List<String>) = operation(generating = true) {
        val questions = mutableUi.value.questions ?: return@operation
        if (answers.size != questions.size || answers.any { it.isBlank() }) throw AgentException("Responde todas las preguntas.")
        val paired = questions.zip(answers.map { WeekPrompts.note(it).orEmpty() })
        show(planGeneration?.answer(paired) ?: generation?.answer(paired)
            ?: throw AgentException("La generación ya no está activa. Vuelve a generar."))
    }

    /**
     * Stops a call in flight, or drops the questions waiting for answers. The screen stays busy until the interrupted
     * call has really ended (see [operation]), so a new generation cannot overlap it.
     */
    fun cancel() {
        val running = job?.takeIf { it.isActive && ui.value.generating }
        if (running != null) running.cancel()
        else if (!ui.value.busy) {
            discard()
            mutableUi.value = mutableUi.value.copy(questions = null, message = CANCELLED)
        }
    }

    private suspend fun show(step: GenerationStep) {
        when (step) {
            is GenerationStep.Questions -> mutableUi.value = mutableUi.value.copy(questions = step.questions,
                message = "Claude necesita tus respuestas antes de proponer ${if (planGeneration != null) "el nuevo plan" else "la semana"}.")
            is GenerationStep.Proposal -> {
                val superseded = replacing
                replacing = null
                regenerationWeek = null
                app.exchanges.save(step.pkg)
                // Only one pending version stays for approval: the new one is saved first, then the old one is removed (§2).
                superseded?.let { app.exchanges.removeSuperseded(it) }
                // Shown as saved at once: a cancellation or a failed reload after this point must not hide it.
                val plan = step.pkg.outline
                mutableUi.value = mutableUi.value.copy(questions = null, savedWeek = week, savedImportId = step.pkg.importId.takeIf { plan == null },
                    savedPlan = plan?.name, regeneratingId = null, regeneratingWeekId = null,
                    message = if (plan != null) "Nuevo plan de 12 semanas guardado. Revísalo y actívalo en Planes de periodización."
                        else "Propuesta de la semana $week guardada. Queda pendiente de tu aprobación.")
                discard(); load()
                if (plan == null) mutableUi.value = mutableUi.value.copy(savedDigest = digest(step.pkg.importId))
            }
        }
    }

    /** Only a preview of the review: a proposal that cannot be compared is still saved and can be opened. */
    private suspend fun digest(importId: String): String? = try { app.proposals.evaluate(importId).digest() }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private suspend fun load() {
        // An unreadable key is reported, and the rest of the screen still loads so it can be replaced.
        val keyProblem = try { app.apiKey.restore(); null } catch (e: AgentException) { e.message }
        // Only the plan and its brief are needed to draw the screen; the full context is built when generating.
        val regenerating = regenerationWeek
        var refused: String? = null
        var completeWeeks: Int? = null
        val (outline, brief, cycleReady) = withContext(Dispatchers.Default) {
            app.outlines.restore(); app.programs.restore(); app.repository.restore(); app.weekAnnotations.restore()
            val active = app.outlines.outlines.value.active.firstOrNull()
            val states = (app.repository.archived.value.sessions + app.repository.state.value).distinctBy { it.sessionId }
            val sessions = states.mapNotNull { it.toSessionResult() }
            val summary = HomePlanner.summary(app.programs.library.value.programs, app.outlines.outlines.value.active, states, app.weekAnnotations.annotations.value)
            Triple(active, active?.let { o ->
                val program = app.programs.library.value.programs.find { it.id == o.programId }
                val progress = weekProgress(program, states, app.weekAnnotations.annotations.value)
                // A saved week that is regenerated has its own brief: it is ready even when nothing in it was trained yet.
                regenerating?.takeIf { it.first == o.programId }?.let { (_, weekId) ->
                    try { PlanOutlines.regenerationBrief(o, program, sessions, weekId, progress) }
                    catch (e: IllegalArgumentException) { refused = e.message; null }
                } ?: PlanOutlines.brief(o, program, sessions, progress)
            }.also { brief ->
                if (HistorySummaries.summarises(states, app.programs.library.value.programs, listOfNotNull(brief))) completeWeeks = HistorySummaries.COMPLETE_WEEKS
            }, summary.cycleComplete && (regenerating == null || refused != null))
        }
        // Asked for while this was loading: the refresh that came with it was ignored, so what was read is of another week.
        if (regenerationWeek != regenerating) return load()
        if (refused != null) {
            regenerationWeek = null
            mutableUi.value = mutableUi.value.copy(regeneratingWeekId = null)
        }
        app.proposals.restore(); app.exchanges.restore()
        val decided = app.proposals.state.value.decisions.map { it.importId }.toSet()
        mutableUi.value = mutableUi.value.copy(ready = true, key = app.apiKey.status.value, outline = outline,
            brief = brief, cycleReady = cycleReady, completeWeeks = completeWeeks,
            pending = app.exchanges.archive.value.packages.count { it.proposal?.programId == outline?.programId && outline != null && it.importId !in decided },
            message = keyProblem ?: refused ?: mutableUi.value.message)
    }

    private fun discard() {
        try { chat?.close() } catch (_: Exception) { }
        chat = null; generation = null; planGeneration = null; week = null
    }

    override fun onCleared() { discard() }

    private fun operation(generating: Boolean = false, block: suspend () -> Unit) {
        if (ui.value.busy) return
        mutableUi.value = mutableUi.value.copy(busy = true, generating = generating, message = null)
        job = viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) {
                if (generating && mutableUi.value.savedWeek == null && mutableUi.value.savedPlan == null) mutableUi.value = mutableUi.value.copy(questions = null, message = CANCELLED)
                throw e
            }
            // AgentException, and validation and proposal errors, are already worded for the user.
            catch (e: AgentException) { mutableUi.value = mutableUi.value.copy(message = e.message) }
            catch (e: IllegalArgumentException) { mutableUi.value = mutableUi.value.copy(message = e.message) }
            // Data that cannot be read already takes the place of the screen, and Ajustes shows this message next to the key.
            catch (e: Exception) {
                if (e.unreadableData() == null) mutableUi.value = mutableUi.value.copy(message = "No se pudo completar la generación. Tus datos se conservan. Reintenta.")
            }
            finally {
                // Without questions waiting there is no conversation to continue: close the client.
                if (mutableUi.value.questions == null) discard()
                mutableUi.value = mutableUi.value.copy(busy = false, generating = false)
            }
        }
    }

    private companion object {
        const val PROMPT_ASSET = "prompts/week-proposal.txt"
        const val PLAN_PROMPT_ASSET = "prompts/next-cycle.txt"
        const val CANCELLED = "Generación cancelada."
    }
}
