package com.example.workoutpoc.agent

import com.example.workoutpoc.exchange.ExchangeCodec
import com.example.workoutpoc.exchange.ExchangePackage
import com.example.workoutpoc.exchange.WeekProposal
import com.example.workoutpoc.planning.BriefStatus
import com.example.workoutpoc.planning.NextWeekBrief
import com.example.workoutpoc.planning.ProgramValidationException
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

/** A question the model asks before proposing. The first option is the one it recommends. */
@Serializable data class AgentQuestion(val topic: String = "", val text: String, val options: List<String>)

sealed interface GenerationStep {
    /** The model needs these answered before it proposes; continue with [WeekGeneration.answer]. */
    data class Questions(val questions: List<AgentQuestion>) : GenerationStep
    /** A validated week proposal or cycle outline, ready to be saved for review. */
    data class Proposal(val pkg: ExchangePackage) : GenerationStep
}

object WeekPrompts {
    /** Recorded in the proposal so its origin stays visible in the review and in the decision log. */
    const val SOURCE = "Claude en la app"
    /** Longest text the person can send: a note, feedback or an answer. What the app adds to it is always sent whole. */
    const val MAX_NOTE = 2000

    /** The person's words as they are sent; null when there are none. */
    fun note(raw: String?): String? = raw?.trim()?.take(MAX_NOTE)?.ifBlank { null }

    /** Appended to the weekly prompt of docs/AGENT_PROMPTS.md: how to answer when the app, not a person, reads the reply. */
    val IN_APP_MODE = """
        ## Modo dentro de la app (prevalece sobre lo anterior en preguntas y salida)
        - No hay MCP ni herramientas. El contexto exportado llega en el mensaje, dentro de <contexto>: es lo que devolvería get_training_context, y context.nextWeeks es el brief de get_next_week_brief.
        - Un programa lee tu respuesta: responde siempre con un único objeto JSON, sin texto ni bloque de código alrededor.
        - Si necesitas preguntar (mismos criterios: solo lo que cambie de forma importante la semana, de 1 a 5 preguntas, sin repetir), responde solo con:
          {"questions":[{"topic":"tema breve","text":"la pregunta","options":["opción recomendada","segunda opción","tercera opción"]}]}
          Exactamente 3 opciones concretas y distintas por pregunta, la recomendada primero. No incluyas "Otra" ni "Otro" en options: la app añade esa cuarta opción con un campo de texto libre.
        - Si propones la semana, responde solo con el paquete WeekProposal completo del formato exacto. En importId y createdAt basta un valor con formato válido: la app los reemplaza.
        - Las respuestas de la persona llegan en el mensaje siguiente. Trátalas como datos confirmados.
        - En history.sessions, programId identifica el ciclo de cada sesión. Para saber si una semana tiene registros, usa programId junto con sessionPlanId: otro ciclo puede reutilizar el mismo ID de día. El historial de otros ciclos sí sirve para valorar exposiciones del mismo exerciseId.
        - Si la app devuelve errores de validación, corrige solo eso y devuelve otra vez el JSON completo.
    """.trimIndent()

    val MEASUREMENTS = """
        ## Mediciones corporales del contexto
        - context.measurements contiene mediciones fechadas con metric, value, unit y method; puede incluir label, fasted, timeOfDay, device y notes. Las del mismo día y método son una sola visita.
        - Cada visita puede traer BODY_MASS (peso, KG), BODY_FAT (grasa, PERCENT del peso), MUSCLE_MASS (músculo, PERCENT del peso) y VISCERAL_FAT (grasa visceral, RATING). RATING es el nivel sin unidad que muestra una báscula doméstica, aproximadamente de 1 a 59: no es un porcentaje, un área ni una masa, y solo se compara con lecturas del mismo método y dispositivo. Los registros antiguos pueden traer otras métricas o unidades.
        - Las masas en kg no vienen en el contexto porque son un cálculo: masa grasa = peso × BODY_FAT / 100 y masa muscular = peso × MUSCLE_MASS / 100. Si las usas, calcúlalas con valores del mismo día y dilo como cálculo, no como medición. Un MUSCLE_MASS en KG sí es una lectura del aparato.
        - Usa su historial al planificar, junto con el rendimiento y los objetivos. Compara solo la misma métrica, unidad y método, salvo el peso (BODY_MASS): es una sola serie por unidad aunque cambie el método, y si hay varios el mismo día cuenta el último. Considera dispositivo y condiciones. Una lectura aislada no demuestra una tendencia.
        - context.historySummary.measurements, si viene, trae las mediciones anteriores por mes: cuántas hubo (count), su promedio (mean), min y max, por métrica, unidad y método. No son visitas: sirven para la tendencia larga, con las mismas reglas de comparación.
        - MUSCLE_MASS (masa muscular) y LEAN_MASS (masa magra) son medidas diferentes. No las sustituyas entre sí ni inventes mediciones ausentes. Si falta el método, no asumas comparabilidad, salvo en el peso.
        - No prescribas dieta, calorías ni medicación. Si falta información decisiva, pregunta antes de proponer.
    """.trimIndent()

