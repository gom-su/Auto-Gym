package com.example.workoutpoc.backup

import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.data.DataPart.*
import com.example.workoutpoc.data.ReadProblem
import com.example.workoutpoc.data.cannotRead
import com.example.workoutpoc.data.spanishList
import com.example.workoutpoc.history.ShortDate
import com.example.workoutpoc.history.TimeOfDay
import com.example.workoutpoc.navigation.Destination
import com.example.workoutpoc.navigation.ProgressSection
import com.example.workoutpoc.navigation.Tab
import java.time.Instant
import java.time.ZoneId

/**
 * What a screen is made of: without one of these it would pass a part that cannot be read for an empty one, so it says so
 * instead. Hoy and Agente show each of their pieces on its own (see HomeUiState), and Ajustes needs none.
 */
val Tab.needs: Set<DataPart> get() = if (this == Tab.Plan) setOf(PROGRAMS) else emptySet()

/** [noHistory]: with sessions on the list, the current one missing is only announced. */
fun ProgressSection.needs(noHistory: Boolean): Set<DataPart> = when (this) {
    ProgressSection.Ejercicios -> EXERCISE_ANALYSIS + if (noHistory) setOf(SESSION) else emptySet()
    ProgressSection.Sesiones -> setOf(HISTORY) + if (noHistory) setOf(SESSION) else emptySet()
    ProgressSection.Adherencia -> setOf(PROGRAMS, SESSION, HISTORY, WEEK_ANNOTATIONS)
    ProgressSection.Cuerpo -> setOf(MEASUREMENTS)
}

val Destination.needs: Set<DataPart> get() = when (this) {
    Destination.Session -> setOf(SESSION)
    Destination.Plans -> PLANNING + EXCHANGES
    Destination.Proposals -> PLANNING + setOf(EXCHANGES, PROPOSALS, EXERCISES, COMMENTS)
    Destination.Questions -> setOf(PLANNING_ANSWERS, EXERCISES)
    Destination.Exchange -> setOf(EXCHANGES)
    Destination.Migration -> setOf(MIGRATIONS)
    Destination.Stagnation -> EXERCISE_ANALYSIS + SESSION
    // All that travels to the agent: a missing part would tell it that there is none.
    Destination.Generate -> PLANNING + setOf(EXCHANGES, PROPOSALS, EXERCISES, COMMENTS, PLANNING_ANSWERS, MEASUREMENTS)
    Destination.Settings, Destination.Backup, Destination.Rescue -> emptySet()
}

private val PLANNING = setOf(PROGRAMS, PLAN_OUTLINES, SESSION, HISTORY, WEEK_ANNOTATIONS)
private val EXERCISE_ANALYSIS = setOf(EXERCISES, PROGRAMS, HISTORY, WEEK_ANNOTATIONS)

/** The announcement every tab carries while something cannot be read. [retry]: trying again is all there is to do. */
data class DataNotice(val title: String, val text: String, val retry: Boolean)

fun dataNotice(problems: Map<DataPart, ReadProblem>): DataNotice? {
    val parts = problems.keys.sorted()
    if (parts.isEmpty()) return null
    val rest = if (parts.size < DataPart.entries.size) " El resto de tus datos está bien." else ""
    val names = parts.map { it.label }.spanishList()
    val title = if (parts.size > 3) "No se pueden leer ${parts.size} partes de tus datos" else cannotRead(parts)
    val which = if (parts.size > 3) names.replaceFirstChar(Char::uppercase) + ". " else ""
    return when (problems.values.toSet().singleOrNull()) {
        ReadProblem.UNREADABLE -> DataNotice(title, "${which}Puede ser pasajero: no se ha borrado nada.$rest", retry = true)
        ReadProblem.NEWER -> DataNotice("Actualiza Auto-Gym", "Hay datos guardados con una versión más nueva: $names.$rest", retry = false)
        else -> DataNotice(title, "${which}No se ha borrado nada.$rest", retry = false)
    }
}

