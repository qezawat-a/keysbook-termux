package com.keysbook.app.agent

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/** An AI or messaging app installed on this phone that KeysBook can hand work to. */
data class PhoneApp(val id: String, val name: String, val icon: String, val pkg: String, val blurb: String)

/**
 * App-to-app connectors. Android lets one app open another and hand it text or files
 * (share), but never read the other app's chats or answers. So these connect only when
 * the app is installed, and work one way: KeysBook -> the app, where the user sees the result.
 */
object PhoneApps {
    val all = listOf(
        PhoneApp("claude_app", "Claude app", "✳️", "com.anthropic.claude", "Send prompts and text to your Claude app"),
        PhoneApp("chatgpt_app", "ChatGPT app", "🤖", "com.openai.chatgpt", "Send prompts to your ChatGPT app"),
        PhoneApp("gemini_app", "Gemini app", "✨", "com.google.android.apps.bard", "Send prompts to your Gemini app"),
        PhoneApp("perplexity_app", "Perplexity app", "🔎", "ai.perplexity.app.android", "Send questions to Perplexity"),
        PhoneApp("telegram_app", "Telegram app", "✈️", "org.telegram.messenger", "Share text to a Telegram chat"),
        PhoneApp("termux_app", "Termux", "⌨️", "com.termux", "Open Termux")
    )

    fun find(id: String) = all.firstOrNull { it.id == id }

    fun installed(context: Context, app: PhoneApp): Boolean = try {
        context.packageManager.getPackageInfo(app.pkg, 0); true
    } catch (_: PackageManager.NameNotFoundException) { false }

    private fun prefs(context: Context) = context.getSharedPreferences("phone_apps", Context.MODE_PRIVATE)
    fun enabled(context: Context, app: PhoneApp) = prefs(context).getBoolean(app.id, false)
    fun setEnabled(context: Context, app: PhoneApp, on: Boolean) = prefs(context).edit().putBoolean(app.id, on).apply()

    fun open(context: Context, app: PhoneApp): Boolean {
        val i = context.packageManager.getLaunchIntentForPackage(app.pkg) ?: return false
        context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true
    }

    /** Opens the app with [text] ready to send (its share screen). */
    fun share(context: Context, app: PhoneApp, text: String): Boolean {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            .setPackage(app.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { context.startActivity(i); true } catch (_: ActivityNotFoundException) { open(context, app) }
    }

    fun store(context: Context, app: PhoneApp) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${app.pkg}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { context.startActivity(market) } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=${app.pkg}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

/** Adds the send_to_app tool for apps the user enabled that are installed. */
fun ToolBox.addPhoneApps(context: Context): String {
    val ready = PhoneApps.all.filter { PhoneApps.enabled(context, it) && PhoneApps.installed(context, it) }
    if (ready.isEmpty()) return ""
    val app = context.applicationContext
    tools.add(Tool("send_to_app",
        "Open one of the user's installed phone apps and hand it text (a prompt, a message). " +
            "One way only: the app's answer does not come back to you; the user continues there. " +
            "Apps: " + ready.joinToString(", ") { it.id },
        ToolBox.obj("app" to ToolBox.str("App id: " + ready.joinToString(" | ") { it.id }),
            "text" to ToolBox.str("Text to hand over")))
    { a ->
        val p = ready.firstOrNull { it.id == a.optString("app") }
        if (p == null) "error: app not enabled or not installed" else {
            val text = a.optString("text")
            var ok = false
            val latch = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                ok = try { PhoneApps.share(app, p, text) } catch (_: Throwable) { false }
                latch.countDown()
            }
            latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
            if (ok) "opened ${p.name} with the text; the user continues there" else "error: could not open ${p.name}"
        }
    })
    val termux = ready.any { it.id == "termux_app" }
    if (termux) tools.add(Tool("termux_run",
        "Run a shell command in the user's Termux (bash, Termux packages, npm, python, git, pkg). Returns stdout, stderr and exit code. " +
            "Non-interactive only: add -y flags; no prompts. Long installs: raise timeout_sec.",
        ToolBox.obj("command" to ToolBox.str("Bash command, e.g. npm install -g some-package"),
            "workdir" to ToolBox.str("Optional working directory (default Termux home)"),
            "timeout_sec" to ToolBox.str("Optional seconds to wait, default 180, max 900")))
    { a ->
        val t = a.optString("timeout_sec").toLongOrNull()?.coerceIn(5, 900) ?: 180
        TermuxRunner.run(app, a.optString("command"), a.optString("workdir"), t)
    })
    return "\n\n## Apps on this phone\n" + ready.joinToString("\n") { "- ${it.name} (${it.id})" } +
        "\nUse send_to_app when the user asks to send something to one of these apps." +
        (if (termux) "\nYou HAVE a terminal: use termux_run to run shell commands in Termux yourself (installs, scripts, git, npm). Never tell the user you lack terminal access." else "")
}

/** Runs shell commands inside Termux (RUN_COMMAND) and returns stdout, stderr and exit code. */
object TermuxRunner {
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val HOME = "/data/data/com.termux/files/home"
    private const val BASH = "/data/data/com.termux/files/usr/bin/bash"
    private val counter = java.util.concurrent.atomic.AtomicInteger(1)

