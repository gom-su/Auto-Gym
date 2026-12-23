package com.example.workoutpoc.body

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.workoutpoc.ui.*
import com.example.workoutpoc.ui.theme.Spacing
import com.example.workoutpoc.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

private val draftJson = Json { allowStructuredMapKeys = true }

/**
 * One visit in one form: date, weight, fat, muscle and visceral fat, saved together. It opens on the first value with
 * the number keyboard up; "Siguiente" walks the fields and each starts selected, so typing replaces the previous
 * value. The calculated masses follow what is typed and Save stays above the keyboard. The same form corrects a stored
 * visit ([editing]). What counts as valid, reviewed or changed is decided by [VisitForm].
 */
@Composable
internal fun VisitFormScreen(log: MeasurementLog, zone: ZoneId, editing: BodyVisit?, ui: BodyUiState, onClose: () -> Unit, onSave: (VisitChange) -> Unit) {
    val today = remember { LocalDate.now(zone) }
    var draft by rememberSaveable(stateSaver = Saver<VisitDraft, String>(
        save = { draftJson.encodeToString(VisitDraft.serializer(), it) }, restore = { draftJson.decodeFromString(VisitDraft.serializer(), it) })) {
        mutableStateOf(startingDraft(log, zone, editing, today))
    }
    val form = remember(log, editing, draft) { VisitForm(log, zone, editing, draft, today) }
    val requesters = remember(form.fields.size) { form.fields.map { FocusRequester() } }
    val focus = LocalFocusManager.current
    var showErrors by rememberSaveable { mutableStateOf(false) }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var askUnreviewed by rememberSaveable { mutableStateOf(false) }
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    val leave = { if (form.dirty) askDiscard = true else onClose() }
    BackHandler { if (!ui.busy) leave() }
    KeyboardResizesWindow()

    fun store(skip: Set<VisitField> = emptySet()) {
        val change = form.change(System.currentTimeMillis(), { UUID.randomUUID().toString() }, skip)
        if (change.isEmpty) onClose() else onSave(change)
    }
    fun save(checked: VisitForm = form) {
        if (ui.busy) return
        val problem = checked.firstProblem
        when {
            problem != null -> { showErrors = true; requesters[checked.fields.indexOf(problem)].requestFocus() }
            checked.visitProblem != null -> showErrors = true
            checked.unreviewed.isNotEmpty() -> { focus.clearFocus(); askUnreviewed = true }
            else -> { focus.clearFocus(); store() }
        }
    }

    // A new visit starts typing at once; a correction first shows the visit it is about.
    var started by rememberSaveable { mutableStateOf(editing != null) }
    LaunchedEffect(Unit) { if (!started) { started = true; requesters.first().requestFocus() } }

    // On a short window (a phone on its side) a pinned button would cover the field being typed: it ends the form instead.
    val pinned = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } >= 480.dp
    val saveAction = @Composable {
        SaveAction(if (editing != null) "Guardar cambios" else if (form.correctsStored) "Actualizar medición" else "Guardar medición",
            problem = form.visitProblem?.takeIf { showErrors }, enabled = !ui.busy) { save() }
    }
    // Its own title instead of the tab's: the form is a full screen, without the tab's sections or settings.
    CompositionLocalProvider(LocalTabRoot provides null) {
        AppScreen(if (editing == null) "Nueva medición" else "Corregir medición", "Cancelar y volver a Cuerpo", leave, backEnabled = !ui.busy,
            busy = ui.busy, message = ui.message, drillUp = true,
            bottomBar = { BottomBar { if (pinned) saveAction() } }) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    DateRow(form.date, today) { focus.clearFocus(); pickDate = true }
                    if (form.correctsStored) SupportingText("Ya hay una medición de ese día con este método: al guardar se actualiza.", small = true)
                    form.fields.forEachIndexed { i, field ->
                        val last = i == form.fields.lastIndex
                        ValueRow(field, form, showErrors, last, requesters[i], onText = { draft = draft.copy(typed = draft.typed + (field to it)) }) {
                            // Leaving a field with the keyboard's button accepts its value, also when it is still the previous one.
                            if (form.value(field) != null) draft = draft.copy(confirmed = draft.confirmed + field)
                            if (last) save(VisitForm(log, zone, editing, draft, today)) else requesters[i + 1].requestFocus()
                        }
                    }
                }
            }
            // Follows what is typed. The masses are never typed themselves, nor stored.
            item {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = Spacing.md, vertical = Spacing.sm)) { CalculatedMasses("Se calcula solo", form.masses, form.massUnit) }
                }
            }
            item { Details(form, draft) { draft = it } }
            if (!pinned) item { saveAction() }
        }
    }

    if (pickDate) PastDatePicker(form.date, today, onDismiss = { pickDate = false }) { draft = draft.copy(date = it.toString()); pickDate = false }
    if (askUnreviewed) UnreviewedDialog(form, onDismiss = { askUnreviewed = false }) { skip -> askUnreviewed = false; store(skip) }
    if (askDiscard) AlertDialog(onDismissRequest = { askDiscard = false }, icon = { Icon(AppIcons.Warning, contentDescription = null) },
        title = { Text(if (editing == null) "¿Descartar la medición?" else "¿Descartar los cambios?") },
        text = { Text("Se perderá lo que has escrito.") },
        confirmButton = { QuietAction("Descartar", { askDiscard = false; onClose() }, destructive = true) },
        dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("Seguir editando") } })
}

