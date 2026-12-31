class_name CarBuilder
extends Node3D

# Constant scale so 1 unit == 1 metre (matches Rust track units).
var scale: float = 1.0

# Team colors (mirror of rust-core TEAMS for visual distinction).
var team_colors: Array[Color] = [
    Color(0.86, 0.10, 0.08),  # Scuderia Rosso
    Color(0.78, 0.82, 0.86),  # Silberpfeil GP
    Color(0.10, 0.18, 0.46),  # Toro Volt
    Color(0.96, 0.45, 0.06),  # Papaya Aero
    Color(0.10, 0.36, 0.78),  # Alpine Bleu
    Color(0.06, 0.42, 0.30),  # Aston Verde
    Color(0.10, 0.30, 0.86),  # Williams Bleu
    Color(0.88, 0.88, 0.90),  # Haas Weiss
    Color(0.72, 0.06, 0.08),  # Sauber Quadrifoglio
    Color(0.02, 0.60, 0.62),  # Apex Racing
]

# Builds one complete F1 car mesh facing -Z (nose along local -Z).
# Returns a Node3D with mesh children; caller positions/rotates it per snapshot.
func build(team_index: int = 0, is_player: bool = false) -> Node3D:
    var root = Node3D.new()
    root.name = "Car" + ("_Player" if is_player else "_AI" + str(team_index))

    var color = team_colors[team_index % team_colors.size()]
    if is_player:
        color = Color(1.0, 0.2, 0.2)  # high-contrast player livery

    # --- Chassis / monocoque (tub) ---
    var mono = _box(Vector3(0.0, 0.28, 0.0), Vector3(0.9, 0.42, 2.6), color)
    root.add_child(mono)

    # Nose cone pointing along -Z.
    var nose = _cone(Vector3(0.0, 0.22, -1.75), Vector3(0.45, 0.45, 1.45), color, Vector3(0, 0, 0))
    root.add_child(nose)

    # Front wing (wide, low, spans X).
    var front_wing = _box(Vector3(0.0, 0.12, -1.55), Vector3(1.55, 0.10, 0.18), Color(0.05, 0.05, 0.06))
    root.add_child(front_wing)
    var front_wing_end_l = _box(Vector3(1.55, 0.12, -1.55), Vector3(0.14, 0.14, 0.18), color)
    var front_wing_end_r = _box(Vector3(-1.55, 0.12, -1.55), Vector3(0.14, 0.14, 0.18), color)
    root.add_child(front_wing_end_l)
    root.add_child(front_wing_end_r)

    # Sidepods.
    var sidepod_l = _box(Vector3(0.95, 0.20, -0.6), Vector3(0.30, 0.32, 1.1), color)
    var sidepod_r = _box(Vector3(-0.95, 0.20, -0.6), Vector3(0.30, 0.32, 1.1), color)
    root.add_child(sidepod_l)
    root.add_child(sidepod_r)

    # Cockpit / halo.
    var cockpit = _box(Vector3(0.0, 0.55, -0.35), Vector3(0.42, 0.28, 0.62), Color(0.03, 0.03, 0.04))
    root.add_child(cockpit)
    var halo = _torus(Vector3(0.0, 0.82, -0.35), 0.55, 0.09, Color(0.15, 0.15, 0.16))
    root.add_child(halo)

    # Rear wing (tall, at back +Z).
    var rear_wing = _box(Vector3(0.0, 0.75, 1.55), Vector3(1.35, 0.55, 0.16), Color(0.05, 0.05, 0.06))
    root.add_child(rear_wing)
    var rear_wing_end_l = _box(Vector3(1.35, 0.75, 1.55), Vector3(0.16, 0.16, 0.18), color)
    var rear_wing_end_r = _box(Vector3(-1.35, 0.75, 1.55), Vector3(0.16, 0.16, 0.18), color)
    root.add_child(rear_wing_end_l)
    root.add_child(rear_wing_end_r)

    # Diffuser / floor.
    var floor = _box(Vector3(0.0, 0.06, 0.4), Vector3(0.75, 0.08, 1.7), Color(0.06, 0.06, 0.07))
    root.add_child(floor)

    # Wheels: 4 rotating wheels, facing -Z forward so wheel plane is Y-Z.
    var wheel_color = Color(0.04, 0.04, 0.05)
    var wheel_rim = Color(0.25, 0.26, 0.28)
    var wheel_radius = 0.36
    var wheel_width = 0.26
    var wheel_y = 0.18
    var wheel_z_front = -1.05
    var wheel_z_rear = 0.95
    var wheel_x = 1.02

    var fl = _build_wheel(Vector3(wheel_x, wheel_y, wheel_z_front), wheel_radius, wheel_width, wheel_color, wheel_rim)
    var fr = _build_wheel(Vector3(-wheel_x, wheel_y, wheel_z_front), wheel_radius, wheel_width, wheel_color, wheel_rim)
    var rl = _build_wheel(Vector3(wheel_x, wheel_y, wheel_z_rear), wheel_radius, wheel_width, wheel_color, wheel_rim)
    var rr = _build_wheel(Vector3(-wheel_x, wheel_y, wheel_z_rear), wheel_radius, wheel_width, wheel_color, wheel_rim)
    root.add_child(fl)
    root.add_child(fr)
    root.add_child(rl)
    root.add_child(rr)

    # Store references for animation via node names.
    fl.name = "wheel_fl"
    fr.name = "wheel_fr"
    rl.name = "wheel_rl"
    rr.name = "wheel_rr"

    # All geometry uses CULL_DISABLED via helper material.
    return root

