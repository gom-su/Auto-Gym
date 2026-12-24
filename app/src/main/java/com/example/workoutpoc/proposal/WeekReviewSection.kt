package com.example.workoutpoc.proposal

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.workoutpoc.ui.AppIcons
import com.example.workoutpoc.ui.ContentCard
import com.example.workoutpoc.ui.QuietAction
import com.example.workoutpoc.ui.SupportingText
import com.example.workoutpoc.ui.theme.AppTheme
import com.example.workoutpoc.ui.theme.Spacing
import com.example.workoutpoc.ui.theme.tabular

private fun Direction?.icon(): ImageVector = when (this) {
    null -> AppIcons.Equal; Direction.UP -> AppIcons.Up; Direction.DOWN -> AppIcons.Down; Direction.SWAP -> AppIcons.Swap
    Direction.NEW -> AppIcons.Add; Direction.REMOVED -> AppIcons.Remove; Direction.ADJUST -> AppIcons.Tune
}

/** The mark that says which way something moves. Its shape carries the meaning; "no change" has no filled circle. */
@Composable
fun DirectionMark(direction: Direction?, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val (container, content) = when (direction) {
        null -> Color.Transparent to c.onSurfaceVariant
        Direction.UP -> c.primaryContainer to c.onPrimaryContainer
        Direction.DOWN -> c.tertiaryContainer to c.onTertiaryContainer
        else -> c.secondaryContainer to c.onSecondaryContainer
    }
    Surface(modifier.size(28.dp), shape = CircleShape, color = container, contentColor = content) {
        Box(contentAlignment = Alignment.Center) { Icon(direction.icon(), contentDescription = null, Modifier.size(18.dp)) }
    }
}

/** How the week differs from the last one, in counts. The marks are the ones each exercise carries below. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TallyRow(tally: Tally, modifier: Modifier = Modifier) {
    if (!tally.compared || tally.counts.isEmpty()) { SupportingText(tally.sentence() + ".", modifier); return }
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        (tally.counts.map { (d, n) -> Triple(d as Direction?, n, d.label(n)) } + listOfNotNull(if (tally.same > 0) Triple(null, tally.same, sameLabel(tally.same)) else null))
            .forEach { (direction, count, label) ->
                Row(Modifier.semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    DirectionMark(direction)
                    Text("$count $label", style = MaterialTheme.typography.titleMedium.tabular(),
                        color = if (direction == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                }
            }
    }
}

/** "60 → 65 kg": the new value stands out, the old one stays readable beside it. */
@Composable
fun ValueChangeText(value: ValueChange, modifier: Modifier = Modifier) {
    val muted = SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Normal)
    val small = muted.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize)
    val spoken = listOf(value.prefix, "de ${value.before} a ${value.after}", value.unit).filter { it.isNotEmpty() }.joinToString(" ")
    Text(buildAnnotatedString {
        if (value.prefix.isNotEmpty()) withStyle(small) { append("${value.prefix} ") }
        withStyle(muted) { append("${value.before} → ") }
        append(value.after)
        if (value.unit.isNotEmpty()) withStyle(small) { append(" ${value.unit}") }
    }, modifier.semantics { contentDescription = spoken }, style = MaterialTheme.typography.titleLarge.tabular())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ValueChanges(values: List<ValueChange>) {
    if (values.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xl)) { values.forEach { ValueChangeText(it) } }
}

/**
 * One rule result next to what it is about: what was found and what can be done. A block is a filled box; a warning
 * is a line with its icon, because the summary at the top already asked for attention and the change matters more here.
 */
@Composable
fun NoticeNote(notice: Notice, modifier: Modifier = Modifier, text: String = notice.text) {
    val blocking = notice.severity == Severity.BLOCKING
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small,
        color = if (blocking) MaterialTheme.colorScheme.errorContainer else Color.Transparent,
        contentColor = if (blocking) MaterialTheme.colorScheme.onErrorContainer else LocalContentColor.current) {
        Row(if (blocking) Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm) else Modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Icon(if (blocking) AppIcons.Error else AppIcons.Warning, contentDescription = if (blocking) "Bloqueo" else "Aviso", Modifier.padding(top = 1.dp).size(18.dp),
                tint = if (blocking) LocalContentColor.current else AppTheme.extended.warning)
            NoticeText(notice, text)
        }
    }
}

