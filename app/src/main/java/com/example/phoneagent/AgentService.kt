package com.example.phoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class AgentService : AccessibilityService() {

    companion object {
        var instance: AgentService? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var barView: View? = null
    private var statusText: TextView? = null
    private var logText: TextView? = null
    private var highlightView: HighlightView? = null
    private val stepLogs = mutableListOf<String>()

    @Volatile private var running = false
    @Volatile private var paused = false

    override fun onServiceConnected() {
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { stopTask() }
    override fun onDestroy() {
        stopTask()
        instance = null
        super.onDestroy()
    }

    fun startTask(apiUrl: String, model: String, apiKey: String, task: String) {
        if (running) return
        running = true
        paused = false
        stepLogs.clear()
        showOverlays()

        thread {
            val history = mutableListOf<String>()
            var lastScreen = ""
            var stuckCount = 0

            for (step in 1..20) {
                if (!running) break
                while (paused && running) Thread.sleep(300)

                updateBar("✦ 第 $step 步 · 思考中…")
                val (screenText, hasPassword) = readScreen()

                if (hasPassword) {
                    paused = true
                    appendLog("⚠ 检测到密码框，已自动暂停")
                    updateBar("🔒 密码界面已暂停，手动输入后点继续")
                    while (paused && running) Thread.sleep(300)
                    continue
                }

                if (screenText == lastScreen) stuckCount++ else stuckCount = 0
                lastScreen = screenText
                val stuckHint = if (stuckCount >= 2) {
                    "警告：屏幕已连续多次无变化，请立即尝试 scroll 滚动、back 返回或换入口！"
                } else ""

                val actionJson = callLlm(apiUrl, model, apiKey, task, screenText, history.takeLast(5), stuckHint)
                if (actionJson == null) {
                    appendLog("✖ 请求大模型失败，请检查 Key 或网络")
                    updateBar("✖ 请求失败，已停止")
                    break
                }

                val action = actionJson.optString("action")
                val display = actionJson.optString("display_text", action)
                history.add("步骤$step: $display ($action)")
                appendLog("$step.$display")

                if (action == "finish") {
                    updateBar("✓ 已完成：$display")
                    Thread.sleep(2500)
                    break
                }

                executeAction(step, actionJson, display)
                Thread.sleep(1000)
            }

            running = false
            mainHandler.postDelayed({ removeOverlays() }, 1800)
        }
    }

    fun stopTask() {
        running = false
        paused = false
        removeOverlays()
    }

    private fun executeAction(step: Int, json: JSONObject, display: String) {
        when (json.optString("action")) {
            "tap" -> {
                val x = json.optInt("x").toFloat()
                val y = json.optInt("y").toFloat()
                updateBar("✦ 第 $step 步 · $display")
                showHighlight(x, y)
                Thread.sleep(450)
                clearHighlight()
                dispatchTap(x, y)
            }
            "input_text" -> {
                val text = json.optString("text")
                updateBar("⌨ 第 $step 步 · 即将输入：$text")
                Thread.sleep(550)
                inputTextToFocused(text)
            }
            "open_app" -> {
                val pkg = json.optString("package_name")
                updateBar("↗ 第 $step 步 · 即将打开 $display")
                Thread.sleep(600)
                packageManager.getLaunchIntentForPackage(pkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(this)
                }
            }
            "scroll" -> {
                val dir = json.optString("direction", "down")
                updateBar("↕ 第 $step 步 · 正在向${if (dir == "up") "上" else "下"}滚动找路")
                val dm = resources.displayMetrics
                val cx = dm.widthPixels / 2f
                val startY = if (dir == "up") dm.heightPixels * 0.3f else dm.heightPixels * 0.75f
                val endY = if (dir == "up") dm.heightPixels * 0.75f else dm.heightPixels * 0.25f
                showSwipe(cx, startY, cx, endY)
                Thread.sleep(400)
                clearHighlight()
                dispatchSwipe(cx, startY, cx, endY)
            }
            "back" -> {
                updateBar("← 第 $step 步 · 返回上一页")
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
            "home" -> {
                updateBar("⌂ 第 $step 步 · 回到桌面")
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
        }
    }

    private fun readScreen(): Pair<String, Boolean> {
        val root = rootInActiveWindow ?: return Pair("空屏幕", false)
        val sb = StringBuilder("当前包名:${root.packageName}\n")
        var hasPwd = false

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14) return
            if (node.isPassword) hasPwd = true
            val label = (node.text ?: node.contentDescription)?.toString()?.trim()
            if (!label.isNullOrEmpty() && node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val safeLabel = if (node.isPassword) "[密码框]" else label.take(30)
                sb.append("[$safeLabel](${rect.centerX()},${rect.centerY()})\n")
            }
            for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        return Pair(sb.toString().take(3500), hasPwd)
    }

    private fun callLlm(
        apiUrl: String, model: String, apiKey: String,
        task: String, screen: String, history: List<String>, stuckHint: String
    ): JSONObject? = runCatching {
        val sysPrompt = """
            你是安卓手机操作助手，每次只返回一个严格 JSON，不要有多余文字：
            {"display_text":"给人看的简短说明","action":"tap|input_text|open_app|scroll|back|home|finish","x":0,"y":0,"text":"","package_name":"","direction":"down"}
            常用包名：系统设置=com.android.settings，微信=com.tencent.mm。当前屏幕找不到按钮时优先用 scroll 或 back 找路。
        """.trimIndent()

        val body = JSONObject().apply {
            put("model", model)
            put("response_format", JSONObject().put("type", "json_object"))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", sysPrompt))
                put(JSONObject().put("role", "user").put("content", "任务：$task\n历史：$history\n$stuckHint\n当前屏幕控件：\n$screen"))
            })
        }

        val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
            connectTimeout = 15000
            readTimeout = 25000
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val resp = conn.inputStream.bufferedReader().readText()
        val content = JSONObject(resp)
            .getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
        JSONObject(content)
    }.getOrNull()

    private fun dispatchTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun inputTextToFocused(text: String) {
        val root = rootInActiveWindow ?: return
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun showOverlays() = mainHandler.post {
        if (barView != null) return@post
        val d = resources.displayMetrics
