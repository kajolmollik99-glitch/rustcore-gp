package com.example.rusthello

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Snapshot indices shared by the renderer and HUD (keep in sync with rust-core/src/game.rs). */
object Snap {
    const val LEN = 88
    const val X = 0
    const val Y = 1
    const val HEADING = 2
    const val SPEED_KMH = 3
    const val GEAR = 4
    const val RPM = 5
    const val ERS_PCT = 6
    const val ERS_MODE = 7
    const val DRS_STATE = 8
    const val COMPOUND = 9
    const val TYRE_WEAR = 10
    const val TYRE_TEMP = 11
    const val LAP = 12
    const val TOTAL_LAPS = 13
    const val LAP_TIME = 14
    const val SECTOR1 = 15
    const val SECTOR2 = 16
    const val SECTOR3 = 17
    const val DELTA = 18
    const val DELTA_FLAG = 19
    const val POSITION = 20
    const val TOTAL_CARS = 21
    const val START_LIGHTS = 22
    const val RACE_PHASE = 23
    const val SURFACE = 24
    const val VIBRATION = 25
    const val WHEEL_LOCK = 26
    const val THROTTLE = 27
    const val BRAKE = 28
    const val STEER = 29
    const val GAP_AHEAD = 30
    const val BEST_LAP = 31
    const val LAST_LAP = 32
    const val DRS_ELIGIBLE = 33
    const val ERS_DEPLOYED_PCT = 34
    const val SESSION_MODE = 35
    const val RACE_TIME = 36
    const val DRS_ARMED = 37
    const val LAP_RUNNING = 38
    const val RACE_FINISHED = 39
    const val DRS_ZONE = 41
    const val LAP_VALID = 42
    const val ERS_DEPLOYING = 43
    const val AUTO_GEARBOX = 46
    const val REV_LIMITER = 47
    const val RIVAL_BASE = 48
    const val RIVAL_STRIDE = 8
    const val RIVAL_ACTIVE = 0
    const val RIVAL_X = 1
    const val RIVAL_Y = 2
    const val RIVAL_HEADING = 3
    const val RIVAL_SPEED = 4
    const val RIVAL_LAP = 5
    const val RIVAL_POSITION = 6
    const val RIVAL_FINISHED = 7

    const val PHASE_TIME_TRIAL = 0
    const val PHASE_GRID = 1
    const val PHASE_RACING = 2
    const val PHASE_FINISHED = 3

    fun rivalBase(i: Int): Int = RIVAL_BASE + i * RIVAL_STRIDE
}

/** Compact graphics quality toggle shown in the pit menu. */
enum class GraphicsPreset(
    val label: String,
    val renderScale: Float,
    val shadowSize: Int,
    val msaaSamples: Int,
    val maxAnisotropy: Float
) {
    ULTRA("ULTRA", 1.0f, 2048, 4, 8f),
    BALANCED("BALANCED", 0.85f, 1024, 2, 4f)
}

/**
 * Thread-safe bridge between the flat JNI snapshot contract, the two views and audio.
 *
 * The GL thread owns stepping. Fixed 1/60 s ticks advance Rust exactly like before
 * while the renderer interpolates between [prevSnap] and [currSnap] using [alpha].
 */
class GameController(private val activity: MainActivity) : SensorEventListener {
    companion object {
        const val FIXED_DT = 1f / 60f
        private const val MAX_FRAME_DT = 0.05f
        private const val MAX_SUBSTEPS = 4
    }

    @Volatile
    var prevSnap: FloatArray = FloatArray(Snap.LEN)

    @Volatile
    var currSnap: FloatArray = FloatArray(Snap.LEN)

    /** Frame accumulator fraction in [0, 1) between prevSnap and currSnap. */
    @Volatile
    var alpha: Float = 0f

    @Volatile
    var menuOpen: Boolean = false

    @Volatile
    var manualGearbox: Boolean = false

    @Volatile
    var tiltEnabled: Boolean = false

    @Volatile
    var graphicsPreset: GraphicsPreset = GraphicsPreset.ULTRA

