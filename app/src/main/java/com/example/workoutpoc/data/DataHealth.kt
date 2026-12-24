package com.example.workoutpoc.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException

/**
 * One stored document, in the words of the person it belongs to. [label] names it inside a sentence; [file] is only its place on
 * the device, and [slug] names the copy that is kept before a damaged one is replaced.
 */
enum class DataPart(val key: String, val file: String, val label: String, val slug: String, val plural: Boolean) {
    SESSION("session", "workout.json", "la sesión actual", "sesion-actual", false),
    HISTORY("history", "history-v1.json", "el historial de sesiones", "historial", false),
    PROGRAMS("programs", "programs-v1.json", "los programas", "programas", true),
    PLAN_OUTLINES("planOutlines", "plan-outlines-v1.json", "los planes de periodización", "planes", true),
    EXCHANGES("exchanges", "exchanges-v1.json", "los intercambios archivados", "intercambios", true),
    PROPOSALS("proposals", "proposals-v1.json", "las decisiones sobre propuestas", "decisiones", true),
    MEASUREMENTS("measurements", "measurements-v1.json", "las mediciones corporales", "mediciones", true),
    EXERCISES("exercises", "exercises-v1.json", "el catálogo de ejercicios", "ejercicios", false),
    PLANNING_ANSWERS("planningAnswers", "planning-answers-v1.json", "las respuestas de planificación", "respuestas", true),
    WEEK_ANNOTATIONS("weekAnnotations", "week-annotations-v1.json", "las anotaciones de semanas y metas", "anotaciones", true),
    MIGRATIONS("migrations", "migrations-v1.json", "las migraciones de Obsidian", "migraciones", true),
    SETTINGS("settings", "app-settings-v1.json", "los ajustes", "ajustes", true),
    COMMENTS("comments", "session-comments-v1.json", "los comentarios de entrenamiento", "comentarios", true),
    /** Holds pairing keys: never part of a backup, and its copy never leaves the app. */
    SYNC("sync", "sync-v1.json", "las claves de emparejamiento", "claves", true);

    val title: String get() = label.replaceFirstChar { it.uppercase() }
}

/** Why a document could not be read. Only [DAMAGED] ones may ever be replaced. */
enum class ReadProblem {
    /** The file was read and it is not a document this app could have written. */
    DAMAGED,
    /** A complete document of a later version of the app. */
    NEWER,
    /** The device did not deliver the file: nothing is known about its content, and trying again can be enough. */
    UNREADABLE
}

/** [part] could not be read, and it stays as it is. The message is shown to the person as is. */
class UnreadableDataException(val part: DataPart, val problem: ReadProblem, cause: Throwable? = null) :
    IOException(unreadableMessage(part, problem), cause)

/** The unreadable document behind this failure, if that is what it was. */
fun Throwable.unreadableData(): UnreadableDataException? = generateSequence(this) { it.cause }.take(10).firstNotNullOfOrNull { it as? UnreadableDataException }

/** What to tell the person about this failure: the part that could not be read or, when it was something else, [otherwise]. */
fun Throwable.messageOr(otherwise: String): String = unreadableData()?.message ?: otherwise

fun unreadableMessage(part: DataPart, problem: ReadProblem): String = when (problem) {
    ReadProblem.DAMAGED -> "${cannotRead(listOf(part))}. En Ajustes → Recuperar datos puedes ver qué hacer."
    ReadProblem.NEWER -> "${part.title} ${if (part.plural) "se guardaron" else "se guardó"} con una versión más nueva de Auto-Gym. Actualiza la aplicación."
    ReadProblem.UNREADABLE -> "No se ${if (part.plural) "pudieron" else "pudo"} leer ${part.label} ahora mismo. Vuelve a intentarlo: no se ha borrado nada."
}

/** "No se puede leer la sesión actual", "No se pueden leer los programas ni los ajustes". */
fun cannotRead(parts: Collection<DataPart>): String =
    "No se ${if (parts.size > 1 || parts.any { it.plural }) "pueden" else "puede"} leer ${parts.map { it.label }.spanishList("ni")}"

/** "a", "a y b", "a, b y c". */
fun List<String>.spanishList(last: String = "y"): String =
    if (size < 2) joinToString() else dropLast(1).joinToString() + " $last " + last()

/** What could not be read the last time it was tried. Every [StoreFile] keeps its own entry up to date with each read. */
class DataHealth {
    private val mutable = MutableStateFlow<Map<DataPart, ReadProblem>>(emptyMap())
    val problems: StateFlow<Map<DataPart, ReadProblem>> = mutable.asStateFlow()
    internal fun report(part: DataPart, problem: ReadProblem?) = mutable.update { if (problem == null) it - part else it + (part to problem) }
}
