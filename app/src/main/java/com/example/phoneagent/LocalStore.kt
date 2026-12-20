package com.example.phoneagent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ChatMsg(val role: String, val text: String, val think: String = "")
data class ChatSession(val id: String, var title: String, val msgs: MutableList<ChatMsg>)

class LocalStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("agent_store", Context.MODE_PRIVATE)

    fun loadSessions(): MutableList<ChatSession> {
        val list = mutableListOf<ChatSession>()
        runCatching {
            val arr = JSONArray(sp.getString("sessions", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val msgs = mutableListOf<ChatMsg>()
                val ma = o.getJSONArray("msgs")
                for (j in 0 until ma.length()) {
                    val m = ma.getJSONObject(j)
                    msgs.add(ChatMsg(m.getString("r"), m.getString("t"), m.optString("th", "")))
                }
                list.add(ChatSession(o.getString("id"), o.getString("title"), msgs))
            }
        }
        return list
    }

    fun saveSessions(list: List<ChatSession>) {
        val arr = JSONArray()
        list.take(30).forEach { s ->
            val ma = JSONArray()
            s.msgs.takeLast(60).forEach { m ->
                ma.put(JSONObject().put("r", m.role).put("t", m.text).put("th", m.think))
            }
            arr.put(JSONObject().put("id", s.id).put("title", s.title).put("msgs", ma))
        }
        sp.edit().putString("sessions", arr.toString()).apply()
    }

    fun loadMemories(): MutableList<String> {
        val list = mutableListOf<String>()
        runCatching {
            val arr = JSONArray(sp.getString("memories", "[]"))
            for (i in 0 until arr.length()) list.add(arr.getString(i))
        }
        return list
    }

    fun saveMemories(list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        sp.edit().putString("memories", arr.toString()).apply()
    }

    fun addMemory(fact: String): Boolean {
        val clean = fact.trim()
        if (clean.length < 2) return false
        val list = loadMemories()
        if (list.any { it.equals(clean, true) }) return false
        list.add(0, clean)
        saveMemories(list.take(50))
        return true
    }

    fun extractMemories(raw: String): Pair<String, List<String>> {
        val regex = Regex("\\[MEM:\\s*(.+?)\\]")
        val added = mutableListOf<String>()
        regex.findAll(raw).forEach { m ->
            val fact = m.groupValues[1].trim()
            if (addMemory(fact)) added.add(fact)
        }
        val clean = raw.replace(regex, "").trim()
        return Pair(clean, added)
    }

    fun memoryBlock(): String {
        val mems = loadMemories()
        return if (mems.isEmpty()) "（暂无记忆）" else mems.joinToString("\n") { "- $it" }
    }
}
// END_STORE
