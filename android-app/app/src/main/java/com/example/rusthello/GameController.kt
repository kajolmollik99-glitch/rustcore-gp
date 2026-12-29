package com.example.rusthello

import android.content.Context
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Snapshot layout shared with rust-core/src/game.rs (618 floats). */
object Snap {
    const val LEN = 618
    const val PLAYER_X = 0; const val PLAYER_Y = 1; const val HEADING = 2; const val SPEED_KMH = 3
    const val GEAR = 4; const val RPM = 5; const val ERS_PCT = 6; const val ERS_MODE = 7; const val DRS_STATE = 8
    const val COMPOUND = 9; const val TYRE_WEAR = 10; const val TYRE_TEMP = 11
    const val LAP = 12; const val TOTAL_LAPS = 13; const val LAP_TIME = 14
    const val SECTOR1 = 15; const val SECTOR2 = 16; const val SECTOR3 = 17
    const val DELTA = 18; const val DELTA_FLAG = 19; const val POSITION = 20; const val TOTAL_CARS = 21
    const val START_LIGHTS = 22; const val RACE_PHASE = 23; const val SURFACE = 24; const val VIBRATION = 25
    const val WHEEL_LOCK = 26; const val THROTTLE = 27; const val BRAKE = 28; const val STEER = 29
    const val GAP_AHEAD = 30; const val BEST_LAP = 31; const val LAST_LAP = 32
    const val DRS_ELIGIBLE = 33; const val ERS_DEPLOYED_PCT = 34; const val SESSION_MODE = 35
    const val RACE_TIME = 36; const val DRS_ARMED = 37; const val LAP_RUNNING = 38; const val RACE_FINISHED = 39
    const val LAT_OFFSET = 40; const val DRS_ZONE = 41; const val LAP_VALID = 42; const val ERS_DEPLOYING = 43
    const val TOTAL_DISTANCE = 44; const val PLAYER_LAPS = 45; const val AUTO_GEARBOX = 46; const val REV_LIMITER = 47
    const val ELEVATION = 48; const val BANKING = 49; const val TYRE_CORE_TEMP = 50
    const val TYRE_GRAINING = 51; const val TYRE_BLISTERING = 52; const val FLAT_SPOT = 53
    const val WEATHER_RAIN = 54; const val TRACK_WETNESS = 55; const val STANDING_WATER = 56; const val RUBBER = 57
    const val FLAG_STATE = 58; const val FLAG_TIMER = 59; const val VSC_TARGET = 60; const val SC_ACTIVE = 61
    const val SC_S = 62; const val SC_LAT = 63; const val PIT_STATE = 64; const val PIT_TIMER = 65
    const val PIT_LIMITER = 66; const val PIT_NEXT_COMPOUND = 67; const val PIT_WING_REPAIR = 68
    const val PIT_SPEED = 69; const val WING_LEFT = 70; const val WING_RIGHT = 71; const val WING_MAIN = 72
    const val FLOOR_DAMAGE = 73; const val SUSPENSION_KNOCK = 74; const val GEARBOX_WEAR = 75; const val PU_WEAR = 76
    const val RETIRED = 77; const val PENALTY_TIME = 78; const val TRACK_LIMITS = 79; const val JUMP_START = 80
    const val CALLOUT_ID = 81; const val CALLOUT_TIMER = 82; const val QUALI_SEGMENT = 83; const val QUALI_TIME = 84
    const val QUALI_ACTIVE = 85; const val BEST_S1 = 86; const val BEST_S2 = 87; const val BEST_S3 = 88
    const val SECTOR_STATUS = 89; const val DISTANCE_MODE = 90; const val CIRCUIT_ID = 91
    const val PIT_STOPS = 92; const val COMPOUND_MASK = 93; const val MANDATORY_OK = 94; const val SC_LAPS = 95
    const val TYRE_OPTIMAL = 96; const val WEATHER_PHASE = 97; const val PIT_REQUESTED = 98
    const val SESSION_TIME = 99; const val PLAYER_FINISH_TIME = 100

