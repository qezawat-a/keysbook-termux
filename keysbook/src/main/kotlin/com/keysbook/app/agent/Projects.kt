package com.keysbook.app.agent

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ProjectLink(var title: String, var url: String) {
    fun toJson(): JSONObject = JSONObject().put("title", title).put("url", url)
}

/** A project: its own instructions, files and reference links, usable by the agent. */
data class Project(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var icon: String = "📁",
    var description: String = "",
    var instructions: String = "",
    val links: MutableList<ProjectLink> = mutableListOf(),
    var created: Long = System.currentTimeMillis(),
    var updated: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("icon", icon)
        .put("description", description).put("instructions", instructions)
        .put("links", JSONArray().also { a -> links.forEach { a.put(it.toJson()) } })
        .put("created", created).put("updated", updated)

    companion object {
        fun fromJson(o: JSONObject): Project {
            val arr = o.optJSONArray("links") ?: JSONArray()
            val links = (0 until arr.length()).map { arr.getJSONObject(it) }
                .map { ProjectLink(it.optString("title"), it.optString("url")) }.toMutableList()
            return Project(o.optString("id"), o.optString("name"), o.optString("icon", "📁"), o.optString("description"),
                o.optString("instructions"), links, o.optLong("created"), o.optLong("updated"))
        }
    }
}

class ProjectStore(private val context: Context) {
    private val root = File(context.filesDir, "agent/projects").apply { mkdirs() }
    private val index = File(root, "projects.json")

    @Synchronized fun all(): MutableList<Project> = try {
        val arr = JSONArray(index.readText())
        (0 until arr.length()).map { Project.fromJson(arr.getJSONObject(it)) }.sortedByDescending { it.updated }.toMutableList()
    } catch (_: Throwable) { mutableListOf() }

    @Synchronized fun upsert(p: Project) {
        p.updated = System.currentTimeMillis()
        val l = all(); val i = l.indexOfFirst { it.id == p.id }
        if (i >= 0) l[i] = p else l.add(p)
        val arr = JSONArray(); l.forEach { arr.put(it.toJson()) }
        index.writeText(arr.toString())
    }

    @Synchronized fun remove(id: String) {
        val arr = JSONArray(); all().filter { it.id != id }.forEach { arr.put(it.toJson()) }
        index.writeText(arr.toString())
        dir(id).deleteRecursively()
    }

    fun find(id: String) = all().firstOrNull { it.id == id }

    fun dir(id: String) = File(root, "$id/files").apply { mkdirs() }

    fun files(id: String): List<File> =
        dir(id).listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun file(id: String, name: String): File {
        val d = dir(id).canonicalFile
        val f = File(d, name.substringAfterLast('/')).canonicalFile
        require(f.path.startsWith(d.path)) { "bad file name" }
        return f
    }

    companion object {
        val TEXT_EXT = setOf("md", "txt", "json", "csv", "html", "htm", "xml", "yml", "yaml", "py", "kt", "java", "js",
            "ts", "css", "sh", "toml", "ini", "log", "sql", "svg", "env", "gradle", "properties", "go", "rs", "c", "cpp", "h")

        fun isText(f: File) = f.extension.lowercase() in TEXT_EXT

        fun iconFor(f: File): String = when (f.extension.lowercase()) {
            "md" -> "📝"; "pdf" -> "📕"; "zip", "rar", "7z", "tar", "gz" -> "🗜️"
            "mp3", "wav", "m4a", "ogg", "flac", "aac" -> "🎵"
            "mp4", "mkv", "mov", "webm", "avi", "mva", "3gp" -> "🎬"
            "png", "jpg", "jpeg", "gif", "webp", "heic", "bmp" -> "🖼️"
            "html", "htm" -> "🌐"; "json", "yml", "yaml", "xml", "toml" -> "🧾"
            "apk" -> "🤖"; "csv", "xlsx", "xls" -> "📊"; "doc", "docx" -> "📄"
            else -> if (isText(f)) "📄" else "📦"
        }

        fun size(n: Long): String = when {
            n >= 1L shl 30 -> "%.1f GB".format(n / (1L shl 30).toDouble())
            n >= 1L shl 20 -> "%.1f MB".format(n / (1L shl 20).toDouble())
            n >= 1024 -> "%.0f KB".format(n / 1024.0)
            else -> "$n B"
        }

        fun mime(f: File): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
    }
}

/** Adds project tools and returns the project section for the system prompt. */
fun ToolBox.addProject(store: ProjectStore, p: Project): String {
    tools.add(Tool("project_list_files", "List the files of the current project with sizes.", ToolBox.obj()) { _ ->
        store.files(p.id).joinToString("\n") { "${it.name}  (${ProjectStore.size(it.length())})" }.ifEmpty { "(no files)" }
    })
    tools.add(Tool("project_read_file", "Read a text file of the current project.",
        ToolBox.obj("name" to ToolBox.str("File name"))) { a ->
        val f = store.file(p.id, a.getString("name"))
        when {
            !f.exists() -> "error: no such file"
            !ProjectStore.isText(f) -> "error: binary file (${ProjectStore.mime(f)}, ${ProjectStore.size(f.length())})"
            else -> f.readText().let { if (it.length > 30000) it.take(30000) + "\n…(truncated)" else it }
        }
    })
    tools.add(Tool("project_write_file", "Create or overwrite a text file in the current project.",
        ToolBox.obj("name" to ToolBox.str("File name with extension"), "content" to ToolBox.str("Full text"))) { a ->
        val f = store.file(p.id, a.getString("name"))
        f.writeText(a.getString("content")); store.upsert(p)
        "saved ${f.name} (${f.length()} bytes)"
    })
    val files = store.files(p.id).joinToString(", ") { it.name }.ifEmpty { "none" }
    val links = p.links.joinToString("\n") { "- ${it.title}: ${it.url}" }.ifEmpty { "none" }
    return "\n\n## Project: ${p.icon} ${p.name}\n${p.description}\n\n### Project instructions (follow these)\n" +
        p.instructions.ifBlank { "(none)" } + "\n\n### Reference links (use fetch_url when relevant)\n$links" +
        "\n\n### Project files\n$files\nUse project_read_file / project_write_file for them."
}

/**
 * Serves project files to other apps (players, PDF viewers) by content URI:
 * content://com.keysbook.app.projectfiles/<projectId>/<fileName>
 */
class ProjectFileProvider : ContentProvider() {
    override fun onCreate() = true

    private fun fileOf(uri: Uri): File {
        val seg = uri.pathSegments
        require(seg.size == 2) { "bad uri" }
        return ProjectStore(context!!).file(seg[0], seg[1])
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(fileOf(uri), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun getType(uri: Uri): String = ProjectStore.mime(fileOf(uri))

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val f = fileOf(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map { if (it == OpenableColumns.SIZE) f.length() else if (it == OpenableColumns.DISPLAY_NAME) f.name else null })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "com.keysbook.app.projectfiles"
        fun uri(projectId: String, name: String): Uri =
            Uri.parse("content://$AUTHORITY/${Uri.encode(projectId)}/${Uri.encode(name)}")
    }
}
