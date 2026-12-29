extends Node

var sim: SimBridge = null
var audio: AudioController = null
var hud: HudOverlay = null
var camera_ctrl: CameraController = null

var car_node: Node3D = null
var circuit_node: Node3D = null
var current_snapshot: PackedFloat32Array = PackedFloat32Array()

func _ready() -> void:
    print("Main: Starting OpenCode Godot F1 Sim...")
    
    sim = SimBridge.new()
    add_child(sim)
    
    audio = AudioController.new()
    add_child(audio)
    
    # Start race session (mode 2 = Grand Prix / Racing)
    sim.start_session(2)
    sim.start_weekend(2, 0, 0)
    
    # Setup 3D Scene
    setup_environment()
    
    # Build track geometry
    var geom = sim.get_track_geometry()
    circuit_node = CircuitBuilder.build_circuit_mesh(geom)
    add_child(circuit_node)
    
    # Spawn player car
    car_node = Node3D.new()
    car_node.name = "PlayerCar"
    add_child(car_node)
    
    # Add camera
    camera_ctrl = CameraController.new()
    camera_ctrl.setup(car_node)
    add_child(camera_ctrl)
    camera_ctrl.current = true
    
    # Add HUD
    hud = HudOverlay.new()
    add_child(hud)
    hud.camera_pressed.connect(func(): camera_ctrl.cycle_camera())
    hud.drs_pressed.connect(func(): sim.toggle_drs())
    hud.ers_pressed.connect(func(): sim.cycle_ers_mode())

func setup_environment() -> void:
    # WorldEnvironment with ACES Filmic and ProceduralSkyMaterial
    var env_node = WorldEnvironment.new()
    var env = Environment.new()
    env.background_mode = Environment.BG_SKY
    var sky = Sky.new()
    var sky_mat = ProceduralSkyMaterial.new()
    sky.sky_material = sky_mat
    env.sky = sky
    env.tonemap_mode = Environment.TONE_MAPPER_ACES
    env_node.environment = env
    add_child(env_node)
    
    # DirectionalLight3D with shadows
    var dir_light = DirectionalLight3D.new()
    dir_light.shadow_enabled = true
    dir_light.directional_shadow_max_distance = 120.0
    dir_light.rotation_degrees = Vector3(-55, 35, 0)
    add_child(dir_light)

func _process(delta: float) -> void:
    # Read inputs
    var throttle = 0.0
    var brake = 0.0
    var steer = 0.0
    
    if Input.is_action_pressed("ui_up") or Input.is_key_pressed(KEY_W):
        throttle = 1.0
    if Input.is_action_pressed("ui_down") or Input.is_key_pressed(KEY_S):
        brake = 1.0
    if Input.is_action_pressed("ui_left") or Input.is_key_pressed(KEY_A):
        steer = -1.0
    elif Input.is_action_pressed("ui_right") or Input.is_key_pressed(KEY_D):
        steer = 1.0
        
    sim.set_inputs(steer, throttle, brake, 0.0)
    
    current_snapshot = sim.step_and_get_snapshot(delta)
    
    if current_snapshot.size() > SnapshotLayout.SNAPSHOT_HEADER:
        var px = current_snapshot[SnapshotLayout.SNAP_PLAYER_X]
        var py = current_snapshot[SnapshotLayout.SNAP_PLAYER_Y]
        var elev = current_snapshot[SnapshotLayout.SNAP_ELEVATION]
        var heading = current_snapshot[SnapshotLayout.SNAP_HEADING]
        
        # Godot X = px, Z = -py, Y = elev
        car_node.global_position = Vector3(px, elev, -py)
        car_node.rotation.y = -heading
        
        var rpm = current_snapshot[SnapshotLayout.SNAP_RPM]
        audio.update_engine(rpm, throttle, delta)
        hud.update_hud(current_snapshot)
