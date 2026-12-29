package com.example.rusthello

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GlbPrimitive(
    val positions: FloatArray,
    val normals: FloatArray,
    val indices: IntArray,
    val material: Int
)

class GlbMesh(val primitives: List<GlbPrimitive>)

class GlbMaterial(
    val name: String,
    val baseColor: FloatArray,
    val metallic: Float,
    val roughness: Float,
    val emissive: FloatArray
)

class GlbNode(
    val name: String,
    val mesh: Int,
    val translation: FloatArray,
    val rotation: FloatArray,
    val extras: JSONObject?
) {
    fun extraString(key: String): String? = if (extras?.has(key) == true) extras.optString(key).takeIf { it.isNotEmpty() && it != "null" } else null
    fun extraFloat(key: String, def: Float): Float = extras?.optDouble(key, def.toDouble())?.toFloat() ?: def
    fun extraInt(key: String, def: Int): Int = extras?.optInt(key, def) ?: def
}

class GlbModel(
    val nodes: List<GlbNode>,
    val meshes: List<GlbMesh>,
    val materials: List<GlbMaterial>,
    val animations: List<String>
) {
    fun nodesOfKind(kind: String): List<GlbNode> = nodes.filter { it.extraString("kind") == kind }
    fun node(name: String): GlbNode? = nodes.firstOrNull { it.name == name }
}

