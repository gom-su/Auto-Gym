package com.example.workoutpoc.proposal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.workoutpoc.agent.GenerateUiState
import com.example.workoutpoc.agent.QuestionsForm
import com.example.workoutpoc.exchange.ExchangePackage
import com.example.workoutpoc.ui.*
import com.example.workoutpoc.ui.theme.AppTheme
import com.example.workoutpoc.ui.theme.Spacing
import kotlinx.coroutines.launch

private fun DecisionStatus?.tone() = when (this) { null -> Tone.Warning; DecisionStatus.APPROVED -> Tone.Success; DecisionStatus.REJECTED -> Tone.Error }
private fun DecisionStatus?.label() = when (this) { null -> "Pendiente"; DecisionStatus.APPROVED -> "Aprobada"; DecisionStatus.REJECTED -> "Rechazada" }

/** What the regeneration started from this review can do; the generation itself lives in GenerateViewModel. */
class RegenerationActions(
    val proposal: (importId: String, feedback: String) -> Unit = { _, _ -> },
    val savedWeek: (programId: String, weekId: String, feedback: String) -> Unit = { _, _, _ -> },
    val answer: (List<String>) -> Unit = {}, val stop: () -> Unit = {}, val addKey: () -> Unit = {}
)

@Composable
fun ProposalScreen(state: ProposalState, ui: ProposalUiState, onBack: () -> Unit, onRetry: () -> Unit,
                   onSelect: (String?) -> Unit, onApprove: () -> Unit, onReject: () -> Unit, onSaveRules: (RuleSettings) -> Unit,
                   onAddExpectation: (Expectation) -> Unit = {}, onManualOutcome: (String, Outcome?, String?) -> Unit = { _, _, _ -> },
                   onReplacePreview: (Boolean) -> Unit = {}, generation: GenerateUiState = GenerateUiState(), regeneration: RegenerationActions = RegenerationActions()) {
    var editingRules by rememberSaveable { mutableStateOf(false) }
    when {
        ui.selected != null -> ProposalDetail(state, ui, ui.selected, onSelect, onApprove, onReject, onAddExpectation, onManualOutcome, onReplacePreview, generation, regeneration)
        editingRules -> {
            BackHandler(!ui.busy) { editingRules = false }
            AppScreen("Reglas de validación", "Volver a las propuestas", { editingRules = false }, backEnabled = !ui.busy, busy = ui.busy, message = ui.message, drillUp = true) {
                item { RuleEditor(state.rules, !ui.busy && ui.ready, onSaveRules) }
            }
        }
        else -> ProposalList(state, ui, onBack, onRetry, onSelect) { editingRules = true }
    }
}

@Composable
private fun ProposalList(state: ProposalState, ui: ProposalUiState, onBack: () -> Unit, onRetry: () -> Unit, onSelect: (String?) -> Unit, onRules: () -> Unit) {
    val decided = remember(state.decisions) { state.decisions.associateBy { it.importId } }
    val pending = ui.proposals.filter { it.importId !in decided }.sortedByDescending { it.createdAt }
    AppScreen("Propuestas de semana", "Volver a Programas", onBack, backEnabled = !ui.busy, busy = ui.busy, message = ui.message, listState = rememberViewListState(null)) {
        if (!ui.ready && !ui.busy) item { RetryAction("Reintentar propuestas", onRetry, enabled = !ui.busy) }
        item { SectionHeader("Pendientes de tu decisión") }
        if (pending.isEmpty() && ui.ready) item { EmptyState("No hay nada por decidir. Genera la semana en Agente, o importa la propuesta de tu agente externo.", icon = AppIcons.Bolt) }
        items(pending, key = { it.importId }) { p ->
            NavRow(p.proposal!!.week.name, { onSelect(p.importId) }, enabled = !ui.busy, icon = AppIcons.Bolt,
                supporting = listOfNotNull(ui.digests[p.importId], originText(p)).joinToString("\n"))
        }
        item { SectionHeader("Historial de decisiones") }
        if (state.decisions.isEmpty()) item { EmptyState("Aún no hay decisiones.", icon = AppIcons.History) }
        items(state.decisions.sortedByDescending { it.decidedAtMillis }, key = { "decision-${it.importId}" }) { d ->
            DecisionRow(d, ui.proposals.find { it.importId == d.importId }, ui.saved, enabled = !ui.busy) { onSelect(d.importId) }
        }
        if (state.expectations.isNotEmpty()) item {
            val counts = Outcome.entries.associateWith { o -> state.expectations.count { (ui.results[it.id]?.outcome ?: Outcome.PENDING) == o } }
            ContentCard {
                Text("Resultados esperados", style = MaterialTheme.typography.titleMedium)
                SupportingText(counts.filterValues { it > 0 }.map { (o, n) -> "${o.label}: $n" }.joinToString(" · "))
            }
        }
        item { SectionHeader("Ajustes de la revisión") }
        item { NavRow("Reglas de validación", onRules, icon = AppIcons.Tune, supporting = "Qué te avisa y qué bloquea una propuesta") }
    }
}