    const val HEADER = 128; const val CAR_STRIDE = 24; const val EXTRA_BASE = HEADER + 20 * CAR_STRIDE
    const val CAR_ACTIVE = 0; const val CAR_X = 1; const val CAR_Y = 2; const val CAR_HEADING = 3
    const val CAR_SPEED = 4; const val CAR_LAP = 5; const val CAR_POSITION = 6; const val CAR_FINISHED = 7
    const val CAR_TEAM = 8; const val CAR_ENGINE_BANK = 9; const val CAR_COMPOUND = 10; const val CAR_WEAR = 11
    const val CAR_TEMP = 12; const val CAR_GAP_LEADER = 13; const val CAR_GAP_AHEAD = 14
    const val CAR_LAST_LAP = 15; const val CAR_BEST_LAP = 16; const val CAR_PIT_STATE = 17
    const val CAR_DAMAGE = 18; const val CAR_DRS_STATE = 19; const val CAR_RETIRED = 20
    const val CAR_ELEV = 21; const val CAR_IS_PLAYER = 22; const val CAR_FINISH_TIME = 23
    const val EXTRA_SC_X = EXTRA_BASE + 0; const val EXTRA_SC_Y = EXTRA_BASE + 1
    const val EXTRA_SC_HEADING = EXTRA_BASE + 2; const val EXTRA_SC_SPEED = EXTRA_BASE + 3
    const val EXTRA_SC_ACTIVE = EXTRA_BASE + 4; const val EXTRA_GHOST_X = EXTRA_BASE + 5
    const val EXTRA_GHOST_Y = EXTRA_BASE + 6; const val EXTRA_GHOST_HEADING = EXTRA_BASE + 7
    const val EXTRA_GHOST_ACTIVE = EXTRA_BASE + 8; const val EXTRA_GHOST_VALID = EXTRA_BASE + 9

    const val SESSION_TIME_TRIAL = 0; const val SESSION_PRACTICE = 1; const val SESSION_QUALIFYING = 2; const val SESSION_GRAND_PRIX = 3
    const val PHASE_TIME_TRIAL = 0; const val PHASE_GRID = 1; const val PHASE_RACING = 2; const val PHASE_FINISHED = 3
    const val FLAG_GREEN = 0; const val FLAG_YELLOW = 1; const val FLAG_VSC = 2; const val FLAG_SAFETY_CAR = 3
    const val WEATHER_DRY = 0; const val WEATHER_DRIZZLE = 1; const val WEATHER_HEAVY_RAIN = 2; const val WEATHER_DRYING = 3
    const val PIT_OUT = 0; const val PIT_IN_LANE = 1; const val PIT_IN_BOX = 2
    const val DISTANCE_5 = 0; const val DISTANCE_25 = 1; const val DISTANCE_50 = 2; const val DISTANCE_100 = 3
    const val CALLOUT_NONE = 0; const val CALLOUT_LIGHTS_OUT = 1; const val CALLOUT_JUMP_START = 2
    const val CALLOUT_YELLOW = 3; const val CALLOUT_VSC = 4; const val CALLOUT_SAFETY_CAR = 5; const val CALLOUT_GREEN = 6
    const val CALLOUT_FASTEST_LAP = 7; const val CALLOUT_PERSONAL_BEST = 8; const val CALLOUT_PIT_WINDOW = 9
    const val CALLOUT_PIT_COMPLETE = 10; const val CALLOUT_LAST_LAP = 11; const val CALLOUT_CHEQUERED = 12
    const val CALLOUT_TRACK_LIMITS = 13; const val CALLOUT_PENALTY = 14; const val CALLOUT_DAMAGE = 15
    const val CALLOUT_WEATHER = 16; const val CALLOUT_DRS = 17; const val CALLOUT_TYRE_WEAR = 18
    const val CALLOUT_QUALI_END = 19; const val CALLOUT_PIT_LIMITER = 20

    const val COMPOUND_COUNT = 5

    fun car(i: Int, field: Int): Int = HEADER + i * CAR_STRIDE + field
    fun num(s: FloatArray, i: Int): Float = if (i in s.indices) s[i] else 0f
}

enum class UiScreen { MAIN, WEEKEND, CIRCUIT_SELECT, GARAGE, RACE }

