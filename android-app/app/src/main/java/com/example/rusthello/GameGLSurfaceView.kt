package com.example.rusthello

import android.opengl.GLSurfaceView
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Surface
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * ES 3.0 surface with MSAA config selection (desired -> 2x -> none), render-scale
 * buffer sizing (ULTRA capped at 1220p short side, BALANCED 0.85x) and a request for
 * the highest display refresh rate up to 120 Hz.
 */
class GameGLSurfaceView(
    private val activity: MainActivity,
    private val controller: GameController,
    val preset: GraphicsPreset
) : GLSurfaceView(activity) {

    companion object {
        private const val TAG = "RustCoreGP"
        private const val MAX_REFRESH_HZ = 120f
        private const val SHORT_SIDE_CAP = 1220

        // EGL 1.2/1.4 tokens not all exposed by EGL10.
        private const val EGL_RENDERABLE_TYPE = 0x3040
        private const val EGL_OPENGL_ES2_BIT = 0x0004
        private const val EGL_SAMPLE_BUFFERS = 0x3032
        private const val EGL_SAMPLES = 0x3031
    }

    private var targetRefreshRate = MAX_REFRESH_HZ

    /** EGL config chooser that requests MSAA and gracefully falls back. */
    private class MsaaConfigChooser(private val desiredSamples: Int) : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            val candidates = ArrayList<Int>(3)
            if (desiredSamples > 0) candidates.add(desiredSamples)
            if (desiredSamples > 2) candidates.add(2)
            candidates.add(0)
            for (samples in candidates) {
                val config = tryChoose(egl, display, samples, true)
                if (config != null) return config
                val noAlpha = tryChoose(egl, display, samples, false)
                if (noAlpha != null) return noAlpha
            }
            // Minimal fallback for unusual GPUs.
            val attrs = intArrayOf(
                EGL10.EGL_RED_SIZE, 5,
                EGL10.EGL_GREEN_SIZE, 6,
                EGL10.EGL_BLUE_SIZE, 5,
                EGL10.EGL_DEPTH_SIZE, 16,
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL10.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (egl.eglChooseConfig(display, attrs, configs, 1, num) && num[0] > 0 && configs[0] != null) {
                return configs[0]!!
            }
            throw IllegalStateException("No suitable EGL config found")
        }

        private fun tryChoose(egl: EGL10, display: EGLDisplay, samples: Int, alpha: Boolean): EGLConfig? {
            val attrs = intArrayOf(
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_ALPHA_SIZE, if (alpha) 8 else 0,
                EGL10.EGL_DEPTH_SIZE, 24,
                EGL10.EGL_STENCIL_SIZE, 0,
                EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0,
                EGL_SAMPLES, samples,
                EGL10.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (egl.eglChooseConfig(display, attrs, configs, 1, num) && num[0] > 0 && configs[0] != null) {
                return configs[0]
            }
            return null
        }
    }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(MsaaConfigChooser(preset.msaaSamples))
        setPreserveEGLContextOnPause(true)
        val renderer = GameRenderer(activity, controller, preset)
        controller.renderer = renderer
        setRenderer(renderer)
        setRenderMode(RENDERMODE_CONTINUOUSLY)
        isFocusable = true
        applyHighRefreshRate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyHighRefreshRate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        var rw = (w * preset.renderScale).roundToInt().coerceAtLeast(1)
        var rh = (h * preset.renderScale).roundToInt().coerceAtLeast(1)
        val shortSide = min(rw, rh)
        if (shortSide > SHORT_SIDE_CAP) {
            val f = SHORT_SIDE_CAP.toFloat() / shortSide
            rw = (rw * f).roundToInt().coerceAtLeast(1)
            rh = (rh * f).roundToInt().coerceAtLeast(1)
        }
        holder.setFixedSize(rw, rh)
    }

    /**
     * Ask the display/compositor for the highest mode up to 120 Hz, preferring the
     * current resolution, and pass the target rate to Surface.setFrameRate on API 30+.
     */
    @Suppress("DEPRECATION")
    fun applyHighRefreshRate() {
        try {
            val wm = activity.windowManager
            val display = wm.defaultDisplay
            val current: Display.Mode = display.mode
            var best: Display.Mode? = null
            val modes = display.supportedModes
            if (modes != null) {
                for (m in modes) {
                    if (m.refreshRate > MAX_REFRESH_HZ + 0.5f) continue
                    val candSame = m.physicalWidth == current.physicalWidth && m.physicalHeight == current.physicalHeight
                    val bestSame = best != null &&
                        best.physicalWidth == current.physicalWidth &&
                        best.physicalHeight == current.physicalHeight
                    if (best == null ||
                        (candSame && !bestSame) ||
                        (candSame == bestSame && m.refreshRate > best.refreshRate)
                    ) {
                        best = m
                    }
                }
            }
            if (best != null) {
                targetRefreshRate = min(MAX_REFRESH_HZ, best.refreshRate)
                val lp = activity.window.attributes
                if (lp.preferredDisplayModeId != best.modeId) {
                    lp.preferredDisplayModeId = best.modeId
                    activity.window.attributes = lp
                }
            } else {
                val rate = display.refreshRate
                targetRefreshRate = if (rate > 1f) min(MAX_REFRESH_HZ, rate) else MAX_REFRESH_HZ
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to select high refresh display mode: ${t.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        applyHighRefreshRate()
    }

    // Surface.setFrameRate is invoked once the surface exists (API 30+).
    override fun surfaceCreated(holder: android.view.SurfaceHolder) {
        super.surfaceCreated(holder)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                holder.surface.setFrameRate(
                    min(MAX_REFRESH_HZ, targetRefreshRate),
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
                )
            } catch (t: Throwable) {
                Log.w(TAG, "setFrameRate failed: ${t.message}")
            }
        }
    }
}
