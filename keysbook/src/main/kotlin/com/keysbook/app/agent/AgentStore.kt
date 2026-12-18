package com.keysbook.app.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One message in a chat, stored in the OpenAI chat shape. */
data class ChatMessage(
    val role: String,                       // system | user | assistant | tool
    var content: String = "",
    val images: List<String> = emptyList(), // data: URLs for vision models
    var toolCalls: JSONArray? = null,       // assistant tool calls
    val toolCallId: String? = null,         // tool result -> call id
    val name: String? = null,               // tool name for tool results
    var reasoning: String = ""              // thinking text, shown but never sent back
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("role", role)
        put("content", content)
        if (images.isNotEmpty()) put("images", JSONArray(images))
        toolCalls?.let { put("tool_calls", it) }
        toolCallId?.let { put("tool_call_id", it) }
        name?.let { put("name", it) }
        if (reasoning.isNotEmpty()) put("reasoning", reasoning)
    }

    companion object {
        fun fromJson(o: JSONObject): ChatMessage {
            val imgs = o.optJSONArray("images")
            return ChatMessage(
                role = o.optString("role"),
                content = o.optString("content"),
                images = if (imgs == null) emptyList() else (0 until imgs.length()).map { imgs.optString(it) },
                toolCalls = o.optJSONArray("tool_calls"),
                toolCallId = o.optString("tool_call_id").ifBlank { null },
                name = o.optString("name").ifBlank { null },
                reasoning = o.optString("reasoning")
            )
        }
    }
}

class Chat(
    val id: String = UUID.randomUUID().toString(),
    var title: String = "New chat",
    var updated: Long = System.currentTimeMillis(),
    messages: List<ChatMessage> = emptyList()
) {
    /** Copy-on-write: the agent thread appends while the UI thread renders. */
    val messages: MutableList<ChatMessage> = java.util.concurrent.CopyOnWriteArrayList(messages)
}

/**
 * Chats and agent settings. Chats live as plain JSON under filesDir/agent/chats;
 * they never contain API keys (keys stay in the encrypted vault).
 */
class AgentStore(context: Context) {
    private val dir = File(context.filesDir, "agent/chats").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("agent", Context.MODE_PRIVATE)
    val memoryFile = File(context.filesDir, "agent/memory.md")
    val workspace = File(context.filesDir, "agent/workspace").apply { mkdirs() }

    var entryId: String
        get() = prefs.getString("entry_id", "") ?: ""
        set(v) = prefs.edit().putString("entry_id", v).apply()

    var model: String
        get() = prefs.getString("model", "") ?: ""
        set(v) = prefs.edit().putString("model", v).apply()

    /** Thinking level sent as reasoning_effort: off | low | medium | high. */
    var thinking: String
        get() = prefs.getString("thinking", "off") ?: "off"
        set(v) = prefs.edit().putString("thinking", v).apply()

    var toolsEnabled: Boolean
        get() = prefs.getBoolean("tools", true)
        set(v) = prefs.edit().putBoolean("tools", v).apply()

    var systemPrompt: String
        get() = prefs.getString("system", DEFAULT_SYSTEM) ?: DEFAULT_SYSTEM
        set(v) = prefs.edit().putString("system", v).apply()

    var lastChatId: String
        get() = prefs.getString("last_chat", "") ?: ""
        set(v) = prefs.edit().putString("last_chat", v).apply()

    fun save(chat: Chat) {
        chat.updated = System.currentTimeMillis()
        val arr = JSONArray()
        chat.messages.forEach { arr.put(it.toJson()) }
        val o = JSONObject().apply {
            put("id", chat.id)
            put("title", chat.title)
            put("updated", chat.updated)
            put("messages", arr)
        }
        File(dir, "${chat.id}.json").writeText(o.toString())
        lastChatId = chat.id
    }

    fun load(id: String): Chat? = try {
        val f = File(dir, "$id.json")
        if (!f.exists()) null else {
            val o = JSONObject(f.readText())
            val arr = o.optJSONArray("messages") ?: JSONArray()
            Chat(
                id = o.optString("id"),
                title = o.optString("title", "Chat"),
                updated = o.optLong("updated"),
                messages = (0 until arr.length()).map { ChatMessage.fromJson(arr.getJSONObject(it)) }
            )
        }
    } catch (t: Throwable) { null }

    /** Newest first; only id, title and time are read. */
    fun list(): List<Chat> = (dir.listFiles() ?: emptyArray())
        .filter { it.name.endsWith(".json") }
        .mapNotNull { f ->
            try {
                val o = JSONObject(f.readText())
                Chat(o.optString("id"), o.optString("title", "Chat"), o.optLong("updated"))
            } catch (t: Throwable) { null }
        }
        .sortedByDescending { it.updated }

    fun delete(id: String) { File(dir, "$id.json").delete() }

    companion object {
        const val DEFAULT_SYSTEM =
            "You are KeysBook Agent, a capable AI agent running inside the user's Android app. " +
            "Think step by step, use the available tools whenever they help (fetch web pages, call APIs, " +
            "read and write files in your workspace, keep long-term memory), and verify results before answering. " +
            "Answer in the user's language. Be concise and concrete."
    }
}