object Actions {
    const val CAREER = 1; const val WEEKEND = 2; const val TIME_TRIAL = 3; const val GARAGE = 4; const val CIRCUIT_SELECT = 5
    const val BACK = 6; const val START_CAREER = 7; const val START_PRACTICE = 8; const val START_QUALIFY = 9; const val START_RACE = 10
    const val DIST_5 = 11; const val DIST_25 = 12; const val DIST_50 = 13; const val DIST_100 = 14
    const val PICK_CIRCUIT = 15; const val CONTINUE_CAREER = 16; const val RESTART = 17; const val TO_MENU = 18
    const val NEW_CAREER = 19; const val SETUP_DEC = 20; const val SETUP_INC = 21; const val RESET_SETUP = 22
    const val ERS = 30; const val DRS = 31; const val PIT_REQUEST = 32; const val PIT_LIMITER = 33; const val WING_REPAIR = 34
    const val NEXT_TYRE = 35; const val MFD = 36; const val RESET_CAR = 37; const val SHIFT_UP = 38; const val SHIFT_DOWN = 39
    const val AUTO_GEAR = 40; const val FINISH_NOW = 41; const val SKIP_QUALI = 42; const val WEATHER_CYCLE = 43; const val TOGGLE_DRS_ARM = 44
    const val TOGGLE_PAUSE = 45; const val RESUME = 46
}

class GameController(val activity: MainActivity) {
    companion object {
        const val FIXED_DT = 1f / 60f
        val DEFAULT_SETUP = floatArrayOf(6f, 6f, 55f, 45f, -2.6f, -2.0f, 0.1f, 0.2f, 6f, 6f, 5f, 2.5f, 92f, 56f, 23.5f, 22.5f)
        val SETUP_MIN = floatArrayOf(1f, 1f, 0f, 0f, -3.5f, -2.5f, -0.4f, 0f, 1f, 1f, 1f, 1f, 80f, 50f, 20f, 20f)
        val SETUP_MAX = floatArrayOf(11f, 11f, 100f, 100f, -0.5f, -0.5f, 0.4f, 0.5f, 11f, 11f, 11f, 5f, 100f, 62f, 30f, 30f)
        val SETUP_STEP = floatArrayOf(0.5f, 0.5f, 5f, 5f, 0.1f, 0.1f, 0.05f, 0.05f, 0.5f, 0.5f, 0.5f, 0.25f, 1f, 0.5f, 0.5f, 0.5f)
        val SETUP_LABELS = arrayOf("Front Wing", "Rear Wing", "Diff On", "Diff Off", "F Camber", "R Camber", "F Toe", "R Toe", "Suspension", "F ARB", "R ARB", "Ride Height", "Brake Press", "Brake Bias", "F Tyre Press", "R Tyre Press")
        val CIRCUIT_IDS = arrayOf("parkland", "figure8", "mountain", "harbor", "desert", "sunset")
        val CIRCUIT_NAMES = arrayOf("Temple Park", "Apex Figure Eight", "Alpine Rollercoaster", "Harbor Street", "Dune Night", "Costa Sunset")
        val CIRCUIT_LOCS = arrayOf("Parkland · Day", "Valley Park · Morning", "High Forest · Overcast", "Port Marina · Afternoon", "Desert · Night", "Coastal · Sunset")
        val COMPOUND_NAMES = arrayOf("SOFT C5", "MEDIUM C4", "HARD C3", "INTERMEDIATE", "FULL WET")
        val COMPOUND_SHORT = arrayOf("S", "M", "H", "I", "W")
        val TEAM_NAMES = arrayOf("Scuderia Rosso", "Silberpfeil GP", "Toro Volt", "Papaya Aero", "Alpine Bleu", "Aston Verde", "Williams Bleu", "Haas Weiss", "Sauber", "Apex Racing")
        val DRIVER_SHORTS = arrayOf("YOU", "MAR", "VOG", "HAR", "VOS", "SAT", "REE", "PAR", "LAU", "MOR", "SIL", "BRO", "HAL", "PET", "KLE", "ROS", "CON", "WEB", "COL", "MEN")
        val TEAM_COLORS = intArrayOf(0xFFE0201C.toInt(), 0xFFC9D3DE.toInt(), 0xFF1C327A.toInt(), 0xFFF27616.toInt(), 0xFF1A5CC8.toInt(), 0xFF106C4C.toInt(), 0xFF1E50DC.toInt(), 0xFFE6E8EE.toInt(), 0xFFB81016.toInt(), 0xFF069AA0.toInt())
    }

