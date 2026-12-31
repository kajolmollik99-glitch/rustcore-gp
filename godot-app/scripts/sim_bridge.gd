class_name SimBridge
extends Node

# The one and only Godot Android plugin singleton name.
const PLUGIN_NAME: String = "RustCorePlugin"

var plugin: Object = null
var plugin_bound: bool = false
var use_mock: bool = true
var last_error: String = ""

var _mock_snapshot: PackedFloat32Array = PackedFloat32Array()
var _mock_track: PackedFloat32Array = PackedFloat32Array()
var _mock_inputs: Vector3 = Vector3.ZERO # steer, throttle, brake
var _mock_ers_mode: int = 0
var _mock_drs: bool = false
var _mock_pit_limiter: bool = false
var _mock_compound: int = 1
var _mock_gear: int = 1
var _mock_phase: int = SnapshotLayout.PHASE_GRID
var _mock_lights_t: float = 0.0
var _mock_race_time: float = 0.0
var _mock_s: float = 0.0
var _mock_lat: float = 0.0
var _mock_speed: float = 0.0
var _mock_heading: float = 0.0
var _mock_rpm: float = 4000.0
var _mock_rival_s: Array[float] = []
var _mock_rival_lat: Array[float] = []
var _mock_rival_speed: Array[float] = []

const MOCK_N: int = 512
const MOCK_TOTAL_LEN: float = 1200.0
const MOCK_HALF_WIDTH: float = 7.0
const MOCK_KERB_WIDTH: float = 1.2
const MOCK_RUNOFF_WIDTH: float = 10.0

func _ready() -> void:
	_bind_plugin()
	if not plugin_bound:
		_init_mock()

func _bind_plugin() -> void:
	plugin_bound = false
	plugin = null
	use_mock = true
	if OS.get_name() == "Android":
		if Engine.has_singleton(PLUGIN_NAME):
			plugin = Engine.get_singleton(PLUGIN_NAME)
			if plugin != null:
				plugin_bound = true
				use_mock = false
				print("SimBridge: bound to Android singleton '%s'" % PLUGIN_NAME)
				refresh_error()
			else:
				last_error = "Singleton '%s' returned null" % PLUGIN_NAME
		else:
			last_error = "Singleton '%s' not registered" % PLUGIN_NAME
			print("SimBridge: %s" % last_error)
	else:
		print("SimBridge: desktop mode (mock simulation)")

func _has_plugin_method(method_name: String) -> bool:
	return plugin_bound and plugin != null and plugin.has_method(method_name)

func refresh_error() -> String:
	last_error = ""
	if _has_plugin_method("getLastError"):
		var err = str(plugin.getLastError())
		if err != "":
			last_error = err
	return last_error

func get_last_error() -> String:
	return refresh_error()

func get_plugin_name() -> String:
	return PLUGIN_NAME

func is_plugin_available() -> bool:
	return plugin_bound

func start_session(mode: int) -> void:
	if _has_plugin_method("startSession"):
		plugin.startSession(mode)
		refresh_error()
	elif use_mock:
		_mock_phase = SnapshotLayout.PHASE_GRID
		_mock_lights_t = 0.0
		_mock_race_time = 0.0

func start_weekend(session: int, circuit: int, distance_mode: int) -> void:
	if _has_plugin_method("startWeekend"):
		plugin.startWeekend(session, circuit, distance_mode)
		refresh_error()
	elif use_mock:
		_init_mock()
		_mock_phase = SnapshotLayout.PHASE_GRID
		_mock_lights_t = 0.0
		_mock_race_time = 0.0
		_mock_speed = 0.0
		_mock_rpm = 4000.0
		_mock_gear = 1
		_mock_drs = false
		_mock_pit_limiter = false
		_mock_inputs = Vector3.ZERO
		_setup_mock_grid()
		_update_mock_snapshot(0.0)

func set_inputs(steer: float, throttle: float, brake: float, clutch: float = 0.0) -> void:
	_mock_inputs = Vector3(steer, throttle, brake)
	if _has_plugin_method("setInputs"):
		plugin.setInputs(steer, throttle, brake, clutch)

func cycle_ers_mode() -> void:
	if _has_plugin_method("cycleErsMode"):
		plugin.cycleErsMode()
		refresh_error()
	elif use_mock:
		_mock_ers_mode = (_mock_ers_mode + 1) % 3

