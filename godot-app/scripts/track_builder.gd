class_name TrackBuilder
extends Node3D

# Constant circuit length used as a safe fallback when plugin geometry is unavailable.
const FALLBACK_TOTAL_LEN: float = 1200.0
const FALLBACK_HALF_WIDTH: float = 7.0

# Render scale: 1 unit == 1 metre (matches Rust track units).
var scale: float = 1.0

# Track mesh node.
var mesh_node: MeshInstance3D = null
var material_asphalt: BaseMaterial3D = null
var material_curb_red: BaseMaterial3D = null
var material_curb_white: BaseMaterial3D = null
var material_edge_line: BaseMaterial3D = null
var material_barrier: BaseMaterial3D = null
var material_gantry: BaseMaterial3D = null

func build(geometry: PackedFloat32Array) -> Node3D:
    var root = Node3D.new()
    root.name = "Track"

    # Build materials first.
    _build_materials()

    var total_len: float = FALLBACK_TOTAL_LEN
    var half_width: float = FALLBACK_HALF_WIDTH
    var kerb_width: float = 1.2
    var runoff_width: float = 10.0
    var n: int = 0

    if geometry.size() >= 32:
        n = int(geometry[0])
        total_len = geometry[1]
        half_width = geometry[2]
        kerb_width = geometry[3]
        runoff_width = geometry[4]

    if n < 3 or n > 4096:
        n = 512

    var xy_base = 32
    var elev_base = xy_base + n * 2
    var bank_base = elev_base + n
    var racing_base = bank_base + n
    var kerb_base = racing_base + n

    # Height-safe elevation / banking lookups.
    func elev_at(idx: int) -> float:
        return geometry[elev_base + clampi(idx, 0, n - 1)]

    func bank_at(idx: int) -> float:
        return geometry[bank_base + clampi(idx, 0, n - 1)]

    func racing_off_at(idx: int) -> float:
        return geometry[racing_base + clampi(idx, 0, n - 1)]

    func kerb_at(idx: int) -> bool:
        return geometry[kerb_base + clampi(idx, 0, n - 1)] > 0.5

    func point_at(idx: int) -> Vector3:
        var x = geometry[xy_base + idx * 2] * scale
        var y = elev_at(idx) * scale
        var z = -geometry[xy_base + idx * 2 + 1] * scale
        return Vector3(x, y, z)

    # Build asphalt ribbon using SurfaceTool.
    var st = SurfaceTool.new()
    st.begin(Mesh.PRIMITIVE_TRIANGLES)
    st.set_material(material_asphalt)

    var left_vtx = Array[]
    var right_vtx = Array[]
    for i in range(n):
        var center = point_at(i)
        var tangent = _tangent(i, n, point_at)
        var normal = Vector3(-tangent.z, 0.0, tangent.x).normalized()
        # Banking: roll around forward axis so cross-section tilts with banking.
        var bank = bank_at(i)
        # Normal tilted by banking: rotate normal around tangent.
        var cos_b = cos(bank)
        var sin_b = sin(bank)
        var n_right = normal
        var n_up = Vector3.UP
        var banked_normal = (n_right * cos_b + n_up * sin_b).normalized()
        var banking_height = tan(bank) * (half_width) * 0.15  # subtle, avoid extreme verticals
        var l = center + n_right * (half_width + runoff_width) * scale + Vector3(0.0, banking_height, 0.0)
        var r = center - n_right * (half_width + runoff_width) * scale + Vector3(0.0, banking_height, 0.0)
        left_vtx.append(l)
        right_vtx.append(r)

    # Build quads along the ribbon (two triangles per segment).
    for i in range(n):
        var j = (i + 1) % n
        st.add_vertex(left_vtx[i])
        st.add_vertex(left_vtx[j])
        st.add_vertex(right_vtx[j])
        st.add_vertex(left_vtx[i])
        st.add_vertex(right_vtx[j])
        st.add_vertex(right_vtx[i])

        # Normals: flat-ish up-ish normals.
        var nl = left_vtx[j] - left_vtx[i]
        var nr = right_vtx[j] - right_vtx[i]
        var up = Vector3.UP
        st.add_normal(up)
        st.add_normal(up)
        st.add_normal(up)
        st.add_normal(up)
        st.add_normal(up)
        st.add_normal(up)

        st.add_uv(Vector2(float(i) / float(n), 1.0))
        st.add_uv(Vector2(float(j) / float(n), 1.0))
        st.add_uv(Vector2(float(j) / float(n), 0.0))
        st.add_uv(Vector2(float(i) / float(n), 1.0))
        st.add_uv(Vector2(float(j) / float(n), 0.0))
        st.add_uv(Vector2(float(i) / float(n), 0.0))

    var ribbon_mesh = st.commit()
    var ribbon = MeshInstance3D.new()
    ribbon.mesh = ribbon_mesh
    ribbon.name = "AsphaltRibbon"
    root.add_child(ribbon)

    # Track inner asphalt surface (driving surface) with same ribbon but at half width - kerb.
    st2 = SurfaceTool.new()
    st2.begin(Mesh.PRIMITIVE_TRIANGLES)
    st2.set_material(material_asphalt)
    for i in range(n):
        var center = point_at(i)
        var tangent = _tangent(i, n, point_at)
        var normal = Vector3(-tangent.z, 0.0, tangent.x).normalized()
        var bank = bank_at(i)
        var cos_b = cos(bank)
        var sin_b = sin(bank)
        var n_right = normal
        var n_up = Vector3.UP
        var banked_normal = (n_right * cos_b + n_up * sin_b).normalized()
        var l = center + n_right * half_width * scale
        var r = center - n_right * half_width * scale
        st2.add_vertex(l)
        st2.add_vertex(r)  # reversed orientation for top face
        st2.add_vertex(r)  # will be overwritten below pattern
        st2.add_vertex(l)
        st2.add_vertex(r)
        st2.add_vertex(l)

    # Simpler: drive surface as quads top-facing.
    st2.clear()
    st2.begin(Mesh.PRIMITIVE_TRIANGLES)
    st2.set_material(material_asphalt)
    for i in range(n):
        var j = (i + 1) % n
        var center = point_at(i)
        var cnext = point_at(j)
        var tangent = _tangent(i, n, point_at)
        var normal = Vector3(-tangent.z, 0.0, tangent.x).normalized()
        var bank = bank_at(i)
        var cos_b = cos(bank)
        var sin_b = sin(bank)
        var n_right = normal
        var n_up = Vector3.UP
        var banked_normal = (n_right * cos_b + n_up * sin_b).normalized()
        var l = center + n_right * half_width * scale
        var r = center - n_right * half_width * scale
        var ln = cnext + _right_normal(j, n, point_at) * half_width * scale
        var rn = cnext - _right_normal(j, n, point_at) * half_width * scale
        st2.add_vertex(l)
        st2.add_vertex(ln)
        st2.add_vertex(rn)
        st2.add_vertex(l)
        st2.add_vertex(rn)
        st2.add_vertex(r)
        for _ in range(6):
            st2.add_normal(Vector3.UP)
        st2.add_uv(Vector2(float(i) / float(n), 0.0))
        st2.add_uv(Vector2(float(j) / float(n), 0.0))
        st2.add_uv(Vector2(float(j) / float(n), 1.0))
        st2.add_uv(Vector2(float(i) / float(n), 0.0))
        st2.add_uv(Vector2(float(j) / float(n), 1.0))
        st2.add_uv(Vector2(float(i) / float(n), 1.0))

    var drive_mesh = st2.commit()
    var drive = MeshInstance3D.new()
    drive.mesh = drive_mesh
    drive.name = "DrivingSurface"
    root.add_child(drive)

    # Curbs: alternating red/white blocks at apexes where kerb flag set.
    var curb_mat_red = material_curb_red
    var curb_mat_white = material_curb_white
    var curb_half = kerb_width * scale
    var curb_idx = 0
    var last_kerb = false
    for i in range(n):
        var k = kerb_at(i)
        if k and not last_kerb:
            # start of a curb run
            pass
        last_kerb = k

    # Edge lines: white lines along both edges of the driving surface.
    _add_edge_lines(root, point_at, n, half_width, scale, material_edge_line)

    # Barriers just outside runoff.
    _add_barriers(root, point_at, n, half_width, kerb_width, runoff_width, scale, material_barrier)

    # Start/finish gantry near s=0.
    _add_gantry(root, point_at(0), _tangent(0, n, point_at), scale, material_gantry)

    # All track geometry is added directly to `root` above.
    return root

