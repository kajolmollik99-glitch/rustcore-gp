extends Node

class_name Main

# Race state machine
const STATE_TITLE: int = 0
const STATE_GRID: int = 1
const STATE_RACING: int = 2
const STATE_PAUSED: int = 3
const STATE_SETTINGS: int = 4
const STATE_FINISHED: int = 5

var sim: SimBridge = null
var audio: AudioController = null
var ui: UIController = null
var camera_ctrl: CameraController = null
var track: Node3D = null
var track_builder: TrackBuilder = null
var car_builder: CarBuilder = null

var car_node: Node3D = null
var ai_cars: Array[Node3D] = []
var ai_car_data: Array[Dictionary] = []

var state: int = STATE_TITLE
var current_snapshot: PackedFloat32Array = PackedFloat32Array()
var track_geometry: PackedFloat32Array = PackedFloat32Array()

var frame_time: float = 0.0
var fps_timer: float = 0.0
var fps_frames: int = 0
var fps: float = 0.0

func _ready() -> void:
    print("Main: RustCore GP Godot 4.3 frontend starting...")

    # --- Sim bridge (single plugin wrapper) ---
    sim = SimBridge.new()
    add_child(sim)

    # --- Audio ---
    audio = AudioController.new()
    add_child(audio)

    # --- UI controller (procedural CanvasLayer) ---
    ui = UIController.new()
    add_child(ui)
    ui.set_sim(sim)
    ui.set_camera(camera_ctrl)  # set after camera created below
    ui.set_main(self)

    # --- 3D scene setup ---
    setup_environment()

    # --- Track builder ---
    track_builder = TrackBuilder.new()
    add_child(track_builder)
    track_geometry = sim.get_track_geometry()
    track = track_builder.build(track_geometry)
    add_child(track)

    # --- Player car ---
    car_builder = CarBuilder.new()
    car_node = car_builder.build(0, true)
    add_child(car_node)

    # --- AI cars (one mesh per opponent) ---
    var n_cars = SnapshotLayout.NUM_CARS
    for i in range(1, n_cars):
        var team = ((i - 1) / 2) % SnapshotLayout.NUM_TEAMS
        var ai = car_builder.build(team, false)
        ai.name = "AICar_" + str(i)
        add_child(ai)
        ai_cars.append(ai)
        ai_car_data.append({"node": ai, "active": false})

    # --- Camera ---
    camera_ctrl = CameraController.new()
    camera_ctrl.setup(car_node)
    add_child(camera_ctrl)
    camera_ctrl.current = true
    ui.set_camera(camera_ctrl)

    # --- Start title state (grid cam snap handled when entering grid) ---
    ui.show_title()

func set_audio_muted(m: bool) -> void:
    if audio:
        audio.set_muted(m)

func set_audio_volume(v: float) -> void:
    if audio:
        audio.set_volume(v)

func _input(event: InputEvent) -> void:
    # Let UI handle its own input first via _input on UIController (CanvasLayer)
    # Global shortcuts:
    if event is InputEventKey and event.pressed:
        match event.keycode:
            KEY_ESCAPE:
                if state == STATE_RACING:
                    ui.show_pause()
                elif state == STATE_PAUSED:
                    ui.show_race()
            KEY_C:
                if state == STATE_RACING and camera_ctrl:
                    camera_ctrl.cycle_camera()
                    ui._update_cam_label()
            KEY_P:
                if state == STATE_RACING:
                    ui.show_pause()

    # Forward to UI for multi-touch handling (Godot also delivers _input to UI automatically).
    # Global shortcuts are handled above.

func _process(delta: float) -> void:
    # FPS
    fps_timer += delta
    fps_frames += 1
    if fps_timer >= 0.5:
        fps = fps_frames / fps_timer
        fps_timer = 0.0
        fps_frames = 0

    # Handle state machine
    match state:
        STATE_TITLE:
            # Keep title alive; sim not stepped.
            if sim:
                current_snapshot = sim.get_snapshot()
            ui.update_hud(current_snapshot)
            ui.update_debug(current_snapshot, delta, fps)

        STATE_GRID:
            # Step sim only in racing; grid phase handled by Rust tick_grid when stepped.
            # We still step to advance lights (5.2s -> racing).
            _step_sim(delta)
            _update_cars_from_snapshot()
            ui.update_hud(current_snapshot)
            ui.update_debug(current_snapshot, delta, fps)
            # Auto-enter racing when phase changes.
            if current_snapshot.size() > SnapshotLayout.SNAP_RACE_PHASE:
                var phase = int(current_snapshot[SnapshotLayout.SNAP_RACE_PHASE])
                if phase == SnapshotLayout.PHASE_RACING:
                    state = STATE_RACING
                    # Snap chase camera behind car on straight.
                    _snap_chase_camera()

        STATE_RACING:
            _step_sim(delta)
            _update_cars_from_snapshot()
            ui.update_hud(current_snapshot)
            ui.update_debug(current_snapshot, delta, fps)
            # CameraController is a tree node; Godot drives its _process automatically.

        STATE_PAUSED:
            ui.update_debug(current_snapshot, delta, fps)

        STATE_SETTINGS:
            ui.update_debug(current_snapshot, delta, fps)

        STATE_FINISHED:
            ui.update_debug(current_snapshot, delta, fps)

    # Apply player controls to sim (steer/throttle/brake from UI)
    if state == STATE_GRID or state == STATE_RACING:
        var controls = ui.get_controls()
        sim.set_inputs(controls.x, controls.y, controls.z, 0.0)

