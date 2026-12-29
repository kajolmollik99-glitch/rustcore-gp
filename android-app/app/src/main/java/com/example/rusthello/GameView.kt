package com.example.rusthello

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Snapshot layout (keep in sync with rust-core/src/game.rs).
private const val SNAP_LEN = 88
private const val S_X = 0
private const val S_Y = 1
private const val S_HEADING = 2
private const val S_SPEED_KMH = 3
private const val S_GEAR = 4
private const val S_RPM = 5
private const val S_ERS_PCT = 6
private const val S_ERS_MODE = 7
private const val S_DRS_STATE = 8
private const val S_COMPOUND = 9
private const val S_TYRE_WEAR = 10
private const val S_TYRE_TEMP = 11
private const val S_LAP = 12
private const val S_TOTAL_LAPS = 13
private const val S_LAP_TIME = 14
private const val S_SECTOR1 = 15
private const val S_SECTOR2 = 16
private const val S_SECTOR3 = 17
private const val S_DELTA = 18
private const val S_DELTA_FLAG = 19
private const val S_POSITION = 20
private const val S_TOTAL_CARS = 21
private const val S_START_LIGHTS = 22
private const val S_RACE_PHASE = 23
private const val S_SURFACE = 24
private const val S_VIBRATION = 25
private const val S_WHEEL_LOCK = 26
private const val S_THROTTLE = 27
private const val S_BRAKE = 28
private const val S_STEER = 29
private const val S_GAP_AHEAD = 30
private const val S_BEST_LAP = 31
private const val S_LAST_LAP = 32
private const val S_DRS_ELIGIBLE = 33
private const val S_ERS_DEPLOYED_PCT = 34
private const val S_SESSION_MODE = 35
private const val S_RACE_TIME = 36
private const val S_DRS_ARMED = 37
private const val S_LAP_RUNNING = 38
private const val S_RACE_FINISHED = 39
private const val S_DRS_ZONE = 41
private const val S_LAP_VALID = 42
private const val S_ERS_DEPLOYING = 43
private const val S_AUTO_GEARBOX = 46
private const val S_REV_LIMITER = 47
private const val RIVAL_BASE = 48
private const val RIVAL_STRIDE = 8
private const val RIVAL_ACTIVE = 0
private const val RIVAL_X = 1
private const val RIVAL_Y = 2
private const val RIVAL_HEADING = 3
private const val RIVAL_LAP = 5
private const val RIVAL_POSITION = 6
private const val RIVAL_FINISHED = 7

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

// Pause / mode menu layout.
private const val MENU_L = 190f
private const val MENU_T = 24f
private const val MENU_R = 710f
private const val MENU_B = 396f
private const val M_ROW1_T = 84f
private const val M_ROW1_B = 122f
private const val M_ROW2_T = 142f
private const val M_ROW2_B = 180f
private const val M_ROW3_T = 200f
private const val M_ROW3_B = 238f
private const val M_ROW4_T = 258f
private const val M_ROW4_B = 296f
private const val M_BOT_T = 314f
private const val M_BOT_B = 360f
private const val M_TWO_1_L = 372f
private const val M_TWO_1_R = 484f
private const val M_TWO_2_L = 492f
private const val M_TWO_2_R = 604f
private const val M_THREE_1_L = 372f
private const val M_THREE_1_R = 444f
private const val M_THREE_2_L = 450f
private const val M_THREE_2_R = 522f
private const val M_THREE_3_L = 528f
private const val M_THREE_3_R = 600f
private const val M_RESET_L = 218f
private const val M_RESET_R = 328f
private const val M_RESTART_L = 340f
private const val M_RESTART_R = 486f
private const val M_RESUME_L = 498f
private const val M_RESUME_R = 682f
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
private val COL_GRASS = 0xFF0C2317.toInt()

private const val PHASE_TIME_TRIAL = 0
private const val PHASE_GRID = 1
private const val PHASE_RACING = 2
private const val PHASE_FINISHED = 3

private enum class Hold { LEFT, RIGHT, THROTTLE, BRAKE }

class GameView(context: Context) : View(context), SensorEventListener {
    private val activity = context as MainActivity
    private val trackData: TrackData
    private val trackArt: TrackArt
    private val carArt = CarArt()

    private var snap = FloatArray(SNAP_LEN)
    private var viewW = 0
    private var viewH = 0
    private var uiScale = 1f
    private var uiOx = 0f
    private var uiOy = 0f

    // Simulation / camera state.
    private var prevPhase = -1
    private var goTimer = 0f
    private var timeSec = 0f
    private var camX = 0f
    private var camY = 0f
    private var camZoom = 5f
    private var snapCamera = true

