package com.keysbook.app.agent

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.keysbook.app.Vault
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Reads agent answers aloud.
 *  - "system": any TTS engine installed on the phone (Google, Samsung, MultiTTS with
 *    Edge voices, Sherpa/RHVoice local models, ...). Works offline when the engine does.
 *  - "edge": Microsoft Edge neural voices (Dilara / Farid for Persian), free, online.
 *  - "api": an OpenAI-compatible /audio/speech endpoint using a key from the vault.
 */
class Speaker(private val context: Context, private val onState: (Boolean) -> Unit) {

    private val prefs = context.getSharedPreferences("tts", Context.MODE_PRIVATE)
    private val ui = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsEngine: String? = null
    private var player: MediaPlayer? = null
    private var pending: (() -> Unit)? = null
    @Volatile private var generation = 0

    /** The text currently being read, so the UI can show a Stop button for it. */
    var current: String? = null
        private set

    var mode: String
        get() = prefs.getString("mode", "system") ?: "system"
        set(v) = prefs.edit().putString("mode", v).apply()
    var engine: String
        get() = prefs.getString("engine", "") ?: ""
        set(v) = prefs.edit().putString("engine", v).apply()
    var rate: Float
        get() = prefs.getFloat("rate", 1.0f)
        set(v) = prefs.edit().putFloat("rate", v).apply()
    var autoRead: Boolean
        get() = prefs.getBoolean("auto", false)
        set(v) = prefs.edit().putBoolean("auto", v).apply()
    var apiEntryId: String
        get() = prefs.getString("api_entry", "") ?: ""
        set(v) = prefs.edit().putString("api_entry", v).apply()
    var apiModel: String
        get() = prefs.getString("api_model", "tts-1") ?: "tts-1"
        set(v) = prefs.edit().putString("api_model", v).apply()
    var edgeVoiceFa: String
        get() = prefs.getString("edge_fa", "fa-IR-DilaraNeural") ?: "fa-IR-DilaraNeural"
        set(v) = prefs.edit().putString("edge_fa", v).apply()
    var edgeVoiceOther: String
        get() = prefs.getString("edge_other", "en-US-AvaMultilingualNeural") ?: "en-US-AvaMultilingualNeural"
        set(v) = prefs.edit().putString("edge_other", v).apply()
    var apiVoice: String
        get() = prefs.getString("api_voice", "alloy") ?: "alloy"
        set(v) = prefs.edit().putString("api_voice", v).apply()

    // ---------- system engine ----------

