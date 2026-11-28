package com.keysbook.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.keysbook.app.agent.McpClient
import com.keysbook.app.agent.McpServer
import com.keysbook.app.agent.McpStore
import com.keysbook.app.agent.Skill
import com.keysbook.app.agent.SkillStore

/** Dialog screens for managing MCP servers and skills from the Agent page. */
class AgentManagers(private val act: Activity) {

    private val ui = Handler(Looper.getMainLooper())
    private val mcp = McpStore(act)
    private val skills = SkillStore(act)

    // ---------------- MCP ----------------

    fun showMcp() {
        val list = mcp.all()
        val names = list.map { (if (it.enabled) "● " else "○ ") + it.name + "\n" + it.url.take(60) }.toMutableList()
        names.add("＋ Add MCP server")
        AlertDialog.Builder(act)
            .setTitle("MCP servers")
            .setItems(names.toTypedArray()) { _, i ->
                if (i == list.size) editMcp(null) else mcpActions(list[i])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun mcpActions(s: McpServer) {
        val items = arrayOf("Test & list tools", if (s.enabled) "Disable" else "Enable", "Edit", "Delete")
        AlertDialog.Builder(act).setTitle(s.name).setItems(items) { _, i ->
            when (i) {
                0 -> testMcp(s)
                1 -> { s.enabled = !s.enabled; mcp.upsert(s); showMcp() }
                2 -> editMcp(s)
                3 -> confirm("Delete ${s.name}?") { mcp.remove(s.id); showMcp() }
            }
        }.show()
    }

    private fun editMcp(existing: McpServer?) {
        val box = form()
        val name = field(box, "Name", existing?.name ?: "")
        val url = field(box, "Server URL (…/mcp)", existing?.url ?: "", InputType.TYPE_TEXT_VARIATION_URI)
        val auth = field(box, "Token / Authorization (optional)", existing?.authHeader ?: "",
            InputType.TYPE_TEXT_VARIATION_PASSWORD)
        AlertDialog.Builder(act)
            .setTitle(if (existing == null) "Add MCP server" else "Edit MCP server")
            .setView(scroll(box))
            .setPositiveButton(R.string.save) { _, _ ->
                val n = name.text.toString().trim()
                val u = url.text.toString().trim()
                if (n.isEmpty() || !u.startsWith("http")) { toast("Name and an http(s) URL are needed"); return@setPositiveButton }
                val s = existing?.apply { this.name = n; this.url = u; authHeader = auth.text.toString().trim() }
                    ?: McpServer(name = n, url = u, authHeader = auth.text.toString().trim())
                mcp.upsert(s)
                testMcp(s)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun testMcp(s: McpServer) {
        toast("Connecting to ${s.name}…")
        Thread {
            val msg = try {
                val tools = McpClient(s).listTools()
                "Connected. ${tools.size} tools:\n\n" + tools.joinToString("\n") { "• ${it.name}" }
            } catch (e: Throwable) {
                "Failed: ${e.message ?: e.javaClass.simpleName}"
            }
            ui.post { showText(s.name, msg) }
        }.start()
    }

    // ---------------- Skills ----------------

    fun showSkills() {
        val list = skills.all()
        val names = list.map { (if (it.enabled) "● " else "○ ") + it.name + "\n" + it.description.take(70) }.toMutableList()
        names.add("＋ New skill")
        names.add("⤓ Import from URL (SKILL.md / GitHub)")
        AlertDialog.Builder(act)
            .setTitle("Skills")
            .setItems(names.toTypedArray()) { _, i ->
                when {
                    i < list.size -> skillActions(list[i])
                    i == list.size -> editSkill(null)
                    else -> importSkill()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun skillActions(s: Skill) {
        val items = arrayOf("View", "Edit", if (s.enabled) "Disable" else "Enable", "Delete")
        AlertDialog.Builder(act).setTitle(s.name).setItems(items) { _, i ->
            when (i) {
                0 -> showText(s.name, s.description + "\n\n" + s.content)
                1 -> editSkill(s)
                2 -> { s.enabled = !s.enabled; skills.upsert(s); showSkills() }
                3 -> confirm("Delete ${s.name}?") { skills.remove(s.name); showSkills() }
            }
        }.show()
    }

    private fun editSkill(existing: Skill?) {
        val box = form()
        val name = field(box, "Name", existing?.name ?: "")
        val desc = field(box, "When to use it (one line)", existing?.description ?: "")
        val content = field(box, "Instructions (markdown)", existing?.content ?: "", multiline = true)
        AlertDialog.Builder(act)
            .setTitle(if (existing == null) "New skill" else "Edit skill")
            .setView(scroll(box))
            .setPositiveButton(R.string.save) { _, _ ->
                val n = name.text.toString().trim()
                if (n.isEmpty() || content.text.isBlank()) { toast("Name and instructions are needed"); return@setPositiveButton }
                skills.upsert(Skill(n, desc.text.toString().trim(), content.text.toString(), existing?.enabled ?: true),
                    oldName = existing?.name)
                showSkills()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun importSkill() {
        val box = form()
        val url = field(box, "URL of a SKILL.md or .md file", "", InputType.TYPE_TEXT_VARIATION_URI)
        AlertDialog.Builder(act)
            .setTitle("Import skill")
            .setView(box)
            .setPositiveButton("Import") { _, _ ->
                val u = url.text.toString().trim()
                Thread {
                    val result = try {
                        val s = SkillStore.fetch(u)
                        skills.upsert(s)
                        "Imported “${s.name}”"
                    } catch (e: Throwable) { "Import failed: ${e.message}" }
                    ui.post { toast(result); showSkills() }
                }.start()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------- helpers ----------------

    private fun form() = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val p = (16 * act.resources.displayMetrics.density).toInt()
        setPadding(p, p / 2, p, 0)
    }

    private fun scroll(v: LinearLayout) = ScrollView(act).apply { addView(v) }

    private fun field(box: LinearLayout, label: String, value: String,
                      type: Int = InputType.TYPE_CLASS_TEXT, multiline: Boolean = false): EditText {
        box.addView(TextView(act).apply { text = label; textSize = 12f; setPadding(0, 16, 0, 4) })
        val et = EditText(act).apply {
            setText(value)
            inputType = if (multiline) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else InputType.TYPE_CLASS_TEXT or type
            if (multiline) { minLines = 6; maxLines = 14 } else setSingleLine()
        }
        box.addView(et)
        return et
    }

    private fun confirm(msg: String, yes: () -> Unit) {
        AlertDialog.Builder(act).setMessage(msg)
            .setPositiveButton(R.string.delete) { _, _ -> yes() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun showText(title: String, text: String) {
        val tv = TextView(act).apply { this.text = text; setTextIsSelectable(true); setPadding(40, 24, 40, 24) }
        AlertDialog.Builder(act).setTitle(title).setView(ScrollView(act).apply { addView(tv) })
            .setPositiveButton(R.string.ok, null).show()
    }

    private fun toast(s: String) = Toast.makeText(act, s, Toast.LENGTH_LONG).show()
}
