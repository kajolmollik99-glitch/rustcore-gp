package com.example.rusthello

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Virtual HUD design space, scaled uniformly to the physical view.
private const val UI_W = 900f
private const val UI_H = 420f

// Touch hit rectangles in virtual HUD coordinates.
private const val PAUSE_L = 844f
private const val PAUSE_T = 12f
private const val PAUSE_R = 888f
private const val PAUSE_B = 56f
private const val STEER_LEFT_CX = 62f
private const val STEER_RIGHT_CX = 164f
private const val STEER_CY = 354f
private const val STEER_VIS_R = 46f
private const val STEER_HIT_R = 51f
private const val ERS_L = 714f
private const val ERS_T = 232f
private const val ERS_R = 799f
private const val ERS_B = 282f
private const val DRS_L = 807f
private const val DRS_T = 232f
private const val DRS_R = 892f
private const val DRS_B = 282f
private const val SHIFT_DOWN_L = 522f
private const val SHIFT_DOWN_R = 606f
private const val SHIFT_UP_L = 612f
private const val SHIFT_UP_R = 698f
private const val SHIFT_T = 230f
private const val SHIFT_B = 282f
private const val BRAKE_L = 714f
private const val BRAKE_T = 292f
private const val BRAKE_R = 799f
private const val BRAKE_B = 408f
private const val THROTTLE_L = 807f
private const val THROTTLE_T = 292f
private const val THROTTLE_R = 892f
private const val THROTTLE_B = 408f
private const val TELE_L = 522f
private const val TELE_T = 286f
private const val TELE_R = 698f
private const val TELE_B = 408f

// Pause / pit menu layout: five rows (session, tyres, gearbox, steering, graphics).
private const val MENU_L = 150f
private const val MENU_T = 14f
private const val MENU_R = 750f
private const val MENU_B = 404f
private const val ROW_H = 32f
private const val M_ROW1_T = 68f
private const val M_ROW2_T = 108f
private const val M_ROW3_T = 148f
private const val M_ROW4_T = 188f
private const val M_ROW5_T = 228f
private const val M_TWO_1_L = 330f
private const val M_TWO_1_R = 522f
private const val M_TWO_2_L = 530f
private const val M_TWO_2_R = 722f
private const val M_THREE_1_L = 330f
private const val M_THREE_1_R = 454f
private const val M_THREE_2_L = 460f
private const val M_THREE_2_R = 588f
private const val M_THREE_3_L = 594f
private const val M_THREE_3_R = 722f
private const val M_RESET_L = 178f
private const val M_RESET_R = 338f
private const val M_RESTART_L = 348f
private const val M_RESTART_R = 520f
private const val M_RESUME_L = 530f
private const val M_RESUME_R = 722f
private const val M_BOT_T = 312f
private const val M_BOT_B = 348f
private const val FIN_RESTART_L = 270f
private const val FIN_RESTART_R = 430f
private const val FIN_MENU_L = 470f
private const val FIN_MENU_R = 630f
private const val FIN_BTN_T = 288f
private const val FIN_BTN_B = 336f

private val COL_PANEL = 0xE610151C.toInt()
private val COL_PANEL_SOFT = 0xB30B1016.toInt()
private val COL_BORDER = 0x40FFFFFF.toInt()
private val COL_WHITE = 0xFFFFFFFF.toInt()
private val COL_TEXT = 0xFFE8EDF2.toInt()
private val COL_MUTED = 0xFF93A1AE.toInt()
private val COL_CYAN = 0xFF00E5FF.toInt()
private val COL_GREEN = 0xFF27E36D.toInt()
private val COL_RED = 0xFFFF3B4A.toInt()
private val COL_YELLOW = 0xFFFFD400.toInt()
private val COL_PURPLE = 0xFFC15CFF.toInt()
private val COL_ORANGE = 0xFFFF7A00.toInt()
private val COL_BLACK = 0xFF06090D.toInt()
private val COL_ERS_NONE = 0xFF8A96A3.toInt()
private val COL_ERS_MED = 0xFF00D2BE.toInt()
private val COL_ERS_HOT = 0xFFFFD400.toInt()
private val COL_ERS_OVT = 0xFFFF7A00.toInt()

private enum class HudHold { LEFT, RIGHT, THROTTLE, BRAKE }

/**
 * Transparent Canvas overlay for HUD, touch controls, pit menu and finish screen.
 * It never steps the simulation: the GL renderer owns fixed 60 Hz stepping and
 * this view simply repaints on Choreographer at display refresh rate.
 */
