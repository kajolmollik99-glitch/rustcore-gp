package com.example.rusthello

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    external fun helloFromRust(): String
    external fun greetFromRust(name: String): String
    external fun addFromRust(a: Int, b: Int): Int

    companion object {
        init {
            System.loadLibrary("rust_core")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val title = TextView(this).apply {
            text = helloFromRust()
            textSize = 24f
            gravity = Gravity.CENTER
        }

        val nameInput = EditText(this).apply {
            hint = "Enter your name"
            inputType = InputType.TYPE_CLASS_TEXT
            gravity = Gravity.CENTER
        }

        val greetButton = Button(this).apply {
            text = "Greet from Rust"
        }

        val greetingResult = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            text = ""
        }

        val mathResult = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            text = "2 + 3 = ${addFromRust(2, 3)} (computed in Rust)"
        }

        greetButton.setOnClickListener {
            greetingResult.text = greetFromRust(nameInput.text.toString())
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(title)
            addView(nameInput, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(24) })
            addView(greetButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) })
            addView(greetingResult, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) })
            addView(mathResult, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) })
        }

        setContentView(layout)
    }
}
