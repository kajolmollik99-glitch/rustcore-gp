package com.example.rusthello

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Small immutable geometry helpers used only while building meshes at startup. */
data class V3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = V3(x * s, y * s, z * s)
}

data class C3(val r: Float, val g: Float, val b: Float) {
    companion object {
        val WHITE = C3(1f, 1f, 1f)
        val BLACK = C3(0.02f, 0.02f, 0.025f)
        val TYRE = C3(0.022f, 0.022f, 0.025f)
        val RIM = C3(0.36f, 0.38f, 0.42f)
        val DARK_RIM = C3(0.075f, 0.08f, 0.09f)
        val CONCRETE = C3(0.60f, 0.62f, 0.65f)
        val RED = C3(0.82f, 0.10f, 0.08f)
    }
}

private fun cross(a: V3, b: V3) = V3(
    a.y * b.z - a.z * b.y,
    a.z * b.x - a.x * b.z,
    a.x * b.y - a.y * b.x
)

private fun dot(a: V3, b: V3) = a.x * b.x + a.y * b.y + a.z * b.z

private fun length(a: V3) = sqrt(dot(a, a))

private fun normalize(a: V3): V3 {
    val l = length(a)
    return if (l > 1e-7f) V3(a.x / l, a.y / l, a.z / l) else V3(0f, 1f, 0f)
}

/** CPU-side growable mesh buffer, interleaved as pos3 + normal3 + uv2 + color3. */
class MeshData(initialVerts: Int = 2048, initialIndices: Int = 4096) {
    companion object {
        const val STRIDE = 11
    }

    private var verts = FloatArray(initialVerts * STRIDE)
    private var indices = IntArray(initialIndices)
    var vertexCount = 0
        private set
    var indexCount = 0
        private set

    private fun ensureVerts(extra: Int) {
        val need = (vertexCount + extra) * STRIDE
        if (need > verts.size) {
            var n = verts.size
            while (n < need) n *= 2
            verts = verts.copyOf(n)
        }
    }

    private fun ensureIndices(extra: Int) {
        val need = indexCount + extra
        if (need > indices.size) {
            var n = indices.size
            while (n < need) n *= 2
            indices = indices.copyOf(n)
        }
    }

    fun addVertex(p: V3, n: V3, u: Float, v: Float, c: C3): Int {
        ensureVerts(1)
        val base = vertexCount * STRIDE
        verts[base] = p.x
        verts[base + 1] = p.y
        verts[base + 2] = p.z
        verts[base + 3] = n.x
        verts[base + 4] = n.y
        verts[base + 5] = n.z
        verts[base + 6] = u
        verts[base + 7] = v
        verts[base + 8] = c.r
        verts[base + 9] = c.g
        verts[base + 10] = c.b
        return vertexCount++
    }

    fun addIndex(i: Int) {
        ensureIndices(1)
        indices[indexCount++] = i
    }

    fun triN(a: V3, b: V3, c: V3, n: V3, col: C3, ua: Float = 0f, va: Float = 0f, ub: Float = 0f, vb: Float = 0f, uc: Float = 0f, vc: Float = 0f) {
        val ia = addVertex(a, n, ua, va, col)
        val ib = addVertex(b, n, ub, vb, col)
        val ic = addVertex(c, n, uc, vc, col)
        addIndex(ia)
        addIndex(ib)
        addIndex(ic)
    }

    fun triAuto(a: V3, b: V3, c: V3, col: C3) {
        val n = normalize(cross(b - a, c - a))
        triN(a, b, c, n, col)
    }

    /** Quad with one shared normal. Vertices are ordered around the perimeter. */
    fun quadN(
        a: V3, b: V3, c: V3, d: V3, n: V3, col: C3,
        ua: Float = 0f, va: Float = 0f,
        ub: Float = 0f, vb: Float = 0f,
        uc: Float = 0f, vc: Float = 0f,
        ud: Float = 0f, vd: Float = 0f
    ) {
        val ia = addVertex(a, n, ua, va, col)
        val ib = addVertex(b, n, ub, vb, col)
        val ic = addVertex(c, n, uc, vc, col)
        val id = addVertex(d, n, ud, vd, col)
        addIndex(ia)
        addIndex(ib)
        addIndex(ic)
        addIndex(ia)
        addIndex(ic)
        addIndex(id)
    }

    fun quadAuto(
        a: V3, b: V3, c: V3, d: V3, col: C3,
        ua: Float = 0f, va: Float = 0f,
        ub: Float = 0f, vb: Float = 0f,
        uc: Float = 0f, vc: Float = 0f,
        ud: Float = 0f, vd: Float = 0f
    ) {
        val n = normalize(cross(b - a, d - a))
        quadN(a, b, c, d, n, col, ua, va, ub, vb, uc, vc, ud, vd)
    }

    /** Quad with per-vertex normals (used for cylinders/rods). */
    fun quadNormals(
        a: V3, b: V3, c: V3, d: V3,
        na: V3, nb: V3, nc: V3, nd: V3, col: C3,
        ua: Float, va: Float, ub: Float, vb: Float, uc: Float, vc: Float, ud: Float, vd: Float
    ) {
        val ia = addVertex(a, na, ua, va, col)
        val ib = addVertex(b, nb, ub, vb, col)
        val ic = addVertex(c, nc, uc, vc, col)
        val id = addVertex(d, nd, ud, vd, col)
        addIndex(ia)
        addIndex(ib)
        addIndex(ic)
        addIndex(ia)
        addIndex(ic)
        addIndex(id)
    }

    fun toGpuMesh(): GpuMesh {
        require(vertexCount > 0 && indexCount > 0) { "empty mesh" }
        return GpuMesh.upload(verts.copyOf(vertexCount * STRIDE), indices.copyOf(indexCount), indexCount)
    }
}