@Composable
internal fun NoticeText(notice: Notice, text: String = notice.text) {
    var technical by rememberSaveable(notice.code, notice.text) { mutableStateOf(false) }
    Column {
        Text(buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text) }
            notice.advice?.let { append(" $it") }
        }, style = MaterialTheme.typography.bodyMedium)
        notice.technical?.let { exact ->
            TextButton({ technical = !technical }, contentPadding = PaddingValues(0.dp), modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current)) { Text(if (technical) "Ocultar detalle técnico" else "Ver detalle técnico") }
            if (technical) Text(exact, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun CommentNote(comment: ReviewedComment) {
    val lead = "Tu comentario" + (comment.set?.let { " en la serie $it" } ?: "") + (comment.origin?.let { " ($it)" } ?: "")
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Icon(AppIcons.Edit, contentDescription = null, Modifier.padding(top = 2.dp).size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("$lead: ${comment.text}", style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * One day of the week: every exercise once, with its change, and the rest of the prescription quiet beside it. In a week
 * the plan marks as [deload], what goes down needs no reason of the agent.
 */
@Composable
fun DayReviewCard(day: ReviewedDay, compared: Boolean, targets: Map<String, BringIntoViewRequester> = emptyMap(), onAsk: ((String) -> Unit)? = null, deload: Boolean = false) {
    ContentCard {
        Text(day.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        day.comments.forEach { CommentNote(it) }
        day.notices.forEach { NoticeNote(it, targets[it.dayId]?.let { t -> Modifier.bringIntoViewRequester(t) } ?: Modifier) }
        day.exercises.forEachIndexed { i, ex ->
            if (i > 0) RowDivider(compared)
            ExerciseReviewRow(ex, compared, targets[ex.id]?.let { t -> Modifier.bringIntoViewRequester(t) } ?: Modifier, onAsk, deload)
        }
        CardioReviewRow(day, compared, divided = day.exercises.isNotEmpty())
    }
}

@Composable
private fun CardioReviewRow(day: ReviewedDay, compared: Boolean, divided: Boolean) {
    val change = day.cardioChange
    if (day.cardio == null && change == null) return
    if (divided) RowDivider(compared)
    Row(Modifier.fillMaxWidth().padding(vertical = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
        if (compared) DirectionMark(change?.direction, Modifier.semantics { contentDescription = change?.direction?.label() ?: sameLabel(1) })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Cardio", style = if (change != null || !compared) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge)
            change?.let { ValueChanges(it.values) }
            Text(unbroken(day.cardio ?: "Ya no hay en este día"), style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            change?.let { c ->
                if (c.values.isEmpty() || c.replaces != null || c.direction == Direction.REMOVED)
                    Text(unbroken(if (c.before.isEmpty()) "Nuevo en este día" else "Antes: ${c.before.joinToString()}"), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** Starts under the names, past the marks. */
@Composable
private fun RowDivider(compared: Boolean) =
    HorizontalDivider(Modifier.padding(start = if (compared) 40.dp else 0.dp), color = MaterialTheme.colorScheme.outlineVariant)

/**
 * One exercise. Closed, it answers what changes, why, and what to do in the gym; open, it adds the previous
 * prescription, the agent's words in full and what the device has recorded.
 */
@Composable
private fun ExerciseReviewRow(ex: ReviewedExercise, compared: Boolean, modifier: Modifier, onAsk: ((String) -> Unit)?, deload: Boolean) {
    var open by rememberSaveable(ex.id) { mutableStateOf(false) }
    val change = ex.change
    val removed = change?.direction == Direction.REMOVED
    Column(modifier.fillMaxWidth().animateContentSize()) {
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .clickable(onClickLabel = if (open) "Ver menos" else "Ver el detalle") { open = !open }
            .semantics { stateDescription = if (open) "Abierto" else "Cerrado" }
            .heightIn(min = 48.dp).padding(vertical = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            if (compared) DirectionMark(change?.direction, Modifier.semantics { contentDescription = change?.direction?.label() ?: sameLabel(1) })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(ex.name, Modifier.weight(1f), style = if (change != null || !compared) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge)
                    Icon(if (open) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when (change?.direction) {
                    Direction.SWAP -> Text("En lugar de ${change.replaces ?: "otro ejercicio"}", style = MaterialTheme.typography.bodyMedium)
                    Direction.NEW -> Text("Nuevo en este día", style = MaterialTheme.typography.bodyMedium)
                    Direction.REMOVED -> Text("Ya no está en este día", style = MaterialTheme.typography.bodyMedium)
                    else -> Unit
                }
                change?.let { ValueChanges(it.values) }
                change?.loadNote?.let { SupportingText(it) }
                ex.sets.forEach { SetGroupLine(it) }
                if (removed) change.before.forEach { SupportingText(unbroken("Antes: $it")) }
                val reason = ex.reason
                when {
                    reason != null -> Text(reason, Modifier.padding(top = Spacing.xs), style = MaterialTheme.typography.bodyMedium,
                        color = if (change == null && compared) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                    ex.reasonOnDay != null -> SupportingText("Mismo motivo que en ${ex.reasonOnDay}.")
                    // The rule about missing reasons says it already when it is on.
                    change != null && !change.onlyUnit && !(deload && change.direction == Direction.DOWN) && ex.notices.none { it.code == "UNEXPLAINED_CHANGE" } -> SupportingText("Sin motivo del agente.")
                }
            }
        }
        Column(Modifier.padding(start = if (compared) 40.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (open) ExerciseDetail(ex, removed)
            ex.notices.forEach { NoticeNote(it) }
            ex.comments.forEach { CommentNote(it) }
            if (open && onAsk != null) QuietAction("Pedir un cambio", { onAsk(ex.name) }, Modifier.offset(x = (-12).dp), icon = AppIcons.Edit)
            else if (ex.notices.isNotEmpty() || ex.comments.isNotEmpty()) Spacer(Modifier.height(Spacing.xs))
        }
    }
}

@Composable
private fun SetGroupLine(group: SetGroup) {
    Text(unbroken((group.label?.let { "$it: " } ?: "") + group.text), style = MaterialTheme.typography.bodyMedium.tabular(),
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ExerciseDetail(ex: ReviewedExercise, removed: Boolean) {
    @Composable fun fact(label: String, lines: List<String>) = Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        lines.forEach { Text(unbroken(it), style = MaterialTheme.typography.bodyMedium.tabular()) }
    }
    ex.change?.before?.takeIf { it.isNotEmpty() && !removed }?.let { fact("Antes", it) }
    ex.statement?.let { fact("Lo que indica el agente", listOf(it)) }
    ex.change?.evidence?.let { fact("Lo que tienes registrado", listOf(it)) }
}
