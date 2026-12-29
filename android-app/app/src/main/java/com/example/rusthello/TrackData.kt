package com.example.rusthello

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** Parsed extended geometry_flat() from rust-core/src/track.rs (32-float header + 6*n floats). */
class TrackData(flat: FloatArray) {
    val n: Int
    val totalLen: Float
    val halfWidth: Float
    val kerbWidth: Float
    val runoffWidth: Float
    val sector1: Float
    val sector2: Float
    val pitEntry: Float
    val pitExit: Float
    val drsDetect0: Float; val drsStart0: Float; val drsEnd0: Float
    val drsDetect1: Float; val drsStart1: Float; val drsEnd1: Float
    val circuitId: Int
    val tunnelStart: Float; val tunnelEnd: Float
    val pitBox: Float
    val crossover: Float
    val maxBank: Float
    val baseLaps: Int
    val pitSpeed: Float
    val elevMin: Float; val elevMax: Float
    val timeOfDay: Int
    val banked: Boolean; val night: Boolean
    val defaultRain: Float; val gripBase: Float; val hasTunnel: Boolean
    val px: FloatArray; val py: FloatArray; val elev: FloatArray; val bank: FloatArray
    val racing: FloatArray; val kerb: FloatArray
    val centerX: Float; val centerZ: Float

    init {
        if (flat.size < 32) {
            n = 0; totalLen = 1000f; halfWidth = 7f; kerbWidth = 1.2f; runoffWidth = 10f
            sector1 = 333f; sector2 = 666f; pitEntry = 905f; pitExit = 82f; pitBox = 942f
            drsDetect0 = 0f; drsStart0 = 0f; drsEnd0 = 0f; drsDetect1 = 0f; drsStart1 = 0f; drsEnd1 = 0f
            circuitId = 0; tunnelStart = 0f; tunnelEnd = 0f; crossover = -1f; maxBank = 0f
            baseLaps = 52; pitSpeed = 80f; elevMin = 0f; elevMax = 0f; timeOfDay = 0
            banked = false; night = false; defaultRain = 0f; gripBase = 1f; hasTunnel = false
            px = FloatArray(0); py = FloatArray(0); elev = FloatArray(0); bank = FloatArray(0)
            racing = FloatArray(0); kerb = FloatArray(0); centerX = 0f; centerZ = 0f
        } else {
            n = flat[0].toInt().coerceAtLeast(2)
            totalLen = flat[1]; halfWidth = flat[2]; kerbWidth = flat[3]; runoffWidth = flat[4]
            sector1 = flat[5]; sector2 = flat[6]; pitEntry = flat[7]; pitExit = flat[8]
            drsDetect0 = flat[9]; drsStart0 = flat[10]; drsEnd0 = flat[11]
            drsDetect1 = flat[12]; drsStart1 = flat[13]; drsEnd1 = flat[14]
            circuitId = flat[15].toInt()
            tunnelStart = flat[16]; tunnelEnd = flat[17]; pitBox = flat[18]; crossover = flat[19]; maxBank = flat[20]
            baseLaps = flat[21].toInt(); pitSpeed = flat[22]; elevMin = flat[23]; elevMax = flat[24]
            timeOfDay = flat[25].toInt(); banked = flat[26] > 0.5f; night = flat[27] > 0.5f
            defaultRain = flat[28]; gripBase = flat[29]; hasTunnel = flat[30] > 0.5f
            px = FloatArray(n); py = FloatArray(n); elev = FloatArray(n); bank = FloatArray(n)
            racing = FloatArray(n); kerb = FloatArray(n)
            var o = 32
            for (i in 0 until n) { px[i] = flat[o]; py[i] = flat[o + 1]; o += 2 }
            System.arraycopy(flat, o, elev, 0, n); o += n
            System.arraycopy(flat, o, bank, 0, n); o += n
            System.arraycopy(flat, o, racing, 0, n); o += n
            System.arraycopy(flat, o, kerb, 0, n)
            var sx = 0f; var sz = 0f
            for (i in 0 until n) { sx += px[i]; sz += py[i] }
            centerX = sx / n
            centerZ = -(sz / n)
        }
    }

    fun sample(sIn: Float, out: FloatArray) {
        if (n < 2) { for (i in 0 until 10) out[i] = 0f; out[2] = 1f; return }
        val s = ((sIn % totalLen) + totalLen) % totalLen
        val f = s / totalLen * n
        val i0 = floor(f).toInt() % n
        val i1 = (i0 + 1) % n
        val t = f - floor(f)
        val iPrev = (i0 + n - 1) % n
        val tx = px[i1] - px[iPrev]; val ty = py[i1] - py[iPrev]
        val tl = sqrt(tx * tx + ty * ty).coerceAtLeast(1e-5f)
        val ntx = tx / tl; val nty = ty / tl
        out[0] = px[i0] + (px[i1] - px[i0]) * t
        out[1] = py[i0] + (py[i1] - py[i0]) * t
        out[2] = ntx; out[3] = nty
        out[4] = -nty; out[5] = ntx
        out[6] = elev[i0] + (elev[i1] - elev[i0]) * t
        out[7] = bank[i0] + (bank[i1] - bank[i0]) * t
        out[8] = racing[i0] + (racing[i1] - racing[i0]) * t
        out[9] = kerb[i0] + (kerb[i1] - kerb[i0]) * t
    }

    /** World-space point on the track. World mapping is X=rustX, Y=up, Z=-rustY (right-handed). */
    fun worldAt(sIn: Float, lat: Float, height: Float, out: FloatArray) {
        sample(sIn, tmp)
        val rx = tmp[0] + tmp[4] * lat
        val ry = tmp[1] + tmp[5] * lat
        out[0] = rx
        out[1] = tmp[6] + lat * sin(tmp[7]) + height
        out[2] = -ry
        out[3] = tmp[2]        // tangent world X
        out[4] = -tmp[3]       // tangent world Z
        out[5] = tmp[4]        // lateral right world X
        out[6] = -tmp[5]       // lateral right world Z
        out[7] = tmp[6]        // elevation
        out[8] = tmp[7]        // banking
        out[9] = tmp[8]        // racing offset
    }

    fun racingOffsetAt(s: Float): Float {
        sample(s, tmp); return tmp[8]
    }

    fun barrierLat(): Float = halfWidth + kerbWidth + runoffWidth

    /** Position helper for GLB prop extras: lateral offset is world-right normal. */
    fun propWorld(sFrac: Float, lat: Float, out: FloatArray) {
        worldAt(sFrac * totalLen, lat, 0f, out)
    }

    private val tmp = FloatArray(10)

    companion object {
        val EMPTY = TrackData(FloatArray(0))
    }
}
