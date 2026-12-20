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
import java.security.KeyStore
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

class MainActivity : AppCompatActivity() {
    private val bg = Color.parseColor("#131314")
    private val card = Color.parseColor("#1E1F20")
    private val border = Color.parseColor("#333537")
    private val txt1 = Color.parseColor("#E3E3E3")
    private val txt2 = Color.parseColor("#9AA0A6")
    private val blue = Color.parseColor("#8AB4F8")

    private lateinit var badge: TextView
    private lateinit var chat: LinearLayout
    private lateinit var welcome: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg) }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(14), dp(14), dp(10)) }
        top.addView(TextView(this).apply { text = "✦ AI 手机助手"; setTextColor(txt1); textSize = 19f; typeface = Typeface.DEFAULT_BOLD; layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) })
        badge = TextView(this).apply { textSize = 12f; setPadding(dp(12), dp(6), dp(12), dp(6)); background = pill(card, border, dp(20)); setOnClickListener { showConfig() } }
        top.addView(badge)
        top.addView(TextView(this).apply { text = "⚙"; textSize = 20f; setTextColor(txt2); setPadding(dp(12), dp(4), dp(4), dp(4)); setOnClickListener { showConfig() } })
        root.addView(top)

        scroll = ScrollView(this).apply { isFillViewport = true; layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f) }
        chat = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(20)) }
        welcome = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(32), 0, dp(16)) }

        welcome.addView(TextView(this).apply {
            text = "你好，\n想让我帮你操作什么？"; textSize = 28f; typeface = Typeface.DEFAULT_BOLD; setTextColor(blue)
            post { paint.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, intArrayOf(Color.parseColor("#4285F4"), Color.parseColor("#9B72CB"), Color.parseColor("#D96570")), null, Shader.TileMode.CLAMP); invalidate() }
        })
        welcome.addView(TextView(this).apply { text = "输入一句自然语言，我会像真人一样在屏幕上高亮、点击并找路"; textSize = 13f; setTextColor(txt2); setPadding(0, dp(10), 0, dp(24)) })

        listOf("⚙  打开系统设置并搜索蓝牙", "🔋  打开设置查看电池用量", "🔇  打开声音设置看看音量", "🌐  打开设置检查 Wi-Fi 状态").forEach { s ->
            welcome.addView(TextView(this).apply {
                text = s; textSize = 14f; setTextColor(txt1); setPadding(dp(16), dp(13), dp(16), dp(13)); background = pill(card, border, dp(16))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
                setOnClickListener { val t = s.substringAfter("  "); input.setText(t); input.setSelection(t.length) }
            })
        }
        chat.addView(welcome); scroll.addView(chat); root.addView(scroll)

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = pill(card, border, dp(28)); setPadding(dp(16), dp(6), dp(8), dp(6)) }
        input = EditText(this).apply { hint = "让 AI 帮你操作手机..."; setHintTextColor(txt2); setTextColor(txt1); textSize = 15f; background = null; maxLines = 4; setPadding(0, dp(8), dp(8), dp(8)); layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
        bar.addView(input)
        bar.addView(TextView(this).apply { text = "↑"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(bg); gravity = Gravity.CENTER; background = pill(blue, blue, dp(20)); layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)); setOnClickListener { send() } })
        root.addView(LinearLayout(this).apply { setPadding(dp(16), dp(8), dp(16), dp(16)); addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); refreshBadge() }

    private fun refreshBadge() {
        val ok = Settings.canDrawOverlays(this) && AgentService.instance != null && loadKey().isNotEmpty()
        badge.text = if (ok) "● 已就绪" else "● 去配置"
        badge.setTextColor(Color.parseColor(if (ok) "#81C995" else "#FDD663"))
    }

    private fun send() {
        val task = input.text.toString().trim().ifEmpty { return }
        val key = loadKey()
        if (key.isEmpty() || !Settings.canDrawOverlays(this) || AgentService.instance == null) {
            Toast.makeText(this, "请先完成权限和 API Key 配置", Toast.LENGTH_SHORT).show(); showConfig(); return
        }
        welcome.visibility = View.GONE
        addBubble(task, true); addBubble("✦ 收到，正在接管屏幕并显示高亮控制条…", false); input.setText("")
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        AgentService.instance?.startTask(sp.getString("url", "https://api.deepseek.com/v1/chat/completions")!!, sp.getString("model", "deepseek-chat")!!, key, task)
    }

    private fun addBubble(t: String, user: Boolean) {
        val row = LinearLayout(this).apply { gravity = if (user) Gravity.END else Gravity.START; layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) } }
        row.addView(TextView(this).apply { text = t; textSize = 15f; setTextColor(txt1); setPadding(dp(14), dp(10), dp(14), dp(10)); background = if (user) pill(Color.parseColor("#282A2C"), border, dp(18)) else null })
        chat.addView(row); scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun showConfig() {
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(card); setPadding(dp(18), dp(14), dp(18), dp(10)) }
        box.addView(Button(this).apply { text = if (Settings.canDrawOverlays(this@MainActivity)) "✓ 悬浮窗已开" else "1. 开启悬浮窗权限"; setOnClickListener { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } })
        box.addView(Button(this).apply { text = if (AgentService.instance != null) "✓ 无障碍已开" else "2. 开启无障碍服务"; setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
        fun et(h: String, v: String) = EditText(this).apply { hint = h; setText(v); setTextColor(txt1); setHintTextColor(txt2); textSize = 14f }
        val u = et("接口地址", sp.getString("url", "https://api.deepseek.com/v1/chat/completions")!!)
        val m = et("模型名", sp.getString("model", "deepseek-chat")!!)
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
