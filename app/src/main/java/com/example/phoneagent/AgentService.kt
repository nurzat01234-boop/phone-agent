package com.example.phoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

class AgentService : AccessibilityService() {
    companion object {
        var instance: AgentService? = null
        var onResult: ((String) -> Unit)? = null
        var pendingReply: String? = null
    }

    private val ui = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var overlayView: View? = null
    private var tapBoxView: View? = null
    private var statusTv: TextView? = null
    private var logTv: TextView? = null
    private var logScroll: ScrollView? = null
    private var confirmRow: LinearLayout? = null
    private var confirmTv: TextView? = null
    private var okBtn: Button? = null
    private var noBtn: Button? = null

    private val running = AtomicBoolean(false)
    private val stepLogs = mutableListOf<String>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { running.set(false) }

    override fun onDestroy() {
        super.onDestroy()
        running.set(false)
        hideOverlay()
        instance = null
    }

    fun startTask(goal: String, apiKey: String, baseUrl: String, model: String, sessionId: String, webSearchOn: Boolean) {
        if (running.getAndSet(true)) return
        stepLogs.clear()
        stepLogs.add("目标: $goal (联网=${if (webSearchOn) "开" else "关"})")
        ui.post { showOverlay("🧠 正在分析并制定计划…") }

        Thread {
            var finalReply = "任务已停止。"
            try {
                finalReply = runLoop(goal, apiKey, baseUrl, model, sessionId, webSearchOn)
            } catch (e: Exception) {
                finalReply = "执行出错：${e.message}"
                addLog(finalReply)
            } finally {
                running.set(false)
                val clean = LocalStore.extractAndSaveMemories(this, finalReply)
                LocalStore.addMessage(this, sessionId, "assistant", clean)
                pendingReply = clean
                onResult?.invoke(clean)
                ui.post {
                    updateStatus("✅ $clean")
                    ui.postDelayed({ if (!running.get()) hideOverlay() }, 2500)
                }
            }
        }.start()
    }

