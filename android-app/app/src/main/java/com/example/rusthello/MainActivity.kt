package com.example.rusthello

import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    external fun helloFromRust(): String

    companion object {
        init {
            System.loadLibrary("rust_core")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val textView = TextView(this).apply {
            text = helloFromRust()
            textSize = 24f
            gravity = Gravity.CENTER
        }
        setContentView(textView)
    }
}
