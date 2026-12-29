package com.example.rusthello

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.WindowManager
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

    private lateinit var gameView: GameView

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
        gameView = GameView(this)
        setContentView(gameView)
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
        if (::gameView.isInitialized) gameView.onHostResume()
    }

    override fun onPause() {
        if (::gameView.isInitialized) gameView.onHostPause()
        super.onPause()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (::gameView.isInitialized && gameView.handleBack()) return
        super.onBackPressed()
    }
}
