package com.example.screensolver

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("solver_prefs", Context.MODE_PRIVATE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
        }
        val title = TextView(this).apply {
            text = "Android Screen Solver"
            textSize = 20f
        }
        val keyInput = EditText(this).apply {
            hint = "Paste Gemini API Key (aistudio.google.com)"
            setText(prefs.getString("api_key", ""))
        }
        val modes = arrayOf("Auto (MCQ + Code)", "Multiple Choice", "Write Code", "Step-by-Step", "Quick Answer")
        val modeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, modes)
            setSelection(modes.indexOf(prefs.getString("mode", "Auto (MCQ + Code)")).coerceAtLeast(0))
        }
        val saveBtn = Button(this).apply {
            text = "Save Settings"
            setOnClickListener {
                prefs.edit()
                    .putString("api_key", keyInput.text.toString().trim())
                    .putString("mode", modeSpinner.selectedItem.toString())
                    .apply()
                Toast.makeText(this@MainActivity, "Saved!", Toast.LENGTH_SHORT).show()
            }
        }
        val enableBtn = Button(this).apply {
            text = "Open Accessibility Settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val note = TextView(this).apply {
            text = "\n1. Paste your Gemini API key and tap Save.\n2. Open Accessibility Settings -> Screen Question Solver -> ON.\n3. Tap the floating Solve bubble over any quiz, question, or coding prompt!"
            textSize = 14f
        }
        root.addView(title); root.addView(keyInput); root.addView(modeSpinner)
        root.addView(saveBtn); root.addView(enableBtn); root.addView(note)
        setContentView(root)
    }
}
