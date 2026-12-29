class_name SimBridge
extends Node

var plugin: Object = null
var is_android: bool = false

# Mock state for desktop fallback
var mock_snapshot: PackedFloat32Array = PackedFloat32Array()
var mock_track: PackedFloat32Array = PackedFloat32Array()
var mock_s: float = 0.0
var mock_speed: float = 0.0
var mock_rpm: float = 4000.0
var mock_gear: int = 1
var mock_throttle: float = 0.0
var mock_brake: float = 0.0
var mock_steer: float = 0.0

func _init() -> void:
    is_android = (OS.get_name() == "Android")
    if is_android and Engine.has_singleton("RustCorePlugin"):
        plugin = Engine.get_singleton("RustCorePlugin")
        print("SimBridge: Successfully bound to RustCorePlugin Android singleton.")
    else:
        print("SimBridge: Running in Desktop Mock mode.")
        _init_mock()

func start_session(mode: int) -> void:
    if plugin and plugin.has_method("startSession"):
        plugin.startSession(mode)

func start_weekend(session: int, circuit: int, distance_mode: int) -> void:
    if plugin and plugin.has_method("startWeekend"):
        plugin.startWeekend(session, circuit, distance_mode)
    elif not is_android:
        _init_mock()

func set_inputs(steer: float, throttle: float, brake: float, clutch: float) -> void:
    mock_steer = steer
    mock_throttle = throttle
    mock_brake = brake
    if plugin and plugin.has_method("setInputs"):
        plugin.setInputs(steer, throttle, brake, clutch)

func cycle_ers_mode() -> void:
    if plugin and plugin.has_method("cycleErsMode"):
        plugin.cycleErsMode()

func toggle_drs() -> void:
    if plugin and plugin.has_method("toggleDrs"):
        plugin.toggleDrs()

func shift_gear(delta: int) -> void:
    if plugin and plugin.has_method("shiftGear"):
        plugin.shiftGear(delta)
    elif not is_android:
        mock_gear = clampi(mock_gear + delta, 1, 8)

func select_compound(index: int) -> void:
    if plugin and plugin.has_method("selectCompound"):
        plugin.selectCompound(index)

func toggle_pit_limiter() -> void:
    if plugin and plugin.has_method("togglePitLimiter"):
        plugin.togglePitLimiter()

func reset_car() -> void:
    if plugin and plugin.has_method("resetCar"):
        plugin.resetCar()
    elif not is_android:
        mock_s = 0.0
        mock_speed = 0.0

func step_and_get_snapshot(dt: float) -> PackedFloat32Array:
    if plugin and plugin.has_method("stepAndGetSnapshot"):
        var res = plugin.stepAndGetSnapshot(dt)
        if res is PackedFloat32Array:
            return res
        return PackedFloat32Array(res)
    else:
        # Desktop mock update
        var accel = mock_throttle * 30.0 - mock_brake * 50.0 - 2.0
        mock_speed = clampf(mock_speed + accel * dt, 0.0, 340.0)
        mock_s += mock_speed * dt * 0.05
        mock_rpm = clampf(4000.0 + mock_speed * 25.0, 4000.0, 15000.0)
        
        mock_snapshot.fill(0.0)
        mock_snapshot[SnapshotLayout.SNAP_PLAYER_X] = sin(mock_s * 0.01) * 100.0
        mock_snapshot[SnapshotLayout.SNAP_PLAYER_Y] = cos(mock_s * 0.01) * 100.0
        mock_snapshot[SnapshotLayout.SNAP_HEADING] = mock_s * 0.01
        mock_snapshot[SnapshotLayout.SNAP_SPEED_KMH] = mock_speed
        mock_snapshot[SnapshotLayout.SNAP_GEAR] = float(mock_gear)
        mock_snapshot[SnapshotLayout.SNAP_RPM] = mock_rpm
        mock_snapshot[SnapshotLayout.SNAP_ERS_PCT] = 85.0
        mock_snapshot[SnapshotLayout.SNAP_LAP] = 1.0
        mock_snapshot[SnapshotLayout.SNAP_TOTAL_LAPS] = 5.0
        mock_snapshot[SnapshotLayout.SNAP_POSITION] = 1.0
        mock_snapshot[SnapshotLayout.SNAP_TOTAL_CARS] = 20.0
        mock_snapshot[SnapshotLayout.SNAP_START_LIGHTS] = 5.0
        mock_snapshot[SnapshotLayout.SNAP_RACE_PHASE] = 2.0 # racing
        mock_snapshot[SnapshotLayout.SNAP_THROTTLE] = mock_throttle
        mock_snapshot[SnapshotLayout.SNAP_BRAKE] = mock_brake
        mock_snapshot[SnapshotLayout.SNAP_STEER] = mock_steer
        
        # Populate mock rivals
        for i in range(1, SnapshotLayout.NUM_CARS):
            var base = SnapshotLayout.SNAPSHOT_HEADER + i * SnapshotLayout.CAR_STRIDE
            if base + SnapshotLayout.CAR_FINISH_TIME < mock_snapshot.size():
                mock_snapshot[base + SnapshotLayout.CAR_ACTIVE] = 1.0
                mock_snapshot[base + SnapshotLayout.CAR_X] = sin(mock_s * 0.01 + i * 0.5) * 105.0
                mock_snapshot[base + SnapshotLayout.CAR_Y] = cos(mock_s * 0.01 + i * 0.5) * 105.0
                mock_snapshot[base + SnapshotLayout.CAR_SPEED_KMH] = 250.0 + (i % 5) * 10.0
                mock_snapshot[base + SnapshotLayout.CAR_POSITION] = float(i + 1)
        return mock_snapshot

func get_track_geometry() -> PackedFloat32Array:
    if plugin and plugin.has_method("getTrackGeometry"):
        var res = plugin.getTrackGeometry()
        if res is PackedFloat32Array:
            return res
        return PackedFloat32Array(res)
    else:
        return mock_track

func _init_mock() -> void:
    mock_snapshot.resize(SnapshotLayout.SNAPSHOT_LEN)
    mock_snapshot.fill(0.0)
    # Generate mock track geometry (32 header floats + 512 * 6 floats)
    var geom_len = 32 + 512 * 6
    mock_track.resize(geom_len)
    mock_track.fill(0.0)
    for i in range(512):
        var t = float(i) / 512.0 * TAU
        var idx = 32 + i * 6
        mock_track[idx + 0] = sin(t) * 100.0 # x
        mock_track[idx + 1] = cos(t) * 100.0 # y
        mock_track[idx + 2] = 0.0            # elevation
        mock_track[idx + 3] = 0.0            # banking
        mock_track[idx + 4] = 0.0            # racing offset
        mock_track[idx + 5] = 0.0            # kerb flag