    // Input state.
    private val holds = HashMap<Int, Hold>()
    private var leftHeld = false
    private var rightHeld = false
    private var throttleHeld = false
    private var brakeHeld = false
    private var steerOut = 0f
    private var menuOpen = false
    private var manualGearbox = false
    private var tiltEnabled = false

    // Tilt sensor.
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var sensorRegistered = false
    private var accelX = 0f
    private var tiltZero = 0f
    private var tiltCalibrated = false
    private var tiltSteer = 0f

    // Choreographer loop.
    private var attached = false
    private var hostResumed = false
    private var loopRunning = false
    private var frameScheduled = false
    private var lastFrameNanos = 0L
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            if (!loopRunning) return
            val dt = if (lastFrameNanos == 0L) {
                0f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.05f)
            }
            lastFrameNanos = frameTimeNanos
            update(dt)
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
        val rawGeometry = activity.nativeTrackGeometry()
        trackData = TrackData(rawGeometry)
        trackArt = TrackArt(trackData)
        activity.nativeStartSession(0)
        snap = activity.nativeSnapshot()
        prevPhase = snap[S_RACE_PHASE].toInt()
    }

    fun onHostResume() {
        hostResumed = true
        if (attached) {
            if (tiltEnabled) {
                tiltCalibrated = false
                registerSensor()
            }
            startLoop()
        }
    }

    fun onHostPause() {
        hostResumed = false
        stopLoop()
        unregisterSensor()
        resetInputState()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        if (hostResumed) {
            if (tiltEnabled) {
                tiltCalibrated = false
                registerSensor()
            }
            startLoop()
        }
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        unregisterSensor()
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
        snapCamera = true
    }

    private fun startLoop() {
        if (loopRunning) return
        loopRunning = true
        lastFrameNanos = 0L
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

    private fun update(dt: Float) {
        if (viewW <= 0 || viewH <= 0 || menuOpen) return
        timeSec += dt

        // Optional tilt steering (accelerometer along the long landscape axis).
        if (tiltEnabled) {
            val raw = (accelX - tiltZero) / 3.2f
            val dead = 0.07f
            val mag = abs(raw)
            val target = if (mag <= dead) {
                0f
            } else {
                val v = ((mag - dead) / (1f - dead)).coerceIn(0f, 1f)
                if (raw < 0f) -v else v
            }
            tiltSteer += (target - tiltSteer) * min(1f, dt * 12f)
        } else {
            tiltSteer = 0f
        }

        // Progressive touch steering and smooth return to centre.
        val touchSteer = when {
            leftHeld && !rightHeld -> -1f
            rightHeld && !leftHeld -> 1f
            else -> 0f
        }
        if (touchSteer != 0f) {
            val diff = touchSteer - steerOut
            val rate = 5.5f * dt
            steerOut += diff.coerceIn(-rate, rate)
        } else if (tiltEnabled) {
            steerOut += (tiltSteer - steerOut) * min(1f, dt * 14f)
        } else {
            val rate = 8.0f * dt
            steerOut += (-steerOut).coerceIn(-rate, rate)
        }
        steerOut = steerOut.coerceIn(-1f, 1f)

        val phase = snap[S_RACE_PHASE].toInt()
        val throttle = if (throttleHeld && phase != PHASE_FINISHED) 1f else 0f
        val brake = if (brakeHeld && phase != PHASE_FINISHED) 1f else 0f
        activity.nativeSetInputs(throttle, brake, steerOut)
        if (dt > 0f) activity.nativeStep(dt)
        snap = activity.nativeSnapshot()

        val newPhase = snap[S_RACE_PHASE].toInt()
        if (prevPhase == PHASE_GRID && newPhase == PHASE_RACING) {
            goTimer = 1.35f
        }
        if (newPhase == PHASE_GRID && prevPhase != PHASE_GRID) {
            goTimer = 0f
        }
        prevPhase = newPhase
        if (goTimer > 0f) goTimer = max(0f, goTimer - dt)

        updateCamera(dt)
    }

    private fun updateCamera(dt: Float) {
        if (snap.size < 48) return
        val px = snap[S_X]
        val py = snap[S_Y]
        val heading = snap[S_HEADING]
        val speedKmh = snap[S_SPEED_KMH]
        val speed = speedKmh / 3.6f
        // Velocity lead: look further down the road as speed builds.
        val lead = (6f + speed * 0.46f).coerceAtMost(36f)
        val tx = px + cos(heading) * lead
        val ty = py + sin(heading) * lead
        val speedFrac = (speedKmh / 330f).coerceIn(0f, 1f)
        val span = 155f + (235f - 155f) * speedFrac
        val targetZoom = viewH / span
        if (snapCamera || abs(camX - tx) > 140f || abs(camY - ty) > 140f) {
            camX = tx
            camY = ty
            camZoom = targetZoom
            snapCamera = false
        } else {
            val k = 1f - exp(-dt * 5.5f)
            camX += (tx - camX) * k
            camY += (ty - camY) * k
            val kz = 1f - exp(-dt * 2.4f)
            camZoom += (targetZoom - camZoom) * kz
        }
    }

    // ------------------------------------------------------------------
    // Touch input, menu actions and sensor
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
        if (menuOpen) {
            handleMenuTap(vx, vy)
            return
        }
        val phase = snap[S_RACE_PHASE].toInt()
        if (phase == PHASE_FINISHED) {
            if (inRect(vx, vy, FIN_RESTART_L, FIN_BTN_T, FIN_RESTART_R, FIN_BTN_B)) {
                haptic()
                startMode(snap[S_SESSION_MODE].toInt())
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
            activity.nativeCycleErsMode()
            refreshSnap()
            return
        }
        if (inRect(vx, vy, DRS_L, DRS_T, DRS_R, DRS_B)) {
            haptic()
            activity.nativeToggleDrs()
            refreshSnap()
            return
        }
        if (manualGearbox) {
            if (inRect(vx, vy, SHIFT_DOWN_L, SHIFT_T, SHIFT_DOWN_R, SHIFT_B)) {
                haptic()
                activity.nativeShiftDown()
                return
            }
            if (inRect(vx, vy, SHIFT_UP_L, SHIFT_T, SHIFT_UP_R, SHIFT_B)) {
                haptic()
                activity.nativeShiftUp()
                return
            }
        }
        val hold: Hold? = when {
            hypot(vx - STEER_LEFT_CX, vy - STEER_CY) <= STEER_HIT_R -> Hold.LEFT
            hypot(vx - STEER_RIGHT_CX, vy - STEER_CY) <= STEER_HIT_R -> Hold.RIGHT
            inRect(vx, vy, BRAKE_L, BRAKE_T, BRAKE_R, BRAKE_B) -> Hold.BRAKE
            inRect(vx, vy, THROTTLE_L, THROTTLE_T, THROTTLE_R, THROTTLE_B) -> Hold.THROTTLE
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
                Hold.LEFT -> leftHeld = true
                Hold.RIGHT -> rightHeld = true
                Hold.THROTTLE -> throttleHeld = true
                Hold.BRAKE -> brakeHeld = true
            }
        }
    }

    private fun resetInputState() {
        holds.clear()
        recomputeHolds()
        steerOut = 0f
        activity.nativeSetInputs(0f, 0f, 0f)
    }

    private fun haptic() {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun inRect(x: Float, y: Float, l: Float, t: Float, r: Float, b: Float): Boolean =
        x >= l && x <= r && y >= t && y <= b

    private fun refreshSnap() {
        snap = activity.nativeSnapshot()
    }

    fun handleBack(): Boolean {
        if (menuOpen) closeMenu() else openMenu()
        return true
    }

    private fun openMenu() {
        if (menuOpen) return
        menuOpen = true
        resetInputState()
    }

    private fun closeMenu() {
        if (!menuOpen) return
        menuOpen = false
        resetInputState()
    }

    private fun startMode(mode: Int) {
        activity.nativeStartSession(mode)
        manualGearbox = false
        activity.nativeSetManualGearbox(false)
        holds.clear()
        recomputeHolds()
        steerOut = 0f
        tiltSteer = 0f
        goTimer = 0f
        prevPhase = -1
        snapCamera = true
        menuOpen = false
        refreshSnap()
    }

    private fun restartCurrentSession() {
        startMode(snap[S_SESSION_MODE].toInt())
    }

    private fun setManual(manual: Boolean) {
        manualGearbox = manual
        activity.nativeSetManualGearbox(manual)
        refreshSnap()
    }

    private fun setTilt(enabled: Boolean) {
        tiltEnabled = enabled
        tiltSteer = 0f
        steerOut = 0f
        if (enabled) {
            tiltCalibrated = false
            registerSensor()
        } else {
            unregisterSensor()
        }
    }

    private fun handleMenuTap(vx: Float, vy: Float) {
        // Bottom action row.
        if (inRect(vx, vy, M_RESET_L, M_BOT_T, M_RESET_R, M_BOT_B)) {
            haptic()
            menuOpen = false
            resetInputState()
            activity.nativeResetCar()
            snapCamera = true
            goTimer = 0f
            refreshSnap()
            return
        }
        if (inRect(vx, vy, M_RESTART_L, M_BOT_T, M_RESTART_R, M_BOT_B)) {
            haptic()
            restartCurrentSession()
            return
        }
        if (inRect(vx, vy, M_RESUME_L, M_BOT_T, M_RESUME_R, M_BOT_B)) {
            haptic()
            closeMenu()
            return
        }
        // Row 1: session mode.
        if (inRect(vx, vy, M_TWO_1_L, M_ROW1_T, M_TWO_1_R, M_ROW1_B)) {
            haptic()
            startMode(0)
            return
        }
        if (inRect(vx, vy, M_TWO_2_L, M_ROW1_T, M_TWO_2_R, M_ROW1_B)) {
            haptic()
            startMode(1)
            return
        }
        // Row 2: tyre compound.
        if (inRect(vx, vy, M_THREE_1_L, M_ROW2_T, M_THREE_1_R, M_ROW2_B)) {
            haptic()
            activity.nativeSelectCompound(0)
            refreshSnap()
            return
        }
        if (inRect(vx, vy, M_THREE_2_L, M_ROW2_T, M_THREE_2_R, M_ROW2_B)) {
            haptic()
            activity.nativeSelectCompound(1)
            refreshSnap()
            return
        }
        if (inRect(vx, vy, M_THREE_3_L, M_ROW2_T, M_THREE_3_R, M_ROW2_B)) {
            haptic()
            activity.nativeSelectCompound(2)
            refreshSnap()
            return
        }
        // Row 3: gearbox.
        if (inRect(vx, vy, M_TWO_1_L, M_ROW3_T, M_TWO_1_R, M_ROW3_B)) {
            haptic()
            setManual(false)
            return
        }
        if (inRect(vx, vy, M_TWO_2_L, M_ROW3_T, M_TWO_2_R, M_ROW3_B)) {
            haptic()
            setManual(true)
            return
        }
        // Row 4: steering mode.
        if (inRect(vx, vy, M_TWO_1_L, M_ROW4_T, M_TWO_1_R, M_ROW4_B)) {
            haptic()
            setTilt(false)
            return
        }
        if (inRect(vx, vy, M_TWO_2_L, M_ROW4_T, M_TWO_2_R, M_ROW4_B)) {
            haptic()
            setTilt(true)
            return
        }
    }

    private fun registerSensor() {
        if (sensorRegistered || !attached || !hostResumed) return
        val acc = accelerometer ?: return
        sensorRegistered = sensorManager.registerListener(this, acc, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun unregisterSensor() {
        if (sensorRegistered) {
            sensorManager.unregisterListener(this)
            sensorRegistered = false
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        if (event.values.size == 0) return
        val ax = event.values[0]
        if (!tiltCalibrated) {
            tiltZero = ax
            accelX = ax
            tiltCalibrated = true
        } else {
            accelX += (ax - accelX) * 0.25f
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
    }

    // ------------------------------------------------------------------
    // Rendering: world, HUD and overlays
    // ------------------------------------------------------------------
    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        canvas.drawColor(COL_GRASS)
        if (w <= 0 || h <= 0 || snap.size < SNAP_LEN) return

        val vibrating = !menuOpen && snap[S_VIBRATION] > 0.5f
        val shakeX = if (vibrating) sin(timeSec * 73f) * 2.4f * uiScale else 0f
        val shakeY = if (vibrating) cos(timeSec * 61f) * 2.0f * uiScale else 0f

        // World-space pass: cached track bitmap + vector cars.
        canvas.save()
        canvas.translate(w * 0.5f + shakeX, h * 0.5f + shakeY)
        canvas.scale(camZoom, camZoom)
        canvas.translate(-camX, -camY)
        trackArt.draw(canvas)
        drawCars(canvas)
        canvas.restore()

        // Virtual 900x420 HUD space.
        canvas.save()
        canvas.translate(uiOx, uiOy)
        canvas.scale(uiScale, uiScale)
        drawVirtualBadges(canvas)
        drawHud(canvas)
        if (menuOpen) {
            drawMenu(canvas)
        } else if (snap[S_RACE_PHASE].toInt() == PHASE_FINISHED) {
            drawFinish(canvas)
        }
        canvas.restore()
    }

    private fun drawCars(c: Canvas) {
        for (i in 0 until 5) {
            val base = RIVAL_BASE + i * RIVAL_STRIDE
            if (snap[base + RIVAL_ACTIVE] < 0.5f) continue
            carArt.drawCar(
                c,
                snap[base + RIVAL_X],
                snap[base + RIVAL_Y],
                snap[base + RIVAL_HEADING],
                i,
                false,
                false,
                false,
                0f
            )
        }
        // Pulsing halo under the player's car.
        strokePaint.color = 0x9900E5FF.toInt()
        strokePaint.strokeWidth = 0.16f
        val ringR = 3.35f + 0.16f * sin(timeSec * 6f)
        c.drawCircle(snap[S_X], snap[S_Y], ringR, strokePaint)

        carArt.drawCar(
            c,
            snap[S_X],
            snap[S_Y],
            snap[S_HEADING],
            5,
            true,
            snap[S_DRS_STATE] > 1.5f,
            snap[S_BRAKE] > 0.08f,
            snap[S_WHEEL_LOCK]
        )
    }

    private fun drawVirtualBadges(c: Canvas) {
        val phase = snap[S_RACE_PHASE].toInt()
        if (phase != PHASE_GRID && phase != PHASE_RACING) return
        for (i in 0 until 5) {
            val base = RIVAL_BASE + i * RIVAL_STRIDE
            if (snap[base + RIVAL_ACTIVE] < 0.5f) continue
            val sx = viewW * 0.5f + (snap[base + RIVAL_X] - camX) * camZoom
            val sy = viewH * 0.5f + (snap[base + RIVAL_Y] - camY) * camZoom
            val vx = (sx - uiOx) / uiScale
            val vy = (sy - uiOy) / uiScale - 2.9f * camZoom / uiScale - 5f
            if (vx < -20f || vx > UI_W + 20f || vy < -20f || vy > UI_H + 20f) continue
            val pos = snap[base + RIVAL_POSITION].roundToInt()
            if (pos <= 0) continue
            fillPaint.color = carArt.liveryPrimary[i]
            c.drawCircle(vx, vy, 7.2f, fillPaint)
            strokePaint.color = 0xCC0B1016.toInt()
            strokePaint.strokeWidth = 1.4f
            c.drawCircle(vx, vy, 7.2f, strokePaint)
            txt(c, pos.toString(), vx, vy + 3.3f, 9.5f, COL_BLACK, Paint.Align.CENTER, true)
        }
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

    private fun drawHud(c: Canvas) {
        drawTimingBox(c)
        if (snap[S_SESSION_MODE] > 0.5f) drawStandingsTower(c)
        drawStartLights(c)
        drawTelemetry(c)
        drawControls(c)
        drawPauseButton(c)

        val phase = snap[S_RACE_PHASE].toInt()
        if (phase == PHASE_TIME_TRIAL || phase == PHASE_RACING) {
            val surface = snap[S_SURFACE].toInt()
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
            if (snap[S_LAP_VALID] < 0.5f) {
                txt(c, "LAP INVALID", UI_W * 0.5f, 140f, 11f, COL_RED, Paint.Align.CENTER)
            }
        }
    }

    private fun drawTimingBox(c: Canvas) {
        val lx = 12f
        val ly = 10f
        val lw = 274f
        val lh = 150f
        val modeRace = snap[S_SESSION_MODE] > 0.5f
        val phase = snap[S_RACE_PHASE].toInt()
        val running = snap[S_LAP_RUNNING] > 0.5f
        drawPanel(c, lx, ly, lx + lw, ly + lh, 10f, COL_PANEL, COL_BORDER)
        // Team-colour accent strip.
        fillPaint.color = COL_ORANGE
        c.drawRoundRect(lx + 6f, ly + 10f, lx + 9.5f, ly + lh - 10f, 2f, 2f, fillPaint)

        val x = lx + 16f
        val right = lx + lw - 12f
        if (!modeRace) {
            txt(c, "TIME TRIAL", x, ly + 25f, 13.5f, COL_CYAN)
            txt(c, "BEST " + fmtClock(snap[S_BEST_LAP], true), right, ly + 25f, 10f, COL_MUTED, Paint.Align.RIGHT)
        } else {
            val pos = snap[S_POSITION].roundToInt()
            val totalCars = snap[S_TOTAL_CARS].roundToInt().coerceAtLeast(1)
            txt(c, "P$pos/$totalCars", x, ly + 27f, 19f, COL_WHITE, Paint.Align.LEFT, true)
            val lap = snap[S_LAP].roundToInt()
            val totalLaps = snap[S_TOTAL_LAPS].roundToInt().coerceAtLeast(1)
            txt(c, "LAP $lap/$totalLaps", right, ly + 25f, 15f, COL_WHITE, Paint.Align.RIGHT)
        }

        // Main lap timer.
        val dashes = !modeRace && !running
        txt(c, fmtClock(snap[S_LAP_TIME], dashes), x, ly + 63f, 29f, COL_WHITE, Paint.Align.LEFT, true)

        // Delta (Time Trial) or gap ahead (Quick Race).
        if (!modeRace) {
            val best = snap[S_BEST_LAP]
            if (best > 0f && running) {
                val flag = snap[S_DELTA_FLAG].toInt()
                val col = when (flag) {
                    2 -> COL_PURPLE
                    1 -> COL_GREEN
                    3 -> COL_RED
                    else -> COL_MUTED
                }
                txt(c, fmtDelta(snap[S_DELTA]), right, ly + 62f, 16f, col, Paint.Align.RIGHT, true)
            }
        } else {
            val pos = snap[S_POSITION].roundToInt()
            if (phase == PHASE_GRID) {
                txt(c, "GRID", right, ly + 61f, 13f, COL_MUTED, Paint.Align.RIGHT)
            } else if (pos <= 1) {
                txt(c, "LEADER", right, ly + 61f, 13f, COL_GREEN, Paint.Align.RIGHT)
            } else {
                txt(c, "GAP", right, ly + 45f, 9f, COL_MUTED, Paint.Align.RIGHT)
                val gap = snap[S_GAP_AHEAD]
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

        // Last / best laps.
        txt(c, "LAST " + fmtClock(snap[S_LAST_LAP], true), x, ly + 82f, 9.5f, COL_MUTED)
        txt(
            c,
            "BEST " + fmtClock(snap[S_BEST_LAP], true),
            right,
            ly + 82f,
            9.5f,
            if (modeRace) COL_MUTED else COL_PURPLE,
            Paint.Align.RIGHT
        )

        // Sector split boxes.
        val sy = ly + 90f
        val sw = 80f
        val sh = 20f
        for (i in 0..2) {
            val sx = lx + 12f + i * (sw + 5f)
            drawPanel(c, sx, sy, sx + sw, sy + sh, 4f, COL_PANEL_SOFT, 0)
            txt(c, "S${i + 1}", sx + 6f, sy + 13.5f, 8f, COL_MUTED)
            val t = when (i) {
                0 -> snap[S_SECTOR1]
                1 -> snap[S_SECTOR2]
                else -> snap[S_SECTOR3]
            }
            txt(c, fmtSeconds3(t), sx + sw - 6f, sy + 14f, 9f, if (t > 0f) COL_WHITE else COL_MUTED, Paint.Align.RIGHT, true)
        }

        // Tyre compound, wear and temperature.
        val comp = snap[S_COMPOUND].toInt().coerceIn(0, 2)
        val ty = ly + 132f
        fillPaint.color = compoundColor(comp)
        c.drawCircle(x + 8f, ty, 8.5f, fillPaint)
        txt(c, compoundLetter(comp), x + 8f, ty + 3.6f, 10.5f, COL_BLACK, Paint.Align.CENTER, true)
        val wear = snap[S_TYRE_WEAR]
        val wearCol = when {
            wear < 40f -> COL_GREEN
            wear < 70f -> COL_YELLOW
            else -> COL_RED
        }
        txt(c, "WEAR ${wear.roundToInt()}%", x + 22f, ty + 3.5f, 9.5f, wearCol)
        val temp = snap[S_TYRE_TEMP]
        txt(c, "TEMP ${temp.roundToInt()}°C", right, ty + 3.5f, 9.5f, tyreTempColor(comp, temp), Paint.Align.RIGHT)
    }

    private fun drawStandingsTower(c: Canvas) {
        val x = 12f
        val y = 166f
        val w = 274f
        val rows = snap[S_TOTAL_CARS].roundToInt().coerceIn(1, 6)
        val rowH = 16.4f
        drawPanel(c, x, y, x + w, y + 5f + rows * rowH + 4f, 8f, COL_PANEL, COL_BORDER)
        val playerPos = snap[S_POSITION].roundToInt()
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
                lap = snap[S_LAP].roundToInt()
                finished = snap[S_RACE_FINISHED] > 0.5f
            } else {
                for (i in 0 until 5) {
                    val base = RIVAL_BASE + i * RIVAL_STRIDE
                    if (snap[base + RIVAL_ACTIVE] > 0.5f && snap[base + RIVAL_POSITION].roundToInt() == pos) {
                        found = true
                        rivalIdx = i
                        lap = snap[base + RIVAL_LAP].roundToInt()
                        finished = snap[base + RIVAL_FINISHED] > 0.5f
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
            val color = if (isPlayer) COL_ORANGE else carArt.liveryPrimary[rivalIdx]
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
        val phase = snap[S_RACE_PHASE].toInt()
        if (phase == PHASE_GRID) {
            val lights = snap[S_START_LIGHTS].roundToInt().coerceIn(0, 5)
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
        } else if (goTimer > 0f) {
            val alpha = (goTimer / 1.35f).coerceIn(0f, 1f)
            val a = (alpha * 255f).roundToInt().coerceIn(0, 255) shl 24
            val col = a or (COL_GREEN and 0x00FFFFFF)
            txt(c, "GO!", UI_W * 0.5f + 2f, 72f, 50f, 0x99000000.toInt(), Paint.Align.CENTER, true)
            txt(c, "GO!", UI_W * 0.5f, 70f, 50f, col, Paint.Align.CENTER, true)
        }
    }

    private fun drawTelemetry(c: Canvas) {
        drawPanel(c, TELE_L, TELE_T, TELE_R, TELE_B, 9f, COL_PANEL, COL_BORDER)

        // RPM LED strip.
        val frac = (snap[S_RPM] / 15000f).coerceIn(0f, 1f)
        val segN = 12
        val gap = 3f
        val totalW = (TELE_R - TELE_L) - 20f
        val segW = (totalW - (segN - 1) * gap) / segN
        val lit = (frac * segN + 0.001f).toInt().coerceIn(0, segN)
        val limiter = snap[S_REV_LIMITER] > 0.5f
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

        // Big speed and gear readouts.
        val speed = snap[S_SPEED_KMH].roundToInt().coerceAtLeast(0)
        val speedCx = TELE_L + 50f
        txt(c, speed.toString(), speedCx, TELE_T + 62f, 32f, COL_WHITE, Paint.Align.CENTER, true)
        txt(c, "KM/H", speedCx, TELE_T + 75f, 8.5f, COL_MUTED, Paint.Align.CENTER)
        val gear = snap[S_GEAR].roundToInt().coerceIn(1, 8)
        val gearCx = TELE_L + 126f
        txt(c, gear.toString(), gearCx, TELE_T + 62f, 32f, COL_CYAN, Paint.Align.CENTER, true)
        txt(c, "GEAR", gearCx, TELE_T + 75f, 8.5f, COL_MUTED, Paint.Align.CENTER)

        // Throttle / brake bars.
        val thr = snap[S_THROTTLE].coerceIn(0f, 1f)
        val brk = snap[S_BRAKE].coerceIn(0f, 1f)
        val leftL = TELE_L + 10f
        val leftR = TELE_L + 82f
        val rightL = TELE_L + 94f
        val rightR = TELE_L + 166f
        val barY = TELE_T + 99f
        val barH = 8f
        val lock = snap[S_WHEEL_LOCK]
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

        drawPedal(c, BRAKE_L, BRAKE_T, BRAKE_R, BRAKE_B, brakeHeld, COL_RED, "BRAKE", snap[S_BRAKE])
        drawPedal(
            c,
            THROTTLE_L,
            THROTTLE_T,
            THROTTLE_R,
            THROTTLE_B,
            throttleHeld,
            COL_GREEN,
            "THROTTLE",
            snap[S_THROTTLE]
        )

        // ERS mode / battery button.
        val ersMode = snap[S_ERS_MODE].roundToInt().coerceIn(0, 3)
        val ersCol = when (ersMode) {
            0 -> COL_ERS_NONE
            1 -> COL_ERS_MED
            2 -> COL_ERS_HOT
            else -> COL_ERS_OVT
        }
        val deploying = snap[S_ERS_DEPLOYING] > 0.5f
        drawPanel(c, ERS_L, ERS_T, ERS_R, ERS_B, 8f, COL_PANEL, if (deploying) ersCol else 0x66FFFFFF)
        if (deploying) {
            strokePaint.color = ersCol
            strokePaint.strokeWidth = 2.4f
            c.drawRoundRect(ERS_L, ERS_T, ERS_R, ERS_B, 8f, 8f, strokePaint)
        }
        txt(c, "ERS", ERS_L + 8f, ERS_T + 15f, 8.5f, COL_MUTED)
        val ersPct = snap[S_ERS_PCT].coerceIn(0f, 100f)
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

        // DRS arm / status button.
        val drsState = snap[S_DRS_STATE].roundToInt()
        val armed = snap[S_DRS_ARMED] > 0.5f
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
        if (armed && snap[S_DRS_ELIGIBLE] > 0.5f) {
            fillPaint.color = COL_GREEN
            c.drawCircle(DRS_R - 14f, DRS_T + 12f, 3.2f, fillPaint)
        }
        txt(c, drsLabel, (DRS_L + DRS_R) * 0.5f, DRS_T + 36f, 14.5f, drsCol, Paint.Align.CENTER, true)

        // Manual gearbox paddles.
        if (manualGearbox) {
            val gear = snap[S_GEAR].roundToInt()
            drawShiftButton(c, SHIFT_DOWN_L, SHIFT_DOWN_R, "-", gear > 1, COL_CYAN)
            drawShiftButton(c, SHIFT_UP_L, SHIFT_UP_R, "+", gear < 8, COL_ORANGE)
        }

        if (tiltEnabled) {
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
        txt(c, "PIT MENU", UI_W * 0.5f, 58f, 22f, COL_WHITE, Paint.Align.CENTER, true)
        txt(c, "SIMULATION PAUSED", MENU_R - 22f, 58f, 9f, COL_MUTED, Paint.Align.RIGHT)
        strokePaint.color = 0x22FFFFFF
        strokePaint.strokeWidth = 1f
        c.drawLine(MENU_L + 24f, 70f, MENU_R - 24f, 70f, strokePaint)

        val labelX = MENU_L + 28f
        val mode = snap[S_SESSION_MODE].toInt()
        val comp = snap[S_COMPOUND].toInt().coerceIn(0, 2)

        // Row 1: session mode.
        txt(c, "SESSION", labelX, 107f, 10.5f, COL_MUTED)
        drawMenuButton(c, M_TWO_1_L, M_ROW1_T, M_TWO_1_R, M_ROW1_B, "TIME TRIAL", mode == 0, COL_CYAN)
        drawMenuButton(c, M_TWO_2_L, M_ROW1_T, M_TWO_2_R, M_ROW1_B, "QUICK RACE", mode == 1, COL_CYAN)

        // Row 2: tyre compound.
        txt(c, "TYRES", labelX, 165f, 10.5f, COL_MUTED)
        drawMenuButton(c, M_THREE_1_L, M_ROW2_T, M_THREE_1_R, M_ROW2_B, "SOFT", comp == 0, COL_RED)
        drawMenuButton(c, M_THREE_2_L, M_ROW2_T, M_THREE_2_R, M_ROW2_B, "MEDIUM", comp == 1, COL_YELLOW)
        drawMenuButton(c, M_THREE_3_L, M_ROW2_T, M_THREE_3_R, M_ROW2_B, "HARD", comp == 2, COL_WHITE)

        // Row 3: gearbox.
        txt(c, "GEARBOX", labelX, 223f, 10.5f, COL_MUTED)
        drawMenuButton(c, M_TWO_1_L, M_ROW3_T, M_TWO_1_R, M_ROW3_B, "AUTO", !manualGearbox, COL_CYAN)
        drawMenuButton(c, M_TWO_2_L, M_ROW3_T, M_TWO_2_R, M_ROW3_B, "MANUAL", manualGearbox, COL_ORANGE)

        // Row 4: steering input.
        txt(c, "STEERING", labelX, 281f, 10.5f, COL_MUTED)
        drawMenuButton(c, M_TWO_1_L, M_ROW4_T, M_TWO_1_R, M_ROW4_B, "TOUCH", !tiltEnabled, COL_CYAN)
        drawMenuButton(c, M_TWO_2_L, M_ROW4_T, M_TWO_2_R, M_ROW4_B, "TILT", tiltEnabled, COL_GREEN)

        // Bottom action row.
        drawMenuButton(c, M_RESET_L, M_BOT_T, M_RESET_R, M_BOT_B, "RESET CAR", false, COL_MUTED)
        drawMenuButton(c, M_RESTART_L, M_BOT_T, M_RESTART_R, M_BOT_B, "RESTART", false, COL_ORANGE)
        drawMenuButton(c, M_RESUME_L, M_BOT_T, M_RESUME_R, M_BOT_B, "RESUME", true, COL_GREEN, true)
        txt(c, "BACK CLOSES MENU", UI_W * 0.5f, 381f, 8.5f, COL_MUTED, Paint.Align.CENTER)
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
        val pos = snap[S_POSITION].roundToInt()
        val totalCars = snap[S_TOTAL_CARS].roundToInt().coerceAtLeast(1)
        val posCol = when (pos) {
            1 -> COL_YELLOW
            2 -> 0xFFC0C8D0.toInt()
            3 -> 0xFFCD7F32.toInt()
            else -> COL_WHITE
        }
        txt(c, "P$pos / $totalCars", cx, 153f, 27f, posCol, Paint.Align.CENTER, true)
        txt(c, "TOTAL TIME  " + fmtClock(snap[S_RACE_TIME], false), cx, 179f, 11.5f, COL_TEXT, Paint.Align.CENTER)
        txt(c, "BEST LAP  " + fmtClock(snap[S_BEST_LAP], true), cx, 202f, 11f, COL_PURPLE, Paint.Align.CENTER)
        txt(c, "LAST LAP  " + fmtClock(snap[S_LAST_LAP], true), cx, 221f, 11f, COL_MUTED, Paint.Align.CENTER)
        drawMenuButton(c, FIN_RESTART_L, FIN_BTN_T, FIN_RESTART_R, FIN_BTN_B, "RACE AGAIN", true, COL_GREEN, true)
        drawMenuButton(c, FIN_MENU_L, FIN_BTN_T, FIN_MENU_R, FIN_BTN_B, "PIT MENU", false, COL_CYAN)
    }
}
