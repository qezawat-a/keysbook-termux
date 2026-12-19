package com.keysbook.app.agent

import com.keysbook.app.Providers
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Streaming chat client for OpenAI-compatible /chat/completions endpoints
 * (NVIDIA NIM, OpenRouter, Groq, DeepSeek, Together, ...), with tool calling.
 */
class LlmClient(
    private val provider: String,
    private val baseUrl: String,
    private val apiKey: String
) {
    interface Listener {
        fun onText(delta: String)
        fun onReasoning(delta: String)
    }

    class Reply(
        val text: String,
        val reasoning: String,
        val toolCalls: JSONArray?,   // OpenAI tool_calls array, or null
        val finishReason: String
    )

    class HttpError(val code: Int, val body: String) : Exception("HTTP $code: ${body.take(300)}")

    @Volatile private var conn: HttpURLConnection? = null
    @Volatile var cancelled = false
        private set

    fun cancel() {
        cancelled = true
        try { conn?.disconnect() } catch (_: Throwable) {}
    }

    /** Output token cap sent to the model; dropped for good if the provider rejects it. */
    @Volatile private var maxTokens: Int? = 16384

    /** reasoning_effort (low | medium | high); null = not sent. Dropped if the provider rejects it. */
    @Volatile var reasoningEffort: String? = null

    fun chat(model: String, messages: List<ChatMessage>, tools: JSONArray?, listener: Listener): Reply {
        try {
            return chatOnce(model, messages, tools, listener)
        } catch (e: HttpError) {
            val b = e.body.lowercase()
            if (reasoningEffort != null && e.code in 400..422 && (b.contains("reasoning") || b.contains("unrecognized") ||
                    b.contains("unknown") || b.contains("extra") || b.contains("not permitted") || b.contains("unsupported"))) {
                reasoningEffort = null
                return chat(model, messages, tools, listener)
            }
            if (maxTokens != null && e.code in 400..422 &&
                (b.contains("max_tokens") || b.contains("max_completion") || b.contains("maximum context") ||
                    b.contains("context length") || b.contains("too large"))) {
                maxTokens = if (maxTokens!! > 4096) 4096 else null
                return chat(model, messages, tools, listener)
            }
            throw e
        }
    }

    private fun chatOnce(model: String, messages: List<ChatMessage>, tools: JSONArray?, listener: Listener): Reply {
        cancelled = false
        val body = JSONObject().apply {
            put("model", model)
            put("stream", true)
            maxTokens?.let { put("max_tokens", it) }
            reasoningEffort?.let { put("reasoning_effort", it) }
            put("messages", toWire(messages))
            if (tools != null && tools.length() > 0) {
                put("tools", tools)
                put("tool_choice", "auto")
            }
        }
        val url = baseUrl.trimEnd('/') + "/chat/completions"
        val c = URL(url).openConnection() as HttpURLConnection
        conn = c
        c.requestMethod = "POST"
        c.connectTimeout = 30_000
        c.readTimeout = 180_000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "text/event-stream")
        if (apiKey.isNotBlank()) {
            if (Providers.isAnthropic(provider)) {
                c.setRequestProperty("x-api-key", apiKey)
                c.setRequestProperty("anthropic-version", "2023-06-01")
            } else {
                c.setRequestProperty("Authorization", "Bearer $apiKey")
            }
        }
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        if (code !in 200..299) {
            val err = c.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            throw HttpError(code, err)
        }

        val text = StringBuilder()
        val reasoning = StringBuilder()
        val calls = sortedMapOf<Int, JSONObject>()
        var finish = ""
        val contentType = c.contentType ?: ""

        BufferedReader(c.inputStream.reader(Charsets.UTF_8)).use { reader ->
            if (!contentType.contains("event-stream")) {
                // Some gateways ignore stream=true and answer with one JSON body.
                val o = JSONObject(reader.readText())
                val choice = o.optJSONArray("choices")?.optJSONObject(0)
                val msg = choice?.optJSONObject("message") ?: JSONObject()
                val t = msg.optString("content").let { if (it == "null") "" else it }
                text.append(t); if (t.isNotEmpty()) listener.onText(t)
                finish = choice?.optString("finish_reason") ?: ""
                val tc = msg.optJSONArray("tool_calls")
                return Reply(text.toString(), "", if (tc != null && tc.length() > 0) tc else null, finish)
            }
            var sawEnd = false
            while (!cancelled) {
                val line = try { reader.readLine() } catch (t: java.io.IOException) {
                    if (cancelled) null else { finish = finish.ifBlank { "interrupted" }; null }
                } ?: break
                if (!line.startsWith("data:")) continue
                val data = line.substring(5).trim()
                if (data == "[DONE]") { sawEnd = true; break }
                if (data.isEmpty()) continue
                val o = try { JSONObject(data) } catch (_: Throwable) { continue }
                o.optJSONObject("error")?.let { throw HttpError(500, it.toString()) }
                val choice = o.optJSONArray("choices")?.optJSONObject(0) ?: continue
                choice.optString("finish_reason").takeIf { it.isNotBlank() && it != "null" }?.let { finish = it; sawEnd = true }
                val delta = choice.optJSONObject("delta") ?: continue

                val r = delta.optString("reasoning_content").ifEmpty { delta.optString("reasoning") }
                if (r.isNotEmpty() && r != "null") { reasoning.append(r); listener.onReasoning(r) }

                val t = delta.optString("content")
                if (t.isNotEmpty() && t != "null") { text.append(t); listener.onText(t) }

                delta.optJSONArray("tool_calls")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val d = arr.optJSONObject(i) ?: continue
                        val idx = d.optInt("index", i)
                        val acc = calls.getOrPut(idx) {
                            JSONObject().put("type", "function")
                                .put("function", JSONObject().put("name", "").put("arguments", ""))
                        }
                        d.optString("id").takeIf { it.isNotBlank() && it != "null" }?.let { acc.put("id", it) }
                        d.optJSONObject("function")?.let { f ->
                            val fn = acc.getJSONObject("function")
                            val n = f.optString("name")
                            if (n.isNotEmpty() && n != "null") fn.put("name", fn.optString("name") + n)
                            val a = f.optString("arguments")
                            if (a.isNotEmpty() && a != "null") fn.put("arguments", fn.optString("arguments") + a)
                        }
                    }
                }
            }
            if (!sawEnd && !cancelled && finish.isBlank()) finish = "interrupted"
        }
        conn = null
        val tc = JSONArray()
        calls.values.forEachIndexed { i, o ->
            if (!o.has("id")) o.put("id", "call_$i")
            tc.put(o)
        }
        return Reply(text.toString(), reasoning.toString(), if (tc.length() > 0) tc else null, finish)
    }

    private fun toWire(messages: List<ChatMessage>): JSONArray {
        val arr = JSONArray()
        for (m in messages) {
            val o = JSONObject().put("role", m.role)
            if (m.role == "user" && m.images.isNotEmpty()) {
                val parts = JSONArray()
                if (m.content.isNotBlank()) parts.put(JSONObject().put("type", "text").put("text", m.content))
                m.images.forEach { url ->
                    parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
                }
                o.put("content", parts)
            } else {
                o.put("content", m.content)
            }
            m.toolCalls?.let { o.put("tool_calls", it) }
            m.toolCallId?.let { o.put("tool_call_id", it) }
            if (m.role == "tool") m.name?.let { o.put("name", it) }
            arr.put(o)
        }
        return arr
    }
}