    private val prefs = activity.getSharedPreferences("rustcore_gp", Context.MODE_PRIVATE)
    val audio = AudioEngine()

    @Volatile var screen = UiScreen.MAIN
    @Volatile var playing = false
    @Volatile var paused = false
    @Volatile var currentSession = Snap.SESSION_TIME_TRIAL
    @Volatile var careerStage = -1
    @Volatile var circuitId = 0
    @Volatile var distanceMode = Snap.DISTANCE_5
    @Volatile var mfdOpen = false

    @Volatile var prevSnap = FloatArray(Snap.LEN)
    @Volatile var currSnap = FloatArray(Snap.LEN)
    @Volatile var alpha = 0f
    @Volatile var track: TrackData = TrackData.EMPTY
    @Volatile var steerInput = 0f
    @Volatile var throttleInput = 0f
    @Volatile var brakeInput = 0f
    @Volatile var analogSteer = 0f
    @Volatile var throttleHeld = false
    @Volatile var brakeHeld = false
    @Volatile var autoGearbox = true
    var lastDt = 0f

    val setup = FloatArray(16)
    private var accumulator = 0f
    private var showroomFrame = 0

    init {
        circuitId = prefs.getInt("circuit", 0).coerceIn(0, 5)
        distanceMode = prefs.getInt("distance", 0).coerceIn(0, 3)
        loadSetup()
        activity.nativeSetSetup(setup)
        openShowroom()
    }

    private fun loadSetup() {
        val raw = prefs.getString("setup", null)
        if (raw != null) {
            val parts = raw.split(",")
            if (parts.size == 16) {
                for (i in 0 until 16) {
                    val v = parts[i].toFloatOrNull()
                    setup[i] = if (v != null && v.isFinite()) v.coerceIn(SETUP_MIN[i], SETUP_MAX[i]) else DEFAULT_SETUP[i]
                }
                return
            }
        }
        DEFAULT_SETUP.copyInto(setup)
    }

    private fun saveSetup() {
        prefs.edit().putString("setup", setup.joinToString(",")).apply()
    }

    private fun applySetupLive() {
        activity.nativeSetSetup(setup)
    }

    fun openShowroom() {
        playing = false
        paused = false
        currentSession = if (screen == UiScreen.GARAGE) Snap.SESSION_GRAND_PRIX else Snap.SESSION_TIME_TRIAL
        activity.nativeStartWeekend(currentSession, circuitId, distanceMode)
        activity.nativeSetSetup(setup)
        track = TrackData(activity.nativeTrackGeometry())
        prevSnap.fill(0f); currSnap.fill(0f)
        activity.nativeSnapshot().copyInto(currSnap, 0, 0, Snap.LEN)
        prevSnap = currSnap.copyOf()
        accumulator = 0f
    }

    fun startSession(session: Int, isCareer: Boolean = false, stage: Int = -1) {
        currentSession = session
        careerStage = if (isCareer) stage else -1
        activity.nativeStartWeekend(session, circuitId, distanceMode)
        activity.nativeSetSetup(setup)
        track = TrackData(activity.nativeTrackGeometry())
        prevSnap.fill(0f); currSnap.fill(0f)
        val s = activity.nativeSnapshot()
        s.copyInto(currSnap, 0, 0, Snap.LEN)
        s.copyInto(prevSnap, 0, 0, Snap.LEN)
        steerInput = 0f; throttleInput = 0f; brakeInput = 0f; analogSteer = 0f
        throttleHeld = false; brakeHeld = false; autoGearbox = true; paused = false; mfdOpen = false
        accumulator = 0f
        screen = UiScreen.RACE
        playing = true
        audio.onSessionStart(currSnap)
    }

    fun goMain() {
        screen = UiScreen.MAIN
        openShowroom()
    }

