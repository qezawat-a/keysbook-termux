package com.keysbook.app.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Built-in agent tools. Each tool has an OpenAI function schema and a runner
 * that returns plain text for the model. MCP and skill tools plug in later
 * through the same [Tool] shape.
 */
class Tool(
    val name: String,
    val description: String,
    val parameters: JSONObject,
    val run: (JSONObject) -> String
) {
    fun schema(): JSONObject = JSONObject()
        .put("type", "function")
        .put("function", JSONObject()
            .put("name", name)
            .put("description", description)
            .put("parameters", parameters))
}

class ToolBox(private val store: AgentStore) {

    val tools: List<Tool> = listOf(
        Tool(
            "current_time",
            "Get the current date, time and timezone of the device.",
            obj()
        ) { _ ->
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss zzzz (EEEE)", Locale.US).format(Date())
        },
        Tool(
            "fetch_url",
            "Fetch a web page or text/JSON URL and return its readable text (HTML is stripped). Use for research and reading docs.",
            obj("url" to str("The http(s) URL to fetch"))
        ) { a -> fetchUrl(a.getString("url")) },
        Tool(
            "http_request",
            "Make an HTTP request to any API. Returns status code and response body.",
            obj(
                "method" to str("GET, POST, PUT, PATCH or DELETE"),
                "url" to str("Full URL"),
                "headers" to JSONObject().put("type", "object").put("description", "Request headers as key/value"),
                "body" to str("Request body (usually JSON text)"),
                required = listOf("method", "url")
            )
        ) { a -> httpRequest(a) },
        Tool(
            "memory_read",
            "Read the agent's long-term memory notes about the user and past work.",
            obj()
        ) { _ -> if (store.memoryFile.exists()) store.memoryFile.readText().ifBlank { "(empty)" } else "(empty)" },
        Tool(
            "memory_write",
            "Append a durable note to long-term memory (preferences, facts, decisions).",
            obj("note" to str("The note to remember"))
        ) { a ->
            store.memoryFile.parentFile?.mkdirs()
            store.memoryFile.appendText("- " + a.getString("note").trim() + "\n")
            "saved"
        },
        Tool(
            "list_files",
            "List files in the agent workspace folder (or a subfolder).",
            obj("path" to str("Subfolder, empty for root"), required = emptyList())
        ) { a ->
            val d = safe(a.optString("path"))
            val items = d.listFiles()?.sortedBy { it.name } ?: emptyList()
            if (items.isEmpty()) "(empty)" else items.joinToString("\n") {
                if (it.isDirectory) "[dir] ${it.name}" else "${it.name} (${it.length()} bytes)"
            }
        },
        Tool(
            "read_file",
            "Read a text file from the agent workspace.",
            obj("path" to str("File path inside the workspace"))
        ) { a ->
            val f = safe(a.getString("path"))
            if (!f.isFile) "error: no such file" else f.readText().let { if (it.length > 20000) it.take(20000) + "\n…(truncated)" else it }
        },
        Tool(
            "write_file",
            "Create or overwrite a text file in the agent workspace (artifacts, notes, code).",
            obj("path" to str("File path inside the workspace"), "content" to str("Full file content"))
        ) { a ->
            val f = safe(a.getString("path"))
            f.parentFile?.mkdirs()
            f.writeText(a.getString("content"))
            "wrote ${f.length()} bytes to ${a.getString("path")}"
        }
    )

    fun schemas(): JSONArray = JSONArray().also { arr -> tools.forEach { arr.put(it.schema()) } }

    fun run(name: String, argsJson: String): String {
        val tool = tools.firstOrNull { it.name == name } ?: return "error: unknown tool $name"
        return try {
            val args = if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
            tool.run(args)
        } catch (t: Throwable) {
            "error: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun safe(path: String): File {
        val root = store.workspace.canonicalFile
        val f = File(root, path.trimStart('/')).canonicalFile
        require(f.path.startsWith(root.path)) { "path outside workspace" }
        return f
    }

    private fun fetchUrl(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) KeysBookAgent/1.0")
        val code = c.responseCode
        val body = (if (code in 200..399) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        val type = c.contentType ?: ""
        val text = if (type.contains("html") || body.trimStart().startsWith("<")) htmlToText(body) else body
        return "HTTP $code\n" + if (text.length > 12000) text.take(12000) + "\n…(truncated)" else text
    }

    private fun httpRequest(a: JSONObject): String {
        val c = URL(a.getString("url")).openConnection() as HttpURLConnection
        val method = a.optString("method", "GET").uppercase()
        c.requestMethod = if (method == "PATCH") "POST" else method
        if (method == "PATCH") c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        c.connectTimeout = 20_000; c.readTimeout = 60_000
        a.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> c.setRequestProperty(k, h.optString(k)) } }
        val body = a.optString("body")
        if (body.isNotEmpty() && method != "GET") {
            c.doOutput = true
            if (c.getRequestProperty("Content-Type") == null) c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val resp = (if (code in 200..399) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        return "HTTP $code\n" + if (resp.length > 12000) resp.take(12000) + "\n…(truncated)" else resp
    }

    private fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>|</h[1-6]>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n\n")
        .trim()

    companion object {
        fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)

        fun obj(vararg props: Pair<String, JSONObject>, required: List<String>? = null): JSONObject {
            val p = JSONObject()
            props.forEach { (k, v) -> p.put(k, v) }
            return JSONObject()
                .put("type", "object")
                .put("properties", p)
                .put("required", JSONArray(required ?: props.map { it.first }))
        }
    }
}
