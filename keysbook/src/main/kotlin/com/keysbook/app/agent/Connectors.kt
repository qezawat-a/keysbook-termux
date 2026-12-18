package com.keysbook.app.agent

import android.content.Context
import com.keysbook.app.Vault
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** One app the agent can talk to through its HTTP API. */
data class ConnectorSpec(
    val id: String,
    val name: String,
    val icon: String,
    val blurb: String,
    val baseUrl: String,            // may contain {token} (Telegram) or {extra}
    val authHeader: String,         // header name, or "" when the token sits in the URL
    val authPrefix: String,         // "Bearer " or ""
    val extraHeaders: Map<String, String> = emptyMap(),
    val tokenHint: String,
    val tokenUrl: String,
    val extraLabel: String = "",    // optional second field (Telegram default chat id, ...)
    val testMethod: String = "GET",
    val testPath: String = "",
    val testBody: String = "",
    val apiHint: String = ""        // told to the model: what the API looks like
)

/** A connected app: its spec id plus the user's secret and settings. */
data class Connector(
    val id: String,                 // spec id, or "custom:<uuid>"
    var name: String,
    var token: String,
    var extra: String = "",
    var baseUrl: String = "",       // custom only
    var header: String = "",        // custom only, e.g. Authorization
    var prefix: String = "",        // custom only, e.g. "Bearer "
    var enabled: Boolean = true
) {
    val isCustom get() = id.startsWith("custom:")

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("token", token)
        .put("extra", extra).put("baseUrl", baseUrl).put("header", header).put("prefix", prefix)
        .put("enabled", enabled)

    companion object {
        fun fromJson(o: JSONObject) = Connector(
            o.optString("id"), o.optString("name"), o.optString("token"), o.optString("extra"),
            o.optString("baseUrl"), o.optString("header"), o.optString("prefix"), o.optBoolean("enabled", true)
        )
    }
}