    fun openScreen(s: UiScreen) {
        screen = s
        if (s != UiScreen.RACE) {
            playing = false
            if (s == UiScreen.CIRCUIT_SELECT || s == UiScreen.GARAGE || s == UiScreen.MAIN) openShowroom()
        }
    }

    fun pickCircuit(id: Int) {
        circuitId = id.coerceIn(0, 5)
        prefs.edit().putInt("circuit", circuitId).apply()
        openShowroom()
    }

    fun setDistance(d: Int) {
        distanceMode = d.coerceIn(0, 3)
        prefs.edit().putInt("distance", distanceMode).apply()
    }

    fun setupDec(i: Int) { adjustSetup(i, -1) }
    fun setupInc(i: Int) { adjustSetup(i, 1) }
    private fun adjustSetup(i: Int, dir: Int) {
        if (i !in 0 until 16) return
        setup[i] = (setup[i] + SETUP_STEP[i] * dir).coerceIn(SETUP_MIN[i], SETUP_MAX[i])
        saveSetup(); applySetupLive(); audio.playOneShot("alert_beep", 0.25f)
    }
    fun resetSetup() { DEFAULT_SETUP.copyInto(setup); saveSetup(); applySetupLive() }

    fun restartSession() {
        if (careerStage >= 0) startSession(currentSession, true, careerStage) else startSession(currentSession)
    }

    fun continueCareer() {
        if (careerStage < 0) return
        when (careerStage) {
            0 -> startSession(Snap.SESSION_QUALIFYING, true, 1)
            1 -> startSession(Snap.SESSION_GRAND_PRIX, true, 2)
            else -> { careerStage = -1; goMain() }
        }
    }

    fun handleAction(action: Int, arg: Int = 0) {
        when (action) {
            Actions.CAREER, Actions.START_CAREER -> startSession(Snap.SESSION_PRACTICE, true, 0)
            Actions.WEEKEND -> openScreen(UiScreen.WEEKEND)
            Actions.TIME_TRIAL -> startSession(Snap.SESSION_TIME_TRIAL, false, -1)
            Actions.GARAGE -> openScreen(UiScreen.GARAGE)
            Actions.CIRCUIT_SELECT -> openScreen(UiScreen.CIRCUIT_SELECT)
            Actions.BACK -> goMain()
            Actions.START_PRACTICE -> startSession(Snap.SESSION_PRACTICE)
            Actions.START_QUALIFY -> startSession(Snap.SESSION_QUALIFYING)
            Actions.START_RACE -> startSession(Snap.SESSION_GRAND_PRIX)
            Actions.DIST_5 -> setDistance(Snap.DISTANCE_5)
            Actions.DIST_25 -> setDistance(Snap.DISTANCE_25)
            Actions.DIST_50 -> setDistance(Snap.DISTANCE_50)
            Actions.DIST_100 -> setDistance(Snap.DISTANCE_100)
            Actions.PICK_CIRCUIT -> pickCircuit(arg)
            Actions.CONTINUE_CAREER -> continueCareer()
            Actions.RESTART -> restartSession()
            Actions.TO_MENU -> goMain()
            Actions.NEW_CAREER -> { careerStage = 0; startSession(Snap.SESSION_PRACTICE, true, 0) }
            Actions.SETUP_DEC -> setupDec(arg)
            Actions.SETUP_INC -> setupInc(arg)
            Actions.RESET_SETUP -> resetSetup()
            Actions.ERS -> { activity.nativeCycleErsMode(); audio.playOneShot("drs_chime", 0.35f) }
            Actions.DRS -> { activity.nativeToggleDrs(); audio.playOneShot("drs_chime", 0.45f) }
            Actions.TOGGLE_DRS_ARM -> { activity.nativeToggleDrs() }
            Actions.PIT_REQUEST -> { activity.nativeTogglePitRequest(); audio.playOneShot("alert_beep", 0.4f) }
            Actions.PIT_LIMITER -> { activity.nativeTogglePitLimiter(); audio.playOneShot("alert_beep", 0.4f) }
            Actions.WING_REPAIR -> { activity.nativeToggleWingRepair(); audio.playOneShot("alert_beep", 0.4f) }
            Actions.NEXT_TYRE -> {
                val cur = currSnap[Snap.PIT_NEXT_COMPOUND].toInt().coerceIn(0, 4)
                activity.nativeSelectNextCompound((cur + 1) % Snap.COMPOUND_COUNT)
                audio.playOneShot("alert_beep", 0.4f)
            }
            Actions.MFD -> { mfdOpen = !mfdOpen }
            Actions.RESET_CAR -> activity.nativeResetCar()
            Actions.SHIFT_UP -> { autoGearbox = false; activity.nativeSetManualGearbox(true); activity.nativeShiftUp(); audio.playOneShot("upshift", 0.6f) }
            Actions.SHIFT_DOWN -> { autoGearbox = false; activity.nativeSetManualGearbox(true); activity.nativeShiftDown(); audio.playOneShot("downshift", 0.6f) }
            Actions.AUTO_GEAR -> { autoGearbox = !autoGearbox; activity.nativeSetManualGearbox(!autoGearbox) }
            Actions.FINISH_NOW -> { activity.nativeFinishSessionNow(); audio.playOneShot("start_lights_out", 0.5f) }
            Actions.SKIP_QUALI -> activity.nativeSkipQualiSegment()
            Actions.WEATHER_CYCLE -> {
                val w = currSnap[Snap.WEATHER_RAIN]
                val next = when { w < 0.1f -> 0.35f; w < 0.5f -> 0.9f; else -> 0f }
                activity.nativeSetWeatherRain(next)
            }
            Actions.TOGGLE_PAUSE -> { paused = !paused; if (paused) audio.pauseEngine(true) else audio.pauseEngine(false) }
            Actions.RESUME -> { paused = false; audio.pauseEngine(false) }
        }
    }