/** Pre-allocated VAO/VBO/IBO. Draw never allocates. */
class GpuMesh(
    val vao: Int,
    val vbo: Int,
    val ibo: Int,
    val indexCount: Int
) {
    fun draw() {
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_INT, 0)
    }

    fun release() {
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        val bufs = intArrayOf(vbo, ibo)
        GLES30.glDeleteBuffers(2, bufs, 0)
    }

    companion object {
        fun upload(vertices: FloatArray, indices: IntArray, indexCount: Int): GpuMesh {
            val vaoArr = IntArray(1)
            val bufArr = IntArray(2)
            GLES30.glGenVertexArrays(1, vaoArr, 0)
            GLES30.glGenBuffers(2, bufArr, 0)
            val vao = vaoArr[0]
            val vbo = bufArr[0]
            val ibo = bufArr[1]
            GLES30.glBindVertexArray(vao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            val vb = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            vb.put(vertices)
            vb.position(0)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.size * 4, vb, GLES30.GL_STATIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
            val ib = ByteBuffer.allocateDirect(indices.size * 4).order(ByteOrder.nativeOrder())
                .asIntBuffer()
            ib.put(indices)
            ib.position(0)
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, ib, GLES30.GL_STATIC_DRAW)

            val stride = MeshData.STRIDE * 4
            GLES30.glEnableVertexAttribArray(Shaders.ATTR_POS)
            GLES30.glVertexAttribPointer(Shaders.ATTR_POS, 3, GLES30.GL_FLOAT, false, stride, 0)
            GLES30.glEnableVertexAttribArray(Shaders.ATTR_NORMAL)
            GLES30.glVertexAttribPointer(Shaders.ATTR_NORMAL, 3, GLES30.GL_FLOAT, false, stride, 12)
            GLES30.glEnableVertexAttribArray(Shaders.ATTR_UV)
            GLES30.glVertexAttribPointer(Shaders.ATTR_UV, 2, GLES30.GL_FLOAT, false, stride, 24)
            GLES30.glEnableVertexAttribArray(Shaders.ATTR_COLOR)
            GLES30.glVertexAttribPointer(Shaders.ATTR_COLOR, 3, GLES30.GL_FLOAT, false, stride, 32)
            GLES30.glBindVertexArray(0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
            return GpuMesh(vao, vbo, ibo, indexCount)
        }
    }
}

// ----------------------------------------------------------------------
// Procedural primitive builders
// ----------------------------------------------------------------------

private fun rotPoint(x: Float, y: Float, z: Float, rx: Float, ry: Float, rz: Float): V3 {
    var px = x
    var py = y
    var pz = z
    if (rx != 0f) {
        val c = cos(rx)
        val s = sin(rx)
        val ny = py * c - pz * s
        val nz = py * s + pz * c
        py = ny
        pz = nz
    }
    if (ry != 0f) {
        val c = cos(ry)
        val s = sin(ry)
        val nx = px * c + pz * s
        val nz = -px * s + pz * c
        px = nx
        pz = nz
    }
    if (rz != 0f) {
        val c = cos(rz)
        val s = sin(rz)
        val nx = px * c - py * s
        val ny = px * s + py * c
        px = nx
        py = ny
    }
    return V3(px, py, pz)
}

/** Axis-aligned box, optionally rotated around its own centre. UVs tile in local units. */
fun addBox(
    md: MeshData, cx: Float, cy: Float, cz: Float,
    sx: Float, sy: Float, sz: Float, col: C3,
    uvScale: Float = 2.5f,
    rotX: Float = 0f, rotY: Float = 0f, rotZ: Float = 0f
) {
    val hx = sx * 0.5f
    val hy = sy * 0.5f
    val hz = sz * 0.5f
    fun p(x: Float, y: Float, z: Float) = rotPoint(x, y, z, rotX, rotY, rotZ) + V3(cx, cy, cz)
    fun n(x: Float, y: Float, z: Float) = rotPoint(x, y, z, rotX, rotY, rotZ)
    fun face(a: V3, b: V3, c: V3, d: V3, nx: Float, ny: Float, nz: Float, ua: Float, va: Float, ub: Float, vb: Float, uc: Float, vc: Float, ud: Float, vd: Float) {
        md.quadN(a, b, c, d, n(nx, ny, nz), col, ua, va, ub, vb, uc, vc, ud, vd)
    }
    // +Z / -Z
    val z0 = hz * uvScale
    face(p(-hx, -hy, hz), p(-hx, hy, hz), p(hx, hy, hz), p(hx, -hy, hz), 0f, 0f, 1f,
        -hx * uvScale, -hy * uvScale, -hx * uvScale, hy * uvScale, hx * uvScale, hy * uvScale, hx * uvScale, -hy * uvScale)
    face(p(hx, -hy, -hz), p(hx, hy, -hz), p(-hx, hy, -hz), p(-hx, -hy, -hz), 0f, 0f, -1f,
        hx * uvScale, -hy * uvScale, hx * uvScale, hy * uvScale, -hx * uvScale, hy * uvScale, -hx * uvScale, -hy * uvScale)
    // +X / -X
    face(p(hx, -hy, hz), p(hx, hy, hz), p(hx, hy, -hz), p(hx, -hy, -hz), 1f, 0f, 0f,
        z0, -hy * uvScale, z0, hy * uvScale, -z0, hy * uvScale, -z0, -hy * uvScale)
    face(p(-hx, -hy, -hz), p(-hx, hy, -hz), p(-hx, hy, hz), p(-hx, -hy, hz), -1f, 0f, 0f,
        -z0, -hy * uvScale, -z0, hy * uvScale, z0, hy * uvScale, z0, -hy * uvScale)
    // +Y / -Y
    face(p(-hx, hy, hz), p(-hx, hy, -hz), p(hx, hy, -hz), p(hx, hy, hz), 0f, 1f, 0f,
        -hx * uvScale, hz * uvScale, -hx * uvScale, -hz * uvScale, hx * uvScale, -hz * uvScale, hx * uvScale, hz * uvScale)
    face(p(-hx, -hy, -hz), p(-hx, -hy, hz), p(hx, -hy, hz), p(hx, -hy, -hz), 0f, -1f, 0f,
        -hx * uvScale, -hz * uvScale, -hx * uvScale, hz * uvScale, hx * uvScale, hz * uvScale, hx * uvScale, -hz * uvScale)
}