private fun originText(p: ExchangePackage) = listOfNotNull(p.proposal?.source, isoDateText(p.createdAt)).joinToString(", ")

private fun ProposalDecision.title(pkg: ExchangePackage?, saved: SavedNames) = weekName ?: pkg?.proposal?.week?.name ?: saved.weeks[weekId] ?: "Propuesta de semana"
private fun ProposalDecision.reviewed() = changes.ifEmpty { WeekChanges.fromExplanations(explanations) }
private fun ProposalDecision.compared() = differences.none { it.startsWith(NO_BASE) }

/**
 * One decision of the history (AG-03). It opens the week as it was decided; when the proposal itself is no longer
 * stored, the record kept in the decision opens in place.
 */
@Composable
private fun DecisionRow(d: ProposalDecision, pkg: ExchangePackage?, saved: SavedNames, enabled: Boolean, onOpen: () -> Unit) {
    val changes = remember(d) { d.reviewed() }
    val tally = remember(d, pkg) { tally(pkg?.proposal?.week ?: com.example.workoutpoc.planning.WeekPlan(d.weekId, "", 1, emptyList()), changes, d.compared()) }
    val supporting = "${dateText(d.decidedAtMillis)}\n${tally.sentence()}"
    if (pkg != null) {
        NavRow(d.title(pkg, saved), onOpen, enabled = enabled, supporting = supporting, badge = { StatusPill(d.status.label(), d.status.tone()) })
        return
    }
    var open by rememberSaveable(d.importId) { mutableStateOf(false) }
    ContentCard(Modifier.clickable(onClickLabel = if (open) "Ver menos" else "Ver el registro") { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Column(Modifier.weight(1f)) {
                Text(d.title(null, saved), style = MaterialTheme.typography.bodyLarge)
                SupportingText(supporting, small = true)
            }
            StatusPill(d.status.label(), d.status.tone())
            Icon(if (open) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) {
            changes.forEach { c ->
                Row(Modifier.padding(top = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    DirectionMark(c.direction, Modifier.semantics { contentDescription = c.direction.label() })
                    Column(Modifier.weight(1f)) {
                        Text(if (c.exerciseId == null) "Cardio, ${c.name}" else c.name, style = MaterialTheme.typography.titleMedium)
                        c.replaces?.let { Text("En lugar de $it", style = MaterialTheme.typography.bodyMedium) }
                        ValueChanges(c.values)
                        c.loadNote?.let { SupportingText(it) }
                        c.reason?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            DecisionFacts(d)
        }
    }
}

/** What was accepted with the decision and what it did, in the words shown at that moment. */
@Composable
private fun DecisionFacts(d: ProposalDecision) {
    if (d.replacedWeek) SupportingText("Reemplazó la semana guardada" + when (d.deletedRecords) { 0 -> "."; 1 -> " y borró 1 sesión registrada."; else -> " y borró ${d.deletedRecords} sesiones registradas." })
    if (d.warnings.isNotEmpty()) Column(Modifier.padding(top = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(if (d.status == DecisionStatus.APPROVED) "Avisos que aceptaste" else "Avisos que tenía", style = MaterialTheme.typography.titleSmall)
        d.warnings.map(::plainText).distinct().forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

/** Sentences of the comparison that are about the week, not an exercise. Decisions store them with the rest. */
private const val NO_BASE = "Sin semana base"
private val WEEK_FACTS = listOf("Crea el programa", "Empieza el bloque", "Días:")

@Composable
private fun ProposalDetail(state: ProposalState, ui: ProposalUiState, importId: String, onSelect: (String?) -> Unit, onApprove: () -> Unit, onReject: () -> Unit,
                           onAddExpectation: (Expectation) -> Unit, onManualOutcome: (String, Outcome?, String?) -> Unit, onReplacePreview: (Boolean) -> Unit,
                           generation: GenerateUiState, regeneration: RegenerationActions) {
    val evaluation = ui.evaluation?.takeIf { ui.evaluatedId == importId }
    val decision = state.decisions.find { it.importId == importId }
    val approved = decision?.status == DecisionStatus.APPROVED
    val list = rememberViewListState(importId)
    val scope = rememberCoroutineScope()

    var writing by rememberSaveable(importId) { mutableStateOf(false) }
    var feedback by rememberSaveable(importId, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    val mine = generation.regeneratingId == importId || (approved && generation.regeneratingWeekId == decision.weekId)
    val running = mine && generation.generating
    val questions = generation.questions.takeIf { mine }
    val canAsk = decision == null || approved
    fun ask(exercise: String?) {
        val text = listOf(feedback.text.trimEnd(), exercise?.let { "$it: " } ?: "").filter { it.isNotEmpty() }.joinToString("\n")
        feedback = TextFieldValue(text, TextRange(text.length)); writing = true
    }
    // The form of questions opens at the top of the review: bring it into view when it arrives.
    LaunchedEffect(questions != null) { if (questions != null) { writing = false; list.animateScrollToItem(0) } }

    BackHandler(!ui.busy) { if (writing) writing = false else onSelect(null) }

    val review = remember(evaluation, decision, ui.comments, ui.saved) {
        evaluation?.let { e ->
            val p = e.proposal
            if (decision == null) buildReviewedWeek(p.week, p.programId, ui.comments, e.changes, e.issues, p.reasons, p.differences, ui.saved, e.base != null)
            // A decided week is shown with what was compared then: the program has moved on since.
            else buildReviewedWeek(p.week, p.programId, ui.comments, decision.reviewed(), emptyList(), decision.reasons, decision.statedDifferences, ui.saved, decision.compared())
        }
    }
    val targets = remember(review) { review?.days.orEmpty().flatMap { d -> d.exercises.map { it.id } + d.id }.associateWith { BringIntoViewRequester() } }

    AppScreen("Propuesta de semana", "Ver todas las propuestas", { onSelect(null) }, backEnabled = !ui.busy, busy = ui.busy || running,
        message = ui.message ?: generation.message.takeIf { mine }, listState = list, drillUp = true,
        bottomBar = if (evaluation == null || review == null) null else ({
            when {
                running || questions != null -> RegeneratingBar(if (running) 0 else questions?.size ?: 0, { scope.launch { list.animateScrollToItem(0) } }, regeneration.stop)
                writing && canAsk -> FeedbackBar(feedback, { feedback = it }, generation.key.present || !generation.ready,
                    generation.ready && (generation.busy || generation.questions != null), !ui.busy && generation.ready, approved,
                    regeneration.addKey, { writing = false }) {
                    writing = false
                    if (decision == null) regeneration.proposal(importId, feedback.text) else regeneration.savedWeek(decision.programId, decision.weekId, feedback.text)
                }
                decision == null -> DecisionBar(evaluation, ui.replacePreview, !ui.busy, onApprove, onReplacePreview) { ask(null) }
            }
        })) {
        if (evaluation == null || review == null) return@AppScreen
        val p = evaluation.proposal
        // Built as a list first, so a notice at the top knows the position of the day it leads to.
        val sections = mutableListOf<Pair<String, @Composable () -> Unit>>()
        fun section(key: String, content: @Composable () -> Unit) { sections += key to content }
        fun jump(notice: Notice) {
            val day = review.days.find { d -> d.id == notice.dayId && notice.exerciseId == null || d.exercises.any { notice in it.notices } } ?: return
            val target = day.exercises.find { notice in it.notices }?.id ?: day.id
            scope.launch {
                list.animateScrollToItem(sections.indexOfFirst { it.first == "day-${day.id}" })
                targets[target]?.bringIntoView()
            }
        }
        if (questions != null) section("questions") {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                SectionHeader("Preguntas de Claude", supporting = "Las necesita para rehacer esta semana.")
                QuestionsForm(questions, enabled = !generation.busy, regeneration.answer, onCancel = null)
            }
        }
        section("header") { ReviewHeader(evaluation, decision, review) }
        attention(review, ::section, ::jump)
        if (review.agentNotes.isNotEmpty()) section("agent") { AgentNotes(review.agentNotes) }
        if (review.comments.isNotEmpty()) section("comments") {
            ContentCard { Text("Tus comentarios", style = MaterialTheme.typography.titleMedium); review.comments.forEach { CommentNote(it) } }
        }
        review.days.forEach { day -> section("day-${day.id}") {
            DayReviewCard(day, review.tally.compared, targets, if (canAsk && !running && questions == null) ({ ask(it) }) else null, evaluation.plannedWeek?.deload == true) } }
        if (review.gone.isNotEmpty()) section("gone") {
            DayReviewCard(ReviewedDay("gone", "Ya no están en la semana", null, null, review.gone, emptyList(), emptyList()), true) }

        if (decision == null) section("end") {
            Column {
                // Already gone from the list when its new version has just been saved.
                ui.proposals.find { it.importId == importId }?.let { SupportingText("Propuesta de ${originText(it)}. Versión ${p.version}.", small = true) }
                QuietAction("Rechazar propuesta", onReject, Modifier.offset(x = (-12).dp), enabled = !ui.busy && !running, destructive = true)
            }
        } else {
            if (decision.warnings.isNotEmpty() || decision.replacedWeek) section("facts") { ContentCard { DecisionFacts(decision) } }
            // Only the latest week of a block can be regenerated; the generation reports it when it is not (decision §2).
            if (approved && !writing && !running && questions == null) section("again") {
                SecondaryAction("Regenerar con feedback", { ask(null) }, enabled = !ui.busy) }
            if (approved) section("expectations") {
                ExpectationSection(decision.importId, p, state.expectations.filter { it.importId == decision.importId }, ui.results, !ui.busy, onAddExpectation, onManualOutcome) }
            section("today") { TodayRules(evaluation) }
        }
        items(sections, key = { it.first }) { it.second() }
    }
}

/** Which week this is, what it is compared with and how it differs, before any detail. */
@Composable
private fun ReviewHeader(evaluation: ProposalEvaluation, decision: ProposalDecision?, review: ReviewedWeek) {
    val planned = evaluation.plannedWeek.takeIf { decision == null }
    val place = listOfNotNull(evaluation.blockName, planned?.let { "semana ${it.number} de ${evaluation.plannedWeeks}" + if (it.deload) ", de descarga" else "" }).joinToString(", ")
    val base = if (decision == null) evaluation.base?.name else decision.baseName
    val facts = (decision?.differences ?: evaluation.differences).filter { d -> WEEK_FACTS.any { d.startsWith(it, ignoreCase = true) } }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(review.name, Modifier.weight(1f).semantics { heading() },
                    style = if (review.name.length > 24) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium)
                Box(Modifier.padding(top = Spacing.xs)) { StatusPill(decision?.status.label(), decision?.status.tone()) }
            }
            if (place.isNotEmpty()) SupportingText(place)
            decision?.let { SupportingText("${it.status.label()} el ${dateTimeText(it.decidedAtMillis)}") }
        }
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            base?.let { Text("Frente a $it", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            TallyRow(review.tally)
            val cardio = review.days.filter { it.cardioChange != null }.map { it.name }
            if (cardio.isNotEmpty()) SupportingText("El cardio cambia en ${cardio.joinToString(" y ")}.")
            facts.forEach { SupportingText(it) }
        }
    }
}

/** Blocks and warnings in one place each: what kind, which exercises, and a way to them. */
private fun attention(review: ReviewedWeek, section: (String, @Composable () -> Unit) -> Unit, jump: (Notice) -> Unit) {
    val groups = groupNotices(review.notices)
    if (groups.isEmpty()) return
    val blocked = groups.any { it.severity == Severity.BLOCKING }
    groups.groupBy { it.severity }.forEach { (severity, list) -> section("attention-$severity") {
        val count = list.sumOf { it.notices.size }
        val blocking = severity == Severity.BLOCKING
        val x = AppTheme.extended
        ContentCard(color = if (blocking) MaterialTheme.colorScheme.errorContainer else x.warningContainer,
            contentColor = if (blocking) MaterialTheme.colorScheme.onErrorContainer else x.onWarningContainer) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Icon(if (blocking) AppIcons.Error else AppIcons.Warning, contentDescription = null, Modifier.size(22.dp))
                Text(if (blocking) "No se puede aprobar todavía" else (if (count == 1) "1 aviso" else "$count avisos") + if (blocked) "" else ", puedes aprobar igual",
                    Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            }
            list.forEach { group ->
                val here = group.notices.filter { it in review.ownNotices }
                val there = group.notices - here.toSet()
                here.forEach { NoticeText(it, it.record) }
                if (there.isNotEmpty()) Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Ver en la semana") { jump(there.first()) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Column(Modifier.weight(1f)) {
                        Text(group.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        val about = there.map { it.subject ?: it.text }.distinct()
                        // Each one is also next to its exercise below, so a long list only says how many there are.
                        Text(if (about.size <= 4) about.joinToString(", ") else about.take(3).joinToString(", ") + " y ${about.size - 3} más", style = MaterialTheme.typography.bodyMedium)
                    }
                    Icon(AppIcons.ChevronRight, contentDescription = null)
                }
            }
        }
    } }
}

/** What the agent says about the week as a whole; long notes open in place. */
@Composable
private fun AgentNotes(notes: List<String>) {
    var open by rememberSaveable { mutableStateOf(false) }
    var cut by remember { mutableStateOf(false) }
    ContentCard {
        Text("Lo que dice el agente", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        if (open) notes.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        else Text(notes.joinToString("\n"), style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis, onTextLayout = { cut = it.hasVisualOverflow })
        if (open || cut) QuietAction(if (open) "Leer menos" else "Leer todo", { open = !open }, Modifier.offset(x = (-12).dp))
    }
}

/** A decided week checked again with the rules in force today, out of the way of its record. */
@Composable
private fun TodayRules(evaluation: ProposalEvaluation) {
    var open by rememberSaveable { mutableStateOf(false) }
    val notices = remember(evaluation) { notices(evaluation.issues) }
    ContentCard {
        Text("Con tus reglas de hoy", style = MaterialTheme.typography.titleMedium)
        SupportingText(if (notices.isEmpty()) "Sin bloqueos ni avisos." else noticeCount(evaluation) + ". Tu decisión no cambia.")
        if (notices.isNotEmpty()) QuietAction(if (open) "Ocultar" else "Ver", { open = !open }, Modifier.offset(x = (-12).dp))
        if (open) notices.forEach { NoticeNote(it.copy(advice = null), text = it.record) }
    }
}
