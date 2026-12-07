// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.runtime

import java.util.ArrayDeque

/**
 * Bounded, thread-safe in-memory sanitized log & event ring buffer
 * matching `chiaki-ng`'s `runtime-control` logs / mark / timed-diagnostics contract.
 */
class RuntimeLogRing(
    val maxEntries: Int = MAX_ENTRIES,
    val maxBytes: Int = MAX_BYTES,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    data class Entry(
        val seq: Long,
        val timestampMs: Long,
        val level: String,
        val tag: String,
        val message: String,
        val utf8Bytes: Int
    ) {
        fun toMap(): Map<String, Any?> = linkedMapOf(
            "seq" to seq,
            "timestampMs" to timestampMs,
            "level" to level,
            "tag" to tag,
            "message" to message
        )
    }

    data class LogsQueryResult(
        val entries: List<Entry>,
        val cursor: Long,
        val gap: Boolean,
        val droppedCount: Long,
        val truncated: Boolean
    ) {
        fun toMap(): Map<String, Any?> = linkedMapOf(
            "entries" to entries.map { it.toMap() },
            "cursor" to cursor,
            "gap" to gap,
            "droppedCount" to droppedCount,
            "truncated" to truncated
        )
    }

    private val lock = Any()
    private val ring = ArrayDeque<Entry>()
    private var nextSeq: Long = 1L
    private var droppedCount: Long = 0L
    private var totalBytes: Int = 0
    private var diagnosticsLeaseUntilMs: Long = 0L

    fun append(level: String, tag: String, message: String, nowMs: Long = clockMs()): Long {
        val cleanLevel = level.trim().ifEmpty { "I" }.take(8)
        val cleanTag = sanitize(tag.trim().ifEmpty { "Chiaki" }).take(48)
        val cleanMessage = sanitize(message)
        val utf8 = cleanMessage.toByteArray(Charsets.UTF_8).size + cleanTag.toByteArray(Charsets.UTF_8).size
        synchronized(lock) {
            val entry = Entry(
                seq = nextSeq++,
                timestampMs = nowMs,
                level = cleanLevel,
                tag = cleanTag,
                message = cleanMessage,
                utf8Bytes = utf8
            )
            ring.addLast(entry)
            totalBytes += utf8
            while (ring.size > maxEntries || (ring.size > 1 && totalBytes > maxBytes)) {
                val evicted = ring.removeFirst()
                totalBytes -= evicted.utf8Bytes
                droppedCount++
            }
            return entry.seq
        }
    }

    fun mark(slug: String, note: String? = null, nowMs: Long = clockMs()): Result<Long> {
        val trimmed = slug.trim()
        if (!SLUG_REGEX.matches(trimmed)) {
            return Result.failure(
                IllegalArgumentException("Invalid marker slug '$slug': expected [A-Za-z0-9._-]{1,64}")
            )
        }
        val msg = if (note.isNullOrBlank()) {
            "mark=$trimmed"
        } else {
            "mark=$trimmed note=${note.trim()}"
        }
        return Result.success(append(level = "M", tag = "MARK", message = msg, nowMs = nowMs))
    }

    fun setDiagnosticsDuration(seconds: Int, nowMs: Long = clockMs()): Int {
        val clamped = seconds.coerceIn(0, MAX_DIAGNOSTICS_SECONDS)
        synchronized(lock) {
            diagnosticsLeaseUntilMs = if (clamped == 0) 0L else nowMs + clamped * 1000L
        }
        return clamped
    }

    fun isDiagnosticsActive(nowMs: Long = clockMs()): Boolean = synchronized(lock) {
        diagnosticsLeaseUntilMs > nowMs
    }

    fun remainingDiagnosticsSeconds(nowMs: Long = clockMs()): Int = synchronized(lock) {
        val remMs = diagnosticsLeaseUntilMs - nowMs
        if (remMs <= 0L) 0 else ((remMs + 999L) / 1000L).toInt().coerceIn(1, MAX_DIAGNOSTICS_SECONDS)
    }

    fun currentCursor(): Long = synchronized(lock) {
        nextSeq - 1L
    }

    fun query(sinceCursor: Long = 0L, limit: Int = 200): LogsQueryResult {
        val safeLimit = limit.coerceIn(1, MAX_QUERY_LIMIT)
        synchronized(lock) {
            val latestSeq = nextSeq - 1L
            val oldestSeq = ring.peekFirst()?.seq
            val gap = when {
                sinceCursor <= 0L -> false
                sinceCursor >= latestSeq -> false
                oldestSeq == null -> latestSeq > sinceCursor
                else -> oldestSeq > sinceCursor + 1L
            }

            val matched = ArrayList<Entry>(minOf(safeLimit, ring.size))
            var truncated = false
            for (entry in ring) {
                if (entry.seq > sinceCursor) {
                    if (matched.size < safeLimit) {
                        matched.add(entry)
                    } else {
                        truncated = true
                        break
                    }
                }
            }
            val resultCursor = matched.lastOrNull()?.seq ?: latestSeq
            return LogsQueryResult(
                entries = matched,
                cursor = resultCursor,
                gap = gap,
                droppedCount = droppedCount,
                truncated = truncated
            )
        }
    }

    fun clear() {
        synchronized(lock) {
            ring.clear()
            totalBytes = 0
            diagnosticsLeaseUntilMs = 0L
        }
    }

    companion object {
        const val MAX_ENTRIES = 2048
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_DIAGNOSTICS_SECONDS = 120
        const val MAX_QUERY_LIMIT = 500
        val SLUG_REGEX = Regex("^[A-Za-z0-9._-]{1,64}$")

        val shared = RuntimeLogRing()

        private val SENSITIVE_KV_REGEX = Regex(
            """(?i)("(?:regist_key|morning|pin|token|secret|account_id|psn_account_id|password|passwd|auth|cookie|authorization|credential)"|(?:regist_key|morning|pin|token|secret|account_id|psn_account_id|password|passwd|auth|cookie|authorization|credential))\s*([=:])\s*(?:"[^"]*"|'[^']*'|[^\s,;}\]]+)"""
        )
        private val BEARER_REGEX = Regex("""(?i)\bBearer\s+[A-Za-z0-9._+/=-]{8,}""")
        private val LONG_HEX_REGEX = Regex("""\b[0-9a-fA-F]{32,}\b""")
        private val BASE64_CONTEXT_REGEX = Regex("""(?i)\bbase64\s*([=:])\s*[A-Za-z0-9+/=]{16,}""")
        private val PADDED_BASE64_REGEX = Regex("""(?<![A-Za-z0-9._/-])[A-Za-z0-9+/]{24,}={1,2}""")

        fun sanitize(raw: String): String {
            var out = SENSITIVE_KV_REGEX.replace(raw) { m ->
                "${m.groupValues[1]}${m.groupValues[2]}<redacted>"
            }
            out = BEARER_REGEX.replace(out, "Bearer <redacted>")
            out = BASE64_CONTEXT_REGEX.replace(out) { m ->
                "base64${m.groupValues[1]}<redacted>"
            }
            out = PADDED_BASE64_REGEX.replace(out, "<redacted>")
            out = LONG_HEX_REGEX.replace(out, "<hex-redacted>")
            return out
        }
    }
}