    /** Called once per GL frame. Advances fixed 60 Hz physics and computes 120 Hz interpolation alpha. */
    fun onFrame(dt: Float) {
        lastDt = dt
        if (screen == UiScreen.RACE && playing && !paused) {
            val finished = currSnap[Snap.RACE_FINISHED] > 0.5f || currSnap[Snap.RETIRED] > 0.5f
            if (!finished) {
                val targetSteer = if (abs(analogSteer) > 0.02f) analogSteer else 0f
                steerInput += (targetSteer - steerInput) * min(1f, dt * 10f)
                throttleInput = if (throttleHeld) 1f else 0f
                brakeInput = if (brakeHeld) 1f else 0f
                activity.nativeSetInputs(throttleInput, brakeInput, steerInput)
                accumulator += dt
                var steps = 0
                while (accumulator >= FIXED_DT && steps < 4) {
                    currSnap.copyInto(prevSnap, 0, 0, Snap.LEN)
                    activity.nativeStep(FIXED_DT)
                    activity.nativeSnapshot().copyInto(currSnap, 0, 0, Snap.LEN)
                    accumulator -= FIXED_DT
                    steps++
                }
                if (steps == 4) accumulator = accumulator % FIXED_DT
                alpha = (accumulator / FIXED_DT).coerceIn(0f, 1f)
            } else {
                alpha = 1f
            }
            audio.updateFrame(currSnap, true)
        } else {
            audio.updateFrame(currSnap, false)
            if (screen == UiScreen.MAIN || screen == UiScreen.GARAGE || screen == UiScreen.CIRCUIT_SELECT) {
                showroomFrame++
            }
        }
    }

    fun interp(field: Int): Float {
        val p = prevSnap[field]
        val c = currSnap[field]
        return p + (c - p) * alpha
    }

    fun interpCar(i: Int, field: Int): Float {
        val idx = Snap.car(i, field)
        val p = prevSnap[idx]
        val c = currSnap[idx]
        return p + (c - p) * alpha
    }

    fun onPause() { audio.onHostPause() }
    fun onResume() { audio.onHostResume() }
    fun release() { audio.release() }

    fun resultOrder(): IntArray {
        val arr = (0 until 20).toList().sortedWith(compareBy({ -currSnap[Snap.car(it, Snap.CAR_POSITION)] }, { it })).toIntArray()
        return arr
    }

    fun playerTeam(): Int = 0
    fun currentRpm(): Float = currSnap[Snap.RPM]
}