class HudOverlayView(
    context: Context,
    private val controller: GameController,
    private val onPresetSelected: (GraphicsPreset) -> Unit
) : View(context) {

    private var viewW = 0
    private var viewH = 0
    private var uiScale = 1f
    private var uiOx = 0f
    private var uiOy = 0f

    private var snap: FloatArray = controller.currSnap
    private var timeSec = 0f

    private val holds = HashMap<Int, HudHold>()
    private var leftHeld = false
    private var rightHeld = false
    private var throttleHeld = false
    private var brakeHeld = false

    private var attached = false
    private var hostResumed = false
    private var loopRunning = false
    private var frameScheduled = false
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            if (!loopRunning) return
            invalidate()
            scheduleFrame()
        }
    }

    // Shared paints (allocated once).
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    init {
        isFocusable = true
        setBackgroundColor(0)
    }

    fun onHostResume() {
        hostResumed = true
        if (attached) startLoop()
    }

    fun onHostPause() {
        hostResumed = false
        stopLoop()
        clearHolds()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        if (hostResumed) startLoop()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        attached = false
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        viewW = w
        viewH = h
        uiScale = min(w / UI_W, h / UI_H).coerceAtLeast(0.01f)
        uiOx = (w - UI_W * uiScale) * 0.5f
        uiOy = (h - UI_H * uiScale) * 0.5f
    }

    private fun startLoop() {
        if (loopRunning) return
        loopRunning = true
        scheduleFrame()
    }

    private fun stopLoop() {
        loopRunning = false
    }

    private fun scheduleFrame() {
        if (!loopRunning || frameScheduled) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    // ------------------------------------------------------------------
    // Touch input, menu actions
    // ------------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val id = event.getPointerId(idx)
                val vx = (event.getX(idx) - uiOx) / uiScale
                val vy = (event.getY(idx) - uiOy) / uiScale
                onPointerDown(id, vx, vy)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                onPointerUp(event.getPointerId(idx))
            }
            MotionEvent.ACTION_CANCEL -> {
                holds.clear()
                recomputeHolds()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun onPointerDown(id: Int, vx: Float, vy: Float) {
        if (controller.menuOpen) {
            handleMenuTap(vx, vy)
            return
        }
        val s = controller.currSnap
        val phase = s[Snap.RACE_PHASE].toInt()
        if (phase == Snap.PHASE_FINISHED) {
            if (inRect(vx, vy, FIN_RESTART_L, FIN_BTN_T, FIN_RESTART_R, FIN_BTN_B)) {
                haptic()
                clearHolds()
                controller.restartCurrentSession()
            } else if (inRect(vx, vy, FIN_MENU_L, FIN_BTN_T, FIN_MENU_R, FIN_BTN_B)) {
                haptic()
                openMenu()
            }
            return
        }
        if (inRect(vx, vy, PAUSE_L, PAUSE_T, PAUSE_R, PAUSE_B)) {
            haptic()
            openMenu()
            return
        }
        if (inRect(vx, vy, ERS_L, ERS_T, ERS_R, ERS_B)) {
            haptic()
            controller.cycleErsMode()
            return
        }
        if (inRect(vx, vy, DRS_L, DRS_T, DRS_R, DRS_B)) {
            haptic()
            controller.toggleDrs()
            return
        }
        if (controller.manualGearbox) {
            if (inRect(vx, vy, SHIFT_DOWN_L, SHIFT_T, SHIFT_DOWN_R, SHIFT_B)) {
                haptic()
                controller.shiftDown()
                return
            }
            if (inRect(vx, vy, SHIFT_UP_L, SHIFT_T, SHIFT_UP_R, SHIFT_B)) {
                haptic()
                controller.shiftUp()
                return
            }
        }
        val hold: HudHold? = when {
            hypot(vx - STEER_LEFT_CX, vy - STEER_CY) <= STEER_HIT_R -> HudHold.LEFT
            hypot(vx - STEER_RIGHT_CX, vy - STEER_CY) <= STEER_HIT_R -> HudHold.RIGHT
            inRect(vx, vy, BRAKE_L, BRAKE_T, BRAKE_R, BRAKE_B) -> HudHold.BRAKE
            inRect(vx, vy, THROTTLE_L, THROTTLE_T, THROTTLE_R, THROTTLE_B) -> HudHold.THROTTLE
            else -> null
        }
        if (hold != null) {
            holds[id] = hold
            recomputeHolds()
        }
    }

    private fun onPointerUp(id: Int) {
        if (holds.remove(id) != null) {
            recomputeHolds()
        }
    }

    private fun recomputeHolds() {
        leftHeld = false
        rightHeld = false
        throttleHeld = false
        brakeHeld = false
        for (h in holds.values) {
            when (h) {
                HudHold.LEFT -> leftHeld = true
                HudHold.RIGHT -> rightHeld = true
                HudHold.THROTTLE -> throttleHeld = true
                HudHold.BRAKE -> brakeHeld = true
            }
        }
        controller.updateHolds(leftHeld, rightHeld, throttleHeld, brakeHeld)
    }

    private fun clearHolds() {
        holds.clear()
        leftHeld = false
        rightHeld = false
        throttleHeld = false
        brakeHeld = false
        controller.updateHolds(false, false, false, false)
    }

    private fun haptic() {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun inRect(x: Float, y: Float, l: Float, t: Float, r: Float, b: Float): Boolean =
        x >= l && x <= r && y >= t && y <= b

    fun handleBack(): Boolean {
        if (controller.menuOpen) closeMenu() else openMenu()
        return true
    }

    private fun openMenu() {
        if (controller.menuOpen) return
        clearHolds()
        controller.updateMenuOpen(true)
        invalidate()
    }

    private fun closeMenu() {
        if (!controller.menuOpen) return
        clearHolds()
        controller.updateMenuOpen(false)
        invalidate()
    }

    private fun handleMenuTap(vx: Float, vy: Float) {
        // Bottom action row.
        if (inRect(vx, vy, M_RESET_L, M_BOT_T, M_RESET_R, M_BOT_B)) {
            haptic()
            clearHolds()
            controller.resetCar()
            return
        }
        if (inRect(vx, vy, M_RESTART_L, M_BOT_T, M_RESTART_R, M_BOT_B)) {
            haptic()
            clearHolds()
            controller.restartCurrentSession()
            return
        }
        if (inRect(vx, vy, M_RESUME_L, M_BOT_T, M_RESUME_R, M_BOT_B)) {
            haptic()
            closeMenu()
            return
        }
        // Row 1: session mode.
        if (inRect(vx, vy, M_TWO_1_L, M_ROW1_T, M_TWO_1_R, M_ROW1_T + ROW_H)) {
            haptic()
            clearHolds()
            controller.startMode(0)
            return
        }
        if (inRect(vx, vy, M_TWO_2_L, M_ROW1_T, M_TWO_2_R, M_ROW1_T + ROW_H)) {
            haptic()
            clearHolds()
            controller.startMode(1)
            return
        }
        // Row 2: tyre compound.
        if (inRect(vx, vy, M_THREE_1_L, M_ROW2_T, M_THREE_1_R, M_ROW2_T + ROW_H)) {
            haptic()
            controller.selectCompound(0)
            return
        }
        if (inRect(vx, vy, M_THREE_2_L, M_ROW2_T, M_THREE_2_R, M_ROW2_T + ROW_H)) {
            haptic()
            controller.selectCompound(1)
            return
        }
        if (inRect(vx, vy, M_THREE_3_L, M_ROW2_T, M_THREE_3_R, M_ROW2_T + ROW_H)) {
            haptic()
            controller.selectCompound(2)
            return
        }
        // Row 3: gearbox.
        if (inRect(vx, vy, M_TWO_1_L, M_ROW3_T, M_TWO_1_R, M_ROW3_T + ROW_H)) {
            haptic()
            controller.setManual(false)
            return
        }
        if (inRect(vx, vy, M_TWO_2_L, M_ROW3_T, M_TWO_2_R, M_ROW3_T + ROW_H)) {
            haptic()
            controller.setManual(true)
            return
        }
        // Row 4: steering mode.
        if (inRect(vx, vy, M_TWO_1_L, M_ROW4_T, M_TWO_1_R, M_ROW4_T + ROW_H)) {
            haptic()
            controller.setTilt(false)
            return
        }
        if (inRect(vx, vy, M_TWO_2_L, M_ROW4_T, M_TWO_2_R, M_ROW4_T + ROW_H)) {
            haptic()
            controller.setTilt(true)
            return
        }
        // Row 5: graphics preset (rebuilds the GLSurfaceView, menu stays open).
        if (inRect(vx, vy, M_TWO_1_L, M_ROW5_T, M_TWO_1_R, M_ROW5_T + ROW_H)) {
            haptic()
            if (controller.graphicsPreset != GraphicsPreset.ULTRA) {
                controller.updateGraphicsPreset(GraphicsPreset.ULTRA)
                onPresetSelected(GraphicsPreset.ULTRA)
            }
            return
        }
        if (inRect(vx, vy, M_TWO_2_L, M_ROW5_T, M_TWO_2_R, M_ROW5_T + ROW_H)) {
            haptic()
            if (controller.graphicsPreset != GraphicsPreset.BALANCED) {
                controller.updateGraphicsPreset(GraphicsPreset.BALANCED)
                onPresetSelected(GraphicsPreset.BALANCED)
            }
            return
        }
    }

    // ------------------------------------------------------------------
    // Rendering: HUD, menu and finish overlays
    // ------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        if (viewW <= 0 || viewH <= 0) return
        snap = controller.currSnap
        if (snap.size < Snap.LEN) return
        timeSec = controller.animationTime

        canvas.save()
        canvas.translate(uiOx, uiOy)
        canvas.scale(uiScale, uiScale)
        drawHud(canvas)
        if (controller.menuOpen) {
            drawMenu(canvas)
        } else if (snap[Snap.RACE_PHASE].toInt() == Snap.PHASE_FINISHED) {
            drawFinish(canvas)
        }
        canvas.restore()
    }

    private fun txt(
        c: Canvas,
        s: String,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
        align: Paint.Align = Paint.Align.LEFT,
        numeric: Boolean = false
    ) {
        val p = if (numeric) numPaint else textPaint
        p.textSize = size
        p.color = color
        p.textAlign = align
        c.drawText(s, x, y, p)
    }

    private fun drawPanel(
        c: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        radius: Float,
        fill: Int,
        border: Int = 0
    ) {
        fillPaint.color = fill
        c.drawRoundRect(l, t, r, b, radius, radius, fillPaint)
        if (border != 0) {
            strokePaint.color = border
            strokePaint.strokeWidth = 1.2f
            c.drawRoundRect(l, t, r, b, radius, radius, strokePaint)
        }
    }

    private fun compoundColor(comp: Int): Int = when (comp) {
        0 -> COL_RED
        1 -> COL_YELLOW
        else -> COL_WHITE
    }

    private fun compoundLetter(comp: Int): String = when (comp) {
        0 -> "S"
        1 -> "M"
        else -> "H"
    }

    private fun tyreTempColor(comp: Int, temp: Float): Int {
        val lo: Float
        val hi: Float
        when (comp) {
            0 -> {
                lo = 72f
                hi = 98f
            }
            1 -> {
                lo = 78f
                hi = 104f
            }
            else -> {
                lo = 85f
                hi = 112f
            }
        }
        return when {
            temp < lo -> COL_CYAN
            temp > hi -> COL_RED
            else -> COL_GREEN
        }
    }

    private fun pad2(v: Int): String = if (v < 10) "0$v" else v.toString()

    private fun pad3(v: Int): String = if (v < 10) "00$v" else if (v < 100) "0$v" else v.toString()

    private fun fmtClock(t: Float, dashesIfZero: Boolean): String {
        if (!t.isFinite() || (dashesIfZero && t <= 0f)) return "--:--.---"
        val totalMs = (max(0f, t) * 1000f).roundToInt()
        val ms = totalMs % 1000
        val totalSec = totalMs / 1000
        val m = totalSec / 60
        val s = totalSec % 60
        return "$m:${pad2(s)}.${pad3(ms)}"
    }

    private fun fmtSeconds3(t: Float): String {
        if (!t.isFinite() || t <= 0f) return "--.---"
        val totalMs = (t * 1000f).roundToInt()
        return "${totalMs / 1000}.${pad3(totalMs % 1000)}"
    }

    private fun fmtDelta(d: Float): String {
        val sign = if (d < 0f) "-" else "+"
        val ms = (abs(d) * 1000f).roundToInt()
        return "$sign${ms / 1000}.${pad3(ms % 1000)}"
    }

    private fun fmtGap(g: Float): String {
        val tenths = (max(0f, g) * 10f).roundToInt()
        return "+${tenths / 10}.${tenths % 10}s"
    }

    private fun liveryColor(index: Int): Int {
        val c = LIVERIES[index.coerceIn(0, LIVERIES.size - 1)].primary
        val r = (c.r.coerceIn(0f, 1f) * 255f).roundToInt()
        val g = (c.g.coerceIn(0f, 1f) * 255f).roundToInt()
        val b = (c.b.coerceIn(0f, 1f) * 255f).roundToInt()
        return 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
    }

    private fun drawHud(c: Canvas) {
        drawTimingBox(c)
        if (snap[Snap.SESSION_MODE] > 0.5f) drawStandingsTower(c)
        drawStartLights(c)
        drawTelemetry(c)
        drawControls(c)
        drawPauseButton(c)

        val phase = snap[Snap.RACE_PHASE].toInt()
        if (phase == Snap.PHASE_TIME_TRIAL || phase == Snap.PHASE_RACING) {
            val surface = snap[Snap.SURFACE].toInt()
            if (surface >= 2) {
                val blink = ((timeSec * 6f).toInt() % 2 == 0)
                txt(
                    c,
                    if (surface == 3) "BARRIER" else "OFF TRACK",
                    UI_W * 0.5f,
                    122f,
                    15f,
                    if (blink) COL_RED else COL_YELLOW,
                    Paint.Align.CENTER
                )
            }
            if (snap[Snap.LAP_VALID] < 0.5f) {
                txt(c, "LAP INVALID", UI_W * 0.5f, 140f, 11f, COL_RED, Paint.Align.CENTER)
            }
        }
    }

    private fun drawTimingBox(c: Canvas) {
        val lx = 12f
        val ly = 10f
        val lw = 274f
        val lh = 150f
        val modeRace = snap[Snap.SESSION_MODE] > 0.5f
        val phase = snap[Snap.RACE_PHASE].toInt()
        val running = snap[Snap.LAP_RUNNING] > 0.5f
        drawPanel(c, lx, ly, lx + lw, ly + lh, 10f, COL_PANEL, COL_BORDER)
        fillPaint.color = COL_ORANGE
        c.drawRoundRect(lx + 6f, ly + 10f, lx + 9.5f, ly + lh - 10f, 2f, 2f, fillPaint)

        val x = lx + 16f
        val right = lx + lw - 12f
        if (!modeRace) {
            txt(c, "TIME TRIAL", x, ly + 25f, 13.5f, COL_CYAN)
            txt(c, "BEST " + fmtClock(snap[Snap.BEST_LAP], true), right, ly + 25f, 10f, COL_MUTED, Paint.Align.RIGHT)
        } else {
            val pos = snap[Snap.POSITION].roundToInt()
            val totalCars = snap[Snap.TOTAL_CARS].roundToInt().coerceAtLeast(1)
            txt(c, "P$pos/$totalCars", x, ly + 27f, 19f, COL_WHITE, Paint.Align.LEFT, true)
            val lap = snap[Snap.LAP].roundToInt()
            val totalLaps = snap[Snap.TOTAL_LAPS].roundToInt().coerceAtLeast(1)
            txt(c, "LAP $lap/$totalLaps", right, ly + 25f, 15f, COL_WHITE, Paint.Align.RIGHT)
        }

        val dashes = !modeRace && !running
        txt(c, fmtClock(snap[Snap.LAP_TIME], dashes), x, ly + 63f, 29f, COL_WHITE, Paint.Align.LEFT, true)

        if (!modeRace) {
            val best = snap[Snap.BEST_LAP]
            if (best > 0f && running) {
                val flag = snap[Snap.DELTA_FLAG].toInt()
                val col = when (flag) {
                    2 -> COL_PURPLE
                    1 -> COL_GREEN
                    3 -> COL_RED
                    else -> COL_MUTED
                }
                txt(c, fmtDelta(snap[Snap.DELTA]), right, ly + 62f, 16f, col, Paint.Align.RIGHT, true)
            }
        } else {
            val pos = snap[Snap.POSITION].roundToInt()
            if (phase == Snap.PHASE_GRID) {
                txt(c, "GRID", right, ly + 61f, 13f, COL_MUTED, Paint.Align.RIGHT)
            } else if (pos <= 1) {
                txt(c, "LEADER", right, ly + 61f, 13f, COL_GREEN, Paint.Align.RIGHT)
            } else {
                txt(c, "GAP", right, ly + 45f, 9f, COL_MUTED, Paint.Align.RIGHT)
                val gap = snap[Snap.GAP_AHEAD]
                txt(
                    c,
                    fmtGap(gap),
                    right,
                    ly + 62f,
                    16f,
                    if (gap <= 1.0f) COL_GREEN else COL_WHITE,
                    Paint.Align.RIGHT,
                    true
                )
            }
        }

        txt(c, "LAST " + fmtClock(snap[Snap.LAST_LAP], true), x, ly + 82f, 9.5f, COL_MUTED)
        txt(
            c,
            "BEST " + fmtClock(snap[Snap.BEST_LAP], true),
            right,
            ly + 82f,
            9.5f,
            if (modeRace) COL_MUTED else COL_PURPLE,
            Paint.Align.RIGHT
        )

        val sy = ly + 90f
        val sw = 80f
        val sh = 20f
        for (i in 0..2) {
            val sx = lx + 12f + i * (sw + 5f)
            drawPanel(c, sx, sy, sx + sw, sy + sh, 4f, COL_PANEL_SOFT, 0)
            txt(c, "S${i + 1}", sx + 6f, sy + 13.5f, 8f, COL_MUTED)
            val t = when (i) {
                0 -> snap[Snap.SECTOR1]
                1 -> snap[Snap.SECTOR2]
                else -> snap[Snap.SECTOR3]
            }
            txt(c, fmtSeconds3(t), sx + sw - 6f, sy + 14f, 9f, if (t > 0f) COL_WHITE else COL_MUTED, Paint.Align.RIGHT, true)
        }

        val comp = snap[Snap.COMPOUND].toInt().coerceIn(0, 2)
        val ty = ly + 132f
        fillPaint.color = compoundColor(comp)
        c.drawCircle(x + 8f, ty, 8.5f, fillPaint)
        txt(c, compoundLetter(comp), x + 8f, ty + 3.6f, 10.5f, COL_BLACK, Paint.Align.CENTER, true)
        val wear = snap[Snap.TYRE_WEAR]
        val wearCol = when {
            wear < 40f -> COL_GREEN
            wear < 70f -> COL_YELLOW
            else -> COL_RED
        }
        txt(c, "WEAR ${wear.roundToInt()}%", x + 22f, ty + 3.5f, 9.5f, wearCol)
        val temp = snap[Snap.TYRE_TEMP]
        txt(c, "TEMP ${temp.roundToInt()}°C", right, ty + 3.5f, 9.5f, tyreTempColor(comp, temp), Paint.Align.RIGHT)
    }

    private fun drawStandingsTower(c: Canvas) {
        val x = 12f
        val y = 166f
        val w = 274f
        val rows = snap[Snap.TOTAL_CARS].roundToInt().coerceIn(1, 6)
        val rowH = 16.4f
        drawPanel(c, x, y, x + w, y + 5f + rows * rowH + 4f, 8f, COL_PANEL, COL_BORDER)
        val playerPos = snap[Snap.POSITION].roundToInt()
        for (row in 0 until rows) {
            val pos = row + 1
            var found = false
            var isPlayer = false
            var rivalIdx = -1
            var lap = 1
            var finished = false
            if (playerPos == pos) {
                found = true
                isPlayer = true
                lap = snap[Snap.LAP].roundToInt()
                finished = snap[Snap.RACE_FINISHED] > 0.5f
            } else {
                for (i in 0 until 5) {
                    val base = Snap.rivalBase(i)
                    if (snap[base + Snap.RIVAL_ACTIVE] > 0.5f && snap[base + Snap.RIVAL_POSITION].roundToInt() == pos) {
                        found = true
                        rivalIdx = i
                        lap = snap[base + Snap.RIVAL_LAP].roundToInt()
                        finished = snap[base + Snap.RIVAL_FINISHED] > 0.5f
                        break
                    }
                }
            }
            if (!found) continue
            val rowTop = y + 5f + row * rowH
            if (isPlayer) {
                fillPaint.color = 0x38FF7A00
                c.drawRoundRect(x + 5f, rowTop, x + w - 5f, rowTop + rowH - 1.5f, 4f, 4f, fillPaint)
            }
            val color = if (isPlayer) COL_ORANGE else liveryColor(rivalIdx)
            fillPaint.color = color
            c.drawRoundRect(x + 9f, rowTop + 3f, x + 12.5f, rowTop + rowH - 4.5f, 1.5f, 1.5f, fillPaint)
            val baseY = rowTop + 11.6f
            txt(c, pos.toString(), x + 24f, baseY, 10f, COL_WHITE, Paint.Align.CENTER, true)
            txt(
                c,
                if (isPlayer) "YOU" else "RIVAL ${rivalIdx + 1}",
                x + 35f,
                baseY,
                10.2f,
                if (isPlayer) COL_ORANGE else COL_TEXT
            )
            txt(
                c,
                if (finished) "FIN" else "LAP $lap",
                x + w - 12f,
                baseY,
                9.2f,
                if (finished) COL_GREEN else COL_MUTED,
                Paint.Align.RIGHT
            )
        }
    }

    private fun drawStartLights(c: Canvas) {
        val phase = snap[Snap.RACE_PHASE].toInt()
        if (phase == Snap.PHASE_GRID) {
            val lights = snap[Snap.START_LIGHTS].roundToInt().coerceIn(0, 5)
            val pw = 292f
            val ph = 60f
            val px = (UI_W - pw) * 0.5f
            val py = 14f
            drawPanel(c, px, py, px + pw, py + ph, 12f, COL_PANEL, COL_BORDER)
            val cy = py + ph * 0.5f
            for (i in 0..4) {
                val cx = px + 32f + i * 57f
                fillPaint.color = 0xFF1A2028.toInt()
                c.drawCircle(cx, cy, 21f, fillPaint)
                if (i < lights) {
                    fillPaint.color = 0x55FF1E1E
                    c.drawCircle(cx, cy, 19f, fillPaint)
                    fillPaint.color = 0xFFFF2727.toInt()
                    c.drawCircle(cx, cy, 13f, fillPaint)
                    fillPaint.color = 0xFFFFD0D0.toInt()
                    c.drawCircle(cx - 4f, cy - 4f, 3.4f, fillPaint)
                } else {
                    fillPaint.color = 0xFF3A0E12.toInt()
                    c.drawCircle(cx, cy, 13f, fillPaint)
                }
            }
            txt(c, "HOLD THROTTLE TO REV", UI_W * 0.5f, py + ph + 14f, 9.5f, COL_MUTED, Paint.Align.CENTER)
        } else if (controller.goTimer > 0f) {
            val alpha = (controller.goTimer / 1.35f).coerceIn(0f, 1f)
            val a = (alpha * 255f).roundToInt().coerceIn(0, 255) shl 24
            val col = a or (COL_GREEN and 0x00FFFFFF)
            txt(c, "GO!", UI_W * 0.5f + 2f, 72f, 50f, 0x99000000.toInt(), Paint.Align.CENTER, true)
            txt(c, "GO!", UI_W * 0.5f, 70f, 50f, col, Paint.Align.CENTER, true)
        }
    }

    private fun drawTelemetry(c: Canvas) {
        drawPanel(c, TELE_L, TELE_T, TELE_R, TELE_B, 9f, COL_PANEL, COL_BORDER)

        val frac = (snap[Snap.RPM] / 15000f).coerceIn(0f, 1f)
        val segN = 12
        val gap = 3f
        val totalW = (TELE_R - TELE_L) - 20f
        val segW = (totalW - (segN - 1) * gap) / segN
        val lit = (frac * segN + 0.001f).toInt().coerceIn(0, segN)
        val limiter = snap[Snap.REV_LIMITER] > 0.5f
        for (i in 0 until segN) {
            val sx = TELE_L + 10f + i * (segW + gap)
            val f = (i + 0.5f) / segN
            val col = when {
                limiter && ((timeSec * 22f).toInt() % 2 == 0) -> COL_PURPLE
                f < 0.55f -> COL_GREEN
                f < 0.72f -> COL_YELLOW
                f < 0.86f -> COL_ORANGE
                else -> COL_RED
            }
            fillPaint.color = if (i < lit) col else 0x332A3340
            c.drawRoundRect(sx, TELE_T + 8f, sx + segW, TELE_T + 17f, 2.2f, 2.2f, fillPaint)
        }

        val speed = snap[Snap.SPEED_KMH].roundToInt().coerceAtLeast(0)
        val speedCx = TELE_L + 50f
        txt(c, speed.toString(), speedCx, TELE_T + 62f, 32f, COL_WHITE, Paint.Align.CENTER, true)
        txt(c, "KM/H", speedCx, TELE_T + 75f, 8.5f, COL_MUTED, Paint.Align.CENTER)
        val gear = snap[Snap.GEAR].roundToInt().coerceIn(1, 8)
        val gearCx = TELE_L + 126f
        txt(c, gear.toString(), gearCx, TELE_T + 62f, 32f, COL_CYAN, Paint.Align.CENTER, true)
        txt(c, "GEAR", gearCx, TELE_T + 75f, 8.5f, COL_MUTED, Paint.Align.CENTER)

        val thr = snap[Snap.THROTTLE].coerceIn(0f, 1f)
        val brk = snap[Snap.BRAKE].coerceIn(0f, 1f)
        val leftL = TELE_L + 10f
        val leftR = TELE_L + 82f
        val rightL = TELE_L + 94f
        val rightR = TELE_L + 166f
        val barY = TELE_T + 99f
        val barH = 8f
        val lock = snap[Snap.WHEEL_LOCK]
        txt(c, "THR", leftL, TELE_T + 93f, 7.8f, COL_MUTED)
        txt(
            c,
            if (lock > 0.35f) "LOCK" else "BRK",
            rightL,
            TELE_T + 93f,
            7.8f,
            if (lock > 0.35f) COL_RED else COL_MUTED
        )
        fillPaint.color = 0x332A3340
        c.drawRoundRect(leftL, barY, leftR, barY + barH, 3f, 3f, fillPaint)
        c.drawRoundRect(rightL, barY, rightR, barY + barH, 3f, 3f, fillPaint)
        if (thr > 0.01f) {
            fillPaint.color = COL_GREEN
            c.drawRoundRect(leftL, barY, leftL + (leftR - leftL) * thr, barY + barH, 3f, 3f, fillPaint)
        }
        if (brk > 0.01f) {
            fillPaint.color = if (lock > 0.35f) COL_RED else COL_YELLOW
            c.drawRoundRect(rightL, barY, rightL + (rightR - rightL) * brk, barY + barH, 3f, 3f, fillPaint)
        }
    }

    private fun drawControls(c: Canvas) {
        drawSteerButton(c, STEER_LEFT_CX, -1, leftHeld)
        drawSteerButton(c, STEER_RIGHT_CX, 1, rightHeld)

        drawPedal(c, BRAKE_L, BRAKE_T, BRAKE_R, BRAKE_B, brakeHeld, COL_RED, "BRAKE", snap[Snap.BRAKE])
        drawPedal(
            c,
            THROTTLE_L,
            THROTTLE_T,
            THROTTLE_R,
            THROTTLE_B,
            throttleHeld,
            COL_GREEN,
            "THROTTLE",
            snap[Snap.THROTTLE]
        )

        val ersMode = snap[Snap.ERS_MODE].roundToInt().coerceIn(0, 3)
        val ersCol = when (ersMode) {
            0 -> COL_ERS_NONE
            1 -> COL_ERS_MED
            2 -> COL_ERS_HOT
            else -> COL_ERS_OVT
        }
        val deploying = snap[Snap.ERS_DEPLOYING] > 0.5f
        drawPanel(c, ERS_L, ERS_T, ERS_R, ERS_B, 8f, COL_PANEL, if (deploying) ersCol else 0x66FFFFFF)
        if (deploying) {
            strokePaint.color = ersCol
            strokePaint.strokeWidth = 2.4f
            c.drawRoundRect(ERS_L, ERS_T, ERS_R, ERS_B, 8f, 8f, strokePaint)
        }
        txt(c, "ERS", ERS_L + 8f, ERS_T + 15f, 8.5f, COL_MUTED)
        val ersPct = snap[Snap.ERS_PCT].coerceIn(0f, 100f)
        txt(c, "${ersPct.roundToInt()}%", ERS_R - 8f, ERS_T + 15f, 8.5f, COL_MUTED, Paint.Align.RIGHT, true)
        val modeName = when (ersMode) {
            0 -> "NONE"
            1 -> "MED"
            2 -> "HOT"
            else -> "OVT"
        }
        txt(c, modeName, (ERS_L + ERS_R) * 0.5f, ERS_T + 35f, 14.5f, ersCol, Paint.Align.CENTER, true)
        fillPaint.color = 0x44303A45
        c.drawRoundRect(ERS_L + 8f, ERS_B - 10f, ERS_R - 8f, ERS_B - 5f, 2.5f, 2.5f, fillPaint)
        fillPaint.color = ersCol
        c.drawRoundRect(
            ERS_L + 8f,
            ERS_B - 10f,
            ERS_L + 8f + (ERS_R - ERS_L - 16f) * ersPct / 100f,
            ERS_B - 5f,
            2.5f,
            2.5f,
            fillPaint
        )

        val drsState = snap[Snap.DRS_STATE].roundToInt()
        val armed = snap[Snap.DRS_ARMED] > 0.5f
        val drsLabel: String
        val drsCol: Int
        if (!armed) {
            drsLabel = "OFF"
            drsCol = COL_MUTED
        } else {
            when (drsState) {
                2 -> {
                    drsLabel = "OPEN"
                    drsCol = COL_CYAN
                }
                1 -> {
                    drsLabel = "READY"
                    drsCol = COL_GREEN
                }
                else -> {
                    drsLabel = "ARMED"
                    drsCol = COL_TEXT
                }
            }
        }
        drawPanel(c, DRS_L, DRS_T, DRS_R, DRS_B, 8f, COL_PANEL, if (drsState == 2) COL_CYAN else 0x66FFFFFF)
        if (drsState == 2) {
            strokePaint.color = COL_CYAN
            strokePaint.strokeWidth = 2.4f
            c.drawRoundRect(DRS_L, DRS_T, DRS_R, DRS_B, 8f, 8f, strokePaint)
        }
        txt(c, "DRS", DRS_L + 8f, DRS_T + 15f, 8.5f, COL_MUTED)
        if (armed && snap[Snap.DRS_ELIGIBLE] > 0.5f) {
            fillPaint.color = COL_GREEN
            c.drawCircle(DRS_R - 14f, DRS_T + 12f, 3.2f, fillPaint)
        }
        txt(c, drsLabel, (DRS_L + DRS_R) * 0.5f, DRS_T + 36f, 14.5f, drsCol, Paint.Align.CENTER, true)

        if (controller.manualGearbox) {
            val gear = snap[Snap.GEAR].roundToInt()
            drawShiftButton(c, SHIFT_DOWN_L, SHIFT_DOWN_R, "-", gear > 1, COL_CYAN)
            drawShiftButton(c, SHIFT_UP_L, SHIFT_UP_R, "+", gear < 8, COL_ORANGE)
        }

        if (controller.tiltEnabled) {
            drawPanel(c, 300f, 392f, 440f, 414f, 8f, COL_PANEL_SOFT, 0x5500E5FF)
            txt(c, "TILT STEERING", 370f, 407.5f, 9f, COL_CYAN, Paint.Align.CENTER)
        }
    }

    private fun drawSteerButton(c: Canvas, cx: Float, dir: Int, active: Boolean) {
        fillPaint.color = if (active) 0xCC12313C.toInt() else 0xAA0C1117.toInt()
        c.drawCircle(cx, STEER_CY, STEER_VIS_R, fillPaint)
        strokePaint.color = if (active) COL_CYAN else 0x66FFFFFF
        strokePaint.strokeWidth = if (active) 2.2f else 1.4f
        c.drawCircle(cx, STEER_CY, STEER_VIS_R, strokePaint)
        strokePaint.color = if (active) COL_CYAN else COL_TEXT
        strokePaint.strokeWidth = 4.6f
        val tipX = cx + dir * 11f
        val backX = cx - dir * 10f
        c.drawLine(backX, STEER_CY - 16f, tipX, STEER_CY, strokePaint)
        c.drawLine(backX, STEER_CY + 16f, tipX, STEER_CY, strokePaint)
    }

    private fun drawPedal(
        c: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        active: Boolean,
        color: Int,
        label: String,
        level: Float
    ) {
        val fill = if (active) (0x33000000 or (color and 0x00FFFFFF)) else 0xCC0C1117.toInt()
        drawPanel(c, l, t, r, b, 10f, fill, if (active) color else 0x55FFFFFF)
        if (active) {
            strokePaint.color = color
            strokePaint.strokeWidth = 2.2f
            c.drawRoundRect(l, t, r, b, 10f, 10f, strokePaint)
        }
        txt(c, label, (l + r) * 0.5f, (t + b) * 0.5f + 5f, 14f, if (active) COL_WHITE else COL_TEXT, Paint.Align.CENTER)
        fillPaint.color = 0x552A3340
        c.drawRoundRect(l + 12f, b - 20f, r - 12f, b - 14f, 3f, 3f, fillPaint)
        val lvl = level.coerceIn(0f, 1f)
        if (lvl > 0.01f) {
            fillPaint.color = color
            c.drawRoundRect(l + 12f, b - 20f, l + 12f + (r - l - 24f) * lvl, b - 14f, 3f, 3f, fillPaint)
        }
    }

    private fun drawShiftButton(
        c: Canvas,
        left: Float,
        right: Float,
        symbol: String,
        enabled: Boolean,
        color: Int
    ) {
        drawPanel(c, left, SHIFT_T, right, SHIFT_B, 8f, COL_PANEL, if (enabled) 0x66FFFFFF else 0x22FFFFFF)
        val cx = (left + right) * 0.5f
        txt(c, "SHIFT", cx, SHIFT_T + 15f, 8f, COL_MUTED, Paint.Align.CENTER)
        txt(
            c,
            symbol,
            cx,
            SHIFT_T + 40f,
            21f,
            if (enabled) color else COL_MUTED,
            Paint.Align.CENTER,
            true
        )
    }

    private fun drawPauseButton(c: Canvas) {
        drawPanel(c, PAUSE_L, PAUSE_T, PAUSE_R, PAUSE_B, 8f, COL_PANEL, COL_BORDER)
        fillPaint.color = COL_TEXT
        c.drawRoundRect(PAUSE_L + 14f, PAUSE_T + 12f, PAUSE_L + 19f, PAUSE_B - 12f, 2f, 2f, fillPaint)
        c.drawRoundRect(PAUSE_L + 24f, PAUSE_T + 12f, PAUSE_L + 29f, PAUSE_B - 12f, 2f, 2f, fillPaint)
    }

    private fun drawMenu(c: Canvas) {
        fillPaint.color = 0xB3000000.toInt()
        c.drawRect(0f, 0f, UI_W, UI_H, fillPaint)
        drawPanel(c, MENU_L, MENU_T, MENU_R, MENU_B, 14f, COL_PANEL, COL_BORDER)
        txt(c, "PIT MENU", UI_W * 0.5f, 44f, 22f, COL_WHITE, Paint.Align.CENTER, true)
        txt(c, "SIMULATION PAUSED", MENU_R - 22f, 44f, 9f, COL_MUTED, Paint.Align.RIGHT)
        strokePaint.color = 0x22FFFFFF
        strokePaint.strokeWidth = 1f
        c.drawLine(MENU_L + 24f, 54f, MENU_R - 24f, 54f, strokePaint)

        val labelX = MENU_L + 28f
        val mode = snap[Snap.SESSION_MODE].toInt()
        val comp = snap[Snap.COMPOUND].toInt().coerceIn(0, 2)

        // Row 1: session mode.
        txt(c, "SESSION", labelX, M_ROW1_T + 20f, 10.5f, COL_MUTED)
        drawMenuButton(c, M_TWO_1_L, M_ROW1_T, M_TWO_1_R, M_ROW1_T + ROW_H, "TIME TRIAL", mode == 0, COL_CYAN)
        drawMenuButton(c, M_TWO_2_L, M_ROW1_T, M_TWO_2_R, M_ROW1_T + ROW_H, "QUICK RACE", mode == 1, COL_CYAN)

        // Row 2: tyre compound.
        txt(c, "TYRES", labelX, M_ROW2_T + 20f, 10.5f, COL_MUTED)
        drawMenuButton(c, M_THREE_1_L, M_ROW2_T, M_THREE_1_R, M_ROW2_T + ROW_H, "SOFT", comp == 0, COL_RED)
        drawMenuButton(c, M_THREE_2_L, M_ROW2_T, M_THREE_2_R, M_ROW2_T + ROW_H, "MEDIUM", comp == 1, COL_YELLOW)
        drawMenuButton(c, M_THREE_3_L, M_ROW2_T, M_THREE_3_R, M_ROW2_T + ROW_H, "HARD", comp == 2, COL_WHITE)

        // Row 3: gearbox.
        txt(c, "GEARBOX", labelX, M_ROW3_T + 20f, 10.5f, COL_MUTED)
        drawMenuButton(c, M_TWO_1_L, M_ROW3_T, M_TWO_1_R, M_ROW3_T + ROW_H, "AUTO", !controller.manualGearbox, COL_CYAN)
        drawMenuButton(c, M_TWO_2_L, M_ROW3_T, M_TWO_2_R, M_ROW3_T + ROW_H, "MANUAL", controller.manualGearbox, COL_ORANGE)

        // Row 4: steering input.
        txt(c, "STEERING", labelX, M_ROW4_T + 20f, 10.5f, COL_MUTED)
        drawMenuButton(c, M_TWO_1_L, M_ROW4_T, M_TWO_1_R, M_ROW4_T + ROW_H, "TOUCH", !controller.tiltEnabled, COL_CYAN)
        drawMenuButton(c, M_TWO_2_L, M_ROW4_T, M_TWO_2_R, M_ROW4_T + ROW_H, "TILT", controller.tiltEnabled, COL_GREEN)

        // Row 5: graphics preset.
        txt(c, "GRAPHICS", labelX, M_ROW5_T + 20f, 10.5f, COL_MUTED)
        drawMenuButton(
            c, M_TWO_1_L, M_ROW5_T, M_TWO_1_R, M_ROW5_T + ROW_H, "ULTRA",
            controller.graphicsPreset == GraphicsPreset.ULTRA, COL_ORANGE
        )
        drawMenuButton(
            c, M_TWO_2_L, M_ROW5_T, M_TWO_2_R, M_ROW5_T + ROW_H, "BALANCED",
            controller.graphicsPreset == GraphicsPreset.BALANCED, COL_CYAN
        )

        // Bottom action row.
        drawMenuButton(c, M_RESET_L, M_BOT_T, M_RESET_R, M_BOT_B, "RESET CAR", false, COL_MUTED)
        drawMenuButton(c, M_RESTART_L, M_BOT_T, M_RESTART_R, M_BOT_B, "RESTART", false, COL_ORANGE)
        drawMenuButton(c, M_RESUME_L, M_BOT_T, M_RESUME_R, M_BOT_B, "RESUME", true, COL_GREEN, true)
        txt(c, "BACK CLOSES MENU", UI_W * 0.5f, 374f, 8.5f, COL_MUTED, Paint.Align.CENTER)
    }

    private fun drawMenuButton(
        c: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        label: String,
        active: Boolean,
        accent: Int,
        filled: Boolean = false
    ) {
        val fill = when {
            filled -> 0xCC0F7A43.toInt()
            active -> 0x44000000 or (accent and 0x00FFFFFF)
            else -> 0xCC121922.toInt()
        }
        drawPanel(c, l, t, r, b, 8f, fill, if (active || filled) accent else 0x33FFFFFF)
        if (active && !filled) {
            strokePaint.color = accent
            strokePaint.strokeWidth = 1.8f
            c.drawRoundRect(l, t, r, b, 8f, 8f, strokePaint)
        }
        txt(
            c,
            label,
            (l + r) * 0.5f,
            (t + b) * 0.5f + 4.2f,
            11.5f,
            if (active || filled) COL_WHITE else COL_TEXT,
            Paint.Align.CENTER
        )
    }

    private fun drawFinish(c: Canvas) {
        fillPaint.color = 0x99000000.toInt()
        c.drawRect(0f, 0f, UI_W, UI_H, fillPaint)
        val l = 235f
        val t = 82f
        val r = 665f
        val b = 346f
        drawPanel(c, l, t, r, b, 14f, COL_PANEL, COL_BORDER)
        val cx = UI_W * 0.5f
        txt(c, "RACE COMPLETE", cx, 118f, 21f, COL_GREEN, Paint.Align.CENTER)
        val pos = snap[Snap.POSITION].roundToInt()
        val totalCars = snap[Snap.TOTAL_CARS].roundToInt().coerceAtLeast(1)
        val posCol = when (pos) {
            1 -> COL_YELLOW
            2 -> 0xFFC0C8D0.toInt()
            3 -> 0xFFCD7F32.toInt()
            else -> COL_WHITE
        }
        txt(c, "P$pos / $totalCars", cx, 153f, 27f, posCol, Paint.Align.CENTER, true)
        txt(c, "TOTAL TIME  " + fmtClock(snap[Snap.RACE_TIME], false), cx, 179f, 11.5f, COL_TEXT, Paint.Align.CENTER)
        txt(c, "BEST LAP  " + fmtClock(snap[Snap.BEST_LAP], true), cx, 202f, 11f, COL_PURPLE, Paint.Align.CENTER)
        txt(c, "LAST LAP  " + fmtClock(snap[Snap.LAST_LAP], true), cx, 221f, 11f, COL_MUTED, Paint.Align.CENTER)
        drawMenuButton(c, FIN_RESTART_L, FIN_BTN_T, FIN_RESTART_R, FIN_BTN_B, "RACE AGAIN", true, COL_GREEN, true)
        drawMenuButton(c, FIN_MENU_L, FIN_BTN_T, FIN_MENU_R, FIN_BTN_B, "PIT MENU", false, COL_CYAN)
    }
}
