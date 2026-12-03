package com.keysbook.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.keysbook.app.agent.Project
import com.keysbook.app.agent.ProjectFileProvider
import com.keysbook.app.agent.ProjectLink
import com.keysbook.app.agent.ProjectStore
import java.io.File

/** One project: Instructions, Files and Links tabs, plus a Chat button that opens the agent with this project. */
class ProjectActivity : Activity() {

    private lateinit var store: ProjectStore
    private lateinit var project: Project
    private lateinit var body: FrameLayout
    private lateinit var indicator: View
    private val tabs = mutableListOf<TextView>()
    private var tab = 0
    private var instructions: EditText? = null
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!AppState.get(this).unlocked) { startActivity(Intent(this, MainActivity::class.java)); finish(); return }
        store = ProjectStore(this)
        project = store.find(intent.getStringExtra(EXTRA_ID) ?: "") ?: run { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.bg)) }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_header)
            setPadding(dp(20), dp(20), dp(20), 0)
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply {
            text = "←  ${project.icon}  ${project.name}"; textSize = 20f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD); maxLines = 1
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(this).apply {
            text = "💬 Chat"; textSize = 14f; setTextColor(getColor(R.color.bg)); setTypeface(typeface, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_button); setPadding(dp(14), dp(8), dp(14), dp(8))
            Ui.pressable(this)
            setOnClickListener { saveInstructions(); startActivity(Intent(this@ProjectActivity, AgentActivity::class.java)
                .putExtra(AgentActivity.EXTRA_PROJECT, project.id)); Ui.enter(this@ProjectActivity) }
        })
        header.addView(top)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(16), 0, 0) }
        listOf("Instructions", "Files", "Links").forEachIndexed { i, t ->
            val tv = TextView(this).apply {
                text = t; textSize = 14f; gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(10))
                setOnClickListener { select(i) }
            }
            tabs.add(tv); bar.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        header.addView(bar)
        indicator = View(this).apply { setBackgroundColor(getColor(R.color.accent)) }
        header.addView(indicator, LinearLayout.LayoutParams((resources.displayMetrics.widthPixels - dp(40)) / 3 - dp(14), dp(3)))
        root.addView(header)
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        select(0, animate = false)
    }

    override fun onPause() { super.onPause(); saveInstructions() }
    override fun finish() { super.finish(); Ui.exit(this) }

    private fun saveInstructions() {
        val et = instructions ?: return
        if (et.text.toString() != project.instructions) { project.instructions = et.text.toString(); store.upsert(project) }
    }

    private fun select(i: Int, animate: Boolean = true) {
        saveInstructions()
        val dir = if (i >= tab) 1 else -1
        tab = i
        tabs.forEachIndexed { n, t ->
            t.setTextColor(if (n == i) Color.WHITE else getColor(R.color.text_muted))
            t.setTypeface(null, if (n == i) Typeface.BOLD else Typeface.NORMAL)
        }
        val w = resources.displayMetrics.widthPixels - dp(40)
        indicator.animate().translationX((w / 3f) * i + dp(7)).setDuration(if (animate) 260 else 0)
            .setInterpolator(DecelerateInterpolator()).start()
        val v = when (i) { 0 -> instructionsView(); 1 -> filesView(); else -> linksView() }
        body.removeAllViews(); body.addView(v)
        if (animate) {
            v.alpha = 0f; v.translationX = dir * dp(40).toFloat()
            v.animate().alpha(1f).translationX(0f).setDuration(280).setInterpolator(DecelerateInterpolator()).start()
        }
    }

    // ---------- Instructions ----------

    private fun instructionsView(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(14)) }
        col.addView(TextView(this).apply {
            text = "How the agent should work in this project. Saved automatically."
            textSize = 12f; setTextColor(getColor(R.color.text_muted)); setPadding(dp(4), 0, 0, dp(8))
        })
        val et = EditText(this).apply {
            setText(project.instructions); hint = "e.g. You are my trading-bot assistant. Always answer in Persian. Use the files for context…"
            gravity = Gravity.TOP; textSize = 15f; setBackgroundResource(R.drawable.bg_input); setPadding(dp(14), dp(14), dp(14), dp(14))
            setTextColor(getColor(R.color.text)); setHintTextColor(getColor(R.color.text_muted))
        }
        instructions = et
        col.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return col
    }

    // ---------- Files ----------

    private fun filesView(): View {
        instructions = null
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(pill("⬆  Upload") { upload() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        actions.addView(pill("✚  Create") { createFile() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) })
        col.addView(actions)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(40)) }
        val files = store.files(project.id)
        if (files.isEmpty()) list.addView(TextView(this).apply {
            text = "No files yet.\nUpload anything: .md .zip .pdf .mp3 .mp4 .mva images, code…"
            gravity = Gravity.CENTER; setTextColor(getColor(R.color.text_muted)); setPadding(dp(8), dp(60), dp(8), dp(8))
        })
        files.forEach { f -> list.addView(fileRow(f)) }
        col.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        Ui.staggerIn(Ui.children(list), startDelay = 80, step = 30)
        return col
    }

    private fun fileRow(f: File) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.bg_card_glow); setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        addView(TextView(context).apply { text = ProjectStore.iconFor(f); textSize = 24f; setPadding(0, 0, dp(12), 0) })
        val c = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        c.addView(TextView(context).apply { text = f.name; textSize = 14.5f; setTextColor(getColor(R.color.text)); maxLines = 1 })
        c.addView(TextView(context).apply {
            text = "${f.extension.uppercase().ifBlank { "FILE" }} · ${ProjectStore.size(f.length())}"; textSize = 11.5f
            setTextColor(getColor(R.color.text_muted))
        })
        addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        isClickable = true; Ui.pressable(this)
        setOnClickListener { openFile(f) }
        setOnLongClickListener { fileActions(f); true }
    }

    private fun openFile(f: File) {
        if (ProjectStore.isText(f) && f.length() < 2_000_000) { editText(f.name, f.readText()); return }
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(ProjectFileProvider.uri(project.id, f.name), ProjectStore.mime(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(Intent.createChooser(i, "Open ${f.name}")) } catch (_: Throwable) { toast("No app can open this file") }
    }

    private fun fileActions(f: File) {
        AlertDialog.Builder(this).setTitle(f.name)
            .setItems(arrayOf("↗  Open", "✎  Rename", "⤴  Share", "💾  Save to phone", "🗑  Delete")) { _, i ->
                when (i) {
                    0 -> openFile(f)
                    1 -> prompt("Rename", f.name) { n ->
                        val t = store.file(project.id, n)
                        if (t.exists()) toast("Name taken") else { f.renameTo(t); store.upsert(project); select(1, false) }
                    }
                    2 -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = ProjectStore.mime(f); putExtra(Intent.EXTRA_STREAM, ProjectFileProvider.uri(project.id, f.name))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, "Share"))
                    3 -> { pendingExport = f; startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = ProjectStore.mime(f); putExtra(Intent.EXTRA_TITLE, f.name)
                    }, REQ_EXPORT) }
                    4 -> AlertDialog.Builder(this).setTitle("Delete ${f.name}?")
                        .setPositiveButton("Delete") { _, _ -> f.delete(); store.upsert(project); select(1, false) }
                        .setNegativeButton(R.string.cancel, null).show()
                }
            }.show()
    }

    private var pendingExport: File? = null

    private fun upload() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }, REQ_UPLOAD)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_EXPORT) {
            val f = pendingExport ?: return; val uri = data.data ?: return
            Thread {
                val ok = try { contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }; true } catch (_: Throwable) { false }
                ui.post { toast(if (ok) "Saved" else "Save failed") }
            }.start()
            return
        }
        if (requestCode != REQ_UPLOAD) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { c -> for (i in 0 until c.itemCount) uris.add(c.getItemAt(i).uri) } ?: data.data?.let { uris.add(it) }
        toast("Uploading ${uris.size} file(s)…")
        Thread {
            var n = 0
            uris.forEach { u ->
                try {
                    val name = displayName(u)
                    var target = store.file(project.id, name)
                    var k = 1
                    while (target.exists()) { target = store.file(project.id, "${name.substringBeforeLast('.')}-${k++}" +
                        (if (name.contains('.')) "." + name.substringAfterLast('.') else "")) }
                    contentResolver.openInputStream(u)?.use { i -> target.outputStream().use { i.copyTo(it) } }
                    n++
                } catch (_: Throwable) {}
            }
            store.upsert(project)
            ui.post { toast("Added $n file(s)"); if (tab == 1) select(1, false) }
        }.start()
    }

    private fun displayName(u: Uri): String {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it.replace('/', '_') }
        }
        return u.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    private fun createFile() {
        prompt("New file name", "notes.md") { n -> editText(n, "") }
    }

    private fun editText(name: String, text: String) {
        val et = EditText(this).apply {
            setText(text); gravity = Gravity.TOP; minLines = 10; textSize = 14f; typeface = Typeface.MONOSPACE
            setBackgroundResource(R.drawable.bg_input); setPadding(dp(12), dp(12), dp(12), dp(12)); setTextColor(getColor(R.color.text))
        }
        val wrap = FrameLayout(this).apply { setPadding(dp(16), dp(8), dp(16), 0); addView(et) }
        AlertDialog.Builder(this).setTitle(name).setView(ScrollView(this).apply { addView(wrap) })
            .setPositiveButton(R.string.save) { _, _ ->
                store.file(project.id, name).writeText(et.text.toString()); store.upsert(project); toast("Saved $name")
                if (tab == 1) select(1, false)
            }.setNegativeButton(R.string.cancel, null).show()
    }

    // ---------- Links ----------

    private fun linksView(): View {
        instructions = null
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        col.addView(pill("✚  Add documentation / reference link") { editLink(null) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(40)) }
        if (project.links.isEmpty()) list.addView(TextView(this).apply {
            text = "No links yet.\nAdd docs, API references or HTML pages the agent should read."
            gravity = Gravity.CENTER; setTextColor(getColor(R.color.text_muted)); setPadding(dp(8), dp(60), dp(8), dp(8))
        })
        project.links.forEach { l ->
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_card_glow); setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                addView(TextView(context).apply { text = "🔗  " + l.title.ifBlank { l.url }; textSize = 14.5f; setTextColor(getColor(R.color.text)) })
                addView(TextView(context).apply { text = l.url; textSize = 11.5f; setTextColor(getColor(R.color.accent)); maxLines = 1 })
                isClickable = true; Ui.pressable(this)
                setOnClickListener { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(l.url))) } catch (_: Throwable) { toast("Bad link") } }
                setOnLongClickListener {
                    AlertDialog.Builder(this@ProjectActivity).setItems(arrayOf("✎  Edit", "🗑  Delete")) { _, i ->
                        if (i == 0) editLink(l) else { project.links.remove(l); store.upsert(project); select(2, false) }
                    }.show(); true
                }
            })
        }
        col.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        Ui.staggerIn(Ui.children(list), startDelay = 80, step = 30)
        return col
    }

    private fun editLink(l: ProjectLink?) {
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        val title = EditText(this).apply { hint = "Title (e.g. Bitunix API docs)"; setText(l?.title.orEmpty()); f.addView(this) }
        val url = EditText(this).apply { hint = "https://…"; setText(l?.url.orEmpty()); f.addView(this) }
        val d = AlertDialog.Builder(this).setTitle(if (l == null) "Add link" else "Edit link").setView(f)
            .setPositiveButton(R.string.save, null).setNegativeButton(R.string.cancel, null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val u = url.text.toString().trim()
            if (!u.startsWith("http")) { url.error = "http(s) URL"; return@setOnClickListener }
            if (l == null) project.links.add(ProjectLink(title.text.toString().trim(), u))
            else { l.title = title.text.toString().trim(); l.url = u }
            store.upsert(project); d.dismiss(); select(2, false)
        }
    }

    // ---------- helpers ----------

    private fun pill(t: String, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = 14f; gravity = Gravity.CENTER; setTextColor(getColor(R.color.accent)); setTypeface(typeface, Typeface.BOLD)
        setBackgroundResource(R.drawable.bg_button_outline); setPadding(dp(12), dp(12), dp(12), dp(12))
        Ui.pressable(this); setOnClickListener { onClick() }
    }

    private fun prompt(title: String, value: String, done: (String) -> Unit) {
        val et = EditText(this).apply { setText(value); setSingleLine(true) }
        val wrap = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et) }
        AlertDialog.Builder(this).setTitle(title).setView(wrap)
            .setPositiveButton(R.string.ok) { _, _ -> et.text.toString().trim().replace('/', '_').takeIf { it.isNotBlank() }?.let(done) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_ID = "project_id"
        private const val REQ_UPLOAD = 41
        private const val REQ_EXPORT = 42
    }
}
