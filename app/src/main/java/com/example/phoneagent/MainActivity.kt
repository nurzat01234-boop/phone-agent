package com.example.phoneagent

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MainActivity : AppCompatActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var chatBox: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var inputEt: EditText
    private lateinit var modeBtn: Button
    private lateinit var webBtn: Button
    private lateinit var permBar: LinearLayout
    private lateinit var titleTv: TextView

    private var controlMode = true
    private var webSearchOn = true
    private var onboardingMode = false
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webSearchOn = LocalStore.isWebSearchOn(this)
        buildUi()
        refreshChatView()
        if (LocalStore.getMemories(this).isEmpty() && LocalStore.getCurrentSession(this).msgs.isEmpty()) {
            startOnboarding(auto = true)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermBanner()
        AgentService.onResult = { reply ->
            mainHandler.post { refreshChatView() }
        }
        AgentService.pendingReply?.let {
            AgentService.pendingReply = null
            refreshChatView()
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#131314"))
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 32, 24, 20)
            setBackgroundColor(Color.parseColor("#1E1F20"))
        }
        val menuBtn = pillBtn("☰", "#2B2D31") { showMenuDialog() }
        titleTv = TextView(this).apply {
            text = "AI 手机助手"
            setTextColor(Color.parseColor("#E3E3E3"))
            textSize = 18f
            setPadding(24, 0, 24, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val cfgBtn = pillBtn("⚙", "#2B2D31") { showConfigDialog() }
        topBar.addView(menuBtn)
        topBar.addView(titleTv)
        topBar.addView(cfgBtn)
        root.addView(topBar)

        permBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 14, 24, 14)
            setBackgroundColor(Color.parseColor("#2A2118"))
        }
        root.addView(permBar)

        chatScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        chatBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
        }
        chatScroll.addView(chatBox)
        root.addView(chatScroll)

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(20, 10, 20, 6)
            setBackgroundColor(Color.parseColor("#1E1F20"))
        }
        modeBtn = pillBtn("📱 控手机", "#283747") {
            controlMode = !controlMode
            if (controlMode) onboardingMode = false
            updateModeBtns()
        }
        webBtn = pillBtn("🌐 联网:开", "#1E3A2F") {
            webSearchOn = !webSearchOn
            LocalStore.setWebSearchOn(this, webSearchOn)
            updateModeBtns()
        }
        val memBtn = pillBtn("🧠 记忆", "#2B2D31") { showMemoryDialog() }
        modeRow.addView(modeBtn)
        modeRow.addView(spacer(14))
        modeRow.addView(webBtn)
        modeRow.addView(spacer(14))
        modeRow.addView(memBtn)
        root.addView(modeRow)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20, 10, 20, 24)
            setBackgroundColor(Color.parseColor("#1E1F20"))
        }
        inputEt = EditText(this).apply {
            hint = "告诉我你想做什么，或随便聊聊…"
            setHintTextColor(Color.parseColor("#8E918F"))
            setTextColor(Color.parseColor("#E3E3E3"))
            setBackgroundColor(Color.parseColor("#2B2D31"))
            setPadding(28, 22, 28, 22)
            maxLines = 4
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sendBtn = pillBtn("发送", "#8AB4F8", "#131314") { onSendClick() }
        inputRow.addView(inputEt)
        inputRow.addView(spacer(16))
        inputRow.addView(sendBtn)
        root.addView(inputRow)

        setContentView(root)
        updateModeBtns()
    }
    private fun updateModeBtns() {
        modeBtn.text = if (controlMode) "📱 控手机" else "💬 纯聊天"
        modeBtn.setBackgroundColor(Color.parseColor(if (controlMode) "#283747" else "#2B2D31"))
        webBtn.text = if (webSearchOn) "🌐 联网:开" else "🌐 联网:关"
        webBtn.setBackgroundColor(Color.parseColor(if (webSearchOn) "#1E3A2F" else "#2B2D31"))
    }

    private fun pillBtn(txt: String, bg: String, fg: String = "#E3E3E3", onClick: () -> Unit): Button {
        return Button(this).apply {
            text = txt
            setTextColor(Color.parseColor(fg))
            setBackgroundColor(Color.parseColor(bg))
            setPadding(24, 12, 24, 12)
            textSize = 13f
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { onClick() }
        }
    }

    private fun spacer(w: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(w, 1) }

    private fun isAccEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val target = ComponentName(this, AgentService::class.java).flattenToString()
        return TextUtils.SimpleStringSplitter(':').apply { setString(enabled) }.any { it.equals(target, true) }
    }

    private fun refreshPermBanner() {
        permBar.removeAllViews()
        val accOk = isAccEnabled()
        val ovOk = Settings.canDrawOverlays(this)
        if (accOk && ovOk) {
            permBar.visibility = View.GONE
            return
        }
        permBar.visibility = View.VISIBLE
        val tv = TextView(this).apply {
            text = "控手机需开启：" + listOfNotNull(if (!accOk) "无障碍" else null, if (!ovOk) "悬浮窗" else null).joinToString("、")
            setTextColor(Color.parseColor("#FFB74D"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        permBar.addView(tv)
        if (!accOk) {
            permBar.addView(pillBtn("开无障碍", "#4E342E") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            })
        }
        if (!ovOk) {
            permBar.addView(spacer(10))
            permBar.addView(pillBtn("开悬浮窗", "#4E342E") {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            })
        }
    }

    private fun refreshChatView() {
        val s = LocalStore.getCurrentSession(this)
        titleTv.text = if (s.title == "新对话") "AI 手机助手" else s.title
        chatBox.removeAllViews()
        if (s.msgs.isEmpty()) {
            addBubble("assistant", "你好！点击左下角可随时切换「📱 控手机」和「💬 纯聊天」，点「🌐 联网」可开关实时搜索。")
        } else {
            s.msgs.forEach { addBubble(it.role, it.text) }
        }
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun addBubble(role: String, text: String): TextView {
        val isUser = role == "user"
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isUser) Gravity.END else Gravity.START
            setPadding(0, 8, 0, 8)
        }
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#E3E3E3"))
            textSize = 15f
            setBackgroundColor(Color.parseColor(if (isUser) "#283747" else "#1E1F20"))
            setPadding(28, 20, 28, 20)
            setTextIsSelectable(true)
            maxWidth = (resources.displayMetrics.widthPixels * 0.85).toInt()
        }
        wrap.addView(tv)
        chatBox.addView(wrap)
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun onSendClick() {
        val text = inputEt.text.toString().trim()
        if (text.isEmpty() || busy) return
        val key = loadKey()
        if (key.isBlank()) {
            Toast.makeText(this, "请先点右上角 ⚙ 填写 DeepSeek API Key", Toast.LENGTH_LONG).show()
            showConfigDialog()
            return
        }
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        val url = sp.getString("url", "https://api.deepseek.com/v1/chat/completions")!!
        val model = sp.getString("model", "deepseek-v4-pro")!!
        val session = LocalStore.getCurrentSession(this)

        inputEt.setText("")
        LocalStore.addMessage(this, session.id, "user", text)
        addBubble("user", text)

        if (controlMode) {
            if (!isAccEnabled() || !Settings.canDrawOverlays(this)) {
                addBubble("assistant", "请先开启顶部提示的「无障碍」和「悬浮窗」权限，或切到「💬 纯聊天」模式。")
                return
            }
            val svc = AgentService.instance
            if (svc == null) {
                addBubble("assistant", "无障碍服务尚未连接，请在系统设置中重新开关一次「AI 手机助手」。")
                return
            }
            addBubble("assistant", "收到！已启动悬浮控制条，正在为你规划步骤…")
            svc.startTask(text, key, url, model, session.id, webSearchOn)
        } else {
            runPureChat(text, key, url, model, session.id)
        }
    }

    private fun runPureChat(userText: String, key: String, url: String, model: String, sid: String) {
        busy = true
        val aiTv = addBubble("assistant", if (webSearchOn && !onboardingMode) "🌐 正在联网搜索…" else "💭 深度思考中…")
        Thread {
            try {
                var webCtx = ""
                var webSrc = ""
                if (webSearchOn && !onboardingMode) {
                    val sr = WebSearch.search(key, url, userText, 5)
                    if (sr.ok && sr.context.isNotBlank()) {
                        webCtx = sr.context
                        webSrc = sr.sources
                    } else if (!sr.ok) {
                        mainHandler.post { aiTv.text = "⚠ 联网搜索跳过（${sr.error}），改为直接思考…" }
                    }
                }
                val memPrompt = LocalStore.memoriesPrompt(this)
                val sys = buildString {
                    append("你是用户的私人 AI 助手，请用自然亲切的中文回答。\n")
                    append("已知的用户记忆：\n$memPrompt\n")
                    append("如果用户在对话中透露了值得长期记住的偏好、常用路径或个人习惯，在回复末尾附带 [MEM: 简短记忆内容] 自动保存。\n")
                    if (onboardingMode) append("\n${LocalStore.ONBOARDING_PROMPT}\n")
                }
                val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", sys))
                val s = LocalStore.getCurrentSession(this)
                s.msgs.dropLast(1).takeLast(12).forEach { m ->
                    msgs.put(JSONObject().put("role", m.role).put("content", m.text))
                }
                val finalUser = if (webCtx.isNotBlank()) {
                    "用户问题：$userText\n\n以下是刚搜到的实时网页资料，请结合这些最新信息回答：\n$webCtx"
                } else userText
                msgs.put(JSONObject().put("role", "user").put("content", finalUser))

                val ans = callStreamChat(url, key, model, msgs) { preview ->
                    mainHandler.post {
                        aiTv.text = preview
                        chatScroll.fullScroll(View.FOCUS_DOWN)
                    }
                }
                val clean = LocalStore.extractAndSaveMemories(this, ans)
                val display = if (webSrc.isNotBlank()) "$clean\n\n🌐 参考来源：\n$webSrc" else clean
                LocalStore.addMessage(this, sid, "assistant", display)
                mainHandler.post {
                    aiTv.text = display
                    chatScroll.fullScroll(View.FOCUS_DOWN)
                    busy = false
                }
            } catch (e: Exception) {
                mainHandler.post {
                    aiTv.text = "出错了：${e.message}"
                    busy = false
                }
            }
        }.start()
    }
    private fun callStreamChat(
        url: String, key: String, model: String, msgs: JSONArray, onUpdate: (String) -> Unit
    ): String {
        return try {
            doStreamOnce(url, key, model, msgs, withThinking = true, onUpdate)
        } catch (e: IllegalStateException) {
            if (e.message?.startsWith("HTTP 400") == true) {
                doStreamOnce(url, key, model, msgs, withThinking = false, onUpdate)
            } else throw e
        }
    }

    private fun doStreamOnce(
        url: String, key: String, model: String, msgs: JSONArray, withThinking: Boolean, onUpdate: (String) -> Unit
    ): String {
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
            throw IllegalStateException("HTTP $code: ${err.take(160)}")
        }
        val thinkSb = StringBuilder()
        val contentSb = StringBuilder()
        var lastUi = 0L
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { br ->
            var line: String?
            while (br.readLine().also { line = it } != null) {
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
                if (now - lastUi > 120) {
                    lastUi = now
                    val preview = buildString {
                        if (thinkSb.isNotEmpty()) append("💭 ${thinkSb.toString().takeLast(220)}\n\n")
                        append(contentSb.toString().ifBlank { "正在组织回复…" })
                    }
                    onUpdate(preview)
                }
            }
        }
        return contentSb.toString().ifBlank { thinkSb.toString() }
    }

    private fun showMenuDialog() {
        val items = arrayOf("＋ 发起新对话", "🕘 历史会话", "🧠 我的记忆", "🎯 重新做偏好建档问答")
        AlertDialog.Builder(this)
            .setTitle("菜单")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> { onboardingMode = false; LocalStore.newSession(this); refreshChatView() }
                    1 -> showHistoryDialog()
                    2 -> showMemoryDialog()
                    3 -> startOnboarding(auto = false)
                }
            }.show()
    }

    private fun showHistoryDialog() {
        val sessions = LocalStore.getSessions(this)
        if (sessions.isEmpty()) { Toast.makeText(this, "暂无历史会话", Toast.LENGTH_SHORT).show(); return }
        val labels = sessions.map { "${it.title}  (${it.updated})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("历史会话（点选切换，点删除清理）")
            .setItems(labels) { _, i ->
                onboardingMode = false
                LocalStore.setCurrentSessionId(this, sessions[i].id)
                refreshChatView()
            }
            .setNeutralButton("删除当前会话") { _, _ ->
                LocalStore.deleteSession(this, LocalStore.getCurrentSessionId(this))
                refreshChatView()
            }.show()
    }

    private fun showMemoryDialog() {
        val list = LocalStore.getMemories(this)
        val labels = if (list.isEmpty()) arrayOf("（还没有记忆，聊几句或点下方添加）") else list.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("🧠 我的记忆（点击某条可删除）")
            .setItems(labels) { _, i ->
                if (list.isNotEmpty()) {
                    LocalStore.deleteMemory(this, i)
                    Toast.makeText(this, "已删除该条记忆", Toast.LENGTH_SHORT).show()
                }
            }
            .setPositiveButton("＋ 手动添加") { _, _ ->
                val et = EditText(this).apply { hint = "例如：我的笔记都放在自带备忘录" }
                AlertDialog.Builder(this).setTitle("添加记忆").setView(et)
                    .setPositiveButton("保存") { _, _ ->
                        LocalStore.addMemory(this, et.text.toString())
                        Toast.makeText(this, "已记住", Toast.LENGTH_SHORT).show()
                    }.show()
            }
            .setNegativeButton("清空") { _, _ -> LocalStore.clearMemories(this) }
            .show()
    }

    private fun startOnboarding(auto: Boolean) {
        controlMode = false
        onboardingMode = true
        updateModeBtns()
        if (!auto) LocalStore.newSession(this)
        val sid = LocalStore.getCurrentSession(this).id
        val hi = "嗨！第一次配合，我用 4 个小问题快速了解一下你的习惯，以后干活更顺手。\n\n第 1 问：平时我怎么称呼你比较好？你最常想让我帮你用手机做什么？"
        LocalStore.addMessage(this, sid, "assistant", hi)
        refreshChatView()
    }

    private fun showConfigDialog() {
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 24, 40, 10) }
        val urlEt = EditText(this).apply { setText(sp.getString("url", "https://api.deepseek.com/v1/chat/completions")); hint = "API 地址" }
        val modEt = EditText(this).apply { setText(sp.getString("model", "deepseek-v4-pro")); hint = "模型名" }
        val keyEt = EditText(this).apply { setText(loadKey()); hint = "DeepSeek API Key (sk-...)" }
        box.addView(urlEt); box.addView(modEt); box.addView(keyEt)
        AlertDialog.Builder(this).setTitle("API 配置").setView(box)
            .setPositiveButton("保存") { _, _ ->
                sp.edit().putString("url", urlEt.text.toString().trim()).putString("model", modEt.text.toString().trim()).apply()
                saveKey(keyEt.text.toString().trim())
                Toast.makeText(this, "配置已加密保存", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("取消", null).show()
    }

    private fun getSecretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias("agent_k")) {
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            kg.init(KeyGenParameterSpec.Builder("agent_k", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            kg.generateKey()
        }
        return (ks.getEntry("agent_k", null) as KeyStore.SecretKeyEntry).secretKey
    }

    private fun saveKey(raw: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, getSecretKey()) }
        val enc = Base64.encodeToString(c.doFinal(raw.toByteArray()), Base64.NO_WRAP)
        val iv = Base64.encodeToString(c.iv, Base64.NO_WRAP)
        getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("k_enc", enc).putString("k_iv", iv).apply()
    }

    private fun loadKey(): String {
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        val enc = sp.getString("k_enc", null) ?: return ""
        val iv = sp.getString("k_iv", null) ?: return ""
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, getSecretKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(c.doFinal(Base64.decode(enc, Base64.NO_WRAP)))
        } catch (_: Exception) { "" }
    }
}
// END_MAIN
