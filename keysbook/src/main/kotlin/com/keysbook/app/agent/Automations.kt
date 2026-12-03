package com.keysbook.app.agent

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.keysbook.app.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * An automation: a trigger (every N minutes, daily at a time, or manual) and an
 * action (run an agent prompt, call a webhook, or watch a page for changes).
 */
data class Automation(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var icon: String = "⚡",
    var enabled: Boolean = true,
    var trigger: String = "interval",     // interval | daily | manual
    var everyMinutes: Int = 60,
    var dailyTime: String = "09:00",
    var action: String = "agent",          // agent | webhook | watch
    var prompt: String = "",
    var url: String = "",
    var method: String = "POST",
    var headers: String = "",              // JSON object text
    var body: String = "",
    var notify: Boolean = true,
    var forwardUrl: String = "",           // agent: also POST the result here
    var forwardTelegram: Boolean = false,  // agent: also send the result to Telegram
    var secret: String = "",               // Keystore-sealed JSON: key, model, connectors
    var lastRun: Long = 0,
    var lastResult: String = "",
    var lastHash: String = ""
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("icon", icon)
        .put("enabled", enabled).put("trigger", trigger).put("everyMinutes", everyMinutes)
        .put("dailyTime", dailyTime).put("action", action).put("prompt", prompt).put("url", url)
        .put("method", method).put("headers", headers).put("body", body).put("notify", notify)
        .put("forwardUrl", forwardUrl).put("forwardTelegram", forwardTelegram).put("secret", secret)
        .put("lastRun", lastRun).put("lastResult", lastResult).put("lastHash", lastHash)

    fun describeTrigger(): String = when (trigger) {
        "daily" -> "Daily at $dailyTime"
        "manual" -> "Manual"
        else -> if (everyMinutes % 60 == 0) "Every ${everyMinutes / 60} h" else "Every $everyMinutes min"
    }

    fun describeAction(): String = when (action) {
        "webhook" -> "Webhook · $method"
        "watch" -> "Watch page"
        else -> "Agent prompt"
    }

    companion object {
        fun fromJson(o: JSONObject) = Automation(
            o.optString("id"), o.optString("name"), o.optString("icon", "⚡"), o.optBoolean("enabled", true),
            o.optString("trigger", "interval"), o.optInt("everyMinutes", 60), o.optString("dailyTime", "09:00"),
            o.optString("action", "agent"), o.optString("prompt"), o.optString("url"), o.optString("method", "POST"),
            o.optString("headers"), o.optString("body"), o.optBoolean("notify", true), o.optString("forwardUrl"),
            o.optBoolean("forwardTelegram"), o.optString("secret"), o.optLong("lastRun"), o.optString("lastResult"),
            o.optString("lastHash")
        )
    }
}

/** Ready-made automations shown in the "+" gallery. */
object AutomationTemplates {
    val all: List<Automation> = listOf(
        Automation(name = "Webhook ping", icon = "🪝", trigger = "interval", everyMinutes = 60, action = "webhook",
            method = "POST", url = "https://example.com/webhook",
            headers = "{\"Content-Type\":\"application/json\"}",
            body = "{\"source\":\"KeysBook\",\"time\":\"{{time}}\"}"),
        Automation(name = "Morning AI brief", icon = "🌅", trigger = "daily", dailyTime = "09:00", action = "agent",
            prompt = "Give me a short morning brief: today's date, 3 top AI news headlines and one useful tip. Use fetch_url on news sites."),
        Automation(name = "BTC price check", icon = "₿", trigger = "interval", everyMinutes = 60, action = "agent",
            prompt = "Fetch https://api.coinbase.com/v2/prices/BTC-USD/spot and reply with one line: the BTC price and a one-word mood."),
        Automation(name = "Website watcher", icon = "👀", trigger = "interval", everyMinutes = 30, action = "watch",
            url = "https://github.com/qezawat-a/keysbook-termux/releases"),
        Automation(name = "Daily Telegram report", icon = "✈️", trigger = "daily", dailyTime = "20:00", action = "agent",
            forwardTelegram = true,
            prompt = "Write a 3-line end-of-day summary with the date and a motivational line."),
        Automation(name = "Server health check", icon = "🩺", trigger = "interval", everyMinutes = 15, action = "webhook",
            method = "GET", url = "https://example.com/health", notify = true)
    )

    fun copyOf(t: Automation) = Automation.fromJson(t.toJson().put("id", UUID.randomUUID().toString()))
}

class AutomationStore(private val context: Context) {
    private val file = File(context.filesDir, "agent/automations.json")
    private val logFile = File(context.filesDir, "agent/automation_log.json")

    @Synchronized fun all(): MutableList<Automation> = try {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { Automation.fromJson(arr.getJSONObject(it)) }.toMutableList()
    } catch (t: Throwable) { mutableListOf() }

    @Synchronized fun saveAll(list: List<Automation>) {
        file.parentFile?.mkdirs()
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        file.writeText(arr.toString())
    }

