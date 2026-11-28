package com.keysbook.app.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** A remote MCP server the user added (Streamable HTTP transport). */
data class McpServer(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var url: String,
    var authHeader: String = "",   // e.g. "Bearer xyz" -> Authorization header
    var enabled: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("url", url)
        .put("auth", authHeader).put("enabled", enabled)

    companion object {
        fun fromJson(o: JSONObject) = McpServer(
            o.optString("id"), o.optString("name"), o.optString("url"),
            o.optString("auth"), o.optBoolean("enabled", true)
        )
    }
}

/** Saved MCP servers, in app-private storage. */
class McpStore(context: Context) {
    private val file = File(context.filesDir, "agent/mcp.json")

    fun all(): MutableList<McpServer> = try {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { McpServer.fromJson(arr.getJSONObject(it)) }.toMutableList()
    } catch (t: Throwable) { mutableListOf() }

    fun saveAll(list: List<McpServer>) {
        file.parentFile?.mkdirs()
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        file.writeText(arr.toString())
    }

    fun upsert(s: McpServer) {
        val l = all(); val i = l.indexOfFirst { it.id == s.id }
        if (i >= 0) l[i] = s else l.add(s)
        saveAll(l)
    }

    fun remove(id: String) = saveAll(all().filter { it.id != id })
}

/**
 * Minimal MCP client over Streamable HTTP (JSON-RPC 2.0). Handles plain JSON
 * and SSE responses and the Mcp-Session-Id header.
 */
class McpClient(private val server: McpServer) {

    class McpTool(val name: String, val description: String, val inputSchema: JSONObject)

    private var sessionId: String? = null
    private val ids = AtomicInteger(1)
    private var initialized = false

    fun initialize() {
        if (initialized) return
        rpc("initialize", JSONObject()
            .put("protocolVersion", "2025-03-26")
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "KeysBook Agent").put("version", "1.0")))
        notify("notifications/initialized")
        initialized = true
    }

    fun listTools(): List<McpTool> {
        initialize()
        val out = mutableListOf<McpTool>()
        var cursor: String? = null
        do {
            val params = JSONObject().also { p -> cursor?.let { p.put("cursor", it) } }
            val res = rpc("tools/list", params)
            val arr = res.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                out.add(McpTool(
                    t.optString("name"),
                    t.optString("description"),
                    t.optJSONObject("inputSchema") ?: JSONObject().put("type", "object").put("properties", JSONObject())
                ))
            }
            cursor = res.optString("nextCursor").ifBlank { null }
        } while (cursor != null && out.size < 500)
        return out
    }

    fun callTool(name: String, args: JSONObject): String {
        initialize()
        val res = rpc("tools/call", JSONObject().put("name", name).put("arguments", args))
        val sb = StringBuilder()
        if (res.optBoolean("isError")) sb.append("error: ")
        val content = res.optJSONArray("content") ?: JSONArray()
        for (i in 0 until content.length()) {
            val c = content.getJSONObject(i)
            when (c.optString("type")) {
                "text" -> sb.append(c.optString("text")).append('\n')
                "image" -> sb.append("[image ${c.optString("mimeType")}]\n")
                "resource" -> sb.append(c.optJSONObject("resource")?.optString("text") ?: "[resource]").append('\n')
                else -> sb.append(c.toString()).append('\n')
            }
        }
        res.optJSONObject("structuredContent")?.let { if (sb.isBlank()) sb.append(it.toString()) }
        val s = sb.toString().trim().ifEmpty { "(no output)" }
        return if (s.length > 20000) s.take(20000) + "\n…(truncated)" else s
    }

    private fun notify(method: String) {
        try {
            post(JSONObject().put("jsonrpc", "2.0").put("method", method), expectReply = false)
        } catch (_: Throwable) { /* servers may ignore notifications */ }
    }

    private fun rpc(method: String, params: JSONObject): JSONObject {
        val id = ids.getAndIncrement()
        val msg = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)
        val reply = post(msg, expectReply = true) ?: throw IllegalStateException("$method: empty reply")
        reply.optJSONObject("error")?.let {
            throw IllegalStateException("$method: ${it.optString("message")} (${it.optInt("code")})")
        }
        return reply.optJSONObject("result") ?: JSONObject()
    }

    private fun post(msg: JSONObject, expectReply: Boolean): JSONObject? {
        val c = URL(server.url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 20_000
        c.readTimeout = 120_000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "application/json, text/event-stream")
        sessionId?.let { c.setRequestProperty("Mcp-Session-Id", it) }
        if (server.authHeader.isNotBlank()) {
            val v = server.authHeader.trim()
            c.setRequestProperty("Authorization", if (v.contains(' ')) v else "Bearer $v")
        }
        c.outputStream.use { it.write(msg.toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        c.getHeaderField("Mcp-Session-Id")?.let { sessionId = it }
        if (code !in 200..299) {
            val err = c.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            throw IllegalStateException("HTTP $code ${err.take(200)}")
        }
        if (!expectReply || code == 202) { try { c.inputStream.close() } catch (_: Throwable) {}; return null }
        val type = c.contentType ?: ""
        val wantId = msg.opt("id")
        c.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
            if (!type.contains("event-stream")) {
                val text = r.readText().trim()
                if (text.isEmpty()) return null
                return if (text.startsWith("[")) {
                    val arr = JSONArray(text)
                    (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.opt("id") == wantId }
                } else JSONObject(text)
            }
            // SSE: collect data lines per event until we see our response.
            val data = StringBuilder()
            while (true) {
                val line = r.readLine() ?: break
                when {
                    line.startsWith("data:") -> data.append(line.substring(5).trim())
                    line.isEmpty() && data.isNotEmpty() -> {
                        val o = try { JSONObject(data.toString()) } catch (_: Throwable) { null }
                        data.setLength(0)
                        if (o != null && o.has("id") && o.opt("id").toString() == wantId.toString()) return o
                    }
                }
            }
            if (data.isNotEmpty()) return try { JSONObject(data.toString()) } catch (_: Throwable) { null }
        }
        return null
    }
}
