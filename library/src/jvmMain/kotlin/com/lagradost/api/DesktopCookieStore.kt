package com.lagradost.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * Cookie store persisten desktop (2b): plain JSON di %APPDATA%\CloudStreamDesktop
 * (enkripsi DPAPI tunda tahap 3). Format typed per entry:
 * { "domain|nama": { "value": "...", "expiresEpochMs": 0, "path": "/" } }
 * di-parse pakai kotlinx.serialization, bukan regex manual. Format lama
 * "value|expires|path" dimigrasi saat load. UTF-8 eksplisit, BOM ditoleransi,
 * file kosong = kosong. Jar ini fondasi; pemasangan ke client nicehttp +
 * cookie Cloudflare WebView2 = 2f.
 */
internal class DesktopCookieStore(private val file: File) {

    data class Entry(val domain: String, val name: String, val value: String,
                     val expiresEpochMs: Long, val path: String)

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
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
            val bytes = file.readBytes()
            if (bytes.isEmpty()) return
            val text = String(bytes, StandardCharsets.UTF_8).removePrefix("\uFEFF")
            if (text.isBlank()) return
            val root = json.parseToJsonElement(text) as? JsonObject ?: return
            val now = System.currentTimeMillis()
            for ((k, element) in root) {
                val kp = k.split("|", limit = 2)
                if (kp.size != 2) continue
                val entry: Entry? = when (element) {
                    is JsonObject -> {
                        val value = (element["value"] as? JsonPrimitive)?.contentOrNull
                        val exp = (element["expiresEpochMs"] as? JsonPrimitive)?.longOrNull ?: 0L
                        val path = (element["path"] as? JsonPrimitive)?.contentOrNull ?: "/"
                        value?.let { Entry(kp[0], kp[1], it, exp, path) }
                    }
                    is JsonPrimitive -> {
                        // Migrasi format lama "value|expiresEpochMs|path".
                        val vp = element.contentOrNull?.split("|") ?: continue
                        if (vp.size >= 3) Entry(kp[0], kp[1], vp[0], vp[1].toLongOrNull() ?: 0L, vp[2]) else null
                    }
                    else -> null
                }
                if (entry != null && (entry.expiresEpochMs == 0L || entry.expiresEpochMs > now)) {
                    cookies[k] = entry
                }
            }
        } catch (e: Exception) {
            cookies.clear()
            try { Log.e("DesktopCookies", "load failed path=" + file.absolutePath + " error=" + e.javaClass.simpleName) } catch (_: Exception) {}
        }
    }

    @Synchronized
    private fun save() {
        try {
            file.parentFile?.mkdirs()
            val root = JsonObject(cookies.entries.sortedBy { it.key }.associate { (k, e) ->
                k to buildJsonObject {
                    put("value", e.value)
                    put("expiresEpochMs", e.expiresEpochMs)
                    put("path", e.path)
                }
            })
            val tmp = File(file.path + ".tmp")
            tmp.writeBytes((json.encodeToString(JsonObject.serializer(), root) + "\n").toByteArray(StandardCharsets.UTF_8))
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
        } catch (e: Exception) {
            try { Log.e("DesktopCookies", "save failed path=" + file.absolutePath + " error=" + e.javaClass.simpleName) } catch (_: Exception) {}
        }
    }
}