/** Cylinder/rod between two points with radial normals and optional caps. */
fun addRod(
    md: MeshData, a: V3, b: V3, radius: Float, col: C3,
    sides: Int = 8, uvScale: Float = 1.5f, caps: Boolean = true
) {
    val axis = normalize(b - a)
    val ref = if (abs(axis.y) < 0.9f) V3(0f, 1f, 0f) else V3(1f, 0f, 0f)
    val u = normalize(cross(axis, ref))
    val v = cross(axis, u)
    val len = length(b - a)
    val vMax = len * uvScale
    val ringA = Array(sides + 1) { i ->
        val ang = (i.toFloat() / sides) * (PI * 2.0).toFloat()
        u * cos(ang) + v * sin(ang)
    }
    for (i in 0 until sides) {
        val n0 = ringA[i]
        val n1 = ringA[i + 1]
        val pa0 = a + n0 * radius
        val pa1 = a + n1 * radius
        val pb0 = b + n0 * radius
        val pb1 = b + n1 * radius
        val u0 = i.toFloat() / sides
        val u1 = (i + 1).toFloat() / sides
        md.quadNormals(pa0, pb0, pb1, pa1, n0, n0, n1, n1, col, u0, 0f, u0, vMax, u1, vMax, u1, 0f)
    }
    if (caps) {
        val centerA = a
        val centerB = b
        for (i in 0 until sides) {
            val n0 = ringA[i]
            val n1 = ringA[i + 1]
            val p0 = a + n0 * radius
            val p1 = a + n1 * radius
            md.triN(centerA, p1, p0, axis * -1f, col)
            val q0 = b + n0 * radius
            val q1 = b + n1 * radius
            md.triN(centerB, q0, q1, axis, col)
        }
    }
}

fun addEllipsoid(
    md: MeshData, cx: Float, cy: Float, cz: Float,
    rx: Float, ry: Float, rz: Float, col: C3,
    rings: Int = 9, sectors: Int = 16, uvScale: Float = 1f
) {
    val base = md.vertexCount
    for (r in 0..rings) {
        val lat = -PI.toFloat() * 0.5f + PI.toFloat() * r / rings
        val cl = cos(lat)
        val sl = sin(lat)
        for (s in 0..sectors) {
            val lon = (PI * 2.0).toFloat() * s / sectors
            val x = cl * cos(lon)
            val z = cl * sin(lon)
            val p = V3(cx + rx * x, cy + ry * sl, cz + rz * z)
            val n = normalize(V3(x / rx, sl / ry, z / rz))
            md.addVertex(p, n, s.toFloat() / sectors * uvScale, r.toFloat() / rings * uvScale, col)
        }
    }
    val row = sectors + 1
    for (r in 0 until rings) {
        for (s in 0 until sectors) {
            val a = base + r * row + s
            val b = a + 1
            val c = a + row + 1
            val d = a + row
            md.addIndex(a)
            md.addIndex(b)
            md.addIndex(c)
            md.addIndex(a)
            md.addIndex(c)
            md.addIndex(d)
        }
    }
}

data class LoftSection(
    val z: Float,
    val halfWidth: Float,
    val yBottom: Float,
    val yTop: Float,
    val xCenter: Float = 0f
)

/**
 * Octagonal lofted hull through cross-sections along +Z. Used for the F1 nose,
 * monocoque, engine cover, sidepods and floor edges. Front is at the last section.
 */
fun addLoft(md: MeshData, sections: List<LoftSection>, col: C3, uvScale: Float = 2.5f) {
    if (sections.size < 2) return
    val rings = ArrayList<Array<V3>>(sections.size)
    for (s in sections) {
        val cx = s.xCenter
        val hw = s.halfWidth
        val yb = s.yBottom
        val yt = s.yTop
        val h = yt - yb
        val ring = arrayOf(
            V3(cx - hw * 0.62f, yb, s.z),
            V3(cx + hw * 0.62f, yb, s.z),
            V3(cx + hw, yb + h * 0.25f, s.z),
            V3(cx + hw, yt - h * 0.25f, s.z),
            V3(cx + hw * 0.58f, yt, s.z),
            V3(cx - hw * 0.58f, yt, s.z),
            V3(cx - hw, yt - h * 0.25f, s.z),
            V3(cx - hw, yb + h * 0.25f, s.z)
        )
        rings.add(ring)
    }
    val n = 8
    for (i in 0 until rings.size - 1) {
        val cur = rings[i]
        val nxt = rings[i + 1]
        for (k in 0 until n) {
            val k2 = (k + 1) % n
            val a = cur[k]
            val b = cur[k2]
            val c = nxt[k2]
            val d = nxt[k]
            val nrm = normalize(cross(b - a, d - a))
            val u0 = k.toFloat() / n * 2f * uvScale
            val u1 = (k + 1).toFloat() / n * 2f * uvScale
            md.quadN(a, b, c, d, nrm, col, u0, cur[k].z * uvScale, u1, cur[k2].z * uvScale, u1, nxt[k2].z * uvScale, u0, nxt[k].z * uvScale)
        }
    }
    // End caps.
    val first = rings[0]
    val last = rings[rings.size - 1]
    val zFirst = sections[0].z
    val zLast = sections[sections.size - 1].z
    val c0 = V3(sections[0].xCenter, (sections[0].yBottom + sections[0].yTop) * 0.5f, zFirst)
    val c1 = V3(sections[sections.size - 1].xCenter, (sections[sections.size - 1].yBottom + sections[sections.size - 1].yTop) * 0.5f, zLast)
    for (k in 0 until n) {
        val k2 = (k + 1) % n
        md.triN(c0, first[k2], first[k], V3(0f, 0f, -1f), col)
        md.triN(c1, last[k], last[k2], V3(0f, 0f, 1f), col)
    }
}

// ----------------------------------------------------------------------
// Track mesh assembly
// ----------------------------------------------------------------------

class TrackMeshes(
    val road: GpuMesh,
    val gravel: GpuMesh,
    val grass: GpuMesh,
    val kerb: GpuMesh,
    val barrier: GpuMesh,
    val details: GpuMesh
) {
    fun release() {
        road.release()
        gravel.release()
        grass.release()
        kerb.release()
        barrier.release()
        details.release()
    }
}

private data class TrackRing(
    val s: Float,
    val x: Float,
    val z: Float,
    val tx: Float,
    val tz: Float,
    val nx: Float,
    val nz: Float,
    val kerb: Boolean
)