func _step_sim(delta: float) -> void:
    if not sim:
        return
    # Only step sim while in a running state (grid counts as running for lights).
    if state == STATE_GRID or state == STATE_RACING:
        current_snapshot = sim.step_and_get_snapshot(delta)
    else:
        current_snapshot = sim.get_snapshot()

func _update_cars_from_snapshot() -> void:
    if current_snapshot.size() < SnapshotLayout.SNAPSHOT_HEADER + SnapshotLayout.CAR_STRIDE:
        return

    # --- Player car (car 0) ---
    var b = SnapshotLayout.SNAPSHOT_HEADER
    var active = current_snapshot[b + SnapshotLayout.CAR_ACTIVE] > 0.5
    var px = current_snapshot[b + SnapshotLayout.CAR_X]
    var py = current_snapshot[b + SnapshotLayout.CAR_Y]
    var elev = current_snapshot[b + SnapshotLayout.CAR_ELEVATION]
    var heading = current_snapshot[b + SnapshotLayout.CAR_HEADING]

    if car_node and active:
        # Godot: X = rust x, Y = elevation, Z = -rust y ; car forward -Z
        car_node.global_position = Vector3(px, elev, -py)
        # heading = atan2(dy, dx) in Rust; rotation.y = heading - PI/2 so -Z faces forward
        car_node.rotation.y = heading - PI / 2.0

    # --- AI cars ---
    for i in range(1, SnapshotLayout.NUM_CARS):
        if i - 1 >= ai_cars.size():
            break
        var base = b + i * SnapshotLayout.CAR_STRIDE
        var a_active = current_snapshot[base + SnapshotLayout.CAR_ACTIVE] > 0.5
        var ai = ai_cars[i - 1]
        var data = ai_car_data[i - 1]
        if a_active:
            var ax = current_snapshot[base + SnapshotLayout.CAR_X]
            var ay = current_snapshot[base + SnapshotLayout.CAR_Y]
            var aelev = current_snapshot[base + SnapshotLayout.CAR_ELEVATION]
            var aheading = current_snapshot[base + SnapshotLayout.CAR_HEADING]
            ai.global_position = Vector3(ax, aelev, -ay)
            ai.rotation.y = aheading - PI / 2.0
            ai.visible = true
            data.active = true
        else:
            ai.visible = false
            data.active = false

func _snap_chase_camera() -> void:
    if not camera_ctrl or not car_node:
        return
    var car_pos = car_node.global_position
    var car_basis = car_node.global_transform.basis
    var car_fwd = -car_basis.z.normalized()
    var car_up = car_basis.y.normalized()
    # Snap behind the car, looking down the straight at the gantry/curbs ahead.
    var snap_pos = car_pos - car_fwd * 7.0 + car_up * 2.0
    var snap_look = car_pos + car_fwd * 20.0 + car_up * 1.0
    camera_ctrl.snap(snap_pos, snap_look)
    ui._update_cam_label()

func setup_environment() -> void:
    # WorldEnvironment with ProceduralSkyMaterial, ACES tonemapping, ambient fill.
    var env_node = WorldEnvironment.new()
    var env = Environment.new()
    env.background_mode = Environment.BG_SKY
    var sky = Sky.new()
    var sky_mat = ProceduralSkyMaterial.new()
    sky_mat.sky_color = Color(0.15, 0.22, 0.30, 1.0)
    sky_mat.horizon_color = Color(0.08, 0.10, 0.14, 1.0)
    sky_mat.sky_affects_fog = true
    sky_mat.horizon_affects_fog = true
    sky.sky_material = sky_mat
    env.sky = sky
    env.tonemap_mode = Environment.TONE_MAPPER_ACES
    env.ambient_light_mode = Environment.AMBIENT_LIGHT_MODE_SKY
    env.ambient_light_energy = 0.6
    env_node.environment = env
    add_child(env_node)

    # Downward-angled shadowed directional light.
    var dir_light = DirectionalLight3D.new()
    dir_light.shadow_enabled = true
    dir_light.shadow_mode = DirectionalLight3D.SHADOW_PCF21
    dir_light.directional_shadow_max_distance = 150.0
    dir_light.directional_shadow_split_count = 4
    dir_light.shadow_normal_bias = 0.02
    dir_light.rotation_degrees = Vector3(-50, 40, 0)
    dir_light.color = Color(1.0, 0.98, 0.92)
    dir_light.energy = 1.2
    add_child(dir_light)
