package com.example.workoutpoc.body

import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.workoutpoc.backup.CopiedAction
import com.example.workoutpoc.data.messageOr
import com.example.workoutpoc.ui.*
import com.example.workoutpoc.ui.theme.Spacing
import com.example.workoutpoc.ui.theme.tabular
import com.example.workoutpoc.workoutApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class BodyUiState(val ready: Boolean = false, val busy: Boolean = false, val message: String? = null)

class BodyViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.workoutApp
    private val repo = app.measurements
    val log = repo.log
    private val mutableUi = MutableStateFlow(BodyUiState())
    val ui = mutableUi.asStateFlow()
    init { refresh() }
    fun refresh() = op { repo.restore(); mutableUi.value = mutableUi.value.copy(ready = true) }
    /** The last message was about something else once a form opens. */
    fun clearMessage() { mutableUi.value = mutableUi.value.copy(message = null) }
    /** Stores a visit or its correction. [onSaved] runs only once it is on the device. */
    fun save(change: VisitChange, onSaved: () -> Unit) = op {
        if (change.remove.isNotEmpty() && !app.copyGuard.allows(CopiedAction.DeleteMeasurement)) {
            mutableUi.value = mutableUi.value.copy(message = "No se eliminó nada.")
            return@op
        }
        repo.save(change)
        mutableUi.value = mutableUi.value.copy(message = if (change.save.isEmpty() && !change.isEmpty) "Medición eliminada." else "Medición guardada.")
        onSaved()
    }
    private fun op(block: suspend () -> Unit) {
        if (ui.value.busy) return
        mutableUi.value = mutableUi.value.copy(busy = true, message = null)
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { mutableUi.value = mutableUi.value.copy(message = e.message) }
            catch (e: Exception) { mutableUi.value = mutableUi.value.copy(message = e.messageOr("No se pudieron leer o guardar las mediciones. Tus datos se conservan. Reintenta.")) }
            finally { mutableUi.value = mutableUi.value.copy(busy = false) }
        }
    }
}

/** [BodyScreen]'s open form when it is not correcting a stored visit. */
private const val NEW_VISIT = "new visit"

/** Body composition: one form per visit, a trend per comparable series, and the visits themselves, newest first. */
@Composable
fun BodyScreen(log: MeasurementLog, ui: BodyUiState, onBack: () -> Unit, onRetry: () -> Unit,
               onSave: (VisitChange, () -> Unit) -> Unit, onOpenForm: () -> Unit = {}) {
    val zone = remember { ZoneId.systemDefault() }
    val visits = remember(log) { visits(log, zone) }
    // An older measure taken only once is no trend; it stays in its visit.
    val trends = remember(log) { trends(log, zone).filter { it.kind != TrendKind.OLDER || it.points.size > 1 } }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberViewListState(null)
    val editing = visits.find { it.id == open }
    // Until the store has been read a visit being corrected is not known yet: the list shows its progress meanwhile.
    if (ui.ready && (open == NEW_VISIT || editing != null)) {
        VisitFormScreen(log, zone, editing, ui, onClose = { open = null }) { change -> onSave(change) { open = null } }
        return
    }
    AppScreen("Peso y composición corporal", "Volver a Programas", onBack, backEnabled = !ui.busy, busy = ui.busy, message = ui.message, listState = listState) {
        if (!ui.ready && !ui.busy) item { RetryAction("Reintentar mediciones", onRetry, enabled = !ui.busy) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                PrimaryAction("Nueva medición", { onOpenForm(); open = NEW_VISIT }, enabled = ui.ready, icon = AppIcons.Add)
                SupportingText("Tu agente de IA recibe estas mediciones al generar semanas y planes.", small = true)
            }
        }
        if (ui.ready && visits.isEmpty()) item {
            EmptyState("Aún no hay mediciones. Anota peso, grasa, músculo y grasa visceral de una vez; las masas en kg se calculan solas.", icon = AppIcons.Scale)
        }
        if (trends.isNotEmpty()) {
            item { SectionHeader("Tendencias") }
            item { TrendCard(trends) }
        }
        if (visits.isNotEmpty()) item { SectionHeader("Historial") }
        items(visits, key = { it.id }) { v ->
            VisitCard(v, enabled = !ui.busy, onEdit = { onOpenForm(); open = v.id }, onRemove = { removing = v.id })
        }
    }
    visits.find { it.id == removing }?.let { v ->
        AlertDialog(onDismissRequest = { removing = null }, icon = { Icon(AppIcons.Delete, contentDescription = null) },
            title = { Text("¿Eliminar la medición del ${fullDate(v.date)}?") },
            text = { Text("${if (v.measurements.size == 1) "Se borra" else "Se borran"} ${v.measurements.map { it.inWords() }.inWords()}. Antes se guarda una copia de todos tus datos, que puedes restaurar en Ajustes › Respaldo completo.") },
            confirmButton = { QuietAction("Eliminar", {
                removing = null
                onSave(VisitChange(remove = v.measurements.map { it.id }.toSet())) { }
            }, destructive = true) },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancelar") } })
    }
}

