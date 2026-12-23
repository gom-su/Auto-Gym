package com.example.workoutpoc.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.workoutpoc.domain.cardioIsDone
import com.example.workoutpoc.planning.CardioPrescription
import com.example.workoutpoc.planning.DayAdherence
import com.example.workoutpoc.planning.joinNames
import com.example.workoutpoc.ui.AppIcons
import com.example.workoutpoc.ui.SupportingText
import com.example.workoutpoc.ui.theme.Spacing
import com.example.workoutpoc.ui.theme.tabular
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DayFormat = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM", Locale.forLanguageTag("es"))
private const val MINUTE_STEP = 5
private const val MAX_MINUTES = 1440

/** What closing [week] does, before doing it: which days, what stays and what comes next. */
@Composable
internal fun CloseWeekDialog(week: CurrentWeek, canGenerate: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val names = week.waiting.map { it.day.name }
    val days = names.joinNames()
    val next = when {
        week.following != null -> "Después sigue ${week.following.name}."
        week.endsCycle -> "Es la última semana del ciclo: después podrás generar un plan nuevo."
        canGenerate -> "Después podrás generar la semana ${week.number + 1}."
        else -> "Después podrás pedir la semana ${week.number + 1} al agente."
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("¿Cerrar ${week.week.name}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(if (names.size == 1) "$days quedará como no realizado." else "$days quedarán como no realizados.")
                Text(if (names.size == week.days.size) "Esta semana no tiene registros. $next" else "Lo que ya registraste se conserva. $next")
                SupportingText("Puedes deshacerlo aquí mismo, o más tarde en Progreso › Adherencia.")
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Cerrar semana") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
}

/** What starting [target] over does, before doing it: what is pending again, what stays and what waits. */
@Composable
internal fun RepeatWeekDialog(target: RepeatableWeek, proposalPending: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val again = when (target.trained.size) {
        0 -> "."
        target.week.days.size -> ", también los que ya entrenaste."
        else -> ", también ${target.trained.joinNames()}."
    }
    val waits = when {
        target.following != null -> "${target.following.name} espera a que termines." +
            if (target.followingRegenerable) " Después puedes regenerarla con los datos nuevos." else ""
        proposalPending -> "La propuesta que tienes por revisar no incluye lo que vas a repetir. Puedes regenerarla cuando termines."
        else -> null
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("¿Repetir ${target.week.name}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text("Todos sus días vuelven a estar pendientes$again")
                Text(if (target.trained.isEmpty()) "El intento anterior queda guardado en Progreso › Adherencia."
                    else "Lo que ya entrenaste se conserva, y el agente lo tendrá en cuenta al planificar la semana siguiente.")
                waits?.let { Text(it) }
                SupportingText("Puedes deshacerlo mientras no registres nada en la repetición.")
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Repetir semana") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
}

/**
 * Records the planned [cardio] of [day] as done without the timer. The planned duration is already filled in, so the
 * usual case is one tap. Only a day without a session asks for a date: otherwise the cardio joins the session it had.
 */
@Composable
internal fun CardioDialog(day: DayAdherence, cardio: CardioPrescription, onDismiss: () -> Unit, onSave: (seconds: Int, atMillis: Long) -> Unit) {
    val planned = cardio.durationSeconds
    val prefilled = ((planned + 59) / 60).toString()
    var minutes by rememberSaveable { mutableStateOf(prefilled) }
    var epochDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val typed = minutes.toIntOrNull()?.takeIf { it in 1..MAX_MINUTES }
    // A plan with seconds is kept exact while the field is untouched.
    val seconds = if (minutes == prefilled) planned else typed?.times(60)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Registrar cardio") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                SupportingText("${day.day.name} · ${cardio.modality.trim()}")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    fun step(by: Int) { minutes = ((minutes.toIntOrNull() ?: 0) + by).coerceIn(1, MAX_MINUTES).toString() }
                    FilledTonalIconButton(onClick = { step(-MINUTE_STEP) }, modifier = Modifier.padding(top = Spacing.sm).size(56.dp)) {
                        Icon(AppIcons.Remove, contentDescription = "Reducir minutos")
                    }
                    OutlinedTextField(minutes, { text -> if (text.length <= 4) minutes = text.filter(Char::isDigit) }, Modifier.weight(1f),
                        label = { Text("Minutos") }, singleLine = true, isError = seconds == null,
                        textStyle = MaterialTheme.typography.titleLarge.tabular().copy(textAlign = TextAlign.Center),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done))
                    FilledTonalIconButton(onClick = { step(MINUTE_STEP) }, modifier = Modifier.padding(top = Spacing.sm).size(56.dp)) {
                        Icon(AppIcons.Add, contentDescription = "Aumentar minutos")
                    }
                }
                if (seconds == null) Text("Escribe entre 1 y $MAX_MINUTES minutos.", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                else if (!cardioIsDone(seconds, planned)) SupportingText("El plan pide $prefilled min: quedará como parcial.", small = true)
                val joins = day.cardioSessionStart
                if (joins != null) SupportingText("Se guarda en tu sesión del ${dayOf(joins).format(DayFormat)}.", small = true)
                else Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                    .clickable(onClickLabel = "Cambiar fecha") { picking = true }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Fecha", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(epochDay?.let { LocalDate.ofEpochDay(it).format(DayFormat).replaceFirstChar(Char::uppercase) } ?: "Hoy",
                            style = MaterialTheme.typography.titleMedium)
                    }
                    Icon(AppIcons.Edit, contentDescription = "Cambiar fecha", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
        },
        confirmButton = { Button(enabled = seconds != null, onClick = { onSave(seconds!!, momentOf(epochDay)) }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
    if (picking) PastDayPicker(epochDay, { picking = false }) { epochDay = it.takeIf { day -> day != LocalDate.now().toEpochDay() }; picking = false }
}

private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()

/** Now, or the current time of day on an earlier date; null means today. */
private fun momentOf(epochDay: Long?): Long = if (epochDay == null) System.currentTimeMillis()
    else LocalDate.ofEpochDay(epochDay).atTime(LocalTime.now()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** Days up to today; the picker works in UTC days, whatever the device's zone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PastDayPicker(epochDay: Long?, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val today = remember { LocalDate.now() }
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = (epochDay?.let(LocalDate::ofEpochDay) ?: today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = !dayInUtc(utcTimeMillis).isAfter(today)
            override fun isSelectableYear(year: Int) = year <= today.year
        })
    DatePickerDialog(onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = picker.selectedDateMillis != null,
                onClick = { picker.selectedDateMillis?.let { onPick(dayInUtc(it).toEpochDay()) } }) { Text("Aceptar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }) { DatePicker(picker) }
}

private fun dayInUtc(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
