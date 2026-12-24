package com.example.workoutpoc.proposal

/**
 * One rule result as the person reads it: what was found, what it means and what can be done about it. The same
 * finding on several sets of an exercise, or on several of its values, is one notice.
 */
data class Notice(
    val code: String, val severity: Severity, val text: String, val advice: String?,
    val subject: String? = null, val exerciseId: String? = null, val dayId: String? = null,
    /** Exact statement with identifiers, only where the plain one cannot say which data is wrong. */
    val technical: String? = null
) {
    /** For a list away from the exercise it is about, such as the decision record. */
    val record get() = (subject?.let { "$it: " } ?: "") + text
}

/** Results of one kind together, for the summary at the top of the review. */
data class NoticeGroup(val code: String, val severity: Severity, val title: String, val notices: List<Notice>) {
    /** Exercises or days concerned; the text itself when the notice is about the whole week. */
    val detail: String get() = notices.map { it.subject ?: it.text }.distinct().joinToString(", ")
}

/** Rules the user can turn off or relax; the others protect the saved program and always block. */
private val CONFIGURABLE = setOf("LOAD_INCREASE", "SET_INCREASE", "UNIT_CHANGE", "LOAD_COPIED", "RIR_ZERO", "NEW_EXERCISE", "UNEXPLAINED_CHANGE",
    "OUTLINE_NO_DATA", "OUTLINE_EXERCISE", "OUTLINE_REST", "OUTLINE_REPS", "OUTLINE_RIR", "OUTLINE_SETS", "OUTLINE_DELOAD")
private val TECHNICAL = setOf("INTEGRITY", "OUTLINE_PROGRAM", "PROGRAM_MISSING", "BLOCK_MISSING")

private fun title(code: String): String = when (code) {
    "PROGRAM_MISSING", "BLOCK_MISSING", "OUTLINE_BLOCK", "OUTLINE_PROGRAM", "OUTLINE_COMPLETE" -> "No encaja en tu programa"
    "INTEGRITY" -> "No se puede añadir a tu programa"
    "WEEK_EXISTS" -> "La semana ya existe"
    "WEEK_NOT_LAST" -> "No es la última semana"
    "WEEK_REPLACEMENT" -> "Reemplaza una semana guardada"
    "LOAD_MISSING" -> "Falta la carga"
    "REST_RANGE" -> "Descanso fuera de rango"
    "WARMUP_ORDER" -> "Calentamiento fuera de orden"
    "NO_WORK_SETS" -> "Sin series de trabajo"
    "NON_WORK_CAP" -> "Demasiado calentamiento"
    "NON_WORK_LOAD" -> "Aproximación sin sentido con la carga"
    "CARDIO_DISTRIBUTION" -> "Cardio distinto del programa"
    "LOAD_INCREASE" -> "Carga por encima de tu límite"
    "SET_INCREASE" -> "Series por encima de tu límite"
    "UNIT_CHANGE" -> "Carga en otra unidad"
    "LOAD_COPIED" -> "Carga sin convertir"
    "RIR_ZERO" -> "Series al fallo"
    "NEW_EXERCISE" -> "Ejercicio que no tienes registrado"
    "UNEXPLAINED_CHANGE" -> "Cambio sin motivo"
    "OUTLINE_NO_DATA" -> "Falta registrar la semana anterior"
    "OUTLINE_DELOAD" -> "Descarga con demasiadas series"
    else -> "Distinto de lo que pide tu plan"
}

private fun advice(code: String, severity: Severity): String? {
    val change = when (code) {
        "PROGRAM_MISSING" -> "Importa ese programa, o genera la semana desde tu plan activo."
        "BLOCK_MISSING", "OUTLINE_BLOCK", "OUTLINE_PROGRAM", "INTEGRITY" -> "Regenera la semana, o pide a tu agente una versión corregida."
        "OUTLINE_COMPLETE" -> "Genera un plan nuevo desde Agente."
        "WEEK_EXISTS" -> "Puedes reemplazarla: antes de confirmar verás qué se borra."
        "WEEK_NOT_LAST" -> "Rechaza la propuesta, o regenera la última semana."
        "WEEK_REPLACEMENT" -> null
        "LOAD_MISSING" -> "Regenera pidiendo la carga que falta."
        "REST_RANGE" -> "Regenera pidiendo un descanso dentro del rango."
        "WARMUP_ORDER", "NO_WORK_SETS", "NON_WORK_CAP", "NON_WORK_LOAD", "CARDIO_DISTRIBUTION" -> "Regenera pidiendo que lo corrija."
        "LOAD_INCREASE" -> "Si te parece mucho, pide un salto menor."
        "SET_INCREASE" -> "Si te parece mucho, pide menos series."
        "UNIT_CHANGE" -> "Pide la carga en la unidad de siempre."
        "LOAD_COPIED" -> "Regenera pidiendo la carga convertida."
        "RIR_ZERO" -> "Si no quieres llegar al fallo, pide RIR 1 o más."
        "NEW_EXERCISE" -> "Comprueba que puedes hacerlo."
        "UNEXPLAINED_CHANGE" -> "Puedes pedírselo al regenerar."
        "OUTLINE_NO_DATA" -> "Si ya la entrenaste, regístrala y regenera."
        else -> "Apruébalo si te parece bien, o pide que siga el plan."
    }
    return if (severity == Severity.BLOCKING && code in CONFIGURABLE) listOfNotNull(change, "Bloquea porque así está en tus reglas de validación.").joinToString(" ") else change
}

/** Every issue ends in exactly one notice, blocks first. */
fun notices(issues: List<ValidationIssue>): List<Notice> =
    issues.groupBy { listOf(it.code, it.severity, it.exerciseId, it.dayId, it.plain) }.values.map { same ->
        val i = same.first()
        val sets = same.mapNotNull { it.setNumber }.distinct().sorted()
        val text = when (sets.size) {
            0 -> i.plain
            1 -> "Serie ${sets.single()}: ${i.plain.replaceFirstChar { it.lowercase() }}"
            else -> "Series ${sets.dropLast(1).joinToString(", ")} y ${sets.last()}: ${i.plain.replaceFirstChar { it.lowercase() }}"
        }
        Notice(i.code, i.severity, text, advice(i.code, i.severity), i.subject, i.exerciseId, i.dayId,
            if (i.code in TECHNICAL) same.joinToString("\n") { it.message } else null)
    }.sortedBy { if (it.severity == Severity.BLOCKING) 0 else 1 }

/** "1 bloqueo y 3 avisos"; null when the rules found nothing. */
fun noticeCount(evaluation: ProposalEvaluation): String? {
    val blocks = notices(evaluation.blocking).size; val warnings = notices(evaluation.warnings).size
    return listOfNotNull(when (blocks) { 0 -> null; 1 -> "1 bloqueo"; else -> "$blocks bloqueos" },
        when (warnings) { 0 -> null; 1 -> "1 aviso"; else -> "$warnings avisos" }).joinToString(" y ").ifEmpty { null }
}

/** The proposal in one line, for wherever it is listed before opening it: "5 suben y 1 baja. 3 avisos." */
fun ProposalEvaluation.digest(): String = listOfNotNull(tally(proposal.week, changes, base != null).sentence(), noticeCount(this)).joinToString(". ") + "."

fun groupNotices(notices: List<Notice>): List<NoticeGroup> =
    notices.groupBy { it.severity to title(it.code) }.map { (key, list) -> NoticeGroup(list.first().code, key.first, key.second, list) }