private fun wrapAngle(a: Float): Float {
    var v = a
    while (v > PI.toFloat()) v -= (PI * 2.0).toFloat()
    while (v < -PI.toFloat()) v += (PI * 2.0).toFloat()
    return v
}

private fun ringPoint(r: TrackRing, lat: Float, y: Float): V3 =
    V3(r.x + r.nx * lat, y, r.z + r.nz * lat)

private fun addFlatQuadOnTrack(
    md: MeshData, data: TrackData, s: Float, latCenter: Float,
    halfAlong: Float, halfAcross: Float, y: Float, col: C3
) {
    val p = data.sample(s)
    val cx = p.x + p.nx * latCenter
    val cz = p.y + p.ny * latCenter
    // TrackData.Pose uses y for world z; tangent (tx, ty), normal (nx, ny).
    val a = V3(cx + p.tx * halfAlong + p.nx * halfAcross, y, cz + p.ty * halfAlong + p.ny * halfAcross)
    val b = V3(cx + p.tx * halfAlong - p.nx * halfAcross, y, cz + p.ty * halfAlong - p.ny * halfAcross)
    val c = V3(cx - p.tx * halfAlong - p.nx * halfAcross, y, cz - p.ty * halfAlong - p.ny * halfAcross)
    val d = V3(cx - p.tx * halfAlong + p.nx * halfAcross, y, cz - p.ty * halfAlong + p.ny * halfAcross)
    md.quadN(a, b, c, d, V3(0f, 1f, 0f), col)
}

