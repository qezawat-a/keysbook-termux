package com.keysbook.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.keysbook.app.agent.*
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date

/**
 * Agent page: a chat with tool calling on top of the user's own vault keys.
 * Phase 1: model picker, streaming, + attachments (photos, text files),
 * built-in tools, saved chats.
 */
class AgentActivity : Activity() {

    private lateinit var vault: Vault
    private lateinit var store: AgentStore
    private lateinit var list: ListView
    private lateinit var input: EditText
    private lateinit var send: ImageButton
    private lateinit var status: TextView
    private lateinit var modelView: TextView
    private lateinit var attachView: TextView
    private val adapter = MsgAdapter()
    private val ui = Handler(Looper.getMainLooper())

    private var chat = Chat()
    private var engine: AgentEngine? = null
    private var running = false
    private lateinit var speaker: Speaker

    private val pendingImages = mutableListOf<Pair<String, String>>()  // name -> data URL
    private val pendingFiles = mutableListOf<Pair<String, String>>()   // name -> text
    private val pendingMedia = mutableListOf<Triple<String, String, List<String>>>() // label, note, frames

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_agent)
        val termuxOn = com.keysbook.app.agent.PhoneApps.all.any { it.id == "termux_app" &&
            com.keysbook.app.agent.PhoneApps.enabled(this, it) && com.keysbook.app.agent.PhoneApps.installed(this, it) }
        if (termuxOn && !com.keysbook.app.agent.TermuxRunner.granted(this))
            requestPermissions(arrayOf(com.keysbook.app.agent.TermuxRunner.PERMISSION), 77)

        vault = AppState.get(this)
        if (!vault.unlocked) {
            startActivity(Intent(this, MainActivity::class.java)); finish(); return
        }
        store = AgentStore(this)
        speaker = Speaker(this) { ui.post { adapter.notifyDataSetChanged() } }
        speaker.onError = { m -> ui.post { toast(m) } }

        list = findViewById(R.id.messages)
        input = findViewById(R.id.input)
        send = findViewById(R.id.send)
        status = findViewById(R.id.status)
        modelView = findViewById(R.id.model)
        attachView = findViewById(R.id.attachments)
        list.adapter = adapter

        modelView.setOnClickListener { pickKey() }
        findViewById<View>(R.id.title).setOnClickListener { pickKey() }
        findViewById<Button>(R.id.new_chat).setOnClickListener { newChat() }
        findViewById<Button>(R.id.menu).setOnClickListener { showMenu() }
        findViewById<ImageButton>(R.id.plus).setOnClickListener { showAttachMenu() }
        send.setOnClickListener { if (running) stop() else sendMessage() }
        attachView.setOnClickListener { clearAttachments() }
        list.setOnItemClickListener { _, _, pos, _ -> adapter.items.getOrNull(pos)?.let { openArtifact(it) } }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            adapter.items.getOrNull(pos)?.let { messageActions(it) }; true
        }

        store.load(store.lastChatId)?.let { chat = it }
        refreshModelLabel()
        render()
    }

    override fun onDestroy() {
        if (::speaker.isInitialized) speaker.shutdown()
        super.onDestroy()
    }

    // ---------- model ----------

    private fun currentEntry(): Vault.Entry? = vault.find(store.entryId)

    private fun refreshModelLabel() {
        val e = currentEntry()
        modelView.text = if (e == null || store.model.isBlank()) getString(R.string.agent_pick_model)
        else "${e.provider} · ${store.model} ▾"
    }

    private fun pickKey() {
        val entries = vault.entries.filter { it.apiKey.isNotBlank() || Providers.isOllama(it.provider) }
        if (entries.isEmpty()) { toast(getString(R.string.agent_no_keys)); return }
        val names = entries.map { if (it.label.isBlank()) it.provider else "${it.provider} · ${it.label}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.agent_choose_key)
            .setItems(names) { _, i -> loadModels(entries[i]) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun loadModels(entry: Vault.Entry) {
        setStatus(getString(R.string.loading_models))
        Thread {
            val r = ModelClient.fetchModels(entry.provider, entry.baseUrl, entry.apiKey)
            ui.post {
                setStatus(null)
                if (r.models.isEmpty()) {
                    // No list: let the user type a model id by hand.
                    typeModel(entry, r.error)
                } else showModelPicker(entry, r.models)
            }
        }.start()
    }

    private fun typeModel(entry: Vault.Entry, error: String?) {
        val et = EditText(this).apply { hint = "model id"; setText(store.model) }
        AlertDialog.Builder(this)
            .setTitle(R.string.agent_choose_model)
            .setMessage(error ?: "")
            .setView(et)
            .setPositiveButton(R.string.ok) { _, _ -> chooseModel(entry, et.text.toString().trim()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showModelPicker(entry: Vault.Entry, models: List<String>) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 16, 24, 0) }
        val filter = EditText(this).apply { hint = getString(R.string.agent_filter); setSingleLine() }
        val lv = ListView(this)
        val shown = models.toMutableList()
        val ad = ArrayAdapter(this, android.R.layout.simple_list_item_1, shown)
        lv.adapter = ad
        box.addView(filter)
        box.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(380)))
        val dlg = AlertDialog.Builder(this)
            .setTitle("${entry.provider} (${models.size})")
            .setView(box)
            .setNegativeButton(R.string.cancel, null)
            .show()
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s.toString().trim().lowercase()
                shown.clear(); shown.addAll(models.filter { it.lowercase().contains(q) })
                ad.notifyDataSetChanged()
            }
        })
        lv.setOnItemClickListener { _, _, pos, _ ->
            chooseModel(entry, shown[pos]); dlg.dismiss()
        }
    }

    private fun chooseModel(entry: Vault.Entry, model: String) {
        if (model.isBlank()) return
        store.entryId = entry.id
        store.model = model
        refreshModelLabel()
    }

    // ---------- chat ----------

    private fun sendMessage() {
        val entry = currentEntry()
        if (entry == null || store.model.isBlank()) { toast(getString(R.string.agent_need_model)); pickKey(); return }
        var text = input.text.toString().trim()
        if (text.isEmpty() && pendingImages.isEmpty() && pendingFiles.isEmpty() && pendingMedia.isEmpty()) return
        pendingFiles.forEach { (name, body) -> text += "\n\n[Attached file: $name]\n```\n$body\n```" }
        pendingMedia.forEach { text += "\n\n" + it.second }
        val imgs = pendingImages.map { it.second } + pendingMedia.flatMap { it.third }
        val msg = ChatMessage("user", text.trim(), images = imgs)
        if (chat.messages.isEmpty()) chat.title = text.lineSequence().first().take(48).ifBlank { "Chat" }
        chat.messages.add(msg)
        input.setText("")
        clearAttachments()
        store.save(chat)
        render()
        runAgent(entry)
    }

    /** Re-runs the last turn: drops the trailing assistant reply and answers the same user message again. */
    private fun retryLast() {
        if (running) { toast("Wait for the current answer to finish"); return }
        val entry = currentEntry()
        if (entry == null || store.model.isBlank()) { toast(getString(R.string.agent_need_model)); pickKey(); return }
        val lastUser = chat.messages.indexOfLast { it.role == "user" }
        if (lastUser < 0) { toast("Nothing to retry yet"); return }
        while (chat.messages.size > lastUser + 1) chat.messages.removeAt(chat.messages.size - 1)
        store.save(chat)
        render()
        runAgent(entry)
    }

    private fun runAgent(entry: Vault.Entry) {
        val client = LlmClient(entry.provider, entry.baseUrl, entry.apiKey)
        client.reasoningEffort = store.thinking.takeIf { it != "off" }
        val skills = SkillStore(this)
        val toolBox = ToolBox(store, skills)
        val system = store.systemPrompt + skills.promptIndex() +
            (if (store.toolsEnabled) ConnectorStore(this, vault).all().let { cs ->
                toolBox.addConnectors(cs) + toolBox.addGitHub(cs) + toolBox.addPhoneApps(this)
            } else "") +
            (intent.getStringExtra(EXTRA_PROJECT)?.let { pid ->
                val ps = ProjectStore(this)
                ps.find(pid)?.let { toolBox.addProject(ps, it) }
            } ?: "")
        val names = toolBox.tools.map { it.name }
        val eng = AgentEngine(client, store.model, toolBox, store.toolsEnabled, system +
            (if (store.toolsEnabled) "\n\n## Your tools\nYou can call these tools right now: " + names.joinToString(", ") +
                ". Use them to do the work yourself. Never say you have no tools, terminal or Git access when a tool above covers it. " +
                "If the user asks for something no tool covers (for example GitHub without github_* tools), say exactly what to turn on: " +
                "Connectors > GitHub (token with repo scope) or Connectors > Termux."
            else ""))
        engine = eng
        setRunning(true)
        val target = chat
        val servers = McpStore(this).all().filter { it.enabled }
        Thread {
            var error: String? = null
            try {
                if (store.toolsEnabled && servers.isNotEmpty()) {
                    ui.post { setStatus("Connecting MCP servers…") }
                    val report = toolBox.addMcpServers(servers)
                    val failed = report.filter { it.contains("failed") }
                    if (failed.isNotEmpty()) ui.post { toast(failed.joinToString("\n")) }
                }
                eng.run(target, object : AgentEngine.Events {
                    override fun onMessage(msg: ChatMessage) { ui.post { render() } }
                    override fun onUpdate(msg: ChatMessage) { ui.post { adapter.notifyDataSetChanged() } }
                    override fun onStatus(text: String) { ui.post { setStatus(text) } }
                })
            } catch (t: Throwable) {
                if (!client.cancelled) error = t.message ?: t.javaClass.simpleName
            }
            ui.post {
                // Drop an empty trailing draft (e.g. cancelled before any token).
                target.messages.lastOrNull()?.let {
                    if (it.role == "assistant" && it.content.isBlank() && it.toolCalls == null) target.messages.remove(it)
                }
                if (error != null) target.messages.add(ChatMessage("assistant", "⚠️ $error"))
                else if (speaker.autoRead && target === chat) target.messages.lastOrNull()?.let {
                    if (it.role == "assistant" && it.content.isNotBlank()) speaker.speak(it.content, vault)
                }
                store.save(target)
                setRunning(false)
                setStatus(null)
                render()
            }
        }.start()
    }

    private fun stop() { engine?.cancel() }

    private fun setRunning(on: Boolean) {
        running = on
        send.setImageResource(if (on) R.drawable.ic_stop else R.drawable.ic_send)
    }

    private fun newChat() {
        if (running) stop()
        chat = Chat()
        store.lastChatId = ""
        render()
    }

    private fun render() {
        adapter.items = chat.messages.filter { it.role != "system" }
        adapter.notifyDataSetChanged()
        list.post { list.setSelection(adapter.count - 1) }
    }

    private fun setStatus(text: String?) {
        status.text = text ?: ""
        status.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    // ---------- menu ----------

    private fun showThinking() {
        val levels = arrayOf("off", "low", "medium", "high")
        val labels = arrayOf("Off", "Low", "Medium", "High (slower, deeper)")
        AlertDialog.Builder(this).setTitle("🧠 Thinking level")
            .setSingleChoiceItems(labels, levels.indexOf(store.thinking).coerceAtLeast(0)) { d, i ->
                store.thinking = levels[i]; toast("Thinking: " + labels[i]); d.dismiss()
            }.show()
    }

    private fun showMenu() {
        val items = arrayOf(
            "Chats",
            "MCP servers",
            "Skills",
            "Artifacts",
            "System prompt",
            if (store.toolsEnabled) "Tools: ON (tap to turn off)" else "Tools: OFF (tap to turn on)",
            "Memory",
            "Workspace files",
            "Delete this chat",
            "🔊 Voice (TTS)",
            "🧠 Thinking: " + store.thinking
        )
        AlertDialog.Builder(this).setItems(items) { _, i ->
            when (i) {
                0 -> showChats()
                1 -> AgentManagers(this).showMcp()
                2 -> AgentManagers(this).showSkills()
                3 -> showArtifacts()
                4 -> editSystemPrompt()
                5 -> { store.toolsEnabled = !store.toolsEnabled; toast(if (store.toolsEnabled) "Tools on" else "Tools off") }
                10 -> showThinking()
                6 -> showText("Memory", if (store.memoryFile.exists()) store.memoryFile.readText() else "(empty)")
                7 -> showText("Workspace", store.workspace.walkTopDown().filter { it.isFile }
                    .joinToString("\n") { it.relativeTo(store.workspace).path + "  (${it.length()} B)" }.ifBlank { "(empty)" })
                8 -> { store.delete(chat.id); newChat() }
                9 -> voiceSettings()
            }
        }.show()
    }

    private fun showChats() {
        val chats = store.list()
        if (chats.isEmpty()) { toast("No saved chats"); return }
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        val names = chats.map { "${it.title}\n${fmt.format(Date(it.updated))}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Chats").setItems(names) { _, i ->
            if (running) stop()
            store.load(chats[i].id)?.let { chat = it; store.lastChatId = it.id; render() }
        }.show()
    }

    private fun editSystemPrompt() {
        val et = EditText(this).apply { setText(store.systemPrompt); minLines = 5 }
        AlertDialog.Builder(this).setTitle("System prompt").setView(et)
            .setPositiveButton(R.string.save) { _, _ -> store.systemPrompt = et.text.toString() }
            .setNeutralButton("Reset") { _, _ -> store.systemPrompt = AgentStore.DEFAULT_SYSTEM }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun showText(title: String, text: String) {
        val tv = TextView(this).apply { this.text = text; setTextIsSelectable(true); setPadding(40, 24, 40, 24) }
        AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton(R.string.ok, null).show()
    }

    // ---------- attachments ----------

    private fun showAttachMenu() {
        val items = arrayOf("📷  Photo", "🎬  Video", "📕  PDF", "📄  File (text, code, JSON, CSV…)")
        AlertDialog.Builder(this).setTitle(R.string.agent_attach).setItems(items) { _, i ->
            val (type, req) = when (i) {
                0 -> "image/*" to REQ_IMAGE
                1 -> "video/*" to REQ_VIDEO
                2 -> "application/pdf" to REQ_PDF
                else -> "*/*" to REQ_FILE
            }
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); setType(type)
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, i != 1)
            }
            startActivityForResult(intent, req)
        }.show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris.add(cd.getItemAt(i).uri) }
        if (uris.isEmpty()) data.data?.let { uris.add(it) }
        setStatus("Reading attachment…")
        Thread {
            for (u in uris) {
                try {
                    val name = displayName(u)
                    val mime = contentResolver.getType(u) ?: ""
                    when {
                        requestCode == REQ_VIDEO || mime.startsWith("video/") -> {
                            val ex = Media.videoFrames(this, u, name)
                            ui.post { pendingMedia.add(Triple("🎬 $name", ex.note, ex.images)) }
                        }
                        requestCode == REQ_PDF || mime == "application/pdf" -> {
                            val ex = Media.pdfPages(this, u, name)
                            ui.post { pendingMedia.add(Triple("📕 $name", ex.note, ex.images)) }
                        }
                        requestCode == REQ_IMAGE || mime.startsWith("image/") -> {
                            val url = imageDataUrl(u)
                            ui.post { pendingImages.add(name to url) }
                        }
                        else -> {
                            val bytes = contentResolver.openInputStream(u)!!.use { it.readBytes() }
                            val text = String(bytes, Charsets.UTF_8)
                            val body = if (text.length > 60_000) text.take(60_000) + "\n…(truncated)" else text
                            ui.post { pendingFiles.add(name to body) }
                        }
                    }
                } catch (t: Throwable) {
                    ui.post { toast("Could not read file: ${t.message}") }
                }
            }
            ui.post { setStatus(null); showAttachments() }
        }.start()
    }

    private fun imageDataUrl(u: Uri): String {
        val src = contentResolver.openInputStream(u)!!.use { BitmapFactory.decodeStream(it) }
        val max = 1280
        val scale = minOf(1f, max.toFloat() / maxOf(src.width, src.height))
        val bmp = if (scale < 1f) Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true) else src
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun displayName(u: Uri): String {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return u.lastPathSegment ?: "file"
    }

    private fun showAttachments() {
        val names = pendingImages.map { "🖼 " + it.first } + pendingFiles.map { "📄 " + it.first } +
            pendingMedia.map { "${it.first} (${it.third.size} img)" }
        attachView.text = names.joinToString("   ") + "   ✕"
        attachView.visibility = if (names.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun clearAttachments() {
        pendingImages.clear(); pendingFiles.clear(); pendingMedia.clear(); showAttachments()
    }

    // ---------- artifacts ----------

    private fun artifactOf(m: ChatMessage): Pair<String, String>? {
        if (m.role != "tool" || !m.content.startsWith("artifact:")) return null
        val lines = m.content.lines()
        val path = lines[0].removePrefix("artifact:").trim()
        val title = lines.getOrNull(1)?.removePrefix("title:")?.trim().orEmpty().ifBlank { path }
        return path to title
    }

    private fun openArtifact(m: ChatMessage) {
        val (path, title) = artifactOf(m) ?: return
        openArtifactPath(path, title)
    }

    private fun openArtifactPath(path: String, title: String) {
        startActivity(Intent(this, ArtifactActivity::class.java).apply {
            putExtra(ArtifactActivity.EXTRA_PATH, path)
            putExtra(ArtifactActivity.EXTRA_TITLE, title)
        })
    }

    private fun showArtifacts() {
        val dir = java.io.File(store.workspace, "artifacts")
        val files = (dir.listFiles() ?: emptyArray()).filter { it.isFile }.sortedByDescending { it.lastModified() }
        if (files.isEmpty()) { toast("No artifacts yet"); return }
        AlertDialog.Builder(this).setTitle("Artifacts")
            .setItems(files.map { it.name }.toTypedArray()) { _, i -> openArtifactPath("artifacts/" + files[i].name, files[i].name) }
            .show()
    }

    // ---------- helpers ----------

    private fun codeBlocks(text: String): List<String> =
        Regex("```[^\\n]*\\n([\\s\\S]*?)```").findAll(text).map { it.groupValues[1].trimEnd() }.toList()

    private fun voiceSettings() {
        val pad = dp(20)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, dp(8), pad, dp(8)) }
        fun label(t: String) = TextView(this).apply {
            text = t; textSize = 11f; letterSpacing = 0.08f; setTextColor(getColor(R.color.text_muted)); setPadding(0, dp(12), 0, dp(4))
        }
        fun field(hint: String, value: String) = EditText(this).apply {
            this.hint = hint; setText(value); textSize = 14f; setSingleLine(true)
            setBackgroundResource(R.drawable.bg_input); setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextColor(getColor(R.color.text)); setHintTextColor(getColor(R.color.text_muted))
        }
        val modes = RadioGroup(this)
        val rbSystem = RadioButton(this).apply { id = View.generateViewId(); text = "Phone voice (installed TTS engines, offline-capable)"; setTextColor(getColor(R.color.text)) }
        val rbApi = RadioButton(this).apply { id = View.generateViewId(); text = "AI voice from my keys (OpenAI-compatible /audio/speech)"; setTextColor(getColor(R.color.text)) }
        val rbEdge = RadioButton(this).apply { id = View.generateViewId(); text = "Edge neural voices (free, online · Dilara / Farid for Persian)"; setTextColor(getColor(R.color.text)) }
        modes.addView(rbEdge); modes.addView(rbSystem); modes.addView(rbApi)
        form.addView(label("MODE")); form.addView(modes)

        val systemBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var engine = speaker.engine
        val engineBtn = Button(this).apply { text = "Engine: " + engine.ifBlank { "phone default" }; isAllCaps = false }
        engineBtn.setOnClickListener {
            speaker.engines { list ->
                if (list.isEmpty()) { toast("No TTS engine found"); return@engines }
                val all = listOf("" to "Phone default") + list
                AlertDialog.Builder(this).setTitle("TTS engine")
                    .setItems(all.map { if (it.first.isBlank()) it.second else "${it.second}\n${it.first}" }.toTypedArray()) { _, i ->
                        engine = all[i].first; engineBtn.text = "Engine: " + all[i].second
                    }.show()
            }
        }
        systemBox.addView(label("ENGINE")); systemBox.addView(engineBtn)
        systemBox.addView(TextView(this).apply {
            text = "Tip: install MultiTTS (Edge voices) or a local engine like Sherpa / RHVoice, then pick it here. For Persian choose a voice that supports fa."
            textSize = 12f; setTextColor(getColor(R.color.text_muted)); setPadding(0, dp(6), 0, 0)
        })
        systemBox.addView(Button(this).apply {
            text = "Open phone TTS settings"; isAllCaps = false
            setOnClickListener {
                try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                catch (_: Throwable) { toast("Not available on this phone") }
            }
        })
        form.addView(systemBox)

        val edgeBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var edgeFa = speaker.edgeVoiceFa
        var edgeOther = speaker.edgeVoiceOther
        var edgeVoices: List<EdgeTts.Voice>? = null
        fun short(v: String) = v.substringAfterLast('-').removeSuffix("Neural")
        val faBtn = Button(this).apply { isAllCaps = false; text = "Persian voice: " + short(edgeFa) }
        val otherBtn = Button(this).apply { isAllCaps = false; text = "Other languages: " + short(edgeOther) }
        fun pickEdge(persian: Boolean) {
            fun show(list: List<EdgeTts.Voice>) {
                val sorted = list.filter { !persian || it.locale.startsWith("fa") || it.name.contains("Multilingual") }
                    .sortedWith(compareBy({ !it.locale.startsWith("fa") }, { !it.name.contains("Multilingual") }, { it.locale }))
                AlertDialog.Builder(this).setTitle(if (persian) "Voice for Persian" else "Voice for other languages")
                    .setItems(sorted.map { "${short(it.name)} · ${it.gender} · ${it.locale}" }.toTypedArray()) { _, i ->
                        val v = sorted[i].name
                        if (persian) { edgeFa = v; faBtn.text = "Persian voice: " + short(v) }
                        else { edgeOther = v; otherBtn.text = "Other languages: " + short(v) }
                    }.show()
            }
            edgeVoices?.let { show(it); return }
            toast("Loading voices…")
            Thread {
                val r = try { EdgeTts.voices() } catch (t: Throwable) { ui.post { toast("Edge voices: ${t.message}") }; null }
                if (r != null) ui.post { edgeVoices = r; show(r) }
            }.start()
        }
        faBtn.setOnClickListener { pickEdge(true) }
        otherBtn.setOnClickListener { pickEdge(false) }
        edgeBox.addView(label("VOICES")); edgeBox.addView(faBtn); edgeBox.addView(otherBtn)
        edgeBox.addView(TextView(this).apply {
            text = "Persian text uses the Persian voice automatically. Microsoft's free read-aloud service: needs internet and may change."
            textSize = 12f; setTextColor(getColor(R.color.text_muted)); setPadding(0, dp(6), 0, 0)
        })
        form.addView(edgeBox)

        val apiBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var entryId = speaker.apiEntryId
        val keyBtn = Button(this).apply {
            isAllCaps = false
            text = "Key: " + (vault.find(entryId)?.let { "${it.provider} ${it.label}".trim() } ?: "choose…")
        }
        keyBtn.setOnClickListener {
            val entries = vault.entries
            if (entries.isEmpty()) { toast("Add a key first"); return@setOnClickListener }
            AlertDialog.Builder(this).setTitle("Voice API key")
                .setItems(entries.map { "${it.provider}  ${it.label}".trim() }.toTypedArray()) { _, i ->
                    entryId = entries[i].id; keyBtn.text = "Key: ${entries[i].provider} ${entries[i].label}".trim()
                }.show()
        }
        val model = field("Model, e.g. tts-1, gpt-4o-mini-tts", speaker.apiModel)
        val voice = field("Voice, e.g. alloy, nova, shimmer", speaker.apiVoice)
        apiBox.addView(label("KEY")); apiBox.addView(keyBtn)
        apiBox.addView(label("MODEL")); apiBox.addView(model)
        apiBox.addView(label("VOICE")); apiBox.addView(voice)
        form.addView(apiBox)

        val rateLabel = label("")
        val rate = SeekBar(this).apply { max = 20; progress = ((speaker.rate - 0.5f) * 10).toInt().coerceIn(0, 20) }
        fun rateText() { rateLabel.text = "SPEED · " + String.format("%.1fx", 0.5f + rate.progress / 10f) }
        rateText()
        rate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) = rateText()
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        form.addView(rateLabel); form.addView(rate)
        val auto = CheckBox(this).apply { text = "Read every new answer aloud"; isChecked = speaker.autoRead; setTextColor(getColor(R.color.text)) }
        form.addView(auto)

        fun show(id: Int) {
            edgeBox.visibility = if (id == rbEdge.id) View.VISIBLE else View.GONE
            systemBox.visibility = if (id == rbSystem.id) View.VISIBLE else View.GONE
            apiBox.visibility = if (id == rbApi.id) View.VISIBLE else View.GONE
        }
        val startId = when (speaker.mode) { "api" -> rbApi.id; "edge" -> rbEdge.id; else -> rbSystem.id }
        modes.setOnCheckedChangeListener { _, id -> show(id) }
        modes.check(startId)
        show(startId)

        fun apply() {
            speaker.mode = when (modes.checkedRadioButtonId) { rbApi.id -> "api"; rbEdge.id -> "edge"; else -> "system" }
            speaker.edgeVoiceFa = edgeFa
            speaker.edgeVoiceOther = edgeOther
            speaker.engine = engine
            speaker.apiEntryId = entryId
            speaker.apiModel = model.text.toString().trim().ifBlank { "tts-1" }
            speaker.apiVoice = voice.text.toString().trim().ifBlank { "alloy" }
            speaker.rate = 0.5f + rate.progress / 10f
            speaker.autoRead = auto.isChecked
        }
        val d = AlertDialog.Builder(this).setTitle("🔊  Voice")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton(R.string.save) { _, _ -> apply(); toast("Voice saved") }
            .setNeutralButton("Test", null)
            .setNegativeButton(R.string.cancel, null).show()
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            apply()
            val sample = if (Regex("[\\u0600-\\u06FF]").containsMatchIn(chat.messages.lastOrNull()?.content.orEmpty()))
                "سلام! این صدای ایجنت KeysBook است." else "Hi! This is the KeysBook agent speaking."
            speaker.speak(sample, vault)
        }
    }

    private fun messageActions(m: ChatMessage) {
        if (m.content.isBlank()) return
        val blocks = codeBlocks(m.content)
        val labels = mutableListOf("⧉  Copy all", "✎  Select text")
        if (blocks.size == 1) labels.add("⌨  Copy code block")
        if (blocks.size > 1) labels.add("⌨  Copy code blocks (${blocks.size})")
        labels.add("⤴  Share")
        AlertDialog.Builder(this).setItems(labels.toTypedArray()) { _, i ->
            when (labels[i].substring(0, 1)) {
                "⧉" -> copy(m.content)
                "✎" -> showText("Select text", m.content)
                "⌨" -> if (blocks.size == 1) copy(blocks[0]) else
                    AlertDialog.Builder(this).setTitle("Copy which block?")
                        .setItems(blocks.mapIndexed { n, b -> "${n + 1}. " + b.lineSequence().first().take(60) }.toTypedArray()) { _, k ->
                            copy(blocks[k])
                        }.setNeutralButton("All") { _, _ -> copy(blocks.joinToString("\n\n")) }.show()
                "⤴" -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_TEXT, m.content)
                }, "Share"))
            }
        }.show()
    }

    private fun copy(text: String) {
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("KeysBook Agent", text))
        toast("Copied")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private inner class MsgAdapter : BaseAdapter() {
        var items: List<ChatMessage> = emptyList()
        override fun getCount() = items.size
        override fun getItem(p: Int): Any = items[p]
        override fun getItemId(p: Int) = p.toLong()

        override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(this@AgentActivity).inflate(R.layout.item_msg, parent, false)
            val m = items[pos]
            val row = v.findViewById<LinearLayout>(R.id.row)
            val bubble = v.findViewById<LinearLayout>(R.id.bubble)
            val text = v.findViewById<TextView>(R.id.text)
            val tools = v.findViewById<TextView>(R.id.tools)
            val reasoning = v.findViewById<TextView>(R.id.reasoning)
            val image = v.findViewById<ImageView>(R.id.image)
            val lp = bubble.layoutParams as LinearLayout.LayoutParams

            reasoning.visibility = View.GONE
            tools.visibility = View.GONE
            image.visibility = View.GONE
            text.visibility = View.VISIBLE
            text.textSize = 15f
            bubble.setOnClickListener(null)
            bubble.isClickable = false
            val actions = v.findViewById<LinearLayout>(R.id.actions)
            actions.visibility = View.GONE
            (actions.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.START
            bubble.setOnLongClickListener { messageActions(m); true }
            text.setOnLongClickListener { messageActions(m); true }
            v.findViewById<TextView>(R.id.act_copy).setOnClickListener { copy(m.content) }
            val speak = v.findViewById<TextView>(R.id.act_speak)
            val isSpeaking = speaker.current != null && speaker.current === m.content
            speak.text = if (isSpeaking) "⏹ Stop" else "🔊 Listen"
            speak.visibility = if (m.role == "assistant") View.VISIBLE else View.GONE
            speak.setOnClickListener { if (isSpeaking) speaker.stop() else speaker.speak(m.content, vault) }
            v.findViewById<TextView>(R.id.act_select).setOnClickListener { showText("Select text", m.content) }
            v.findViewById<TextView>(R.id.act_more).setOnClickListener { messageActions(m) }
            val retry = v.findViewById<TextView>(R.id.act_retry)
            retry.visibility = if (m.role == "assistant" && pos == items.size - 1) View.VISIBLE else View.GONE
            retry.setOnClickListener { retryLast() }

            when (m.role) {
                "user" -> {
                    row.gravity = Gravity.END
                    lp.leftMargin = dp(48); lp.rightMargin = 0
                    bubble.setBackgroundResource(R.drawable.bg_bubble_user)
                    text.text = m.content
                    if (m.content.isNotBlank()) {
                        actions.visibility = View.VISIBLE
                        (actions.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.END
                    }
                    if (m.images.isNotEmpty()) {
                        image.visibility = View.VISIBLE
                        image.setImageBitmap(decodeThumb(m.images.first()))
                    }
                }
                "tool" -> {
                    row.gravity = Gravity.START
                    lp.leftMargin = dp(12); lp.rightMargin = dp(24)
                    bubble.setBackgroundResource(R.drawable.bg_bubble_tool)
                    text.textSize = 12f
                    val art = artifactOf(m)
                    if (art != null) {
                        text.textSize = 14f
                        text.text = "📦 ${art.second}\nTap to open"
                        text.setTextIsSelectable(false)
                        bubble.setOnClickListener { openArtifact(m) }
                    } else {
                        val body = m.content.let { if (it.length > 400) it.take(400) + "…" else it }
                        text.text = "↳ ${m.name}: $body"
                    }
                }
                else -> {
                    row.gravity = Gravity.START
                    lp.leftMargin = 0; lp.rightMargin = dp(24)
                    bubble.setBackgroundResource(R.drawable.bg_bubble_ai)
                    text.text = m.content.ifEmpty { if (m.toolCalls == null) "…" else "" }
                    if (m.content.isEmpty() && m.toolCalls != null) text.visibility = View.GONE
                    if (m.content.isNotBlank() && !(running && pos == items.lastIndex)) actions.visibility = View.VISIBLE
                    if (m.reasoning.isNotBlank()) {
                        reasoning.visibility = View.VISIBLE
                        reasoning.text = "💭 " + m.reasoning.trim().takeLast(400)
                    }
                    if (m.toolCalls != null) {
                        tools.visibility = View.VISIBLE
                        tools.text = AgentEngine.describeCalls(m.toolCalls)
                    }
                }
            }
            bubble.layoutParams = lp
            return v
        }

        private fun decodeThumb(dataUrl: String): Bitmap? = try {
            val b = Base64.decode(dataUrl.substringAfter(","), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = 4 })
        } catch (_: Throwable) { null }
    }

    companion object {
        const val EXTRA_PROJECT = "project_id"
        private const val REQ_IMAGE = 41
        private const val REQ_FILE = 42
        private const val REQ_VIDEO = 43
        private const val REQ_PDF = 44
    }
}