/** Why a screen shows nothing. Never read as "there is none". */
fun unavailableText(parts: List<DataPart>): String =
    "Aquí hace falta leer ${parts.map { it.label }.spanishList()}, y ahora no se puede. No significa que no haya datos."

val ReadProblem.explanation: String get() = when (this) {
    ReadProblem.DAMAGED -> "El archivo está dañado y la app no puede abrirlo."
    ReadProblem.NEWER -> "El archivo no está dañado: lo guardó una versión más nueva de Auto-Gym. Actualiza la aplicación para verlo."
    ReadProblem.UNREADABLE -> "El teléfono no entregó el archivo. Puede ser pasajero: vuelve a intentarlo."
}

/** Exactly what is gone after going on without a part, and what is not. */
val DataPart.loss: String get() = when (this) {
    SESSION -> "El entrenamiento que tenías a medias, o el último que terminaste si no lo habías cerrado, con sus series y su cardio."
    HISTORY -> "Todas las sesiones archivadas, con sus series, su cardio y sus correcciones. Tus gráficas y tu adherencia empiezan de cero."
    PROGRAMS -> "Tus programas y todas sus semanas guardadas. Tendrás que importarlos otra vez."
    PLAN_OUTLINES -> "Cuál es tu plan activo y sus versiones anteriores. Si el plan sigue entre tus intercambios, puedes volver a activarlo."
    EXCHANGES -> "Los planes, propuestas y contextos que importaste o generaste. Las semanas que ya aprobaste siguen en tus programas."
    PROPOSALS -> "Qué propuestas aprobaste o rechazaste, sus resultados esperados y tus reglas. Las semanas aprobadas siguen en tus programas; las propuestas guardadas saldrán otra vez como pendientes."
    MEASUREMENTS -> "Todas tus mediciones corporales."
    EXERCISES -> "Los nombres, equipos, variantes y unidades que ajustaste. Los ejercicios se registran otra vez a partir de tus programas y sesiones."
    PLANNING_ANSWERS -> "Lo que respondiste a las preguntas de planificación."
    WEEK_ANNOTATIONS -> "Las descargas, los días no realizados y las semanas repetidas que marcaste, y tus objetivos semanales."
    MIGRATIONS -> "Las semanas de Obsidian importadas, con su texto original. Las que convertiste siguen en tus programas."
    SETTINGS -> "Tus ajustes vuelven a los iniciales: registrar con la notificación y mostrar los controles al bloquear el teléfono."
    COMMENTS -> "Los comentarios que escribiste durante tus entrenamientos."
    SYNC -> "Las claves de los servidores que emparejaste. Tendrás que emparejarlos otra vez."
}

/** Where the copies of the damaged files are, for the message after a rescue. */
fun KeptCopies.summary(): String = listOfNotNull(
    if (names.isEmpty()) null else "${if (names.size == 1) "La copia del archivo dañado está" else "Las copias de los archivos dañados están"} en $folder: ${names.spanishList()}.",
    healthy?.let { "Lo que estaba bien antes de restaurar también se guardó, como $it." },
    if (keysInside) "La copia de las claves se queda dentro de la app, porque dan acceso a tu servidor." else null,
    lastBackup?.let { "Tu última copia automática, de antes del daño, también se guardó aparte, como $it." }).joinToString(" ")

/** Which file to look for. The ones of an earlier install are in the folder too, but the app can no longer see them. */
fun AutomaticCopyStatus.whereToLook(folder: String): String {
    val at = last?.let { Instant.ofEpochMilli(it.madeAtMillis).atZone(ZoneId.systemDefault()) }
    return when {
        last != null && at != null -> "Tu última copia automática es del ${ShortDate.format(at)}, ${TimeOfDay.format(at)}. Está en $folder con el nombre «${last.name}»."
        checked -> "Esta instalación todavía no ha hecho ninguna copia automática. Si reinstalaste la app, puede haber anteriores en $folder."
        else -> "Las copias automáticas están en $folder."
    }
}
