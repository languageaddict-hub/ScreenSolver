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
import android.widget.Button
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
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3B82F6"))
                cornerRadius = dp(24).toFloat()
            }
            elevation = dp(6).toFloat()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(20)
            y = dp(200)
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
                        if (!moved && !isBusy) solveCurrentScreen()
                        return true
                    }
                }
                return false
            }
        })

        bubbleView = bubble
        windowManager.addView(bubble, params)
    }

    private fun solveCurrentScreen() {
        val prefs = getSharedPreferences("solver_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("api_key", "")?.trim().orEmpty()
        val mode = prefs.getString("mode", "Step-by-Step") ?: "Step-by-Step"

        if (apiKey.isEmpty()) {
            showAnswerCard("No API Key found.\nOpen Screen Solver and paste your Gemini API key first.")
            return
        }

        val screenText = collectAllScreenText()
        if (screenText.isBlank()) {
            showAnswerCard("Could not read any text on this screen.\n(Some games, images, or protected apps don't expose text to Accessibility.)")
            return
        }

        isBusy = true
        showAnswerCard("Reading screen text and solving ($mode)...")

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

        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()

        if (!text.isNullOrEmpty()) {
            sb.appendLine(text)
        } else if (!desc.isNullOrEmpty()) {
            sb.appendLine(desc)
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            extractNodeText(child, sb)
        }
    }

    private fun callGemini(apiKey: String, mode: String, screenText: String): String {
        val styleInstruction = when (mode) {
            "Quick Answer" -> "Give only the shortest, most direct answer for each question."
            "Code / Debug" -> "Focus on code bugs, syntax fixes, and clean corrected snippets."
            else -> "Give the direct answer followed by clear step-by-step reasoning."
        }

        val prompt = """
            Below is all text captured from an Android phone screen.
            Find EVERY question, quiz item, math problem, or error message in this text and answer each one.
            Mode: $styleInstruction

            --- SCREEN TEXT ---
            $screenText
        """.trimIndent()

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
        }

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-4-hydrogen:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
        }

        conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()

        if (code !in 200..299) {
            return "API Error ($code):\n$body"
        }

        val candidates = JSONObject(body).optJSONArray("candidates") ?: return "No answer returned."
        val parts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        return parts.getJSONObject(0).optString("text", "Empty response.").trim()
    }

    private fun showAnswerCard(text: String) {
        if (cardView == null) {
            val answerTv = TextView(this).apply {
                setTextColor(Color.parseColor("#111827"))
                textSize = 14f
                setTextIsSelectable(true)
            }
            answerTextView = answerTv

            val scroll = ScrollView(this).apply { addView(answerTv) }

            val copyBtn = Button(this).apply {
                this.text = "Copy"
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Answer", answerTv.text))
                    Toast.makeText(this@ScreenSolverAccessibilityService, "Copied!", Toast.LENGTH_SHORT).show()
                }
            }

            val closeBtn = Button(this).apply {
                this.text = "Close"
                setOnClickListener { cardView?.visibility = View.GONE }
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(copyBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(closeBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(12))
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), Color.parseColor("#D1D5DB"))
                }
                elevation = dp(10).toFloat()
                addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                addView(btnRow)
            }

            val params = WindowManager.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.92f).toInt(),
                (resources.displayMetrics.heightPixels * 0.45f).toInt(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(32)
            }

            cardView = card
            windowManager.addView(card, params)
        }

        answerTextView?.text = text
        cardView?.visibility = View.VISIBLE
    }

    private fun removeOverlays() {
        runCatching { bubbleView?.let { windowManager.removeView(it) } }
        runCatching { cardView?.let { windowManager.removeView(it) } }
        bubbleView = null
        cardView = null
    }
}
