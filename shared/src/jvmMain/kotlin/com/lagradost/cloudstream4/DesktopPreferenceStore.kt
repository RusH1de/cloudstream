package com.lagradost.cloudstream4

import com.mihon.common.preference.PreferenceData
import com.mihon.common.preference.PreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * PreferenceStore persisten desktop: JSON datar di %APPDATA%\CloudStreamDesktop.
 * Nilai disimpan sebagai string berprefix tipe (s:/l:/i:/f:/b:/set:) supaya
 * format sederhana, bisa dibaca/dibackup manual. Tulis atomik (tmp + rename),
 * debounce 300ms. File rusak -> backup .bak lalu default, tidak crash.
 */
class DesktopPreferenceStore(private val file: File) : PreferenceStore {

    private val values = ConcurrentHashMap<String, String>()
    private val flows = ConcurrentHashMap<String, MutableStateFlow<String?>>()
    private val writer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "desktop-preference-writer").apply { isDaemon = true }
    }
    @Volatile private var pending: java.util.concurrent.ScheduledFuture<*>? = null

    init { load() }

    private fun load() {
        try {
            if (!file.exists()) return
            val text = file.readText()
            // Parser minimal objek JSON datar string->string (format kita sendiri).
            val regex = Regex("\"((?:\\.|[^\"\\])*)\"\\s*:\\s*\"((?:\\.|[^\"\\])*)\"")
            regex.findAll(text).forEach { m ->
                values[unescape(m.groupValues[1])] = unescape(m.groupValues[2])
            }
        } catch (e: Exception) {
            try { file.copyTo(File(file.path + ".bak"), overwrite = true) } catch (_: Exception) {}
            values.clear()
        }
    }

    /** Tulis sinkron sekarang (dipanggil saat aplikasi ditutup). */
    @Synchronized
    fun flush() {
        pending?.cancel(false)
        pending = null
        save()
    }

    // 2b: tulis langsung sinkron, tanpa debounce. Data preference kecil;
    // debounce bikin nilai hilang kalau proses mati cepat di Windows.
    @Synchronized
    private fun scheduleSave() { save() }

    private fun save(): Boolean {
        return try {
            file.parentFile?.mkdirs()
            val sb = StringBuilder("{\n")
            val entries = values.entries.sortedBy { it.key }
            entries.forEachIndexed { idx, (k, v) ->
                sb.append("  \"").append(escape(k)).append("\": \"").append(escape(v)).append("\"")
                if (idx < entries.size - 1) sb.append(",")
                sb.append("\n")
            }
            sb.append("}\n")
            val tmp = File(file.path + ".tmp")
            tmp.writeText(sb.toString())
            atomicReplace(tmp, file)
            true
        } catch (e: Exception) {
            // Jangan diam: gagal tulis harus kelihatan di log (metadata saja).
            try { com.lagradost.api.Log.e("DesktopPrefs", "save failed path=" + file.absolutePath + " error=" + e.javaClass.simpleName + ": " + e.message) } catch (_: Exception) {}
            false
        }
    }

    /** Bukti file terbentuk sejak start + log key persis yang dibaca. */
    @Synchronized
    fun ensureFileAndLogStartup(key: String) {
        val existed = file.exists()
        if (!existed) save()
        try { com.lagradost.api.Log.i("DesktopPrefs", "startup read key='" + key + "' value=" + values[key] + " path=" + file.absolutePath + " existed=" + existed + " existsNow=" + file.exists()) } catch (_: Exception) {}
    }

    private fun flowFor(key: String): MutableStateFlow<String?> =
        flows.getOrPut(key) { MutableStateFlow(values[key]) }

    private inner class Pref<T>(
        private val key: String,
        private val defaultValue: T,
        private val encode: (T) -> String,
        private val decode: (String) -> T?,
    ) : PreferenceData<T> {
        override fun key(): String = key
        override fun get(): T = values[key]?.let { runCatching { decode(it) }.getOrNull() } ?: defaultValue
        override fun isSet(): Boolean = values.containsKey(key)
        override fun delete() { values.remove(key); flowFor(key).value = null; scheduleSave() }
        override fun defaultValue(): T = defaultValue
        override fun changes(): Flow<T> =
            kotlinx.coroutines.flow.flow {
                flowFor(key).collect { emit(get()) }
            }
        override fun stateIn(scope: CoroutineScope): StateFlow<T> {
            return changes().stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, get())
        }
        override fun set(value: T) {
            val encoded = encode(value)
            values[key] = encoded
            flowFor(key).value = encoded
            val ok = synchronized(this@DesktopPreferenceStore) { save() }
            try { com.lagradost.api.Log.i("DesktopPrefs", "set key='" + key + "' value=" + value + " path=" + file.absolutePath + " success=" + ok) } catch (_: Exception) {}
        }
    }

    override fun getString(key: String, defaultValue: String): PreferenceData<String> =
        Pref(key, defaultValue, { "s:$it" }, { it.removePrefix("s:") })

    override fun getLong(key: String, defaultValue: Long): PreferenceData<Long> =
        Pref(key, defaultValue, { "l:$it" }, { it.removePrefix("l:").toLongOrNull() })

    override fun getInt(key: String, defaultValue: Int): PreferenceData<Int> =
        Pref(key, defaultValue, { "i:$it" }, { it.removePrefix("i:").toIntOrNull() })

    override fun getFloat(key: String, defaultValue: Float): PreferenceData<Float> =
        Pref(key, defaultValue, { "f:$it" }, { it.removePrefix("f:").toFloatOrNull() })

    override fun getBoolean(key: String, defaultValue: Boolean): PreferenceData<Boolean> =
        Pref(key, defaultValue, { "b:$it" }, { it.removePrefix("b:").toBooleanStrictOrNull() })

    override fun getStringSet(key: String, defaultValue: Set<String>): PreferenceData<Set<String>> =
        Pref(key, defaultValue,
            { set -> "set:" + set.joinToString("\u0001") },
            { raw -> raw.removePrefix("set:").let { if (it.isEmpty()) emptySet() else it.split("\u0001").toSet() } })

    override fun <T> getObjectFromString(
        key: String, defaultValue: T,
        serializer: (T) -> String, deserializer: (String) -> T,
    ): PreferenceData<T> = Pref(key, defaultValue, { "s:" + serializer(it) }, { deserializer(it.removePrefix("s:")) })

    override fun <T> getObjectFromInt(
        key: String, defaultValue: T,
        serializer: (T) -> Int, deserializer: (Int) -> T,
    ): PreferenceData<T> = Pref(key, defaultValue, { "i:" + serializer(it) },
        { raw -> raw.removePrefix("i:").toIntOrNull()?.let(deserializer) })

    override fun <T> getObjectSetFromStringSet(
        key: String, defaultValue: Set<T>,
        serializer: (T) -> String, deserializer: (String) -> T?,
    ): PreferenceData<Set<T>> = Pref(key, defaultValue,
        { set -> "set:" + set.joinToString("\u0001") { serializer(it) } },
        { raw -> raw.removePrefix("set:").let { s ->
            if (s.isEmpty()) emptySet() else s.split("\u0001").mapNotNull(deserializer).toSet()
        } })

    override fun getAll(): Map<String, *> = HashMap(values)

    /** Rename atomik NTFS kadang AccessDenied (antivirus/indexer): retry 3x, fallback move biasa. */
    private fun atomicReplace(tmp: File, target: File) {
        repeat(3) { attempt ->
            try {
                java.nio.file.Files.move(tmp.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                return
            } catch (_: Exception) {
                if (attempt < 2) Thread.sleep(50)
            }
        }
        try {
            java.nio.file.Files.move(tmp.toPath(), target.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            tmp.copyTo(target, overwrite = true); tmp.delete()
        }
    }

    private fun escape(s: String): String = s
        .replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
        .replace("\u0001", "\\u0001")

    private fun unescape(s: String): String = s
        .replace("\\u0001", "\u0001").replace("\\n", "\n")
        .replace("\\r", "\r").replace("\\t", "\t")
        .replace("\\\"", "\"").replace("\\\\", "\\")
}
