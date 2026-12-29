package com.example.rusthello

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {

    // Existing starter JNI functions (kept intact).
    external fun helloFromRust(): String
    external fun greetFromRust(name: String): String
    external fun addFromRust(a: Int, b: Int): Int

    // Racing simulation JNI API (implemented in rust-core/src/lib.rs).
    external fun nativeStep(dt: Float)
    external fun nativeSetInputs(throttle: Float, brake: Float, steer: Float)
    external fun nativeCycleErsMode()
    external fun nativeToggleDrs()
    external fun nativeSelectCompound(compound: Int)
    external fun nativeStartSession(mode: Int)
    external fun nativeResetCar()
    external fun nativeSnapshot(): FloatArray
    external fun nativeTrackGeometry(): FloatArray
    external fun nativeShiftUp()
    external fun nativeShiftDown()
    external fun nativeSetManualGearbox(manual: Boolean)

    private var glMode = false
    private var resumed = false
    private var container: FrameLayout? = null
    private var controller: GameController? = null
    private var glView: GameGLSurfaceView? = null
    private var hudView: HudOverlayView? = null
    private var legacyView: GameView? = null

    companion object {
        init {
            System.loadLibrary("rust_core")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val reqGl = am.deviceConfigurationInfo.reqGlEsVersion
        glMode = reqGl >= 0x30000

        if (glMode) {
            val c = GameController(this)
            c.graphicsPreset = GraphicsPreset.ULTRA
            controller = c

            val root = FrameLayout(this)
            container = root

            val gl = GameGLSurfaceView(this, c, c.graphicsPreset)
            glView = gl
            root.addView(gl, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))

            val hud = HudOverlayView(this, c) { preset -> swapGraphicsPreset(preset) }
            hudView = hud
            root.addView(hud, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))

            setContentView(root)
        } else {
            // Pre-ES3 GPU fallback: keep the original Canvas renderer.
            val legacy = GameView(this)
            legacyView = legacy
            setContentView(legacy)
        }
    }

    private fun swapGraphicsPreset(preset: GraphicsPreset) {
        val c = controller ?: return
        val root = container ?: return
        val old = glView
        val oldIndex = if (old != null) root.indexOfChild(old) else -1
        if (old != null) {
            try {
                old.onPause()
            } catch (_: Throwable) {
            }
            root.removeView(old)
        }
        val gl = GameGLSurfaceView(this, c, preset)
        glView = gl
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        root.addView(gl, if (oldIndex >= 0) oldIndex else 0, params)
        hudView?.bringToFront()
        if (resumed) gl.onResume()
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        resumed = true
        if (glMode) {
            controller?.onHostResume()
            glView?.onResume()
            hudView?.onHostResume()
        } else {
            legacyView?.onHostResume()
        }
    }

    override fun onPause() {
        resumed = false
        if (glMode) {
            hudView?.onHostPause()
            glView?.onPause()
            controller?.onHostPause()
        } else {
            legacyView?.onHostPause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (glMode) {
            controller?.release()
            controller = null
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (glMode) {
            if (hudView?.handleBack() == true) return
        } else if (legacyView?.handleBack() == true) {
            return
        }
        super.onBackPressed()
    }
}
