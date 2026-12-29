class_name CameraController
extends Camera3D

enum CamMode { CHASE, T_CAM, HELMET }
var mode: CamMode = CamMode.CHASE
var target_node: Node3D = null

var current_pos: Vector3 = Vector3.ZERO
var current_rot: Vector3 = Vector3.ZERO

func _ready() -> void:
    current_srgb = false

func setup(car: Node3D) -> void:
    target_node = car

func _process(delta: float) -> void:
    if not target_node:
        return
        
    var car_pos = target_node.global_position
    var car_basis = target_node.global_transform.basis
    var car_fwd = -car_basis.z.normalized()
    var car_up = car_basis.y.normalized()
    
    var desired_pos = Vector3.ZERO
    var desired_look = car_pos + car_up * 1.0
    
    match mode:
        CamMode.CHASE:
            desired_pos = car_pos - car_fwd * 5.4 + car_up * 1.50
            desired_look = car_pos + car_fwd * 3.0 + car_up * 0.8
            fov = lerp(fov, 58.0 + min(car_basis.z.length() * 0.05, 14.0), delta * 5.0)
        CamMode.T_CAM:
            desired_pos = car_pos + car_up * 1.65 + car_fwd * 0.2
            desired_look = car_pos + car_fwd * 15.0 + car_up * 0.5
            fov = 70.0
        CamMode.HELMET:
            desired_pos = car_pos + car_up * 1.25 + car_fwd * 0.1
            desired_look = car_pos + car_fwd * 25.0 + car_up * 0.4
            fov = 75.0
            
    global_position = global_position.lerp(desired_pos, clampf(delta * 12.0, 0.0, 1.0))
    look_at(desired_look, Vector3.UP)

func cycle_camera() -> void:
    match mode:
        CamMode.CHASE: mode = CamMode.T_CAM
        CamMode.T_CAM: mode = CamMode.HELMET
        CamMode.HELMET: mode = CamMode.CHASE