func toggle_drs() -> void:
	if _has_plugin_method("toggleDrs"):
		plugin.toggleDrs()
		refresh_error()
	elif use_mock:
		_mock_drs = not _mock_drs

func shift_gear(delta: int) -> void:
	if _has_plugin_method("shiftGear"):
		plugin.shiftGear(delta)
		refresh_error()
	elif use_mock:
		_mock_gear = clampi(_mock_gear + delta, 1, 8)

func select_compound(index: int) -> void:
	if _has_plugin_method("selectCompound"):
		plugin.selectCompound(index)
		refresh_error()
	elif use_mock:
		_mock_compound = clampi(index, 0, 4)

func toggle_pit_limiter() -> void:
	if _has_plugin_method("togglePitLimiter"):
		plugin.togglePitLimiter()
		refresh_error()
	elif use_mock:
		_mock_pit_limiter = not _mock_pit_limiter

func reset_car() -> void:
	if _has_plugin_method("resetCar"):
		plugin.resetCar()
		refresh_error()
	elif use_mock:
		_setup_mock_grid()
		_update_mock_snapshot(0.0)

func get_snapshot() -> PackedFloat32Array:
	if _has_plugin_method("getSnapshot"):
		var res = plugin.getSnapshot()
		var arr = _to_float_array(res)
		if arr.size() >= SnapshotLayout.SNAPSHOT_LEN:
			return arr
		refresh_error()
		return _empty_snapshot()
	if use_mock:
		return _mock_snapshot.duplicate()
	return _empty_snapshot()

func step_and_get_snapshot(dt: float) -> PackedFloat32Array:
	if _has_plugin_method("stepAndGetSnapshot"):
		var res = plugin.stepAndGetSnapshot(dt)
		var arr = _to_float_array(res)
		if arr.size() >= SnapshotLayout.SNAPSHOT_LEN:
			return arr
		refresh_error()
		return _empty_snapshot()
	if use_mock:
		_mock_s_step(dt)
		return _mock_snapshot.duplicate()
	return _empty_snapshot()

func get_track_geometry() -> PackedFloat32Array:
	if _has_plugin_method("getTrackGeometry"):
		var res = plugin.getTrackGeometry()
		var arr = _to_float_array(res)
		if arr.size() >= 32 + 6 * 3:
			return arr
		refresh_error()
		return _mock_track.duplicate()
	return _mock_track.duplicate()

func _to_float_array(value) -> PackedFloat32Array:
	if value is PackedFloat32Array:
		return value
	return PackedFloat32Array(value)

func _empty_snapshot() -> PackedFloat32Array:
	var arr = PackedFloat32Array()
	arr.resize(SnapshotLayout.SNAPSHOT_LEN)
	arr.fill(0.0)
	return arr

# ---------------------------------------------------------------------------
# Desktop mock (matches the Rust snapshot layout and track geometry layout)
# ---------------------------------------------------------------------------
func _init_mock() -> void:
	if _mock_snapshot.size() != SnapshotLayout.SNAPSHOT_LEN:
		_mock_snapshot = _empty_snapshot()
	if _mock_track.size() != 32 + MOCK_N * 6:
		_mock_track = _build_mock_track()
	_mock_rival_s.resize(SnapshotLayout.NUM_CARS)
	_mock_rival_lat.resize(SnapshotLayout.NUM_CARS)
	_mock_rival_speed.resize(SnapshotLayout.NUM_CARS)
	_setup_mock_grid()
	_update_mock_snapshot(0.0)

func _build_mock_track() -> PackedFloat32Array:
	var geom = PackedFloat32Array()
	geom.resize(32 + MOCK_N * 6)
	geom.fill(0.0)
	var n = MOCK_N
	geom[0] = float(n)
	geom[1] = MOCK_TOTAL_LEN
	geom[2] = MOCK_HALF_WIDTH
	geom[3] = MOCK_KERB_WIDTH
	geom[4] = MOCK_RUNOFF_WIDTH
	geom[5] = MOCK_TOTAL_LEN * 0.333
	geom[6] = MOCK_TOTAL_LEN * 0.666
	geom[7] = MOCK_TOTAL_LEN - 95.0
	geom[8] = 82.0
	geom[15] = 0.0
	geom[21] = 5.0
	geom[22] = 80.0
	var xy_base = 32
	var elev_base = xy_base + n * 2
	var bank_base = elev_base + n
	var racing_base = bank_base + n
	var kerb_base = racing_base + n
	for i in range(n):
		var t = float(i) / float(n) * TAU
		# Start/finish at origin, tangent along +X (rust heading 0).
		var px = sin(t) * 220.0
		var py = cos(t) * 150.0 - 150.0
		geom[xy_base + i * 2] = px
		geom[xy_base + i * 2 + 1] = py
		geom[elev_base + i] = 0.0
		geom[bank_base + i] = 0.0
		geom[racing_base + i] = 0.0
		geom[kerb_base + i] = 1.0 if absf(sin(t)) > 0.45 else 0.0
	return geom

