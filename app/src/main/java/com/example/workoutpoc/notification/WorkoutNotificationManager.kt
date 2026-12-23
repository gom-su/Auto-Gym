package com.example.workoutpoc.notification

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.workoutpoc.MainActivity
import com.example.workoutpoc.R
import com.example.workoutpoc.data.activePlan
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.presentation.*
import com.example.workoutpoc.timer.clockSnapshot
import com.example.workoutpoc.wearprotocol.PanelTimer
import com.example.workoutpoc.wearprotocol.TimerKind
import com.example.workoutpoc.workoutApp
import kotlin.math.abs

/**
 * One stable ID. Text clocks share the app's rounding, including negative rest and ascending wait.
 * The same notification is the lock-screen control: its buttons are broadcasts, which Android runs without unlocking,
 * while the ones that open the editor are activities and ask for the PIN first (docs/LOCK_SCREEN.md).
 */
class WorkoutNotificationManager(private val context: Context) {
    companion object {
        const val ID = 7
        const val CHANNEL = "workout_controls"
        /** IMPORTANCE_LOW, which phones hide on the lock screen by default. An app cannot raise an existing channel. */
        const val SILENT_CHANNEL = "workout_interactive"
    }
    /** Everything the notification shows except the running clock, which SystemUI draws from [publishedClock] by itself. */
    private data class Published(val state: WorkoutState, val catalog: Any, val onLockScreen: Boolean,
                                 val timer: Pair<TimerKind, Boolean>?, val needsOk: Boolean)
    private var published: Published? = null
    private var publishedClock: Long? = null
    init {
        val manager = context.getSystemService(NotificationManager::class.java)
        // Someone who had turned the old channel off keeps the new one off.
        val importance = if (manager.getNotificationChannel(SILENT_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE)
            NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_DEFAULT
        // Default importance without sound or vibration: silent, but not a "silent notification" for the lock screen.
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Entrenamiento interactivo", importance).apply {
            description = "Controles de series, descanso, pausa y espera por máquina. No suena ni vibra."
            setSound(null, null)
            enableVibration(false)
        })
        manager.deleteNotificationChannel(SILENT_CHANNEL)
    }

    private val onLockScreen: Boolean get() = context.workoutApp.settings.settings.value.lockScreenControls

    private fun openEditor(s: WorkoutState, lastRecord: Boolean = false): PendingIntent {
        val record = s.records.lastOrNull().takeIf { lastRecord && s.source != null }
        val intent = Intent(context, MainActivity::class.java).apply {
            action = if (record == null) "EDIT" else "EDIT_LAST_RECORD"
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (record != null) {
                data = Uri.Builder().scheme("workout").authority("edit-record").appendPath(s.sessionId).appendPath(record.index.toString()).build()
                putExtra("session", s.sessionId); putExtra("recordIndex", record.index)
            }
        }
        return PendingIntent.getActivity(context, if (record == null) 1 else 2, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun action(s: WorkoutState, event: WorkoutEvent, rir: Int? = null): PendingIntent {
        val intent = Intent(context, WorkoutActionReceiver::class.java).apply {
            action = event.name
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            data = Uri.Builder().scheme("workout").authority("interactive-command-v2")
                .appendPath(s.sessionId).appendPath(s.index.toString()).appendPath(s.revision.toString())
                .appendPath(event.name).appendPath((rir ?: -1).toString()).build()
            putExtra("session", s.sessionId); putExtra("index", s.index)
            putExtra("revision", s.revision); putExtra("rir", rir ?: -1)
            putExtra("restSegmentId", s.openRestSegment?.id)
        }
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun build(s: WorkoutState): Notification {
        val now = clockSnapshot(context)
        val timer = s.panelTimer(now)
        val waiting = timer?.kind == TimerKind.WAIT
        val paused = s.paused != null
        val current = s.activePlan().getOrNull(s.index)
        val title = when {
            paused -> "Sesión en pausa"
            waiting -> "Espera por máquina"
            s.phase == Phase.ActiveSet -> current?.let { "${it.exercise} · ${it.setType.surfaceLabel()} ${it.number}/${it.total}" }.orEmpty()
            s.phase == Phase.ActiveCardio -> s.currentCardio?.modality ?: "Cardio"
            s.phase == Phase.Resting -> "Descanso"
            s.phase == Phase.Completed -> "Entrenamiento terminado"
            else -> "Preparando entrenamiento"
        }
        val builder = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_workout)
            .setContentTitle(title).setContentText("Abre para ver el entrenamiento").setContentIntent(openEditor(s))
            .setOnlyAlertOnce(true).setOngoing(s.phase.inProgress).setSilent(true)
            .setVisibility(if (onLockScreen) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS).setShowWhen(false)
        if (!s.phase.inProgress) return builder.build()

        val compact = compactView(s, now)
        val expanded = RemoteViews(context.packageName, R.layout.notification_expanded)
        fun visible(id: Int, show: Boolean) = expanded.setViewVisibility(id, if (show) View.VISIBLE else View.GONE)
        fun bind(id: Int, text: String, event: WorkoutEvent, enabled: Boolean = true) {
            expanded.setTextViewText(id, text)
            expanded.setBoolean(id, "setEnabled", enabled)
            expanded.setOnClickPendingIntent(id, action(s, event))
        }
        expanded.setTextViewText(R.id.title, title)
        expanded.showClock(R.id.countdown, timer, now)

        val expired = s.restNeedsOk(now)
        val hint = s.completionHint()
        val notice = s.seriesNotice(context.workoutApp.catalog.catalog.value.exercises)
        visible(R.id.rest_next, notice != null)
        notice?.let {
            val signals = it.changes.filter { c -> c == "Cambia de máquina" || c.startsWith("Carga") || c.startsWith("Repeticiones") }
            val text = it.compactText()
            expanded.setTextViewText(R.id.rest_next, SpannableString(text).apply {
                signals.forEach { signal -> val start = text.indexOf(signal); if (start >= 0) setSpan(StyleSpan(Typeface.BOLD), start, start + signal.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            })
        }
        visible(R.id.set_controls, s.phase == Phase.ActiveSet && !paused && !waiting)
        visible(R.id.notification_rir, current?.setType == SetType.WORK)
        if (s.phase == Phase.ActiveSet) {
            expanded.setTextViewText(R.id.weight, loadLabel(s.values.weightTenths, current?.unit ?: WeightUnit.KG))
            expanded.setTextViewText(R.id.reps, "${s.values.reps} reps")
            mapOf(R.id.weight_minus to WorkoutEvent.DecrementWeight, R.id.weight_plus to WorkoutEvent.IncrementWeight,
                R.id.reps_minus to WorkoutEvent.DecrementReps, R.id.reps_plus to WorkoutEvent.IncrementReps).forEach { (id, event) ->
                expanded.setOnClickPendingIntent(id, action(s, event))
            }
            listOf(R.id.rir0, R.id.rir1, R.id.rir2, R.id.rir3, R.id.rir4).forEachIndexed { rir, id ->
                expanded.setTextViewText(id, "${if (s.values.rir == rir) "●" else ""}${rirLabel(rir)}")
                expanded.setContentDescription(id, "RIR $rir${if (s.values.rir == rir) ", seleccionado" else ""}")
                expanded.setTextColor(id, context.getColor(if (s.values.rir == rir) R.color.notification_selected else R.color.notification_text))
                expanded.setOnClickPendingIntent(id, action(s, WorkoutEvent.SelectRir, rir))
            }
            bind(R.id.complete, hint ?: "Completar serie", WorkoutEvent.CompleteSet, hint == null)
        }
        visible(R.id.rest_controls, paused || (!waiting && (s.phase == Phase.Resting || s.phase == Phase.ActiveCardio)))
        visible(R.id.reduce_rest, s.phase == Phase.Resting && s.openRestSegment != null && !paused)
        if (s.phase == Phase.Resting && !paused) {
            bind(R.id.reduce_rest, "−15 s", WorkoutEvent.ReduceRestTime)
            bind(R.id.add_rest, if (s.source == null) "+10 s" else "+15 s", WorkoutEvent.AddRestTime)
            bind(R.id.skip_rest, if (expired) "OK" else "Saltar descanso",
                if (expired) WorkoutEvent.ConfirmRest else WorkoutEvent.SkipRest)
        } else {
            bind(R.id.add_rest, if (paused) "Reanudar" else "Pausar", if (paused) WorkoutEvent.ResumeSession else WorkoutEvent.PauseSession)
            visible(R.id.skip_rest, s.phase == Phase.ActiveCardio && !waiting)
            bind(R.id.skip_rest, "Terminar cardio", WorkoutEvent.FinishCardio)
        }
        visible(R.id.wait_status, s.openMachineWait?.pending != null && !waiting)
        visible(R.id.session_controls, s.source != null && !paused)
        // During cardio the pause is already next to Terminar cardio.
        visible(R.id.session_pause, s.phase != Phase.ActiveCardio || waiting)
        bind(R.id.session_pause, "Pausar", WorkoutEvent.PauseSession)
        val waitEvent = when { waiting -> WorkoutEvent.EndMachineWait; s.openMachineWait != null -> WorkoutEvent.CancelPendingWait; else -> WorkoutEvent.StartMachineWait }
        bind(R.id.machine_wait, when (waitEvent) {
            WorkoutEvent.EndMachineWait -> "Terminar espera"; WorkoutEvent.CancelPendingWait -> "Cancelar espera pendiente"; else -> "Iniciar espera"
        }, waitEvent)
        val editLast = s.source != null && s.phase == Phase.Resting && s.records.isNotEmpty()
        visible(R.id.edit_last, editLast)
        expanded.setOnClickPendingIntent(R.id.edit_last, openEditor(s, lastRecord = true))
        return builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(compact).setCustomBigContentView(expanded).build()
    }

    private fun compactView(s: WorkoutState, now: ClockSnapshot): RemoteViews {
        val view = RemoteViews(context.packageName, R.layout.notification_compact)
        val controls = s.compactControls(now)
        fun visible(id: Int, show: Boolean) = view.setViewVisibility(id, if (show) View.VISIBLE else View.GONE)
        visible(R.id.compact_step, !controls.chooseRir)
        visible(R.id.compact_rir, controls.chooseRir)
        view.setTextViewText(R.id.compact_title, controls.title)
        visible(R.id.compact_detail, controls.detail != null)
        view.setTextViewText(R.id.compact_detail, controls.detail.orEmpty())
        view.showClock(R.id.compact_countdown, s.panelTimer(now), now)
        view.setTextViewText(R.id.compact_complete, controls.primaryText)
        view.setBoolean(R.id.compact_complete, "setEnabled", controls.primary != null)
        view.setInt(R.id.compact_complete, "setBackgroundResource",
            if (controls.primary == null) R.drawable.notification_control else R.drawable.notification_primary)
        controls.primary?.let { view.setOnClickPendingIntent(R.id.compact_complete, action(s, it)) }
        if (controls.chooseRir) {
            view.setTextViewText(R.id.compact_rir_label, "${controls.primaryText} · ${controls.title}")
            listOf(R.id.compact_rir0, R.id.compact_rir1, R.id.compact_rir2, R.id.compact_rir3, R.id.compact_rir4).forEachIndexed { rir, id ->
                view.setContentDescription(id, "RIR $rir")
                view.setOnClickPendingIntent(id, action(s, WorkoutEvent.SelectRir, rir))
            }
        }
        visible(R.id.compact_pause, controls.pause)
        if (controls.pause) view.setOnClickPendingIntent(R.id.compact_pause, action(s, WorkoutEvent.PauseSession))
        // Planned sessions give this place to pause: tapping the notification itself opens the editor.
        visible(R.id.compact_edit, s.source == null)
        view.setOnClickPendingIntent(R.id.compact_edit, openEditor(s))
        return view
    }

    /**
     * A running clock ticks inside SystemUI. Posting it every second made SystemUI rebuild the buttons every second,
     * and a tap that met the rebuild was lost (docs/LOCK_SCREEN.md).
     */
    private fun RemoteViews.showClock(id: Int, timer: PanelTimer?, now: ClockSnapshot) {
        setViewVisibility(id, if (timer == null) View.GONE else View.VISIBLE)
        if (timer == null) return
        val countdown = timer.kind != TimerKind.WAIT
        setChronometerCountDown(id, countdown)
        setChronometer(id, chronometerBase(timer, now.elapsedMillis), null, timer.running)
        if (!timer.running) setTextViewText(id, counterText(timer.millis, countdown))
    }

    @Suppress("MissingPermission")
    @Synchronized
    fun update(s: WorkoutState, force: Boolean = false) {
        val now = clockSnapshot(context)
        val timer = s.panelTimer(now)
        val next = Published(s, context.workoutApp.catalog.catalog.value, onLockScreen, timer?.let { it.kind to it.running }, s.restNeedsOk(now))
        val clock = timer?.takeIf { it.running }?.let { chronometerBase(it, now.elapsedMillis) }
        // The clock is posted again only when it moved, as when the wall time changes after a reboot.
        val sameClock = clock == null || publishedClock.let { it != null && abs(it - clock) < 500 }
        if (!force && published == next && sameClock) return
        if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            NotificationManagerCompat.from(context).notify(ID, build(s))
            published = next; publishedClock = clock
            Log.d("WorkoutNotification", "posted revision=${s.revision} at=${SystemClock.elapsedRealtime()}")
        }
    }
}
