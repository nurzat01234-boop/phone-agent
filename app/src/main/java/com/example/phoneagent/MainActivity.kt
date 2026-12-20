package com.example.phoneagent

import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.security.keystore.*
import android.util.Base64
import android.view.*
import android.view.ViewGroup.LayoutParams.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.*
import java.net.*
import java.security.KeyStore
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private val bg = Color.parseColor("#131314")
    private val card = Color.parseColor("#1E1F20")
    private val border = Color.parseColor("#333537")
    private val txt1 = Color.parseColor("#E3E3E3")
    private val txt2 = Color.parseColor("#9AA0A6")
    private val blue = Color.parseColor("#8AB4F8")

    private lateinit var store: LocalStore
    private var sessions = mutableListOf<ChatSession>()
    private lateinit var current: ChatSession
    private var chatMode = false
    private var onboarding = false

    private lateinit var badge: TextView
    private lateinit var modeBtn: TextView
    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        store = LocalStore(this)
        sessions = store.loadSessions()
        current = sessions.firstOrNull() ?: createSession()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg) }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(10)) }
        top.addView(TextView(this).apply { text = "☰"; textSize = 21f; setTextColor(txt1); setPadding(dp(6), dp(4), dp(14), dp(4)); setOnClickListener { showMenu() } })
        top.addView(TextView(this).apply { text = "✦ AI 手机助手"; setTextColor(txt1); textSize = 18f; typeface = Typeface.DEFAULT_BOLD; layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) })
        badge = TextView(this).apply { textSize = 12f; setPadding(dp(10), dp(5), dp(10), dp(5)); background = pill(card, border, dp(20)); setOnClickListener { showConfig() } }
        top.addView(badge)
        top.addView(TextView(this).apply { text = "⚙"; textSize = 20f; setTextColor(txt2); setPadding(dp(12), dp(4), dp(4), dp(4)); setOnClickListener { showConfig() } })
        root.addView(top)

        scroll = ScrollView(this).apply { isFillViewport = true; layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f) }
        chat = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(20)) }
        scroll.addView(chat); root.addView(scroll)

        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(18), dp(4), dp(18), dp(4)) }
        modeBtn = TextView(this).apply {
            textSize = 12f; setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { chatMode = !chatMode; updateModeUi() }
        }
        val memQuick = TextView(this).apply {
            text = "🧠 记忆"; textSize = 12f; setTextColor(txt2); setPadding(dp(12), dp(6), dp(12), dp(6)); background = pill(card, border, dp(16))
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(8) }
            setOnClickListener { showMemories() }
        }
        modeRow.addView(modeBtn); modeRow.addView(memQuick); root.addView(modeRow)

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = pill(card, border, dp(28)); setPadding(dp(16), dp(6), dp(8), dp(6)) }
        input = EditText(this).apply { setHintTextColor(txt2); setTextColor(txt1); textSize = 15f; background = null; maxLines = 4; setPadding(0, dp(8), dp(8), dp(8)); layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
        bar.addView(input)
        bar.addView(TextView(this).apply { text = "↑"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(bg); gravity = Gravity.CENTER; background = pill(blue, blue, dp(20)); layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)); setOnClickListener { send() } })
        root.addView(LinearLayout(this).apply { setPadding(dp(16), dp(4), dp(16), dp(16)); addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) })
        setContentView(root)
        updateModeUi(); renderChat()
    }
    override fun onResume() {
        super.onResume(); refreshBadge()
        AgentService.onResult = { msg -> runOnUiThread { pushMsg("ai", msg) } }
        AgentService.pendingReply?.let { pushMsg("ai", it); AgentService.pendingReply = null }
    }

    private fun updateModeUi() {
        modeBtn.text = if (chatMode) "💬 纯聊天模式（点击切换）" else "📱 控手机模式（点击切换）"
        modeBtn.setTextColor(if (chatMode) Color.parseColor("#81C995") else blue)
        modeBtn.background = pill(card, if (chatMode) Color.parseColor("#81C995") else blue, dp(16))
        input.hint = if (chatMode) "随便聊聊，我会自动记住你的偏好…" else "让 AI 帮你操作手机…"
    }

    private fun refreshBadge() {
        val ok = Settings.canDrawOverlays(this) && AgentService.instance != null && loadKey().isNotEmpty()
        badge.text = if (ok) "● 已就绪" else "● 去配置"
        badge.setTextColor(Color.parseColor(if (ok) "#81C995" else "#FDD663"))
    }

    private fun createSession(): ChatSession {
        val s = ChatSession(System.currentTimeMillis().toString(), "新对话", mutableListOf())
        sessions.add(0, s); store.saveSessions(sessions); return s
    }

    private fun pushMsg(role: String, text: String, think: String = "") {
        if (current.msgs.isEmpty() && role == "user") current.title = text.take(16)
        current.msgs.add(ChatMsg(role, text, think))
        store.saveSessions(sessions)
        renderChat()
    }

    private fun renderChat() {
        chat.removeAllViews()
        if (current.msgs.isEmpty()) {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(24), 0, dp(12)) }
            box.addView(TextView(this).apply {
                text = "你好，\n想让我帮你做什么？"; textSize = 28f; typeface = Typeface.DEFAULT_BOLD; setTextColor(blue)
                post { paint.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, intArrayOf(Color.parseColor("#4285F4"), Color.parseColor("#9B72CB"), Color.parseColor("#D96570")), null, Shader.TileMode.CLAMP); invalidate() }
            })
            box.addView(TextView(this).apply { text = "下方可随时切换「📱 控手机」或「💬 纯聊天」"; textSize = 13f; setTextColor(txt2); setPadding(0, dp(8), 0, dp(20)) })
            if (store.loadMemories().isEmpty()) {
                box.addView(TextView(this).apply {
                    text = "🧠 首次使用推荐：点这里让我系统性问你 4 个小问题，记住你的常用 App 和偏好 →"
                    textSize = 14f; setTextColor(Color.parseColor("#FDD663")); setPadding(dp(16), dp(14), dp(16), dp(14))
                    background = pill(Color.parseColor("#2A2618"), Color.parseColor("#FDD663"), dp(16))
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
                    setOnClickListener { startOnboarding() }
                })
            }
            listOf("⚙  打开系统设置并搜索蓝牙", "🔋  打开设置查看电池用量", "💬  直接和我聊聊天").forEach { s ->
                box.addView(TextView(this).apply {
                    text = s; textSize = 14f; setTextColor(txt1); setPadding(dp(16), dp(13), dp(16), dp(13)); background = pill(card, border, dp(16))
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
                    setOnClickListener {
                        if (s.startsWith("💬")) { chatMode = true; updateModeUi(); input.requestFocus() }
                        else { chatMode = false; updateModeUi(); val t = s.substringAfter("  "); input.setText(t); input.setSelection(t.length) }
                    }
                })
            }
            chat.addView(box); return
        }
        current.msgs.forEach { m -> addBubbleView(m.role == "user", m.text, m.think) }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun addBubbleView(isUser: Boolean, text: String, think: String = ""): Pair<TextView?, TextView> {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = if (isUser) Gravity.END else Gravity.START; layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) } }
        var thTv: TextView? = null
        if (!isUser && think.isNotEmpty()) {
            thTv = TextView(this).apply { this.text = "💭 $think"; textSize = 11.5f; setTextColor(Color.parseColor("#8AB4F8")); setPadding(dp(6), 0, dp(6), dp(4)) }
            wrap.addView(thTv)
        }
        val tv = TextView(this).apply {
            this.text = text; textSize = 15f; setTextColor(txt1); setPadding(dp(14), dp(10), dp(14), dp(10))
            background = if (isUser) pill(Color.parseColor("#282A2C"), border, dp(18)) else null
        }
        wrap.addView(tv); chat.addView(wrap)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return Pair(thTv, tv)
    }

    private fun startOnboarding() {
        if (loadKey().isEmpty()) { Toast.makeText(this, "请先点右上角 ⚙ 填好 API Key", Toast.LENGTH_SHORT).show(); showConfig(); return }
        if (current.msgs.isNotEmpty()) current = createSession()
        chatMode = true; onboarding = true; updateModeUi()
        current.title = "🧠 初始偏好建档"
        pushMsg("user", "你好，请开始帮我建立个人使用偏好记忆吧！")
        runChat()
    }

    private fun send() {
        val text = input.text.toString().trim().ifEmpty { return }
        val key = loadKey()
        if (key.isEmpty()) { Toast.makeText(this, "请先点右上角 ⚙ 填 API Key", Toast.LENGTH_SHORT).show(); showConfig(); return }
        input.setText("")
        pushMsg("user", text)

        if (chatMode) {
            runChat()
        } else {
            if (!Settings.canDrawOverlays(this) || AgentService.instance == null) {
                Toast.makeText(this, "控手机模式需要先开悬浮窗和无障碍", Toast.LENGTH_SHORT).show(); showConfig(); return
            }
            pushMsg("ai", "✦ 收到，正在深度规划并在悬浮窗等你批准…")
            val sp = getSharedPreferences("cfg", MODE_PRIVATE)
            val ctx = current.msgs.takeLast(8).joinToString("\n") { "${if (it.role == "user") "用户" else "助手"}:${it.text.take(80)}" }
            AgentService.instance?.startTask(
                sp.getString("url", "https://api.deepseek.com/v1/chat/completions")!!,
                sp.getString("model", "deepseek-v4-pro")!!, key, text, ctx, store.memoryBlock()
            )
        }
    }
    private fun runChat() {
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        val url = sp.getString("url", "https://api.deepseek.com/v1/chat/completions")!!
        val model = sp.getString("model", "deepseek-v4-pro")!!
        val key = loadKey()
        val (thTv, ansTv) = addBubbleView(false, "思考中…", "正在连接 DeepSeek 最高推理…")

        thread {
            val baseSys = if (onboarding) {
                """你是用户的私人手机 AI 助理，正在进行【首次建档采访】。请温柔自然、每次只问1到2个简短问题，分4轮依次了解：1.怎么称呼及喜欢的聊天风格；2.听歌/看视频/聊天/记笔记/购物各常用哪个App；3.常用文件、下载资料或笔记放哪里；4.不想让AI碰的禁区（提醒别发密码银行卡）。每轮拿到信息就在回复末尾附隐藏标签 [MEM: 一句简短事实] 自动记忆。4轮问完做个简短总结说建档完成。"""
            } else {
                """你是用户的私人手机 AI 助理（当前为纯聊天模式，不操作手机）。已知用户记忆：\n${store.memoryBlock()}\n规则：如果用户透露了新的偏好、文件位置、常用App或说“记住XXX”，在回复最后附上 [MEM: 一句简短事实]（可多条），系统会自动保存。"""
            }
            val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", baseSys))
            current.msgs.takeLast(12).forEach { m -> msgs.put(JSONObject().put("role", if (m.role == "user") "user" else "assistant").put("content", m.text)) }

            val res = streamChat(url, model, key, msgs, true) { th, ans ->
                runOnUiThread {
                    if (th.isNotEmpty()) thTv?.text = "💭 ${th.takeLast(220)}"
                    if (ans.isNotEmpty()) ansTv.text = ans
                    scroll.fullScroll(View.FOCUS_DOWN)
                }
            }
            runOnUiThread {
                if (res == null) { ansTv.text = "✖ 请求失败，请检查网络或 API Key"; return@runOnUiThread }
                val (clean, added) = store.extractMemories(res.second)
                val finalTxt = if (added.isNotEmpty()) "$clean\n\n🧠 已自动记住：${added.joinToString("；")}" else clean
                if (clean.contains("建档完成")) onboarding = false
                current.msgs.add(ChatMsg("ai", finalTxt, res.first.takeLast(200)))
                store.saveSessions(sessions); renderChat()
            }
        }
    }

    private fun streamChat(url: String, model: String, key: String, msgs: JSONArray, maxThink: Boolean, onTick: (String, String) -> Unit): Pair<String, String>? = runCatching {
        val body = JSONObject().put("model", model).put("stream", true).put("messages", msgs)
        if (maxThink) body.put("thinking", JSONObject().put("type", "enabled")).put("reasoning_effort", "max")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; setRequestProperty("Authorization", "Bearer $key"); setRequestProperty("Content-Type", "application/json")
            doOutput = true; connectTimeout = 20000; readTimeout = 120000
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        if (conn.responseCode == 400 && maxThink) return streamChat(url, model, key, msgs, false, onTick)
        if (conn.responseCode !in 200..299) return null
        val th = StringBuilder(); val ans = StringBuilder(); var last = 0L
        conn.inputStream.bufferedReader().useLines { lines ->
            for (raw in lines) {
                if (!raw.startsWith("data:")) continue
                val d = raw.removePrefix("data:").trim()
                if (d == "[DONE]" || d.isEmpty()) continue
                runCatching {
                    val delta = JSONObject(d).getJSONArray("choices").getJSONObject(0).getJSONObject("delta")
                    if (!delta.isNull("reasoning_content")) th.append(delta.optString("reasoning_content", ""))
                    if (!delta.isNull("content")) ans.append(delta.optString("content", ""))
                    val now = System.currentTimeMillis()
                    if (now - last > 120) { last = now; onTick(th.toString(), ans.toString()) }
                }
            }
        }
        Pair(th.toString(), ans.toString())
    }.getOrNull()

    private fun showMenu() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(card); setPadding(dp(16), dp(14), dp(16), dp(14)) }
        var dlg: AlertDialog? = null
        fun rowBtn(t: String, color: Int = txt1, fn: () -> Unit) = TextView(this).apply {
            text = t; textSize = 14f; setTextColor(color); setPadding(dp(12), dp(11), dp(12), dp(11))
            background = pill(bg, border, dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
            setOnClickListener { dlg?.dismiss(); fn() }
        }
        box.addView(rowBtn("＋ 发起新对话", blue) { onboarding = false; current = createSession(); renderChat() })
        box.addView(rowBtn("🧠 我的记忆（${store.loadMemories().size} 条）", Color.parseColor("#81C995")) { showMemories() })
        box.addView(rowBtn("🎯 重新做一次偏好建档问答", Color.parseColor("#FDD663")) { startOnboarding() })
        box.addView(TextView(this).apply { text = "历史会话（点切换 / 长按删除）"; textSize = 12f; setTextColor(txt2); setPadding(dp(4), dp(8), 0, dp(6)) })

        sessions.forEach { s ->
            val tv = rowBtn((if (s.id == current.id) "● " else "○ ") + s.title, if (s.id == current.id) blue else txt1) {
                onboarding = false; current = s; renderChat()
            }
            tv.setOnLongClickListener {
                sessions.remove(s); if (sessions.isEmpty()) createSession()
                if (current.id == s.id) current = sessions.first()
                store.saveSessions(sessions); renderChat(); dlg?.dismiss(); true
            }
            box.addView(tv)
        }
        dlg = AlertDialog.Builder(this).setTitle("会话与记忆").setView(ScrollView(this).apply { addView(box) }).setNegativeButton("关闭", null).show()
    }

    private fun showMemories() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(card); setPadding(dp(16), dp(14), dp(16), dp(10)) }
        val mems = store.loadMemories()
        val et = EditText(this).apply { hint = "手动新增一条记忆（如：听歌用网易云）"; setTextColor(txt1); setHintTextColor(txt2); textSize = 14f }
        box.addView(et)
        var dlg: AlertDialog? = null
        box.addView(Button(this).apply { text = "＋ 添加记忆"; setOnClickListener { if (store.addMemory(et.text.toString())) { Toast.makeText(this@MainActivity, "已记住", Toast.LENGTH_SHORT).show(); dlg?.dismiss(); showMemories() } } })
        box.addView(TextView(this).apply { text = if (mems.isEmpty()) "暂无记忆，可手动添加或点菜单做建档问答" else "已记住的内容（点击某条可删除）："; textSize = 12f; setTextColor(txt2); setPadding(0, dp(10), 0, dp(6)) })
        mems.forEach { m ->
            box.addView(TextView(this).apply {
                text = "• $m"; textSize = 13.5f; setTextColor(txt1); setPadding(dp(10), dp(8), dp(10), dp(8)); background = pill(bg, border, dp(10))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) }
                setOnClickListener { mems.remove(m); store.saveMemories(mems); dlg?.dismiss(); showMemories() }
            })
        }
        dlg = AlertDialog.Builder(this).setTitle("🧠 我的记忆库").setView(ScrollView(this).apply { addView(box) }).setNegativeButton("关闭", null).show()
    }

    private fun showConfig() {
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(card); setPadding(dp(18), dp(14), dp(18), dp(10)) }
        box.addView(Button(this).apply { text = if (Settings.canDrawOverlays(this@MainActivity)) "✓ 悬浮窗已开" else "1. 开启悬浮窗权限"; setOnClickListener { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } })
        box.addView(Button(this).apply { text = if (AgentService.instance != null) "✓ 无障碍已开" else "2. 开启无障碍服务"; setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
        fun et(h: String, v: String) = EditText(this).apply { hint = h; setText(v); setTextColor(txt1); setHintTextColor(txt2); textSize = 14f }
        val u = et("接口地址", sp.getString("url", "https://api.deepseek.com/v1/chat/completions")!!)
        val m = et("模型名", sp.getString("model", "deepseek-v4-pro")!!)
        val k = et("粘贴 API Key", loadKey())
        listOf(u, m, k).forEach { box.addView(it) }
        AlertDialog.Builder(this).setTitle("权限与模型配置").setView(box).setPositiveButton("保存") { _, _ ->
            sp.edit().putString("url", u.text.toString().trim()).putString("model", m.text.toString().trim()).apply()
            k.text.toString().trim().takeIf { it.isNotEmpty() }?.let { saveKey(it) }
            refreshBadge(); Toast.makeText(this, "已加密保存", Toast.LENGTH_SHORT).show()
        }.setNegativeButton("关闭", null).show()
    }

    private fun pill(fill: Int, stroke: Int, r: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = r.toFloat(); setStroke(dp(1), stroke) }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey("agent_k", null)?.let { return it as SecretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("agent_k", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun saveKey(raw: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("k", Base64.encodeToString(c.doFinal(raw.toByteArray()), Base64.NO_WRAP)).putString("iv", Base64.encodeToString(c.iv, Base64.NO_WRAP)).apply()
    }

    private fun loadKey(): String = runCatching {
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(sp.getString("iv", "")!!, Base64.NO_WRAP))) }
        String(c.doFinal(Base64.decode(sp.getString("k", "")!!, Base64.NO_WRAP)))
    }.getOrDefault("")
}
// END_MAIN
