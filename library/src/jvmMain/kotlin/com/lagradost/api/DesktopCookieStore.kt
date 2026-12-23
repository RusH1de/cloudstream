package com.lagradost.api

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Cookie store persisten desktop (2b): plain JSON di %APPDATA%\CloudStreamDesktop
 * (enkripsi DPAPI tunda tahap 3). Kunci domain|nama, nilai "value|expiresEpochMs|path".
 * Jar ini fondasi; pemasangan ke client nicehttp + cookie Cloudflare WebView2 = 2f.
 */
internal class DesktopCookieStore(private val file: File) {

    data class Entry(val domain: String, val name: String, val value: String,
                     val expiresEpochMs: Long, val path: String)

    private val cookies = ConcurrentHashMap<String, Entry>()
    // Single-writer: saveFromResponse jalan di network thread, anti race antar request.
    private val writer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "desktop-cookie-writer").apply { isDaemon = true }
    }
    @Volatile private var pending: java.util.concurrent.ScheduledFuture<*>? = null

    /** Antri simpan async debounce 200ms; dipanggil tiap perubahan cookie,
     * termasuk saat request gagal/exception — sesi Cloudflare tidak hilang. */
    @Synchronized
    fun flushSoon() {
        pending?.cancel(false)
        pending = writer.schedule({ save() }, 200, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    init { load() }

    private fun key(domain: String, name: String) = "$domain|$name"

    fun put(domain: String, name: String, value: String, expiresEpochMs: Long = 0L, path: String = "/") {
        cookies[key(domain, name)] = Entry(domain, name, value, expiresEpochMs, path)
        flushSoon()
    }

    fun get(domain: String): List<Entry> {
        val now = System.currentTimeMillis()
        return cookies.values.filter {
            (it.domain == domain || domain.endsWith("." + it.domain.removePrefix("."))) &&
                (it.expiresEpochMs == 0L || it.expiresEpochMs > now)
        }
    }

    fun clear() { cookies.clear(); flushSoon() }

    private fun load() {
        try {
            if (!file.exists()) return
            val regex = Regex("\"((?:\\.|[^\"\\])*)\"\\s*:\\s*\"((?:\\.|[^\"\\])*)\"")
            val now = System.currentTimeMillis()
            regex.findAll(file.readText()).forEach { m ->
                val k = unescape(m.groupValues[1]); val v = unescape(m.groupValues[2])
                val kp = k.split("|", limit = 2); val vp = v.split("|")
                if (kp.size == 2 && vp.size >= 3) {
                    val exp = vp[1].toLongOrNull() ?: 0L
                    if (exp == 0L || exp > now) {
                        cookies[k] = Entry(kp[0], kp[1], vp[0], exp, vp[2])
                    }
                }
            }
        } catch (_: Exception) { cookies.clear() }
    }

    @Synchronized
    private fun save() {
        try {
            file.parentFile?.mkdirs()
            val sb = StringBuilder("{\n")
            val entries = cookies.entries.sortedBy { it.key }
            entries.forEachIndexed { idx, (k, e) ->
                val v = "${e.value}|${e.expiresEpochMs}|${e.path}"
                sb.append("  \"").append(escape(k)).append("\": \"").append(escape(v)).append("\"")
                if (idx < entries.size - 1) sb.append(",")
                sb.append("\n")
            }
            sb.append("}\n")
            val tmp = File(file.path + ".tmp")
            tmp.writeText(sb.toString())
            var moved = false
            repeat(3) { attempt ->
                if (!moved) {
                    try {
                        java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        moved = true
                    } catch (_: Exception) { if (attempt < 2) Thread.sleep(50) }
                }
            }
            if (!moved) {
                try {
                    java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                } catch (_: Exception) { tmp.copyTo(file, overwrite = true); tmp.delete() }
            }
        } catch (_: Exception) { /* gagal tulis cookie tidak menjatuhkan aplikasi */ }
    }

    private fun escape(s: String): String = s
        .replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\n", "\\n").replace("\r", "\\r")

    private fun unescape(s: String): String = s
        .replace("\\n", "\n").replace("\\r", "\r")
        .replace("\\\"", "\"").replace("\\\\", "\\")
}
