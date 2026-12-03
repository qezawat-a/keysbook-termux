package com.keysbook.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.keysbook.app.agent.Project
import com.keysbook.app.agent.ProjectStore
import java.text.DateFormat
import java.util.Date

/** All projects as cards; + creates one, tap opens it. */
class ProjectsActivity : Activity() {

    private lateinit var store: ProjectStore
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!AppState.get(this).unlocked) { startActivity(Intent(this, MainActivity::class.java)); finish(); return }
        store = ProjectStore(this)
        val frame = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.bg)) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_header)
            setPadding(dp(20), dp(22), dp(20), dp(20))
        }
        header.addView(TextView(this).apply {
            text = "←  Projects"; textSize = 22f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = "Instructions, files and reference links the agent works with."
            textSize = 13f; setTextColor(getColor(R.color.text_muted)); setPadding(0, dp(4), 0, 0)
        })
        root.addView(header)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(110)) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        frame.addView(root)
        val fab = TextView(this).apply {
            text = "+"; textSize = 32f; gravity = Gravity.CENTER; setTextColor(getColor(R.color.bg))
            setBackgroundResource(R.drawable.bg_circle_accent); elevation = dp(8).toFloat()
            setOnClickListener { create() }
        }
        Ui.pressable(fab)
        frame.addView(fab, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(22), dp(28)) })
        fab.scaleX = 0f; fab.scaleY = 0f
        fab.animate().scaleX(1f).scaleY(1f).setStartDelay(250).setDuration(420).setInterpolator(OvershootInterpolator(2f)).start()
        setContentView(frame)
        render(true)
    }

    override fun onResume() { super.onResume(); if (::list.isInitialized) render(false) }
    override fun finish() { super.finish(); Ui.exit(this) }

    private fun render(animate: Boolean) {
        list.removeAllViews()
        val all = store.all()
        if (all.isEmpty()) list.addView(TextView(this).apply {
            text = "📁\n\nNo projects yet.\nTap + to create your first project."
            gravity = Gravity.CENTER; textSize = 15f; setTextColor(getColor(R.color.text_muted)); setPadding(dp(16), dp(80), dp(16), dp(16))
        })
        all.forEach { list.addView(card(it)) }
        if (animate) Ui.staggerIn(Ui.children(list))
    }

    private fun card(p: Project) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.bg_card_glow)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(dp(4), dp(6), dp(4), dp(6)) }
        addView(TextView(context).apply { text = p.icon; textSize = 30f; setPadding(0, 0, dp(14), 0) })
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply { text = p.name; textSize = 16f; setTextColor(getColor(R.color.text)); setTypeface(typeface, Typeface.BOLD) })
        if (p.description.isNotBlank()) col.addView(TextView(context).apply {
            text = p.description; textSize = 12.5f; setTextColor(getColor(R.color.text_muted)); maxLines = 2
        })
        val files = store.files(p.id).size
        col.addView(TextView(context).apply {
            text = "$files files · ${p.links.size} links · " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(p.updated))
            textSize = 11.5f; setTextColor(getColor(R.color.accent)); setPadding(0, dp(4), 0, 0)
        })
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(context).apply { text = "›"; textSize = 26f; setTextColor(getColor(R.color.text_muted)) })
        isClickable = true
        Ui.pressable(this)
        setOnClickListener { open(p) }
        setOnLongClickListener { manage(p); true }
    }

    private fun open(p: Project) {
        startActivity(Intent(this, ProjectActivity::class.java).putExtra(ProjectActivity.EXTRA_ID, p.id)); Ui.enter(this)
    }

    private fun manage(p: Project) {
        AlertDialog.Builder(this).setTitle("${p.icon} ${p.name}")
            .setItems(arrayOf("✎  Rename / edit", "🗑  Delete")) { _, i ->
                if (i == 0) editMeta(p) { store.upsert(it); render(false) }
                else AlertDialog.Builder(this).setTitle("Delete ${p.name}?").setMessage("Its files are deleted too.")
                    .setPositiveButton("Delete") { _, _ -> store.remove(p.id); render(false) }
                    .setNegativeButton(R.string.cancel, null).show()
            }.show()
    }

    private fun create() = editMeta(Project(name = "")) { store.upsert(it); render(false); open(it) }

    private fun editMeta(p: Project, done: (Project) -> Unit) {
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        fun input(hint: String, v: String) = EditText(this).apply {
            this.hint = hint; setText(v); setBackgroundResource(R.drawable.bg_input); setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextColor(getColor(R.color.text)); setHintTextColor(getColor(R.color.text_muted))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
            f.addView(this)
        }
        val name = input("Project name", p.name)
        val icon = input("Icon (emoji)", p.icon)
        val desc = input("Short description (optional)", p.description)
        val d = AlertDialog.Builder(this).setTitle(if (p.name.isBlank()) "New project" else "Edit project").setView(f)
            .setPositiveButton(R.string.save, null).setNegativeButton(R.string.cancel, null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (name.text.isBlank()) { name.error = "Required"; return@setOnClickListener }
            p.name = name.text.toString().trim(); p.icon = icon.text.toString().trim().ifBlank { "📁" }
            p.description = desc.text.toString().trim()
            d.dismiss(); done(p)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