fun buildTrackMeshes(data: TrackData): TrackMeshes {
    val baseStep = data.totalLen / data.n
    val rings = ArrayList<TrackRing>(data.n * 2)
    for (i in 0 until data.n) {
        val s0 = i * baseStep
        val s1 = (i + 1) * baseStep
        val p0 = data.sample(s0)
        val p1 = data.sample(s1)
        val turn = abs(wrapAngle(atan2(p1.ty, p1.tx) - atan2(p0.ty, p0.tx)))
        val sub = when {
            turn > 0.045f -> 4
            turn > 0.018f -> 3
            turn > 0.007f -> 2
            else -> 1
        }
        for (k in 0 until sub) {
            val s = s0 + (s1 - s0) * (k.toFloat() / sub)
            val p = data.sample(s)
            val idx = floor(s / data.totalLen * data.n).toInt().coerceIn(0, data.n - 1)
            rings.add(
                TrackRing(
                    s, p.x, p.y, p.tx, p.ty, p.nx, p.ny,
                    data.kerb[idx]
                )
            )
        }
    }
    val rc = rings.size
    val hw = data.halfWidth
    val kw = data.kerbWidth
    val barrierLat = hw + kw + data.runoffWidth

    val road = MeshData(rc * 12, rc * 40)
    val gravel = MeshData(rc * 12, rc * 36)
    val kerb = MeshData(rc * 16, rc * 48)
    val barrier = MeshData(rc * 24, rc * 72)
    val details = MeshData(4096, 8192)
    val grass = MeshData(64, 128)

    // Road: five lateral columns give a very subtle crown while keeping physics flat.
    val latCols = floatArrayOf(-hw, -hw * 0.5f, 0f, hw * 0.5f, hw)
    for (r in 0 until rc) {
        val cur = rings[r]
        val nxt = rings[(r + 1) % rc]
        val sNext = if (r + 1 < rc) nxt.s else nxt.s + data.totalLen
        for (j in 0 until latCols.size - 1) {
            val l0 = latCols[j]
            val l1 = latCols[j + 1]
            val y0 = 0.022f + 0.018f * (1f - (l0 / hw) * (l0 / hw))
            val y1 = 0.022f + 0.018f * (1f - (l1 / hw) * (l1 / hw))
            val a = ringPoint(cur, l0, y0)
            val b = ringPoint(cur, l1, y1)
            val c = ringPoint(nxt, l1, y1)
            val d = ringPoint(nxt, l0, y0)
            val u0 = (l0 / hw + 1f) * 0.5f
            val u1 = (l1 / hw + 1f) * 0.5f
            val v0 = cur.s / 7.5f
            val v1 = sNext / 7.5f
            val jitter = 0f
            val n = normalize(V3(
                (if (j >= 2) -0.015f else 0.015f) + jitter,
                1f,
                0f
            ))
            road.quadN(a, b, c, d, V3(n.x * cur.nx, 1f, n.x * cur.nz), C3.WHITE, u0, v0, u1, v0, u1, v1, u0, v1)
        }
        // Kerb strips on corner sections, both sides (matches the physics surface query).
        if (cur.kerb) {
            for (side in intArrayOf(-1, 1)) {
                val l0 = side * hw
                val l1 = side * (hw + kw)
                val y = 0.045f
                val a = ringPoint(cur, l0, y)
                val b = ringPoint(cur, l1, y)
                val c = ringPoint(nxt, l1, y)
                val d = ringPoint(nxt, l0, y)
                val v0 = cur.s / 2.4f
                val v1 = sNext / 2.4f
                val u0 = if (side < 0) 0f else 1f
                val u1 = if (side < 0) 1f else 0f
                kerb.quadN(a, b, c, d, V3(0f, 1f, 0f), C3.WHITE, u0, v0, u1, v0, u1, v1, u0, v1)
                // Outer vertical lip gives the kerb a raised 3D edge.
                val eb = ringPoint(cur, l1, -0.01f)
                val ec = ringPoint(nxt, l1, -0.01f)
                kerb.quadN(b, eb, ec, c, V3(cur.nx * side, 0.2f, cur.nz * side), C3.WHITE, u1, v0, u1, v0, u1, v1, u1, v1)
            }
        }
        // Gravel/runoff extends from the kerb/road edge to the barrier.
        val inner = hw + if (cur.kerb) kw else 0f
        for (side in intArrayOf(-1, 1)) {
            val l0 = side * inner
            val l1 = side * barrierLat
            val a = ringPoint(cur, l0, -0.012f)
            val b = ringPoint(cur, l1, -0.055f)
            val c = ringPoint(nxt, l1, -0.055f)
            val d = ringPoint(nxt, l0, -0.012f)
            val u0 = l0 / 3.2f
            val u1 = l1 / 3.2f
            val v0 = cur.s / 3.2f
            val v1 = sNext / 3.2f
            gravel.quadN(a, b, c, d, V3(0f, 1f, 0f), C3.WHITE, u0, v0, u1, v0, u1, v1, u0, v1)
        }
        // Barrier inner face + top cap.
        for (side in intArrayOf(-1, 1)) {
            val lat = side * barrierLat
            val latOut = side * (barrierLat + 0.38f)
            val col = if (((r / 9) and 1) == 0) C3(0.80f, 0.82f, 0.85f) else C3(0.78f, 0.12f, 0.10f)
            val a = ringPoint(cur, lat, -0.02f)
            val b = ringPoint(nxt, lat, -0.02f)
            val c = ringPoint(nxt, lat, 1.12f)
            val d = ringPoint(cur, lat, 1.12f)
            val inward = V3(-cur.nx * side, 0f, -cur.nz * side)
            barrier.quadN(a, b, c, d, inward, col)
            val e = ringPoint(cur, latOut, 1.12f)
            val f = ringPoint(nxt, latOut, 1.12f)
            barrier.quadN(d, c, f, e, V3(0f, 1f, 0f), C3(0.58f, 0.60f, 0.63f))
        }
    }

    // Infield grass: a generous rectangle under everything, tiled world-space UVs.
    var minX = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var minZ = Float.MAX_VALUE
    var maxZ = -Float.MAX_VALUE
    for (i in 0 until data.n) {
        minX = min(minX, data.px[i])
        maxX = max(maxX, data.px[i])
        minZ = min(minZ, data.py[i])
        maxZ = max(maxZ, data.py[i])
    }
    val margin = 150f
    val gx0 = minX - margin
    val gx1 = maxX + margin
    val gz0 = minZ - margin
    val gz1 = maxZ + margin
    val gxDiv = 6
    val gzDiv = 4
    for (iz in 0 until gzDiv) {
        val z0 = gz0 + (gz1 - gz0) * iz / gzDiv
        val z1 = gz0 + (gz1 - gz0) * (iz + 1) / gzDiv
        for (ix in 0 until gxDiv) {
            val x0 = gx0 + (gx1 - gx0) * ix / gxDiv
            val x1 = gx0 + (gx1 - gx0) * (ix + 1) / gxDiv
            val y = -0.075f
            grass.quadN(
                V3(x0, y, z1), V3(x1, y, z1), V3(x1, y, z0), V3(x0, y, z0), V3(0f, 1f, 0f), C3.WHITE,
                x0 / 13f, z1 / 13f, x1 / 13f, z1 / 13f, x1 / 13f, z0 / 13f, x0 / 13f, z0 / 13f
            )
        }
    }

    // Surface markings: checkered start line, grid boxes, sectors, DRS and pit markers.
    val checkerCols = 14
    val colW = (2f * hw) / checkerCols
    for (row in 0 until 2) {
        val sc = -0.8f + row * 0.8f + 0.4f
        for (c in 0 until checkerCols) {
            val lat = -hw + (c + 0.5f) * colW
            val col = if (((row + c) and 1) == 0) C3(0.94f, 0.95f, 0.96f) else C3(0.035f, 0.04f, 0.045f)
            addFlatQuadOnTrack(details, data, sc, lat, 0.4f, colW * 0.5f, 0.048f, col)
        }
    }
    for (i in 0 until 6) {
        val s = data.totalLen - (22f + i * 6.5f)
        val lat = if (i % 2 == 0) -2.1f else 2.1f
        addFlatQuadOnTrack(details, data, s + 1.85f, lat, 0.07f, 1.08f, 0.046f, C3(0.90f, 0.92f, 0.94f))
        addFlatQuadOnTrack(details, data, s + 0.05f, lat - 1.08f, 1.85f, 0.07f, 0.046f, C3(0.90f, 0.92f, 0.94f))
        addFlatQuadOnTrack(details, data, s + 0.05f, lat + 1.08f, 1.85f, 0.07f, 0.046f, C3(0.90f, 0.92f, 0.94f))
    }
    for (s in floatArrayOf(data.sector1S, data.sector2S)) {
        addFlatQuadOnTrack(details, data, s, 0f, 0.09f, hw, 0.047f, C3(0.92f, 0.93f, 0.95f))
    }
    for (z in 0 until 2) {
        addFlatQuadOnTrack(details, data, data.drsDetect[z], 0f, 0.11f, hw, 0.049f, C3(0.98f, 0.80f, 0.05f))
        addFlatQuadOnTrack(details, data, data.drsStart[z], 0f, 0.18f, hw, 0.050f, C3(0.0f, 0.88f, 1.0f))
        addFlatQuadOnTrack(details, data, data.drsEnd[z], 0f, 0.09f, hw, 0.049f, C3(0.92f, 0.93f, 0.95f))
    }
    addFlatQuadOnTrack(details, data, data.pitEntryS, hw * 0.78f, 0.18f, hw * 0.22f, 0.048f, C3(1.0f, 0.50f, 0.05f))
    addFlatQuadOnTrack(details, data, data.pitExitS, hw * 0.78f, 0.18f, hw * 0.22f, 0.048f, C3(1.0f, 0.50f, 0.05f))

    return TrackMeshes(
        road = road.toGpuMesh(),
        gravel = gravel.toGpuMesh(),
        grass = grass.toGpuMesh(),
        kerb = kerb.toGpuMesh(),
        barrier = barrier.toGpuMesh(),
        details = details.toGpuMesh()
    )
}

// ----------------------------------------------------------------------
// Detailed F1 car meshes
// ----------------------------------------------------------------------

class WheelMeshes(val wheel: GpuMesh, val brakeGlow: GpuMesh)

class CarMeshes(
    val paint: GpuMesh,
    val carbon: GpuMesh,
    val helmet: GpuMesh,
    val emissive: GpuMesh,
    val drsFlap: GpuMesh
)

