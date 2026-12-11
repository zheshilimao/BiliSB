package com.bilisponsor.module.core

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream

/** Tiny blocking HTTP helper; the module has no OkHttp on the host class path. */
object Http {

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 10_000,
    ): String? = request("GET", url, null, headers, timeoutMs)

    fun post(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 10_000,
    ): String? = request("POST", url, body, headers, timeoutMs)

    /** POST with an `application/x-www-form-urlencoded` body (bilibili web API). */
    fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 10_000,
    ): String? {
        val body = form.entries.joinToString("&") { (key, value) ->
            URLEncoder.encode(key, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8")
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                doOutput = true
                setRequestProperty("accept", "application/json")
                setRequestProperty("content-type", "application/x-www-form-urlencoded")
                headers.forEach { (key, value) -> setRequestProperty(key, value) }
            }
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            if (code !in 200..299) {
                runCatching { connection.errorStream?.close() }
                return null
            }
            return connection.inputStream.use { read(it) }
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** Result of a latency probe: HTTP status code and round-trip milliseconds. */
    class Probe(val code: Int, val elapsedMs: Long) {
        val ok: Boolean get() = code in 200..299
    }

    /**
     * One cheap GET used for latency measurement. Unlike [get] this reports the
     * status code instead of collapsing "502" and "unreachable" into null,
     * which matters when explaining a dead node in the UI.
     */
    fun probe(url: String, timeoutMs: Int = 6_000): Probe {
        var connection: HttpURLConnection? = null
        val started = android.os.SystemClock.elapsedRealtime()
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("accept", "application/json")
                setRequestProperty("origin", "bilibilizq")
            }
            val code = connection.responseCode
            runCatching { connection.inputStream?.close() }
            runCatching { connection.errorStream?.close() }
            Probe(code, android.os.SystemClock.elapsedRealtime() - started)
        } catch (_: Throwable) {
            Probe(0, android.os.SystemClock.elapsedRealtime() - started)
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun request(
        method: String,
        url: String,
        body: String?,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): String? {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("accept-encoding", "gzip")
                headers.forEach { (key, value) -> setRequestProperty(key, value) }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("content-type", "application/json; charset=utf-8")
                }
            }
            if (body != null) {
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                runCatching { connection.errorStream?.close() }
                return null
            }
            val encoding = connection.contentEncoding
            val raw = connection.inputStream
            val stream = if (encoding?.contains("gzip", ignoreCase = true) == true) {
                GZIPInputStream(raw)
            } else {
                raw
            }
            return stream.use { read(it) }
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun read(input: java.io.InputStream): String {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            buffer.write(chunk, 0, n)
        }
        return buffer.toString("UTF-8")
    }
}
