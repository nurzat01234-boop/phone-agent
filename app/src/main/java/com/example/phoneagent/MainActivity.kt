package com.example.phoneagent

import android.content.Intent
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MainActivity : AppCompatActivity() {

    private val bgDark = Color.parseColor("#131314")
    private val surfaceDark = Color.parseColor("#1E1F20")
    private val bubbleUser = Color.parseColor("#282A2C")
    private val borderGray = Color.parseColor("#333537")
    private val textPrimary = Color.parseColor("#E3E3E3")
    private val textSecondary = Color.parseColor("#9AA0A6")
    private val accentBlue = Color.parseColor("#8AB4F8")

    private lateinit var statusBadge: TextView
    private lateinit var chatContainer: LinearLayout
    private lateinit var welcomeBox: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var taskInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bgDark
        window.navigationBarColor = bgDark

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgDark)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(16), dp(12))
        }
        val title = TextView(this).apply {
            text = "✦ AI 手机助手"
            setTextColor(textPrimary)
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        statusBadge = TextView(this).apply {
            textSize = 12f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pillBg(surfaceDark, borderGray, dp(20))
            setOnClickListener { showSettingsDialog() }
        }
        val btnSettings = TextView(this).apply {
            text = "⚙"
            textSize = 20f
            setTextColor(textSecondary)
            setPadding(dp(14), dp(4), dp(6), dp(4))
            setOnClickListener { showSettingsDialog() }
        }
        topBar.addView(title)
        topBar.addView(statusBadge)
        topBar.addView(btnSettings)
        root.addView(topBar)

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        chatContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }

        welcomeBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(36), 0, dp(16))
        }
        val greeting = TextView(this).apply {
            text = "你好，\n想让我帮你操作什么？"
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(dp(4).toFloat(), 1f)
            setTextColor(accentBlue)
            post {
                paint.shader = LinearGradient(
                    0f, 0f, width.toFloat(), 0f,
                    intArrayOf(
                        Color.parseColor("#4285F4"),
                        Color.parseColor("#9B72CB"),
                        Color.parseColor("#D96570")
                    ),
                    null, Shader.TileMode.CLAMP
                )
                invalidate()
            }
        }
        val subHint = TextView(this).apply {
            text = "输入一句自然语言，我会像真人一样在屏幕上高亮、点击并找路"
            textSize = 14f
            setTextColor(textSecondary)
            setPadding(0, dp(10), 0, dp(28))
        }
        welcomeBox.addView(greeting)
        welcomeBox.addView(subHint)

        val presets = listOf(
            "⚙  打开系统设置并搜索蓝牙",
            "🔋  打开设置查看电池用量",
            "🔇  打开声音设置看看音量",
            "🌐  打开设置检查 Wi-Fi 状态"
        )
        presets.forEach { label ->
            val chip = TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(textPrimary)
                setPadding(dp(18), dp(14), dp(18), dp(14))
                background = pillBg(surfaceDark, borderGray, dp(16))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                }
                setOnClickListener {
                    val cleanTask = label.substringAfter("  ")
                    taskInput.setText(cleanTask)
                    taskInput.setSelection(cleanTask.length)
                }
            }
            welcomeBox.addView(chip)
        }
        chatContainer.addView(welcomeBox)
        scrollView.addView(chatContainer)
        root.addView(scrollView)

        val bottomWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        val inputPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg(surfaceDark, borderGray, dp(28))
            setPadding(dp(18), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        taskInput = EditText(this).apply {
            hint = "让 AI 帮你操作手机..."
            setHintTextColor(textSecondary)
            setTextColor(textPrimary)
            textSize = 15f
            background = null
            maxLines = 4
            setPadding(0, dp(10), dp(8), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        val btnSend = TextView(this).apply {
            text = "↑"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(bgDark)
            gravity = Gravity.CENTER
            background = pillBg(accentBlue, accentBlue, dp(22))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { handleSendTask() }
        }
        inputPill.addView(taskInput)
        inputPill.addView(btnSend)
        bottomWrap.addView(inputPill)
        root.addView(bottomWrap)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshStatusBadge()
    }

    private fun refreshStatusBadge() {
        val overlayOk = Settings.canDrawOverlays(this)
        val a11yOk = AgentService.instance != null
        val keyOk = loadApiKey().isNotEmpty()
        if (overlayOk && a11yOk && keyOk) {
            statusBadge.text = "● 已就绪"
            statusBadge.setTextColor(Color.parseColor("#81C995"))
        } else {
            statusBadge.text = "● 去配置"
            statusBadge.setTextColor(Color.parseColor("#FDD663"))
        }
    }

    private fun handleSendTask() {
        val task = taskInput.text.toString().trim()
        if (task.isEmpty()) return

        val apiKey = loadApiKey()
        if (apiKey.isEmpty() || !Settings.canDrawOverlays(this) || AgentService.instance == null) {
            Toast.makeText(this, "请先完成权限和 API Key 配置", Toast.LENGTH_SHORT).show()
            showSettingsDialog()
            return
        }

        welcomeBox.visibility = View.GONE
        addChatBubble(task, isUser = true)
        addChatBubble("✦ 收到，正在接管屏幕并显示高亮控制条…", isUser = false)
        taskInput.setText("")

        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        AgentService.instance?.startTask(
            apiUrl = sp.getString("url", "https://api.deepseek.com/v1/chat/completions")!!,
            model = sp.getString("model", "deepseek-chat")!!,
            apiKey = apiKey,
            task = task
        )
    }

    private fun addChatBubble(text: String, isUser: Boolean) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isUser) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        val tv = TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(textPrimary)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = if (isUser) pillBg(bubbleUser, bubbleUser, dp(20)) else null
        }
        row.addView(tv)
        chatContainer.addView(row)
        scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun showSettingsDialog() {
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surfaceDark)
            setPadding(dp(20), dp(18), dp(20), dp(12))
        }

        val btnOverlay = Button(this).apply {
            val ok = Settings.canDrawOverlays(this@MainActivity)
            text = if (ok) "✓ 悬浮窗权限已开启" else "1. 点击开启悬浮窗
