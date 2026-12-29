class_name CircuitBuilder
extends Node

static func build_circuit_mesh(geom: PackedFloat32Array) -> MeshInstance3D:
    var mesh_inst = MeshInstance3D.new()
    var st = SurfaceTool.new()
    st.begin(Mesh.PRIMITIVE_TRIANGLES)
    
    var header_size = 32
    var samples = 512
    if geom.size() < header_size + samples * 6:
        # Fallback simple ring if geometry invalid
        st.add_vertex(Vector3(-10, 0, -10))
        st.add_vertex(Vector3(10, 0, -10))
        st.add_vertex(Vector3(0, 0, 10))
        mesh_inst.mesh = st.commit()
        return mesh_inst
    
    var track_width = 14.0 # standard F1 track width
    var half_w = track_width * 0.5
    
    for i in range(samples):
        var i_next = (i + 1) % samples
        var idx = header_size + i * 6
        var idx_next = header_size + i_next * 6
        
        var x0 = geom[idx + 0]
        var y0 = geom[idx + 1]
        var elev0 = geom[idx + 2]
        var bank0 = geom[idx + 3]
        
        var x1 = geom[idx_next + 0]
        var y1 = geom[idx_next + 1]
        var elev1 = geom[idx_next + 2]
        var bank1 = geom[idx_next + 3]
        
        # Godot X = x, Z = -y, Y = elevation
        var p0 = Vector3(x0, elev0, -y0)
        var p1 = Vector3(x1, elev1, -y1)
        
        var forward = (p1 - p0)
        if forward.length_squared() < 0.0001:
            forward = Vector3(0, 0, -1)
        else:
            forward = forward.normalized()
            
        var right = forward.cross(Vector3.UP).normalized()
        if right.length_squared() < 0.0001:
            right = Vector3(1, 0, 0)
            
        # Apply banking
        var up0 = Vector3.UP.rotated(right, bank0)
        var up1 = Vector3.UP.rotated(right, bank1)
        
        var left_pt0 = p0 - right * half_w
        var right_pt0 = p0 + right * half_w
        var left_pt1 = p1 - right * half_w
        var right_pt1 = p1 + right * half_w
        
        var u0 = float(i) / float(samples) * 20.0
        var u1 = float(i + 1) / float(samples) * 20.0
        
        # Triangle 1 (Left to Right forward)
        st.set_uv(Vector2(u0, 0.0))
        st.set_normal(up0)
        st.add_vertex(left_pt0)
        
        st.set_uv(Vector2(u1, 0.0))
        st.set_normal(up1)
        st.add_vertex(left_pt1)
        
        st.set_uv(Vector2(u0, 1.0))
        st.set_normal(up0)
        st.add_vertex(right_pt0)
        
        # Triangle 2
        st.set_uv(Vector2(u0, 1.0))
        st.set_normal(up0)
        st.add_vertex(right_pt0)
        
        st.set_uv(Vector2(u1, 0.0))
        st.set_normal(up1)
        st.add_vertex(left_pt1)
        
        st.set_uv(Vector2(u1, 1.0))
        st.set_normal(up1)
        st.add_vertex(right_pt1)
        
    mesh_inst.mesh = st.commit()
    
    # Material for asphalt
    var mat = StandardMaterial3D.new()
    mat.albedo_color = Color(0.18, 0.19, 0.21)
    mat.roughness = 0.85
    mat.metallic = 0.0
    mesh_inst.material_override = mat
    
    return mesh_inst