# Create a mesh instance box with CULL_DISABLED material.
func _box(pos: Vector3, size: Vector3, color: Color) -> MeshInstance3D:
    var mi = MeshInstance3D.new()
    mi.mesh = BoxMesh.new()
    mi.mesh.size = size
    mi.position = pos
    var mat = BaseMaterial3D.new()
    mat.albedo_color = color
    mat.metallic = 0.25
    mat.roughness = 0.55
    mat.cull_mode = BaseMaterial3D.CULL_DISABLED
    mi.set_surface_material(0, mat)
    return mi

# Cone (nose) aiming along -Z.
func _cone(pos: Vector3, size: Vector3, color: Color, rot: Vector3) -> MeshInstance3D:
    var mi = MeshInstance3D.new()
    mi.mesh = ConeMesh.new()
    # ConeMesh size: (radius, height); radius x/y, height along Y by default.
    mi.mesh.size = Vector2(size.x, size.z)
    mi.position = pos
    mi.rotation = rot
    mi.rotate_object_local(Vector3(1, 0, 0), -PI / 2.0)  # point along local -Z
    var mat = BaseMaterial3D.new()
    mat.albedo_color = color
    mat.metallic = 0.3
    mat.roughness = 0.5
    mat.cull_mode = BaseMaterial3D.CULL_DISABLED
    mi.set_surface_material(0, mat)
    return mi

# Simple torus-like halo from a thin cylinder ring approximated by a cylinder.
func _torus(pos: Vector3, radius: float, thickness: float, color: Color) -> MeshInstance3D:
    var mi = MeshInstance3D.new()
    mi.mesh = CylinderMesh.new()
    mi.mesh.radius = radius
    mi.mesh.height = thickness
    mi.position = pos
    mi.rotation = Vector3(PI / 2.0, 0, 0)
    var mat = BaseMaterial3D.new()
    mat.albedo_color = color
    mat.metallic = 0.5
    mat.roughness = 0.4
    mat.cull_mode = BaseMaterial3D.CULL_DISABLED
    mi.set_surface_material(0, mat)
    return mi

# Build one wheel as a cylinder whose rolling axis is X (wheel plane Y-Z).
# Car forward is -Z, so wheel spins around X when moving.
func _build_wheel(pos: Vector3, radius: float, width: float, color: Color, rim_color: Color) -> MeshInstance3D:
    var mi = MeshInstance3D.new()
    mi.mesh = CylinderMesh.new()
    mi.mesh.radius = radius
    mi.mesh.height = width
    mi.position = pos
    # Cylinder axis along Y by default; rotate so axis is X (wheel rolls around X).
    mi.rotation = Vector3(0, 0, PI / 2.0)
    var mat = BaseMaterial3D.new()
    mat.albedo_color = color
    mat.metallic = 0.1
    mat.roughness = 0.9
    mat.cull_mode = BaseMaterial3D.CULL_DISABLED
    mi.set_surface_material(0, mat)
    return mi
