package com.fishbot

import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

private val discordExecutor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "fishbot-discord").apply { isDaemon = true }
}

private fun escapeJson(s: String): String = buildString(s.length + 16) {
    for (ch in s) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            else -> if (ch.code < 0x20) {
                append(String.format(Locale.US, "\\u%04x", ch.code))
            } else {
                append(ch)
            }
        }
    }
}

private fun parseRetryAfterMs(header: String?): Long {
    val secs = header?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 1.0
    return (secs.coerceIn(1.0, 10.0) * 1000.0).toLong()
}

fun sendDiscord(webhookUrl: String, message: String) {
    if (!webhookUrl.startsWith("https://")) return
    val payload = "{\"content\":\"${escapeJson(message)}\"}".toByteArray(Charsets.UTF_8)
    discordExecutor.execute {
        for (attempt in 0..2) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(webhookUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    doOutput = true
                }
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                if (code == 429 && attempt < 2) {
                    val waitMs = parseRetryAfterMs(conn.getHeaderField("Retry-After"))
                    conn.disconnect()
                    conn = null
                    Thread.sleep(waitMs)
                    continue
                }
                break
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (_: Exception) {
                break
            } finally {
                conn?.disconnect()
            }
        }
    }
}