object ConnectorCatalog {
    val all: List<ConnectorSpec> = listOf(
        ConnectorSpec("github", "GitHub", "🐙", "Repos, issues, PRs, Actions, releases",
            "https://api.github.com", "Authorization", "Bearer ",
            mapOf("Accept" to "application/vnd.github+json", "X-GitHub-Api-Version" to "2022-11-28"),
            "Personal access token (ghp_… or github_pat_…)", "https://github.com/settings/tokens",
            testPath = "/user", apiHint = "GitHub REST v3, e.g. GET /user/repos, GET /repos/{owner}/{repo}/issues"),
        ConnectorSpec("telegram", "Telegram", "✈️", "Send messages and files with your bot",
            "https://api.telegram.org/bot{token}", "", "",
            tokenHint = "Bot token from @BotFather (123456:ABC…)", tokenUrl = "https://t.me/BotFather",
            extraLabel = "Default chat id (optional)", testPath = "/getMe",
            apiHint = "Telegram Bot API, e.g. POST /sendMessage {\"chat_id\":…,\"text\":…}, GET /getUpdates"),
        ConnectorSpec("railway", "Railway", "🚆", "Projects, services, deployments",
            "https://backboard.railway.com/graphql/v2", "Authorization", "Bearer ",
            tokenHint = "Account or team API token", tokenUrl = "https://railway.com/account/tokens",
            testMethod = "POST", testBody = "{\"query\":\"{ me { name email } }\"}",
            apiHint = "Railway GraphQL: POST with path \"\" and body {\"query\":\"…\"}"),
        ConnectorSpec("slack", "Slack", "💬", "Post messages, read channels",
            "https://slack.com/api", "Authorization", "Bearer ",
            tokenHint = "Bot token (xoxb-…) or user token (xoxp-…)", tokenUrl = "https://api.slack.com/apps",
            testMethod = "POST", testPath = "/auth.test",
            apiHint = "Slack Web API, e.g. POST /chat.postMessage {\"channel\":…,\"text\":…}, GET /conversations.list"),
        ConnectorSpec("claude", "Claude API", "✳️", "Anthropic API key: messages, models",
            "https://api.anthropic.com/v1", "x-api-key", "",
            mapOf("anthropic-version" to "2023-06-01"),
            "Anthropic API key (sk-ant-…)", "https://console.anthropic.com/settings/keys",
            testPath = "/models", apiHint = "Anthropic API, e.g. POST /messages {\"model\":…,\"max_tokens\":…,\"messages\":[…]}"),
        ConnectorSpec("linear", "Linear", "📐", "Issues, projects, cycles",
            "https://api.linear.app/graphql", "Authorization", "",
            tokenHint = "Personal API key (lin_api_…)", tokenUrl = "https://linear.app/settings/account/security",
            testMethod = "POST", testBody = "{\"query\":\"{ viewer { name email } }\"}",
            apiHint = "Linear GraphQL: POST with path \"\" and body {\"query\":\"…\"}"),
        ConnectorSpec("notion", "Notion", "📓", "Pages, databases, search",
            "https://api.notion.com/v1", "Authorization", "Bearer ",
            mapOf("Notion-Version" to "2022-06-28"),
            "Internal integration secret (ntn_… or secret_…)", "https://www.notion.so/my-integrations",
            testPath = "/users/me", apiHint = "Notion API, e.g. POST /search {\"query\":…}, GET /pages/{id}"),
        ConnectorSpec("cloudflare", "Cloudflare", "☁️", "Workers, DNS, zones",
            "https://api.cloudflare.com/client/v4", "Authorization", "Bearer ",
            tokenHint = "API token", tokenUrl = "https://dash.cloudflare.com/profile/api-tokens",
            testPath = "/user/tokens/verify", apiHint = "Cloudflare API v4, e.g. GET /zones, GET /accounts"),
        ConnectorSpec("vercel", "Vercel", "▲", "Projects and deployments",
            "https://api.vercel.com", "Authorization", "Bearer ",
            tokenHint = "Access token", tokenUrl = "https://vercel.com/account/tokens",
            testPath = "/v2/user", apiHint = "Vercel REST, e.g. GET /v9/projects, GET /v6/deployments"),
        ConnectorSpec("discord", "Discord", "🎮", "Post to a channel webhook",
            "{token}", "", "",
            tokenHint = "Channel webhook URL (https://discord.com/api/webhooks/…)",
            tokenUrl = "https://support.discord.com/hc/en-us/articles/228383668",
            testPath = "", apiHint = "Discord webhook: POST with path \"\" and body {\"content\":\"…\"}"),
        ConnectorSpec("openrouter", "OpenRouter", "🔀", "Credits, models, keys",
            "https://openrouter.ai/api/v1", "Authorization", "Bearer ",
            tokenHint = "API key (sk-or-…)", tokenUrl = "https://openrouter.ai/settings/keys",
            testPath = "/key", apiHint = "OpenRouter API, e.g. GET /models, GET /credits"),
        ConnectorSpec("huggingface", "Hugging Face", "🤗", "Models, datasets, Spaces",
            "https://huggingface.co/api", "Authorization", "Bearer ",
            tokenHint = "Access token (hf_…)", tokenUrl = "https://huggingface.co/settings/tokens",
            testPath = "/whoami-v2", apiHint = "Hugging Face Hub API, e.g. GET /models?search=…")
    )

    fun spec(id: String) = all.firstOrNull { it.id == id }
}

/** Connected apps, encrypted with the vault password. */
class ConnectorStore(context: Context, private val vault: Vault) {
    private val file = File(context.filesDir, "agent/connectors.enc")

    fun all(): MutableList<Connector> = try {
        val arr = JSONArray(vault.unseal(file.readText()))
        (0 until arr.length()).map { Connector.fromJson(arr.getJSONObject(it)) }.toMutableList()
    } catch (t: Throwable) { mutableListOf() }

    fun saveAll(list: List<Connector>) {
        file.parentFile?.mkdirs()
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        file.writeText(vault.seal(arr.toString()))
    }

    fun upsert(c: Connector) {
        val l = all(); val i = l.indexOfFirst { it.id == c.id }
        if (i >= 0) l[i] = c else l.add(c)
        saveAll(l)
    }

    fun remove(id: String) = saveAll(all().filter { it.id != id })
    fun find(id: String) = all().firstOrNull { it.id == id }
}

/** Makes authenticated calls for a connector; the token never reaches the model. */
object ConnectorHttp {

