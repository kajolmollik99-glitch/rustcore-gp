package com.example.rusthello

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Procedurally generated PBR material set. No binary assets are shipped:
 * every map is built on-device once and cached across EGL context recreations.
 *
 * Each layer has a 1024x1024 mipmapped albedo + tangent-space normal/roughness map
 * (roughness packed in alpha), except the 128x128 diagonal carbon weave.
 */
class TextureAtlas {
    class Layer(val name: String, val size: Int, val albedo: ByteArray, val normalRough: ByteArray) {
        var albedoTex = 0
        var normalRoughTex = 0
    }

    val asphalt = buildAsphalt()
    val gravel = buildGravel()
    val grass = buildGrass()
    val kerb = buildKerb()
    val carbon = buildCarbon()

    private val layers = arrayOf(asphalt, gravel, grass, kerb, carbon)

    fun upload(anisotropy: Float, hasAnisoExt: Boolean, maxSupportedAniso: Float) {
        val aniso = if (hasAnisoExt) min(anisotropy, maxSupportedAniso) else 1f
        // One reused staging buffer avoids 4 MB of native allocations per texture.
        val direct = ByteBuffer.allocateDirect(BIG * BIG * 4).order(ByteOrder.nativeOrder())
        for (layer in layers) {
            layer.albedoTex = uploadOne(layer, layer.albedo, direct, aniso, hasAnisoExt)
            layer.normalRoughTex = uploadOne(layer, layer.normalRough, direct, aniso, hasAnisoExt)
        }
    }

