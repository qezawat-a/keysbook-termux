package com.keysbook.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Backup & Restore screen.
 *
 * Export writes one JSON file through the Storage Access Framework, so no
 * storage permission is needed on any Android version. Keys and connectors are
 * sealed with the vault password, so the file never holds readable secrets.
 *
 * Uses startActivityForResult rather than registerForActivityResult because the
 * app does not depend on androidx.activity.
 */
class BackupRestoreActivity : Activity() {

    private lateinit var vault: Vault
    private lateinit var manager: BackupManager
    private lateinit var log: TextView

    private var pendingImport: Uri? = null
    private var pendingExportName: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        vault = AppState.get(this)
        if (!vault.unlocked) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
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

    // -- Actions --------------------------------------------------------------

    private fun onExport() {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        pendingExportName = "keysbook_backup_$ts.json"
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, pendingExportName)
        }, REQ_EXPORT)
    }

    private fun onImport() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }, REQ_IMPORT)
    }

    private fun onRestore() {
        val uri = pendingImport
        if (uri == null) {
            toast("Import a backup file first")
            onImport()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Restore backup")
            .setMessage(
                "Choose how to apply this backup.\n\n" +
                    "Merge adds entries that are not already present.\n" +
                    "Replace wipes the current vault and restores the backup.\n\n" +
                    "A snapshot of the current state is saved automatically first."
            )
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton("Merge") { _, _ -> restore(uri, true) }
            .setPositiveButton("Replace") { _, _ -> restore(uri, false) }
            .show()
    }

    private fun onClear() {
        AlertDialog.Builder(this)
            .setTitle("Clear all data?")
            .setMessage(
                "Deletes ALL keys, connectors, projects, skills, MCP servers, automations " +
                    "and agent memory. The vault password stays the same.\n\nThis cannot be undone."
            )
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("Clear everything") { _, _ ->
                try {
                    manager.clearAll()
                    toast("All data cleared")
                    refreshLog()
                } catch (t: Throwable) {
                    toast("Clear failed: ${t.message}")
                }
            }
            .show()
    }

    // -- Export / import plumbing ---------------------------------------------

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        val uri = data.data ?: return

        when (requestCode) {
            REQ_EXPORT -> doExport(uri)
            REQ_IMPORT -> {
                pendingImport = uri
                showPreview(uri)
            }
        }
    }

    private fun doExport(uri: Uri) {
        try {
            val json = manager.export()
            contentResolver.openOutputStream(uri)?.use { os ->
                os.write(json.toString(2).toByteArray())
            }
            toast("Backup saved")
            refreshLog()
        } catch (t: Throwable) {
            toast("Export failed: ${t.message}")
        }
    }

    private fun showPreview(uri: Uri) {
        try {
            val json = readJson(uri)
            val p = manager.preview(json)
            val msg = StringBuilder()
            msg.append("Backup from: ").append(json.optString("exported_at", "unknown")).append("\n")
            msg.append("Format version: ").append(json.optInt("version", -1)).append("\n\n")
            msg.append("Keys: ").append(p.keys).append("\n")
            msg.append("Connectors: ").append(p.connectors).append("\n")
            msg.append("Skills: ").append(p.skills).append("\n")
            msg.append("Projects: ").append(p.projects).append("\n")
            msg.append("MCP servers: ").append(p.mcp).append("\n")
            msg.append("Automations: ").append(p.automations).append("\n")
            msg.append("Agent memory: ").append(if (p.memory) "yes" else "no").append("\n")

            AlertDialog.Builder(this)
                .setTitle("Backup preview")
                .setMessage(msg.toString())
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton("Restore") { _, _ -> onRestore() }
                .show()
        } catch (t: Throwable) {
            pendingImport = null
            toast("Cannot read backup: ${t.message}")
        }
    }

    private fun restore(uri: Uri, merge: Boolean) {
        try {
            val json = readJson(uri)
            val report = manager.restore(json, merge)
            pendingImport = null
            AlertDialog.Builder(this)
                .setTitle("Restore complete")
                .setMessage(report)
                .setPositiveButton(R.string.ok, null)
                .show()
            refreshLog()
        } catch (t: Throwable) {
            toast("Restore failed: ${t.message}")
        }
    }

    private fun readJson(uri: Uri): JSONObject =
        contentResolver.openInputStream(uri)?.use { ins ->
            JSONObject(ins.bufferedReader().readText())
        } ?: throw IllegalStateException("file could not be opened")

    // -- UI helpers -----------------------------------------------------------

    private fun refreshLog() {
        val sb = StringBuilder()
        sb.append(vault.entries.size).append(" key(s) in the vault\n")
        for (e in vault.entries) {
            sb.append("  - ").append(e.label.ifBlank { e.provider })
                .append(" (").append(e.provider).append(")").append("\n")
        }
        log.text = sb.toString()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        private const val REQ_EXPORT = 501
        private const val REQ_IMPORT = 502
    }
}
