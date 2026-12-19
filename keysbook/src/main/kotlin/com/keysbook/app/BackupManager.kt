package com.keysbook.app

import android.content.Context
import android.util.Base64
import com.keysbook.app.agent.AgentStore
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
 * Backup / restore / import / export of everything KeysBook stores.
 *
 * Keys and connectors are sealed with the vault password (the same OpenSSL
 * AES-256-CBC + PBKDF2 scheme as vault.json and connectors.enc), so a backup
 * file never contains readable secrets. Project files are embedded as base64 up
 * to 1 MB each; anything larger is listed in "skipped_files" instead. Chats keep
 * only their metadata because full histories are large.
 *
 * Format version 1:
 * {
 *   "version": 1, "app_version": "1.0", "exported_at": "<ISO-8601 UTC>",
 *   "keys_enc": "<sealed {version,keys[]}>",
 *   "connectors_enc": "<sealed {connectors[]}>",
 *   "skills": [ {name,description,content,enabled} ],
 *   "projects": [ {..Project..} ],
 *   "project_files": [ {id,name,b64} ],
 *   "mcp": [ {..McpServer..} ],
 *   "automations": [ {..Automation..} ],
 *   "memory": "<agent memory markdown>",
 *   "chats_meta": [ {id,title,updated} ],
 *   "skipped_files": [ "name", .. ]
 * }
 */
class BackupManager(private val context: Context, private val vault: Vault) {

    data class Preview(
        val keys: Int,
        val connectors: Int,
        val skills: Int,
        val projects: Int,
        val mcp: Int,
        val automations: Int,
        val memory: Boolean
    )

    // -- Export ---------------------------------------------------------------

