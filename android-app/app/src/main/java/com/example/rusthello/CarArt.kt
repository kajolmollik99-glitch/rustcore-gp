package com.example.rusthello

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** Vector open-wheel car silhouettes, drawn in world units (metres). */
class CarArt {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x66000000
    }
    private val bodyPath = Path()
    private val frontWingPath = Path()
    private val darkCarbon = 0xFF101317.toInt()
    private val tyreBlack = 0xFF0B0C0E.toInt()
    private val cockpitBlack = 0xFF090B0E.toInt()

    val liveryPrimary = intArrayOf(
        0xFFE10600.toInt(), // rival 0 - red
        0xFF00D2BE.toInt(), // rival 1 - teal
        0xFF1E41FF.toInt(), // rival 2 - blue
        0xFF229971.toInt(), // rival 3 - green
        0xFF64C4FF.toInt(), // rival 4 - light blue
        0xFFFF7A00.toInt()  // player - papaya orange
    )
    val liverySecondary = intArrayOf(
        0xFFFFFFFF.toInt(),
        0xFF101418.toInt(),
        0xFFFFFFFF.toInt(),
        0xFFFFD700.toInt(),
        0xFF0A2A43.toInt(),
        0xFF101418.toInt()
    )
    val liveryTertiary = intArrayOf(
        0xFFFFD400.toInt(),
        0xFFFFFFFF.toInt(),
        0xFFFFD400.toInt(),
        0xFFFFFFFF.toInt(),
        0xFFFFFFFF.toInt(),
        0xFF00E5FF.toInt()
    )

    init {
        bodyPath.moveTo(2.72f, 0f)
        bodyPath.quadTo(2.52f, -0.15f, 1.65f, -0.25f)
        bodyPath.lineTo(0.72f, -0.42f)
        bodyPath.quadTo(0.28f, -0.63f, -0.34f, -0.56f)
        bodyPath.lineTo(-1.35f, -0.43f)
        bodyPath.quadTo(-1.92f, -0.32f, -2.08f, -0.19f)
        bodyPath.lineTo(-2.08f, 0.19f)
        bodyPath.quadTo(-1.92f, 0.32f, -1.35f, 0.43f)
        bodyPath.lineTo(-0.34f, 0.56f)
        bodyPath.quadTo(0.28f, 0.63f, 0.72f, 0.42f)
        bodyPath.lineTo(1.65f, 0.25f)
        bodyPath.quadTo(2.52f, 0.15f, 2.72f, 0f)
        bodyPath.close()

        frontWingPath.moveTo(1.92f, -0.98f)
        frontWingPath.lineTo(2.48f, -0.90f)
        frontWingPath.quadTo(2.70f, -0.82f, 2.72f, -0.55f)
        frontWingPath.lineTo(2.72f, 0.55f)
        frontWingPath.quadTo(2.70f, 0.82f, 2.48f, 0.90f)
        frontWingPath.lineTo(1.92f, 0.98f)
        frontWingPath.close()
    }

    fun drawCar(
        canvas: Canvas,
        x: Float,
        y: Float,
        heading: Float,
        liveryIndex: Int,
        isPlayer: Boolean,
        drsActive: Boolean,
        braking: Boolean,
        wheelLock: Float
    ) {
        val primary = liveryPrimary[liveryIndex.coerceIn(0, 5)]
        val secondary = liverySecondary[liveryIndex.coerceIn(0, 5)]
        val tertiary = liveryTertiary[liveryIndex.coerceIn(0, 5)]
        val deg = Math.toDegrees(heading.toDouble()).toFloat()

        // Ground shadow offset toward bottom-right.
        canvas.save()
        canvas.translate(x + 0.42f, y + 0.52f)
        canvas.rotate(deg)
        canvas.drawPath(bodyPath, shadowPaint)
        canvas.drawRoundRect(-2.55f, -1.04f, 2.72f, 1.04f, 0.55f, 0.55f, shadowPaint)
        canvas.restore()

        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(deg)

        // Floor / diffuser.
        fill.color = darkCarbon
        canvas.drawRoundRect(-2.18f, -0.80f, 1.62f, 0.80f, 0.16f, 0.16f, fill)

        // Sidepods.
        fill.color = primary
        canvas.drawRoundRect(-1.00f, 0.36f, 0.78f, 0.91f, 0.24f, 0.24f, fill)
        canvas.drawRoundRect(-1.00f, -0.91f, 0.78f, -0.36f, 0.24f, 0.24f, fill)
        fill.color = secondary
        canvas.drawRoundRect(-0.92f, 0.44f, 0.48f, 0.83f, 0.18f, 0.18f, fill)
        canvas.drawRoundRect(-0.92f, -0.83f, 0.48f, -0.44f, 0.18f, 0.18f, fill)

        // Front wing.
        fill.color = darkCarbon
        canvas.drawPath(frontWingPath, fill)
        fill.color = primary
        canvas.drawRoundRect(2.20f, -0.86f, 2.62f, 0.86f, 0.12f, 0.12f, fill)
        fill.color = secondary
        canvas.drawRoundRect(1.94f, -1.02f, 2.72f, -0.88f, 0.06f, 0.06f, fill)
        canvas.drawRoundRect(1.94f, 0.88f, 2.72f, 1.02f, 0.06f, 0.06f, fill)

        // Rear wing (highlights cyan when DRS is open).
        fill.color = darkCarbon
        canvas.drawRoundRect(-2.62f, -0.94f, -1.94f, -0.80f, 0.06f, 0.06f, fill)
        canvas.drawRoundRect(-2.62f, 0.80f, -1.94f, 0.94f, 0.06f, 0.06f, fill)
        fill.color = primary
        canvas.drawRoundRect(-2.58f, -0.82f, -2.06f, 0.82f, 0.10f, 0.10f, fill)
        if (drsActive) {
            fill.color = 0xAA00E5FF.toInt()
            canvas.drawRoundRect(-2.64f, -0.98f, -2.02f, 0.98f, 0.10f, 0.10f, fill)
            fill.color = 0xFF00E5FF.toInt()
            canvas.drawRoundRect(-2.46f, -0.66f, -2.36f, 0.66f, 0.05f, 0.05f, fill)
        } else {
            fill.color = secondary
            canvas.drawRoundRect(-2.48f, -0.68f, -2.34f, 0.68f, 0.05f, 0.05f, fill)
        }

        // Monocoque / engine cover.
        fill.color = primary
        canvas.drawPath(bodyPath, fill)
        // Nose stripe / accent.
        stroke.color = secondary
        stroke.strokeWidth = 0.10f
        canvas.drawLine(0.55f, 0f, 2.55f, 0f, stroke)
        // Engine cover fin.
        fill.color = secondary
        canvas.drawRoundRect(-1.65f, -0.12f, -0.45f, 0.12f, 0.08f, 0.08f, fill)

        // Wheels.
        fill.color = tyreBlack
        canvas.drawRoundRect(1.18f, 0.78f, 1.86f, 1.14f, 0.14f, 0.14f, fill)
        canvas.drawRoundRect(1.18f, -1.14f, 1.86f, -0.78f, 0.14f, 0.14f, fill)
        canvas.drawRoundRect(-1.66f, 0.80f, -0.96f, 1.18f, 0.15f, 0.15f, fill)
        canvas.drawRoundRect(-1.66f, -1.18f, -0.96f, -0.80f, 0.15f, 0.15f, fill)
        // Tyre compound stripe on the rear tyres (matches livery accent).
        stroke.color = tertiary
        stroke.strokeWidth = 0.06f
        canvas.drawLine(-1.08f, -1.06f, -1.08f, -0.90f, stroke)
        canvas.drawLine(-1.08f, 0.90f, -1.08f, 1.06f, stroke)
        // Bare carbon hub highlights.
        fill.color = 0xFF3A4048.toInt()
        canvas.drawRoundRect(1.42f, 0.88f, 1.62f, 1.04f, 0.05f, 0.05f, fill)
        canvas.drawRoundRect(1.42f, -1.04f, 1.62f, -0.88f, 0.05f, 0.05f, fill)
        canvas.drawRoundRect(-1.40f, 0.90f, -1.20f, 1.08f, 0.05f, 0.05f, fill)
        canvas.drawRoundRect(-1.40f, -1.08f, -1.20f, -0.90f, 0.05f, 0.05f, fill)

        // Cockpit, halo and helmet.
        fill.color = cockpitBlack
        canvas.drawOval(-0.48f, -0.30f, 0.26f, 0.30f, fill)
        stroke.color = 0xFF050607.toInt()
        stroke.strokeWidth = 0.085f
        canvas.drawOval(-0.53f, -0.36f, 0.32f, 0.36f, stroke)
        canvas.drawLine(0.26f, 0f, 0.72f, 0f, stroke)
        fill.color = if (isPlayer) 0xFFFFFFFF.toInt() else tertiary
        canvas.drawCircle(-0.17f, 0f, 0.155f, fill)
        fill.color = secondary
        canvas.drawCircle(-0.21f, 0f, 0.065f, fill)

        // Brake lights.
        if (braking) {
            fill.color = 0xFFFF1A1A.toInt()
            canvas.drawCircle(-2.58f, -0.36f, 0.12f, fill)
            canvas.drawCircle(-2.58f, 0.36f, 0.12f, fill)
            fill.color = 0x66FF1A1A.toInt()
            canvas.drawCircle(-2.58f, -0.36f, 0.28f, fill)
            canvas.drawCircle(-2.58f, 0.36f, 0.28f, fill)
        }

        // Front-wheel lock smoke hints.
        if (wheelLock > 0.2f) {
            fill.color = 0xFFAAAAAA.toInt()
            fill.alpha = (90 * wheelLock).toInt().coerceIn(0, 120)
            canvas.drawCircle(1.5f, -0.95f, 0.45f, fill)
            canvas.drawCircle(1.5f, 0.95f, 0.45f, fill)
            fill.alpha = 255
        }

        canvas.restore()
    }
}
