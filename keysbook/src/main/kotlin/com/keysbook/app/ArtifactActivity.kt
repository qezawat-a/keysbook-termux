package com.keysbook.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.keysbook.app.agent.AgentStore
import java.io.File

/**
 * Shows an artifact the agent made (HTML app, SVG, Markdown, code, text)
 * and lets the user export or share it.
 */
class ArtifactActivity : Activity() {

    private lateinit var file: File
    private lateinit var web: WebView
    private var showingSource = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = AgentStore(this)
        val rel = intent.getStringExtra(EXTRA_PATH).orEmpty()
        file = File(store.workspace, rel).canonicalFile
        if (!file.path.startsWith(store.workspace.canonicalPath) || !file.isFile) {
            toast("Artifact not found"); finish(); return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.primary))
            setPadding(dp(14), dp(10), dp(8), dp(10))
        }
        bar.addView(TextView(this).apply {
            text = intent.getStringExtra(EXTRA_TITLE) ?: file.name
            textSize = 17f
            setTextColor(Color.WHITE)
            maxLines = 1
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(barButton("Source") { toggleSource() })
        bar.addView(barButton("Share") { share() })
        bar.addView(barButton("Save") { export() })
        root.addView(bar)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            webViewClient = WebViewClient()
            setBackgroundColor(Color.WHITE)
        }
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        render()
    }

    private fun render() {
        val text = file.readText()
        val ext = file.extension.lowercase()
        val html = when {
            showingSource -> page("<pre>${esc(text)}</pre>")
            ext == "html" || ext == "htm" -> text
            ext == "svg" -> page("<div style='text-align:center'>$text</div>")
            ext == "md" || ext == "markdown" -> page(markdown(text))
            else -> page("<pre>${esc(text)}</pre>")
        }
        web.loadDataWithBaseURL("https://artifact.local/", html, "text/html", "utf-8", null)
    }

    private fun toggleSource() { showingSource = !showingSource; render() }

    private fun share() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            putExtra(Intent.EXTRA_TEXT, file.readText())
        }
        startActivity(Intent.createChooser(send, "Share ${file.name}"))
    }

    private fun export() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_TITLE, file.name)
        }
        startActivityForResult(intent, REQ_EXPORT)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_EXPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(file.readBytes()) }
            toast("Saved ${file.name}")
        } catch (t: Throwable) { toast("Save failed: ${t.message}") }
    }

    private fun barButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 12f
        minWidth = 0
        minimumWidth = 0
        setTextColor(getColor(R.color.accent))
        setBackgroundResource(R.drawable.bg_button_outline)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) }
        setOnClickListener { onClick() }
    }

    private fun page(body: String) = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>body{font-family:sans-serif;padding:14px;line-height:1.5;color:#1b1b1b}
pre{white-space:pre-wrap;word-break:break-word;background:#f4f4f4;padding:10px;border-radius:6px;font-size:13px}
code{background:#f0f0f0;padding:1px 4px;border-radius:4px}table{border-collapse:collapse}td,th{border:1px solid #ccc;padding:4px 8px}
img,svg{max-width:100%}</style></head><body>$body</body></html>"""

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_TITLE = "title"
        private const val REQ_EXPORT = 51

        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        /** Small Markdown renderer: headings, lists, code blocks, bold, italic, inline code, links. */
        fun markdown(md: String): String {
            val out = StringBuilder()
            var inCode = false
            var inList = false
            for (raw in md.lines()) {
                val line = raw.trimEnd()
                if (line.trimStart().startsWith("```")) {
                    if (inList) { out.append("</ul>"); inList = false }
                    out.append(if (inCode) "</pre>" else "<pre>"); inCode = !inCode; continue
                }
                if (inCode) { out.append(esc(raw)).append('\n'); continue }
                val t = line.trimStart()
                val isItem = t.startsWith("- ") || t.startsWith("* ") || Regex("^\\d+\\. ").containsMatchIn(t)
                if (isItem && !inList) { out.append("<ul>"); inList = true }
                if (!isItem && inList) { out.append("</ul>"); inList = false }
                when {
                    t.isEmpty() -> out.append("<br>")
                    t.startsWith("### ") -> out.append("<h3>${inline(t.drop(4))}</h3>")
                    t.startsWith("## ") -> out.append("<h2>${inline(t.drop(3))}</h2>")
                    t.startsWith("# ") -> out.append("<h1>${inline(t.drop(2))}</h1>")
                    isItem -> out.append("<li>${inline(t.replaceFirst(Regex("^([-*]|\\d+\\.) "), ""))}</li>")
                    t.startsWith("> ") -> out.append("<blockquote>${inline(t.drop(2))}</blockquote>")
                    else -> out.append("<p>${inline(t)}</p>")
                }
            }
            if (inCode) out.append("</pre>")
            if (inList) out.append("</ul>")
            return out.toString()
        }

        private fun inline(s: String): String = esc(s)
            .replace(Regex("`([^`]+)`"), "<code>$1</code>")
            .replace(Regex("\\*\\*([^*]+)\\*\\*"), "<b>$1</b>")
            .replace(Regex("\\*([^*]+)\\*"), "<i>$1</i>")
            .replace(Regex("\\[([^\\]]+)]\\((https?://[^)]+)\\)"), "<a href=\"$2\">$1</a>")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