    /** Builds the complete backup document. */
    fun export(): JSONObject {
        val agents = AgentStore(context)

        val keysArr = JSONArray()
        for (e in vault.entries) {
            keysArr.put(JSONObject().apply {
                put("id", e.id)
                put("provider", e.provider)
                put("label", e.label)
                put("base_url", e.baseUrl)
                put("api_key", e.apiKey)
                put("api_keys", JSONArray(e.apiKeys))
                put("notes", e.notes)
            })
        }
        val keysSealed = vault.seal(
            JSONObject().put("version", 1).put("keys", keysArr).toString()
        )

        val connArr = JSONArray()
        for (c in ConnectorStore(context, vault).all()) connArr.put(c.toJson())
        val connSealed = vault.seal(JSONObject().put("connectors", connArr).toString())

        val skillsArr = JSONArray()
        for (s in SkillStore(context).all()) {
            skillsArr.put(JSONObject()
                .put("name", s.name)
                .put("description", s.description)
                .put("content", s.content)
                .put("enabled", s.enabled))
        }

        val projects = ProjectStore(context)
        val projArr = JSONArray()
        val projFiles = JSONArray()
        val skipped = JSONArray()
        for (p in projects.all()) {
            projArr.put(p.toJson())
            for (f in projects.files(p.id)) {
                if (f.length() <= MAX_EMBED) {
                    projFiles.put(JSONObject()
                        .put("id", p.id)
                        .put("name", f.name)
                        .put("b64", encode(f.readBytes())))
                } else {
                    skipped.put(f.name)
                }
            }
        }

        val mcpArr = JSONArray()
        for (s in McpStore(context).all()) mcpArr.put(s.toJson())

        val autoArr = JSONArray()
        for (a in AutomationStore(context).all()) autoArr.put(a.toJson())

        val memory = agents.memoryFile.takeIf { it.exists() }?.readText().orEmpty()

        val chatMeta = JSONArray()
        for (c in agents.list()) {
            chatMeta.put(JSONObject().put("id", c.id).put("title", c.title).put("updated", c.updated))
        }

        return JSONObject().apply {
            put("version", FORMAT_VERSION)
            put("app_version", appVersion())
            put("exported_at", utcNow())
            put("keys_enc", keysSealed)
            put("connectors_enc", connSealed)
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

    /** Counts what a backup holds, without applying any of it. */
    fun preview(json: JSONObject): Preview {
        require(json.optInt("version", -1) >= 1) { "not a KeysBook backup" }

        var keys = 0
        try {
            val raw = vault.unseal(json.optString("keys_enc"))
            keys = JSONObject(raw).optJSONArray("keys")?.length() ?: 0
        } catch (_: Throwable) {
        }

        var connectors = 0
        try {
            val raw = vault.unseal(json.optString("connectors_enc"))
            connectors = JSONObject(raw).optJSONArray("connectors")?.length() ?: 0
        } catch (_: Throwable) {
        }

        return Preview(
            keys = keys,
            connectors = connectors,
            skills = size(json.optJSONArray("skills")),
            projects = size(json.optJSONArray("projects")),
            mcp = size(json.optJSONArray("mcp")),
            automations = size(json.optJSONArray("automations")),
            memory = json.optString("memory").isNotBlank()
        )
    }

    // -- Restore --------------------------------------------------------------

    /**
     * Applies a backup. [merge] keeps existing keys and adds only new ones;
     * otherwise the vault is replaced. A snapshot of the current state is always
     * written first so a wrong choice can be undone.
     */
    fun restore(json: JSONObject, merge: Boolean): String {
        require(json.optInt("version", -1) >= 1) { "not a KeysBook backup" }

        val report = StringBuilder()
        snapshot()

        try {
            val raw = vault.unseal(json.optString("keys_enc"))
            val arr = JSONObject(raw).optJSONArray("keys") ?: JSONArray()
            val incoming = ArrayList<Vault.Entry>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val keyList = if (o.has("api_keys")) {
                    (0 until o.getJSONArray("api_keys").length())
                        .map { o.getJSONArray("api_keys").optString(it) }
                        .filter { it.isNotBlank() }
                } else {
                    listOf(o.optString("api_key")).filter { it.isNotBlank() }
                }
                incoming.add(
                    Vault.Entry(
                        id = o.optString("id").ifBlank { Vault.newId() },
                        provider = o.optString("provider"),
                        label = o.optString("label"),
                        baseUrl = o.optString("base_url"),
                        apiKeys = keyList,
                        notes = o.optString("notes")
                    )
                )
            }
            if (merge) {
                var added = 0
                for (e in incoming) {
                    val duplicate = vault.entries.any {
                        it.provider == e.provider && it.baseUrl == e.baseUrl && it.apiKey == e.apiKey
                    }
                    if (!duplicate) {
                        vault.add(e)
                        added++
                    }
                }
                report.append("Keys: ").append(added).append(" added")
                report.append(", ").append(vault.entries.size).append(" total\n")
            } else {
                for (old in vault.entries.toList()) vault.remove(old.id)
                for (e in incoming) vault.add(e)
                report.append("Keys: ").append(vault.entries.size).append(" restored\n")
            }
        } catch (t: Throwable) {
            report.append("Keys: failed (").append(t.message).append(")\n")
        }

        try {
            val raw = vault.unseal(json.optString("connectors_enc"))
            val arr = JSONObject(raw).optJSONArray("connectors") ?: JSONArray()
            val list = (0 until arr.length()).map { Connector.fromJson(arr.getJSONObject(it)) }
            ConnectorStore(context, vault).saveAll(list)
            report.append("Connectors: ").append(list.size).append(" restored\n")
        } catch (t: Throwable) {
            report.append("Connectors: failed (").append(t.message).append(")\n")
        }

        try {
            val arr = json.optJSONArray("skills") ?: JSONArray()
            val list = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Skill(
                    name = o.optString("name"),
                    description = o.optString("description"),
                    content = o.optString("content"),
                    enabled = o.optBoolean("enabled", true)
                )
            }
            SkillStore(context).saveAll(list)
            report.append("Skills: ").append(list.size).append(" restored\n")
        } catch (t: Throwable) {
            report.append("Skills: failed (").append(t.message).append(")\n")
        }

        try {
            val arr = json.optJSONArray("projects") ?: JSONArray()
            val files = json.optJSONArray("project_files") ?: JSONArray()
            val blobs = HashMap<String, String>()
            for (i in 0 until files.length()) {
                val o = files.getJSONObject(i)
                blobs[o.optString("id") + "/" + o.optString("name")] = o.optString("b64")
            }
            val store = ProjectStore(context)
            var count = 0
            for (i in 0 until arr.length()) {
                val p = Project.fromJson(arr.getJSONObject(i))
                store.upsert(p)
                val dir = store.dir(p.id)
                dir.mkdirs()
                val prefix = p.id + "/"
                for ((key, b64) in blobs) {
                    if (!key.startsWith(prefix)) continue
                    try {
                        File(dir, key.removePrefix(prefix)).writeBytes(decode(b64))
                    } catch (_: Throwable) {
                    }
                }
                count++
            }
            report.append("Projects: ").append(count).append(" restored\n")
        } catch (t: Throwable) {
            report.append("Projects: failed (").append(t.message).append(")\n")
        }

        try {
            val arr = json.optJSONArray("mcp") ?: JSONArray()
            val list = (0 until arr.length()).map { McpServer.fromJson(arr.getJSONObject(it)) }
            McpStore(context).saveAll(list)
            report.append("MCP servers: ").append(list.size).append(" restored\n")
        } catch (t: Throwable) {
            report.append("MCP: failed (").append(t.message).append(")\n")
        }

        try {
            val arr = json.optJSONArray("automations") ?: JSONArray()
            val list = (0 until arr.length()).map { Automation.fromJson(arr.getJSONObject(it)) }
            AutomationStore(context).saveAll(list)
            report.append("Automations: ").append(list.size).append(" restored\n")
        } catch (t: Throwable) {
            report.append("Automations: failed (").append(t.message).append(")\n")
        }

        try {
            val text = json.optString("memory")
            val file = AgentStore(context).memoryFile
            file.parentFile?.mkdirs()
            file.writeText(text)
            report.append("Memory: ").append(if (text.isNotBlank()) "restored" else "empty").append("\n")
        } catch (t: Throwable) {
            report.append("Memory: failed (").append(t.message).append(")\n")
        }

        val skipped = json.optJSONArray("skipped_files")
        if (skipped != null && skipped.length() > 0) {
            report.append("\n").append(skipped.length())
                .append(" file(s) over 1 MB were not included:\n")
            for (i in 0 until skipped.length()) {
                report.append("  - ").append(skipped.optString(i)).append("\n")
            }
        }

        report.append("\nRestore complete.")
        return report.toString()
    }

