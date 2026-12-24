package com.example.workoutpoc.settings

import android.os.Build
import androidx.compose.runtime.Composable
import com.example.workoutpoc.agent.ApiKeyCard
import com.example.workoutpoc.agent.ApiKeyStatus
import com.example.workoutpoc.backup.dataNotice
import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.data.ReadProblem
import com.example.workoutpoc.notification.LockScreenNotices
import com.example.workoutpoc.ui.*

/**
 * Ajustes: device permissions for logging, the lock-screen controls, the Claude API key, one-off data tools and the demo,
 * kept out of everyday navigation.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit, notificationEnabled: Boolean, overlayGranted: Boolean,
    onNotificationSettings: () -> Unit, onOverlaySettings: () -> Unit,
    onMigration: () -> Unit, onExchange: () -> Unit, demoAvailable: Boolean, onDemo: () -> Unit,
    loggingMode: LoggingMode = LoggingMode.NOTIFICATION, onLoggingMode: (LoggingMode) -> Unit = {},
    /** The Claude API key: its status, whether a key operation is running, and that operation's message. */
    apiKey: ApiKeyStatus = ApiKeyStatus(), keyBusy: Boolean = false, keyMessage: String? = null,
    onSaveKey: (String) -> Unit = {}, onClearKey: () -> Unit = {}, onGenerate: () -> Unit = {}, onBackup: () -> Unit = {},
    lockScreenControls: Boolean = true, onLockScreenControls: (Boolean) -> Unit = {},
    lockScreenNotices: LockScreenNotices = LockScreenNotices.ALLOWED, onLockScreenSettings: () -> Unit = {},
    /** What cannot be read. The rescue goes first while there is something. */
    problems: Map<DataPart, ReadProblem> = emptyMap(), onRescue: () -> Unit = {}
) {
    val notice = dataNotice(problems)
    val readable = DataPart.SETTINGS !in problems
    val lockControls = lockScreenControls && readable
    AppScreen("Ajustes", "Volver", onBack, busy = keyBusy, message = keyMessage) {
        if (notice != null) item { NavRow("Recuperar datos", onRescue, icon = AppIcons.Warning, supporting = notice.title,
            badge = { StatusPill("Revisar", Tone.Warning) }) }
        item { SectionHeader("Registro") }
        if (!readable) item { Banner("No se pueden leer tus ajustes de registro. Mientras tanto se registra con la notificación, sin controles al bloquear el teléfono.", tone = Tone.Warning) }
        else item {
            ContentCard {
                SegmentedChoice("Registrar con", LoggingMode.entries, loggingMode, { it.label }, onLoggingMode)
                SupportingText("Entrenar empieza la sesión en este modo. Durante la sesión puedes cambiar al otro.", small = true)
            }
        }
        item { NavRow("Notificaciones", onNotificationSettings, icon = AppIcons.Notifications,
            supporting = if (notificationEnabled) "Activadas: registra series desde la notificación"
                else "Desactivadas: la sesión solo se registra en la aplicación") }
        if (readable) item { SwitchRow("Controles al bloquear", lockScreenControls, onLockScreenControls, icon = AppIcons.Lock,
            supporting = "Pausa y avanza desde la pantalla de bloqueo. Quien vea tu teléfono verá el entrenamiento.") }
        // One quiet hint, only while it can matter; the phone has the last word on what its lock screen shows.
        if (lockControls && notificationEnabled) item { NavRow("Ajustes de bloqueo del teléfono", onLockScreenSettings,
            icon = AppIcons.Settings, supporting = when {
                lockScreenNotices == LockScreenNotices.PHONE_HIDDEN -> "Tu teléfono oculta las notificaciones al bloquearse. Toca para mostrarlas."
                lockScreenNotices == LockScreenNotices.CHANNEL_HIDDEN -> "Tu teléfono oculta el entrenamiento al bloquearse. Toca para mostrarlo."
                Build.MANUFACTURER.equals("samsung", ignoreCase = true) ->
                    "Si no ves los controles al bloquear, muestra las notificaciones como tarjetas, no solo iconos."
                else -> "Si no ves los controles al bloquear, permite ahí las notificaciones."
            }) }
        item { NavRow("Panel flotante", onOverlaySettings, icon = AppIcons.Bubble,
            supporting = if (overlayGranted) "Autorizado para mostrarse sobre otras aplicaciones"
                else "Sin permiso para mostrarse sobre otras aplicaciones") }
        item { SectionHeader("Agente", supporting = "Llave API de Claude, para generar la semana siguiente desde la app.") }
        // The field is always here, blank, to set the key or replace it.
        item(key = "api-key") { ApiKeyCard(apiKey, enabled = !keyBusy, onSaveKey, onClearKey, alwaysField = true) }
        item { NavRow("Generar siguiente semana", onGenerate, icon = AppIcons.Agent,
            supporting = if (apiKey.present) "Con la llave guardada" else "Necesita una llave guardada") }
        item { SectionHeader("Datos") }
        item { NavRow("Respaldo completo", onBackup, icon = AppIcons.Download,
            supporting = "Exportar respaldo completo o restaurar todos los datos locales") }
        if (notice == null) item { NavRow("Recuperar datos", onRescue, icon = AppIcons.CheckCircle, supporting = "Todos tus datos se pueden leer") }
        item { NavRow("Migrar desde Obsidian", onMigration, icon = AppIcons.Upload,
            supporting = "Importa y convierte tus semanas de Markdown") }
        item { NavRow("Intercambio JSON", onExchange, icon = AppIcons.Swap,
            supporting = "Archivo de intercambios guardados, exportación e importación") }
        item { SectionHeader("Demo") }
        item { NavRow("Abrir demo", onDemo, enabled = demoAvailable, icon = AppIcons.Play,
            supporting = if (demoAvailable) "Sesión ficticia de 3 ejercicios para probar la notificación y el panel flotante"
                else if (DataPart.SESSION in problems) "Antes hay que poder leer la sesión actual"
                else "Cierra la sesión planificada para usar el demo") }
    }
}
