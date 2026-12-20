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
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class AgentService : AccessibilityService() {
    companion object {
        var instance: AgentService? = null
        var onResult: ((String) -> Unit)? = null
        var pendingReply: String? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var barView: View? = null
    private var statusTv: TextView? = null
    private var thinkTv: TextView? = null
    private var logTv: TextView? = null
    private var confirmBox: LinearLayout? = null
    private var confirmTv: TextView? = null
    private var btnAllow: TextView? = null
    private var btnDeny: TextView? = null
    private var hlView: HighlightView? = null
    private val logs = mutableListOf<String>()

    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var activeLatch: CountDownLatch? = null
    @Volatile private var lastErr = "无"
    @Volatile private var lastPkg = "未知"
    @Volatile private var lastNodeCount = 0

    private fun replyApp(m: String) = main.post { onResult?.invoke(m) ?: run { pendingReply = m } }

    override fun onServiceConnected() { instance = this; wm = getSystemService(WINDOW_SERVICE) as WindowManager }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() { stopTask() }
    override fun onDestroy() { stopTask(); instance = null; super.onDestroy() }

    fun startTask(apiUrl: String, model: String, apiKey: String, task: String, sessionCtx: String = "", memBlock: String = "") {
        if (running) return
        running = true; paused = false; logs.clear(); lastErr = "无"; showOverlays()
        val store = LocalStore(this)

        thread {
            setBar("🧠 正在深度规划（暂不动手）…")
            setThink("💭 DeepSeek 结合你的记忆与会话规划中…")
            val (initScr, _, _) = readScreen()
            val plan = streamLlm(
                apiUrl, model, apiKey,
                sys = "你是安卓手机规划师。结合用户的个人记忆和本次会话历史，不要执行动作，只用3到5行简短中文列出完成任务的步骤计划。",
                user = "用户记忆：\n$memBlock\n本次会话历史：\n$sessionCtx\n当前任务：$task\n当前屏幕：\n$initScr",
                jsonMode = false
            )
            if (!running) { main.post { removeOverlays() }; return@thread }
            if (plan == null) {
                addLog("✖ 规划失败：$lastErr"); setBar("✖ 请求失败（点🛠复制报错）"); replyApp("✦ 规划失败：$lastErr")
                Thread.sleep(3500); running = false; main.post { removeOverlays() }; return@thread
            }

            addLog("📋 计划：\n${plan.take(280)}")
            main.post { logTv?.visibility = View.VISIBLE }
            setBar("📋 规划完成，等待你批准…")
            if (!waitApproval("是否按以上计划开始执行？", "✓ 批准执行", "✖ 取消") || !running) {
                setBar("已取消执行"); replyApp("✦ 已取消本次任务。")
                Thread.sleep(1000); running = false; main.post { removeOverlays() }; return@thread
            }

            val hist = mutableListOf<String>()
            var lastScr = ""; var lastActSig = ""; var stuck = 0

            for (step in 1..20) {
                if (!running) break
                while (paused && running) Thread.sleep(300)
                setBar("✦ 第 $step 步 · 深度推理中…")
                setThink("💭 对照计划分析屏幕…")

                val (scr, hasPwd, hasFocusedEdit) = readScreen()
                if (hasPwd) {
                    paused = true; addLog("🔒 检测到密码框，已自动暂停"); setBar("🔒 密码界面已暂停，手动输入后点继续")
                    while (paused && running) Thread.sleep(300); continue
                }

                val debugHint = if (step > 1 && scr == lastScr) {
                    stuck++; setBar("🛠 第 $step 步 · 自我诊断中…"); addLog("🛠 自检：[$lastActSig]无响应(×$stuck)")
                    "【SELF-DEBUG】上步[$lastActSig]屏幕无变化！聚焦输入框=${if (hasFocusedEdit) "是" else "否"}。请反思原因并换策略，禁止重复上步！"
                } else { stuck = 0; "" }
                lastScr = scr

                if (stuck >= 3) {
                    paused = true; addLog("🛠 连续3次无变化，暂停等待接管"); setBar("🛠 卡死已暂停，手动点一步后点继续")
                    while (paused && running) Thread.sleep(300); stuck = 0; continue
                }

                val raw = streamLlm(
                    apiUrl, model, apiKey,
                    sys = """你是安卓手机助手，只返回严格json：{"risk":"low|high","debug_reason":"卡顿时反思否则留空","mem_add":"若发现值得长期记住的偏好/文件路径填一句否则留空","display_text":"给人看的说明","action":"tap|input_text|open_app|scroll|back|home|finish","x":0,"y":0,"text":"","app_name":"","package_name":"","direction":"down"}。规则：1.支付/删除/发送/授权必须设risk为high；2.看到[已聚焦输入框]或刚点过输入框禁止再tap，必须直接input_text；3.open_app填app_name中文名即可。""",
                    user = "用户记忆：\n$memBlock\n本次会话历史：\n$sessionCtx\n任务：$task\n已批准计划：\n$plan\n已执行步骤：$hist\n$debugHint\n当前屏幕：\n$scr",
                    jsonMode = true
                )
                if (!running) break
                val j = raw?.let { runCatching { JSONObject(it.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()) }.getOrNull() }
                if (j == null) { addLog("✖ 解析/接口报错：$lastErr"); setBar("✖ 失败（点🛠复制报错）"); replyApp("✦ 任务中断：$lastErr"); Thread.sleep(3500); break }

                val memAdd = j.optString("mem_add", "").trim()
                if (memAdd.isNotEmpty() && store.addMemory(memAdd)) addLog("🧠 已自动记住：$memAdd")

                val act = j.optString("action")
                val disp = j.optString("display_text", act)
                val reason = j.optString("debug_reason", "")
                if (reason.isNotEmpty()) addLog("💡 反思：$reason")

                if (act == "finish") { addLog("✓ $disp"); setBar("✓ 已完成：$disp"); replyApp("✦ 任务已完成：$disp（共 $step 步）"); Thread.sleep(2500); break }

                if (isHighRisk(j, disp)) {
                    setBar("⚠ 触发高危保护，等待你确认…")
                    val allow = waitApproval("⚠ 高危操作：$disp", "✓ 允许", "✖ 拒绝")
                    if (!running) break
                    if (!allow) {
                        addLog("🛡 已拒绝高危操作：$disp")
                        hist.add("步$step:用户拒绝[$disp]，请改路或结束")
                        continue
                    }
                }

                lastActSig = "$act(${j.optInt("x")},${j.optInt("y")},${j.optString("text")})"
                hist.add("步$step:$disp[$lastActSig]"); addLog("$step. $disp")
                runAction(step, j, disp)
                Thread.sleep(1000)
            }
            running = false; main.postDelayed({ removeOverlays() }, 2000)
        }
    }

    fun stopTask() { running = false; paused = false; activeLatch?.countDown(); removeOverlays() }
    private fun isHighRisk(j: JSONObject, disp: String): Boolean {
        if (j.optString("risk", "low").equals("high", true)) return true
        val txt = disp + j.optString("text")
        return listOf("支付", "付款", "转账", "删除", "清空", "卸载", "发送", "提交订单", "授权", "确认购买").any { txt.contains(it) }
    }

    private fun waitApproval(msg: String, okTxt: String, noTxt: String): Boolean {
        val latch = CountDownLatch(1); activeLatch = latch; var ok = false
        main.post {
            confirmTv?.text = msg; btnAllow?.text = okTxt; btnDeny?.text = noTxt
            confirmBox?.visibility = View.VISIBLE
            btnAllow?.setOnClickListener { ok = true; confirmBox?.visibility = View.GONE; latch.countDown() }
            btnDeny?.setOnClickListener { ok = false; confirmBox?.visibility = View.GONE; latch.countDown() }
        }
        latch.await(); activeLatch = null; return ok
    }

    private fun findPackage(pkg: String, appName: String): String? {
        if (pkg.isNotEmpty() && packageManager.getLaunchIntentForPackage(pkg) != null) return pkg
        val q = appName.ifEmpty { pkg }.trim()
        if (q.isEmpty()) return null
        val apps = packageManager.getInstalledApplications(0)
        return apps.firstOrNull { packageManager.getApplicationLabel(it).toString().equals(q, true) && packageManager.getLaunchIntentForPackage(it.packageName) != null }?.packageName
            ?: apps.firstOrNull { packageManager.getApplicationLabel(it).toString().contains(q, true) && packageManager.getLaunchIntentForPackage(it.packageName) != null }?.packageName
    }

    private fun runSelfCheck() {
        val root = rootInActiveWindow
        val focused = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) != null
        val report = "=== Self-Debug ===\n无障碍:${root != null} | 包名:$lastPkg | 控件:$lastNodeCount | 聚焦:$focused\n错误:$lastErr\n日志:\n${logs.takeLast(8).joinToString("\n")}"
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("debug", report))
        Toast.makeText(this, "✓ 自检报告已复制", Toast.LENGTH_SHORT).show()
        logTv?.visibility = View.VISIBLE
    }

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
                    if (!ok) { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ai", t)); it.performAction(AccessibilityNodeInfo.ACTION_PASTE) }
                } ?: addLog("🛠 未找到输入框")
            }
            "open_app" -> {
                val targetPkg = findPackage(j.optString("package_name"), j.optString("app_name"))
                setBar("↗ 第 $step 步 · 即将打开 ${j.optString("app_name").ifEmpty { disp }}"); Thread.sleep(600)
                if (targetPkg != null) packageManager.getLaunchIntentForPackage(targetPkg)?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(this) }
                else addLog("🛠 未找到应用：${j.optString("app_name")}")
            }
            "scroll" -> {
                val up = j.optString("direction", "down") == "up"
                setBar("↕ 第 $step 步 · 向${if (up) "上" else "下"}滚动")
                val dm = resources.displayMetrics; val cx = dm.widthPixels / 2f
                val y1 = dm.heightPixels * if (up) 0.3f else 0.75f; val y2 = dm.heightPixels * if (up) 0.75f else 0.25f
                main.post { hlView?.swipe(cx, y1, cx, y2) }; Thread.sleep(400); main.post { hlView?.clear() }
                dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(cx, y1); lineTo(cx, y2) }, 0, 350)).build(), null, null)
            }
            "back" -> { setBar("← 第 $step 步 · 返回"); performGlobalAction(GLOBAL_ACTION_BACK) }
            "home" -> { setBar("⌂ 第 $step 步 · 回桌面"); performGlobalAction(GLOBAL_ACTION_HOME) }
        }
    }

    private fun findEditable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (n == null) return null
        if (n.isEditable && n.isVisibleToUser) return n
        for (i in 0 until n.childCount) findEditable(n.getChild(i))?.let { return it }
        return null
    }

    private fun readScreen(): Triple<String, Boolean, Boolean> {
        val root = rootInActiveWindow ?: return Triple("空屏幕", false, false)
        lastPkg = root.packageName?.toString() ?: "未知"
        val sb = StringBuilder("包名:$lastPkg\n"); var pwd = false; var focusedEdit = false; var cnt = 0
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 14) return
            if (n.isPassword) pwd = true
            if (n.isEditable && n.isFocused) focusedEdit = true
            val lbl = (n.text ?: n.contentDescription)?.toString()?.trim()
            val tag = when { n.isPassword -> "[密码]"; n.isEditable && n.isFocused -> "[已聚焦输入框]"; n.isEditable -> "[输入框]"; else -> "" }
            if ((!lbl.isNullOrEmpty() || tag.isNotEmpty()) && n.isVisibleToUser) {
                cnt++; val r = Rect(); n.getBoundsInScreen(r)
                sb.append("$tag[${if (n.isPassword) "" else (lbl ?: "").take(30)}](${r.centerX()},${r.centerY()})\n")
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }
        walk(root, 0); lastNodeCount = cnt
        return Triple(sb.toString().take(3500), pwd, focusedEdit)
    }
    private fun streamLlm(url: String, model: String, key: String, sys: String, user: String, jsonMode: Boolean, withMaxThink: Boolean = true): String? = runCatching {
        val body = JSONObject().put("model", model).put("stream", true)
            .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", sys)).put(JSONObject().put("role", "user").put("content", user)))
        if (withMaxThink) body.put("thinking", JSONObject().put("type", "enabled")).put("reasoning_effort", "max")
        if (jsonMode) body.put("response_format", JSONObject().put("type", "json_object"))

        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; setRequestProperty("Authorization", "Bearer $key"); setRequestProperty("Content-Type", "application/json")
            doOutput = true; connectTimeout = 20000; readTimeout = 120000
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        if (conn.responseCode == 400 && withMaxThink) return streamLlm(url, model, key, sys, user, jsonMode, false)
        if (conn.responseCode !in 200..299) {
            lastErr = "HTTP ${conn.responseCode}: ${conn.errorStream?.bufferedReader()?.readText()?.take(100) ?: ""}"
            return null
        }

        val thinkBuf = StringBuilder(); val contentBuf = StringBuilder(); var lastUi = 0L
        conn.inputStream.bufferedReader().useLines { lines ->
            for (raw in lines) {
                if (!running) break
                if (!raw.startsWith("data:")) continue
                val data = raw.removePrefix("data:").trim()
                if (data == "[DONE]" || data.isEmpty()) continue
                runCatching {
                    val delta = JSONObject(data).getJSONArray("choices").getJSONObject(0).getJSONObject("delta")
                    if (!delta.isNull("reasoning_content")) {
                        val r = delta.optString("reasoning_content", "")
                        if (r.isNotEmpty()) {
                            thinkBuf.append(r)
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 120) { lastUi = now; setThink("💭 推理中：${thinkBuf.toString().takeLast(160).replace("\n", " ")}") }
                        }
                    }
                    if (!delta.isNull("content")) contentBuf.append(delta.optString("content", ""))
                }
            }
        }
        if (thinkBuf.isNotEmpty()) setThink("💭 推理完成：${thinkBuf.toString().takeLast(140).replace("\n", " ")}")
        lastErr = "无"; contentBuf.toString().trim()
    }.onFailure { lastErr = it.message?.take(100) ?: "流式请求异常" }.getOrNull()

    private fun showOverlays() = main.post {
        if (barView != null) return@post
        val d = resources.displayMetrics.density; fun dp(v: Int) = (v * d).toInt()
        hlView = HighlightView(this)
        wm.addView(hlView, WindowManager.LayoutParams(MATCH_PARENT, MATCH_PARENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT))

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply { setColor(Color.parseColor("#F01E1F20")); cornerRadius = dp(22).toFloat(); setStroke(dp(1), Color.parseColor("#444746")) }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statusTv = TextView(this).apply {
            setTextColor(Color.parseColor("#E3E3E3")); textSize = 13f; text = "✦ AI 准备中…（点此展开/收起日志）"
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            setOnClickListener { logTv?.visibility = if (logTv?.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }
        fun btn(t: String, bg: String, fn: (TextView) -> Unit) = TextView(this).apply {
            text = t; textSize = 12f; setTextColor(Color.WHITE); setPadding(dp(9), dp(5), dp(9), dp(5))
            background = GradientDrawable().apply { setColor(Color.parseColor(bg)); cornerRadius = dp(14).toFloat() }
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(5) }
            setOnClickListener { fn(this) }
        }
        row.addView(statusTv)
        row.addView(btn("🛠", "#2D4A77") { runSelfCheck() })
        row.addView(btn("暂停", "#3C4043") { tv -> paused = !paused; tv.text = if (paused) "继续" else "暂停" })
        row.addView(btn("停止", "#B3261E") { stopTask() })

        thinkTv = TextView(this).apply { setTextColor(Color.parseColor("#A8C7FA")); textSize = 11.5f; maxLines = 4; setPadding(0, dp(6), 0, dp(2)); text = "💭 等待推理…" }
        logTv = TextView(this).apply { setTextColor(Color.parseColor("#9AA0A6")); textSize = 11f; setPadding(0, dp(4), 0, 0); visibility = View.GONE; text = "暂无日志" }

        confirmBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply { setColor(Color.parseColor("#332D1B")); cornerRadius = dp(14).toFloat(); setStroke(dp(1), Color.parseColor("#FDD663")) }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        confirmTv = TextView(this).apply { setTextColor(Color.parseColor("#FDD663")); textSize = 12f; layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
        btnAllow = btn("✓ 批准", "#1E8E3E") {}
        btnDeny = btn("✖ 拒绝", "#B3261E") {}
        confirmBox!!.addView(confirmTv); confirmBox!!.addView(btnAllow); confirmBox!!.addView(btnDeny)

        box.addView(row); box.addView(thinkTv); box.addView(logTv); box.addView(confirmBox)
        wm.addView(box, WindowManager.LayoutParams(resources.displayMetrics.widthPixels - dp(24), WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(38) })
        barView = box
    }

    private fun setBar(s: String) = main.post { statusTv?.text = s }
    private fun setThink(s: String) = main.post { thinkTv?.text = s }
    private fun addLog(s: String) = main.post { logs.add(s); logTv?.text = logs.takeLast(8).joinToString("\n") }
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
