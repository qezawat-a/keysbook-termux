package com.keysbook.app

import android.content.Context
import android.util.Base64
import com.keysbook.app.agent.Automation
import com.keysbook.app.agent.AutomationStore
import com.keysbook.app.agent.Connector
import com.keysbook.app.agent.ConnectorStore
import com.keysbook.app.agent.McpServer
import com.keysbook.app.agent.McpStore
import com.keysbook.app.agent.Project
import com.keysbook.app.agent.ProjectStore
import com.keysbook.app.agent.Skill
import com.keysbook.app.agent.SkillStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Backup / restore / import / export of all KeysBook data.
 *
 * Keys and connectors are sealed with the vault password (same OpenSSL
 * AES-256-CBC + PBKDF2 scheme as vault.json and connectors.enc), so a backup
 * file never contains readable secrets. Chats keep only metadata because full
 * histories are large; project files are embedded as base64 up to 1 MB each.
 */
class BackupManager(private val context: Context, private val vault: Vault) {

    data class Preview(
        val keys: Int, val connectors: Int, val skills: Int, val projects: Int,
        val mcp: Int, val automations: Int, val memory: Boolean
    )

    // ── Export ────────────────────────────────────────────────────────────────

    fun export(): JSONObject {
        val agentStore = AgentStore(context)

        val keysRaw = JSONArray()
        for (e in vault.entries) {
            keysRaw.put(JSONObject().apply {
                put("id", e.id)
                put("provider", e.provider)
                put("label", e.label)
                put("base_url", e.baseUrl)
                put("api_key", e.apiKey)
                put("api_keys", JSONArray(e.apiKeys))
                put("notes", e.notes)
            })
        }
        val keysEnc = vault.seal(JSONObject().put("version", 1).put("keys", keysRaw).toString())

        val connArr = JSONArray()
        for (c in ConnectorStore(context, vault).all()) connArr.put(c.toJson())
        val connEnc = vault.seal(JSONObject().put("connectors", connArr).toString())

        val skillsArr = JSONArray()
        for (s in SkillStore(context).all()) skillsArr.put(JSONObject()
            .put("name", s.name).put("description", s.description)
            .put("content", s.content).put("enabled", s.enabled))

        val projects = ProjectStore(context)
        val projArr = JSONArray()
        val projFiles = JSONArray()
        val skipped = JSONArray()
        for (p in projects.all()) {
            projArr.put(p.toJson())
            for (f in projects.files(p.id)) {
                if (f.length() <= MAX_EMBED) {
                    projFiles.put(JSONObject().put("id", p.id).put("name", f.name)
                        .put("b64", b64encode(f.readBytes())))
                } else {
                    skipped.put(f.name)
                }
            }
        }

        val mcpArr = JSONArray()
        for (s in McpStore(context).all()) mcpArr.put(s.toJson())

        val autoArr = JSONArray()
        for (a in AutomationStore(context).all()) autoArr.put(a.toJson())

        val memory = agentStore.memoryFile.takeIf { it.exists() }?.readText() ?: ""

        val chatMeta = JSONArray()
        for (c in agentStore.list()) chatMeta.put(JSONObject()
            .put("id", c.id).put("title", c.title).put("updated", c.updated))

        return JSONObject().apply {
            put("version", 1)
            put("app_version", appVersion())
            put("exported_at", utcNow())
            put("keys_enc", keysEnc)
            put("connectors_enc", connEnc)
            put("skills", skillsArr)
            put("projects", projArr)
            put("project_files", projFiles)
            put("mcp", mcpArr)
            put("automations", autoArr)
            put("memory", memory)
            put("chats_meta", chatMeta)
            put("skipped_files", skipped)
        }
    }

    fun preview(json: JSONObject): Preview {
        val ver = json.optInt("version", -1)
        if (ver < 1) throw IllegalArgumentException("Unknown backup version: $ver")

        var keys = 0
        try {
            val raw = vault.unseal(json.optString("keys_enc"))
            keys = JSONObject(raw).optJSONArray("keys")?.length() ?: 0
        } catch (_: Throwable) { }

        var conns = 0
        try {
            val raw = vault.unseal(json.optString("connectors_enc"))
            conns = JSONObject(raw).optJSONArray("connectors")?.length() ?: 0
        } catch (_: Throwable) { }

        return Preview(
            keys = keys,
            connectors = conns,
            skills = count(json.optJSONArray("skills")),
            projects = count(json.optJSONArray("projects")),
            mcp = count(json.optJSONArray("mcp")),
            automations = count(json.optJSONArray("automations")),
            memory = json.optString("memory").isNotBlank()
        )
    }

    // ── Restore ───────────────────────────────────────────────────────────────

