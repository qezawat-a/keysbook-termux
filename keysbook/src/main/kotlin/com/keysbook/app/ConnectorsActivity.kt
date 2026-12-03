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
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.keysbook.app.agent.Connector
import com.keysbook.app.agent.ConnectorCatalog
import com.keysbook.app.agent.ConnectorHttp
import com.keysbook.app.agent.ConnectorSpec
import com.keysbook.app.agent.ConnectorStore
import com.keysbook.app.agent.McpStore
import com.keysbook.app.agent.PhoneApp
import com.keysbook.app.agent.PhoneApps
import java.util.UUID

/**
 * Connector apps: GitHub, Telegram, Railway, Slack, Claude and more, plus
 * custom APIs and MCP servers. Connected apps become tools for the agent.
 */
class ConnectorsActivity : Activity() {

    private lateinit var vault: Vault
    private lateinit var store: ConnectorStore
    private lateinit var content: LinearLayout
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vault = AppState.get(this)
        if (!vault.unlocked) { startActivity(Intent(this, MainActivity::class.java)); finish(); return }
        store = ConnectorStore(this, vault)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.bg)) }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_header)
            setPadding(dp(20), dp(22), dp(20), dp(20))
        }
        header.addView(TextView(this).apply {
            text = "←  Connectors"; textSize = 22f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = "Connect your apps. The agent can then act in them for you."
            textSize = 13f; setTextColor(getColor(R.color.text_muted)); setPadding(0, dp(4), 0, 0)
        })
        root.addView(header)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(24)) }
        root.addView(ScrollView(this).apply { addView(content) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        render(animate = true)
    }

    override fun finish() { super.finish(); Ui.exit(this) }

    override fun onResume() {
        super.onResume()
        if (::content.isInitialized && content.childCount > 0) render()
    }

    private fun render(animate: Boolean = false) {
        content.removeAllViews()
        val saved = store.all()
        val mcp = McpStore(this).all()
        val connected = saved.filter { it.token.isNotBlank() }
        val animated = mutableListOf<View>()

        if (connected.isNotEmpty() || mcp.isNotEmpty()) {
            section("CONNECTED · ${connected.size + mcp.size}").also { content.addView(it); animated.add(it) }
            val cards = connected.map { c ->
                val spec = ConnectorCatalog.spec(c.id)
                card(spec?.icon ?: "🧩", c.name, if (c.enabled) "Active" else "Paused", true) {
                    if (spec != null) openSpec(spec) else editCustom(c)
                }
            } + mcp.map { s ->
                card("🔌", s.name, "MCP server" + if (s.enabled) "" else " · off", true) { AgentManagers(this).showMcp() }
            }
            grid(cards).forEach { content.addView(it); animated.add(it) }
        }

        section("ON THIS PHONE").also { content.addView(it); animated.add(it) }
        grid(PhoneApps.all.map { p ->
            val inst = PhoneApps.installed(this, p)
            val on = inst && PhoneApps.enabled(this, p)
            card(p.icon, p.name, when { on -> "Connected · agent can use it"; inst -> "Installed · tap to connect"; else -> "Not installed" }, on) {
                openPhoneApp(p)
            }
        }).forEach { content.addView(it); animated.add(it) }

        section("APPS · API").also { content.addView(it); animated.add(it) }
        val available = ConnectorCatalog.all.filter { s -> connected.none { it.id == s.id } }
        grid(available.map { s -> card(s.icon, s.name, s.blurb, false) { openSpec(s) } })
            .forEach { content.addView(it); animated.add(it) }

        section("CUSTOM").also { content.addView(it); animated.add(it) }
        grid(listOf(
            card("🧩", "Custom API", "Any REST or GraphQL API with a token", false) { editCustom(null) },
            card("🔌", "MCP server", "Remote MCP (Streamable HTTP)", false) { AgentManagers(this).showMcp() }
        )).forEach { content.addView(it); animated.add(it) }

        if (animate) Ui.staggerIn(animated, step = 35)
    }

    // ---------- connect dialogs ----------

    private fun openSpec(spec: ConnectorSpec) {
        val existing = store.find(spec.id)
        val form = form()
        form.addView(TextView(this).apply {
            text = spec.blurb; setTextColor(getColor(R.color.text_muted)); textSize = 13f; setPadding(0, 0, 0, dp(10))
        })
        val token = input(spec.tokenHint, secret = true).also { it.setText(existing?.token.orEmpty()) }
        form.addView(label("TOKEN")); form.addView(token)
        val extra = input(spec.extraLabel, secret = false).also { it.setText(existing?.extra.orEmpty()) }
        if (spec.extraLabel.isNotBlank()) { form.addView(label(spec.extraLabel.uppercase())); form.addView(extra) }
        form.addView(TextView(this).apply {
            text = "↗  Get a token"; setTextColor(getColor(R.color.accent)); textSize = 14f
            setPadding(0, dp(12), 0, dp(4))
            setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(spec.tokenUrl))) }
        })
        val status = TextView(this).apply { textSize = 12f; setTextColor(getColor(R.color.text_muted)); typeface = Typeface.MONOSPACE }
        form.addView(status)

        val b = AlertDialog.Builder(this)
            .setTitle("${spec.icon}  ${spec.name}")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton(R.string.save, null)
            .setNeutralButton("Test", null)
        if (existing != null) b.setNegativeButton("Disconnect") { _, _ -> confirmRemove(existing) }
        val d = b.show()
        val build = {
            Connector(spec.id, spec.name, token.text.toString().trim(), extra.text.toString().trim(),
                enabled = existing?.enabled ?: true)
        }
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val c = build()
            if (c.token.isBlank()) { token.error = "Required"; return@setOnClickListener }
            store.upsert(c); toast("${spec.name} connected"); d.dismiss(); render()
        }
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val c = build()
            if (c.token.isBlank()) { token.error = "Required"; return@setOnClickListener }
            runTest(c, status)
        }
    }

    private fun openPhoneApp(p: PhoneApp) {
        val inst = PhoneApps.installed(this, p)
        val b = AlertDialog.Builder(this).setTitle("${p.icon}  ${p.name}")
        if (!inst) {
            b.setMessage("${p.name} is not installed on this phone. Install it, then come back to connect.")
                .setPositiveButton("Install") { _, _ -> PhoneApps.store(this, p) }
                .setNegativeButton(R.string.cancel, null).show()
            return
        }
        val on = PhoneApps.enabled(this, p)
        b.setMessage(p.blurb + ".\n\nConnected by app link: KeysBook opens ${p.name} and hands it your text. " +
                "The answer stays in ${p.name}; Android does not let other apps read it.")
            .setPositiveButton(if (on) "Disconnect" else "Connect") { _, _ ->
                PhoneApps.setEnabled(this, p, !on); toast(if (on) "${p.name} disconnected" else "${p.name} connected"); render()
            }
            .setNeutralButton("Open app") { _, _ -> PhoneApps.open(this, p) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun editCustom(existing: Connector?) {
        val form = form()
        val name = input("Name, e.g. My API", false).also { it.setText(existing?.name.orEmpty()) }
        val base = input("Base URL, e.g. https://api.example.com/v1", false).also { it.setText(existing?.baseUrl.orEmpty()) }
        val header = input("Auth header (default Authorization)", false).also { it.setText(existing?.header ?: "Authorization") }
        val prefix = input("Prefix (default \"Bearer \")", false).also { it.setText(existing?.prefix ?: "Bearer ") }
        val token = input("Token / API key", true).also { it.setText(existing?.token.orEmpty()) }
        listOf("NAME" to name, "BASE URL" to base, "HEADER" to header, "PREFIX" to prefix, "TOKEN" to token)
            .forEach { (l, v) -> form.addView(label(l)); form.addView(v) }
        val status = TextView(this).apply { textSize = 12f; setTextColor(getColor(R.color.text_muted)); typeface = Typeface.MONOSPACE }
        form.addView(status)
        val b = AlertDialog.Builder(this).setTitle("🧩  Custom API")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton(R.string.save, null).setNeutralButton("Test GET /", null)
        if (existing != null) b.setNegativeButton("Remove") { _, _ -> confirmRemove(existing) }
        val d = b.show()
        val build = {
            val slug = name.text.toString().trim().lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(20)
            Connector(existing?.id ?: "custom:${slug.ifBlank { UUID.randomUUID().toString().take(6) }}",
                name.text.toString().trim(), token.text.toString().trim(), "",
                base.text.toString().trim(), header.text.toString().trim(), prefix.text.toString(),
                existing?.enabled ?: true)
        }
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val c = build()
            if (c.name.isBlank()) { name.error = "Required"; return@setOnClickListener }
            if (!c.baseUrl.startsWith("http")) { base.error = "http(s) URL"; return@setOnClickListener }
            store.upsert(c); toast("${c.name} saved"); d.dismiss(); render()
        }
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { runTest(build(), status) }
    }

    private fun runTest(c: Connector, status: TextView) {
        status.text = "Testing…"
        val pulse = Ui.pulse(status)
        Thread {
            val msg = try { ConnectorHttp.test(c) } catch (t: Throwable) { "❌ ${t.message ?: t.javaClass.simpleName}" }
            ui.post { pulse.cancel(); status.alpha = 1f; status.text = msg }
        }.start()
    }

    private fun confirmRemove(c: Connector) {
        AlertDialog.Builder(this).setTitle("Disconnect ${c.name}?")
            .setMessage("The saved token is deleted from this phone.")
            .setPositiveButton("Disconnect") { _, _ -> store.remove(c.id); render() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    // ---------- views ----------

    private fun section(t: String) = TextView(this).apply {
        text = t; textSize = 11f; letterSpacing = 0.12f; setTextColor(getColor(R.color.text_muted))
        setTypeface(typeface, Typeface.BOLD); setPadding(dp(8), dp(18), dp(8), dp(6))
    }

    private fun grid(cards: List<View>): List<View> = cards.chunked(2).map { pair ->
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            pair.forEach { addView(it) }
            if (pair.size == 1) addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(dp(6), 0, dp(6), 0) })
        }
    }

    private fun card(icon: String, title: String, sub: String, connected: Boolean, onClick: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(if (connected) R.drawable.bg_card_connected else R.drawable.bg_card_glow)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(0, dp(128), 1f).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
            isClickable = true
            val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(TextView(context).apply { text = icon; textSize = 26f })
            top.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            if (connected) top.addView(TextView(context).apply {
                text = "●"; textSize = 12f; setTextColor(getColor(R.color.accent))
            }.also { Ui.pulse(it) })
            addView(top)
            addView(TextView(context).apply {
                text = title; textSize = 15f; setTextColor(getColor(R.color.text)); setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(8), 0, dp(2)); maxLines = 1
            })
            addView(TextView(context).apply {
                text = sub; textSize = 11.5f; setTextColor(getColor(R.color.text_muted)); maxLines = 2
            })
            Ui.pressable(this)
            setOnClickListener { onClick() }
        }

    private fun form() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }

    private fun label(t: String) = TextView(this).apply {
        text = t; textSize = 11f; letterSpacing = 0.08f; setTextColor(getColor(R.color.text_muted)); setPadding(0, dp(10), 0, dp(4))
    }

    private fun input(hint: String, secret: Boolean) = EditText(this).apply {
        this.hint = hint; textSize = 14f; setSingleLine(true)
        setBackgroundResource(R.drawable.bg_input); setPadding(dp(12), dp(10), dp(12), dp(10))
        setTextColor(getColor(R.color.text)); setHintTextColor(getColor(R.color.text_muted))
        inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