    private fun withTts(block: (TextToSpeech) -> Unit) {
        val want = engine.ifBlank { null }
        val t = tts
        if (t != null && ttsEngine == want) {
            if (ttsReady) block(t) else pending = { block(t) }
            return
        }
        try { tts?.shutdown() } catch (_: Throwable) {}
        ttsReady = false
        ttsEngine = want
        pending = null
        var created: TextToSpeech? = null
        val listener = TextToSpeech.OnInitListener { status ->
            ui.post {
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    created?.setOnUtteranceProgressListener(progress)
                    pending?.invoke(); pending = null
                } else {
                    error("The phone TTS engine did not start")
                }
            }
        }
        created = if (want == null) TextToSpeech(context, listener) else TextToSpeech(context, listener, want)
        tts = created
        val made = created
        pending = { block(made) }
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String?) {}
        override fun onDone(id: String?) { if (id?.endsWith(":last") == true) ui.post { finished() } }
        @Deprecated("old API") override fun onError(id: String?) { ui.post { finished() } }
        override fun onError(id: String?, code: Int) { ui.post { error("TTS error $code"); finished() } }
    }

    /** Installed engines as (package, label). */
    fun engines(onResult: (List<Pair<String, String>>) -> Unit) {
        var probe: TextToSpeech? = null
        probe = TextToSpeech(context) { _ ->
            ui.post {
                val list = probe?.engines?.map { it.name to it.label } ?: emptyList()
                try { probe?.shutdown() } catch (_: Throwable) {}
                onResult(list)
            }
        }
    }

    private fun speakSystem(text: String, gen: Int) = withTts { t ->
        if (gen != generation) return@withTts
        val lang = if (isPersian(text)) Locale("fa", "IR") else Locale.getDefault()
        val res = t.setLanguage(lang)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (lang.language == "fa") error("This TTS engine has no Persian voice. Pick another engine in Voice settings.")
        }
        t.setSpeechRate(rate)
        val parts = chunks(text, minOf(TextToSpeech.getMaxSpeechInputLength(), 3000))
        parts.forEachIndexed { i, p ->
            val id = "u$gen-$i" + if (i == parts.lastIndex) ":last" else ""
            t.speak(p, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
        }
    }

    // ---------- API engine ----------

    private fun speakApi(text: String, entry: Vault.Entry, gen: Int) {
        Thread {
            val files = mutableListOf<File>()
            try {
                chunks(text, 3800).forEachIndexed { i, part ->
                    if (gen != generation) return@Thread
                    val url = entry.baseUrl.trimEnd('/') + "/audio/speech"
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.requestMethod = "POST"; c.doOutput = true
                    c.connectTimeout = 20_000; c.readTimeout = 120_000
                    c.setRequestProperty("Content-Type", "application/json")
                    c.setRequestProperty("Authorization", "Bearer ${entry.apiKey}")
                    val body = JSONObject().put("model", apiModel).put("input", part)
                        .put("voice", apiVoice).put("response_format", "mp3")
                    if (rate != 1.0f) body.put("speed", rate.toDouble())
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                    val code = c.responseCode
                    if (code !in 200..299) {
                        val err = c.errorStream?.bufferedReader()?.readText().orEmpty()
                        throw RuntimeException("HTTP $code ${err.take(200)}")
                    }
                    val f = File(context.cacheDir, "tts_${gen}_$i.mp3")
                    c.inputStream.use { inp -> f.outputStream().use { inp.copyTo(it) } }
                    files.add(f)
                }
                ui.post { if (gen == generation) playFiles(files, 0, gen) }
            } catch (t: Throwable) {
                ui.post { if (gen == generation) { error("Voice API: ${t.message}"); finished() } }
            }
        }.start()
    }

    // ---------- Edge engine ----------

    private val edgeFiles = java.util.Collections.synchronizedList(mutableListOf<File>())
    @Volatile private var edgeDone = false

    private fun speakEdge(text: String, gen: Int) {
        edgeFiles.clear(); edgeDone = false
        val persian = isPersian(text)
        val voice = if (persian) edgeVoiceFa else edgeVoiceOther
        val pct = ((rate - 1f) * 100).toInt()
        Thread {
            try {
                // Small first piece so playback starts fast; the rest follows while it plays.
                val first = chunks(text, 300).first()
                val parts = listOf(first) + chunks(text.substring(first.length).trim(), 2500).filter { it.isNotBlank() }
                parts.forEachIndexed { i, part ->
                    if (gen != generation) return@Thread
                    val f = File(context.cacheDir, "edge_${gen}_$i.mp3")
                    f.outputStream().use { EdgeTts.synth(part, voice, pct, it) { gen != generation } }
                    edgeFiles.add(f)
                    if (i == 0) ui.post { if (gen == generation) playEdge(0, gen) }
                }
            } catch (t: Throwable) {
                ui.post { if (gen == generation && edgeFiles.isEmpty()) { error("Edge voice: ${t.message}"); finished() } }
            } finally { edgeDone = true }
        }.start()
    }

    private fun playEdge(i: Int, gen: Int) {
        if (gen != generation) return
        if (i >= edgeFiles.size) {
            if (edgeDone) { edgeFiles.forEach { it.delete() }; finished() }
            else ui.postDelayed({ playEdge(i, gen) }, 150)
            return
        }
        player?.release()
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            setDataSource(edgeFiles[i].absolutePath)
            setOnCompletionListener { playEdge(i + 1, gen) }
            setOnErrorListener { _, w, _ -> error("Playback error $w"); finished(); true }
            prepare(); start()
        }
    }

    private fun playFiles(files: List<File>, i: Int, gen: Int) {
        if (gen != generation) return
        if (i >= files.size) { files.forEach { it.delete() }; finished(); return }
        player?.release()
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            setDataSource(files[i].absolutePath)
            setOnCompletionListener { playFiles(files, i + 1, gen) }
            setOnErrorListener { _, w, _ -> error("Playback error $w"); finished(); true }
            prepare(); start()
        }
    }

    // ---------- public ----------

    fun speak(raw: String, vault: Vault) {
        stop()
        val text = clean(raw)
        if (text.isBlank()) return
        val gen = ++generation
        current = raw
        onState(true)
        if (mode == "edge") {
            speakEdge(text, gen)
        } else if (mode == "api") {
            val entry = vault.find(apiEntryId)
            if (entry == null) { error("Pick a key for the voice API in Voice settings"); finished(); return }
            speakApi(text, entry, gen)
        } else {
            speakSystem(text, gen)
        }
    }

    fun stop() {
        generation++
        try { tts?.stop() } catch (_: Throwable) {}
        try { player?.stop() } catch (_: Throwable) {}
        player?.release(); player = null
        if (current != null) { current = null; onState(false) }
    }

    fun shutdown() {
        stop()
        try { tts?.shutdown() } catch (_: Throwable) {}
        tts = null
    }

    private fun finished() {
        if (current != null) { current = null; onState(false) }
    }

    var onError: ((String) -> Unit)? = null
    private fun error(msg: String) { onError?.invoke(msg) }

    companion object {
        fun isPersian(s: String) = Regex("[\\u0600-\\u06FF]").containsMatchIn(s)

        /** Markdown and code are noise when read aloud. */
        fun clean(s: String): String = s
            .replace(Regex("```[\\s\\S]*?```"), " (code) ")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
            .replace(Regex("https?://\\S+"), " link ")
            .replace(Regex("(?m)^\\s{0,3}(#{1,6}|>|[-*+]|\\d+\\.)\\s+"), "")
            .replace(Regex("[*_~|#]+"), "")
            .replace(Regex("[ \\t]+"), " ")
            .trim()

        fun chunks(s: String, max: Int): List<String> {
            if (s.length <= max) return listOf(s)
            val out = mutableListOf<String>()
            val sb = StringBuilder()
            s.split(Regex("(?<=[.!?؟。\\n])")).forEach { sent ->
                if (sb.length + sent.length > max && sb.isNotEmpty()) { out.add(sb.toString()); sb.clear() }
                if (sent.length > max) sent.chunked(max).forEach { out.add(it) } else sb.append(sent)
            }
            if (sb.isNotBlank()) out.add(sb.toString())
            return out
        }
    }
}
