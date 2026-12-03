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
    return "\n\n## Apps on this phone\n" + ready.joinToString("\n") { "- ${it.name} (${it.id})" } +
        "\nUse send_to_app when the user asks to send something to one of these apps."
}
