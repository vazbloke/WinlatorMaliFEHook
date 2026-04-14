package com.vsxbloke.winlatormalifehook

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import android.widget.TextView
import android.view.Gravity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val textView = TextView(this).apply {
            text = "Winlator Mali FE Hook\n\nModule is installed. Enable it in LSPosed Manager."
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(40, 40, 40, 40)
        }
        
        setContentView(textView)
    }
}