    @Volatile
    var leftHeld: Boolean = false

    @Volatile
    var rightHeld: Boolean = false

    @Volatile
    var throttleHeld: Boolean = false

    @Volatile
    var brakeHeld: Boolean = false

    @Volatile
    var goTimer: Float = 0f

    @Volatile
    var hostResumed: Boolean = false

    /** Monotonic animation clock for HUD pulses; independent of paused simulation. */
    @Volatile
    var animationTime: Float = 0f

    @Volatile
    var resetSteerRequested: Boolean = true

    /** Bumped on teleports/session restarts so the renderer snaps its chase camera. */
    @Volatile
    var cameraResetToken: Int = 0

    var renderer: GameRenderer? = null

    private var accumulator = 0f
    private var steerOut = 0f
    private var tiltSteer = 0f
    private var prevPhase = -1

    private val audio = AudioEngine()
    private val sensorManager = activity.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var sensorRegistered = false
    private var accelX = 0f
    private var tiltZero = 0f
    private var tiltCalibrated = false

    init {
        activity.nativeStartSession(0)
        val initial = activity.nativeSnapshot()
        prevSnap = initial
        currSnap = initial
        prevPhase = initial[Snap.RACE_PHASE].toInt()
        audio.setMuted(false)
    }

    // ------------------------------------------------------------------
    // Frame advance and fixed 60 Hz simulation
    // ------------------------------------------------------------------

    /**
     * Advance the simulation from a render frame delta. Rust always runs fixed
     * 1/60 s ticks; [alpha] is left over for pose/camera interpolation.
     * Returns true when a simulation tick ran this frame.
     */
    fun advance(frameDt: Float): Boolean {
        val dt = if (frameDt.isFinite()) frameDt.coerceIn(0f, MAX_FRAME_DT) else 0f
        animationTime += dt
        if (menuOpen) return false

        accumulator += dt
        var ticks = 0
        while (accumulator >= FIXED_DT && ticks < MAX_SUBSTEPS) {
            stepFixed()
            accumulator -= FIXED_DT
            ticks++
        }
        if (ticks >= MAX_SUBSTEPS) {
            // Match rust_core's spiral-of-death protection.
            accumulator = min(accumulator, FIXED_DT * 0.5f)
        }
        alpha = (accumulator / FIXED_DT).coerceIn(0f, 1f)

        val curr = currSnap
        val heading = curr[Snap.HEADING]
        val px = curr[Snap.X]
        val pz = curr[Snap.Y]
        audio.updateState(curr, px, pz, heading)
        return ticks > 0
    }

    private fun stepFixed() {
        val phase = currSnap[Snap.RACE_PHASE].toInt()

        // Optional tilt steering along the landscape long axis.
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
            tiltSteer += (target - tiltSteer) * min(1f, FIXED_DT * 12f)
        } else {
            tiltSteer = 0f
        }

        if (resetSteerRequested) {
            resetSteerRequested = false
            steerOut = 0f
        }

        val touchSteer = when {
            leftHeld && !rightHeld -> -1f
            rightHeld && !leftHeld -> 1f
            else -> 0f
        }
        if (touchSteer != 0f) {
            val diff = touchSteer - steerOut
            val rate = 5.5f * FIXED_DT
            steerOut += diff.coerceIn(-rate, rate)
        } else if (tiltEnabled) {
            steerOut += (tiltSteer - steerOut) * min(1f, FIXED_DT * 14f)
        } else {
            val rate = 8.0f * FIXED_DT
            steerOut += (-steerOut).coerceIn(-rate, rate)
        }
        steerOut = steerOut.coerceIn(-1f, 1f)

        val throttle = if (throttleHeld && phase != Snap.PHASE_FINISHED) 1f else 0f
        val brake = if (brakeHeld && phase != Snap.PHASE_FINISHED) 1f else 0f
        activity.nativeSetInputs(throttle, brake, steerOut)
        // Exact fixed step keeps Rust's own accumulator at zero so alpha is ours alone.
        activity.nativeStep(FIXED_DT)

        prevSnap = currSnap
        val next = activity.nativeSnapshot()
        currSnap = next