    @Synchronized fun upsert(a: Automation) {
        val l = all(); val i = l.indexOfFirst { it.id == a.id }
        if (i >= 0) l[i] = a else l.add(a)
        saveAll(l)
    }

    @Synchronized fun remove(id: String) = saveAll(all().filter { it.id != id })
    fun find(id: String) = all().firstOrNull { it.id == id }

    @Synchronized fun log(a: Automation, ok: Boolean, text: String) {
        val arr = try { JSONArray(logFile.readText()) } catch (_: Throwable) { JSONArray() }
        arr.put(JSONObject().put("id", a.id).put("name", a.name).put("time", System.currentTimeMillis())
            .put("ok", ok).put("text", text.take(4000)))
        val trimmed = JSONArray(); val from = maxOf(0, arr.length() - 200)
        for (i in from until arr.length()) trimmed.put(arr.get(i))
        logFile.parentFile?.mkdirs(); logFile.writeText(trimmed.toString())
    }

    @Synchronized fun history(id: String? = null): List<JSONObject> = try {
        val arr = JSONArray(logFile.readText())
        (0 until arr.length()).map { arr.getJSONObject(it) }.filter { id == null || it.optString("id") == id }.reversed()
    } catch (_: Throwable) { emptyList() }
}

/** Seals automation secrets with a hardware-backed Android Keystore key, so runs work while the vault is locked. */
object SecureBox {
    private const val ALIAS = "keysbook_automations"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }

    fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    fun open(sealed: String): String {
        val raw = Base64.decode(sealed, Base64.DEFAULT)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        return String(c.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
    }
}

/** Alarms for each enabled automation; the alarm hands off to a job that does the work. */
object AutomationScheduler {
    const val ACTION_FIRE = "com.keysbook.app.AUTOMATION_FIRE"
    const val EXTRA_ID = "automation_id"