object ModelLoader {
    fun loadGlb(assets: AssetManager, path: String): GlbModel? {
        return try {
            val bytes = assets.open(path).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    out.write(buf, 0, r)
                }
                out.toByteArray()
            }
            parseGlb(bytes)
        } catch (e: Throwable) {
            android.util.Log.e("RustCoreGP", "Failed loading $path: ${e.message}")
            null
        }
    }

    fun parseGlb(data: ByteArray): GlbModel {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        require(bb.int == 0x46546C67) { "not glb" }
        require(bb.int == 2) { "glb version" }
        bb.int // total length
        val jsonLen = bb.int
        require(bb.int == 0x4E4F534A) { "missing json" }
        val jsonBytes = ByteArray(jsonLen); bb.get(jsonBytes)
        val binLen = bb.int
        require(bb.int == 0x004E4942) { "missing bin" }
        val binStart = bb.position()
        val doc = JSONObject(String(jsonBytes, Charsets.UTF_8))

        val materials = ArrayList<GlbMaterial>()
        val matsArr = doc.optJSONArray("materials")
        if (matsArr != null) {
            for (i in 0 until matsArr.length()) {
                val m = matsArr.getJSONObject(i)
                val pbr = m.optJSONObject("pbrMetallicRoughness")
                val base = floatArrayOf(1f, 1f, 1f, 1f)
                if (pbr != null) {
                    pbr.optJSONArray("baseColorFactor")?.let { a -> for (k in 0 until minOf(4, a.length())) base[k] = a.getDouble(k).toFloat() }
                }
                val metallic = pbr?.optDouble("metallicFactor", 1.0)?.toFloat() ?: 1f
                val rough = pbr?.optDouble("roughnessFactor", 1.0)?.toFloat() ?: 1f
                val em = floatArrayOf(0f, 0f, 0f)
                m.optJSONArray("emissiveFactor")?.let { a -> for (k in 0 until minOf(3, a.length())) em[k] = a.getDouble(k).toFloat() }
                materials.add(GlbMaterial(m.optString("name", "mat$i"), base, metallic, rough, em))
            }
        }
        if (materials.isEmpty()) materials.add(GlbMaterial("default", floatArrayOf(0.8f, 0.8f, 0.8f, 1f), 0.1f, 0.6f, floatArrayOf(0f, 0f, 0f)))

        val accessors = doc.optJSONArray("accessors")
        val views = doc.optJSONArray("bufferViews")
        fun floats(accIdx: Int): FloatArray {
            val acc = accessors!!.getJSONObject(accIdx)
            val view = views!!.getJSONObject(acc.getInt("bufferView"))
            val comps = when (acc.getString("type")) { "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; "VEC4" -> 4; else -> 4 }
            val count = acc.getInt("count")
            val stride = view.optInt("byteStride", comps * 4)
            val base = binStart + view.optInt("byteOffset", 0) + acc.optInt("byteOffset", 0)
            val out = FloatArray(count * comps)
            val fb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                val off = base + i * stride
                for (c in 0 until comps) out[i * comps + c] = fb.getFloat(off + c * 4)
            }
            return out
        }
        fun indices(accIdx: Int): IntArray {
            val acc = accessors!!.getJSONObject(accIdx)
            val view = views!!.getJSONObject(acc.getInt("bufferView"))
            val count = acc.getInt("count")
            val ct = acc.getInt("componentType")
            val sz = when (ct) { 5121 -> 1; 5123 -> 2; else -> 4 }
            val stride = view.optInt("byteStride", sz)
            val base = binStart + view.optInt("byteOffset", 0) + acc.optInt("byteOffset", 0)
            val out = IntArray(count)
            val fb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                val off = base + i * stride
                out[i] = when (ct) {
                    5121 -> fb.get(off).toInt() and 0xFF
                    5123 -> fb.getShort(off).toInt() and 0xFFFF
                    else -> fb.getInt(off)
                }
            }
            return out
        }

        val meshes = ArrayList<GlbMesh>()
        doc.optJSONArray("meshes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                val prims = ArrayList<GlbPrimitive>()
                m.optJSONArray("primitives")?.let { parr ->
                    for (j in 0 until parr.length()) {
                        val p = parr.getJSONObject(j)
                        val attrs = p.getJSONObject("attributes")
                        val pos = floats(attrs.getInt("POSITION"))
                        val nrm = if (attrs.has("NORMAL")) floats(attrs.getInt("NORMAL")) else {
                            FloatArray(pos.size) { idx -> if (idx % 3 == 1) 1f else 0f }
                        }
                        val idxArr = if (p.has("indices")) indices(p.getInt("indices")) else IntArray(pos.size / 3) { it }
                        prims.add(GlbPrimitive(pos, nrm, idxArr, p.optInt("material", 0).coerceIn(0, materials.size - 1)))
                    }
                }
                meshes.add(GlbMesh(prims))
            }
        }

        val nodes = ArrayList<GlbNode>()
        doc.optJSONArray("nodes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val n = arr.getJSONObject(i)
                val tr = floatArrayOf(0f, 0f, 0f)
                n.optJSONArray("translation")?.let { a -> for (k in 0 until minOf(3, a.length())) tr[k] = a.getDouble(k).toFloat() }
                val rot = floatArrayOf(0f, 0f, 0f, 1f)
                n.optJSONArray("rotation")?.let { a -> for (k in 0 until minOf(4, a.length())) rot[k] = a.getDouble(k).toFloat() }
                nodes.add(GlbNode(n.optString("name", "node$i"), n.optInt("mesh", -1), tr, rot, n.optJSONObject("extras")))
            }
        }
        val anims = ArrayList<String>()
        doc.optJSONArray("animations")?.let { arr ->
            for (i in 0 until arr.length()) anims.add(arr.getJSONObject(i).optString("name", "anim$i"))
        }
        return GlbModel(nodes, meshes, materials, anims)
    }

    /** Decode a 2048x2048 PNG asset, downsampling per GPU memory budget. */
    fun loadBitmap(assets: AssetManager, path: String, maxSize: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options()
            opts.inSampleSize = when {
                maxSize <= 512 -> 4
                maxSize <= 1024 -> 2
                else -> 1
            }
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888
            val bmp = assets.open(path).use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            if (bmp.width > maxSize || bmp.height > maxSize) {
                val scaled = Bitmap.createScaledBitmap(bmp, maxSize, maxSize, true)
                if (scaled !== bmp) bmp.recycle()
                scaled
            } else bmp
        } catch (e: Throwable) {
            android.util.Log.e("RustCoreGP", "Failed decoding texture $path: ${e.message}")
            null
        }
    }
}
