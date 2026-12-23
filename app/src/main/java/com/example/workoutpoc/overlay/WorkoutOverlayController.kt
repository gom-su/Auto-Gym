package com.example.workoutpoc.overlay

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.Typeface
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.TextView
import com.example.workoutpoc.R
import android.content.Intent
import com.example.workoutpoc.MainActivity
import com.example.workoutpoc.workoutApp
import com.example.workoutpoc.presentation.*
import com.example.workoutpoc.data.activePlan
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.history.review
import com.example.workoutpoc.timer.clockSnapshot
import com.example.workoutpoc.wearprotocol.PanelAction
import com.example.workoutpoc.wearprotocol.PanelAction.*
import com.example.workoutpoc.wearprotocol.PanelMode
import com.example.workoutpoc.wearprotocol.PanelSnapshot
import kotlin.math.abs

/** Owns only the window. All user actions are commands against the displayed snapshot. */
class WorkoutOverlayController(private val context: Context, private val onDismiss: () -> Unit,
                               private val dispatch: (WorkoutCommand) -> Unit) {
    private val manager: WindowManager = context.getSystemService(WindowManager::class.java)
    private var view: View? = null
    private var collapsed: Boolean = false
    private var wanted: Boolean = false
    private var snapshot: WorkoutState = WorkoutState()
    private var completedSession: String? = null
    private var completedState: WorkoutState? = null
    private var completedText: String = ""
    /** The change already presented, so its transition plays once and not on every tick or when the panel is reopened. */
    private var presentedChange: String? = null
    val isRequested get() = wanted
    private val params = WindowManager.LayoutParams(280.dp(), WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        x = 16.dp(); y = 100.dp()
    }
    private fun Int.dp(): Int = (this * context.resources.displayMetrics.density).toInt()

    fun show() { wanted = true; collapsed = false; rebuild() }
    fun close() { wanted = false; remove() }

    fun render(state: WorkoutState) {
        snapshot = state
        if (!wanted) return
        val locked: Boolean = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val awake: Boolean = context.getSystemService(PowerManager::class.java).isInteractive
        if (locked || !awake || !Settings.canDrawOverlays(context)) { remove(); return }
        val reviewReady = state.source != null && state.phase == Phase.Completed
        if (reviewReady && collapsed) { collapsed = false; rebuild() }
        if (view == null) rebuild()
        val root: View = view ?: return
        if (!collapsed) {
            root.findViewById<View>(R.id.overlay_summary).visibility = if (reviewReady) View.VISIBLE else View.GONE
            root.findViewById<View>(R.id.collapse).visibility = if (reviewReady) View.INVISIBLE else View.VISIBLE
        }
        if (reviewReady) {
            renderReview(root, state, state.panelSnapshot(clockSnapshot(context)))
            return
        }
        val plan = state.activePlan()
        val current = plan.getOrNull(state.index)
        val now = clockSnapshot(context)
        val timer = state.surfaceTimer(now)
        val waiting = timer?.waiting == true
        val notice = state.seriesNotice(context.workoutApp.catalog.catalog.value.exercises)
        if (collapsed) {
            val change = notice?.takeIf { it.change.isNewStep }
            (root as TextView).apply {
                text = timer?.let { "${if (waiting) "Espera" else if (state.phase == Phase.Resting) "Descanso" else "Cardio"}\n${it.text}" }
                    ?: "${current?.setType?.surfaceLabel().orEmpty()}\n${state.records.size}/${plan.size}"
                contentDescription = "Burbuja de entrenamiento. ${timer?.label ?: current?.setType?.surfaceLabel().orEmpty()} ${timer?.text.orEmpty()}. " +
                    change?.let { "${it.label}: ${it.name}. " }.orEmpty() + "Toca para expandir"
                val badge = when (change?.change) {
                    StepChange.EXERCISE -> R.drawable.bubble_badge_exercise
                    StepChange.CARDIO -> R.drawable.bubble_badge_cardio
                    else -> 0
                }
                if (tag != badge) {
                    tag = badge
                    foreground = if (badge == 0) null else context.getDrawable(badge)
                    setPadding(4.dp(), if (badge == 0) 0 else 12.dp(), 4.dp(), 0) // keeps the text clear of the badge and the border
                }
            }
            return
        }
        fun visible(id: Int, show: Boolean) { root.findViewById<View>(id).visibility = if (show) View.VISIBLE else View.GONE }
        // Setting the same text again would still tell screen readers that the panel changed, four times a second.
        fun label(id: Int, text: String) { root.findViewById<TextView>(id).apply { if (this.text.toString() != text) this.text = text } }
        val panel = state.panelSnapshot(now, context.workoutApp.catalog.catalog.value.exercises)
        fun control(vararg actions: PanelAction) = panel.controls.firstOrNull { it.action in actions }
        fun button(id: Int, vararg actions: PanelAction) {
            val item = control(*actions)
            visible(id, item != null)
            if (item != null) label(id, item.label)
        }
        val complete = control(COMPLETE_SET)
        val cardio = panel.mode == PanelMode.CARDIO
        val resting = state.phase == Phase.Resting
        visible(R.id.overlay_set, complete != null)
        visible(R.id.overlay_rest, resting || waiting)
        visible(R.id.overlay_rest_actions, control(REST_OK, REST_SKIP) != null)
        visible(R.id.overlay_cardio, cardio)
        label(R.id.overlay_title, panel.title)
        label(R.id.overlay_subtitle, panel.subtitle)
        renderNotice(root, notice, setControls = complete != null)
        val changed = notice?.change?.isNewStep == true
        // On the first set of another exercise its card is the heading.
        visible(R.id.overlay_title, !(changed && complete != null))
        visible(R.id.overlay_subtitle, !changed && !resting && panel.subtitle.isNotEmpty())
        label(R.id.overlay_countdown, timer?.text.orEmpty())
        label(R.id.overlay_cardio_countdown, timer?.text.orEmpty())
        if (cardio) button(R.id.overlay_cardio_pause, PAUSE, RESUME)
        label(R.id.overlay_weight, panel.weight.orEmpty())
        label(R.id.overlay_reps, "${panel.reps ?: 0} reps")
        root.findViewById<Button>(R.id.overlay_complete).isEnabled = complete?.enabled == true
        label(R.id.overlay_complete, panel.completionHint ?: complete?.label.orEmpty())
        visible(R.id.overlay_rir, control(SELECT_RIR) != null)
        val postpone = state.postponeTarget(plan)
        button(R.id.overlay_postpone, POSTPONE)
        root.findViewById<Button>(R.id.overlay_postpone).contentDescription = postpone?.let { "Posponer ${current?.exercise}; siguiente: ${it.nextExercise}" }
        button(R.id.overlay_reduce, REST_REDUCE)
        button(R.id.overlay_add, REST_ADD)
        button(R.id.overlay_skip, REST_SKIP, REST_OK)
        visible(R.id.overlay_wait_status, panel.waitPending)
        button(R.id.overlay_wait, WAIT_START, WAIT_CANCEL, WAIT_END)
        button(R.id.overlay_edit_last, EDIT_LAST)
        if (cardio) visible(R.id.overlay_pause, false) else button(R.id.overlay_pause, PAUSE, RESUME)
        listOf(R.id.overlay_rir0, R.id.overlay_rir1, R.id.overlay_rir2, R.id.overlay_rir3, R.id.overlay_rir4).forEachIndexed { rir, id ->
            root.findViewById<Button>(id).apply {
                text = "${if (state.values.rir == rir) "●" else ""}${rirLabel(rir)}"
                contentDescription = "RIR $rir${if (state.values.rir == rir) ", seleccionado" else ""}"
                setTextColor(if (state.values.rir == rir) Color.rgb(180, 238, 128) else Color.WHITE)
            }
        }
    }

    /**
     * Another exercise or cardio gets the tinted card. The same exercise gets a plain line, with the accent only on the
     * values that change; on the set itself that accent sits under the value, in its stepper.
     */
    private fun renderNotice(root: View, notice: SeriesNotice?, setControls: Boolean) {
        fun show(id: Int, text: String?) = root.findViewById<TextView>(id).apply {
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
            if (this.text.toString() != text.orEmpty()) this.text = text.orEmpty()
        }
        val card = root.findViewById<View>(R.id.overlay_change)
        val next = root.findViewById<View>(R.id.overlay_next)
        val change = notice?.takeIf { it.change.isNewStep }
        card.visibility = if (change == null) View.GONE else View.VISIBLE
        if (change == null) { presentedChange = null; card.contentDescription = null } else {
            show(R.id.overlay_change_label, change.label).apply {
                val icon = if (change.change == StepChange.CARDIO) R.drawable.ic_step_cardio else R.drawable.ic_step_exercise
                if (tag != icon) { tag = icon; setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0) }
            }
            show(R.id.overlay_change_name, change.name)
            show(R.id.overlay_change_position, change.position)
            show(R.id.overlay_change_target, change.target.takeUnless { setControls })
            show(R.id.overlay_change_preparation, change.preparationText)
            card.contentDescription = change.spoken // a polite live region: announced once, when the description changes
            val shown = "${snapshot.sessionId} ${change.name}"
            if (presentedChange != shown) {
                presentedChange = shown
                if (ValueAnimator.areAnimatorsEnabled()) {
                    card.alpha = 0f; card.translationY = 12.dp().toFloat()
                    card.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(DecelerateInterpolator()).start()
                }
            }
        }
        val same = notice?.takeIf { it.upcoming && change == null }
        next.visibility = if (same == null) View.GONE else View.VISIBLE
        if (same != null) {
            show(R.id.overlay_next_label, "${same.label}: ${same.position.orEmpty()}")
            next.contentDescription = same.spoken
            listOf(Triple(R.id.overlay_next_load, R.id.overlay_next_load_delta, same.load),
                Triple(R.id.overlay_next_reps, R.id.overlay_next_reps_delta, same.reps)).forEach { (value, delta, step) ->
                show(value, step?.text).apply {
                    setTextColor(if (step?.delta == null) Color.rgb(203, 215, 195) else Color.WHITE)
                    setTypeface(null, if (step?.delta == null) Typeface.NORMAL else Typeface.BOLD)
                }
                show(delta, step?.delta)
            }
        }
        val onSet = notice?.takeIf { setControls }
        show(R.id.overlay_weight_delta, onSet?.load?.delta).contentDescription = onSet?.load?.spokenDelta
        show(R.id.overlay_reps_delta, onSet?.reps?.delta).contentDescription = onSet?.reps?.spokenDelta
    }

    private fun renderReview(root: View, state: WorkoutState, panel: PanelSnapshot) {
        root.findViewById<View>(R.id.overlay_set).visibility = View.GONE
        root.findViewById<View>(R.id.overlay_rest).visibility = View.GONE
        root.findViewById<View>(R.id.overlay_cardio).visibility = View.GONE
        listOf(R.id.overlay_wait, R.id.overlay_wait_status, R.id.overlay_edit_last, R.id.overlay_change, R.id.overlay_next, R.id.overlay_pause).forEach { root.findViewById<View>(it).visibility = View.GONE }
        val title = root.findViewById<TextView>(R.id.overlay_title)
        title.text = panel.title
        listOf(R.id.overlay_title, R.id.overlay_subtitle).forEach { root.findViewById<View>(it).visibility = View.VISIBLE }
        root.findViewById<TextView>(R.id.overlay_subtitle).text = panel.subtitle
        if (completedState != state) {
            completedText = state.review().overlayText()
            completedState = state
        }
        root.findViewById<TextView>(R.id.overlay_summary_text).text = completedText
        if (completedSession != state.sessionId) {
            completedSession = state.sessionId
            if (!state.endedEarly && state.plannedCardioComplete && state.records.size == state.plan.size &&
                state.records.none { it.status == SetStatus.SKIPPED }) {
                title.alpha = 0f
                title.animate().alpha(1f).setDuration(280).start()
            }
        }
    }

    private fun dispatchControl(vararg actions: PanelAction, argument: Int? = null) {
        val state = snapshot
        val control = state.panelSnapshot(clockSnapshot(context)).controls.firstOrNull {
            it.action in actions && it.enabled && it.argument == argument
        } ?: return
        val event = control.action.workoutEvent() ?: return
        dispatch(state.command(event, argument))
    }

    private fun rebuild() {
        remove()
        if (!wanted || !Settings.canDrawOverlays(context) ||
            context.getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !context.getSystemService(PowerManager::class.java).isInteractive) return
        val root: View = if (collapsed) TextView(context).apply {
            gravity = Gravity.CENTER; setTextColor(Color.rgb(24, 34, 28)); foregroundGravity = Gravity.TOP or Gravity.RIGHT
            // Two lines in a fixed circle: with a large font they shrink instead of breaking the word or losing the clock.
            maxLines = 2; setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, TypedValue.COMPLEX_UNIT_SP)
            setBackgroundResource(R.drawable.bubble_background)
            contentDescription = "Burbuja de entrenamiento. Toca para expandir, arrastra para mover"
            setOnClickListener { collapsed = false; rebuild() }
        } else LayoutInflater.from(context).inflate(R.layout.overlay_panel, null).apply {
            findViewById<View>(R.id.close).setOnClickListener { close(); onDismiss() }
            findViewById<View>(R.id.collapse).setOnClickListener { collapsed = true; rebuild() }
            mapOf(R.id.overlay_weight_minus to WEIGHT_DOWN,
                R.id.overlay_weight_plus to WEIGHT_UP,
                R.id.overlay_reps_minus to REPS_DOWN,
                R.id.overlay_reps_plus to REPS_UP,
                R.id.overlay_complete to COMPLETE_SET,
                R.id.overlay_postpone to POSTPONE,
                R.id.overlay_add to REST_ADD,
                R.id.overlay_reduce to REST_REDUCE).forEach { (id, action) ->
                findViewById<View>(id).setOnClickListener { dispatchControl(action) }
            }
            findViewById<View>(R.id.overlay_wait).setOnClickListener {
                dispatchControl(WAIT_START, WAIT_CANCEL, WAIT_END)
            }
            findViewById<View>(R.id.overlay_edit_last).setOnClickListener {
                val record = snapshot.records.lastOrNull() ?: return@setOnClickListener
                collapsed = true
                rebuild()
                context.startActivity(Intent(context, MainActivity::class.java).apply {
                    action = "EDIT_LAST_RECORD"
                    putExtra("session", snapshot.sessionId); putExtra("recordIndex", record.index)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
            }
            findViewById<View>(R.id.overlay_pause).setOnClickListener {
                dispatchControl(PAUSE, RESUME)
            }
            findViewById<View>(R.id.overlay_skip).setOnClickListener {
                dispatchControl(REST_SKIP, REST_OK)
            }
            findViewById<View>(R.id.overlay_cardio_pause).setOnClickListener {
                dispatchControl(PAUSE, RESUME)
            }
            findViewById<View>(R.id.overlay_cardio_finish).setOnClickListener {
                dispatchControl(CARDIO_FINISH)
            }
            listOf(R.id.overlay_rir0, R.id.overlay_rir1, R.id.overlay_rir2, R.id.overlay_rir3, R.id.overlay_rir4)
                .forEachIndexed { rir, id -> findViewById<View>(id).setOnClickListener {
                    dispatchControl(SELECT_RIR, argument = rir)
                } }
        }
        params.width = if (collapsed) 64.dp() else minOf(280.dp(), context.resources.displayMetrics.widthPixels - 16.dp())
        params.height = if (collapsed) 64.dp() else WindowManager.LayoutParams.WRAP_CONTENT
        view = root
        installDrag(if (collapsed) root else root.findViewById(R.id.drag_handle), collapsed)
        try {
            manager.addView(root, params)
            root.post { clamp(); render(snapshot) }
        } catch (e: RuntimeException) { Log.w("WorkoutOverlay", "No se pudo abrir el panel", e); view = null; wanted = false }
    }

    @Suppress("ClickableViewAccessibility")
    private fun installDrag(handle: View, clickOnTap: Boolean) {
        var downX: Float = 0f; var downY: Float = 0f
        var startX: Int = 0; var startY: Int = 0; var dragged: Boolean = false
        val slop: Int = ViewConfiguration.get(context).scaledTouchSlop
        handle.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY; startX = params.x; startY = params.y; dragged = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop) dragged = true
                    if (dragged) {
                        params.x = startX + (event.rawX - downX).toInt()
                        params.y = startY + (event.rawY - downY).toInt()
                        clamp()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!dragged && clickOnTap) target.performClick(); true }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    fun clamp() {
        val root: View = view ?: return
        val metrics = context.resources.displayMetrics
        params.x = params.x.coerceIn(0, (metrics.widthPixels - root.width).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (metrics.heightPixels - root.height - 48.dp()).coerceAtLeast(0))
        try { manager.updateViewLayout(root, params) }
        catch (e: RuntimeException) { Log.w("WorkoutOverlay", "Ventana retirada o permiso revocado", e); remove() }
    }

    private fun remove() {
        val root: View = view ?: return
        view = null
        try { manager.removeView(root) }
        catch (e: IllegalArgumentException) { Log.w("WorkoutOverlay", "Ventana ya retirada", e) }
    }
}