func _mock_point(s: float, lat: float) -> Vector2:
	var ss = fposmod(s, MOCK_TOTAL_LEN)
	var t = ss / MOCK_TOTAL_LEN * TAU
	var px = sin(t) * 220.0
	var py = cos(t) * 150.0 - 150.0
	var tx = cos(t) * 220.0
	var ty = -sin(t) * 150.0
	var tl = sqrt(tx * tx + ty * ty)
	var nx = -ty / tl
	var ny = tx / tl
	return Vector2(px + nx * lat, py + ny * lat)

func _setup_mock_grid() -> void:
	var order = [1, 2, 3, 4, 5, 6, 7, 8, 9, 0, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19]
	for slot in range(SnapshotLayout.NUM_CARS):
		var car = order[slot]
		var s = fposmod(MOCK_TOTAL_LEN - (18.0 + float(slot) * 6.2), MOCK_TOTAL_LEN)
		var lat = -2.0 if slot % 2 == 0 else 2.0
		_mock_rival_s[car] = s
		_mock_rival_lat[car] = lat
		_mock_rival_speed[car] = 0.0
		if car == 0:
			_mock_s = s
			_mock_lat = lat
			_mock_speed = 0.0

func _mock_heading_at(s: float) -> float:
	var ss = fposmod(s, MOCK_TOTAL_LEN)
	var t = ss / MOCK_TOTAL_LEN * TAU
	var tx = cos(t) * 220.0
	var ty = -sin(t) * 150.0
	return atan2(ty, tx)

func _mock_s_step(dt: float) -> void:
	if dt <= 0.0:
		_update_mock_snapshot(dt)
		return
	if _mock_phase == SnapshotLayout.PHASE_GRID:
		_mock_lights_t += clampf(dt, 0.0, 0.1)
		if _mock_lights_t >= 5.2:
			_mock_phase = SnapshotLayout.PHASE_RACING
			_mock_lights_t = 0.0
	elif _mock_phase == SnapshotLayout.PHASE_RACING:
		_mock_race_time += dt
		var steer = _mock_inputs.x
		var throttle = _mock_inputs.y
		var brake = _mock_inputs.z
		var accel = throttle * 32.0 - brake * 55.0 - 0.8
		_mock_speed = clampf(_mock_speed + accel * dt, 0.0, 335.0)
		var speed_mps = _mock_speed / 3.6
		_mock_s += speed_mps * dt
		_mock_lat = clampf(_mock_lat + steer * 8.0 * dt, -6.0, 6.0)
		_mock_heading = _mock_heading_at(_mock_s) + steer * 0.06
		_mock_rpm = clampf(4200.0 + _mock_speed * 32.0, 4000.0, 14500.0)
		_mock_gear = clampi(1 + int(_mock_speed / 55.0), 1, 8)
		for car in range(1, SnapshotLayout.NUM_CARS):
			var cs = _mock_rival_s[car]
			var spd = 30.0 + float((car * 7) % 20)
			cs += spd * 0.65 * dt
			_mock_rival_s[car] = cs
			_mock_rival_speed[car] = spd * 3.6
	_update_mock_snapshot(dt)

