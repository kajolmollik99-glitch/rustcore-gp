package com.example.rusthello

import android.content.Context
import android.opengl.GLSurfaceView
import android.view.MotionEvent

class GameGLSurfaceView(
    context: Context,
    private val controller: GameController,
    private val renderer: GameRenderer
) : GLSurfaceView(context) {

    private var lastFrameNs = 0L

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        setEGLConfigChooser(8, 8, 8, 8, 24, 0)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Touch input on the GL surface duplicates the overlay's analog steering support.
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
    }
}