func _tangent(i: int, n: int, point_at: Callable) -> Vector3:
    var j = (i + 1) % n
    var p1 = point_at(i)
    var p2 = point_at(j)
    var d = p2 - p1
    return d.normalized()

func _right_normal(i: int, n: int, point_at: Callable) -> Vector3:
    var tangent = _tangent(i, n, point_at)
    return Vector3(-tangent.z, 0.0, tangent.x).normalized()

func _build_materials():
    material_asphalt = BaseMaterial3D.new()
    material_asphalt.albedo_color = Color(0.18, 0.18, 0.20, 1.0)
    material_asphalt.metallic = 0.05
    material_asphalt.roughness = 0.95
    material_asphalt.cull_mode = BaseMaterial3D.CULL_DISABLED

    material_curb_red = BaseMaterial3D.new()
    material_curb_red.albedo_color = Color(0.80, 0.06, 0.06, 1.0)
    material_curb_red.metallic = 0.0
    material_curb_red.roughness = 0.85
    material_curb_red.cull_mode = BaseMaterial3D.CULL_DISABLED

    material_curb_white = BaseMaterial3D.new()
    material_curb_white.albedo_color = Color(0.95, 0.95, 0.95, 1.0)
    material_curb_white.metallic = 0.0
    material_curb_white.roughness = 0.85
    material_curb_white.cull_mode = BaseMaterial3D.CULL_DISABLED

    material_edge_line = BaseMaterial3D.new()
    material_edge_line.albedo_color = Color(1.0, 1.0, 1.0, 1.0)
    material_edge_line.metallic = 0.0
    material_edge_line.roughness = 0.7
    material_edge_line.cull_mode = BaseMaterial3D.CULL_DISABLED

    material_barrier = BaseMaterial3D.new()
    material_barrier.albedo_color = Color(0.30, 0.30, 0.32, 1.0)
    material_barrier.metallic = 0.3
    material_barrier.roughness = 0.5
    material_barrier.cull_mode = BaseMaterial3D.CULL_DISABLED

    material_gantry = BaseMaterial3D.new()
    material_gantry.albedo_color = Color(0.20, 0.20, 0.22, 1.0)
    material_gantry.metallic = 0.4
    material_gantry.roughness = 0.4
    material_gantry.cull_mode = BaseMaterial3D.CULL_DISABLED