/** "peso 81,2 kg", for a sentence. */
internal fun VisitField.inWords(value: Double) = "${title.lowercase()} ${measureText(value, unit)}"
private fun BodyMeasurement.inWords() = field.inWords(value)
internal fun List<String>.inWords() = if (size < 2) joinToString("") else dropLast(1).joinToString(", ") + " y " + last()

private val TrendKind.label: String? get() = when (this) {
    TrendKind.MEASURED -> null
    TrendKind.CALCULATED -> "Calculado con el peso y los porcentajes de cada día"
    TrendKind.OLDER -> "Otras medidas"
}

/** One line per series, so everything is compared at a glance; a line opens its full chart. */
@Composable
private fun TrendCard(trends: List<BodyTrend>) {
    val byTitle = trends.groupBy { it.title }
    fun split(title: String) = byTitle.getValue(title).mapNotNull { it.method }.distinct().size > 1
    ContentCard {
        trends.groupBy { it.kind }.forEach { (kind, all) ->
            kind.label?.let {
                HorizontalDivider(Modifier.padding(vertical = Spacing.xs), color = MaterialTheme.colorScheme.outlineVariant)
                Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            all.forEach { t -> key(t.title, t.unit, t.method) { TrendRow(t, showMethod = split(t.title)) } }
        }
        val split = byTitle.keys.any(::split)
        listOfNotNull(
            "El peso va en una sola línea aunque cambie el método.".takeIf { trends.any { it.joinsMethods } },
            "Grasa, músculo y demás medidas van en una línea por método: sus valores no son comparables entre sí.".takeIf { split }
        ).takeIf { it.isNotEmpty() }?.let { SupportingText(it.joinToString(" "), small = true) }
    }
}

@Composable
private fun TrendRow(t: BodyTrend, showMethod: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val decimals = if (t.kind == TrendKind.CALCULATED) 1 else 2
    val first = t.points.first(); val last = t.points.last()
    val chart = t.points.size > 1
    val zone = remember { ZoneId.systemDefault() }
    fun day(point: TrendPoint): LocalDate = Instant.ofEpochMilli(point.atMillis).atZone(zone).toLocalDate()
    val change = if (chart) "${changeText(last.value - first.value, t.unit, decimals)} desde el ${shortDate(day(first), day(last))}"
        else "Solo el ${shortDate(day(last), LocalDate.now())}"
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .then(if (chart) Modifier.clickable(onClickLabel = if (expanded) "Ocultar gráfica" else "Ver gráfica") { expanded = !expanded } else Modifier)
            .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(buildAnnotatedString {
                    append(t.title)
                    if (showMethod && t.method != null) withStyle(MaterialTheme.typography.bodySmall.toSpanStyle().copy(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
                        append("  ${t.method.label}")
                    }
                }, style = MaterialTheme.typography.bodyLarge)
                SupportingText(change, small = true)
            }
            if (chart && !expanded) TrendLine(t.points, Modifier.width(56.dp).height(28.dp), full = false)
            Text(measureText(last.value, t.unit, decimals), style = MaterialTheme.typography.titleMedium.tabular(), textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 68.dp))
        }
        AnimatedVisibility(expanded && chart) {
            Column(Modifier.padding(bottom = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                TrendLine(t.points, Modifier.fillMaxWidth().height(120.dp).semantics {
                    contentDescription = "${t.title}: " + t.points.joinToString("; ") { "${fullDate(day(it))} ${measureText(it.value, t.unit, decimals)}" }
                }, full = true)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SupportingText(fullDate(day(first)), small = true)
                    SupportingText(fullDate(day(last)), small = true)
                }
                SupportingText("Mínimo ${measureText(t.points.minOf { it.value }, t.unit, decimals)} · máximo ${measureText(t.points.maxOf { it.value }, t.unit, decimals)}", small = true)
            }
        }
    }
}

