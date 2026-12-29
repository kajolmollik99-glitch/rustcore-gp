package com.example.rusthello

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Full F1 broadcast overlay: main/weekend/circuit/garage menus, timing tower, steering-wheel HUD,
 * MFD, race-engineer radio banner, flags, start lights, touch controls and classifications.
 */
class HudOverlayView(
    context: Context,
    private val controller: GameController,
    private val renderer: GameRenderer
) : View(context) {

    private var uiScale = 1f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = Color.WHITE
    }
    private val italic = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
        color = Color.WHITE
    }
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        color = Color.WHITE
    }
    private val tmpRect = RectF()

    private data class Zone(val id: String, val action: Int, val arg: Int, val rect: RectF)
    private val zones = ArrayList<Zone>(48)
    private val pointerRoles = HashMap<Int, String>()
    private var steerPointer = -1
    private var steerCenterX = 0f
    private var steerRadius = 120f
    private var pressedFlash = 0L
    private val order = IntArray(20)

    private fun dp(v: Float): Float = v * uiScale
    private fun ts(v: Float): Float = v * uiScale

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h > 0) uiScale = h / 720f
    }

    private fun paintText(p: Paint, size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT) {
        p.textSize = ts(size)
        p.color = color
        p.textAlign = align
    }

    private fun roundRect(c: Canvas, l: Float, t: Float, r: Float, b: Float, rad: Float, color: Int) {
        fill.color = color
        c.drawRoundRect(l, t, r, b, rad, rad, fill)
    }

    private fun textAt(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int,
                       align: Paint.Align = Paint.Align.LEFT, p: Paint = text) {
        paintText(p, size, color, align)
        c.drawText(s, x, y, p)
    }

    private fun fmtLap(t: Float): String {
        if (t <= 0f || !t.isFinite()) return "-:--.---"
        val m = (t / 60f).toInt()
        val s = t - m * 60f
        return "%d:%06.3f".format(m, s)
    }

    private fun fmtGap(g: Float): String {
        if (!g.isFinite() || g > 98f) return "+1 LAP"
        return "+%.1f".format(g)
    }

    private fun addZone(id: String, action: Int, arg: Int, l: Float, t: Float, r: Float, b: Float) {
        zones.add(Zone(id, action, arg, RectF(l, t, r, b)))
    }

    private fun isHovering(id: String): Boolean = false

    private fun drawButton(c: Canvas, l: Float, t: Float, r: Float, b: Float, label: String,
                           action: Int, arg: Int = 0, accent: Boolean = false, enabled: Boolean = true,
                           small: Boolean = false) {
        val color = when {
            !enabled -> Color.argb(90, 70, 76, 86)
            accent -> Color.argb(238, 225, 6, 0)
            else -> Color.argb(225, 22, 28, 38)
        }
        roundRect(c, l, t, r, b, dp(5f), color)
        stroke.color = if (accent) Color.argb(255, 255, 120, 100) else Color.argb(150, 220, 228, 240)
        stroke.strokeWidth = dp(1.2f)
        c.drawRoundRect(l, t, r, b, dp(5f), dp(5f), stroke)
        val sz = if (small) 13f else 18f
        textAt(c, label, (l + r) * 0.5f, (t + b) * 0.5f + ts(sz) * 0.36f, sz,
            if (enabled) Color.WHITE else Color.argb(140, 200, 205, 215), Paint.Align.CENTER)
        if (enabled) addZone("btn_$label", action, arg, l, t, r, b)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        zones.clear()
        val w = width.toFloat()
        val h = height.toFloat()
        if (h > 0f) uiScale = h / 720f
        when (controller.screen) {
            UiScreen.MAIN -> drawMain(canvas, w, h)
            UiScreen.WEEKEND -> drawWeekend(canvas, w, h)
            UiScreen.CIRCUIT_SELECT -> drawCircuitSelect(canvas, w, h)
            UiScreen.GARAGE -> drawGarage(canvas, w, h)
            UiScreen.RACE -> drawRace(canvas, w, h)
        }
        invalidate()
    }

    // ------------------------------------------------------------------
    // Menus
    // ------------------------------------------------------------------
    private fun drawBackdrop(c: Canvas, w: Float, h: Float) {
        // Dark gradient-ish side vignette so the 3D showroom stays visible.
        fill.color = Color.argb(110, 4, 6, 10)
        c.drawRect(0f, 0f, w, h * 0.14f, fill)
        fill.color = Color.argb(150, 4, 6, 10)
        c.drawRect(0f, h * 0.86f, w, h, fill)
    }

    private fun drawMain(c: Canvas, w: Float, h: Float) {
        drawBackdrop(c, w, h)
        fill.color = Color.argb(190, 8, 11, 16)
        c.drawRect(0f, 0f, w * 0.44f, h, fill)
        fill.color = Color.argb(255, 225, 6, 0)
        c.drawRect(0f, 0f, dp(7f), h, fill)
        textAt(c, "RUSTCORE", dp(48f), dp(104f), 48f, Color.WHITE, Paint.Align.LEFT, italic)
        textAt(c, "GP", dp(48f) + italic.measureText("RUSTCORE ") + dp(6f), dp(104f), 48f, Color.rgb(255, 72, 56), Paint.Align.LEFT, italic)
        textAt(c, "TRUE 3D FORMULA 1 WEEKEND", dp(52f), dp(138f), 14f, Color.rgb(170, 186, 208))
        textAt(c, "ARM64 · OPENGL ES 3.0 · 20 CARS · 6 CIRCUITS", dp(52f), dp(160f), 11f, Color.rgb(120, 138, 160))

        val bx = dp(52f)
        val bw = w * 0.37f
        val bh = dp(54f)
        var by = dp(210f)
        val gapY = dp(14f)
        val items = listOf(
            Triple("CAREER", Actions.CAREER, true),
            Triple("WEEKEND", Actions.WEEKEND, false),
            Triple("TIME TRIAL", Actions.TIME_TRIAL, false),
            Triple("GARAGE", Actions.GARAGE, false),
            Triple("CIRCUIT SELECT", Actions.CIRCUIT_SELECT, false)
        )
        for ((label, action, accent) in items) {
            drawButton(c, bx, by, bx + bw, by + bh, label, action, 0, accent = accent)
            by += bh + gapY
        }
        textAt(c, "CURRENT CIRCUIT", bx, h - dp(86f), 11f, Color.rgb(140, 156, 178))
        textAt(c, GameController.CIRCUIT_NAMES[controller.circuitId], bx, h - dp(58f), 22f, Color.WHITE, Paint.Align.LEFT, italic)
        textAt(c, GameController.CIRCUIT_LOCS[controller.circuitId], bx, h - dp(34f), 12f, Color.rgb(180, 194, 214))
        // Team / driver label top right
        textAt(c, "SCUDERIA ROSSO  ·  CAR #01", w - dp(34f), dp(44f), 13f, Color.argb(220, 235, 240, 250), Paint.Align.RIGHT)
        textAt(c, "BUILD 3.0 — PROCEDURAL ASSETS 159", w - dp(34f), dp(64f), 10f, Color.argb(170, 190, 200, 215), Paint.Align.RIGHT)
    }

    private fun drawWeekend(c: Canvas, w: Float, h: Float) {
        drawBackdrop(c, w, h)
        fill.color = Color.argb(205, 8, 11, 16)
        c.drawRect(0f, 0f, w, h, fill)
        textAt(c, "RACE WEEKEND", w * 0.5f, dp(92f), 36f, Color.WHITE, Paint.Align.CENTER, italic)
        textAt(c, GameController.CIRCUIT_NAMES[controller.circuitId] + "  ·  " + GameController.CIRCUIT_LOCS[controller.circuitId],
            w * 0.5f, dp(122f), 14f, Color.rgb(170, 186, 208), Paint.Align.CENTER)

        val cw = dp(270f)
        val gap = dp(18f)
        val totalW = cw * 3 + gap * 2
        val x0 = (w - totalW) * 0.5f
        val y0 = dp(176f)
        val ch = dp(150f)
        val sessions = listOf(
            Triple("PRACTICE", "Free setup & tyre data", Actions.START_PRACTICE),
            Triple("QUALIFYING", "Q1 → Q2 → Q3 elimination", Actions.START_QUALIFY),
            Triple("GRAND PRIX", "5 lights · pit stops · flags", Actions.START_RACE)
        )
        for ((i, s) in sessions.withIndex()) {
            val x = x0 + i * (cw + gap)
            roundRect(c, x, y0, x + cw, y0 + ch, dp(8f), Color.argb(230, 22, 28, 38))
            fill.color = if (i == 2) Color.rgb(225, 6, 0) else Color.rgb(70, 120, 200)
            c.drawRect(x, y0, x + cw, y0 + dp(6f), fill)
            textAt(c, s.first, x + cw * 0.5f, y0 + dp(62f), 24f, Color.WHITE, Paint.Align.CENTER, italic)
            textAt(c, s.second, x + cw * 0.5f, y0 + dp(86f), 11f, Color.rgb(170, 186, 208), Paint.Align.CENTER)
            drawButton(c, x + dp(28f), y0 + ch - dp(48f), x + cw - dp(28f), y0 + ch - dp(14f),
                "START " + s.first, s.third, accent = (i == 2), small = true)
        }
        // Distance selector
        textAt(c, "RACE DISTANCE", w * 0.5f, dp(388f), 13f, Color.rgb(160, 176, 198), Paint.Align.CENTER)
        val dLabels = arrayOf("5 LAPS", "25%", "50%", "100%")
        val dActions = intArrayOf(Actions.DIST_5, Actions.DIST_25, Actions.DIST_50, Actions.DIST_100)
        val dw = dp(128f)
        val dgap = dp(12f)
        val dx0 = (w - (dw * 4 + dgap * 3)) * 0.5f
        for (i in 0..3) {
            val x = dx0 + i * (dw + dgap)
            val selected = controller.distanceMode == i
            drawButton(c, x, dp(402f), x + dw, dp(442f), dLabels[i], dActions[i], 0,
                accent = selected, small = true)
        }
        drawButton(c, dp(36f), h - dp(74f), dp(196f), h - dp(28f), "BACK TO MENU", Actions.BACK)
    }

    private fun drawCircuitSelect(c: Canvas, w: Float, h: Float) {
        drawBackdrop(c, w, h)
        fill.color = Color.argb(195, 8, 11, 16)
        c.drawRect(0f, 0f, w, h, fill)
        textAt(c, "CIRCUIT SELECT", w * 0.5f, dp(70f), 32f, Color.WHITE, Paint.Align.CENTER, italic)
        val cols = 3
        val margin = dp(60f)
        val gap = dp(16f)
        val cw = (w - margin * 2 - gap * (cols - 1)) / cols
        val ch = dp(150f)
        val y0 = dp(108f)
        val features = arrayOf("Parkland · Fast sweepers", "Valley · Crossover bridge", "Alpine · Elevation changes",
            "Port Marina · Tunnel & walls", "Desert · Night floodlights", "Coast · Sunset banking")
        for (i in 0..5) {
            val col = i % cols
            val row = i / cols
            val x = margin + col * (cw + gap)
            val y = y0 + row * (ch + gap)
            val selected = i == controller.circuitId
            roundRect(c, x, y, x + cw, y + ch, dp(8f),
                if (selected) Color.argb(235, 46, 24, 26) else Color.argb(225, 20, 26, 36))
            stroke.color = if (selected) Color.rgb(225, 6, 0) else Color.argb(140, 140, 156, 178)
            stroke.strokeWidth = if (selected) dp(2.4f) else dp(1f)
            c.drawRoundRect(x, y, x + cw, y + ch, dp(8f), dp(8f), stroke)
            textAt(c, "ROUND ${i + 1}", x + dp(16f), y + dp(28f), 11f, Color.rgb(225, 6, 0))
            textAt(c, GameController.CIRCUIT_NAMES[i], x + dp(16f), y + dp(62f), 20f, Color.WHITE, Paint.Align.LEFT, italic)
            textAt(c, GameController.CIRCUIT_LOCS[i], x + dp(16f), y + dp(86f), 11f, Color.rgb(170, 186, 208))
            textAt(c, features[i], x + dp(16f), y + dp(108f), 10f, Color.rgb(130, 148, 172))
            drawButton(c, x + cw - dp(108f), y + ch - dp(42f), x + cw - dp(14f), y + ch - dp(12f),
                if (selected) "SELECTED" else "SELECT", Actions.PICK_CIRCUIT, i, accent = selected, small = true)
        }
        drawButton(c, dp(36f), h - dp(68f), dp(196f), h - dp(22f), "BACK TO MENU", Actions.BACK)
    }

    private fun drawGarage(c: Canvas, w: Float, h: Float) {
        drawBackdrop(c, w, h)
        fill.color = Color.argb(190, 8, 11, 16)
        c.drawRect(0f, 0f, w * 0.62f, h, fill)
        textAt(c, "SETUP GARAGE", dp(36f), dp(58f), 28f, Color.WHITE, Paint.Align.LEFT, italic)
        textAt(c, "Changes persist and apply live to the car", dp(38f), dp(82f), 11f, Color.rgb(160, 176, 198))
        val colW = (w * 0.60f - dp(64f)) * 0.5f
        val rowH = dp(52f)
        val y0 = dp(104f)
        for (i in 0 until 16) {
            val col = i / 8
            val row = i % 8
            val x = dp(36f) + col * (colW + dp(16f))
            val y = y0 + row * (rowH + dp(4f))
            roundRect(c, x, y, x + colW, y + rowH, dp(5f), Color.argb(190, 20, 26, 36))
            textAt(c, GameController.SETUP_LABELS[i], x + dp(10f), y + dp(21f), 11f, Color.rgb(180, 194, 214))
            val step = GameController.SETUP_STEP[i]
            val value = controller.setup[i]
            val fmt = when {
                step >= 1f -> "%.0f".format(value)
                step >= 0.1f -> "%.1f".format(value)
                else -> "%.2f".format(value)
            }
            textAt(c, fmt, x + colW * 0.5f + dp(14f), y + dp(42f), 16f, Color.WHITE, Paint.Align.CENTER, mono)
            drawButton(c, x + colW - dp(92f), y + dp(8f), x + colW - dp(50f), y + rowH - dp(8f), "-",
                Actions.SETUP_DEC, i, small = true)
            drawButton(c, x + colW - dp(46f), y + dp(8f), x + colW - dp(4f), y + rowH - dp(8f), "+",
                Actions.SETUP_INC, i, small = true)
        }
        drawButton(c, dp(36f), h - dp(66f), dp(170f), h - dp(20f), "BACK TO MENU", Actions.BACK)
        drawButton(c, dp(186f), h - dp(66f), dp(350f), h - dp(20f), "RESET DEFAULTS", Actions.RESET_SETUP)
        // Right side car/driver info panel.
        val px = w * 0.66f
        roundRect(c, px, dp(96f), w - dp(30f), h - dp(96f), dp(9f), Color.argb(180, 12, 16, 24))
        stroke.color = Color.argb(130, 225, 6, 0); stroke.strokeWidth = dp(1.5f)
        c.drawRoundRect(px, dp(96f), w - dp(30f), h - dp(96f), dp(9f), dp(9f), stroke)
        textAt(c, "SCUDERIA ROSSO", px + dp(20f), dp(134f), 22f, Color.rgb(255, 74, 58), Paint.Align.LEFT, italic)
        textAt(c, "CAR #01  ·  DRIVER YOU", px + dp(20f), dp(158f), 12f, Color.rgb(190, 204, 222))
        textAt(c, "ENGINE BANK 0  ·  1.6L V6 TURBO HYBRID", px + dp(20f), dp(180f), 11f, Color.rgb(140, 158, 180))
        textAt(c, GameController.CIRCUIT_NAMES[controller.circuitId], px + dp(20f), dp(224f), 18f, Color.WHITE, Paint.Align.LEFT, italic)
        textAt(c, GameController.CIRCUIT_LOCS[controller.circuitId], px + dp(20f), dp(246f), 11f, Color.rgb(160, 176, 198))
        textAt(c, "TIP: Low wing = top speed. High downforce =", px + dp(20f), h - dp(150f), 10f, Color.rgb(150, 168, 190))
        textAt(c, "better cornering. Soften ARB for kerbs.", px + dp(20f), h - dp(134f), 10f, Color.rgb(150, 168, 190))
    }

    // ------------------------------------------------------------------
    // Race HUD
    // ------------------------------------------------------------------
    private fun drawRace(c: Canvas, w: Float, h: Float) {
        val s = controller.currSnap
        val alpha = controller.alpha
        val phase = s[Snap.RACE_PHASE].toInt()
        val session = s[Snap.SESSION_MODE].toInt()
        val position = controller.interp(Snap.POSITION).toInt().coerceIn(1, 20)
        val totalCars = controller.interp(Snap.TOTAL_CARS).toInt().coerceIn(1, 20)
        val speed = controller.interp(Snap.SPEED_KMH)
        val gear = s[Snap.GEAR].toInt()
        val rpm = s[Snap.RPM]
        val lap = controller.interp(Snap.LAP).toInt()
        val totalLaps = s[Snap.TOTAL_LAPS].toInt()
        val flag = s[Snap.FLAG_STATE].toInt()

        drawTopLeft(c, s, alpha, position, totalCars, session, lap, totalLaps, phase)
        drawFlagBar(c, w, h, s, flag)
        drawTopButtons(c, w, h)
        drawTimingTower(c, w, h, s, alpha)
        drawRadioBanner(c, w, h, s)
        drawTouchControls(c, w, h)
        drawWheelHud(c, w, h, speed, gear, rpm, s, alpha)
        if (controller.mfdOpen) drawMfd(c, w, h, s)

        // Alerts
        val tl = s[Snap.TRACK_LIMITS].toInt()
        if (tl > 0) {
            val msg = when {
                s[Snap.PENALTY_TIME] > 0.1f -> "+%d.0s PENALTY · TRACK LIMITS".format(s[Snap.PENALTY_TIME].toInt() + 1)
                tl >= 3 -> "TRACK LIMITS: +5s PENALTY"
                else -> "TRACK LIMITS WARNING $tl/3"
            }
            val col = if (tl >= 3) Color.rgb(225, 6, 0) else Color.rgb(245, 197, 24)
            textAt(c, msg, w * 0.5f, dp(150f), 16f, col, Paint.Align.CENTER)
        }
        if (s[Snap.JUMP_START] > 0.5f) {
            textAt(c, "JUMP START — DRIVE-THROUGH / PENALTY", w * 0.5f, dp(174f), 16f, Color.rgb(255, 60, 50), Paint.Align.CENTER)
        }
        if (s[Snap.PIT_LIMITER] > 0.5f) {
            roundRect(c, w * 0.5f - dp(120f), dp(162f), w * 0.5f + dp(120f), dp(190f), dp(4f), Color.argb(220, 40, 120, 60))
            textAt(c, "PIT LIMITER  ·  LIMIT %.0f KM/H".format(s[Snap.PIT_SPEED].let { 80f }), w * 0.5f, dp(182f), 12f, Color.WHITE, Paint.Align.CENTER)
        }

        // Starting grid lights
        if (phase == Snap.PHASE_GRID) {
            val lights = s[Snap.START_LIGHTS].toInt().coerceIn(0, 5)
            val cy = h * 0.30f
            roundRect(c, w * 0.5f - dp(230f), cy - dp(42f), w * 0.5f + dp(230f), cy + dp(42f), dp(12f), Color.argb(220, 8, 10, 14))
            for (i in 0 until 5) {
                val cx = w * 0.5f - dp(150f) + i * dp(75f)
                fill.color = if (i < lights) Color.rgb(255, 24, 16) else Color.argb(255, 40, 14, 14)
                c.drawCircle(cx, cy, dp(23f), fill)
                if (i < lights) {
                    fill.color = Color.argb(120, 255, 80, 50)
                    c.drawCircle(cx, cy, dp(31f), fill)
                }
            }
            textAt(c, if (lights > 0) "LIGHTS ON — KEEP THROTTLE OFF TO AVOID JUMP START" else "GET READY — LIGHTS WILL COME ON THEN GO OUT",
                w * 0.5f, cy + dp(76f), 16f, Color.WHITE, Paint.Align.CENTER)
            textAt(c, "Use on-screen THROTTLE / BRAKE, slide left pad to steer", w * 0.5f, cy + dp(100f), 11f, Color.rgb(180, 194, 214), Paint.Align.CENTER)
        }

        // Qualifying header
        if (session == Snap.SESSION_QUALIFYING && phase != Snap.PHASE_FINISHED) {
            val seg = s[Snap.QUALI_SEGMENT].toInt().coerceIn(1, 3)
            val tLeft = s[Snap.QUALI_TIME]
            val active = s[Snap.QUALI_ACTIVE].toInt()
            roundRect(c, w * 0.5f - dp(150f), dp(78f), w * 0.5f + dp(150f), dp(116f), dp(5f), Color.argb(220, 16, 20, 28))
            textAt(c, "Q%d  ·  %s  ·  %d CARS".format(seg, fmtLap(tLeft), active), w * 0.5f, dp(103f), 15f, Color.rgb(255, 214, 60), Paint.Align.CENTER)
            drawButton(c, w * 0.5f + dp(160f), dp(80f), w * 0.5f + dp(260f), dp(114f), "SKIP Q", Actions.SKIP_QUALI, small = true)
        }

        // Completed classification overlay
        if (phase == Snap.PHASE_FINISHED || s[Snap.RETIRED] > 0.5f) {
            drawFinished(c, w, h, s, session)
        }
        if (controller.paused && phase != Snap.PHASE_FINISHED) {
            drawPaused(c, w, h)
        }
    }

    private fun drawTopLeft(c: Canvas, s: FloatArray, alpha: Float, position: Int, totalCars: Int,
                            session: Int, lap: Int, totalLaps: Int, phase: Int) {
        roundRect(c, dp(14f), dp(12f), dp(248f), dp(120f), dp(7f), Color.argb(205, 10, 14, 20))
        fill.color = Color.rgb(225, 6, 0)
        c.drawRect(dp(14f), dp(12f), dp(20f), dp(120f), fill)
        val sessionLabel = when (session) {
            Snap.SESSION_TIME_TRIAL -> "TIME TRIAL"
            Snap.SESSION_PRACTICE -> "PRACTICE"
            Snap.SESSION_QUALIFYING -> "QUALIFYING"
            else -> "GRAND PRIX"
        }
        textAt(c, sessionLabel, dp(32f), dp(36f), 13f, Color.rgb(190, 204, 222))
        textAt(c, "P$position", dp(32f), dp(84f), 38f, Color.WHITE, Paint.Align.LEFT, italic)
        textAt(c, "/$totalCars", dp(104f), dp(84f), 18f, Color.rgb(170, 186, 208))
        if (session == Snap.SESSION_GRAND_PRIX) {
            textAt(c, "LAP $lap/$totalLaps", dp(142f), dp(74f), 15f, Color.WHITE)
        }
        val lapTime = controller.interp(Snap.LAP_TIME)
        paintText(mono, 14f, Color.rgb(255, 222, 90), Paint.Align.LEFT)
        c.drawText(fmtLap(lapTime), dp(142f), dp(96f), mono)
        val best = s[Snap.BEST_LAP]
        textAt(c, "BEST " + fmtLap(best), dp(32f), dp(110f), 10f, Color.rgb(150, 170, 196), Paint.Align.LEFT, mono)
        // Weather + tyres
        val compound = s[Snap.COMPOUND].toInt().coerceIn(0, 4)
        val wear = s[Snap.TYRE_WEAR].coerceIn(0f, 1.5f)
        val wCol = compoundColor(compound)
        roundRect(c, dp(262f), dp(12f), dp(520f), dp(64f), dp(7f), Color.argb(205, 10, 14, 20))
        textAt(c, GameController.COMPOUND_NAMES[compound], dp(276f), dp(34f), 12f, wCol)
        textAt(c, "WEAR %d%%".format((wear * 100f).toInt()), dp(276f), dp(54f), 11f, Color.rgb(200, 212, 228))
        val rain = s[Snap.WEATHER_RAIN]
        val wetness = s[Snap.TRACK_WETNESS]
        val wLabel = when {
            rain > 0.65f -> "HEAVY RAIN"
            rain > 0.15f -> "DRIZZLE"
            wetness > 0.2f -> "DRYING"
            else -> "DRY"
        }
        textAt(c, wLabel, dp(390f), dp(34f), 11f, if (rain > 0.15f) Color.rgb(120, 190, 255) else Color.rgb(180, 196, 216))
        textAt(c, "TRACK %.0f%% WET".format(wetness * 100f), dp(390f), dp(54f), 10f, Color.rgb(150, 168, 190))
        val sandbox = s[Snap.SESSION_TIME] + 0f
        textAt(c, fmtLap(sandbox), dp(272f), dp(100f), 16f, Color.WHITE, Paint.Align.LEFT, mono)
        textAt(c, "SESSION TIME", dp(272f), dp(114f), 9f, Color.rgb(150, 168, 190))
        // Damage indicator
        val dmg = s[Snap.WING_LEFT] + s[Snap.WING_RIGHT] + s[Snap.FLOOR_DAMAGE] + s[Snap.SUSPENSION_KNOCK] * 0.5f
        if (dmg > 0.12f) {
            textAt(c, "DAMAGE %d%%".format((dmg * 100f).toInt().coerceAtMost(999)),
                dp(380f), dp(100f), 12f, if (dmg > 0.7f) Color.rgb(255, 70, 55) else Color.rgb(245, 197, 24))
        }
    }

    private fun compoundColor(c: Int): Int = when (c) {
        0 -> Color.rgb(255, 74, 62)
        1 -> Color.rgb(245, 205, 60)
        2 -> Color.rgb(235, 238, 244)
        3 -> Color.rgb(70, 205, 110)
        else -> Color.rgb(70, 140, 255)
    }

    private fun drawFlagBar(c: Canvas, w: Float, h: Float, s: FloatArray, flag: Int) {
        val (label, col) = when (flag) {
            Snap.FLAG_YELLOW -> "YELLOW FLAG" to Color.rgb(245, 197, 24)
            Snap.FLAG_VSC -> "VIRTUAL SAFETY CAR" to Color.rgb(240, 200, 60)
            Snap.FLAG_SAFETY_CAR -> "SAFETY CAR" to Color.rgb(245, 170, 0)
            else -> "GREEN" to Color.rgb(26, 196, 96)
        }
        val cw = dp(230f)
        roundRect(c, w * 0.5f - cw * 0.5f, dp(10f), w * 0.5f + cw * 0.5f, dp(38f), dp(4f),
            if (flag == Snap.FLAG_GREEN) Color.argb(185, 14, 70, 40) else Color.argb(220, 96, 64, 8))
        fill.color = col
        c.drawRect(w * 0.5f - cw * 0.5f, dp(10f), w * 0.5f - cw * 0.5f + dp(6f), dp(38f), fill)
        textAt(c, label, w * 0.5f, dp(30f), 14f, col, Paint.Align.CENTER)
        if (flag == Snap.FLAG_VSC) {
            textAt(c, "TARGET %.0f KM/H".format(s[Snap.VSC_TARGET]), w * 0.5f, dp(54f), 11f, Color.rgb(240, 210, 100), Paint.Align.CENTER)
        } else if (flag == Snap.FLAG_SAFETY_CAR) {
            textAt(c, "SC LAPS %d".format(s[Snap.SC_LAPS].toInt()), w * 0.5f, dp(54f), 11f, Color.rgb(255, 190, 60), Paint.Align.CENTER)
        }
    }

    private fun drawTopButtons(c: Canvas, w: Float, h: Float) {
        val bh = dp(36f)
        val bw = dp(78f)
        val y = dp(12f)
        val labels = arrayOf("CAM", "MFD", "PAUSE")
        val IDs = intArrayOf(100, Actions.MFD, Actions.TOGGLE_PAUSE)
        var x = w - dp(14f) - labels.size * (bw + dp(6f)) + dp(6f)
        for (i in labels.indices) {
            drawButton(c, x, y, x + bw, y + bh, labels[i], IDs[i], 0, small = true,
                accent = labels[i] == "MFD" && controller.mfdOpen)
            x += bw + dp(6f)
        }
        // Camera label under buttons
        textAt(c, "CAM: " + renderer.cameraName(), w - dp(14f), y + bh + dp(15f), 10f,
            Color.rgb(190, 204, 222), Paint.Align.RIGHT)
    }

    private fun buildOrder(s: FloatArray, alpha: Float) {
        for (i in 0 until 20) order[i] = i
        // Insertion sort by position field (mostly ordered already).
        for (i in 1 until 20) {
            val key = order[i]
            val kp = s[Snap.car(key, Snap.CAR_POSITION)]
            var j = i - 1
            while (j >= 0 && s[Snap.car(order[j], Snap.CAR_POSITION)] > kp) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = key
        }
    }

    private fun drawTimingTower(c: Canvas, w: Float, h: Float, s: FloatArray, alpha: Float) {
        val totalCars = s[Snap.TOTAL_CARS].toInt().coerceIn(1, 20)
        if (controller.currSnap[Snap.SESSION_MODE].toInt() == Snap.SESSION_TIME_TRIAL) return
        buildOrder(s, alpha)
        val towerW = dp(232f)
        val x0 = w - towerW - dp(12f)
        val y0 = dp(74f)
        val rowH = dp(27f)
        val rows = min(totalCars, if (s[Snap.RACE_PHASE].toInt() == Snap.PHASE_FINISHED) 12 else 10)
        val panelH = rows * rowH + dp(26f)
        roundRect(c, x0, y0, x0 + towerW, y0 + panelH, dp(6f), Color.argb(200, 8, 12, 18))
        textAt(c, "LIVE TIMING", x0 + dp(10f), y0 + dp(17f), 10f, Color.rgb(160, 176, 198))
        textAt(c, "GAP", x0 + towerW - dp(58f), y0 + dp(17f), 10f, Color.rgb(160, 176, 198))
        val playerPos = s[Snap.POSITION].toInt()
        for (k in 0 until rows) {
            val car = order[k]
            val pos = s[Snap.car(car, Snap.CAR_POSITION)].toInt()
            val y = y0 + dp(26f) + k * rowH
            val isPlayer = car == 0
            if (isPlayer) {
                roundRect(c, x0 + dp(3f), y + dp(1f), x0 + towerW - dp(3f), y + rowH - dp(1f), dp(3f), Color.argb(150, 225, 6, 0))
            }
            val team = s[Snap.car(car, Snap.CAR_TEAM)].toInt().coerceIn(0, 9)
            val tc = GameController.TEAM_COLORS[team]
            fill.color = tc
            c.drawRect(x0 + dp(5f), y + dp(4f), x0 + dp(9f), y + rowH - dp(4f), fill)
            textAt(c, "$pos", x0 + dp(13f), y + dp(19f), 12f, Color.WHITE, Paint.Align.LEFT, mono)
            textAt(c, GameController.DRIVER_SHORTS[car % 20], x0 + dp(34f), y + dp(19f), 11f,
                if (isPlayer) Color.rgb(255, 235, 160) else Color.WHITE)
            val comp = s[Snap.car(car, Snap.CAR_COMPOUND)].toInt().coerceIn(0, 4)
            fill.color = compoundColor(comp)
            c.drawCircle(x0 + dp(101f), y + rowH * 0.5f, dp(8f), fill)
            textAt(c, GameController.COMPOUND_SHORT[comp], x0 + dp(101f), y + dp(18f), 9f, Color.rgb(16, 18, 22), Paint.Align.CENTER)
            val gap = s[Snap.car(car, Snap.CAR_GAP_LEADER)]
            val gapStr = if (pos <= 1) "LEADER" else fmtGap(gap)
            val retired = s[Snap.car(car, Snap.CAR_RETIRED)] > 0.5f
            textAt(c, if (retired) "OUT" else gapStr, x0 + towerW - dp(8f), y + dp(19f), 10f,
                if (retired) Color.rgb(255, 80, 70) else Color.rgb(210, 222, 238), Paint.Align.RIGHT, mono)
            val pit = s[Snap.car(car, Snap.CAR_PIT_STATE)] > 0.5f
            if (pit) textAt(c, "P", x0 + dp(140f), y + dp(19f), 11f, Color.rgb(80, 220, 120))
        }
    }

    private fun calloutText(id: Int): String = when (id) {
        Snap.CALLOUT_LIGHTS_OUT -> "LIGHTS OUT AND AWAY WE GO!"
        Snap.CALLOUT_JUMP_START -> "JUMP START! STOP-START PENALTY APPLIED."
        Snap.CALLOUT_YELLOW -> "YELLOW FLAG — SECTOR MARSHAL."
        Snap.CALLOUT_VSC -> "VIRTUAL SAFETY CAR DEPLOYED — MANAGE DELTA."
        Snap.CALLOUT_SAFETY_CAR -> "SAFETY CAR DEPLOYED — PIT WINDOW OPEN."
        Snap.CALLOUT_GREEN -> "TRACK IS GREEN AGAIN — GO GO GO!"
        Snap.CALLOUT_FASTEST_LAP -> "FASTEST LAP! PURPLE SECTOR."
        Snap.CALLOUT_PERSONAL_BEST -> "PERSONAL BEST LAP."
        Snap.CALLOUT_PIT_WINDOW -> "PIT WINDOW OPEN — BOX THIS LAP?"
        Snap.CALLOUT_PIT_COMPLETE -> "PIT STOP COMPLETE — TYRES READY."
        Snap.CALLOUT_LAST_LAP -> "FINAL LAP — PUSH NOW!"
        Snap.CALLOUT_CHEQUERED -> "CHEQUERED FLAG — SESSION COMPLETE."
        Snap.CALLOUT_TRACK_LIMITS -> "TRACK LIMITS WARNING — 3 STRIKES = +5s."
        Snap.CALLOUT_PENALTY -> "PENALTY APPLIED."
        Snap.CALLOUT_DAMAGE -> "CAR DAMAGE REPORTED — CHECK FRONT WING."
        Snap.CALLOUT_WEATHER -> "WEATHER UPDATE — ADAPT TYRES AND ERS."
        Snap.CALLOUT_DRS -> "DRS ENABLED IN ZONE."
        Snap.CALLOUT_TYRE_WEAR -> "TYRE WEAR CRITICAL — PIT RECOMMENDED."
        Snap.CALLOUT_QUALI_END -> "QUALIFYING SEGMENT COMPLETE."
        Snap.CALLOUT_PIT_LIMITER -> "PIT LIMITER ON."
        else -> ""
    }

    private fun drawRadioBanner(c: Canvas, w: Float, h: Float, s: FloatArray) {
        val id = s[Snap.CALLOUT_ID].toInt()
        val timer = s[Snap.CALLOUT_TIMER]
        if (id == 0 || timer <= 0f) return
        val msg = calloutText(id)
        if (msg.isEmpty()) return
        val y = dp(134f)
        val x = dp(14f)
        val bw = dp(460f)
        val a = (min(1f, timer * 2f) * 230f).toInt().coerceIn(0, 230)
        roundRect(c, x, y, x + bw, y + dp(50f), dp(6f), Color.argb(a, 14, 20, 30))
        fill.color = Color.rgb(225, 6, 0)
        c.drawRect(x, y, x + dp(5f), y + dp(50f), fill)
        textAt(c, "RACE ENGINEER", x + dp(14f), y + dp(19f), 10f, Color.rgb(255, 100, 80))
        textAt(c, msg, x + dp(14f), y + dp(39f), 12f, Color.WHITE)
    }

    private fun drawTouchControls(c: Canvas, w: Float, h: Float) {
        if (controller.paused) return
        val s = controller.currSnap
        if (s[Snap.RACE_PHASE].toInt() == Snap.PHASE_FINISHED) return
        // Left steering pad
        val padW = dp(170f)
        val padH = dp(118f)
        val padL = dp(16f)
        val padT = h - padH - dp(16f)
        steerCenterX = padL + padW * 0.5f
        steerRadius = padW * 0.5f
        roundRect(c, padL, padT, padL + padW, padT + padH, dp(14f), Color.argb(105, 12, 16, 24))
        stroke.color = Color.argb(90, 190, 204, 222); stroke.strokeWidth = dp(1f)
        c.drawRoundRect(padL, padT, padL + padW, padT + padH, dp(14f), dp(14f), stroke)
        val steer = controller.analogSteer
        val cx = steerCenterX
        val cy = padT + padH * 0.5f
        // Knob
        fill.color = Color.argb(200, 225, 6, 0)
        c.drawCircle(cx + steer * (padW * 0.32f), cy, dp(22f), fill)
        textAt(c, "◀", padL + dp(16f), cy + dp(8f), 22f, Color.argb(160, 255, 255, 255))
        textAt(c, "▶", padL + padW - dp(16f), cy + dp(8f), 22f, Color.argb(160, 255, 255, 255), Paint.Align.RIGHT)
        textAt(c, "STEER", cx, padT + dp(16f), 9f, Color.rgb(160, 176, 198), Paint.Align.CENTER)
        addZone("pad_steer", -1, 0, padL, padT, padL + padW, padT + padH)

        // Right pedals
        val pedalW = dp(82f)
        val pedalH = dp(128f)
        val bL = w - pedalW * 2 - dp(30f)
        val bT = h - pedalH - dp(16f)
        val brakeCol = if (controller.brakeHeld) Color.argb(230, 210, 30, 24) else Color.argb(150, 78, 20, 20)
        val throttCol = if (controller.throttleHeld) Color.argb(235, 24, 178, 90) else Color.argb(150, 16, 66, 38)
        roundRect(c, bL, bT, bL + pedalW, bT + pedalH, dp(10f), brakeCol)
        textAt(c, "BRAKE", bL + pedalW * 0.5f, bT + pedalH * 0.5f + dp(6f), 14f, Color.WHITE, Paint.Align.CENTER)
        roundRect(c, bL + pedalW + dp(12f), bT, bL + pedalW * 2 + dp(12f), bT + pedalH, dp(10f), throttCol)
        textAt(c, "THROTTLE", bL + pedalW * 1.5f + dp(12f), bT + pedalH * 0.5f + dp(6f), 13f, Color.WHITE, Paint.Align.CENTER)
        addZone("pad_brake", -2, 0, bL, bT, bL + pedalW, bT + pedalH)
        addZone("pad_throttle", -3, 0, bL + pedalW + dp(12f), bT, bL + pedalW * 2 + dp(12f), bT + pedalH)
    }

    private fun drawWheelHud(c: Canvas, w: Float, h: Float, speed: Float, gear: Int, rpm: Float,
                             s: FloatArray, alpha: Float) {
        val cx = w * 0.5f
        val cy = h - dp(20f)
        val radius = dp(104f)
        // Dark arc panel
        stroke.color = Color.argb(190, 8, 12, 18)
        stroke.strokeWidth = dp(12f)
        c.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, -165f, 150f, false, stroke)
        // RPM segments
        val segs = 15
        val frac = (rpm / 15000f).coerceIn(0f, 1f)
        for (i in 0 until segs) {
            val f = (i + 0.5f) / segs
            val ang = 195f - f * 150f
            val rad = Math.toRadians(ang.toDouble())
            val lax = cx + (cos(rad) * radius).toFloat()
            val lay = cy + (sin(rad) * radius).toFloat()
            val col = when {
                f < 0.55f -> if (f < frac) Color.rgb(40, 220, 110) else Color.argb(100, 30, 70, 45)
                f < 0.82f -> if (f < frac) Color.rgb(245, 200, 40) else Color.argb(100, 80, 66, 20)
                else -> if (f < frac) Color.rgb(255, 40, 30) else Color.argb(100, 80, 26, 22)
            }
            fill.color = col
            c.drawCircle(lax, lay, dp(4.6f), fill)
        }
        // Gear / speed
        roundRect(c, cx - dp(66f), cy - dp(112f), cx + dp(66f), cy - dp(30f), dp(8f), Color.argb(215, 8, 12, 18))
        textAt(c, if (gear in 1..8) gear.toString() else "N", cx - dp(18f), cy - dp(48f), 42f, Color.WHITE, Paint.Align.CENTER, italic)
        textAt(c, "%d".format(speed.toInt()), cx + dp(28f), cy - dp(62f), 24f, Color.rgb(255, 235, 150), Paint.Align.CENTER, mono)
        textAt(c, "KM/H", cx + dp(28f), cy - dp(46f), 8f, Color.rgb(160, 176, 198), Paint.Align.CENTER)
        // ERS + inputs bars
        val barW = dp(170f)
        val bx = cx - barW * 0.5f
        val by = cy - dp(24f)
        roundRect(c, bx, by, bx + barW, by + dp(8f), dp(3f), Color.argb(200, 20, 28, 40))
        val ers = s[Snap.ERS_PCT].coerceIn(0f, 100f) / 100f
        fill.color = Color.rgb(255, 210, 50)
        c.drawRect(bx, by, bx + barW * ers, by + dp(8f), fill)
        textAt(c, "ERS %d%%".format((ers * 100).toInt()), cx, by - dp(4f), 9f, Color.rgb(255, 220, 110), Paint.Align.CENTER)
        val mode = s[Snap.ERS_MODE].toInt()
        val modeName = when (mode) { 0 -> "LOW"; 1 -> "MEDIUM"; 2 -> "HOTLAP"; 3 -> "OVERTAKE"; else -> "AUTO" }
        textAt(c, modeName, cx, by + dp(22f), 9f, Color.rgb(150, 200, 255), Paint.Align.CENTER)
        // DRS badge
        val drs = s[Snap.DRS_STATE].toInt()
        if (drs > 0) {
            val dc = if (drs == 2) Color.rgb(30, 220, 100) else Color.rgb(240, 200, 60)
            roundRect(c, cx + dp(74f), cy - dp(108f), cx + dp(122f), cy - dp(78f), dp(4f), Color.argb(220, 10, 16, 22))
            textAt(c, "DRS", cx + dp(98f), cy - dp(86f), 12f, dc, Paint.Align.CENTER)
        }
        // Quick action buttons left of wheel: ERS, DRS, PIT
        val bw = dp(58f)
        val bh = dp(34f)
        val y = cy - dp(120f)
        val qx = cx - dp(268f)
        drawButton(c, qx, y, qx + bw, y + bh, "ERS", Actions.ERS, small = true)
        drawButton(c, qx + bw + dp(5f), y, qx + bw * 2 + dp(5f), y + bh, "DRS", Actions.DRS, small = true,
            accent = drs == 2)
        drawButton(c, qx + (bw + dp(5f)) * 2, y, qx + bw * 3 + dp(10f), y + bh, "PIT", Actions.PIT_REQUEST, small = true,
            accent = s[Snap.PIT_REQUESTED] > 0.5f)
        val pitState = s[Snap.PIT_STATE].toInt()
        if (pitState > 0) {
            textAt(c, if (pitState == Snap.PIT_IN_BOX) "IN PIT BOX %.1fs".format(s[Snap.PIT_TIMER]) else "PIT LANE",
                qx + bw * 1.5f, y - dp(6f), 10f, Color.rgb(90, 235, 130), Paint.Align.CENTER)
        }
    }

    private fun drawMfd(c: Canvas, w: Float, h: Float, s: FloatArray) {
        val l = dp(22f)
        val t = dp(196f)
        val r = dp(352f)
        val b = dp(566f)
        roundRect(c, l, t, r, b, dp(8f), Color.argb(232, 10, 14, 22))
        stroke.color = Color.rgb(225, 6, 0); stroke.strokeWidth = dp(1.4f)
        c.drawRoundRect(l, t, r, b, dp(8f), dp(8f), stroke)
        textAt(c, "MFD  ·  CAR MANAGEMENT", l + dp(14f), t + dp(24f), 13f, Color.rgb(255, 90, 70))
        val mode = s[Snap.ERS_MODE].toInt()
        val modeName = when (mode) { 0 -> "LOW"; 1 -> "MEDIUM"; 2 -> "HOTLAP"; 3 -> "OVERTAKE"; else -> "AUTO" }
        var y = t + dp(54f)
        val rowH = dp(40f)
        textAt(c, "ERS MODE", l + dp(14f), y, 11f, Color.rgb(170, 186, 208))
        textAt(c, modeName, l + dp(110f), y, 13f, Color.WHITE)
        drawButton(c, r - dp(76f), y - dp(20f), r - dp(12f), y + dp(12f), "CYCLE", Actions.ERS, small = true)
        y += rowH
        textAt(c, "ERS STORE", l + dp(14f), y, 11f, Color.rgb(170, 186, 208))
        textAt(c, "%d%%".format(s[Snap.ERS_PCT].toInt()), l + dp(110f), y, 13f, Color.rgb(255, 220, 90))
        y += rowH
        val comp = s[Snap.PIT_NEXT_COMPOUND].toInt().coerceIn(0, 4)
        textAt(c, "NEXT TYRE", l + dp(14f), y, 11f, Color.rgb(170, 186, 208))
        textAt(c, GameController.COMPOUND_NAMES[comp], l + dp(110f), y, 13f, compoundColor(comp))
        drawButton(c, r - dp(76f), y - dp(20f), r - dp(12f), y + dp(12f), "CHANGE", Actions.NEXT_TYRE, small = true)
        y += rowH
        textAt(c, "WING REPAIR", l + dp(14f), y, 11f, Color.rgb(170, 186, 208))
        textAt(c, if (s[Snap.PIT_WING_REPAIR] > 0.5f) "ON" else "OFF", l + dp(110f), y, 13f,
            if (s[Snap.PIT_WING_REPAIR] > 0.5f) Color.rgb(80, 235, 130) else Color.rgb(170, 180, 196))
        drawButton(c, r - dp(76f), y - dp(20f), r - dp(12f), y + dp(12f), "TOGGLE", Actions.WING_REPAIR, small = true)
        y += rowH
        textAt(c, "PIT LIMITER", l + dp(14f), y, 11f, Color.rgb(170, 186, 208))
        textAt(c, if (s[Snap.PIT_LIMITER] > 0.5f) "80 KM/H" else "OFF", l + dp(110f), y, 13f,
            if (s[Snap.PIT_LIMITER] > 0.5f) Color.rgb(245, 200, 50) else Color.rgb(170, 180, 196))
        drawButton(c, r - dp(76f), y - dp(20f), r - dp(12f), y + dp(12f), "TOGGLE", Actions.PIT_LIMITER, small = true)
        y += rowH
        textAt(c, "PIT REQUEST", l + dp(14f), y, 11f, Color.rgb(170, 186, 208))
        textAt(c, if (s[Snap.PIT_REQUESTED] > 0.5f) "BOX THIS LAP" else "STAY OUT", l + dp(110f), y, 12f,
            if (s[Snap.PIT_REQUESTED] > 0.5f) Color.rgb(245, 200, 50) else Color.rgb(170, 180, 196))
        drawButton(c, r - dp(76f), y - dp(20f), r - dp(12f), y + dp(12f), "TOGGLE", Actions.PIT_REQUEST, small = true)
        y += rowH
        textAt(c, "WEATHER", l + dp(14f), y, 11f, Color.rgb(170, 186, 208))
        textAt(c, "RAIN %.0f%%".format(s[Snap.WEATHER_RAIN] * 100f), l + dp(110f), y, 12f, Color.rgb(130, 195, 255))
        drawButton(c, r - dp(76f), y - dp(20f), r - dp(12f), y + dp(12f), "CYCLE", Actions.WEATHER_CYCLE, small = true)
        y += rowH
        drawButton(c, l + dp(14f), y - dp(14f), r - dp(14f), y + dp(20f), "FINISH SESSION NOW", Actions.FINISH_NOW, small = true)
        if (controller.currentSession == Snap.SESSION_QUALIFYING) {
            y += rowH
            drawButton(c, l + dp(14f), y - dp(14f), r - dp(14f), y + dp(20f), "SKIP QUALI SEGMENT", Actions.SKIP_QUALI, small = true)
        }
    }

    private fun drawPaused(c: Canvas, w: Float, h: Float) {
        zones.clear()
        fill.color = Color.argb(170, 4, 6, 10)
        c.drawRect(0f, 0f, w, h, fill)
        textAt(c, "PAUSED", w * 0.5f, h * 0.36f, 44f, Color.WHITE, Paint.Align.CENTER, italic)
        val bw = dp(250f)
        val bh = dp(50f)
        val x = (w - bw) * 0.5f
        drawButton(c, x, h * 0.44f, x + bw, h * 0.44f + bh, "RESUME", Actions.RESUME, accent = true)
        drawButton(c, x, h * 0.44f + bh + dp(14f), x + bw, h * 0.44f + bh * 2 + dp(14f), "RESTART SESSION", Actions.RESTART)
        drawButton(c, x, h * 0.44f + bh * 2 + dp(28f), x + bw, h * 0.44f + bh * 3 + dp(28f), "MAIN MENU", Actions.TO_MENU)
    }

    private fun drawFinished(c: Canvas, w: Float, h: Float, s: FloatArray, session: Int) {
        zones.clear()
        fill.color = Color.argb(210, 4, 6, 10)
        c.drawRect(0f, 0f, w, h, fill)
        val retired = s[Snap.RETIRED] > 0.5f
        val title = when {
            retired -> "RETIRED"
            session == Snap.SESSION_QUALIFYING -> "QUALIFYING CLASSIFICATION"
            session == Snap.SESSION_PRACTICE -> "PRACTICE CLASSIFICATION"
            session == Snap.SESSION_TIME_TRIAL -> "TIME TRIAL RESULT"
            else -> "RACE CLASSIFICATION"
        }
        textAt(c, title, w * 0.5f, dp(58f), 30f, Color.WHITE, Paint.Align.CENTER, italic)
        val panelL = w * 0.5f - dp(520f)
        val panelR = w * 0.5f + dp(520f)
        val top = dp(78f)
        val rowH = dp(29f)
        buildOrder(s, controller.alpha)
        val totalCars = s[Snap.TOTAL_CARS].toInt().coerceIn(1, 20)
        val rows = if (session == Snap.SESSION_TIME_TRIAL) 1 else min(totalCars, 20)
        val col2L = w * 0.5f + dp(8f)
        for (k in 0 until rows) {
            val car = order[k]
            val isSecond = k >= 10
            val col = if (isSecond) k - 10 else k
            val x = if (isSecond) col2L else panelL
            val y = top + col * rowH
            val pos = s[Snap.car(car, Snap.CAR_POSITION)].toInt()
            val team = s[Snap.car(car, Snap.CAR_TEAM)].toInt().coerceIn(0, 9)
            roundRect(c, x, y, x + dp(504f), y + rowH - dp(3f), dp(3f),
                if (car == 0) Color.argb(200, 70, 18, 18) else Color.argb(170, 20, 26, 36))
            fill.color = GameController.TEAM_COLORS[team]
            c.drawRect(x + dp(4f), y + dp(4f), x + dp(8f), y + rowH - dp(7f), fill)
            paintText(mono, 13f, Color.WHITE, Paint.Align.LEFT)
            c.drawText("$pos", x + dp(14f), y + dp(19f), mono)
            textAt(c, GameController.DRIVER_SHORTS[car % 20], x + dp(46f), y + dp(19f), 12f, Color.WHITE)
            textAt(c, GameController.TEAM_NAMES[team], x + dp(98f), y + dp(19f), 11f, Color.rgb(190, 204, 222))
            val comp = s[Snap.car(car, Snap.CAR_COMPOUND)].toInt().coerceIn(0, 4)
            fill.color = compoundColor(comp)
            c.drawCircle(x + dp(266f), y + dp(13f), dp(8f), fill)
            val retiredCar = s[Snap.car(car, Snap.CAR_RETIRED)] > 0.5f
            val timeVal = s[Snap.car(car, Snap.CAR_FINISH_TIME)]
            val gapVal = s[Snap.car(car, Snap.CAR_GAP_LEADER)]
            val tStr = when {
                retiredCar -> "DNF"
                timeVal > 0f -> fmtLap(timeVal)
                pos <= 1 -> "WINNER"
                else -> fmtGap(gapVal)
            }
            textAt(c, tStr, x + dp(496f), y + dp(19f), 11f,
                if (retiredCar) Color.rgb(255, 80, 70) else Color.rgb(235, 240, 250), Paint.Align.RIGHT, mono)
            val best = s[Snap.car(car, Snap.CAR_BEST_LAP)]
            if (best > 0f) textAt(c, "BEST " + fmtLap(best), x + dp(300f), y + dp(19f), 9f, Color.rgb(160, 190, 220), Paint.Align.LEFT, mono)
        }
        // Player stats
        val py = top + min(rows, 10).coerceAtLeast(1) * rowH + dp(14f)
        val ready = if (controller.careerStage == 0) "CONTINUE TO QUALIFYING" else if (controller.careerStage == 1) "CONTINUE TO GRAND PRIX" else ""
        val bw = dp(240f)
        val bh = dp(46f)
        val y = h - dp(74f)
        if (controller.careerStage >= 0 && controller.careerStage < 2) {
            drawButton(c, w * 0.5f - bw - dp(10f), y, w * 0.5f - dp(10f), y + bh, ready, Actions.CONTINUE_CAREER, accent = true)
            drawButton(c, w * 0.5f + dp(10f), y, w * 0.5f + bw + dp(10f), y + bh, "MAIN MENU", Actions.TO_MENU)
        } else {
            drawButton(c, w * 0.5f - bw * 1.05f - dp(8f), y, w * 0.5f - dp(8f), y + bh, "RESTART", Actions.RESTART)
            drawButton(c, w * 0.5f + dp(8f), y, w * 0.5f + dp(8f) + bw * 0.8f, y + bh, "MAIN MENU", Actions.TO_MENU)
        }
        textAt(c, "BEST LAP ${fmtLap(s[Snap.BEST_LAP])}   ·   P${s[Snap.POSITION].toInt()}   ·   PIT STOPS ${s[Snap.PIT_STOPS].toInt()}",
            w * 0.5f, py, 12f, Color.rgb(220, 230, 244), Paint.Align.CENTER, mono)
    }

    // ------------------------------------------------------------------
    // Touch handling
    // ------------------------------------------------------------------
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val idx = event.actionIndex
        val id = event.getPointerId(idx)
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val x = event.getX(idx)
                val y = event.getY(idx)
                var handled = false
                // Hold zones first
                for (z in zones) {
                    if (z.action < 0 && z.rect.contains(x, y)) {
                        pointerRoles[id] = z.id
                        when (z.id) {
                            "pad_steer" -> {
                                steerPointer = id
                                updateSteerFromX(x)
                            }
                            "pad_throttle" -> controller.throttleHeld = true
                            "pad_brake" -> controller.brakeHeld = true
                        }
                        handled = true
                        break
                    }
                }
                if (!handled) {
                    for (i in zones.indices.reversed()) {
                        val z = zones[i]
                        if (z.action >= 0 && z.rect.contains(x, y)) {
                            dispatch(z.action, z.arg)
                            pressFeedback()
                            handled = true
                            break
                        }
                    }
                }
                return if (handled) true else super.onTouchEvent(event)
            }
            MotionEvent.ACTION_MOVE -> {
                val steerPtr = event.findPointerIndex(steerPointer)
                if (steerPointer >= 0 && steerPtr >= 0) {
                    updateSteerFromX(event.getX(steerPtr))
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val role = pointerRoles.remove(id)
                if (role != null) {
                    when (role) {
                        "pad_steer" -> {
                            if (steerPointer == id || action == MotionEvent.ACTION_CANCEL) {
                                steerPointer = -1
                                controller.analogSteer = 0f
                            }
                        }
                        "pad_throttle" -> controller.throttleHeld = false
                        "pad_brake" -> controller.brakeHeld = false
                    }
                }
                if (action == MotionEvent.ACTION_CANCEL) {
                    controller.throttleHeld = false
                    controller.brakeHeld = false
                    controller.analogSteer = 0f
                    steerPointer = -1
                    pointerRoles.clear()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateSteerFromX(x: Float) {
        val radius = max(dp(70f), steerRadius)
        val s = ((x - steerCenterX) / (radius * 0.78f)).coerceIn(-1f, 1f)
        controller.analogSteer = if (abs(s) < 0.07f) 0f else s
    }

    private fun pressFeedback() {
        pressedFlash = System.currentTimeMillis()
        performClick()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun dispatch(action: Int, arg: Int) {
        if (action == 100) {
            renderer.cycleCamera()
            return
        }
        controller.handleAction(action, arg)
    }
}