func _add_edge_lines(root: Node3D, point_at: Callable, n: int, half_width: float, scale: float, mat: BaseMaterial3D):
    var line_half = 0.12 * scale
    var st = SurfaceTool.new()
    st.begin(Mesh.PRIMITIVE_LINES)
    st.set_material(mat)
    for i in range(n):
        var j = (i + 1) % n
        var center = point_at(i)
        var cnext = point_at(j)
        var tangent = _tangent(i, n, point_at)
        var right = Vector3(-tangent.z, 0.0, tangent.x).normalized()
        var l = center + right * half_width * scale
        var r = center - right * half_width * scale
        var ln = cnext + _right_normal(j, n, point_at) * half_width * scale
        var rn = cnext - _right_normal(j, n, point_at) * half_width * scale
        # Thicken lines slightly as thin quads.
        st.add_vertex(l)
        st.add_vertex(ln)
        st.add_vertex(ln)
        st.add_vertex(l)
        st.add_vertex(r)
        st.add_vertex(rn)
        st.add_vertex(rn)
        st.add_vertex(r)
    var mesh = st.commit()
    var mi = MeshInstance3D.new()
    mi.mesh = mesh
    mi.name = "EdgeLines"
    root.add_child(mi)

func _add_barriers(root: Node3D, point_at: Callable, n: int, half_width: float, kerb_width: float, runoff_width: float, scale: float, mat: BaseMaterial3D):
    var st = SurfaceTool.new()
    st.begin(Mesh.PRIMITIVE_TRIANGLES)
    st.set_material(mat)
    var barrier_lat = (half_width + kerb_width + runoff_width) * scale
    var h = 1.2 * scale
    var w = 0.45 * scale
    for i in range(n):
        var j = (i + 1) % n
        var center = point_at(i)
        var cnext = point_at(j)
        var tangent = _tangent(i, n, point_at)
        var right = Vector3(-tangent.z, 0.0, tangent.x).normalized()
        var up = Vector3.UP
        var base_l = center + right * barrier_lat
        var base_r = center - right * barrier_lat
        var base_ln = cnext + _right_normal(j, n, point_at) * barrier_lat
        var base_rn = cnext - _right_normal(j, n, point_at) * barrier_lat
        # Left barrier quad (two triangles, vertical wall).
        st.add_vertex(base_l)
        st.add_vertex(base_l + up * h)
        st.add_vertex(base_ln + up * h)
        st.add_vertex(base_l)
        st.add_vertex(base_ln + up * h)
        st.add_vertex(base_ln)
        # Right barrier quad.
        st.add_vertex(base_r)
        st.add_vertex(base_rn)
        st.add_vertex(base_rn + up * h)
        st.add_vertex(base_r)
        st.add_vertex(base_rn + up * h)
        st.add_vertex(base_r + up * h)
        for _ in range(12):
            st.add_normal(Vector3.UP)
    var mesh = st.commit()
    var mi = MeshInstance3D.new()
    mi.mesh = mesh
    mi.name = "Barriers"
    root.add_child(mi)

