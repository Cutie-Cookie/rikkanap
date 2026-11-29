package me.rerere.rikkahub.data.ai

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import java.text.DateFormat
import java.util.Date
import kotlin.uuid.Uuid

/**
 * Keeps the latest two prepared provider requests per conversation so the chat drawer can
 * explain where a stable prompt-cache prefix diverged.
 *
 * This is a local diagnostic snapshot, not a capture of the provider's serialized HTTP body.
 */
object PromptDebugCache {
    private data class Snapshot(
        val messages: List<UIMessage>,
        val modelName: String,
        val modelId: String,
        val capturedAtMillis: Long,
    )

    private data class Entry(
        val current: Snapshot,
        val previous: Snapshot?,
    )

    private const val MAX_ENTRIES = 8
    private val cache = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>): Boolean =
            size > MAX_ENTRIES
    }

    fun store(
        conversationId: Uuid,
        messages: List<UIMessage>,
        modelName: String,
        modelId: String,
    ) {
        if (messages.isEmpty()) return
        synchronized(cache) {
            val key = conversationId.toString()
            val previous = cache[key]?.current
            cache[key] = Entry(
                current = Snapshot(messages.toList(), modelName, modelId, System.currentTimeMillis()),
                previous = previous,
            )
        }
    }

    fun get(conversationId: Uuid): String? {
        val entry = synchronized(cache) { cache[conversationId.toString()] } ?: return null
        return buildHtml(entry.current, entry.previous)
    }

    private fun partSignature(part: UIMessagePart): String = when (part) {
        is UIMessagePart.Text -> "text:${part.text}"
        is UIMessagePart.Image -> "image:${part.url}"
        is UIMessagePart.Video -> "video:${part.url}"
        is UIMessagePart.Audio -> "audio:${part.url}"
        is UIMessagePart.Document -> "document:${part.url}:${part.fileName}:${part.mime}"
        is UIMessagePart.Reasoning -> "reasoning:${part.reasoning}"
        is UIMessagePart.ToolCall -> "tool-call:${part.toolCallId}:${part.toolName}:${part.arguments}"
        is UIMessagePart.ToolResult -> "tool-result:${part.toolCallId}:${part.content}:${part.arguments}"
        is UIMessagePart.ServerTool -> "server-tool:${part.toolCallId}:${part.toolName}:${part.input}:${part.output}:${part.status}"
        is UIMessagePart.Tool -> "tool:${part.toolCallId}:${part.toolName}:${part.input}:${part.output.joinToString { partSignature(it) }}"
        is UIMessagePart.Notice -> "notice:${part.title}:${part.text}"
        UIMessagePart.Search -> "search"
    }

    private fun messageSignature(message: UIMessage): String = buildString {
        append(message.role.name)
        append(31.toChar())
        message.parts.forEach { part ->
            append(partSignature(part))
            append(30.toChar())
        }
    }

    private fun commonPrefixCount(previous: List<UIMessage>, current: List<UIMessage>): Int {
        val limit = minOf(previous.size, current.size)
        for (index in 0 until limit) {
            if (messageSignature(previous[index]) != messageSignature(current[index])) return index
        }
        return limit
    }

    private fun structuredMessage(message: UIMessage): String = buildString {
        append(message.role.name).append("\\n")
        message.parts.forEach { part ->
            append(structuredMessagePart(part)).append("\\n")
        }
    }

    private fun structuredMessagePart(part: UIMessagePart): String = when (part) {
        is UIMessagePart.Text -> "Text: ${part.text}"
        is UIMessagePart.Reasoning -> "Reasoning: ${part.reasoning}"
        is UIMessagePart.ToolCall -> "Tool call · ${part.toolName}: ${part.arguments}"
        is UIMessagePart.ToolResult -> "Tool result: ${part.content}"
        is UIMessagePart.ServerTool -> "Server tool · ${part.toolName} · ${part.status}: ${part.input} / ${part.output}"
        is UIMessagePart.Tool -> "Tool · ${part.toolName}: ${part.input} / ${part.output.joinToString { structuredMessagePart(it) }}"
        is UIMessagePart.Notice -> "Notice · ${part.title}: ${part.text}"
        is UIMessagePart.Image -> "Image attachment: ${part.url}"
        is UIMessagePart.Video -> "Video attachment: ${part.url}"
        is UIMessagePart.Audio -> "Audio attachment: ${part.url}"
        is UIMessagePart.Document -> "Document · ${part.fileName} · ${part.mime}: ${part.url}"
        UIMessagePart.Search -> "Search marker"
    }

    private fun contentPartCount(messages: List<UIMessage>): Int =
        messages.sumOf { message -> message.parts.size }

    private fun nonTextPartCount(messages: List<UIMessage>): Int = messages.sumOf { message ->
        message.parts.count { it is UIMessagePart.Image || it is UIMessagePart.Video || it is UIMessagePart.Audio || it is UIMessagePart.Document }
    }

    private fun fullText(message: UIMessage): String =
        message.parts.filterIsInstance<UIMessagePart.Text>()
            .joinToString("\n") { it.text }
            .ifBlank { "(no text content)" }

    private fun firstDiffIndex(old: String, new: String): Int {
        val limit = minOf(old.length, new.length)
        for (index in 0 until limit) if (old[index] != new[index]) return index
        return limit
    }

    private fun diffWindow(value: String, index: Int): String {
        if (value.isBlank()) return "(empty)"
        val start = (index - 52).coerceAtLeast(0)
        val end = (index + 112).coerceAtMost(value.length)
        return (if (start > 0) "…" else "") + value.substring(start, index.coerceIn(start, end)) +
            "▶" + value.substring(index.coerceIn(start, end), end) + (if (end < value.length) "…" else "")
    }

    private fun escapeHtml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun roleName(role: MessageRole): String = when (role) {
        MessageRole.SYSTEM -> "System"
        MessageRole.USER -> "User"
        MessageRole.ASSISTANT -> "Assistant"
        else -> "Tool"
    }

    private fun diagnostic(current: Snapshot, previous: Snapshot?): String {
        if (previous == null) {
            return """
                <section class="diagnostic info">
                  <div class="diag-title">Latest prepared request</div>
                  <p>This is the first request captured for this conversation. The message list below shows the app-level content prepared for the provider.</p>
                </section>
            """.trimIndent()
        }

        val old = previous.messages
        val now = current.messages
        val common = commonPrefixCount(old, now)
        val trailingAssistantUpdated = old.isNotEmpty() && now.isNotEmpty() &&
            old.lastIndex == now.lastIndex && old.last().role == MessageRole.ASSISTANT &&
            now.last().role == MessageRole.ASSISTANT &&
            messageSignature(old.last()) != messageSignature(now.last())
        val detail = when {
            trailingAssistantUpdated -> {
                val oldContent = structuredMessage(old.last())
                val newContent = structuredMessage(now.last())
                val diff = firstDiffIndex(oldContent, newContent)
                """<section class="diagnostic info"><div class="diag-title">Latest assistant turn updated</div><p>The earlier message sequence is retained. The final assistant turn is evolving (for example, text, reasoning, or tool-call parts may be added or updated), so this is shown separately from a history divergence.</p><div class="diff-label">Previous assistant turn</div><pre>${escapeHtml(diffWindow(oldContent, diff))}</pre><div class="diff-label">Current assistant turn</div><pre>${escapeHtml(diffWindow(newContent, diff))}</pre></section>"""
            }
            common == old.size && common == now.size ->
                """<section class="diagnostic good"><div class="diag-title">Same message sequence</div><p>All ${now.size} messages match the previous captured request. This confirms the local message list is unchanged; it does not measure provider cache usage.</p></section>"""
            common == old.size && now.size > old.size ->
                """<section class="diagnostic good"><div class="diag-title">Previous messages retained</div><p>The first ${common} messages match the previous request. ${now.size - common} additional message(s) follow them.</p></section>"""
            common == now.size && old.size > now.size ->
                """<section class="diagnostic warn"><div class="diag-title">Request is shorter</div><p>The current request matches the first ${common} messages of the previous request, but ${old.size - now.size} trailing message(s) are no longer present.</p></section>"""
            common < old.size && common < now.size -> {
                val oldMessage = old[common]
                val newMessage = now[common]
                val isLastUserEdit = common == old.lastIndex && common == now.lastIndex &&
                    oldMessage.role == MessageRole.USER && newMessage.role == MessageRole.USER
                val oldContent = structuredMessage(oldMessage)
                val newContent = structuredMessage(newMessage)
                val diff = firstDiffIndex(oldContent, newContent)
                val heading = if (isLastUserEdit) "Latest user message edited" else "Message sequence diverges at #${common + 1}"
                val explanation = if (isLastUserEdit)
                    "The most recent user message differs between captures. This is an edit to the latest prompt, not a change to earlier conversation history."
                else
                    "The first ${common} messages match. The next message differs; the structured comparison below includes text and non-text parts such as tool calls and results."
                """<section class="diagnostic warn"><div class="diag-title">${heading}</div><p>${explanation}</p><div class="diff-label">Previous message · structured content</div><pre>${escapeHtml(diffWindow(oldContent, diff))}</pre><div class="diff-label">Current message · structured content</div><pre>${escapeHtml(diffWindow(newContent, diff))}</pre></section>"""
            }
            else ->
                """<section class="diagnostic warn"><div class="diag-title">Request history changed</div><p>The current request no longer begins with the previous request's complete message sequence. Messages may have been inserted, removed, edited, or reordered.</p></section>"""
        }

        return """
            <section class="comparison">
              <div class="comparison-count"><strong>$common</strong><span>matching messages at the beginning</span></div>
            </section>
            $detail
        """.trimIndent()
    }

    private fun renderPart(part: UIMessagePart): String = when (part) {
        is UIMessagePart.Text -> ""
        is UIMessagePart.Reasoning -> if (part.reasoning.isBlank()) "" else
            """<details class="part reasoning"><summary>Reasoning</summary><pre>${escapeHtml(part.reasoning)}</pre></details>"""
        is UIMessagePart.Tool -> """<details class="part tool"><summary>Tool call · ${escapeHtml(part.toolName)}</summary><pre>${escapeHtml(part.input)}</pre>${part.output.joinToString("") { renderPart(it) }}</details>"""
        is UIMessagePart.ToolCall -> """<details class="part tool"><summary>Tool call · ${escapeHtml(part.toolName)}</summary><pre>${escapeHtml(part.arguments)}</pre></details>"""
        is UIMessagePart.ToolResult -> """<details class="part result"><summary>Tool result · ${escapeHtml(part.toolName)}</summary><pre>${escapeHtml(part.content.toString())}</pre></details>"""
        is UIMessagePart.ServerTool -> """<details class="part tool"><summary>Server tool · ${escapeHtml(part.toolName)} · ${escapeHtml(part.status.name.lowercase())}</summary><pre>${escapeHtml(part.input?.toString().orEmpty())}</pre></details>"""
        is UIMessagePart.Notice -> """<details class="part notice"><summary>Notice · ${escapeHtml(part.title)}</summary><pre>${escapeHtml(part.text)}</pre></details>"""
        is UIMessagePart.Image -> """<div class="part attachment"><span>Image attachment</span><small>Media payload not expanded</small></div>"""
        is UIMessagePart.Video -> """<div class="part attachment"><span>Video attachment</span><small>Media payload not expanded</small></div>"""
        is UIMessagePart.Audio -> """<div class="part attachment"><span>Audio attachment</span><small>Media payload not expanded</small></div>"""
        is UIMessagePart.Document -> """<div class="part attachment"><span>Document · ${escapeHtml(part.fileName)}</span><small>${escapeHtml(part.mime)} · content not expanded</small></div>"""
        UIMessagePart.Search -> """<div class="part attachment"><span>Search marker</span></div>"""
    }

    private fun buildHtml(current: Snapshot, previous: Snapshot?): String {
        val messages = current.messages
        val common = previous?.let { commonPrefixCount(it.messages, messages) } ?: messages.size
        val mediaParts = nonTextPartCount(messages)
        val contentParts = contentPartCount(messages)
        val capturedAt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(current.capturedAtMillis))
        val cards = buildString {
            messages.forEachIndexed { index, message ->
                val role = roleName(message.role)
                val status = when {
                    previous == null -> "uncompared"
                    index < common -> "stable"
                    else -> "changed"
                }
                val text = message.parts.filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n") { it.text }
                val parts = message.parts.joinToString("") { renderPart(it) }
                append(
                    """
                    <article class="message $status">
                      <header class="message-head">
                        <span class="role role-${role.lowercase()}">$role</span>
                        <span class="message-index">#${index + 1}</span>
                      </header>
                      ${if (text.isNotBlank()) """<pre class="message-text">${escapeHtml(text)}</pre>""" else """<div class="empty-content">No plain-text body</div>"""}
                      $parts
                    </article>
                    """.trimIndent()
                )
            }
        }

        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
              <meta name="color-scheme" content="light dark">
              <title>Context Inspector</title>
              <style>
                :root { color-scheme: light dark; --bg:#f5f5f7; --surface:#fff; --surface2:#f0f0f4; --text:#191a20; --muted:#70717c; --line:#dedfe5; --accent:#6750a4; --green:#23845b; --red:#c24c52; --amber:#a76b19; }
                @media(prefers-color-scheme:dark) { :root { --bg:#101014; --surface:#1b1b21; --surface2:#25252d; --text:#eeeef4; --muted:#aaaab6; --line:#383842; --accent:#c7b8f2; --green:#72d5a4; --red:#ff8b91; --amber:#f0bd6d; } }
                * { box-sizing:border-box; }
                body { margin:0; padding:16px 14px 28px; background:var(--bg); color:var(--text); font-family:Roboto,"Noto Sans",system-ui,sans-serif; font-size:14px; line-height:1.5; }
                .top { display:flex; align-items:flex-start; justify-content:space-between; gap:12px; margin:4px 2px 16px; }
                h1 { margin:0; font-size:22px; font-weight:700; letter-spacing:-.3px; }
                .subtitle { color:var(--muted); font-size:12px; margin-top:3px; }
                .model { background:var(--surface2); border-radius:999px; padding:6px 10px; font-size:11px; font-weight:600; max-width:44%; overflow-wrap:anywhere; }
                .overview { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:8px; margin-bottom:12px; }
                .metric { background:var(--surface); border:1px solid var(--line); border-radius:16px; padding:12px 10px; min-width:0; }
                .metric strong { display:block; font-size:18px; letter-spacing:-.4px; overflow-wrap:anywhere; }
                .metric span { display:block; color:var(--muted); font-size:10px; line-height:1.25; margin-top:3px; }
                .meta { color:var(--muted); font-size:11px; margin:0 3px 14px; }
                .comparison { background:var(--surface2); border-radius:13px; padding:11px 13px; margin:0 0 9px; }
                .comparison-count { display:flex; align-items:baseline; gap:9px; }
                .comparison-count strong { font-size:18px; }
                .comparison-count span { color:var(--muted); font-size:11px; }
                .diagnostic { border-radius:16px; padding:13px 14px; margin:0 0 16px; border:1px solid var(--line); background:var(--surface); }
                .diagnostic.good { border-color:color-mix(in srgb,var(--green) 45%,var(--line)); }
                .diagnostic.warn { border-color:color-mix(in srgb,var(--amber) 45%,var(--line)); }
                .diagnostic.bad { border-color:color-mix(in srgb,var(--red) 45%,var(--line)); }
                .diagnostic.info { border-color:color-mix(in srgb,var(--accent) 45%,var(--line)); }
                .diag-title { font-size:14px; font-weight:700; margin-bottom:4px; }
                p { margin:4px 0; color:var(--muted); font-size:12px; }
                .hint { font-size:11px; }
                .section-title { font-size:13px; font-weight:700; margin:18px 2px 9px; display:flex; justify-content:space-between; }
                .message { background:var(--surface); border:1px solid var(--line); border-radius:15px; overflow:hidden; margin-bottom:9px; }
                .message.stable { border-left:3px solid var(--green); }
                .message.changed { border-left:3px solid var(--red); }
                .message.uncompared { border-left:3px solid var(--line); }
                .message-head { display:flex; align-items:center; flex-wrap:wrap; gap:7px; padding:10px 12px; background:var(--surface2); }
                .role { font-size:10px; font-weight:800; text-transform:uppercase; letter-spacing:.6px; }
                .role-system { color:var(--amber); } .role-user { color:#4288d8; } .role-assistant { color:var(--green); } .role-tool { color:var(--accent); }
                .message-index { color:var(--muted); font-size:11px; }
                .attachment { display:flex; justify-content:space-between; gap:8px; padding:9px 12px; border-top:1px solid var(--line); color:var(--muted); font-size:11px; }
                .attachment small { text-align:right; opacity:.8; }
                .message-tokens { margin-left:auto; color:var(--muted); font-size:10px; }
                pre { white-space:pre-wrap; overflow-wrap:anywhere; word-break:break-word; font:12px/1.55 ui-monospace,monospace; margin:0; }
                .message-text { padding:12px; color:var(--text); }
                .empty-content { padding:10px 12px; color:var(--muted); font-size:11px; font-style:italic; }
                .part { border-top:1px solid var(--line); }
                .part summary { cursor:pointer; padding:9px 12px; color:var(--muted); font-size:11px; font-weight:600; }
                .part pre { padding:0 12px 12px; color:var(--muted); }
                .diff-label { color:var(--muted); font-size:10px; text-transform:uppercase; font-weight:700; margin-top:8px; }
                .foot { color:var(--muted); font-size:10px; text-align:center; padding:16px 8px 0; }
              </style>
            </head>
            <body>
              <div class="top">
                <div><h1>Context Inspector</h1><div class="subtitle">Prepared provider request · latest captured step</div></div>
                <div class="model">${escapeHtml(current.modelName)}</div>
              </div>
              <section class="overview">
                <div class="metric"><strong>${messages.size}</strong><span>messages sent</span></div>
                <div class="metric"><strong>${contentParts}</strong><span>content blocks</span></div>
                <div class="metric"><strong>${mediaParts}</strong><span>media attachments</span></div>
              </section>
              <div class="meta">Model ID: ${escapeHtml(current.modelId)} · Captured: ${escapeHtml(capturedAt)}</div>
              ${diagnostic(current, previous)}
              <div class="section-title"><span>Request messages</span><span>${messages.size} items</span></div>
              $cards
              <div class="foot">This shows the app-level message list prepared for the provider. Provider adapters may still transform it before sending. Media payload bytes are not displayed here. Snapshots stay in memory and are cleared when the app process ends.</div>
            </body>
            </html>
        """.trimIndent()
    }
}
