package com.example.phoneagent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ChatMsg(val role: String, val text: String, val time: String)
data class Session(val id: String, var title: String, var updated: String, val msgs: MutableList<ChatMsg>)

object LocalStore {
    private const val PREF = "phone_agent_store"
    private fun sp(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun nowStr() = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date())

    fun isWebSearchOn(c: Context): Boolean = sp(c).getBoolean("web_search_on", true)
    fun setWebSearchOn(c: Context, on: Boolean) = sp(c).edit().putBoolean("web_search_on", on).apply()

    fun getMemories(c: Context): MutableList<String> {
        val arr = JSONArray(sp(c).getString("memories", "[]") ?: "[]")
        return MutableList(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }.toMutableList()
    }

    fun addMemory(c: Context, item: String) {
        val clean = item.trim()
        if (clean.isBlank()) return
        val list = getMemories(c)
        if (list.any { it == clean }) return
        list.add(0, clean)
        val trimmed = list.take(50)
        val arr = JSONArray()
        trimmed.forEach { arr.put(it) }
        sp(c).edit().putString("memories", arr.toString()).apply()
    }

    fun deleteMemory(c: Context, index: Int) {
        val list = getMemories(c)
        if (index in list.indices) {
            list.removeAt(index)
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            sp(c).edit().putString("memories", arr.toString()).apply()
        }
    }

    fun clearMemories(c: Context) = sp(c).edit().putString("memories", "[]").apply()

    fun memoriesPrompt(c: Context): String {
        val list = getMemories(c)
        if (list.isEmpty()) return "（暂无已保存的用户记忆）"
        return list.mapIndexed { i, m -> "${i + 1}. $m" }.joinToString("\n")
    }

    fun extractAndSaveMemories(c: Context, text: String): String {
        val regex = Regex("\\[MEM:\\s*(.+?)\\]")
        regex.findAll(text).forEach { m -> addMemory(c, m.groupValues[1]) }
        return text.replace(regex, "").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    fun getSessions(c: Context): MutableList<Session> {
        val arr = JSONArray(sp(c).getString("sessions", "[]") ?: "[]")
        val out = mutableListOf<Session>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val mArr = o.optJSONArray("msgs") ?: JSONArray()
            val msgs = mutableListOf<ChatMsg>()
            for (j in 0 until mArr.length()) {
                val mo = mArr.getJSONObject(j)
                msgs.add(ChatMsg(mo.optString("r"), mo.optString("t"), mo.optString("tm")))
            }
            out.add(Session(o.optString("id"), o.optString("title", "新对话"), o.optString("u", ""), msgs))
        }
        return out
    }

    fun saveSessions(c: Context, list: List<Session>) {
        val arr = JSONArray()
        list.take(30).forEach { s ->
            val mArr = JSONArray()
            s.msgs.takeLast(80).forEach { m ->
                mArr.put(JSONObject().put("r", m.role).put("t", m.text).put("tm", m.time))
            }
            arr.put(JSONObject().put("id", s.id).put("title", s.title).put("u", s.updated).put("msgs", mArr))
        }
        sp(c).edit().putString("sessions", arr.toString()).apply()
    }

    fun newSession(c: Context): Session {
        val s = Session("s_${System.currentTimeMillis()}", "新对话", nowStr(), mutableListOf())
        val list = getSessions(c)
        list.add(0, s)
        saveSessions(c, list)
        setCurrentSessionId(c, s.id)
        return s
    }

    fun getCurrentSessionId(c: Context): String = sp(c).getString("cur_sid", "") ?: ""
    fun setCurrentSessionId(c: Context, id: String) = sp(c).edit().putString("cur_sid", id).apply()

    fun getCurrentSession(c: Context): Session {
        val id = getCurrentSessionId(c)
        val list = getSessions(c)
        return list.firstOrNull { it.id == id } ?: list.firstOrNull() ?: newSession(c)
    }

    fun addMessage(c: Context, sessionId: String, role: String, text: String) {
        val list = getSessions(c)
        val idx = list.indexOfFirst { it.id == sessionId }
        val s = if (idx >= 0) list.removeAt(idx) else Session(sessionId, "新对话", nowStr(), mutableListOf())
        if (role == "user" && s.title == "新对话") s.title = text.replace("\n", " ").take(16)
        s.updated = nowStr()
        s.msgs.add(ChatMsg(role, text, nowStr()))
        list.add(0, s)
        saveSessions(c, list)
    }

    fun deleteSession(c: Context, sessionId: String) {
        val list = getSessions(c).filter { it.id != sessionId }
        saveSessions(c, list)
        if (getCurrentSessionId(c) == sessionId) {
            setCurrentSessionId(c, list.firstOrNull()?.id ?: "")
        }
    }

    fun recentContext(c: Context, sessionId: String, limit: Int = 8): String {
        val s = getSessions(c).firstOrNull { it.id == sessionId } ?: return ""
        return s.msgs.takeLast(limit).joinToString("\n") {
            val who = if (it.role == "user") "用户" else "助手"
            "$who: ${it.text.take(260)}"
        }
    }

    const val ONBOARDING_PROMPT = """你现在正在和用户做一次轻松的「偏好建档问答」（共4轮，每次只问1个问题，说人话、简短亲切）。
你要依次了解：
1. 怎么称呼用户、平时主要想让助手帮做什么；
2. 常用哪些 App（如微信/抖音/淘宝/备忘录等）以及聊天风格偏好；
3. 重要文件、笔记、收货地址或常用信息平时习惯放哪里；
4. 控手机时的安全底线（哪些操作必须先确认）。
每当用户回答出值得长期记住的偏好或习惯，在回复末尾用独立标签 [MEM: 简短清晰的记忆内容] 自动记录（可多个）。第4轮问完后简短总结已记住的内容并结束建档。"""
}
// END_STORE