class CarAssets(
    val cars: Array<CarMeshes>,
    val wheels: Array<WheelMeshes>
) {
    fun release() {
        for (c in cars) {
            c.paint.release(); c.carbon.release(); c.helmet.release(); c.emissive.release(); c.drsFlap.release()
        }
        for (w in wheels) {
            w.wheel.release(); w.brakeGlow.release()
        }
    }
}

data class Livery(val primary: C3, val secondary: C3, val accent: C3)

val LIVERIES = arrayOf(
    Livery(C3(0.06f, 0.18f, 0.56f), C3(0.05f, 0.06f, 0.09f), C3(0.95f, 0.12f, 0.10f)),
    Livery(C3(0.82f, 0.05f, 0.06f), C3(0.05f, 0.05f, 0.06f), C3(0.96f, 0.86f, 0.10f)),
    Livery(C3(0.04f, 0.46f, 0.31f), C3(0.04f, 0.06f, 0.07f), C3(0.93f, 0.95f, 0.95f)),
    Livery(C3(0.92f, 0.93f, 0.96f), C3(0.05f, 0.08f, 0.12f), C3(0.10f, 0.46f, 0.88f)),
    Livery(C3(0.96f, 0.41f, 0.04f), C3(0.04f, 0.05f, 0.07f), C3(0.10f, 0.30f, 0.86f)),
    // Player: papaya orange with carbon/white accents.
    Livery(C3(1.0f, 0.31f, 0.02f), C3(0.04f, 0.05f, 0.07f), C3(0.94f, 0.95f, 0.97f))
)

private fun buildWheelMeshes(compound: Int): WheelMeshes {
    val w = MeshData(4096, 8192)
    val glow = MeshData(512, 1024)
    val hw = 0.21f
    val radius = 0.36f
    // Slick tyre.
    addRod(w, V3(-hw, 0f, 0f), V3(hw, 0f, 0f), radius, C3.TYRE, sides = 22, uvScale = 1f, caps = true)
    // Brake carbon disc visible through the rim.
    addRod(w, V3(-hw - 0.006f, 0f, 0f), V3(-hw - 0.012f, 0f, 0f), 0.235f, C3(0.055f, 0.055f, 0.06f), sides = 22, caps = true)
    addRod(w, V3(hw + 0.006f, 0f, 0f), V3(hw + 0.012f, 0f, 0f), 0.235f, C3(0.055f, 0.055f, 0.06f), sides = 22, caps = true)
    val ringCol = when (compound) {
        0 -> C3(0.95f, 0.07f, 0.07f)
        1 -> C3(1.0f, 0.82f, 0.04f)
        else -> C3(0.95f, 0.96f, 0.97f)
    }
    // Compound-coloured sidewall rings on both faces.
    for (side in intArrayOf(-1, 1)) {
        val x = side * (hw + 0.013f)
        val seg = 28
        val nrm = V3(side.toFloat(), 0f, 0f)
        for (i in 0 until seg) {
            val a0 = (i.toFloat() / seg) * (PI * 2.0).toFloat()
            val a1 = ((i + 1).toFloat() / seg) * (PI * 2.0).toFloat()
            val y0 = cos(a0); val z0 = sin(a0)
            val y1 = cos(a1); val z1 = sin(a1)
            val ri = 0.258f
            val ro = 0.322f
            val p0 = V3(x, ri * y0, ri * z0)
            val p1 = V3(x, ro * y0, ro * z0)
            val p2 = V3(x, ro * y1, ro * z1)
            val p3 = V3(x, ri * y1, ri * z1)
            w.quadN(p0, p1, p2, p3, nrm, ringCol)
        }
    }
    // Spinning rims: five twin spokes on both sides, sitting in front of the brake disc.
    for (side in intArrayOf(-1, 1)) {
        val xLayer = side * (hw + 0.026f)
        for (i in 0 until 5) {
            val ang = i * (PI * 2.0).toFloat() / 5f + 0.15f
            val radial = 0.215f
            val cy = cos(ang) * radial
            val cz = sin(ang) * radial
            // Two thin bars per spoke direction gives the twin-spoke look.
            for (offset in floatArrayOf(-0.030f, 0.030f)) {
                val oy = -sin(ang) * offset
                val oz = cos(ang) * offset
                addBox(w, xLayer, cy + oy, cz + oz, 0.026f, 0.285f, 0.024f, C3.RIM, 1f, rotX = ang)
            }
        }
        addRod(w, V3(xLayer - 0.006f, 0f, 0f), V3(xLayer + 0.010f, 0f, 0f), 0.062f, C3.RIM, sides = 12, caps = true)
    }
    // Glowing carbon brake disc faces (drawn only while braking), tucked just behind the spokes.
    for (side in intArrayOf(-1, 1)) {
        val x = side * (hw + 0.004f)
        addRod(glow, V3(x - 0.003f, 0f, 0f), V3(x + 0.003f, 0f, 0f), 0.175f, C3.WHITE, sides = 16, caps = true)
    }
    return WheelMeshes(w.toGpuMesh(), glow.toGpuMesh())
}

