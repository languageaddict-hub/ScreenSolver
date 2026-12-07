package com.example.screensolver

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.abs

class ScreenSolverAccessibilityService : AccessibilityService() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var cardView: View? = null
    private var answerTextView: TextView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var isBusy = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        showFloatingBubble()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        removeOverlays()
        executor.shutdownNow()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun showFloatingBubble() {
        if (bubbleView != null) return
        val bubble = TextView(this).apply {
            text = "Solve"
            setTextColor(Color.WHITE)
            textSize = 11.5f
            gravity = Gravity.CENTER
            alpha = 0.88f
            setPadding(dp(11), dp(6), dp(11), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2563EB"))
                cornerRadius = dp(18).toFloat()
            }
            elevation = dp(4).toFloat()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(14)
            y = dp(180)
        }

        bubble.setOnTouchListener(object : View.OnTouchListener {
            private var initX = 0
            private var initY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var moved = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = params.x
                        initY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 10 || abs(dy) > 10) moved = true
                        params.x = initX + dx
                        params.y = initY + dy
                        windowManager.updateViewLayout(v, params)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved && !isBusy) solveCurrentScreen(forceCode = false)
                        return true
                    }
                }
                return false
            }
        })

        bubbleView = bubble
        windowManager.addView(bubble, params)
    }

    private fun solveCurrentScreen(forceCode: Boolean) {
        val prefs = getSharedPreferences("solver_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("api_key", "")?.trim().orEmpty()
        val savedMode = prefs.getString("mode", "Auto (MCQ + Code)") ?: "Auto (MCQ + Code)"
        val mode = if (forceCode) "Write Code" else savedMode

        if (apiKey.isEmpty()) {
            showAnswerCard("No API Key found.\nOpen Screen Solver and save your Gemini API key first.")
            return
        }

        val screenText = collectAllScreenText()
        if (screenText.isBlank()) {
            showAnswerCard("No readable text found on this screen.")
            return
        }

        isBusy = true
        showAnswerCard(if (forceCode) "Writing code..." else "Solving ($mode)...")

        executor.execute {
            val result = try {
                callGemini(apiKey, mode, screenText)
            } catch (e: Exception) {
                "Error: ${e.message}"
            }
            mainHandler.post {
                isBusy = false
                showAnswerCard(result)
            }
        }
    }

    private fun collectAllScreenText(): String {
        val sb = StringBuilder()
        val windowList: List<AccessibilityWindowInfo> = windows ?: emptyList()

        if (windowList.isNotEmpty()) {
            for (win in windowList) {
                val root = win.root ?: continue
                if (root.packageName?.toString() == packageName) continue
                extractNodeText(root, sb)
            }
        } else {
            rootInActiveWindow?.let { root ->
                if (root.packageName?.toString() != packageName) {
                    extractNodeText(root, sb)
                }
            }
        }

        return sb.toString().trim().take(12000)
    }

    private fun extractNodeText(node: AccessibilityNodeInfo, sb: StringBuilder) {
        if (sb.length >= 12000) return

        val rawText = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        val label = if (!rawText.isNullOrEmpty()) rawText else desc

        if (!label.isNullOrEmpty()) {
            if (node.isCheckable) {
                val mark = if (node.isChecked) "[x]" else "[ ]"
                sb.appendLine("$mark $label")
            } else {
                sb.appendLine(label)
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            extractNodeText(child, sb)
        }
    }

    private fun callGemini(apiKey: String, mode: String, screenText: String): String {
        val styleInstruction = when (mode) {
            "Multiple Choice" ->
                "Identify every multiple-choice question. For each, give ONLY the exact choice letter/number + full option text (list all if multi-select), plus a 1-sentence reason."
            "Write Code" ->
                "The user requested code. Write clean, complete, runnable code that solves the problem or request on screen. Do not use placeholders. Keep explanations to 1-2 lines."
            "Quick Answer" ->
                "Give only the shortest, direct answer for each question (or exact option for multiple choice)."
            "Step-by-Step" ->
                "Answer every question clearly with brief step-by-step reasoning. For multiple choice, clearly state the exact option."
            else ->
                """
                Handle everything on screen concisely:
                - If there are multiple-choice questions (including [ ] options), state the exact correct option letter/text (or all correct options if multi-select) + a 1-line reason.
                - If the screen asks to write, complete, or fix code, write clean, complete, runnable code in the requested language.
                - Keep answers compact and easy to read on a small popup.
                """.trimIndent()
        }

        val prompt = """
            Below is text captured from an Android screen. Find every question, multiple-choice prompt, or coding request and solve it.
            Instructions:
            $styleInstruction

            --- SCREEN TEXT ---
            $screenText
        """.trimIndent()

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
        }.toString()

        val models = listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.5-flash-lite")
        var lastError = "Unknown error"

        for (model in models) {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 45000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", apiKey)
            }

            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()

            if (code in 200..299) {
                val candidates = JSONObject(body).optJSONArray("candidates") ?: return "No answer returned."
                val parts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                return parts.getJSONObject(0).optString("text", "Empty response.").trim()
            }

            lastError = "API Error ($code on $model):\n$body"
            if (code != 503 && code != 429 && code != 500) {
                return lastError
            }
        }

        return lastError
    }

    private fun makeSmallBtn(label: String, bgHex: String, textHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(textHex))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showAnswerCard(message: String) {
        if (cardView == null) {
            val answerTv = TextView(this).apply {
                setTextColor(Color.parseColor("#111827"))
                textSize = 12.5f
                setTextIsSelectable(true)
            }
            answerTextView = answerTv

            val scroll = ScrollView(this).apply { addView(answerTv) }

            val copyBtn = makeSmallBtn("Copy", "#E5E7EB", "#111827") {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Answer", answerTv.text))
                Toast.makeText(this, "Copied!", Toast.LENGTH_SHORT).show()
            }

            val codeBtn = makeSmallBtn("Write Code", "#DBEAFE", "#1D4ED8") {
                if (!isBusy) solveCurrentScreen(forceCode = true)
            }

            val closeBtn = makeSmallBtn("Close", "#FEE2E2", "#B91C1C") {
                cardView?.visibility = View.GONE
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                val lpLast = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(copyBtn, lp)
                addView(codeBtn, lp)
                addView(closeBtn, lpLast)
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), Color.parseColor("#D1D5DB"))
                }
                elevation = dp(8).toFloat()
                addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                addView(btnRow)
            }

            val params = WindowManager.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.80f).toInt(),
                (resources.displayMetrics.heightPixels * 0.25f).toInt(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(16)
            }

            cardView = card
            windowManager.addView(card, params)
        }

        answerTextView?.text = message
        cardView?.visibility = View.VISIBLE
    }

    private fun removeOverlays() {
        runCatching { bubbleView?.let { windowManager.removeView(it) } }
        runCatching { cardView?.let { windowManager.removeView(it) } }
        bubbleView = null
        cardView = null
    }
}
