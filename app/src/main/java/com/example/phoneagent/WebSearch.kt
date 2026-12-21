package com.example.phoneagent

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object WebSearch {
    data class Result(
        val ok: Boolean,
        val context: String,
        val sources: String,
        val error: String = ""
    )

    fun search(apiKey: String, baseUrl: String, query: String, count: Int = 5): Result {
        val q = query.trim()
        if (q.isEmpty()) return Result(false, "", "", "搜索词为空")
        val endpoint = if (baseUrl.contains("/chat/completions")) {
            baseUrl.substringBefore("/chat/completions") + "/tools/search"
        } else {
            "https://api.deepseek.com/v1/tools/search"
        }
        return try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Content-Type", "application/json")
            }
            val body = JSONObject()
                .put("query", q)
                .put("count", count)
                .put("need_content", false)
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) return Result(false, "", "", "HTTP $code: ${raw.take(120)}")
            val arr = JSONObject(raw).optJSONArray("results") ?: return Result(true, "未搜到相关结果", "")
            if (arr.length() == 0) return Result(true, "未搜到相关结果", "")
            val ctx = StringBuilder()
            val src = StringBuilder()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val title = o.optString("title", "无标题")
                val site = o.optString("site_name", "")
                val date = o.optString("date", "").take(10)
                val summary = o.optString("summary", "").ifBlank { o.optString("snippet", "") }
                val link = o.optString("url", "")
                ctx.append("[${i + 1}] $title")
                if (site.isNotBlank() || date.isNotBlank()) ctx.append(" ($site $date)")
                ctx.append("\n$summary\n链接: $link\n\n")
                src.append("• $title")
                if (site.isNotBlank()) src.append("（$site）")
                src.append("\n")
            }
            Result(true, ctx.toString().trim(), src.toString().trim())
        } catch (e: Exception) {
            Result(false, "", "", e.message ?: "网络异常")
        }
    }
}
// END_SEARCH