/**
 * While the form is open the keyboard shrinks the content instead of pushing the window up, so the bar with Save can
 * sit right above it. Other screens keep the window's default.
 */
@Composable
private fun KeyboardResizesWindow() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val before = window.attributes.softInputMode
        @Suppress("DEPRECATION") // Edge to edge, the replacement is reading the IME insets, which this mode delivers.
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { window.setSoftInputMode(before) }
    }
}

/** Keeps [content], and the end of the form, above the keyboard or the tab bar. */
@Composable
private fun BottomBar(content: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.navigationBarsPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = MaxContentWidth).fillMaxWidth().padding(horizontal = Spacing.gutter)) { content() }
        }
    }
}

/** The one save button, with what is wrong with the visit as a whole. */
@Composable
private fun SaveAction(text: String, problem: String?, enabled: Boolean, onSave: () -> Unit) {
    Column(Modifier.padding(vertical = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        PrimaryAction(text, onSave, enabled = enabled)
    }
}

@Composable
private fun DateRow(date: LocalDate, today: LocalDate, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Fecha", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        TonalAction(if (date == today) "Hoy, ${shortDate(date, today)}" else fullDate(date), onPick, icon = AppIcons.Calendar, fill = false,
            modifier = Modifier.semantics { contentDescription = "Cambiar fecha: ${fullDate(date)}" })
    }
}

/** A name with where its value comes from, and the number itself, all in one line per field. */
@Composable
private fun ValueRow(field: VisitField, form: VisitForm, showErrors: Boolean, last: Boolean, requester: FocusRequester,
                     onText: (String) -> Unit, onAction: () -> Unit) {
    val text = form.text(field)
    var focused by remember { mutableStateOf(false) }
    var selectAll by remember { mutableStateOf(false) }
    var edited by remember { mutableStateOf(TextFieldValue(text)) }
    // The text also changes from outside: another date or method brings another starting value.
    val shown = if (edited.text == text) edited else TextFieldValue(text, TextRange(text.length))
    // The tap that focuses a field also places the cursor; only that first one is overridden.
    LaunchedEffect(focused) { if (focused) { delay(300); selectAll = false } }
    val problem = form.problem(field, typing = focused && !showErrors)
    val note = problem ?: form.note(field)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(field.title, style = MaterialTheme.typography.titleMedium)
            note?.let {
                Text(it, style = MaterialTheme.typography.bodySmall.tabular(),
                    color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val muted = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        val color = if (form.isReviewed(field)) MaterialTheme.colorScheme.onSurface else muted
        OutlinedTextField(shown, { new ->
            // Keyboards offer a comma, a point or both: either one shows as the comma used everywhere else.
            val typed = new.text.replace('.', ',').filter { it.isDigit() || it == ',' }.take(6)
            when {
                typed != text -> { selectAll = false; edited = new.copy(text = typed); onText(typed) }
                selectAll -> { selectAll = false; edited = shown.copy(selection = TextRange(0, text.length)) }
                else -> edited = new.copy(text = typed)
            }
        }, singleLine = true, isError = problem != null, suffix = { Text("$NBSP${field.unit.label}") },
            // The tighter line keeps the field at 56 dp, so every row and the results fit above the keyboard.
            textStyle = MaterialTheme.typography.titleLarge.tabular().copy(textAlign = TextAlign.End, lineHeight = 24.sp),
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = color, unfocusedTextColor = color),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = if (last) ImeAction.Done else ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { onAction() }, onDone = { onAction() }),
            modifier = Modifier.width(148.dp).focusRequester(requester)
                .onFocusChanged {
                    if (it.isFocused && !focused) { selectAll = true; edited = shown.copy(selection = TextRange(0, text.length)) }
                    focused = it.isFocused
                }
                .semantics {
                    contentDescription = "${field.title}, ${if (field.unit == MeasureUnit.PERCENT) "porcentaje" else field.unit.label}"
                    if (problem != null) error(problem)
                })
    }
}

