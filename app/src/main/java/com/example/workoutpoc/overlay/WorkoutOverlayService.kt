package com.example.workoutpoc.overlay

import android.app.Service
import android.content.*
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.workoutpoc.data.UnreadableDataException
import com.example.workoutpoc.domain.Phase
import com.example.workoutpoc.domain.inProgress
import com.example.workoutpoc.notification.WorkoutNotificationManager
import com.example.workoutpoc.timer.RestTimer
import com.example.workoutpoc.workoutApp
import kotlinx.coroutines.*

/** Started only by a visible Activity. One service supports both notification and overlay modes. */
class WorkoutOverlayService : Service() {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var overlay: WorkoutOverlayController
    private lateinit var notifications: WorkoutNotificationManager
    private lateinit var restHaptics: com.example.workoutpoc.timer.RestHaptics
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { overlay.render(workoutApp.repository.state.value) }
    }

    override fun onCreate() {
        super.onCreate()
        notifications = workoutApp.notifications
        restHaptics = com.example.workoutpoc.timer.RestHaptics(this)
        overlay = WorkoutOverlayController(this, onDismiss = {
            val state = workoutApp.repository.state.value
            if (state.phase == Phase.Completed) finishService(state)
        }) { command -> scope.launch {
            workoutApp.safely { workoutApp.repository.dispatch(command) }
        } }
        val initial = notifications.build(workoutApp.repository.state.value)
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(WorkoutNotificationManager.ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(WorkoutNotificationManager.ID, initial)
        } catch (e: RuntimeException) {
            Log.e("WorkoutService", "Servicio no permitido", e)
            workoutApp.error.value = "Android no permitió mantener el demo en segundo plano. Vuelve a la aplicación para reanudar."
            stopSelf(); return
        }
        ContextCompat.registerReceiver(this, screenReceiver,
            IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) },
            ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            workoutApp.safely {
                val repository = workoutApp.repository
                repository.restoreReadable()
                // Without the session there is nothing to control; the app says so when it is opened.
                if (!repository.ready.value) { finishService(repository.state.value); return@safely }
                // It only adds names: a damaged one must not take the controls away.
                try { workoutApp.catalog.restore() } catch (_: UnreadableDataException) { }
                repository.state.collect { state ->
                    notifications.update(state)
                    restHaptics.update(state)
                    overlay.render(state)
                    if (state.phase == Phase.Idle || (state.phase == Phase.Completed &&
                        (state.source == null || !overlay.isRequested))) finishService(state)
                }
            }
        }
        scope.launch { workoutApp.safely { RestTimer(workoutApp.repository).run() } }
        scope.launch {
            while (isActive) {
                val state = workoutApp.repository.state.value
                if (state.phase.inProgress) notifications.update(state)
                restHaptics.update(state)
                overlay.render(state)
                delay(250)
            }
        }
    }
    private fun finishService(state: com.example.workoutpoc.domain.WorkoutState) {
        overlay.close()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (state.phase == Phase.Completed) notifications.update(state, force = true)
        stopSelf()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (::overlay.isInitialized) when (intent?.action) {
            SHOW -> overlay.show()
            HIDE -> {
                overlay.close()
                val state = workoutApp.repository.state.value
                if (state.phase == Phase.Completed) finishService(state)
            }
        }
        return START_NOT_STICKY
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay.clamp()
        notifications.update(workoutApp.repository.state.value, force = true)
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        scope.cancel()
        if (::restHaptics.isInitialized) restHaptics.stop()
        if (::overlay.isInitialized) overlay.close()
        try { unregisterReceiver(screenReceiver) } catch (e: IllegalArgumentException) { Log.d("WorkoutService", "Receiver no registrado", e) }
        super.onDestroy()
    }
    companion object { const val SHOW: String = "show_overlay"; const val HIDE: String = "hide_overlay" }
}
