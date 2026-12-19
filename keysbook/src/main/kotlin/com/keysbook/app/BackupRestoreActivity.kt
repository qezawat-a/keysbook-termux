package com.keysbook.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject

/** Backup / restore / import / export screen. */
class BackupRestoreActivity : Activity() {

    private lateinit var vault: Vault
    private lateinit var manager: BackupManager
    private lateinit var log: TextView
    private var pendingImportUri: Uri? = null

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) exportTo(uri) else toast("Export cancelled") }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) { pendingImportUri = uri; showImportPreview(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vault = AppState.get(this)
        if (!vault.unlocked) { startActivity(Intent(this, MainActivity::class.java)); finish(); return }
        manager = BackupManager(this, vault)
        setContentView(R.layout.activity_backup_restore)
        findViewById<Button>(R.id.back).setOnClickListener { Ui.exit(this); finish() }
        findViewById<View>(R.id.export_btn).setOnClickListener { onExport() }
        findViewById<View>(R.id.import_btn).setOnClickListener { onImport() }
        findViewById<View>(R.id.restore_btn).setOnClickListener { onRestore() }
        findViewById<View>(R.id.clear_btn).setOnClickListener { onClear() }
        log = findViewById(R.id.log)
        refreshLog()
    }

    private fun onExport() {
        val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        exportLauncher.launch("keysbook_backup_$ts.json")
    }

    private fun onImport() {
        importLauncher.launch(arrayOf("application/json", "*/*"))
    }

    private fun onRestore() {
        if (pendingImportUri == null) { toast("Import a backup first"); onImport(); return }
        AlertDialog.Builder(this)
            .setTitle("Restore backup")
            .setMessage("Restore replaces your current vault with the backup. A snapshot of the current state is saved first.\n\n⚠️ This cannot be undone.")
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton("Merge (keep both)") { _, _ -> restore(merge = true) }
            .setPositiveButton("Replace (wipe & restore)") { _, _ -> restore(merge = false) }
            .show()
    }

    private fun onClear() {
        AlertDialog.Builder(this)
            .setTitle("Clear all data?")
            .setMessage("Deletes ALL keys, connectors, projects, skills, automations, MCP servers, chats and memory. The vault password stays the same.\n\n⚠️ Cannot be undone.")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("Clear everything") { _, _ ->
                manager.clearAll(this)
                toast("All data cleared")
                refreshLog()
            }.show()
    }

    private fun exportTo(uri: Uri) {
        try {
            val json = manager.export()
            contentResolver.openOutputStream(uri)?.use { os -> os.write(json.toString(2).toByteArray()) }
            toast("Exported successfully")
            refreshLog()
        } catch (e: Exception) { toast("Export failed: ${e.message}") }
    }

    private fun showImportPreview(uri: Uri) {
        try {
            val json = contentResolver.openInputStream(uri)?.use { ism ->
                org.json.JSONTokener(ism.bufferedReader().readText()).nextValue() as JSONObject
            } ?: throw Exception("Cannot read file")
            val preview = manager.preview(json)
            val msg = buildString {
                append("📦 Backup from: ${json.optString("exported_at", "unknown")}\n")
                append("Version: ${json.optInt("version", -1)}\n\n")
                append("Keys: ${preview.keys}\n")
                append("Connectors: ${preview.connectors}\n")
                append("Skills: ${preview.skills}\n")
                append("Projects: ${preview.projects}\n")
                append("MCP servers: ${preview.mcp}\n")
                append("Automations: ${preview.automations}\n")
                append("Memory: ${if (preview.memory) "yes" else "no"}\n\n")
                append("Ready to restore.")
            }
            AlertDialog.Builder(this).setTitle("Backup preview").setMessage(msg)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton("Restore →") { _, _ -> onRestore() }.show()
        } catch (e: Exception) { toast("Cannot read backup: ${e.message}") }
    }

    private fun restore(merge: Boolean) {
        val uri = pendingImportUri ?: return
        try {
            val json = contentResolver.openInputStream(uri)?.use { ism ->
                org.json.JSONTokener(ism.bufferedReader().readText()).nextValue() as JSONObject
            } ?: throw Exception("Cannot read file")
            val result = manager.restore(json, merge, this)
            pendingImportUri = null
            AlertDialog.Builder(this).setTitle("Restore complete")
                .setMessage(result).setPositiveButton(R.string.ok, null).show()
            refreshLog()
        } catch (e: Exception) { toast("Restore failed: ${e.message}") }
    }

    private fun refreshLog() {
        val sb = StringBuilder("Keys: ${vault.entries.size}\n")
        for (e in vault.entries) sb.append("  • ${e.label.ifBlank { e.provider }} (${e.provider})\n")
        log.text = sb.toString()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