    private fun runLoop(
        goal: String, apiKey: String, baseUrl: String, model: String, sessionId: String, webSearchOn: Boolean
    ): String {
        val mem = LocalStore.memoriesPrompt(this)
        val recent = LocalStore.recentContext(this, sessionId, 6)
        val searchSpec = if (webSearchOn) {
            """- {"action":"search_web","query":"搜索关键词","reason":"..."}（当需要查最新信息/地址/天气/攻略时直接后台联网搜索，不用打开浏览器）"""
        } else ""

        val sysPrompt = """你是运行在用户安卓手机上的 AI 助手。每次只输出一个纯 JSON 对象（不要 Markdown 代码块）。
已知用户记忆：
$mem
本会话最近记录：
$recent

可用动作：
- {"action":"plan","steps":["步骤1","步骤2"],"reason":"简要计划"}（仅第0步制定计划）
$searchSpec
- {"action":"open_app","app":"微信","reason":"..."}
- {"action":"tap","x":540,"y":1200,"high_risk":false,"reason":"..."}（付款/转账/删除/发消息/授权等高危操作必须设 high_risk:true）
- {"action":"input_text","text":"要输入的字","reason":"..."}（看到 [已聚焦输入框] 时直接 input_text，不要重复点击输入框）
- {"action":"swipe","x1":540,"y1":1600,"x2":540,"y2":600,"reason":"..."}
- {"action":"back","reason":"..."} / {"action":"home","reason":"..."} / {"action":"wait","ms":1500,"reason":"..."}
- {"action":"done","reply":"给用户的最终回复（如学到新偏好可附 [MEM: ...]）"}"""

        val planJson = callLlmJson(baseUrl, apiKey, model, sysPrompt, "用户任务：$goal\n请先输出 action=plan 的执行计划（不要立即操作）。")
        val planSteps = planJson.optJSONArray("steps")?.let { a ->
            (0 until a.length()).joinToString("\n") { "${it + 1}. ${a.optString(it)}" }
        } ?: planJson.optString("reason", "按步骤完成任务")
        addLog("📋 计划:\n$planSteps")
        if (!askConfirm("📋 执行计划：\n$planSteps", "✓ 批准执行", "✖ 取消")) {
            return "已取消执行该计划。"
        }

        val history = mutableListOf<String>()
        var lastScreenHash = 0
        var sameCount = 0
        var lastWebResult = ""

        for (step in 1..25) {
            if (!running.get()) return "你已手动停止任务。"
            val (screenText, hasPwd) = readScreen()
            if (hasPwd) {
                addLog("🔒 检测到密码框，已暂停等待手动输入")
                if (!askConfirm("🔒 检测到密码输入框，请手动输入后点继续", "✓ 我已输完", "✖ 停止")) {
                    return "在密码输入处已停止。"
                }
                continue
            }
            val h = screenText.hashCode()
            if (h == lastScreenHash) sameCount++ else { sameCount = 0; lastScreenHash = h }
            val selfDebugHint = if (sameCount >= 2) "\n⚠ 注意：屏幕连续2步未变化，请换一种操作思路（如改用 input_text、滑动、返回或 open_app）。" else ""
            val webHint = if (lastWebResult.isNotBlank()) "\n\n【刚刚联网搜索的结果】\n$lastWebResult" else ""
            val userMsg = "目标：$goal\n当前第 $step 步\n已执行：${history.takeLast(6).joinToString(" -> ")}$webHint$selfDebugHint\n\n当前屏幕元素：\n$screenText"

            val act = callLlmJson(baseUrl, apiKey, model, sysPrompt, userMsg)
            val action = act.optString("action", "wait")
            val reason = act.optString("reason", "")
            addLog("第${step}步 [$action] $reason")

            if (action == "done") return act.optString("reply", "任务已完成！")
            if (action == "search_web" && webSearchOn) {
                val q = act.optString("query", goal)
                updateStatus("🌐 联网搜索：$q")
                val sr = WebSearch.search(apiKey, baseUrl, q, 5)
                lastWebResult = if (sr.ok) sr.context.take(1800) else "搜索失败：${sr.error}"
                addLog("🌐 搜索完成（${if (sr.ok) "成功" else "失败"}）")
                history.add("search_web($q)")
                continue
            }
            lastWebResult = ""
            if (act.optBoolean("high_risk", false)) {
                if (!askConfirm("⚠ 高危操作确认：\n$reason", "✓ 允许", "✖ 拒绝")) {
                    return "你拒绝了高危操作：$reason"
                }
            }
            executeAction(act)
            history.add("$action($reason)")
            Thread.sleep(1100)
        }
        return "已达到最大步数（25步），请检查手机当前页面。"
    }
    private fun executeAction(act: JSONObject) {
        when (act.optString("action")) {
            "open_app" -> {
                val name = act.optString("app")
                updateStatus("🚀 打开应用：$name")
                openAppByName(name)
            }
            "tap" -> {
                val x = act.optInt("x", 540)
                val y = act.optInt("y", 1000)
                updateStatus("👆 点击 ($x, $y)")
                showTapBox(x, y)
                Thread.sleep(350)
                performTap(x.toFloat(), y.toFloat())
            }
            "input_text" -> {
                val txt = act.optString("text", "")
                updateStatus("⌨ 输入：${txt.take(20)}")
                performInput(txt)
            }
            "swipe" -> {
                val x1 = act.optInt("x1", 540).toFloat()
                val y1 = act.optInt("y1", 1600).toFloat()
                val x2 = act.optInt("x2", 540).toFloat()
                val y2 = act.optInt("y2", 600).toFloat()
                updateStatus("↕ 滑动页面")
                performSwipe(x1, y1, x2, y2)
            }
            "back" -> { updateStatus("◀ 返回"); performGlobalAction(GLOBAL_ACTION_BACK) }
            "home" -> { updateStatus("🏠 回桌面"); performGlobalAction(GLOBAL_ACTION_HOME) }
            "wait" -> {
                val ms = act.optLong("ms", 1500L).coerceIn(500L, 5000L)
                updateStatus("⏳ 等待中…")
                Thread.sleep(ms)
            }
        }
    }

