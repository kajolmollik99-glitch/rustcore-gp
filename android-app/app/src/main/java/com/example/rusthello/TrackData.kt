package com.example.rusthello

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Track geometry parsed from `nativeTrackGeometry()`.
 *
 * Layout:
 * [0]=n, [1]=total_len, [2]=half_width, [3]=kerb_width, [4]=runoff_width,
 * [5]=sector1_s, [6]=sector2_s, [7]=pit_entry_s, [8]=pit_exit_s,
 * [9..11]=DRS zone 0 (detect,start,end), [12..14]=DRS zone 1, [15]=reserved,
 * [16..16+2n] centerline x,y pairs, then n racing-line offsets, then n kerb flags.
 */
class TrackData(raw: FloatArray) {
    val n: Int = raw[0].toInt()
    val totalLen: Float = raw[1]
    val halfWidth: Float = raw[2]
    val kerbWidth: Float = raw[3]
    val runoffWidth: Float = raw[4]
    val sector1S: Float = raw[5]
    val sector2S: Float = raw[6]
    val pitEntryS: Float = raw[7]
    val pitExitS: Float = raw[8]
    val drsDetect = floatArrayOf(raw[9], raw[12])
    val drsStart = floatArrayOf(raw[10], raw[13])
    val drsEnd = floatArrayOf(raw[11], raw[14])

    val px = FloatArray(n)
    val py = FloatArray(n)
    val racing = FloatArray(n)
    val kerb = BooleanArray(n)

    init {
        val base = 16
        for (i in 0 until n) {
            px[i] = raw[base + i * 2]
            py[i] = raw[base + i * 2 + 1]
        }
        val raceBase = base + n * 2
        for (i in 0 until n) {
            racing[i] = raw[raceBase + i]
        }
        val kerbBase = raceBase + n
        for (i in 0 until n) {
            kerb[i] = raw[kerbBase + i] > 0.5f
        }
    }

    data class Pose(
        val x: Float,
        val y: Float,
        val tx: Float,
        val ty: Float,
        val nx: Float,
        val ny: Float
    )

    /** Interpolated centerline pose at arc-length [s]. */
    fun sample(s: Float): Pose {
        var u = s % totalLen
        if (u < 0f) u += totalLen
        val f = u / totalLen * n
        var i = floor(f).toInt()
        if (i >= n) i = n - 1
        if (i < 0) i = 0
        val j = (i + 1) % n
        val t = (f - floor(f)).coerceIn(0f, 1f)
        val x = px[i] + (px[j] - px[i]) * t
        val y = py[i] + (py[j] - py[i]) * t
        val dx = px[j] - px[i]
        val dy = py[j] - py[i]
        val l = hypot(dx, dy).coerceAtLeast(1e-4f)
        val tx = dx / l
        val ty = dy / l
        return Pose(x, y, tx, ty, -ty, tx)
    }

    fun racingOffsetAt(s: Float): Float {
        var u = s % totalLen
        if (u < 0f) u += totalLen
        val f = u / totalLen * n
        val i = floor(f).toInt().coerceIn(0, n - 1)
        val j = (i + 1) % n
        val t = f - floor(f)
        return racing[i] + (racing[j] - racing[i]) * t
    }
}