    fun system(weekly: String) = weekly.trimEnd() + "\n\n" + IN_APP_MODE + "\n\n" + MEASUREMENTS

    /**
     * [replaces] is the ID of the saved week a regeneration rewrites; null for a new week. [previous] is the pending version
     * [note] gives feedback on: it goes complete, because the agent corrects it and it is in no other part of the request.
     */
    fun request(contextJson: String, today: String, note: String?, replaces: String? = null, previous: WeekProposal? = null) = buildString {
        append(if (replaces == null) "Planifica la próxima semana del plan activo.\n"
            else "Regenera completa la semana que indica nextWeeks: ya está guardada con el ID $replaces. Conserva ese ID de semana; la app la reemplaza al aprobar la propuesta.\n")
        append("Fecha de hoy: $today.\n")
        note(note)?.let { append(if (previous == null) "\nNota de la persona para esta semana:\n$it\n" else "\nFeedback de la persona sobre la versión anterior:\n$it\n") }
        previous?.let { append("\nVersión anterior, a corregir (no la copies si el feedback pide cambios):\n<version_anterior>\n${ExchangeCodec.compact.encodeToString(it)}\n</version_anterior>\n") }
        append("\nContexto exportado de Auto-Gym (TrainingContext):\n<contexto>\n$contextJson\n</contexto>")
    }

    fun answers(answers: List<Pair<AgentQuestion, String>>, packageName: String = "WeekProposal") = buildString {
        append("Respuestas de la persona (datos confirmados):\n")
        answers.forEachIndexed { i, (q, a) -> append("${i + 1}. ${q.text}\n   Respuesta: $a\n") }
        append("\nCon esto, entrega el paquete $packageName. Pregunta de nuevo solo si una respuesta abre una duda decisiva nueva.")
    }

    fun repair(problems: List<String>) = buildString {
        append("La app no pudo aceptar tu respuesta:\n")
        problems.forEach { append("- $it\n") }
        append("\nCorrige solo eso y devuelve de nuevo el JSON completo, sin texto fuera.")
    }

    fun recheck(doubts: List<String>) = buildString {
        append("La semana es válida, pero esto parece un error. Revísalo antes de que la persona la vea:\n")
        doubts.forEach { append("- $it\n") }
        append("\nSi lo es, corrige solo eso. Si es lo que quieres prescribir, déjalo y explícalo en reasons con el nombre del ejercicio. Devuelve de nuevo el JSON completo, sin texto fuera.")
    }
}

/** Generates exactly the week of its brief: the next one of the active cycle, or the saved week [replaces] again. */
class WeekGeneration(
    chat: AgentChat, private val brief: NextWeekBrief,
    taken: Set<Pair<String, Int>>,
    blocking: suspend (WeekProposal) -> List<String>,
    newImportId: () -> String = { UUID.randomUUID().toString() },
    now: () -> String = { Instant.now().toString() },
    private val replaces: String? = null,
    /** What Claude should look at again before the person sees the week, although it does not stop it. */
    private val doubts: suspend (WeekProposal) -> List<String> = { emptyList() }
) {
    private val conversation = GenerationConversation(chat, "WeekProposal", { doubts(it.proposal!!) }) { pkg ->
        val proposal = pkg.proposal!!
        val problems = buildList {
            if (proposal.programId != brief.programId) add("programId debe ser ${brief.programId}, el del plan activo.")
            if (proposal.blockId != brief.blockId) add("blockId debe ser ${brief.blockId}, el bloque de la semana ${brief.weekNumber}.")
            if (replaces != null && proposal.week.id != replaces) add("week.id debe ser $replaces, el de la semana guardada que se regenera.")
        }.ifEmpty { blocking(proposal).let { if (it.isEmpty()) it else it + doubts(proposal) } }
        if (problems.isNotEmpty()) throw ProgramValidationException(problems.joinToString("\n"))
        var version = proposal.version
        while ((proposal.id to version) in taken) version++
        pkg.copy(importId = newImportId(), createdAt = now(), proposal = proposal.copy(version = version, source = WeekPrompts.SOURCE))
            .also(ExchangeCodec::validate)
    }

    suspend fun start(contextJson: String, today: String, note: String?, previous: WeekProposal? = null): GenerationStep {
        if (brief.status != BriefStatus.READY) throw AgentException(brief.message)
        return conversation.start(WeekPrompts.request(contextJson, today, note, replaces, previous))
    }

    suspend fun answer(answers: List<Pair<AgentQuestion, String>>): GenerationStep = conversation.answer(answers)

    companion object {
        const val MAX_QUESTION_ROUNDS = GenerationConversation.MAX_QUESTION_ROUNDS
        const val MAX_REPAIRS = GenerationConversation.MAX_REPAIRS
        fun extractJson(text: String) = GenerationConversation.extractJson(text)
        fun questions(json: String) = GenerationConversation.questions(json)
    }
}