    private fun callLlmJson(url: String, key: String, model: String, sys: String, user: String): JSONObject {
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", sys))
            .put(JSONObject().put("role", "user").put("content", user))
        val raw = try {
            streamRequest(url, key, model, msgs, withThinking = true)
        } catch (e: IllegalStateException) {
            if (e.message?.startsWith("HTTP 400") == true) {
                streamRequest(url, key, model, msgs, withThinking = false)
            } else throw e
        }
        return extractJson(raw)
    }

    private fun streamRequest(url: String, key: String, model: String, msgs: JSONArray, withThinking: Boolean): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 120000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("Content-Type", "application/json")
        }
        val body = JSONObject().put("model", model).put("messages", msgs).put("stream", true)
        if (withThinking) {
            body.put("thinking", JSONObject().put("type", "enabled"))
            body.put("reasoning_effort", "max")
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        val code = conn.responseCode
        if (code !in 200..299) {
            val err = BufferedReader(InputStreamReader(conn.errorStream, Charsets.UTF_8)).use { it.readText() }
            throw IllegalStateException("HTTP $code: ${err.take(150)}")
        }
        val thinkSb = StringBuilder()
        val contentSb = StringBuilder()
        var lastUi = 0L
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { br ->
            var line: String?
            while (br.readLine().also { line = it } != null) {
                if (!running.get()) break
                val s = line!!.trim()
                if (!s.startsWith("data:")) continue
                val data = s.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val delta = JSONObject(data).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                val rc = delta.optString("reasoning_content", "")
                val ct = delta.optString("content", "")
                if (rc.isNotEmpty() && rc != "null") thinkSb.append(rc)
                if (ct.isNotEmpty() && ct != "null") contentSb.append(ct)
                val now = System.currentTimeMillis()
                if (now - lastUi > 250 && thinkSb.isNotEmpty()) {
                    lastUi = now
                    updateStatus("💭 ${thinkSb.toString().takeLast(45).replace("\n", " ")}")
                }
            }
        }
        return contentSb.toString().ifBlank { thinkSb.toString() }
    }

    private fun extractJson(text: String): JSONObject {
        val s = text.indexOf('{')
        val e = text.lastIndexOf('}')
        if (s >= 0 && e > s) {
            try { return JSONObject(text.substring(s, e + 1)) } catch (_: Exception) {}
        }
        return JSONObject().put("action", "wait").put("reason", "解析JSON失败，重试")
    }

    private fun readScreen(): Pair<String, Boolean> {
        val root = rootInActiveWindow ?: return Pair("（无法读取当前屏幕）", false)
        val sb = StringBuilder("当前包名: ${root.packageName}\n")
        var hasPwd = false
        var count = 0
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || count > 90) return
            if (n.isPassword) hasPwd = true
            val t = n.text?.toString()?.trim().orEmpty()
            val d = n.contentDescription?.toString()?.trim().orEmpty()
            val editable = n.isEditable
            if (t.isNotEmpty() || d.isNotEmpty() || editable || n.isClickable) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 5 && r.height() > 5) {
                    val cx = (r.left + r.right) / 2
                    val cy = (r.top + r.bottom) / 2
                    val tag = when {
                        editable && n.isFocused -> "[已聚焦输入框]"
                        editable -> "[输入框]"
                        n.isClickable -> "[可点]"
                        else -> ""
                    }
                    val label = listOf(t, d).filter { it.isNotEmpty() }.joinToString("/")
                    if (label.isNotEmpty() || editable) {
                        sb.append("$tag\"${label.take(36)}\"($cx,$cy)\n")
                        count++
                    }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return Pair(sb.toString(), hasPwd)
    }
    private fun openAppByName(name: String) {
        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
        val target = apps.firstOrNull { pm.getApplicationLabel(it).toString().equals(name, true) }
            ?: apps.firstOrNull { pm.getApplicationLabel(it).toString().contains(name, true) }
        val intent = target?.let { pm.getLaunchIntentForPackage(it.packageName) }
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } else {
            addLog("⚠ 未找到应用：$name")
        }
    }

    private fun performTap(x: Float, y: Float) {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 80)).build()
        dispatchGesture(g, null, null)
    }

    private fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 350)).build()
        dispatchGesture(g, null, null)
    }

    private fun performInput(text: String) {
        val root = rootInActiveWindow ?: return
        var node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (node == null || !node.isEditable) {
            fun findEdit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (n == null) return null
                if (n.isEditable) return n
                for (i in 0 until n.childCount) findEdit(n.getChild(i))?.let { return it }
                return null
            }
            node = findEdit(root)
        }
        node ?: return
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            ui.post {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ai", text))
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
        }
    }

    private fun showOverlay(initText: String) {
        hideOverlay()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E61E1F20"))
            setPadding(24, 18, 24, 18)
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statusTv = TextView(this).apply {
            text = initText
            setTextColor(Color.WHITE)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val logBtn = smallBtn("📋") {
            logScroll?.visibility = if (logScroll?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        val dbgBtn = smallBtn("🛠") { copyDebugReport() }
        val stopBtn = smallBtn("⏹") { running.set(false); hideOverlay() }
        top.addView(statusTv); top.addView(logBtn); top.addView(dbgBtn); top.addView(stopBtn)
        box.addView(top)

        logScroll = ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 280)
        }
        logTv = TextView(this).apply { setTextColor(Color.parseColor("#C4C7C5")); textSize = 11f }
        logScroll?.addView(logTv)
        box.addView(logScroll)

        confirmRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 12, 0, 0)
        }
        confirmTv = TextView(this).apply { setTextColor(Color.parseColor("#FFD54F")); textSize = 13f }
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 10, 0, 0) }
        okBtn = smallBtn("✓ 允许") {}
        noBtn = smallBtn("✖ 拒绝") {}
        btnRow.addView(okBtn); btnRow.addView(noBtn)
        confirmRow?.addView(confirmTv); confirmRow?.addView(btnRow)
        box.addView(confirmRow)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP; y = 90 }
        overlayView = box
        wm?.addView(box, lp)
    }

    private fun smallBtn(t: String, click: () -> Unit) = Button(this).apply {
        text = t; textSize = 12f; setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor("#333537"))
        setPadding(18, 8, 18, 8); minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setOnClickListener { click() }
    }

    private fun askConfirm(msg: String, okText: String, noText: String): Boolean {
        val latch = CountDownLatch(1)
        var res = false
        ui.post {
            confirmTv?.text = msg
            okBtn?.text = okText
            noBtn?.text = noText
            okBtn?.setOnClickListener { res = true; confirmRow?.visibility = View.GONE; latch.countDown() }
            noBtn?.setOnClickListener { res = false; confirmRow?.visibility = View.GONE; latch.countDown() }
            confirmRow?.visibility = View.VISIBLE
        }
        latch.await()
        return res
    }

    private fun showTapBox(x: Int, y: Int) {
        ui.post {
            tapBoxView?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
            val v = View(this).apply { setBackgroundColor(Color.parseColor("#668AB4F8")) }
            val lp = WindowManager.LayoutParams(
                80, 80, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.START; this.x = x - 40; this.y = y - 40 }
            tapBoxView = v
            try { wm?.addView(v, lp) } catch (_: Exception) {}
            ui.postDelayed({
                tapBoxView?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
                tapBoxView = null
            }, 600)
        }
    }

    private fun updateStatus(s: String) = ui.post { statusTv?.text = s }
    private fun addLog(s: String) {
        stepLogs.add(s)
        ui.post { logTv?.text = stepLogs.joinToString("\n") }
    }

    private fun copyDebugReport() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("agent_debug", stepLogs.joinToString("\n")))
        Toast.makeText(this, "已复制诊断日志到剪贴板", Toast.LENGTH_SHORT).show()
    }

    private fun hideOverlay() {
        ui.post {
            overlayView?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
            overlayView = null
            tapBoxView?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
            tapBoxView = null
        }
    }
}
// END_AGENT
