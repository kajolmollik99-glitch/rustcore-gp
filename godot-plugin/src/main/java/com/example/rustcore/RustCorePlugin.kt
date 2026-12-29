package com.example.rustcore

import android.app.Activity
import org.godotengine.plugin.godotplugin.GodotPlugin
import org.godotengine.plugin.godotplugin.UsedByGodot

class RustCorePlugin(activity: Activity?) : GodotPlugin(activity) {

    override fun getPluginName(): String {
        return "RustCorePlugin"
    }

    private val rustMain = com.example.rusthello.MainActivity()

    @UsedByGodot
    fun startSession(mode: Int) {
        rustMain.nativeStartSession(mode)
    }

    @UsedByGodot
    fun setInputs(steer: Float, throttle: Float, brake: Float, clutch: Float) {
        rustMain.nativeSetInputs(throttle, brake, steer)
    }

    @UsedByGodot
    fun cycleErsMode() {
        rustMain.nativeCycleErsMode()
    }

    @UsedByGodot
    fun toggleDrs() {
        rustMain.nativeToggleDrs()
    }

    @UsedByGodot
    fun shiftGear(delta: Int) {
        if (delta > 0) rustMain.nativeShiftUp()
        else if (delta < 0) rustMain.nativeShiftDown()
    }

    @UsedByGodot
    fun selectCompound(index: Int) {
        rustMain.nativeSelectCompound(index)
    }

    @UsedByGodot
    fun togglePitLimiter() {
        rustMain.nativeTogglePitLimiter()
    }

    @UsedByGodot
    fun resetCar() {
        rustMain.nativeResetCar()
    }

    @UsedByGodot
    fun stepAndGetSnapshot(dt: Float): FloatArray {
        rustMain.nativeStep(dt)
        return rustMain.nativeSnapshot()
    }

    @UsedByGodot
    fun getTrackGeometry(): FloatArray {
        return rustMain.nativeTrackGeometry()
    }

    @UsedByGodot
    fun startWeekend(session: Int, circuit: Int, distanceMode: Int) {
        rustMain.nativeStartWeekend(session, circuit, distanceMode)
    }
}
