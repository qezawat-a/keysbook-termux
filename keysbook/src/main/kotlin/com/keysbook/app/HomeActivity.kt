package com.keysbook.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Home screen shown after the vault is unlocked: four tiles for
 * Keys, Agent, Models and Settings.
 */
class HomeActivity : Activity() {

    private lateinit var vault: Vault
    private lateinit var keysSub: TextView
    private lateinit var modelsSub: TextView
    private lateinit var connSub: TextView
    private lateinit var autoSub: TextView
    private lateinit var projSub: TextView
    private lateinit var grid: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vault = AppState.get(this)
        if (!vault.unlocked) {
            startActivity(Intent(this, MainActivity::class.java)); finish(); return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
        }
        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_header)
            setPadding(dp(20), dp(26), dp(20), dp(24))
        }
        header.addView(TextView(this).apply {
            text = "KeysBook"; textSize = 26f; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        header.addView(TextView(this).apply {
            text = "Your keys, models and agent"; textSize = 13f; setTextColor(getColor(R.color.text_muted))
        })
        root.addView(header)

        grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(12))
        }
        keysSub = TextView(this)
        modelsSub = TextView(this)
        connSub = TextView(this)
        autoSub = TextView(this)
        projSub = TextView(this)
        grid.addView(row(
            tile("🔑", "Keys", keysSub) { open(KeysActivity::class.java) },
            tile("👤", "Agent", TextView(this).apply { text = "Chat, tools, MCP, skills" }) {
                open(AgentActivity::class.java)
            }
        ))
        grid.addView(row(
            tile("🧠", "Models", modelsSub) { pickKeyForModels() },
            tile("🔗", "Connectors", connSub) { open(ConnectorsActivity::class.java) }
        ))
        grid.addView(row(
            tile("📁", "Projects", projSub) { open(ProjectsActivity::class.java) },
            tile("⚡", "Automations", autoSub) { open(AutomationsActivity::class.java) }
        ))
        grid.addView(row(
            tile("⚙️", "Settings", TextView(this).apply { text = "Lock, updates, about" }) { showSettings() }
        ))
        root.addView(ScrollView(this).apply { addView(grid) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        header.alpha = 0f
        header.animate().alpha(1f).setDuration(400).start()
        Ui.staggerIn(Ui.children(grid).flatMap { Ui.children(it as ViewGroup) }, startDelay = 120, step = 70)
    }

    private fun open(cls: Class<*>) { startActivity(Intent(this, cls)); Ui.enter(this) }

    override fun onResume() {
        super.onResume()
        if (!vault.unlocked) { startActivity(Intent(this, MainActivity::class.java)); finish(); return }
        val n = vault.entries.size
        keysSub.text = if (n == 1) "1 key saved" else "$n keys saved"
        modelsSub.text = if (n == 0) "Add a key first" else "List and test models"
        val c = try { com.keysbook.app.agent.ConnectorStore(this, vault).all().count { it.token.isNotBlank() } } catch (_: Throwable) { 0 }
        connSub.text = if (c == 0) "GitHub, Telegram, Slack…" else "$c connected"
        val autos = com.keysbook.app.agent.AutomationStore(this).all()
        val on = autos.count { it.enabled }
        autoSub.text = if (autos.isEmpty()) "Webhooks, schedules…" else "$on active of ${autos.size}"
        val np = com.keysbook.app.agent.ProjectStore(this).all().size
        projSub.text = if (np == 0) "Instructions, files, links" else if (np == 1) "1 project" else "$np projects"
    }

    private fun pickKeyForModels() {
        val list = vault.entries
        if (list.isEmpty()) { toast("Add a key first"); startActivity(Intent(this, KeysActivity::class.java)); return }
        val open = { id: String ->
            startActivity(Intent(this, ModelsActivity::class.java).putExtra(ModelsActivity.EXTRA_ID, id))
        }
        if (list.size == 1) { open(list[0].id); return }
        AlertDialog.Builder(this).setTitle("Models for which key?")
            .setItems(list.map { "${it.label.ifBlank { it.provider }} · ${it.provider}" }.toTypedArray()) { _, i ->
                open(list[i].id)
            }.show()
    }

        private fun showSettings() {
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Throwable) { "?" }
        val items = arrayOf(
            "📦  Backup & Restore",
            "🔒  Lock vault",
            "⬇️  Check for updates",
            "ℹ️  About (v$version)"
        )
        AlertDialog.Builder(this).setTitle("Settings").setItems(items) { _, i ->
            when (i) {
                0 -> open(BackupRestoreActivity::class.java)
                1 -> lockVault()
                2 -> startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/qezawat-a/keysbook-termux/releases/latest")))
                3 -> AlertDialog.Builder(this).setTitle("KeysBook v$version")
                    .setMessage("Encrypted API key vault, model tester and AI agent.")
                    .setPositiveButton(R.string.ok, null).show()
            }
        }.show()
    }

    private fun lockVault() {
        vault.lock()
        startActivity(Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        })
        finish()
    }

    private fun row(vararg tiles: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        tiles.forEach { addView(it) }
    }

    private fun tile(icon: String, title: String, sub: TextView, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.bg_card_glow)
        setPadding(dp(12), dp(22), dp(12), dp(22))
        Ui.pressable(this)
        isClickable = true
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(0, dp(150), 1f).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
        addView(TextView(context).apply { text = icon; textSize = 34f; gravity = Gravity.CENTER })
        addView(TextView(context).apply {
            text = title; textSize = 17f; setTextColor(getColor(R.color.text)); gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, dp(6), 0, dp(2))
        })
        sub.textSize = 12f; sub.setTextColor(getColor(R.color.text_muted)); sub.gravity = Gravity.CENTER
        addView(sub)
        setOnClickListener { onClick() }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
