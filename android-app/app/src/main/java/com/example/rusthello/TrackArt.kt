package com.example.rusthello

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pre-renders the vector circuit into one compact offscreen bitmap. The bitmap
 * is built once from the Rust-owned spline geometry and then blitted with a
 * single drawBitmap call per frame under the follow camera.
 */
class TrackArt(val data: TrackData) {
    val pixelsPerMeter = 3.0f
    val bitmap: Bitmap
    val left: Float
    val top: Float
    val right: Float
    val bottom: Float

    private val dst = RectF()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val centerPath = Path()

    init {
        val margin = data.halfWidth + data.kerbWidth + data.runoffWidth + 6f
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in 0 until data.n) {
            minX = min(minX, data.px[i])
            maxX = max(maxX, data.px[i])
            minY = min(minY, data.py[i])
            maxY = max(maxY, data.py[i])
        }
        left = minX - margin
        top = minY - margin
        val worldW = (maxX - minX) + margin * 2f
        val worldH = (maxY - minY) + margin * 2f
        val bmpW = ceil(worldW * pixelsPerMeter).toInt().coerceAtLeast(1)
        val bmpH = ceil(worldH * pixelsPerMeter).toInt().coerceAtLeast(1)
        right = left + bmpW / pixelsPerMeter
        bottom = top + bmpH / pixelsPerMeter
        dst.set(left, top, right, bottom)

        bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        c.drawColor(0xFF0C2317.toInt())
        c.save()
        c.scale(pixelsPerMeter, pixelsPerMeter)
        c.translate(-left, -top)
        drawScene(c)
        c.restore()
    }

    fun draw(canvas: Canvas) {
        canvas.drawBitmap(bitmap, null, dst, bitmapPaint)
    }

    private fun buildCenterPath() {
        centerPath.reset()
        centerPath.moveTo(data.px[0], data.py[0])
        for (i in 1 until data.n) {
            centerPath.lineTo(data.px[i], data.py[i])
        }
        centerPath.close()
    }

    private fun drawScene(c: Canvas) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        // Mowed-grass bands.
        var gx = left - 40f
        var stripe = 0
        while (gx < right + 40f) {
            fill.color = if (stripe % 2 == 0) 0xFF0C2317.toInt() else 0xFF102C1D.toInt()
            c.drawRect(gx, top - 40f, gx + 26f, bottom + 40f, fill)
            gx += 26f
            stripe++
        }

        buildCenterPath()
        val barrierLat = data.halfWidth + data.kerbWidth + data.runoffWidth

        // Outer barrier rim, gravel runoff and white track-limit edge.
        stroke.color = 0xFF4A525C.toInt()
        stroke.strokeWidth = 2f * (barrierLat + 0.9f)
        c.drawPath(centerPath, stroke)
        stroke.color = 0xFF8B7A5B.toInt()
        stroke.strokeWidth = 2f * barrierLat
        c.drawPath(centerPath, stroke)
        stroke.color = 0xFFE6EAEE.toInt()
        stroke.strokeWidth = 2f * (data.halfWidth + 0.35f)
        c.drawPath(centerPath, stroke)

        // Asphalt.
        stroke.color = 0xFF282D34.toInt()
        stroke.strokeWidth = 2f * data.halfWidth
        c.drawPath(centerPath, stroke)

        // Subtle rubbered racing line.
        val racingPath = Path()
        for (i in 0 until data.n) {
            val prev = (i + data.n - 1) % data.n
            val next = (i + 1) % data.n
            val dx = data.px[next] - data.px[prev]
            val dy = data.py[next] - data.py[prev]
            val l = hypot(dx, dy).coerceAtLeast(1e-4f)
            val nx = -dy / l
            val ny = dx / l
            val x = data.px[i] + nx * data.racing[i]
            val y = data.py[i] + ny * data.racing[i]
            if (i == 0) racingPath.moveTo(x, y) else racingPath.lineTo(x, y)
        }
        racingPath.close()
        stroke.color = 0xFF1D2127.toInt()
        stroke.strokeWidth = 0.85f
        c.drawPath(racingPath, stroke)
        stroke.color = 0x33FFFFFF
        stroke.strokeWidth = 0.16f
        c.drawPath(racingPath, stroke)

        drawKerbs(c, fill)
        drawMarkers(c, stroke, fill, text)
    }

    private fun drawKerbs(c: Canvas, fill: Paint) {
        val redPath = Path()
        val whitePath = Path()
        val latIn = data.halfWidth
        val latOut = data.halfWidth + data.kerbWidth
        for (i in 0 until data.n) {
            if (!data.kerb[i]) continue
            val j = (i + 1) % data.n
            val ax = data.px[i]
            val ay = data.py[i]
            val bx = data.px[j]
            val by = data.py[j]
            val dx = bx - ax
            val dy = by - ay
            val l = hypot(dx, dy).coerceAtLeast(1e-4f)
            val nx = -dy / l
            val ny = dx / l
            val sub = 3
            for (s in 0 until sub) {
                val t0 = s.toFloat() / sub
                val t1 = (s + 1).toFloat() / sub
                val p0x = ax + dx * t0
                val p0y = ay + dy * t0
                val p1x = ax + dx * t1
                val p1y = ay + dy * t1
                for (side in intArrayOf(-1, 1)) {
                    val path = if ((i * sub + s + (if (side < 0) 0 else 1)) % 2 == 0) redPath else whitePath
                    val a = latIn * side
                    val b = latOut * side
                    path.moveTo(p0x + nx * a, p0y + ny * a)
                    path.lineTo(p0x + nx * b, p0y + ny * b)
                    path.lineTo(p1x + nx * b, p1y + ny * b)
                    path.lineTo(p1x + nx * a, p1y + ny * a)
                    path.close()
                }
            }
        }
        fill.color = 0xFFE10600.toInt()
        c.drawPath(redPath, fill)
        fill.color = 0xFFF2F4F7.toInt()
        c.drawPath(whitePath, fill)
    }

    private fun drawMarkers(c: Canvas, stroke: Paint, fill: Paint, text: Paint) {
        // Sector boundaries.
        drawCrossLine(c, stroke, data.sector1S, data.halfWidth, 0.18f, 0x99F2F4F7.toInt(), true)
        drawCrossLine(c, stroke, data.sector2S, data.halfWidth, 0.18f, 0x99F2F4F7.toInt(), true)

        // DRS detection and activation lines + small trackside labels.
        for (z in 0..1) {
            drawCrossLine(c, stroke, data.drsDetect[z], data.halfWidth, 0.26f, 0xFFFFD400.toInt(), true)
            drawCrossLine(c, stroke, data.drsStart[z], data.halfWidth, 0.42f, 0xFF00E5FF.toInt(), false)
            val dp = data.sample(data.drsDetect[z])
            text.color = 0xFFFFD400.toInt()
            text.textSize = 1.8f
            c.drawText("DRS DET", dp.x + dp.nx * (data.halfWidth + 2.0f), dp.y + dp.ny * (data.halfWidth + 2.0f) + 0.6f, text)
            val sp = data.sample(data.drsStart[z])
            text.color = 0xFF00E5FF.toInt()
            c.drawText("DRS", sp.x + sp.nx * (data.halfWidth + 2.0f), sp.y + sp.ny * (data.halfWidth + 2.0f) + 0.6f, text)
        }

        // Pit entry/exit markers on the right-hand side.
        val pitEntries = floatArrayOf(data.pitEntryS, data.pitExitS)
        val pitLabels = arrayOf("PIT IN", "PIT OUT")
        for (i in 0..1) {
            val p = data.sample(pitEntries[i])
            stroke.pathEffect = null
            stroke.color = 0xFFFF9F1C.toInt()
            stroke.strokeWidth = 0.5f
            val l0 = data.halfWidth + 0.4f
            val l1 = data.halfWidth + data.kerbWidth + 2.0f
            c.drawLine(
                p.x + p.nx * l0, p.y + p.ny * l0,
                p.x + p.nx * l1, p.y + p.ny * l1, stroke
            )
            text.color = 0xFFFF9F1C.toInt()
            text.textSize = 1.6f
            c.drawText(
                pitLabels[i],
                p.x + p.nx * (l1 + 1.4f),
                p.y + p.ny * (l1 + 1.4f) + 0.55f,
                text
            )
        }

        // Checkered start/finish line.
        val start = data.sample(0f)
        val white = Path()
        val black = Path()
        val cols = 14
        val rows = 2
        val colW = data.halfWidth * 2f / cols
        val rowH = 0.8f
        val depth = rowH * rows
        for (r in 0 until rows) {
            for (col in 0 until cols) {
                val a0 = -depth * 0.5f + r * rowH
                val a1 = a0 + rowH
                val l0 = -data.halfWidth + col * colW
                val l1 = l0 + colW
                val path = if ((r + col) % 2 == 0) white else black
                addPoseQuad(path, start, a0, a1, l0, l1)
            }
        }
        fill.color = 0xFFF2F4F7.toInt()
        c.drawPath(white, fill)
        fill.color = 0xFF0A0C0F.toInt()
        c.drawPath(black, fill)

        // Six staggered grid boxes behind the start/finish line.
        stroke.pathEffect = null
        stroke.color = 0x99F2F4F7.toInt()
        stroke.strokeWidth = 0.14f
        val gridPath = Path()
        for (i in 0 until 6) {
            val s = data.totalLen - (22f + i * 6.5f)
            val lat = if (i % 2 == 0) -2.1f else 2.1f
            val p = data.sample(s)
            val halfBox = 1.05f
            val front = 1.8f
            val back = -1.7f
            // Front line.
            gridPath.moveTo(px(p, front, lat - halfBox), py(p, front, lat - halfBox))
            gridPath.lineTo(px(p, front, lat + halfBox), py(p, front, lat + halfBox))
            // Side lines.
            gridPath.moveTo(px(p, back, lat - halfBox), py(p, back, lat - halfBox))
            gridPath.lineTo(px(p, front, lat - halfBox), py(p, front, lat - halfBox))
            gridPath.moveTo(px(p, back, lat + halfBox), py(p, back, lat + halfBox))
            gridPath.lineTo(px(p, front, lat + halfBox), py(p, front, lat + halfBox))
        }
        c.drawPath(gridPath, stroke)
    }

    private fun px(p: TrackData.Pose, along: Float, lat: Float): Float =
        p.x + p.tx * along + p.nx * lat

    private fun py(p: TrackData.Pose, along: Float, lat: Float): Float =
        p.y + p.ty * along + p.ny * lat

    private fun addPoseQuad(path: Path, p: TrackData.Pose, a0: Float, a1: Float, l0: Float, l1: Float) {
        path.moveTo(px(p, a0, l0), py(p, a0, l0))
        path.lineTo(px(p, a0, l1), py(p, a0, l1))
        path.lineTo(px(p, a1, l1), py(p, a1, l1))
        path.lineTo(px(p, a1, l0), py(p, a1, l0))
        path.close()
    }

    private fun drawCrossLine(
        c: Canvas,
        stroke: Paint,
        s: Float,
        halfSpan: Float,
        width: Float,
        color: Int,
        dashed: Boolean
    ) {
        val p = data.sample(s)
        stroke.color = color
        stroke.strokeWidth = width
        stroke.pathEffect = if (dashed) DashPathEffect(floatArrayOf(1.4f, 1.0f), 0f) else null
        c.drawLine(
            p.x + p.nx * halfSpan, p.y + p.ny * halfSpan,
            p.x - p.nx * halfSpan, p.y - p.ny * halfSpan,
            stroke
        )
        stroke.pathEffect = null
    }
}