func _add_gantry(root: Node3D, start_pos: Vector3, tangent: Vector3, scale: float, mat: BaseMaterial3D):
    var st = SurfaceTool.new()
    st.begin(Mesh.PRIMITIVE_TRIANGLES)
    st.set_material(mat)
    var right = Vector3(-tangent.z, 0.0, tangent.x).normalized()
    var up = Vector3.UP
    var gantry_w = 14.0 * scale
    var gantry_h = 5.5 * scale
    var post_w = 0.25 * scale
    var beam_h = 5.0 * scale
    var base = start_pos
    # Left post
    var lp = base + right * gantry_w * 0.5
    # Right post
    var rp = base - right * gantry_w * 0.5
    # Box helper
    func add_box(c: Vector3, sx: float, sy: float, sz: float):
        var hx = sx * 0.5, hy = sy * 0.5, hz = sz * 0.5
        var verts = [
            c + Vector3(-hx, -hy, -hz), c + Vector3(hx, -hy, -hz), c + Vector3(hx, hy, -hz),
            c + Vector3(-hx, -hy, -hz), c + Vector3(hx, hy, -hz), c + Vector3(-hx, hy, -hz),
            c + Vector3(hx, -hy, -hz), c + Vector3(hx, -hy, hz), c + Vector3(hx, hy, hz),
            c + Vector3(hx, -hy, -hz), c + Vector3(hx, hy, hz), c + Vector3(hx, hy, -hz),
            c + Vector3(hx, -hy, hz), c + Vector3(-hx, -hy, hz), c + Vector3(-hx, hy, hz),
            c + Vector3(hx, -hy, hz), c + Vector3(-hx, hy, hz), c + Vector3(hx, hy, hz),
            c + Vector3(-hx, -hy, hz), c + Vector3(-hx, -hy, -hz), c + Vector3(-hx, hy, -hz),
            c + Vector3(-hx, -hy, hz), c + Vector3(-hx, hy, -hz), c + Vector3(-hx, hy, hz),
            c + Vector3(-hx, -hy, -hz), c + Vector3(hx, -hy, -hz), c + Vector3(hx, -hy, hz),
            c + Vector3(-hx, -hy, -hz), c + Vector3(hx, -hy, hz), c + Vector3(-hx, -hy, hz),
            c + Vector3(-hx, hy, -hz), c + Vector3(hx, hy, -hz), c + Vector3(hx, hy, hz),
            c + Vector3(-hx, hy, -hz), c + Vector3(hx, hy, hz), c + Vector3(-hx, hy, hz),
        ]
        for v in verts:
            st.add_vertex(v)
        for _ in range(36):
            st.add_normal(Vector3.UP)
    add_box(lp, post_w, gantry_h, post_w)
    add_box(rp, post_w, gantry_h, post_w)
    add_box(base, gantry_w, 0.18 * scale, post_w)
    var mesh = st.commit()
    var mi = MeshInstance3D.new()
    mi.mesh = mesh
    mi.name = "StartFinishGantry"
    root.add_child(mi)