    class Result(val code: Int, val body: String)

    fun request(c: Connector, method: String, path: String, body: String = "",
                query: JSONObject? = null, headers: JSONObject? = null): Result {
        val spec = ConnectorCatalog.spec(c.id)
        val base = (spec?.baseUrl ?: c.baseUrl).replace("{token}", c.token).replace("{extra}", c.extra).trimEnd('/')
        var url = when {
            path.startsWith("http") -> {
                require(path.startsWith(base)) { "url must start with the connector base url" }; path
            }
            path.isBlank() -> base
            else -> base + "/" + path.trimStart('/')
        }
        if (query != null && query.length() > 0) {
            val q = query.keys().asSequence().joinToString("&") { k ->
                URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(query.optString(k), "UTF-8")
            }
            url += (if (url.contains('?')) "&" else "?") + q
        }
        val m = method.uppercase().ifBlank { "GET" }
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = if (m == "PATCH") "POST" else m
        if (m == "PATCH") conn.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        conn.connectTimeout = 20_000; conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", "KeysBook-Agent/1.0")
        spec?.extraHeaders?.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        val hName = spec?.authHeader ?: c.header
        val hPrefix = spec?.authPrefix ?: c.prefix
        if (hName.isNotBlank() && c.token.isNotBlank()) conn.setRequestProperty(hName, hPrefix + c.token)
        headers?.keys()?.forEach { k ->
            if (!k.equals(hName, true)) conn.setRequestProperty(k, headers.optString(k))
        }
        if (body.isNotEmpty() && m != "GET") {
            conn.doOutput = true
            if (conn.getRequestProperty("Content-Type") == null) conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        } else if (m == "POST") {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write("{}".toByteArray()) }
        }
        val code = conn.responseCode
        val resp = (if (code in 200..399) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        // Never echo a secret back.
        val clean = if (c.token.length >= 6) resp.replace(c.token, "••••") else resp
        return Result(code, clean)
    }

    /** Runs the connector's test call; returns a short human line. */
    fun test(c: Connector): String {
        val spec = ConnectorCatalog.spec(c.id)
        if (spec?.id == "discord") return "Saved (webhooks have no test call)"
        val r = request(c, spec?.testMethod ?: "GET", spec?.testPath ?: "", spec?.testBody ?: "")
        val ok = r.code in 200..299 && !r.body.contains("\"ok\":false") && !r.body.contains("\"errors\"")
        return (if (ok) "✅ Connected (HTTP ${r.code})" else "❌ HTTP ${r.code}") + "\n" + r.body.take(300)
    }
}

/** Adds the connector_request tool and returns prompt lines describing connected apps. */
fun ToolBox.addConnectors(list: List<Connector>): String {
    val on = list.filter { it.enabled && it.token.isNotBlank() }
    if (on.isEmpty()) return ""
    val ids = JSONArray(on.map { it.id })
    tools.add(Tool(
        "connector_request",
        "Call the API of one of the user's connected apps. Authentication is added for you; never ask for tokens.",
        JSONObject().put("type", "object").put("properties", JSONObject()
            .put("connector", JSONObject().put("type", "string").put("enum", ids).put("description", "Connector id"))
            .put("method", ToolBox.str("GET, POST, PUT, PATCH or DELETE"))
            .put("path", ToolBox.str("Path after the base URL, e.g. /user/repos. Empty for GraphQL/webhooks."))
            .put("query", JSONObject().put("type", "object").put("description", "Query string parameters"))
            .put("body", ToolBox.str("JSON request body as text"))
        ).put("required", JSONArray(listOf("connector", "method")))
    ) { a ->
        val c = on.firstOrNull { it.id == a.getString("connector") } ?: return@Tool "error: not connected"
        val r = ConnectorHttp.request(c, a.optString("method", "GET"), a.optString("path"),
            a.optString("body"), a.optJSONObject("query"))
        "HTTP ${r.code}\n" + if (r.body.length > 12000) r.body.take(12000) + "\n…(truncated)" else r.body
    })
    val lines = on.joinToString("\n") { c ->
        val spec = ConnectorCatalog.spec(c.id)
        val extra = if (c.extra.isNotBlank() && spec?.extraLabel?.isNotBlank() == true) " (${spec.extraLabel}: ${c.extra})" else ""
        "- ${c.id} = ${c.name}$extra: ${spec?.apiHint ?: "custom API at ${c.baseUrl}"}"
    }
    return "\n\n## Connected apps\nUse the connector_request tool to act in these apps:\n$lines"
}

