package com.example.workoutpoc.backup

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.data.ReadProblem
import com.example.workoutpoc.data.cannotRead
import com.example.workoutpoc.data.spanishList
import com.example.workoutpoc.ui.*
import com.example.workoutpoc.ui.theme.Spacing

/** On every tab while something cannot be read: which part, that the rest is fine, and the one way to go on. */
@Composable
fun DataNoticeBanner(notice: DataNotice, busy: Boolean, onRetry: () -> Unit, onRescue: () -> Unit) {
    Banner(notice.text, title = notice.title, tone = Tone.Warning, action = {
        TextButton(onClick = if (notice.retry) onRetry else onRescue, enabled = !busy) { Text(if (notice.retry) "Reintentar" else "Ver qué hacer") }
    })
}

/** In place of a screen that would be empty only because [parts] cannot be read. A tab announces the problem above it. */
@Composable
fun UnavailableScreen(title: String, parts: List<DataPart>, onBack: () -> Unit, onRescue: () -> Unit) {
    val tab = LocalTabRoot.current != null
    AppScreen(title, "Volver", onBack) {
        item { EmptyState(unavailableText(parts), icon = AppIcons.Warning) }
        if (!tab) item { PrimaryAction("Ver qué hacer", onRescue) }
    }
}

/**
 * The way out of a damaged file: a backup over it or, without one, going on with the rest. Neither writes anything before a copy
 * of the damaged file is out of the way. What another version wrote, or the phone did not deliver, is only explained.
 */
@Composable
fun RescueScreen(problems: Map<DataPart, ReadProblem>, ui: RescueUiState, folder: String, automatic: AutomaticCopyStatus,
                 onBack: () -> Unit, onRetry: () -> Unit, onChooseBackup: () -> Unit, onReview: () -> Unit, onCancel: () -> Unit, onSetAside: () -> Unit) {
    val damaged = problems.filterValues { it == ReadProblem.DAMAGED }.keys.sorted()
    // A backup has no pairing keys, and it would overwrite whatever else cannot be read.
    val restorable = damaged.any { it != DataPart.SYNC }
    val inTheWay = (problems - DataPart.SYNC).filterValues { it != ReadProblem.DAMAGED }.keys.sorted()
    AppScreen("Recuperar datos", "Volver a Ajustes", onBack, backEnabled = !ui.busy, busy = ui.busy, message = ui.message) {
        if (problems.isEmpty()) item { EmptyState("Todos tus datos se pueden leer. No hay nada que recuperar.", icon = AppIcons.CheckCircle) }
        else item { SupportingText(if (problems.size < DataPart.entries.size) "El resto de tus datos está bien y lo puedes seguir usando." else "No se ha borrado nada.") }
        problems.toSortedMap().forEach { (part, problem) ->
            item(key = part.name) {
                ContentCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(part.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        when (problem) {
                            ReadProblem.DAMAGED -> StatusPill("Archivo dañado", Tone.Error)
                            ReadProblem.NEWER -> StatusPill("Versión más nueva", Tone.Warning)
                            ReadProblem.UNREADABLE -> StatusPill("Sin leer", Tone.Warning)
                        }
                    }
                    SupportingText(problem.explanation)
                }
            }
        }
        if (ReadProblem.UNREADABLE in problems.values) item {
            if (damaged.isEmpty()) PrimaryAction("Reintentar", onRetry, enabled = !ui.busy, icon = AppIcons.Refresh)
            else SecondaryAction("Reintentar", onRetry, enabled = !ui.busy, icon = AppIcons.Refresh)
        }
        if (restorable) {
            item { SectionHeader("Si tienes un respaldo") }
            item { SupportingText("Reemplaza todos tus datos por los del archivo, también los que están bien. Verás la comparación antes de confirmar.") }
            item { SupportingText(automatic.whereToLook(folder)) }
            if (inTheWay.isEmpty()) item { PrimaryAction("Elegir respaldo", onChooseBackup, enabled = !ui.busy, icon = AppIcons.Upload) }
            else item { Banner("Primero hay que poder leer ${inTheWay.map { it.label }.spanishList()}: un respaldo también reemplazaría esos datos, que no están dañados.", tone = Tone.Warning) }
        }
        if (damaged.isNotEmpty()) {
            item { SectionHeader(if (restorable) "Si no tienes respaldo" else "Seguir sin ${damaged.single().label}") }
            item { SupportingText("Solo empieza de cero lo que está dañado. El resto se queda como está.") }
            item { SecondaryAction(if (damaged.size == 1) "Seguir sin ${damaged.single().label}" else "Seguir sin estas ${damaged.size} partes", onReview, enabled = !ui.busy) }
            item { SupportingText("Antes de cambiar nada se guarda una copia de cada archivo dañado en $folder. Si no se puede guardar, no se cambia nada.", small = true) }
        }
        ui.copies?.let { item { Banner(it.summary(), tone = Tone.Success) } }
    }
    ui.review?.let { review ->
        val lost = review.parts(ReadProblem.DAMAGED)
        if (lost.isNotEmpty()) SetAsideDialog(lost, folder, onCancel, onSetAside)
    }
}

/** Says part by part what is lost, because after this only the copy has it and the app cannot open that one. */
@Composable
private fun SetAsideDialog(parts: List<DataPart>, folder: String, onCancel: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onCancel,
    title = { Text(if (parts.size == 1) "¿Seguir sin ${parts.single().label}?" else "¿Seguir sin estos datos?") },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Text(if (parts.size == 1) "Se pierde:" else "Se pierden:")
            parts.forEach { part ->
                Column {
                    if (parts.size > 1) Text(part.title, style = MaterialTheme.typography.titleSmall)
                    Text(part.loss)
                }
            }
            Text("El resto de tus datos no cambia." + (if (parts.any { it != DataPart.SYNC }) " Queda una copia de lo dañado en $folder, pero la app no puede abrirla." else ""))
        }
    },
    confirmButton = { QuietAction("Sí, seguir sin estos datos", onConfirm, destructive = true) },
    dismissButton = { QuietAction("Cancelar", onCancel) })

/** On the backup screen while [parts] cannot be read, instead of an error that would ask to export by hand: that fails too. */
@Composable
fun NoCopiesMeanwhile(parts: List<DataPart>, onRescue: () -> Unit) = Banner(
    "Hasta entonces no se hacen copias ni se puede exportar, porque quedarían incompletas. Las que ya tienes se conservan.",
    title = cannotRead(parts), tone = Tone.Warning, action = { TextButton(onClick = onRescue) { Text("Ver qué hacer") } })

/** In the review of a backup: what it is about to replace without having been able to read it. */
@Composable
fun UnreadableInReview(device: DeviceSnapshot, folder: String) {
    val damaged = device.parts(ReadProblem.DAMAGED) - DataPart.SYNC
    val inTheWay = device.blocking
    if (inTheWay.isNotEmpty()) Banner("${cannotRead(inTheWay)}, y no es por un daño. Un respaldo reemplazaría esos datos, así que por ahora no se puede restaurar. En Ajustes → Recuperar datos puedes ver qué hacer.", tone = Tone.Error)
    else if (damaged.isNotEmpty()) Banner("${cannotRead(damaged)}. Antes de reemplazar nada se guarda en $folder una copia del archivo dañado y otra de lo que está bien." +
        (if (DataPart.SESSION in damaged) " Si había un entrenamiento a medias, tampoco se puede saber, y se reemplaza igual." else ""), tone = Tone.Warning)
}
