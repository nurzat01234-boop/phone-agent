package com.example.phoneagent

import android.accessibilityservice.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.view.*
import android.view.ViewGroup.LayoutParams.*
import android.view.accessibility.*
import android.widget.*
import org.json.*
import java.net.*
import kotlin.concurrent.thread

class AgentService : AccessibilityService() {
    companion object { var instance: AgentService? = null }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var barView: View? = null
    private var statusTv: TextView? = null
    private var logTv: TextView? = null
    private var hlView: HighlightView? = null
    private val logs = mutableListOf<String>()

    @Volatile private var running = false
    @Volatile private var paused = false

    override fun onServiceConnected() { instance = this; wm = getSystemService(WINDOW_SERVICE) as WindowManager }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() { stopTask() }
    override fun onDestroy() { stopTask(); instance = null; super.onDestroy() }

    fun startTask(apiUrl: String, model: String, apiKey: String, task: String) {
        if (running) return
        running = true; paused = false; logs.clear(); showOverlays()

        thread {
            val hist = mutableListOf<String>()
            var lastScr = ""; var stuck = 0
            for (step in 1..20) {
                if (!running) break
                while (paused && running) Thread.sleep(300)
                setBar("✦ 第 $step 步 · 思考中…")
                val (scr, hasPwd) = readScreen()
                if (hasPwd) {
                    paused = true; addLog("⚠ 检测到密码框，已自动暂停"); setBar("🔒 密码界面已暂停，手动输入后点继续")
                    while (paused && running) Thread.sleep(300); continue
                }
                if (scr == lastScr) stuck++ else stuck = 0
                lastScr = scr
                val hint = if (stuck >= 2) "警告：你已原地卡住！禁止重复点击同一个地方，若要打字请直接用 input_text，否则用 scroll 或 back！" else ""
                val j = callLlm(apiUrl, model, apiKey, task, scr, hist.takeLast(5), hint)
                if (j == null) { addLog("✖ 请求失败，请检查 Key/网络"); setBar("✖ 请求失败，已停止"); break }
                val act = j.optString("action")
                val disp = j.optString("display_text", act)
                hist.add("步$step:$disp($act)"); addLog("$step. $disp")
                if (act == "finish") { setBar("✓ 已完成：$disp"); Thread.sleep(2500); break }
                runAction(step, j, disp)
                Thread.sleep(1000)
            }
            running = false
            main.postDelayed({ removeOverlays() }, 1800)
        }
    }

    fun stopTask() { running = false; paused = false; removeOverlays() }

