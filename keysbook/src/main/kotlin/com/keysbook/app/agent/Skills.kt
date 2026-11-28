package com.keysbook.app.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** A skill: named instructions the agent loads when a task matches it. */
data class Skill(
    var name: String,
    var description: String,
    var content: String,
    var enabled: Boolean = true
)

class SkillStore(context: Context) {
    private val file = File(context.filesDir, "agent/skills.json")

    fun all(): MutableList<Skill> = try {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Skill(o.optString("name"), o.optString("description"), o.optString("content"), o.optBoolean("enabled", true))
        }.toMutableList()
    } catch (t: Throwable) { mutableListOf() }

    fun saveAll(list: List<Skill>) {
        file.parentFile?.mkdirs()
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("name", it.name).put("description", it.description)
                .put("content", it.content).put("enabled", it.enabled))
        }
        file.writeText(arr.toString())
    }

    /** Insert or replace by name (case-insensitive). */
    fun upsert(s: Skill, oldName: String? = null) {
        val l = all()
        val key = (oldName ?: s.name).lowercase()
        val i = l.indexOfFirst { it.name.lowercase() == key }
        if (i >= 0) l[i] = s else l.add(s)
        saveAll(l)
    }

    fun remove(name: String) = saveAll(all().filter { it.name != name })

    fun find(name: String): Skill? = all().firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /** The block appended to the system prompt: only names and descriptions. */
    fun promptIndex(): String {
        val on = all().filter { it.enabled }
        if (on.isEmpty()) return ""
        return "\n\nSkills you have (call load_skill with the name before doing a matching task, then follow it):\n" +
            on.joinToString("\n") { "- ${it.name}: ${it.description}" }
    }

    companion object {
        /**
         * Parses a SKILL.md style file: optional front matter with name/description,
         * the rest is the content.
         */
        fun parse(text: String, fallbackName: String): Skill {
            var name = fallbackName
            var desc = ""
            var body = text
            val t = text.trimStart()
            if (t.startsWith("---")) {
                val end = t.indexOf("\n---", 3)
                if (end > 0) {
                    val fm = t.substring(3, end)
                    body = t.substring(end + 4).trimStart('-', '\n', '\r')
                    fm.lines().forEach { line ->
                        val k = line.substringBefore(':').trim().lowercase()
                        val v = line.substringAfter(':', "").trim().trim('"', '\'')
                        if (k == "name" && v.isNotBlank()) name = v
                        if (k == "description" && v.isNotBlank()) desc = v
                    }
                }
            }
            if (desc.isBlank()) {
                desc = body.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }?.take(160) ?: ""
            }
            return Skill(name, desc, body.trim())
        }

        /** Download a skill from a URL; GitHub blob links are turned into raw links. */
        fun fetch(url: String): Skill {
            var u = url.trim()
            if (u.contains("github.com/") && u.contains("/blob/")) {
                u = u.replace("github.com/", "raw.githubusercontent.com/").replace("/blob/", "/")
            }
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 20_000; c.readTimeout = 30_000
            val code = c.responseCode
            require(code in 200..299) { "HTTP $code" }
            val text = c.inputStream.bufferedReader().use { it.readText() }
            val fallback = u.trimEnd('/').substringAfterLast('/').substringBeforeLast('.')
                .let { if (it.equals("SKILL", true)) u.trimEnd('/').split('/').dropLast(1).last() else it }
            return parse(text, fallback)
        }
    }
}
