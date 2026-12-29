package com.example.rusthello

import android.app.Activity
import android.content.res.AssetManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout

class MainActivity : Activity() {
    companion object {
        @Volatile var appAssets: AssetManager? = null
        init {
            System.loadLibrary("rust_core")
        }
    }

    lateinit var controller: GameController
    lateinit var glView: GameGLSurfaceView
    lateinit var hud: HudOverlayView
    lateinit var renderer: GameRenderer

    external fun greetFromRust(name: String): String
    external fun addFromRust(a: Int, b: Int): Int

    external fun nativeStep(dt: Float)
    external fun nativeSetInputs(throttle: Float, brake: Float, steer: Float)
    external fun nativeCycleErsMode()
    external fun nativeToggleDrs()
    external fun nativeSelectCompound(compound: Int)
    external fun nativeStartSession(mode: Int)
    external fun nativeResetCar()
    external fun nativeShiftUp()
    external fun nativeShiftDown()
    external fun nativeSetManualGearbox(manual: Boolean)
    external fun nativeSnapshot(): FloatArray
    external fun nativeTrackGeometry(): FloatArray

    external fun nativeStartWeekend(session: Int, circuit: Int, distanceMode: Int)
    external fun nativeSetSetup(setup: FloatArray)
    external fun nativeSetWeatherRain(rain: Float)
    external fun nativeTriggerFlag(flag: Int, duration: Float)
    external fun nativeSkipQualiSegment()
    external fun nativeFinishSessionNow()
    external fun nativeTogglePitRequest()
    external fun nativeTogglePitLimiter()
    external fun nativeToggleWingRepair()
    external fun nativeSelectNextCompound(compound: Int)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appAssets = assets
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        controller = GameController(this)
        renderer = GameRenderer(controller)
        glView = GameGLSurfaceView(this, controller, renderer)
        hud = HudOverlayView(this, controller, renderer)
        val root = FrameLayout(this)
        root.addView(glView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(hud, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        hud.requestFocus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    private fun hideSystemUi() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
    }

    override fun onResume() {
        super.onResume()
        appAssets = assets
        glView.onResume()
        controller.onResume()
        hideSystemUi()
    }

    override fun onPause() {
        controller.onPause()
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        controller.release()
        super.onDestroy()
    }
}