    private fun runAction(step: Int, j: JSONObject, disp: String) {
        when (j.optString("action")) {
            "tap" -> {
                val x = j.optInt("x").toFloat(); val y = j.optInt("y").toFloat()
                setBar("✦ 第 $step 步 · $disp"); main.post { hlView?.tap(x, y) }; Thread.sleep(450); main.post { hlView?.clear() }
                dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 80)).build(), null, null)
            }
            "input_text" -> {
                val t = j.optString("text"); setBar("⌨ 第 $step 步 · 即将输入：$t"); Thread.sleep(550)
                val root = rootInActiveWindow
                val target = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findEditable(root)
                target?.let {
                    val ok = it.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t) })
                    if (!ok) {
                        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ai", t))
                        it.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    }
                }
            }
            "open_app" -> {
                setBar("↗ 第 $step 步 · 即将打开 $disp"); Thread.sleep(600)
                packageManager.getLaunchIntentForPackage(j.optString("package_name"))?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(this) }
            }
            "scroll" -> {
                val up = j.optString("direction", "down") == "up"
                setBar("↕ 第 $step 步 · 向${if (up) "上" else "下"}滚动找路")
                val dm = resources.displayMetrics; val cx = dm.widthPixels / 2f
                val y1 = dm.heightPixels * if (up) 0.3f else 0.75f; val y2 = dm.heightPixels * if (up) 0.75f else 0.25f
                main.post { hlView?.swipe(cx, y1, cx, y2) }; Thread.sleep(400); main.post { hlView?.clear() }
                dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(cx, y1); lineTo(cx, y2) }, 0, 350)).build(), null, null)
            }
            "back" -> { setBar("← 第 $step 步 · 返回上一页"); performGlobalAction(GLOBAL_ACTION_BACK) }
            "home" -> { setBar("⌂ 第 $step 步 · 回到桌面"); performGlobalAction(GLOBAL_ACTION_HOME) }
        }
    }

    private fun findEditable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (n == null) return null
        if (n.isEditable && n.isVisibleToUser) return n
        for (i in 0 until n.childCount) findEditable(n.getChild(i))?.let { return it }
        return null
    }

    private fun readScreen(): Pair<String, Boolean> {
        val root = rootInActiveWindow ?: return Pair("空屏幕", false)
        val sb = StringBuilder("包名:${root.packageName}\n"); var pwd = false
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 14) return
            if (n.isPassword) pwd = true
            val lbl = (n.text ?: n.contentDescription)?.toString()?.trim()
            val tag = when {
                n.isPassword -> "[密码]"
                n.isEditable && n.isFocused -> "[已聚焦输入框]"
                n.isEditable -> "[输入框]"
                else -> ""
            }
            if ((!lbl.isNullOrEmpty() || tag.isNotEmpty()) && n.isVisibleToUser) {
                val r = Rect(); n.getBoundsInScreen(r)
                sb.append("$tag[${if (n.isPassword) "" else (lbl ?: "").take(30)}](${r.centerX()},${r.centerY()})\n")
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }
        walk(root, 0); return Pair(sb.toString().take(3500), pwd)
    }

    private fun callLlm(url: String, model: String, key: String, task: String, scr: String, hist: List<String>, hint: String): JSONObject? = runCatching {
        val sys = """你是安卓手机助手，只返回严格JSON：{"display_text":"给人看的说明","action":"tap|input_text|open_app|scroll|back|home|finish","x":0,"y":0,"text":"","package_name":"","direction":"down"}。重要规则：看到[已聚焦输入框]或上一步刚点过输入框时，禁止再tap输入框，必须直接用input_text输入文字！常用包名：系统设置=com.android.settings，微信=com.tencent.mm。"""
        val body = JSONObject().put("model", model).put("response_format", JSONObject().put("type", "json_object")).put("messages", JSONArray()
            .put(JSONObject().put("role", "system").put("content", sys))
            .put(JSONObject().put("role", "user").put("content", "任务：$task\n历史：$hist\n$hint\n屏幕：\n$scr")))
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; setRequestProperty("Authorization", "Bearer $key"); setRequestProperty("Content-Type", "application/json")
            doOutput = true; connectTimeout = 15000; readTimeout = 25000
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        JSONObject(JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content"))
    }.getOrNull()

    private fun showOverlays() = main.post {
        if (barView != null) return@post
        val d = resources.displayMetrics.density; fun dp(v: Int) = (v * d).toInt()
        hlView = HighlightView(this)
        wm.addView(hlView, WindowManager.LayoutParams(MATCH_PARENT, MATCH_PARENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT))

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply { setColor(Color.parseColor("#EE1E1F20")); cornerRadius = dp(22).toFloat(); setStroke(dp(1), Color.parseColor("#444746")) }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statusTv = TextView(this).apply {
            setTextColor(Color.parseColor("#E3E3E3")); textSize = 13f; text = "✦ AI 准备中…（点此看日志）"
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            setOnClickListener { logTv?.visibility = if (logTv?.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }
        fun btn(t: String, bg: String, fn: (TextView) -> Unit) = TextView(this).apply {
            text = t; textSize = 12f; setTextColor(Color.WHITE); setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply { setColor(Color.parseColor(bg)); cornerRadius = dp(14).toFloat() }
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(6) }
            setOnClickListener { fn(this) }
        }
        row.addView(statusTv)
        row.addView(btn("暂停", "#3C4043") { tv -> paused = !paused; tv.text = if (paused) "继续" else "暂停" })
        row.addView(btn("停止", "#B3261E") { stopTask() })
        logTv = TextView(this).apply { setTextColor(Color.parseColor("#9AA0A6")); textSize = 11f; setPadding(0, dp(6), 0, 0); visibility = View.GONE; text = "暂无日志" }
        box.addView(row); box.addView(logTv)
        wm.addView(box, WindowManager.LayoutParams(resources.displayMetrics.widthPixels - dp(24), WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(38) })
        barView = box
    }

    private fun setBar(s: String) = main.post { statusTv?.text = s }
    private fun addLog(s: String) = main.post { logs.add(s); logTv?.text = logs.takeLast(6).joinToString("\n") }
    private fun removeOverlays() = main.post {
        barView?.let { runCatching { wm.removeView(it) } }; barView = null
        hlView?.let { runCatching { wm.removeView(it) } }; hlView = null
    }

    private class HighlightView(ctx: Context) : View(ctx) {
        private val st = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF8AB4F8"); style = Paint.Style.STROKE; strokeWidth = 10f }
        private val fl = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#448AB4F8"); style = Paint.Style.FILL }
        private val ds = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFFFB74D"); style = Paint.Style.STROKE; strokeWidth = 10f; pathEffect = DashPathEffect(floatArrayOf(22f, 12f), 0f) }
        private var pt: PointF? = null; private var ln: Pair<PointF, PointF>? = null
        fun tap(x: Float, y: Float) { ln = null; pt = PointF(x, y); invalidate() }
        fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) { pt = null; ln = PointF(x1, y1) to PointF(x2, y2); invalidate() }
        fun clear() { pt = null; ln = null; invalidate() }
        override fun onDraw(c: Canvas) {
            pt?.let { val r = RectF(it.x - 75f, it.y - 55f, it.x + 75f, it.y + 55f); c.drawRoundRect(r, 22f, 22f, fl); c.drawRoundRect(r, 22f, 22f, st); c.drawCircle(it.x, it.y, 14f, st) }
            ln?.let { (a, b) -> c.drawLine(a.x, a.y, b.x, b.y, ds); c.drawCircle(a.x, a.y, 16f, st); c.drawCircle(b.x, b.y, 24f, fl) }
        }
    }
}
// END_AGENT