    private fun uploadOne(
        layer: Layer,
        bytes: ByteArray,
        direct: ByteBuffer,
        aniso: Float,
        hasAnisoExt: Boolean
    ): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        direct.position(0)
        direct.put(bytes)
        direct.position(0)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA8,
            layer.size,
            layer.size,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            direct
        )
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        if (hasAnisoExt && aniso > 1f) {
            GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY_EXT, aniso)
        }
        return id
    }

    fun release() {
        for (layer in layers) {
            if (layer.albedoTex != 0 || layer.normalRoughTex != 0) {
                val ids = intArrayOf(layer.albedoTex, layer.normalRoughTex)
                GLES30.glDeleteTextures(2, ids, 0)
                layer.albedoTex = 0
                layer.normalRoughTex = 0
            }
        }
    }

    companion object {
        private const val BIG = 1024
        private const val CARBON_SIZE = 128
        const val GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE
        const val GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FF

        // --------------------------------------------------------------
        // Material generators
        // --------------------------------------------------------------

        private fun buildAsphalt(): Layer {
            val s = BIG
            val n = s * s
            val height = FloatArray(n)
            val albedo = ByteArray(n * 3)
            val rough = ByteArray(n)
            for (y in 0 until s) {
                val v = y / s.toFloat()
                for (x in 0 until s) {
                    val u = x / s.toFloat()
                    val rnd = hash01(x, y)
                    // Fine mineral aggregate + low-frequency patchiness.
                    val agg = 0.50f * valNoise(u * 128f, v * 128f, 128) +
                        0.28f * valNoise(u * 256f, v * 256f, 256) +
                        0.22f * rnd
                    // Seams: longitudinal joint + occasional transverse paving seam.
                    val seamV = smoothSeam(v * 2f)
                    val seamU = smoothSeam(u * 2f + 0.25f)
                    val seam = max(seamV, seamU * 0.75f)
                    // Wide darker rubbered racing line in the centre of the road width.
                    val band = gauss((u - 0.5f) / 0.19f) * (0.82f + 0.18f * valNoise(u * 12f, v * 12f, 12))
                    val crack = if (ridge(u * 16f, v * 16f, 16) > 0.923f) 1f else 0f
                    var h = agg - 0.46f * seam - 0.18f * crack - 0.06f * band
                    h = h.coerceIn(0f, 1f)
                    height[y * s + x] = h

                    var base = 34f + 30f * agg + 15f * rnd
                    if (rnd > 0.935f) base += 30f + 28f * hash01(x + 17, y + 71)
                    if (rnd < 0.055f) base -= 14f
                    base *= (1f - 0.48f * band) * (1f - 0.36f * seam) * (1f - 0.30f * crack)
                    val i = (y * s + x) * 3
                    val cool = 0.95f + 0.10f * hash01(x + 5, y + 3)
                    albedo[i] = (base * cool).toInt().coerceIn(0, 255).toByte()
                    albedo[i + 1] = base.toInt().coerceIn(0, 255).toByte()
                    albedo[i + 2] = (base * 1.04f).toInt().coerceIn(0, 255).toByte()
                    val r = (0.88f - 0.20f * band + (rnd - 0.5f) * 0.10f + 0.14f * seam)
                        .coerceIn(0.32f, 0.98f)
                    rough[y * s + x] = (r * 255f).toInt().coerceIn(0, 255).toByte()
                }
            }
            return finish("asphalt", s, height, albedo, rough, 2.6f)
        }

        private fun buildGravel(): Layer {
            val s = BIG
            val n = s * s
            val height = FloatArray(n)
            val albedo = ByteArray(n * 3)
            val rough = ByteArray(n)
            val cells = 32 // divides the 1024 tile so pebbles wrap seamlessly
            val cellSize = s / cells
            for (y in 0 until s) {
                val v = y / s.toFloat()
                for (x in 0 until s) {
                    val cx = x / cellSize
                    val cy = y / cellSize
                    var best = Float.MAX_VALUE
                    var second = Float.MAX_VALUE
                    var bestCell = 0
                    for (oy in -1..1) {
                        for (ox in -1..1) {
                            val gx = ((cx + ox) % cells + cells) % cells
                            val gy = ((cy + oy) % cells + cells) % cells
                            val jx = hash01(gx * 3 + 11, gy * 7 + 5)
                            val jy = hash01(gx * 13 + 3, gy * 17 + 9)
                            val px = (cx + ox + 0.15f + 0.7f * jx) * cellSize
                            val py = (cy + oy + 0.15f + 0.7f * jy) * cellSize
                            val dx = x - px
                            val dy = y - py
                            val d = dx * dx + dy * dy
                            if (d < best) {
                                second = best
                                best = d
                                bestCell = gx + gy * 31
                            } else if (d < second) {
                                second = d
                            }
                        }
                    }
                    val dist = sqrt(best) / cellSize
                    val secondDist = if (second == Float.MAX_VALUE) dist * 2f else sqrt(second) / cellSize
                    val edge = secondDist - dist
                    val pebble = (1f - dist * 1.55f).coerceIn(0f, 1f)
                    val crevice = (1f - (edge * 6f).coerceIn(0f, 1f))
                    val dome = sqrt((1f - (dist * 1.35f).coerceIn(0f, 1f)).coerceAtLeast(0f))
                    val h = (dome * 0.86f - crevice * 0.45f + 0.12f * valNoise(x / 1024f * 256f, y / 1024f * 256f, 256))
                        .coerceIn(0f, 1f)
                    height[y * s + x] = h
                    val tone = hash01(bestCell * 5 + 1, 23)
                    val warm = hash01(bestCell * 7 + 3, 41)
                    val spec = if (hash01(x, y) > 0.92f) 26f else 0f
                    val shade = crevice * 0.65f + (1f - pebble) * 0.20f
                    var r = (122f + 68f * tone + 24f * warm) * (1f - shade) + spec
                    var g = (108f + 58f * tone + 16f * warm) * (1f - shade) + spec * 0.92f
                    var b = (84f + 44f * tone + 8f * warm) * (1f - shade) + spec * 0.80f
                    if (warm > 0.85f) {
                        r += 14f
                        g -= 8f
                    }
                    val i = (y * s + x) * 3
                    albedo[i] = r.toInt().coerceIn(0, 255).toByte()
                    albedo[i + 1] = g.toInt().coerceIn(0, 255).toByte()
                    albedo[i + 2] = b.toInt().coerceIn(0, 255).toByte()
                    val ro = (0.94f - 0.10f * dome + 0.06f * crevice).coerceIn(0.76f, 0.99f)
                    rough[y * s + x] = (ro * 255f).toInt().coerceIn(0, 255).toByte()
                }
            }
            return finish("gravel", s, height, albedo, rough, 3.4f)
        }

        private fun buildGrass(): Layer {
            val s = BIG
            val n = s * s
            val height = FloatArray(n)
            val albedo = ByteArray(n * 3)
            val rough = ByteArray(n)
            for (y in 0 until s) {
                val v = y / s.toFloat()
                for (x in 0 until s) {
                    val u = x / s.toFloat()
                    // Mowed lanes across the tile, each with slightly different cut shade.
                    val lane = (u * 4f)
                    val laneId = floor(lane).toInt() and 3
                    val laneShade = if ((laneId and 1) == 0) 1.0f else 0.86f
                    val edge = smoothSeam(u * 4f)
                    val fine = valNoise(u * 256f, v * 256f, 256)
                    val blades = valNoise(u * 256f, v * 64f, 256)
                    val clump = valNoise(u * 32f, v * 32f, 32)
                    val patch = valNoise(u * 8f, v * 8f, 8)
                    val h = (0.50f * fine + 0.30f * blades + 0.20f * clump - 0.16f * edge).coerceIn(0f, 1f)
                    height[y * s + x] = h
                    val rnd = hash01(x, y)
                    val dry = (patch - 0.45f).coerceAtLeast(0f) * 1.4f
                    var r = (26f + 24f * h + 28f * dry) * laneShade
                    var g = (62f + 44f * h - 15f * dry + 10f * clump) * laneShade
                    var b = (24f + 15f * h) * laneShade
                    if (rnd > 0.975f) {
                        r += 22f
                        g += 28f
                    }
                    if (rnd < 0.035f) {
                        r *= 0.55f
                        g *= 0.55f
                        b *= 0.55f
                    }
                    val i = (y * s + x) * 3
                    albedo[i] = r.toInt().coerceIn(0, 255).toByte()
                    albedo[i + 1] = g.toInt().coerceIn(0, 255).toByte()
                    albedo[i + 2] = b.toInt().coerceIn(0, 255).toByte()
                    val ro = (0.90f + 0.07f * rnd - 0.10f * clump).coerceIn(0.74f, 0.98f)
                    rough[y * s + x] = (ro * 255f).toInt().coerceIn(0, 255).toByte()
                }
            }
            return finish("grass", s, height, albedo, rough, 2.2f)
        }

        private fun buildKerb(): Layer {
            val s = BIG
            val n = s * s
            val height = FloatArray(n)
            val albedo = ByteArray(n * 3)
            val rough = ByteArray(n)
            for (y in 0 until s) {
                val v = y / s.toFloat()
                for (x in 0 until s) {
                    val u = x / s.toFloat()
                    // Red/white blocks alternate along the kerb length (v axis).
                    val red = ((v * 2f).toInt() and 1) == 0
                    val seam = smoothSeam(v * 2f) * 0.7f + smoothSeam(u * 4f) * 0.3f
                    val scuff = valNoise(u * 32f, v * 64f, 32)
                    val scratch = ridge(u * 64f, v * 16f, 64)
                    val tireNoise = valNoise(u * 16f, v * 32f, 16)
                    val tireMark = if (tireNoise > 0.61f) {
                        (tireNoise - 0.61f) * 2.4f
                    } else 0f
                    val worn = (scuff * 0.55f + tireMark.coerceIn(0f, 0.8f) * 0.75f).coerceIn(0f, 0.85f)
                    val chip = if (hash01(x, y) > 0.982f) 1f else 0f
                    val h = (0.45f + 0.25f * valNoise(u * 128f, v * 128f, 128) +
                        0.16f * scratch - 0.35f * seam - 0.22f * chip).coerceIn(0f, 1f)
                    height[y * s + x] = h
                    var r = if (red) 196f else 224f
                    var g = if (red) 18f else 222f
                    var b = if (red) 14f else 216f
                    // Scuffs fade towards dirty grey concrete/paint.
                    r = r * (1f - worn) + 118f * worn
                    g = g * (1f - worn) + 111f * worn
                    b = b * (1f - worn) + 102f * worn
                    r *= (1f - 0.42f * seam) * (1f - 0.22f * chip)
                    g *= (1f - 0.42f * seam) * (1f - 0.22f * chip)
                    b *= (1f - 0.42f * seam) * (1f - 0.22f * chip)
                    val grain = (hash01(x + 9, y + 2) - 0.5f) * 16f
                    val i = (y * s + x) * 3
                    albedo[i] = (r + grain).toInt().coerceIn(0, 255).toByte()
                    albedo[i + 1] = (g + grain).toInt().coerceIn(0, 255).toByte()
                    albedo[i + 2] = (b + grain).toInt().coerceIn(0, 255).toByte()
                    val ro = (0.66f + 0.24f * worn + 0.08f * scuff + 0.10f * seam)
                        .coerceIn(0.42f, 0.96f)
                    rough[y * s + x] = (ro * 255f).toInt().coerceIn(0, 255).toByte()
                }
            }
            return finish("kerb", s, height, albedo, rough, 2.8f)
        }

        private fun buildCarbon(): Layer {
            val s = CARBON_SIZE
            val n = s * s
            val height = FloatArray(n)
            val albedo = ByteArray(n * 3)
            val rough = ByteArray(n)
            for (y in 0 until s) {
                for (x in 0 until s) {
                    // 45-degree 2x2 twill weave using diagonals (a,b) in 4 px tows.
                    val a = ((x + y) and 127) / 4
                    val b = ((x - y + 128) and 127) / 4
                    val warp = ((a + b) and 1) == 0
                    val sub = if (warp) ((x + y) and 3) / 3f else ((x - y + 128) and 3) / 3f
                    val tow = sin(sub * PI).toFloat().pow(0.7f)
                    val fiber = 0.86f + 0.14f * sin((if (warp) x + y else x - y) * 0.55f)
                    val h = (0.25f + 0.55f * tow * fiber).coerceIn(0f, 1f)
                    height[y * s + x] = h
                    val base = if (warp) 28f else 46f
                    val sheen = (14f * tow + 10f * fiber)
                    val grain = (hash01(x, y) - 0.5f) * 6f
                    val r = base + sheen + grain
                    val g = base + 1f + sheen + grain
                    val bl = base + 4f + sheen + grain
                    val i = (y * s + x) * 3
                    albedo[i] = r.toInt().coerceIn(0, 255).toByte()
                    albedo[i + 1] = g.toInt().coerceIn(0, 255).toByte()
                    albedo[i + 2] = bl.toInt().coerceIn(0, 255).toByte()
                    val ro = (0.34f + 0.16f * (1f - tow) + 0.05f * (1f - fiber)).coerceIn(0.24f, 0.62f)
                    rough[y * s + x] = (ro * 255f).toInt().coerceIn(0, 255).toByte()
                }
            }
            return finish("carbon", s, height, albedo, rough, 4.2f)
        }

        private fun finish(name: String, size: Int, height: FloatArray, albedo: ByteArray, rough: ByteArray, strength: Float): Layer {
            val n = size * size
            val normalRough = ByteArray(n * 4)
            val mask = size - 1
            for (y in 0 until size) {
                val yu = (y - 1) and mask
                val yd = (y + 1) and mask
                for (x in 0 until size) {
                    val xl = (x - 1) and mask
                    val xr = (x + 1) and mask
                    val dx = (height[y * size + xr] - height[y * size + xl]) * strength
                    val dy = (height[yu * size + x] - height[yd * size + x]) * strength
                    var nx = -dx
                    var ny = dy
                    var nz = 1f
                    val inv = 1f / sqrt(nx * nx + ny * ny + nz * nz)
                    nx *= inv
                    ny *= inv
                    nz *= inv
                    val ni = (y * size + x) * 4
                    normalRough[ni] = ((nx * 0.5f + 0.5f) * 255f).toInt().coerceIn(0, 255).toByte()
                    normalRough[ni + 1] = ((ny * 0.5f + 0.5f) * 255f).toInt().coerceIn(0, 255).toByte()
                    normalRough[ni + 2] = ((nz * 0.5f + 0.5f) * 255f).toInt().coerceIn(0, 255).toByte()
                    normalRough[ni + 3] = rough[y * size + x]
                }
            }
            // Expand single-channel albedo to RGBA so the shader can sample it directly.
            val albedoRgba = ByteArray(n * 4)
            for (p in 0 until n) {
                val ai = p * 3
                val oi = p * 4
                albedoRgba[oi] = albedo[ai]
                albedoRgba[oi + 1] = albedo[ai + 1]
                albedoRgba[oi + 2] = albedo[ai + 2]
                albedoRgba[oi + 3] = 255.toByte()
            }
            return Layer(name, size, albedoRgba, normalRough)
        }

        // --------------------------------------------------------------
        // Deterministic tiling noise helpers
        // --------------------------------------------------------------

        private fun hashInt(x: Int, y: Int): Int {
            var h = x * 374761393 + y * 668265263
            h = (h xor (h ushr 13)) * 1274126177
            return h xor (h ushr 16)
        }

        private fun hash01(x: Int, y: Int): Float = (hashInt(x, y) and 0xFFFFFF) / 16777216f

        /** Value noise whose lattice wraps on a power-of-two period. */
        private fun valNoise(fx: Float, fy: Float, period: Int): Float {
            val p = if (period <= 0) 1 else Integer.highestOneBit(period)
            val mask = p - 1
            val ix = floor(fx).toInt()
            val iy = floor(fy).toInt()
            val tx0 = fx - ix
            val ty0 = fy - iy
            val tx = tx0 * tx0 * (3f - 2f * tx0)
            val ty = ty0 * ty0 * (3f - 2f * ty0)
            val x0 = ix and mask
            val y0 = iy and mask
            val x1 = (x0 + 1) and mask
            val y1 = (y0 + 1) and mask
            val a = hash01(x0, y0)
            val b = hash01(x1, y0)
            val c = hash01(x0, y1)
            val d = hash01(x1, y1)
            val top = a + (b - a) * tx
            val bot = c + (d - c) * tx
            return top + (bot - top) * ty
        }

        /** Ridged noise used for cracks/scratches. */
        private fun ridge(fx: Float, fy: Float, period: Int): Float {
            val p = if (period <= 0) 1 else Integer.highestOneBit(period)
            val mask = p - 1
            val ix = floor(fx).toInt()
            val iy = floor(fy).toInt()
            val tx0 = fx - ix
            val ty0 = fy - iy
            val tx = tx0 * tx0 * (3f - 2f * tx0)
            val ty = ty0 * ty0 * (3f - 2f * ty0)
            val x0 = ix and mask
            val y0 = iy and mask
            val x1 = (x0 + 1) and mask
            val y1 = (y0 + 1) and mask
            val a = 1f - abs(hash01(x0, y0) * 2f - 1f)
            val b = 1f - abs(hash01(x1, y0) * 2f - 1f)
            val c = 1f - abs(hash01(x0, y1) * 2f - 1f)
            val d = 1f - abs(hash01(x1, y1) * 2f - 1f)
            val top = a + (b - a) * tx
            val bot = c + (d - c) * tx
            return top + (bot - top) * ty
        }

        private fun gauss(x: Float): Float = kotlin.math.exp(-x * x * 2.2f)

        /** 1 at a seam, falling to 0 within a few pixels around integer coordinates. */
        private fun smoothSeam(v: Float): Float {
            val f = v - floor(v)
            val d = min(f, 1f - f)
            return (1f - (d / 0.035f)).coerceIn(0f, 1f)
        }
    }
}
