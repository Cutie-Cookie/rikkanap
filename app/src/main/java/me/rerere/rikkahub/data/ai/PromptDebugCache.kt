package me.rerere.rikkahub.data.ai

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import java.text.DateFormat
import java.util.Date
import kotlin.uuid.Uuid

/**
 * Keeps the latest prepared provider request per conversation for the Context Inspector.
 * This is a local diagnostic snapshot, not a capture of the provider's serialized HTTP body.
 */
object PromptDebugCache {
    private data class Snapshot(
        val messages: List<UIMessage>,
        val modelName: String,
        val modelId: String,
        val capturedAtMillis: Long,
    )

    private const val MAX_ENTRIES = 8
    private val cache = object : LinkedHashMap<String, Snapshot>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Snapshot>): Boolean =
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
            cache[key] = Snapshot(messages.toList(), modelName, modelId, System.currentTimeMillis())
        }
    }

    fun get(conversationId: Uuid): String? {
        val entry = synchronized(cache) { cache[conversationId.toString()] } ?: return null
        return buildHtml(entry)
    }

    private fun contentPartCount(messages: List<UIMessage>): Int =
        messages.sumOf { message -> message.parts.size }

    private fun nonTextPartCount(messages: List<UIMessage>): Int = messages.sumOf { message ->
        message.parts.count { it is UIMessagePart.Image || it is UIMessagePart.Video || it is UIMessagePart.Audio || it is UIMessagePart.Document }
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

    private fun buildHtml(current: Snapshot): String {
        val messages = current.messages
        val mediaParts = nonTextPartCount(messages)
        val contentParts = contentPartCount(messages)
        val capturedAt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(current.capturedAtMillis))
        val cards = buildString {
            messages.forEachIndexed { index, message ->
                val role = roleName(message.role)
                val text = message.parts.filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n") { it.text }
                val parts = message.parts.joinToString("") { renderPart(it) }
                append(
                    """
                    <article class="message" id="message-${index + 1}">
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
                .search { margin:0 0 16px; }
                .search input { width:100%; border:1px solid var(--line); border-radius:13px; padding:13px 14px; background:var(--surface); color:var(--text); font:inherit; outline:none; }
                .search input:focus { border-color:var(--accent); box-shadow:0 0 0 2px color-mix(in srgb,var(--accent) 18%,transparent); }
                .search-results { display:grid; gap:7px; margin-top:8px; }
                .search-result { width:100%; text-align:left; border:1px solid var(--line); border-radius:12px; padding:10px 12px; background:var(--surface); color:var(--text); cursor:pointer; }
                .search-result-head { display:flex; justify-content:space-between; gap:8px; margin-bottom:4px; font-size:11px; font-weight:700; }
                .search-result-preview { color:var(--muted); font-size:12px; overflow-wrap:anywhere; }
                mark { background:#f5d66b; color:#302600; border-radius:3px; padding:0 2px; }
                .search-status { color:var(--muted); font-size:11px; margin:7px 2px 0; }
                .search-empty { color:var(--muted); font-size:12px; padding:12px; border:1px dashed var(--line); border-radius:12px; }
                .section-title { font-size:13px; font-weight:700; margin:18px 2px 9px; display:flex; justify-content:space-between; }
                .message { background:var(--surface); border:1px solid var(--line); border-radius:15px; overflow:hidden; margin-bottom:9px; scroll-margin-top:12px; }
                .message.search-target { outline:2px solid var(--accent); outline-offset:2px; }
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
              <div class="search">
                <input id="message-search" type="search" placeholder="Search text in messages…" autocomplete="off" aria-label="Search text in messages">
                <div id="search-status" class="search-status">Search across message content, including tool details</div>
                <div id="search-results" class="search-results" aria-live="polite"></div>
              </div>
              <div class="section-title"><span>Request messages</span></div>
              $cards
              <script>
                (function () {
                  const input = document.getElementById('message-search');
                  const results = document.getElementById('search-results');
                  const status = document.getElementById('search-status');
                  const messages = Array.from(document.querySelectorAll('.message'));
                  const escapeHtml = value => value.replace(/[&<>"']/g, char => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
                  input.addEventListener('input', () => {
                    const query = input.value.trim();
                    results.innerHTML = '';
                    if (!query) {
                      status.textContent = 'Search across message content, including tool details';
                      return;
                    }
                    const needle = query.toLocaleLowerCase();
                    const matches = messages.map((message, index) => {
                      const text = message.textContent || '';
                      const position = text.toLocaleLowerCase().indexOf(needle);
                      return position < 0 ? null : { message, index, text, position };
                    }).filter(Boolean);
                    status.textContent = matches.length + (matches.length === 1 ? ' message found' : ' messages found');
                    if (!matches.length) {
                      const empty = document.createElement('div');
                      empty.className = 'search-empty';
                      empty.textContent = 'No messages contain “' + query + '”.';
                      results.appendChild(empty);
                    }
                    matches.forEach(match => {
                      const start = Math.max(0, match.position - 65);
                      const end = Math.min(match.text.length, match.position + query.length + 95);
                      const before = (start ? '…' : '') + match.text.slice(start, match.position);
                      const hit = match.text.slice(match.position, match.position + query.length);
                      const after = match.text.slice(match.position + query.length, end) + (end < match.text.length ? '…' : '');
                      const button = document.createElement('button');
                      button.type = 'button';
                      button.className = 'search-result';
                      button.innerHTML = '<div class="search-result-head"><span>' +
                        escapeHtml(match.message.querySelector('.role')?.textContent || 'Message') +
                        '</span><span>Message #' + (match.index + 1) + '</span></div>' +
                        '<div class="search-result-preview">' + escapeHtml(before) + '<mark>' +
                        escapeHtml(hit) + '</mark>' + escapeHtml(after) + '</div>';
                      button.addEventListener('click', () => {
                        match.message.scrollIntoView({ behavior: 'smooth', block: 'start' });
                        match.message.classList.add('search-target');
                        setTimeout(() => match.message.classList.remove('search-target'), 1400);
                      });
                      results.appendChild(button);
                    });
                  });
                })();
              </script>
              <div class="foot">This shows the app-level message list prepared for the provider. Provider adapters may still transform it before sending. Media payload bytes are not displayed here. Snapshots stay in memory and are cleared when the app process ends.</div>
            </body>
            </html>
        """.trimIndent()
    }
}