    fun restore(json: JSONObject, merge: Boolean, ctx: Context): String {
        val ver = json.optInt("version", -1)
        if (ver < 1) throw IllegalArgumentException("Unknown backup version: $ver")

        val sb = StringBuilder()
        snapshotCurrent()

        try {
            val raw = vault.unseal(json.optString("keys_enc"))
            val arr = JSONObject(raw).optJSONArray("keys") ?: JSONArray()
            val loaded = mutableListOf<Vault.Entry>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val apiKeys = if (o.has("api_keys")) {
                    (0 until o.getJSONArray("api_keys").length())
                        .map { o.getJSONArray("api_keys").optString(it) }
                        .filter { it.isNotBlank() }
                } else listOf(o.optString("api_key")).filter { it.isNotBlank() }
                loaded.add(Vault.Entry(
                    o.optString("id", Vault.newId()),
                    o.optString("provider"),
                    o.optString("label"),
                    o.optString("base_url"),
                    apiKeys,
                    o.optString("notes")
                ))
            }
            if (merge) {
                for (e in loaded) {
                    val dup = vault.entries.any {
                        it.provider == e.provider && it.baseUrl == e.baseUrl && it.apiKey == e.apiKey
                    }
                    if (!dup) vault.entries.add(e)
                }
            } else {
                vault.entries.clear()
                vault.entries.addAll(loaded)
            }
            vault.persist()
            sb.append("Keys: ${vault.entries.size} saved\n")
        } catch (e: Exception) {
            sb.append("Keys: failed (${e.message})\n")
        }

        try {
            val raw = vault.unseal(json.optString("connectors_enc"))
            val arr = JSONObject(raw).optJSONArray("connectors") ?: JSONArray()
            val list = (0 until arr.length()).map { Connector.fromJson(arr.getJSONObject(it)) }.toMutableList()
            ConnectorStore(context, vault).saveAll(list)
            sb.append("Connectors: ${list.size} restored\n")
        } catch (e: Exception) {
            sb.append("Connectors: failed (${e.message})\n")
        }

        try {
            val arr = json.optJSONArray("skills") ?: JSONArray()
            val list = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Skill(o.optString("name"), o.optString("description"),
                    o.optString("content"), o.optBoolean("enabled", true))
            }
            SkillStore(context).saveAll(list)
            sb.append("Skills: ${list.size} restored\n")
        } catch (e: Exception) {
            sb.append("Skills: failed (${e.message})\n")
        }

        try {
            val arr = json.optJSONArray("projects") ?: JSONArray()
            val pFiles = json.optJSONArray("project_files") ?: JSONArray()
            val map = HashMap<String, String>()
            for (i in 0 until pFiles.length()) {
                val o = pFiles.getJSONObject(i)
                map[o.getString("id") + "/" + o.getString("name")] = o.getString("b64")
            }
            val store = ProjectStore(context)
            var n = 0
            for (i in 0 until arr.length()) {
                val p = Project.fromJson(arr.getJSONObject(i))
                store.upsert(p)
                val dir = store.dir(p.id)
                dir.mkdirs()
                for (f in store.files(p.id)) { }
                val prefix = p.id + "/"
                for ((k, b64) in map) {
                    if (!k.startsWith(prefix)) continue
                    try {
                        File(dir, k.removePrefix(prefix)).writeBytes(b64decode(b64))
                    } catch (_: Throwable) { }
                }
                n++
            }
            sb.append("Projects: $n restored\n")
        } catch (e: Exception) {
            sb.append("Projects: failed (${e.message})\n")
        }

        try {
            val arr = json.optJSONArray("mcp") ?: JSONArray()
            val list = (0 until arr.length()).map { McpServer.fromJson(arr.getJSONObject(it)) }.toMutableList()
            McpStore(context).saveAll(list)
            sb.append("MCP servers: ${list.size} restored\n")
        } catch (e: Exception) {
            sb.append("MCP: failed (${e.message})\n")
        }

        try {
            val arr = json.optJSONArray("automations") ?: JSONArray()
            val list = (0 until arr.length()).map { Automation.fromJson(arr.getJSONObject(it)) }.toMutableList()
            AutomationStore(context).saveAll(list)
            sb.append("Automations: ${list.size} restored\n")
        } catch (e: Exception) {
            sb.append("Automations: failed (${e.message})\n")
        }

        try {
            val text = json.optString("memory")
            val memFile = AgentStore(context).memoryFile
            memFile.parentFile?.mkdirs()
            memFile.writeText(text)
            sb.append("Memory: ${if (text.isNotBlank()) "restored" else "empty"}\n")
        } catch (e: Exception) {
            sb.append("Memory: failed (${e.message})\n")
        }

        val skipped = json.optJSONArray("skipped_files")
        if (skipped != null && skipped.length() > 0) {
            sb.append("\n${skipped.length()} file(s) over 1 MB were skipped:\n")
            for (i in 0 until skipped.length()) sb.append("  - ${skipped.getString(i)}\n")
        }

        sb.append("\nRestore complete.")
        return sb.toString()
    }

    // ── Clear ─────────────────────────────────────────────────────────────────

    fun clearAll(ctx: Context) {
        snapshotCurrent()
        vault.entries.clear()
        vault.persist()
        val agentDir = File(context.filesDir, "agent")
        agentDir.deleteRecursively()
        agentDir.mkdirs()
        File(agentDir, "chats").mkdirs()
        File(agentDir, "projects").mkdirs()
        File(agentDir, "workspace").mkdirs()
    }

    private fun snapshotCurrent() {
        try {
            val dir = File(context.filesDir, "backups")
            dir.mkdirs()
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            File(dir, "snapshot_$ts.json").writeText(export().toString(2))
        } catch (_: Throwable) { }
    }

    private fun appVersion(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    } catch (_: Throwable) { "?" }

    private fun utcNow(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date())

    private fun b64encode(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun b64decode(s: String): ByteArray = Base64.decode(s, Base64.DEFAULT)

    private fun count(a: JSONArray?): Int = a?.length() ?: 0

    companion object {
        private const val MAX_EMBED = 1_000_000L
    }
}