func _update_mock_snapshot(_dt: float) -> void:
	_mock_snapshot = _empty_snapshot()
	var p2 = _mock_point(_mock_s, _mock_lat)
	_mock_snapshot[SnapshotLayout.SNAP_PLAYER_X] = p2.x
	_mock_snapshot[SnapshotLayout.SNAP_PLAYER_Y] = p2.y
	_mock_snapshot[SnapshotLayout.SNAP_HEADING] = _mock_heading
	_mock_snapshot[SnapshotLayout.SNAP_SPEED_KMH] = _mock_speed
	_mock_snapshot[SnapshotLayout.SNAP_GEAR] = float(_mock_gear)
	_mock_snapshot[SnapshotLayout.SNAP_RPM] = _mock_rpm
	_mock_snapshot[SnapshotLayout.SNAP_ERS_PCT] = 82.0
	_mock_snapshot[SnapshotLayout.SNAP_ERS_MODE] = float(_mock_ers_mode)
	_mock_snapshot[SnapshotLayout.SNAP_DRS_STATE] = 1.0 if _mock_drs else 0.0
	_mock_snapshot[SnapshotLayout.SNAP_COMPOUND] = float(_mock_compound)
	_mock_snapshot[SnapshotLayout.SNAP_LAP] = 1.0
	_mock_snapshot[SnapshotLayout.SNAP_TOTAL_LAPS] = 5.0
	_mock_snapshot[SnapshotLayout.SNAP_POSITION] = 10.0
	_mock_snapshot[SnapshotLayout.SNAP_TOTAL_CARS] = 20.0
	_mock_snapshot[SnapshotLayout.SNAP_START_LIGHTS] = float(clampi(int(_mock_lights_t / 0.65), 0, 5))
	_mock_snapshot[SnapshotLayout.SNAP_RACE_PHASE] = float(_mock_phase)
	_mock_snapshot[SnapshotLayout.SNAP_THROTTLE] = _mock_inputs.y
	_mock_snapshot[SnapshotLayout.SNAP_BRAKE] = _mock_inputs.z
	_mock_snapshot[SnapshotLayout.SNAP_STEER] = _mock_inputs.x
	_mock_snapshot[SnapshotLayout.SNAP_ERS_DEPLOYED_PCT] = 12.0
	_mock_snapshot[SnapshotLayout.SNAP_SESSION_MODE] = float(SnapshotLayout.MODE_GRAND_PRIX)
	_mock_snapshot[SnapshotLayout.SNAP_RACE_TIME] = _mock_race_time
	_mock_snapshot[SnapshotLayout.SNAP_LAT_OFFSET] = _mock_lat
	_mock_snapshot[SnapshotLayout.SNAP_PIT_LIMITER] = 1.0 if _mock_pit_limiter else 0.0
	_mock_snapshot[SnapshotLayout.SNAP_ELEVATION] = 0.0

	# Car 0 (player)
	_fill_mock_car(0, true, p2.x, p2.y, _mock_heading, _mock_speed, 1.0, 10.0, 0.0)
	for car in range(1, SnapshotLayout.NUM_CARS):
		var rs = _mock_rival_s[car]
		var rl = _mock_rival_lat[car]
		var rp = _mock_point(rs, rl)
		var rh = _mock_heading_at(rs)
		var team = ((car - 1) / 2) % SnapshotLayout.NUM_TEAMS
		_fill_mock_car(car, true, rp.x, rp.y, rh, _mock_rival_speed[car], float(car + 1), team, 0.0)

func _fill_mock_car(car: int, active: bool, x: float, y: float, heading: float, speed: float, pos: float, team: float, elev: float) -> void:
	var b = SnapshotLayout.SNAPSHOT_HEADER + car * SnapshotLayout.CAR_STRIDE
	_mock_snapshot[b + SnapshotLayout.CAR_ACTIVE] = 1.0 if active else 0.0
	_mock_snapshot[b + SnapshotLayout.CAR_X] = x
	_mock_snapshot[b + SnapshotLayout.CAR_Y] = y
	_mock_snapshot[b + SnapshotLayout.CAR_HEADING] = heading
	_mock_snapshot[b + SnapshotLayout.CAR_SPEED_KMH] = speed
	_mock_snapshot[b + SnapshotLayout.CAR_LAP] = 1.0
	_mock_snapshot[b + SnapshotLayout.CAR_POSITION] = pos
	_mock_snapshot[b + SnapshotLayout.CAR_TEAM] = team
	_mock_snapshot[b + SnapshotLayout.CAR_COMPOUND] = float(_mock_compound)
	_mock_snapshot[b + SnapshotLayout.CAR_ELEVATION] = elev
	_mock_snapshot[b + SnapshotLayout.CAR_IS_PLAYER] = 1.0 if car == 0 else 0.0
