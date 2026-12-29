package com.example.rusthello

class MainActivity {
    companion object {
        init {
            System.loadLibrary("rust_core")
        }
    }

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
}
