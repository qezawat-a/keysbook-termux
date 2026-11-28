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

class ToolBox(private val store: AgentStore, private val skills: SkillStore) {

    val tools: MutableList<Tool> = mutableListOf(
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
        },
        Tool(
            "create_artifact",
            "Create a document or app the user can open, view and save: a complete HTML page/app (with inline CSS/JS), " +
                "an SVG image, a Markdown document, or a code/text file. Use for reports, pages, games, charts, code deliverables.",
            obj(
                "title" to str("Short title"),
                "type" to JSONObject().put("type", "string")
                    .put("enum", JSONArray(listOf("html", "svg", "markdown", "code", "text")))
                    .put("description", "Kind of artifact"),
                "content" to str("The full content"),
                "filename" to str("Optional file name with extension, e.g. app.html or main.py"),
                required = listOf("title", "type", "content")
            )
        ) { a ->
            val title = a.getString("title").trim()
            val ext = when (a.optString("type")) {
                "html" -> "html"; "svg" -> "svg"; "markdown" -> "md"; "text" -> "txt"; else -> "txt"
            }
            val base = a.optString("filename").trim().ifBlank {
                title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "artifact" } + "." + ext
            }.substringAfterLast('/')
            val f = safe("artifacts/$base")
            f.parentFile?.mkdirs()
            f.writeText(a.getString("content"))
            "artifact:artifacts/$base\ntitle:$title\nCreated artifact “$title” (${f.length()} bytes). The user can open it from the chat."
        },
        Tool(
            "load_skill",
            "Load the full instructions of one of your skills by name.",
            obj("name" to str("Skill name"))
        ) { a ->
            val s = skills.find(a.getString("name"))
            if (s == null) "error: no skill named ${a.getString("name")}. Available: " +
                skills.all().filter { it.enabled }.joinToString { it.name }
            else "# Skill: ${s.name}\n\n${s.content}"
        },
        Tool(
            "save_skill",
            "Create or update a reusable skill (instructions for a recurring kind of task) so you can use it in future chats.",
            obj("name" to str("Short skill name"), "description" to str("When to use it, one line"),
                "content" to str("Full markdown instructions"))
        ) { a ->
            skills.upsert(Skill(a.getString("name").trim(), a.getString("description").trim(), a.getString("content")))
            "skill saved: ${a.getString("name")}"
        }
    )

    /**
     * Connects to each enabled MCP server and adds its tools as
     * mcp_<server>__<tool>. Returns one status line per server.
     */
    fun addMcpServers(servers: List<McpServer>): List<String> {
        val report = mutableListOf<String>()
        for (srv in servers.filter { it.enabled }) {
            try {
                val client = McpClient(srv)
                val list = client.listTools()
                val prefix = "mcp_" + clean(srv.name).take(16) + "__"
                for (t in list) {
                    val fname = (prefix + clean(t.name)).take(64)
                    if (tools.any { it.name == fname }) continue
                    val schema = t.inputSchema
                    if (!schema.has("type")) schema.put("type", "object")
                    if (!schema.has("properties")) schema.put("properties", JSONObject())
                    tools.add(Tool(fname, "[MCP ${srv.name}] " + t.description.take(900), schema) { a ->
                        client.callTool(t.name, a)
                    })
                }
                report.add("${srv.name}: ${list.size} tools")
            } catch (e: Throwable) {
                report.add("${srv.name}: failed (${e.message})")
            }
        }
        return report
    }

    private fun clean(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_")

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
