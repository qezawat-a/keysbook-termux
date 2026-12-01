package com.keysbook.app.agent

import org.json.JSONArray

/**
 * The agent loop: send the chat to the model, run any tool calls it asks for,
 * feed the results back, and repeat until the model answers in plain text.
 */
class AgentEngine(
    private val client: LlmClient,
    private val model: String,
    private val toolBox: ToolBox,
    private val toolsEnabled: Boolean,
    private val systemPrompt: String
) {
    interface Events {
        /** A new message was added to the chat (assistant draft, tool result, ...). */
        fun onMessage(msg: ChatMessage)
        /** The last message changed while streaming. */
        fun onUpdate(msg: ChatMessage)
        fun onStatus(text: String)
    }

    fun cancel() = client.cancel()

    fun run(chat: Chat, events: Events) {
        var useTools = toolsEnabled
        for (step in 1..MAX_STEPS) {
            if (client.cancelled) return
            val wire = buildList {
                if (systemPrompt.isNotBlank()) add(ChatMessage("system", systemPrompt))
                addAll(chat.messages)
            }
            val draft = ChatMessage("assistant", "")
            chat.messages.add(draft)
            events.onMessage(draft)
            events.onStatus(if (step == 1) "Thinking…" else "Step $step…")

            val listener = object : LlmClient.Listener {
                override fun onText(delta: String) { draft.content += delta; events.onUpdate(draft) }
                override fun onReasoning(delta: String) { draft.reasoning += delta; events.onUpdate(draft) }
            }
            val reply = try {
                client.chat(model, wire, if (useTools) toolBox.schemas() else null, listener)
            } catch (e: LlmClient.HttpError) {
                // Some models reject the tools field: retry this step once without tools.
                if (useTools && e.code in 400..422 && e.body.contains("tool", ignoreCase = true)) {
                    useTools = false
                    chat.messages.remove(draft)
                    events.onStatus("Model has no tool support, continuing without tools…")
                    continue
                }
                throw e
            }

            draft.toolCalls = reply.toolCalls
            events.onUpdate(draft)

            // The model ran out of output tokens (or the stream dropped): ask it to go on
            // and append the rest to the same bubble, so long answers are never cut off.
            var cont = 0
            var last = reply
            while (last.toolCalls == null && (last.finishReason == "length" || last.finishReason == "interrupted") &&
                cont < MAX_CONTINUES && !client.cancelled && draft.content.isNotEmpty()) {
                cont++
                events.onStatus("Continuing long answer ($cont)…")
                val more = buildList {
                    addAll(wire)
                    add(ChatMessage("assistant", draft.content))
                    add(ChatMessage("user", "Your previous message was cut off. Continue exactly where it stopped, " +
                        "starting mid-word if needed. Do not repeat anything and do not add any preface."))
                }
                last = client.chat(model, more, null, listener)
            }
            if (cont > 0) events.onUpdate(draft)

            val calls = reply.toolCalls ?: return
            if (calls.length() == 0) return

            for (i in 0 until calls.length()) {
                if (client.cancelled) return
                val call = calls.getJSONObject(i)
                val fn = call.getJSONObject("function")
                val name = fn.optString("name")
                events.onStatus("Running $name…")
                val result = toolBox.run(name, fn.optString("arguments"))
                val msg = ChatMessage("tool", result, toolCallId = call.optString("id"), name = name)
                chat.messages.add(msg)
                events.onMessage(msg)
            }
        }
        val stop = ChatMessage("assistant", "(stopped after $MAX_STEPS tool steps)")
        chat.messages.add(stop)
        events.onMessage(stop)
    }

    companion object {
        const val MAX_STEPS = 12
        const val MAX_CONTINUES = 4

        fun describeCalls(calls: JSONArray?): String {
            if (calls == null) return ""
            return (0 until calls.length()).joinToString("\n") { i ->
                val fn = calls.getJSONObject(i).optJSONObject("function")
                val args = fn?.optString("arguments").orEmpty()
                "🔧 ${fn?.optString("name")}(${if (args.length > 160) args.take(160) + "…" else args})"
            }
        }
    }
}