/** The points joined by a line; [full] adds the grid and a mark per point. X is proportional to time, so uneven intervals look uneven. */
@Composable
private fun TrendLine(points: List<TrendPoint>, modifier: Modifier, full: Boolean) {
    val min = points.minOf { it.value }; val max = points.maxOf { it.value }
    val line = MaterialTheme.colorScheme.primary; val axis = MaterialTheme.colorScheme.outline
    val grid = MaterialTheme.colorScheme.outlineVariant; val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val start = points.first().atMillis; val span = (points.last().atMillis - start).coerceAtLeast(1)
    Canvas(modifier) {
        val pad = (if (full) 10.dp else 3.dp).toPx(); val w = size.width - 2 * pad; val h = size.height - 2 * pad
        fun at(p: TrendPoint) = Offset(pad + (p.atMillis - start).toFloat() / span * w,
            pad + h - (if (max == min) 0.5f else ((p.value - min) / (max - min)).toFloat()) * h)
        if (full) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
            listOf(0f, 0.5f).forEach { f -> drawLine(grid, Offset(pad, pad + h * f), Offset(pad + w, pad + h * f), 1.dp.toPx(), pathEffect = dash) }
            drawLine(axis, Offset(pad, pad + h), Offset(pad + w, pad + h), 1.dp.toPx())
        }
        points.zipWithNext { a, b -> drawLine(line, at(a), at(b), (if (full) 3.dp else 2.dp).toPx(), cap = StrokeCap.Round) }
        if (full) points.forEach { drawCircle(surface, 6.dp.toPx(), at(it)); drawCircle(line, 4.dp.toPx(), at(it)) }
        else drawCircle(line, 3.dp.toPx(), at(points.last()))
    }
}

/** The three masses in columns, under a [title] that says they were not measured. "—" where an input is missing. */
@Composable
internal fun CalculatedMasses(title: String, masses: Map<CalculatedMass, Double>, unit: MeasureUnit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            CalculatedMass.entries.forEach { mass ->
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
                    Text(masses[mass]?.let { measureText(it, unit, 1) } ?: "—", style = MaterialTheme.typography.titleMedium.tabular())
                    SupportingText(if (mass == CalculatedMass.FAT_FREE) "Libre de grasa" else mass.label, small = true)
                }
            }
        }
    }
}

/** What was measured one day, always in the same four columns so visits can be compared down the list. */
@Composable
private fun VisitCard(v: BodyVisit, enabled: Boolean, onEdit: () -> Unit, onRemove: () -> Unit) {
    val date = fullDate(v.date)
    ContentCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(date, style = MaterialTheme.typography.titleMedium)
                SupportingText(listOfNotNull(
                    v.methods.singleOrNull()?.label ?: v.measurements.groupBy { it.method }.entries.joinToString(" · ") { (method, all) ->
                        "${method.label}: ${all.map { it.field.title.lowercase() }.inWords()}" },
                    v.measurements.mapNotNull { it.fasted }.distinct().singleOrNull()?.let { if (it) "en ayunas" else "sin ayuno" }
                ).joinToString(" · "), small = true)
            }
            IconButton(onClick = onEdit, enabled = enabled) {
                Icon(AppIcons.Edit, contentDescription = "Corregir medición del $date", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove, enabled = enabled) {
                Icon(AppIcons.Delete, contentDescription = "Eliminar medición del $date", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (VisitField.entered.any { v[it] != null }) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            VisitField.entered.forEach { field ->
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
                    val value = v[field]?.value
                    Text(if (value == null) "—" else if (field.unit == MeasureUnit.RATING) numberText(value) else measureText(value, field.unit),
                        style = MaterialTheme.typography.titleMedium.tabular())
                    Text(if (field == VisitField.Visceral) "Visceral" else field.title, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        v.measurements.filterNot { it.field in VisitField.entered }.forEach { LabeledValue(it.field.title, measureText(it.value, it.unit)) }
        if (v.calculated.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.outlineVariant)
            CalculatedMasses("Calculado", v.calculated.associate { it.mass to it.value }, v.calculated.first().unit)
        }
        v.measurements.flatMap { listOfNotNull(it.timeOfDay, it.device, it.notes?.let { n -> "Nota: $n" }) }.distinct()
            .takeIf { it.isNotEmpty() }?.let { SupportingText(it.joinToString(" · "), small = true) }
    }
}