        val newPhase = next[Snap.RACE_PHASE].toInt()
        if (prevPhase == Snap.PHASE_GRID && newPhase == Snap.PHASE_RACING) {
            goTimer = 1.35f
        }
        if (newPhase == Snap.PHASE_GRID && prevPhase != Snap.PHASE_GRID) {
            goTimer = 0f
        }
        prevPhase = newPhase
        if (goTimer > 0f) goTimer = max(0f, goTimer - FIXED_DT)
    }

    // ------------------------------------------------------------------
    // Input state from the HUD overlay
    // ------------------------------------------------------------------

    fun updateHolds(left: Boolean, right: Boolean, throttle: Boolean, brake: Boolean) {
        leftHeld = left
        rightHeld = right
        throttleHeld = throttle
        brakeHeld = brake
    }

    fun resetInputState() {
        leftHeld = false
        rightHeld = false
        throttleHeld = false
        brakeHeld = false
        resetSteerRequested = true
        tiltSteer = 0f
        activity.nativeSetInputs(0f, 0f, 0f)
    }

    // ------------------------------------------------------------------
    // Session / menu actions
    // ------------------------------------------------------------------

    private fun refreshSnapshots() {
        val s = activity.nativeSnapshot()
        prevSnap = s
        currSnap = s
        alpha = 0f
        accumulator = 0f
    }

    fun updateMenuOpen(open: Boolean) {
        if (menuOpen == open) return
        menuOpen = open
        audio.setMuted(open)
        resetInputState()
        // Avoid a huge catch-up delta after the menu closes.
        accumulator = 0f
    }

    fun startMode(mode: Int) {
        activity.nativeStartSession(mode)
        manualGearbox = false
        activity.nativeSetManualGearbox(false)
        resetInputState()
        tiltSteer = 0f
        goTimer = 0f
        prevPhase = -1
        refreshSnapshots()
        cameraResetToken++
        menuOpen = false
        audio.setMuted(false)
    }

    fun restartCurrentSession() {
        startMode(currSnap[Snap.SESSION_MODE].toInt())
    }

    fun resetCar() {
        activity.nativeResetCar()
        resetInputState()
        goTimer = 0f
        refreshSnapshots()
        cameraResetToken++
        menuOpen = false
        audio.setMuted(false)
    }

    fun setManual(manual: Boolean) {
        manualGearbox = manual
        activity.nativeSetManualGearbox(manual)
        val s = activity.nativeSnapshot()
        currSnap = s
    }

    fun setTilt(enabled: Boolean) {
        tiltEnabled = enabled
        tiltSteer = 0f
        resetSteerRequested = true
        if (enabled) {
            tiltCalibrated = false
            registerSensor()
        } else {
            unregisterSensor()
        }
    }

    fun updateGraphicsPreset(preset: GraphicsPreset) {
        graphicsPreset = preset
    }

    fun selectCompound(compound: Int) {
        activity.nativeSelectCompound(compound)
        val s = activity.nativeSnapshot()
        currSnap = s
    }

    fun cycleErsMode() {
        activity.nativeCycleErsMode()
        val s = activity.nativeSnapshot()
        currSnap = s
    }

    fun toggleDrs() {
        activity.nativeToggleDrs()
        val s = activity.nativeSnapshot()
        currSnap = s
    }

    fun shiftUp() {
        activity.nativeShiftUp()
        manualGearbox = true
    }

    fun shiftDown() {
        activity.nativeShiftDown()
        manualGearbox = true
    }

    // ------------------------------------------------------------------
    // Host lifecycle and tilt sensor
    // ------------------------------------------------------------------

    fun onHostResume() {
        hostResumed = true
        audio.start()
        if (tiltEnabled) {
            tiltCalibrated = false
            registerSensor()
        }
    }

    fun onHostPause() {
        hostResumed = false
        unregisterSensor()
        resetInputState()
        audio.pause()
    }

    fun release() {
        unregisterSensor()
        audio.release()
    }

    private fun registerSensor() {
        if (sensorRegistered || !hostResumed) return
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

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