    fun granted(c: android.content.Context) =
        c.checkSelfPermission(PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun run(context: android.content.Context, command: String, workdir: String?, timeoutSec: Long): String {
        val c = context.applicationContext
        if (!granted(c)) return "error: KeysBook lacks the 'Run commands in Termux environment' permission. " +
            "Tell the user: open the Agent screen once to allow it, or Android Settings > Apps > KeysBook > Permissions > Additional permissions."
        val n = counter.getAndIncrement()
        val action = "com.keysbook.app.TERMUX_RESULT_$n"
        val latch = java.util.concurrent.CountDownLatch(1)
        var result: android.os.Bundle? = null
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: android.content.Context, intent: android.content.Intent) {
                result = intent.getBundleExtra("result"); latch.countDown()
            }
        }
        val filter = android.content.IntentFilter(action)
        if (android.os.Build.VERSION.SDK_INT >= 33) c.registerReceiver(receiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
        else c.registerReceiver(receiver, filter)
        try {
            val back = android.content.Intent(action).setPackage(c.packageName)
            val flags = android.app.PendingIntent.FLAG_ONE_SHOT or
                (if (android.os.Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0)
            val pi = android.app.PendingIntent.getBroadcast(c, n, back, flags)
            val i = android.content.Intent("com.termux.RUN_COMMAND")
                .setClassName("com.termux", "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", BASH)
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", workdir?.takeIf { it.isNotBlank() } ?: HOME)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
            try { c.startService(i) } catch (_: IllegalStateException) { c.startForegroundService(i) }
            if (!latch.await(timeoutSec, java.util.concurrent.TimeUnit.SECONDS))
                return "error: no result from Termux after ${timeoutSec}s (still running, or Termux blocked it). " +
                    "If this keeps happening: in Termux run  echo allow-external-apps=true >> ~/.termux/termux.properties  then termux-reload-settings"
            val r = result ?: return "error: Termux returned no result"
            val err = r.getInt("err", -1)
            val errmsg = r.getString("errmsg").orEmpty()
            val out = r.getString("stdout").orEmpty()
            val se = r.getString("stderr").orEmpty()
            val code = r.getInt("exitCode", -1)
            if (err > 0 && out.isEmpty() && se.isEmpty()) return "error: Termux: $errmsg"
            fun cut(s: String) = if (s.length > 12000) s.take(4000) + "\n…[cut]…\n" + s.takeLast(8000) else s
            return "exit code: $code\n--- stdout ---\n${cut(out)}" + (if (se.isNotBlank()) "\n--- stderr ---\n${cut(se)}" else "")
        } catch (t: Throwable) {
            return "error: ${t.message}. Is Termux installed from F-Droid/GitHub and allow-external-apps=true set?"
        } finally {
            try { c.unregisterReceiver(receiver) } catch (_: Throwable) {}
        }
    }
}
