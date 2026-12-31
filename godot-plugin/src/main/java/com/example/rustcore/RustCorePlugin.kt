package com.example.rustcore

import com.example.rusthello.MainActivity
import org.godotengine.godot.Godot
import org.godotengine.godot.plugin.GodotPlugin
import org.godotengine.godot.plugin.UsedByGodot

class RustCorePlugin(godot: Godot) : GodotPlugin(godot) {

    companion object {
        private var lastErrorStr: String = ""
        init {
            try {
                System.loadLibrary("rust_core")
            } catch (e: UnsatisfiedLinkError) {
                lastErrorStr = "Failed to load librust_core: ${e.message}"
            } catch (e: Throwable) {
                lastErrorStr = "Error loading librust_core: ${e.message}"
            }
        }
    }

    override fun getPluginName(): String {
        return "RustCorePlugin"
    }

    // Delegate to the MainActivity JNI bridge whose external funs match the
    // Rust JNI export names Java_com_example_rusthello_MainActivity_*.
    private val rustMain = MainActivity()

    @UsedByGodot
    fun getLastError(): String {
        return lastErrorStr
    }

    @UsedByGodot
    fun startSession(mode: Int) {
        try {
            rustMain.nativeStartSession(mode)
        } catch (e: Throwable) {
            lastErrorStr = "startSession err: ${e.message}"
        }
    }

    @UsedByGodot
    fun startWeekend(session: Int, circuit: Int, distanceMode: Int) {
        try {
            rustMain.nativeStartWeekend(session, circuit, distanceMode)
        } catch (e: Throwable) {
            lastErrorStr = "startWeekend err: ${e.message}"
        }
    }

    @UsedByGodot
    fun setInputs(steer: Float, throttle: Float, brake: Float, clutch: Float) {
        try {
            rustMain.nativeSetInputs(throttle, brake, steer)
        } catch (e: Throwable) {
            lastErrorStr = "setInputs err: ${e.message}"
        }
    }

    @UsedByGodot
    fun cycleErsMode() {
        try {
            rustMain.nativeCycleErsMode()
        } catch (e: Throwable) {
            lastErrorStr = "cycleErsMode err: ${e.message}"
        }
    }

    @UsedByGodot
    fun toggleDrs() {
        try {
            rustMain.nativeToggleDrs()
        } catch (e: Throwable) {
            lastErrorStr = "toggleDrs err: ${e.message}"
        }
    }

    @UsedByGodot
    fun shiftGear(delta: Int) {
        try {
            if (delta > 0) rustMain.nativeShiftUp()
            else if (delta < 0) rustMain.nativeShiftDown()
        } catch (e: Throwable) {
            lastErrorStr = "shiftGear err: ${e.message}"
        }
    }

    @UsedByGodot
    fun selectCompound(index: Int) {
        try {
            rustMain.nativeSelectCompound(index)
        } catch (e: Throwable) {
            lastErrorStr = "selectCompound err: ${e.message}"
        }
    }

    @UsedByGodot
    fun togglePitLimiter() {
        try {
            rustMain.nativeTogglePitLimiter()
        } catch (e: Throwable) {
            lastErrorStr = "togglePitLimiter err: ${e.message}"
        }
    }

    @UsedByGodot
    fun resetCar() {
        try {
            rustMain.nativeResetCar()
        } catch (e: Throwable) {
            lastErrorStr = "resetCar err: ${e.message}"
        }
    }

    @UsedByGodot
    fun getSnapshot(): FloatArray {
        return try {
            rustMain.nativeSnapshot()
        } catch (e: Throwable) {
            lastErrorStr = "getSnapshot err: ${e.message}"
            FloatArray(0)
        }
    }

    @UsedByGodot
    fun stepAndGetSnapshot(dt: Float): FloatArray {
        return try {
            rustMain.nativeStep(dt)
            rustMain.nativeSnapshot()
        } catch (e: Throwable) {
            lastErrorStr = "stepAndGetSnapshot err: ${e.message}"
            FloatArray(0)
        }
    }

    @UsedByGodot
    fun getTrackGeometry(): FloatArray {
        return try {
            rustMain.nativeTrackGeometry()
        } catch (e: Throwable) {
            lastErrorStr = "getTrackGeometry err: ${e.message}"
            FloatArray(0)
        }
    }
}