/** Method, fasting and notes: remembered or optional, so they stay folded in one line that says what is set. */
@Composable
private fun Details(form: VisitForm, draft: VisitDraft, onDraft: (VisitDraft) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val view = remember { BringIntoViewRequester() }
    // The options open below the fold on a phone: once they have their full height they are scrolled into view.
    LaunchedEffect(expanded) { if (expanded) { delay(350); view.bringIntoView() } }
    val summary = listOfNotNull(draft.method?.label ?: form.editing?.methods?.joinToString(" y ") { it.label },
        draft.fasted?.let { if (it) "en ayunas" else "sin ayuno" }, "con nota".takeIf { draft.notes.isNotBlank() }).joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .clickable(onClickLabel = if (expanded) "Ocultar" else "Cambiar") { expanded = !expanded }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Método y notas", style = MaterialTheme.typography.titleSmall)
                SupportingText(summary, small = true)
            }
            Icon(if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(expanded, Modifier.bringIntoViewRequester(view)) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                ChipGroup("Método") {
                    MeasureMethod.entries.forEach { m -> ChoiceChip(draft.method == m, { onDraft(draft.copy(method = m)) }, { Text(m.label) }) }
                }
                SegmentedChoice("Ayuno", listOf(null, true, false), draft.fasted,
                    { when (it) { null -> "Sin indicar"; true -> "En ayunas"; false -> "Sin ayuno" } }, { onDraft(draft.copy(fasted = it)) })
                OutlinedTextField(draft.notes, { if (it.length <= 1000 || it.length < draft.notes.length) onDraft(draft.copy(notes = it)) },
                    label = { Text("Notas") }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** Shown when the user saves without having looked at values that come from an earlier day. */
@Composable
private fun UnreviewedDialog(form: VisitForm, onDismiss: () -> Unit, onStore: (Set<VisitField>) -> Unit) {
    val pending = form.unreviewed
    if (pending.isEmpty()) return
    val nothingElse = form.fields.all { it in pending || form.value(it) == null }
    val one = pending.size == 1
    val days = pending.mapNotNull { form.reference(it)?.date }.distinct()
    val from = days.singleOrNull()?.let { "del ${shortDate(it, form.date)}" } ?: "de mediciones anteriores"
    AlertDialog(onDismissRequest = onDismiss, icon = { Icon(AppIcons.Question, contentDescription = null) },
        title = { Text(if (one) "¿Sigue igual?" else "¿Siguen igual?") },
        text = { Text("No has revisado ${if (one) "este valor" else "estos valores"} $from: ${pending.map { it.inWords(form.value(it)!!) }.inWords()}.") },
        confirmButton = { TextButton(onClick = { onStore(emptySet()) }) { Text(if (one) "Sí, sigue igual" else "Sí, siguen igual") } },
        dismissButton = {
            if (nothingElse) TextButton(onClick = onDismiss) { Text("Revisar") }
            else TextButton(onClick = { onStore(pending.toSet()) }) { Text(if (one) "No guardarlo" else "No guardarlos") }
        })
}

/** A calendar without future days: a measurement is always of a day that has happened. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PastDatePicker(date: LocalDate, today: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    // The picker works in UTC days, whatever the device's zone.
    fun dayOf(utcMillis: Long) = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()
    val picker = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = !dayOf(utcTimeMillis).isAfter(today)
            override fun isSelectableYear(year: Int) = year <= today.year
        })
    DatePickerDialog(onDismissRequest = onDismiss,
        confirmButton = { TextButton(enabled = picker.selectedDateMillis != null, onClick = { picker.selectedDateMillis?.let { onPick(dayOf(it)) } }) { Text("Aceptar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }) { DatePicker(picker) }
}
