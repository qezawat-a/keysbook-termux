package com.keysbook.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.keysbook.app.agent.AgentStore
import com.keysbook.app.agent.Automation
import com.keysbook.app.agent.AutomationRunner
import com.keysbook.app.agent.AutomationScheduler
import com.keysbook.app.agent.AutomationStore
import com.keysbook.app.agent.AutomationTemplates
import com.keysbook.app.agent.ConnectorStore
import java.text.DateFormat
import java.util.Date

/** Automations: scheduled agent prompts, webhooks and page watchers. */
class AutomationsActivity : Activity() {

    private lateinit var vault: Vault
    private lateinit var store: AutomationStore
    private lateinit var list: LinearLayout
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vault = AppState.get(this)
        if (!vault.unlocked) { startActivity(Intent(this, MainActivity::class.java)); finish(); return }
        store = AutomationStore(this)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)

        val frame = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.bg)) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_header)
            setPadding(dp(20), dp(22), dp(20), dp(20))
        }
        header.addView(TextView(this).apply {
            text = "←  Automations"; textSize = 22f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = "Tasks that run on their own: agent prompts, webhooks, page watchers."
            textSize = 13f; setTextColor(getColor(R.color.text_muted)); setPadding(0, dp(4), 0, 0)
        })
        root.addView(header)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(110)) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        frame.addView(root)

        val fab = TextView(this).apply {
            text = "+"; textSize = 32f; gravity = Gravity.CENTER; setTextColor(getColor(R.color.bg))
            setBackgroundResource(R.drawable.bg_circle_accent); elevation = dp(8).toFloat()
            setOnClickListener { showGallery() }
        }
        Ui.pressable(fab)
        frame.addView(fab, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(22), dp(28))
        })
        fab.scaleX = 0f; fab.scaleY = 0f
        fab.animate().scaleX(1f).scaleY(1f).setStartDelay(250).setDuration(420)
            .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
        setContentView(frame)
        render(true)
    }

    override fun onResume() { super.onResume(); if (::list.isInitialized) render(false) }
    override fun finish() { super.finish(); Ui.exit(this) }

    private fun render(animate: Boolean) {
        list.removeAllViews()
        val all = store.all()
        if (all.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "⚡\n\nNo automations yet.\nTap + to start from a ready-made sample\nlike Webhook, Morning brief or Website watcher."
                gravity = Gravity.CENTER; textSize = 15f; setTextColor(getColor(R.color.text_muted)); setPadding(dp(16), dp(80), dp(16), dp(16))
            })
        }
        all.forEach { list.addView(card(it)) }
        if (animate) Ui.staggerIn(Ui.children(list))
    }

    private fun card(a: Automation) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(if (a.enabled) R.drawable.bg_card_connected else R.drawable.bg_card_glow)
        setPadding(dp(16), dp(14), dp(12), dp(14))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(dp(4), dp(6), dp(4), dp(6)) }
        addView(TextView(context).apply { text = a.icon; textSize = 28f; setPadding(0, 0, dp(14), 0) })
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = a.name; textSize = 16f; setTextColor(getColor(R.color.text)); setTypeface(typeface, Typeface.BOLD)
        })
        col.addView(TextView(context).apply {
            text = "${a.describeTrigger()} · ${a.describeAction()}"; textSize = 12f; setTextColor(getColor(R.color.accent))
        })
        val last = if (a.lastRun == 0L) "Never ran" else
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(a.lastRun)) + " · " +
                a.lastResult.lineSequence().firstOrNull().orEmpty().take(60)
        col.addView(TextView(context).apply { text = last; textSize = 11.5f; setTextColor(getColor(R.color.text_muted)); maxLines = 2 })
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(context).apply {
            text = "▶"; textSize = 18f; setTextColor(getColor(R.color.accent)); setPadding(dp(12), dp(8), dp(8), dp(8))
            setOnClickListener { runNow(a) }
        })
        addView(Switch(context).apply {
            isChecked = a.enabled
            setOnCheckedChangeListener { _, on ->
                a.enabled = on; store.upsert(a); AutomationScheduler.schedule(this@AutomationsActivity, a); render(false)
            }
        })
        isClickable = true
        Ui.pressable(this)
        setOnClickListener { edit(a, isNew = false) }
        setOnLongClickListener { actions(a); true }
    }

    private fun actions(a: Automation) {
        AlertDialog.Builder(this).setTitle("${a.icon} ${a.name}")
            .setItems(arrayOf("▶  Run now", "🕘  History", "✎  Edit", "⧉  Duplicate", "🗑  Delete")) { _, i ->
                when (i) {
                    0 -> runNow(a)
                    1 -> history(a)
                    2 -> edit(a, false)
                    3 -> { val c = AutomationTemplates.copyOf(a).apply { name = a.name + " copy"; lastRun = 0; lastResult = "" }
                        store.upsert(c); AutomationScheduler.schedule(this, c); render(true) }
                    4 -> AlertDialog.Builder(this).setTitle("Delete ${a.name}?")
                        .setPositiveButton("Delete") { _, _ -> AutomationScheduler.cancel(this, a.id); store.remove(a.id); render(false) }
                        .setNegativeButton(R.string.cancel, null).show()
                }
            }.show()
    }

    private fun runNow(a: Automation) {
        toast("Running ${a.name}…")
        Thread {
            val r = try { AutomationRunner.run(applicationContext, a.id) } catch (t: Throwable) { "❌ ${t.message}" }
            ui.post {
                render(false)
                AlertDialog.Builder(this).setTitle("${a.icon} ${a.name}")
                    .setView(ScrollView(this).apply { addView(TextView(context).apply {
                        text = r; setTextIsSelectable(true); setPadding(dp(20), dp(12), dp(20), dp(12)); setTextColor(getColor(R.color.text))
                    }) }).setPositiveButton(R.string.ok, null).show()
            }
        }.start()
    }

    private fun history(a: Automation) {
        val h = store.history(a.id).take(30)
        val text = if (h.isEmpty()) "No runs yet." else h.joinToString("\n\n") {
            (if (it.optBoolean("ok")) "✅ " else "❌ ") +
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it.optLong("time"))) +
                "\n" + it.optString("text").take(400)
        }
        AlertDialog.Builder(this).setTitle("History · ${a.name}")
            .setView(ScrollView(this).apply { addView(TextView(context).apply {
                this.text = text; setTextIsSelectable(true); setPadding(dp(20), dp(12), dp(20), dp(12)); setTextColor(getColor(R.color.text))
            }) }).setPositiveButton(R.string.ok, null).show()
    }

    private fun showGallery() {
        val items = listOf("✨  Blank automation") + AutomationTemplates.all.map { "${it.icon}  ${it.name}  ·  ${it.describeTrigger()}" }
        AlertDialog.Builder(this).setTitle("New automation")
            .setItems(items.toTypedArray()) { _, i ->
                val a = if (i == 0) Automation(name = "My automation") else AutomationTemplates.copyOf(AutomationTemplates.all[i - 1])
                edit(a, isNew = true)
            }.show()
    }

    // ---------- editor ----------

    private fun edit(a: Automation, isNew: Boolean) {
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        val name = field(f, "NAME", a.name)
        val icon = field(f, "ICON (emoji)", a.icon)

        val triggers = arrayOf("Every N minutes", "Daily at a time", "Manual only")
        val trig = spinner(f, "WHEN", triggers, when (a.trigger) { "daily" -> 1; "manual" -> 2; else -> 0 })
        val minutes = field(f, "EVERY (minutes, min 15)", a.everyMinutes.toString(), InputType.TYPE_CLASS_NUMBER)
        val time = field(f, "TIME (HH:mm, 24h)", a.dailyTime)

        val actionsArr = arrayOf("Run an agent prompt", "Call a webhook / API", "Watch a page for changes")
        val act = spinner(f, "DO", actionsArr, when (a.action) { "webhook" -> 1; "watch" -> 2; else -> 0 })
        val prompt = field(f, "PROMPT", a.prompt, multi = true)
        val modelBtn = TextView(this).apply {
            textSize = 13f; setTextColor(getColor(R.color.accent)); setPadding(0, dp(10), 0, dp(4))
        }
        var secret = a.secret
        fun modelLabel() { modelBtn.text = if (secret.isBlank()) "🧠  Pick key + model (required)" else "🧠  Model: ${AutomationRunner.secretModel(secret)}  (tap to change)" }
        modelLabel()
        modelBtn.setOnClickListener { pickModel { s -> secret = s; modelLabel() } }
        f.addView(modelBtn)
        val url = field(f, "URL", a.url)
        val method = field(f, "METHOD (GET, POST, PUT…)", a.method)
        val headers = field(f, "HEADERS (JSON)", a.headers, multi = true)
        val body = field(f, "BODY ({{time}} = now)", a.body, multi = true)
        val forward = field(f, "ALSO POST RESULT TO (optional URL)", a.forwardUrl)
        val tg = CheckBox(this).apply { text = "Also send result to Telegram (needs chat id in connector)"; isChecked = a.forwardTelegram; setTextColor(getColor(R.color.text)) }
        f.addView(tg)
        val notify = CheckBox(this).apply { text = "Notify me"; isChecked = a.notify; setTextColor(getColor(R.color.text)) }
        f.addView(notify)

        fun sync() {
            val t = trig.selectedItemPosition; val x = act.selectedItemPosition
            show(minutes, t == 0); show(time, t == 1)
            show(prompt, x == 0); modelBtn.visibility = if (x == 0) View.VISIBLE else View.GONE
            show(forward, x == 0); tg.visibility = if (x == 0) View.VISIBLE else View.GONE
            show(url, x != 0); show(method, x == 1); show(headers, x == 1); show(body, x == 1)
        }
        val l = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) = sync()
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        trig.onItemSelectedListener = l; act.onItemSelectedListener = l
        sync()

        val d = AlertDialog.Builder(this).setTitle(if (isNew) "New automation" else "Edit automation")
            .setView(ScrollView(this).apply { addView(f) })
            .setPositiveButton(R.string.save, null).setNegativeButton(R.string.cancel, null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            a.name = name.text.toString().trim().ifBlank { "Automation" }
            a.icon = icon.text.toString().trim().ifBlank { "⚡" }
            a.trigger = arrayOf("interval", "daily", "manual")[trig.selectedItemPosition]
            a.everyMinutes = maxOf(15, minutes.text.toString().toIntOrNull() ?: 60)
            a.dailyTime = time.text.toString().trim().ifBlank { "09:00" }
            a.action = arrayOf("agent", "webhook", "watch")[act.selectedItemPosition]
            a.prompt = prompt.text.toString(); a.url = url.text.toString().trim()
            a.method = method.text.toString().trim().uppercase().ifBlank { "POST" }
            a.headers = headers.text.toString(); a.body = body.text.toString()
            a.forwardUrl = forward.text.toString().trim(); a.forwardTelegram = tg.isChecked; a.notify = notify.isChecked
            a.secret = secret
            if (a.action == "agent" && (a.prompt.isBlank() || a.secret.isBlank())) { toast("Agent needs a prompt and a model"); return@setOnClickListener }
            if (a.action != "agent" && !a.url.startsWith("http")) { url.error = "http(s) URL"; return@setOnClickListener }
            if (a.trigger == "daily" && !Regex("\\d{1,2}:\\d{2}").matches(a.dailyTime)) { time.error = "HH:mm"; return@setOnClickListener }
            store.upsert(a); AutomationScheduler.schedule(this, a)
            toast(if (a.trigger == "manual") "Saved" else "Scheduled · ${a.describeTrigger()}")
            d.dismiss(); render(isNew)
        }
    }

    private fun pickModel(done: (String) -> Unit) {
        val entries = vault.entries.filter { it.apiKey.isNotBlank() || Providers.isOllama(it.provider) }
        if (entries.isEmpty()) { toast("Add a key first"); return }
        val names = entries.map { if (it.label.isBlank()) it.provider else "${it.provider} · ${it.label}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Key for this automation").setItems(names) { _, i ->
            val e = entries[i]
            val et = EditText(this).apply {
                hint = "model id"; setText(AgentStore(this@AutomationsActivity).model); setPadding(dp(20), dp(12), dp(20), dp(12))
            }
            AlertDialog.Builder(this).setTitle("Model").setView(et).setPositiveButton(R.string.ok) { _, _ ->
                val conns = try { ConnectorStore(this, vault).all() } catch (_: Throwable) { emptyList() }
                done(AutomationRunner.sealSecret(e.provider, e.baseUrl, e.apiKey, et.text.toString().trim(), conns))
            }.setNegativeButton(R.string.cancel, null).show()
        }.show()
    }

    private fun show(v: EditText, on: Boolean) {
        val vis = if (on) View.VISIBLE else View.GONE
        v.visibility = vis; (v.tag as? View)?.visibility = vis
    }

    private fun field(parent: LinearLayout, label: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT, multi: Boolean = false): EditText {
        val lbl = TextView(this).apply {
            text = label; textSize = 11f; letterSpacing = 0.08f; setTextColor(getColor(R.color.text_muted)); setPadding(0, dp(10), 0, dp(4))
        }
        parent.addView(lbl)
        return EditText(this).apply {
            setText(value); textSize = 14f; inputType = if (multi) type or InputType.TYPE_TEXT_FLAG_MULTI_LINE else type
            if (multi) { minLines = 2; maxLines = 8 } else setSingleLine(true)
            setBackgroundResource(R.drawable.bg_input); setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextColor(getColor(R.color.text)); setHintTextColor(getColor(R.color.text_muted))
            tag = lbl
            parent.addView(this)
        }
    }

    private fun spinner(parent: LinearLayout, label: String, items: Array<String>, sel: Int): Spinner {
        parent.addView(TextView(this).apply {
            text = label; textSize = 11f; letterSpacing = 0.08f; setTextColor(getColor(R.color.text_muted)); setPadding(0, dp(10), 0, dp(4))
        })
        return Spinner(this).apply {
            adapter = ArrayAdapter(this@AutomationsActivity, android.R.layout.simple_spinner_dropdown_item, items)
            setSelection(sel); setBackgroundResource(R.drawable.bg_input)
            parent.addView(this)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