private fun buildCarMeshes(liv: Livery): CarMeshes {
    val paint = MeshData(6144, 10000)
    val carbon = MeshData(6144, 10000)
    val helmet = MeshData(1024, 2048)
    val emissive = MeshData(128, 256)
    val flap = MeshData(128, 256)

    val main = liv.primary
    val sec = liv.secondary
    val acc = liv.accent
    val carbonCol = C3.WHITE

    // Primary painted monocoque/nose/engine cover.
    addLoft(
        paint,
        listOf(
            LoftSection(-2.34f, 0.10f, 0.24f, 0.44f),
            LoftSection(-2.05f, 0.19f, 0.19f, 0.68f),
            LoftSection(-1.55f, 0.27f, 0.15f, 0.88f),
            LoftSection(-0.95f, 0.31f, 0.13f, 0.90f),
            LoftSection(-0.45f, 0.33f, 0.12f, 0.76f),
            LoftSection(0.05f, 0.37f, 0.11f, 0.66f),
            LoftSection(0.55f, 0.39f, 0.11f, 0.64f),
            LoftSection(0.95f, 0.33f, 0.12f, 0.58f),
            LoftSection(1.50f, 0.24f, 0.14f, 0.50f),
            LoftSection(2.10f, 0.15f, 0.17f, 0.41f),
            LoftSection(2.56f, 0.07f, 0.20f, 0.33f)
        ),
        main, 2.8f
    )
    // Livery accent spine and nose stripes.
    addBox(paint, 0f, 0.65f, 0.6f, 0.12f, 0.035f, 1.3f, acc, 1f)
    addBox(paint, 0f, 0.48f, 1.55f, 0.07f, 0.03f, 1.2f, acc, 1f, rotX = 0.045f)
    addBox(paint, 0f, 0.86f, -1.25f, 0.05f, 0.15f, 1.35f, sec, 1f)
    addBox(paint, 0f, 0.95f, -1.25f, 0.07f, 0.06f, 1.35f, acc, 1f)

    // Sidepods with sculpted undercut (two lofts).
    for (side in intArrayOf(-1, 1)) {
        val cx = side * 0.56f
        addLoft(
            paint,
            listOf(
                LoftSection(0.62f, 0.22f, 0.18f, 0.54f, cx),
                LoftSection(0.32f, 0.27f, 0.14f, 0.61f, cx),
                LoftSection(-0.25f, 0.27f, 0.14f, 0.60f, cx),
                LoftSection(-0.95f, 0.23f, 0.17f, 0.52f, cx),
                LoftSection(-1.55f, 0.12f, 0.22f, 0.38f, cx * 0.82f)
            ),
            if (side < 0) main else sec, 2.6f
        )
        // Sidepod inlet lip and livery accent flash.
        addBox(paint, cx, 0.54f, 0.63f, 0.46f, 0.025f, 0.10f, acc, 1f)
        addBox(paint, side * 0.835f, 0.38f, -0.25f, 0.025f, 0.19f, 1.1f, acc, 1f, rotX = 0.02f)
        // Mirror pods.
        addBox(paint, side * 0.69f, 0.72f, 0.20f, 0.16f, 0.055f, 0.09f, acc, 1f)
        addRod(carbon, V3(side * 0.61f, 0.63f, 0.22f), V3(side * 0.70f, 0.71f, 0.20f), 0.015f, carbonCol, 5, caps = true)
    }

    // Airbox/roll hoop and cockpit padding.
    addLoft(
        paint,
        listOf(
            LoftSection(-0.62f, 0.16f, 0.72f, 1.03f),
            LoftSection(-0.25f, 0.14f, 0.70f, 0.99f),
            LoftSection(0.10f, 0.12f, 0.64f, 0.82f)
        ),
        sec, 2f
    )
    addBox(carbon, 0f, 0.94f, -0.20f, 0.16f, 0.10f, 0.07f, carbonCol, 3f)
    addBox(carbon, 0f, 0.635f, 0.0f, 0.44f, 0.05f, 0.62f, carbonCol, 3f)
    // T-cam.
    addBox(paint, 0f, 1.055f, -0.30f, 0.10f, 0.045f, 0.16f, acc, 1f)

    // Front and rear wing endplates (accent/secondary paint).
    for (side in intArrayOf(-1, 1)) {
        addBox(paint, side * 0.94f, 0.25f, 2.42f, 0.04f, 0.34f, 0.78f, acc, 1f, rotZ = side * -0.10f)
        addBox(paint, side * 0.73f, 0.90f, -2.38f, 0.045f, 0.52f, 0.52f, sec, 1f)
        addBox(paint, side * 0.73f, 1.13f, -2.38f, 0.05f, 0.07f, 0.55f, acc, 1f)
    }

    // Carbon floor, venturi tunnels and sculpted floor edges.
    addBox(carbon, 0f, 0.085f, -0.20f, 1.26f, 0.045f, 4.15f, carbonCol, 3f)
    addBox(carbon, 0f, 0.04f, 0.1f, 0.26f, 0.035f, 3.9f, carbonCol, 3f)
    for (side in intArrayOf(-1, 1)) {
        // Raked floor edges rising toward the rear.
        addBox(carbon, side * 0.72f, 0.13f, 0.55f, 0.20f, 0.055f, 1.25f, carbonCol, 3f, rotX = -0.05f)
        addBox(carbon, side * 0.72f, 0.19f, -0.65f, 0.20f, 0.055f, 1.15f, carbonCol, 3f, rotX = -0.11f)
        addBox(carbon, side * 0.69f, 0.26f, -1.55f, 0.24f, 0.055f, 0.95f, carbonCol, 3f, rotX = -0.16f)
        // Venturi tunnel roofs / fences.
        addBox(carbon, side * 0.58f, 0.20f, -1.15f, 0.055f, 0.16f, 1.25f, carbonCol, 3f)
        addBox(carbon, side * 0.79f, 0.19f, -0.95f, 0.035f, 0.20f, 0.55f, carbonCol, 3f)
        addBox(carbon, side * 0.69f, 0.16f, -1.92f, 0.28f, 0.16f, 0.32f, carbonCol, 3f, rotX = 0.25f)
        // Bargeboard vanes ahead of the sidepods.
        addBox(carbon, side * 0.69f, 0.28f, 0.75f, 0.035f, 0.26f, 0.34f, carbonCol, 3f, rotZ = side * 0.20f)
        addBox(carbon, side * 0.63f, 0.20f, 0.82f, 0.030f, 0.16f, 0.42f, carbonCol, 3f, rotZ = side * 0.32f)
    }
    // Rear diffuser ramp + crash structure.
    addBox(carbon, 0f, 0.16f, -2.18f, 0.86f, 0.16f, 0.42f, carbonCol, 3f, rotX = 0.28f)
    for (i in -2..2) {
        addBox(carbon, i * 0.16f, 0.18f, -2.26f, 0.025f, 0.22f, 0.36f, carbonCol, 3f)
    }

    // Front wing: main plane + two flap elements + endplate footplates.
    addBox(carbon, 0f, 0.10f, 2.56f, 1.92f, 0.035f, 0.44f, carbonCol, 3f, rotX = 0.06f)
    addBox(carbon, 0f, 0.16f, 2.34f, 1.84f, 0.028f, 0.18f, carbonCol, 3f, rotX = 0.22f)
    addBox(carbon, 0f, 0.23f, 2.24f, 1.75f, 0.026f, 0.16f, carbonCol, 3f, rotX = 0.36f)
    addBox(paint, 0f, 0.26f, 2.18f, 1.68f, 0.020f, 0.06f, acc, 1f, rotX = 0.42f)
    for (side in intArrayOf(-1, 1)) {
        addBox(paint, side * 0.36f, 0.18f, 2.44f, 0.36f, 0.024f, 0.17f, acc, 1f, rotX = 0.24f, rotZ = side * 0.05f)
        // Wing pillars from the nose.
        addBox(carbon, side * 0.12f, 0.22f, 2.49f, 0.035f, 0.22f, 0.12f, carbonCol, 3f)
    }

    // Rear wing main plane + supports.
    addBox(carbon, 0f, 0.99f, -2.40f, 1.42f, 0.045f, 0.36f, carbonCol, 3f, rotX = 0.13f)
    addBox(carbon, 0f, 0.78f, -2.38f, 0.06f, 0.46f, 0.22f, carbonCol, 3f)
    addBox(carbon, 0f, 0.46f, -2.30f, 0.07f, 0.06f, 0.36f, carbonCol, 3f)
    // Rear wing swan-neck pylons.
    for (side in intArrayOf(-1, 1)) {
        addBox(carbon, side * 0.14f, 0.86f, -2.34f, 0.035f, 0.30f, 0.10f, carbonCol, 3f, rotX = -0.16f)
    }

    // Halo: central pylon and curved titanium ring around the cockpit.
    addBox(carbon, 0f, 0.77f, 0.36f, 0.055f, 0.28f, 0.10f, carbonCol, 3f, rotX = 0.24f)
    val haloPts = arrayOf(
        V3(0f, 0.69f, 0.42f),
        V3(0f, 0.90f, 0.43f),
        V3(0f, 0.985f, 0.30f),
        V3(-0.22f, 1.005f, 0.16f),
        V3(-0.34f, 1.01f, -0.12f),
        V3(-0.34f, 1.0f, -0.48f),
        V3(-0.20f, 0.89f, -0.58f)
    )
    for (i in 0 until haloPts.size - 1) {
        addRod(carbon, haloPts[i], haloPts[i + 1], 0.036f, carbonCol, sides = 8, uvScale = 2f, caps = true)
        val m0 = V3(-haloPts[i].x, haloPts[i].y, haloPts[i].z)
        val m1 = V3(-haloPts[i + 1].x, haloPts[i + 1].y, haloPts[i + 1].z)
        addRod(carbon, m0, m1, 0.036f, carbonCol, sides = 8, uvScale = 2f, caps = true)
    }

    // Suspension wishbones, pushrods and track rods to all four uprights.
    for (side in intArrayOf(-1, 1)) {
        for (axle in intArrayOf(-1, 1)) {
            val wz = axle * 1.75f
            val hubX = side * 0.72f
            val hubY = 0.36f
            addRod(carbon, V3(side * 0.25f, 0.50f, wz + axle * 0.40f), V3(hubX, hubY + 0.11f, wz), 0.021f, carbonCol, 6, 2f, false)
            addRod(carbon, V3(side * 0.25f, 0.50f, wz - axle * 0.40f), V3(hubX, hubY + 0.11f, wz), 0.021f, carbonCol, 6, 2f, false)
            addRod(carbon, V3(side * 0.27f, 0.19f, wz + axle * 0.42f), V3(hubX, hubY - 0.11f, wz), 0.022f, carbonCol, 6, 2f, false)
            addRod(carbon, V3(side * 0.27f, 0.19f, wz - axle * 0.42f), V3(hubX, hubY - 0.11f, wz), 0.022f, carbonCol, 6, 2f, false)
            addRod(carbon, V3(side * 0.31f, 0.34f, wz + axle * 0.45f), V3(hubX, hubY - 0.02f, wz), 0.018f, carbonCol, 6, 2f, false)
            // Brake duct / upright housing inside the wheel.
            addRod(carbon, V3(side * 0.57f, hubY, wz), V3(side * 0.72f, hubY, wz), 0.175f, carbonCol, 14, 2.5f, true)
            addBox(carbon, side * 0.60f, 0.43f, wz + axle * 0.10f, 0.12f, 0.12f, 0.20f, carbonCol, 3f, rotZ = side * 0.25f)
        }
    }

    // Exhaust tail pipe and rain light housing.
    addRod(carbon, V3(0f, 0.43f, -2.30f), V3(0f, 0.45f, -2.55f), 0.062f, carbonCol, 12, 2f, true)
    addBox(carbon, 0f, 0.50f, -2.36f, 0.13f, 0.13f, 0.05f, carbonCol, 2f)
    // Emissive rear rain light (drawn with red emissive uniform).
    addBox(emissive, 0f, 0.50f, -2.395f, 0.085f, 0.085f, 0.03f, C3.WHITE, 1f)

    // Driver helmet with glossy dark visor band.
    addEllipsoid(helmet, 0f, 0.815f, -0.15f, 0.175f, 0.185f, 0.205f, acc, 10, 18, 1f)
    addEllipsoid(helmet, 0f, 0.845f, 0.005f, 0.145f, 0.062f, 0.095f, C3(0.025f, 0.055f, 0.10f), 7, 14, 1f)
    addBox(helmet, 0f, 0.925f, -0.15f, 0.06f, 0.035f, 0.26f, main, 1f)

    // DRS flap mesh is built around its hinge at local origin; renderer rotates it.
    addBox(flap, 0f, 0f, -0.13f, 1.34f, 0.030f, 0.25f, acc, 1f)
    addBox(flap, 0f, 0.025f, -0.025f, 1.36f, 0.020f, 0.05f, sec, 1f)

    return CarMeshes(
        paint = paint.toGpuMesh(),
        carbon = carbon.toGpuMesh(),
        helmet = helmet.toGpuMesh(),
        emissive = emissive.toGpuMesh(),
        drsFlap = flap.toGpuMesh()
    )
}

fun buildCarAssets(): CarAssets {
    val cars = Array(LIVERIES.size) { buildCarMeshes(LIVERIES[it]) }
    val wheels = Array(3) { buildWheelMeshes(it) }
    return CarAssets(cars, wheels)
}