/** File-level GitHub tools (read, list, write+commit) on top of the GitHub connector. */
fun ToolBox.addGitHub(list: List<Connector>): String {
    val gh = list.firstOrNull { it.id == "github" && it.enabled && it.token.isNotBlank() } ?: return ""
    fun enc(p: String) = p.trim('/').split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    fun q(ref: String) = if (ref.isBlank()) null else JSONObject().put("ref", ref)
    val repoArg = "repo" to ToolBox.str("owner/name, e.g. qezawat-a/Toobit.Agent")
    tools.add(Tool("github_list", "List files and folders at a path in a GitHub repo.",
        ToolBox.obj(repoArg, "path" to ToolBox.str("Folder path, empty for root"), "ref" to ToolBox.str("Branch, empty for default")))
    { a ->
        val r = ConnectorHttp.request(gh, "GET", "/repos/${a.optString("repo")}/contents/${enc(a.optString("path"))}", "", q(a.optString("ref")))
        if (r.code != 200) "HTTP ${r.code}: ${r.body.take(500)}" else try {
            val arr = JSONArray(r.body)
            (0 until arr.length()).joinToString("\n") { val o = arr.getJSONObject(it); "${o.optString("type")}  ${o.optString("path")}  ${o.optLong("size")}" }
        } catch (_: Throwable) { r.body.take(2000) }
    })
    tools.add(Tool("github_read_file", "Read a text file from a GitHub repo.",
        ToolBox.obj(repoArg, "path" to ToolBox.str("File path"), "ref" to ToolBox.str("Branch, empty for default")))
    { a ->
        val r = ConnectorHttp.request(gh, "GET", "/repos/${a.optString("repo")}/contents/${enc(a.optString("path"))}", "", q(a.optString("ref")))
        if (r.code != 200) "HTTP ${r.code}: ${r.body.take(500)}" else try {
            val b64 = JSONObject(r.body).optString("content").replace("\n", "")
            val t = String(java.util.Base64.getDecoder().decode(b64), Charsets.UTF_8)
            if (t.length > 60000) t.take(60000) + "\n…(truncated)" else t
        } catch (e: Throwable) { "error: ${e.message}" }
    })
    tools.add(Tool("github_write_file",
        "Create or replace a whole file in a GitHub repo and commit it (push). Give the FULL new file content.",
        ToolBox.obj(repoArg, "path" to ToolBox.str("File path"), "content" to ToolBox.str("Full new file content"),
            "message" to ToolBox.str("Commit message"), "branch" to ToolBox.str("Branch, empty for default")))
    { a ->
        val path = "/repos/${a.optString("repo")}/contents/${enc(a.optString("path"))}"
        val branch = a.optString("branch")
        val cur = ConnectorHttp.request(gh, "GET", path, "", q(branch))
        val sha = if (cur.code == 200) try { JSONObject(cur.body).optString("sha") } catch (_: Throwable) { "" } else ""
        val body = JSONObject().put("message", a.optString("message").ifBlank { "Update ${a.optString("path")}" })
            .put("content", java.util.Base64.getEncoder().encodeToString(a.optString("content").toByteArray(Charsets.UTF_8)))
        if (sha.isNotBlank()) body.put("sha", sha)
        if (branch.isNotBlank()) body.put("branch", branch)
        val r = ConnectorHttp.request(gh, "PUT", path, body.toString())
        if (r.code in 200..201) try {
            "committed: " + JSONObject(r.body).getJSONObject("commit").optString("html_url")
        } catch (_: Throwable) { "committed (HTTP ${r.code})" } else "HTTP ${r.code}: ${r.body.take(600)}"
    })
    return "\n\nGitHub: use github_list / github_read_file / github_write_file to read and change repos " +
        "(each write is a commit pushed to the branch). For several files, write them one by one. Use connector_request for PRs, issues, Actions."
}