    fun nextTime(a: Automation, now: Long = System.currentTimeMillis()): Long? = when (a.trigger) {
        "manual" -> null
        "daily" -> {
            val (h, m) = a.dailyTime.split(":").let { (it.getOrNull(0)?.toIntOrNull() ?: 9) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
            val c = Calendar.getInstance().apply {
                timeInMillis = now; set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            if (c.timeInMillis <= now + 5_000) c.add(Calendar.DAY_OF_YEAR, 1)
            c.timeInMillis
        }
        else -> {
            val every = maxOf(15, a.everyMinutes) * 60_000L
            val base = if (a.lastRun > 0) a.lastRun + every else now + every
            if (base <= now + 5_000) now + every else base
        }
    }

    private fun pending(context: Context, id: String): PendingIntent {
        val i = Intent(context, AutomationReceiver::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_ID, id)
        return PendingIntent.getBroadcast(context, id.hashCode(), i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun schedule(context: Context, a: Automation) {
        val am = context.getSystemService(AlarmManager::class.java)
        am.cancel(pending(context, a.id))
        if (!a.enabled) return
        val t = nextTime(a) ?: return
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pending(context, a.id))
    }

    fun cancel(context: Context, id: String) =
        context.getSystemService(AlarmManager::class.java).cancel(pending(context, id))

    fun scheduleAll(context: Context) = AutomationStore(context).all().forEach { schedule(context, it) }

    /** Runs now in a background job (network required). */
    fun runNow(context: Context, id: String) {
        val js = context.getSystemService(JobScheduler::class.java)
        val extras = PersistableBundle().apply { putString(EXTRA_ID, id) }
        js.schedule(JobInfo.Builder(0x4b00 + (id.hashCode() and 0xfff), ComponentName(context, AutomationJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setOverrideDeadline(60_000)
            .setExtras(extras).build())
    }
}

class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AutomationScheduler.ACTION_FIRE -> intent.getStringExtra(AutomationScheduler.EXTRA_ID)?.let { id ->
                AutomationScheduler.runNow(context, id)
                AutomationStore(context).find(id)?.let { AutomationScheduler.schedule(context, it.copy(lastRun = System.currentTimeMillis())) }
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> AutomationScheduler.scheduleAll(context)
        }
    }
}

class AutomationJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.extras.getString(AutomationScheduler.EXTRA_ID) ?: return false
        Thread {
            try { AutomationRunner.run(applicationContext, id) } catch (_: Throwable) {}
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = false
}

object AutomationRunner {
    private const val CHANNEL = "automations"

    fun run(context: Context, id: String): String {
        val store = AutomationStore(context)
        val a = store.find(id) ?: return "missing"
        var ok = true
        val result = try {
            when (a.action) {
                "webhook" -> webhook(a)
                "watch" -> watch(a)
                else -> agent(context, a)
            }
        } catch (t: Throwable) { ok = false; "❌ " + (t.message ?: t.javaClass.simpleName) }
        val fresh = store.find(id) ?: a
        fresh.lastRun = System.currentTimeMillis()
        fresh.lastResult = result.take(2000)
        if (a.action == "watch") fresh.lastHash = a.lastHash
        store.upsert(fresh)
        store.log(fresh, ok, result)
        val changed = a.action != "watch" || result.startsWith("🔔")
        if (a.notify && changed) notify(context, fresh, result)
        return result
    }

    private fun fill(s: String) = s.replace("{{time}}",
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))

    private fun webhook(a: Automation): String {
        val c = URL(fill(a.url)).openConnection() as HttpURLConnection
        val m = a.method.uppercase().ifBlank { "POST" }
        c.requestMethod = m; c.connectTimeout = 20_000; c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "KeysBook-Automation/1.0")
        if (a.headers.isNotBlank()) try {
            val h = JSONObject(a.headers); h.keys().forEach { c.setRequestProperty(it, h.optString(it)) }
        } catch (_: Throwable) {}
        if (m != "GET" && a.body.isNotEmpty()) {
            c.doOutput = true
            if (c.getRequestProperty("Content-Type") == null) c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(fill(a.body).toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val body = (if (code in 200..399) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..399) throw IllegalStateException("HTTP $code ${body.take(200)}")
        return "✅ HTTP $code\n${body.take(1500)}"
    }

    private fun watch(a: Automation): String {
        val c = URL(a.url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) KeysBook-Automation/1.0")
        val body = c.inputStream.bufferedReader().use { it.readText() }
        val text = body.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ").replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        val first = a.lastHash.isBlank()
        val changed = !first && hash != a.lastHash
        a.lastHash = hash
        return when {
            first -> "👀 Watching started (${text.length} chars)"
            changed -> "🔔 Page changed: ${a.url}"
            else -> "No change"
        }
    }

    private fun agent(context: Context, a: Automation): String {
        require(a.secret.isNotBlank()) { "No model saved for this automation. Edit it and pick a key." }
        val s = JSONObject(SecureBox.open(a.secret))
        val client = LlmClient(s.getString("provider"), s.getString("baseUrl"), s.getString("apiKey"))
        val agentStore = AgentStore(context)
        val skills = SkillStore(context)
        val tools = ToolBox(agentStore, skills)
        val conns = s.optJSONArray("connectors")?.let { arr ->
            (0 until arr.length()).map { Connector.fromJson(arr.getJSONObject(it)) }
        } ?: emptyList()
        val system = agentStore.systemPrompt + skills.promptIndex() + tools.addConnectors(conns) +
            "\n\nYou are running as a scheduled automation named \"${a.name}\". The user is not watching: " +
            "do the task, then give the final result in a short plain message."
        val chat = Chat(title = "⚡ ${a.name}")
        chat.messages.add(ChatMessage("user", a.prompt))
        AgentEngine(client, s.getString("model"), tools, true, system).run(chat, object : AgentEngine.Events {
            override fun onMessage(msg: ChatMessage) {}
            override fun onUpdate(msg: ChatMessage) {}
            override fun onStatus(text: String) {}
        })
        val out = chat.messages.lastOrNull { it.role == "assistant" && it.content.isNotBlank() }?.content?.trim()
            ?: "(no answer)"
        if (a.forwardUrl.isNotBlank()) try {
            webhook(a.copy(url = a.forwardUrl, method = "POST", headers = "",
                body = JSONObject().put("automation", a.name).put("text", out).toString()))
        } catch (_: Throwable) {}
        if (a.forwardTelegram) conns.firstOrNull { it.id == "telegram" }?.let { tg ->
            if (tg.extra.isNotBlank()) try {
                ConnectorHttp.request(tg, "POST", "/sendMessage",
                    JSONObject().put("chat_id", tg.extra).put("text", "⚡ ${a.name}\n\n$out").toString())
            } catch (_: Throwable) {}
        }
        return out
    }

    fun notify(context: Context, a: Automation, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Automations", NotificationManager.IMPORTANCE_DEFAULT))
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pi = PendingIntent.getActivity(context, 7, open, PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("${a.icon} ${a.name}")
            .setContentText(text.lineSequence().firstOrNull()?.take(120) ?: "")
            .setStyle(Notification.BigTextStyle().bigText(text.take(3000)))
            .setContentIntent(pi).setAutoCancel(true).build()
        try { nm.notify(a.id.hashCode(), n) } catch (_: SecurityException) {}
    }

    /** Snapshot of the model key and connectors, sealed for background runs. */
    fun sealSecret(provider: String, baseUrl: String, apiKey: String, model: String, connectors: List<Connector>): String {
        val arr = JSONArray(); connectors.filter { it.enabled && it.token.isNotBlank() }.forEach { arr.put(it.toJson()) }
        return SecureBox.seal(JSONObject().put("provider", provider).put("baseUrl", baseUrl)
            .put("apiKey", apiKey).put("model", model).put("connectors", arr).toString())
    }

    fun secretModel(sealed: String): String = try { JSONObject(SecureBox.open(sealed)).optString("model") } catch (_: Throwable) { "" }
}