    // -- Clear ----------------------------------------------------------------

    /** Removes all stored data but keeps the vault entry itself. */
    fun clearAll() {
        snapshot()
        for (entry in vault.entries.toList()) vault.remove(entry.id)

        val agentDir = File(context.filesDir, "agent")
        agentDir.deleteRecursively()
        agentDir.mkdirs()
        File(agentDir, "chats").mkdirs()
        File(agentDir, "projects").mkdirs()
        File(agentDir, "workspace").mkdirs()
    }

    /** Files written by [snapshot], newest last. */
    fun snapshots(): List<File> =
        (File(context.filesDir, "backups").listFiles() ?: emptyArray())
            .filter { it.isFile }
            .sortedBy { it.lastModified() }

    // -- Internals ------------------------------------------------------------

    private fun snapshot() {
        try {
            val dir = File(context.filesDir, "backups")
            dir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            File(dir, "snapshot_$stamp.json").writeText(export().toString(2))
            val all = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }
            if (all != null && all.size > MAX_SNAPSHOTS) {
                all.take(all.size - MAX_SNAPSHOTS).forEach { it.delete() }
            }
        } catch (_: Throwable) {
        }
    }

    private fun appVersion(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    } catch (_: Throwable) {
        "?"
    }

    private fun utcNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date())

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(text: String): ByteArray = Base64.decode(text, Base64.DEFAULT)

    private fun size(arr: JSONArray?): Int = arr?.length() ?: 0

    companion object {
        const val FORMAT_VERSION = 1
        private const val MAX_EMBED = 1_000_000L
        private const val MAX_SNAPSHOTS = 10
    }
}
