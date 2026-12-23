package com.lagradost.cloudstream4

import com.mihon.common.preference.PreferenceData
import com.mihon.common.preference.PreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * PreferenceStore persisten desktop: JSON typed di %APPDATA%\CloudStreamDesktop.
 *
 * Format: { "key": { "type": "boolean", "value": true } } — diserialisasi dan
 * di-parse pakai kotlinx.serialization (sudah dipakai :library), BUKAN regex/
 * parser manual. Format lama 1.0.3 ("b:true" dsb.) dimigrasi saat load.
 * File kosong/0 byte = map kosong (bukan rusak). .bak hanya bila parse gagal
 * beneran / root bukan objek JSON. Baca+tulis UTF-8 eksplisit, BOM ditoleransi.
 * Tulis langsung sinkron (tanpa debounce), atomik tmp+rename retry+fallback.
 *
 * Diagnosis 2b: parser regex lama terbukti bisa membaca format b:true;
 * .bak + {} lahir dari exception IO saat load yang ditelan diam-diam lalu
 * flush menulis map kosong menimpa file. Karena itu: exception load sekarang
 * di-log, baca di-retry (kunci antivirus Windows), dan save menolak menimpa
 * file bila load gagal total dan belum ada set() baru.
 */
class DesktopPreferenceStore(private val file: File) : PreferenceStore {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val values = ConcurrentHashMap<String, JsonObject>()
    private val flows = ConcurrentHashMap<String, MutableStateFlow<JsonObject?>>()

    /** Load gagal total (IO/korup): jangan timpa file dengan map kosong. */
    @Volatile private var loadFailed = false

    init { load() }

    private fun envelope(type: String, value: JsonElement): JsonObject = buildJsonObject {
        put("type", type)
        put("value", value)
    }

    private fun load() {
        if (!file.exists()) return
        val text: String = try {
            readUtf8WithRetry()
        } catch (e: Exception) {
            // Gagal baca (kunci file/antivirus/encoding): BUKAN bukti korup.
            // Jangan .bak, jangan reset, jangan timpa. Log exception-nya.
            loadFailed = true
            logError(
                "load read failed, file preserved path=" + file.absolutePath +
                    " error=" + e.javaClass.simpleName + ": " + e.message
            )
            return
        }
        if (text.isBlank()) return // 0 byte/kosong = map kosong, tanpa .bak
        val root: JsonObject = try {
            json.parseToJsonElement(text) as? JsonObject
                ?: throw IllegalStateException("root bukan objek JSON")
        } catch (e: Exception) {
            corrupt(e)
            return
        }
        var migrated = false
        for ((key, element) in root) {
            val normalized = normalize(element)
            if (normalized == null) {
                logWarn("skip entry key='$key' bentuk tidak dikenal path=" + file.absolutePath)
            } else {
                if (normalized !== element) migrated = true
                values[key] = normalized
            }
        }
        if (migrated) {
            val ok = save()
            logInfo("migrated legacy preferences path=" + file.absolutePath + " success=" + ok)
        }
    }

    private fun readUtf8WithRetry(): String {
        var last: Exception? = null
        repeat(3) { attempt ->
            try {
                val bytes = file.readBytes()
                if (bytes.isEmpty()) return ""
                return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
                    .removePrefix("\uFEFF") // BOM Windows ditoleransi
            } catch (e: IOException) {
                last = e
                if (attempt < 2) Thread.sleep(100)
            }
        }
        throw last ?: IOException("read failed")
    }

    /** Hanya bila parse beneran gagal: cadangkan .bak, reset, berisik di log. */
    private fun corrupt(e: Exception) {
        try { file.copyTo(File(file.path + ".bak"), overwrite = true) } catch (_: Exception) {}
        values.clear()
        logError(
            "corrupt preferences backed up to .bak and reset path=" + file.absolutePath +
                " error=" + e.javaClass.simpleName + ": " + e.message
        )
        save()
    }

    /** Normalisasi satu entry ke envelope typed; null = bentuk tidak dikenal. */
    private fun normalize(element: JsonElement): JsonObject? = when (element) {
        is JsonObject -> {
            val type = (element["type"] as? JsonPrimitive)?.contentOrNull
            val value = element["value"]
            if (type in KNOWN_TYPES && value != null) element else null
        }
        is JsonArray -> {
            val items = element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (items.size == element.size) envelope("stringSet", JsonArray(items.map { JsonPrimitive(it) })) else null
        }
        is JsonPrimitive -> when {
            element.isString -> migrateLegacyString(element.content)
                ?: envelope("string", element)
            element.booleanOrNull != null -> envelope("boolean", element)
            element.longOrNull != null -> envelope("long", element)
            element.floatOrNull != null -> envelope("float", element)
            else -> null
        }
        else -> null
    }

    /** Migrasi format manual lama 1.0.3: "b:true", "i:3", "s:teks", "set:a\u0001b". */
    private fun migrateLegacyString(raw: String): JsonObject? {
        val sep = raw.indexOf(':')
        if (sep <= 0) return null
        val rest = raw.substring(sep + 1)
        return when (raw.substring(0, sep)) {
            "b" -> rest.toBooleanStrictOrNull()?.let { envelope("boolean", JsonPrimitive(it)) }
            "i" -> rest.toIntOrNull()?.let { envelope("int", JsonPrimitive(it)) }
            "l" -> rest.toLongOrNull()?.let { envelope("long", JsonPrimitive(it)) }
            "f" -> rest.toFloatOrNull()?.let { envelope("float", JsonPrimitive(it)) }
            "s" -> envelope("string", JsonPrimitive(rest))
            "set" -> envelope(
                "stringSet",
                JsonArray(if (rest.isEmpty()) emptyList() else rest.split("\u0001").map { JsonPrimitive(it) })
            )
            else -> null
        }
    }

    /** Tulis sinkron sekarang (dipanggil saat aplikasi ditutup). */
    @Synchronized
    fun flush() { save() }

    @Synchronized
    private fun save(): Boolean {
        if (loadFailed && values.isEmpty()) {
            logError("save skipped: load failed earlier, refusing to overwrite path=" + file.absolutePath)
            return false
        }
        return try {
            file.parentFile?.mkdirs()
            val root = JsonObject(values.entries.sortedBy { it.key }.associate { it.key to it.value })
            val text = json.encodeToString(JsonObject.serializer(), root) + "\n"
            val tmp = File(file.path + ".tmp")
            tmp.writeBytes(text.toByteArray(StandardCharsets.UTF_8))
            atomicReplace(tmp, file)
            loadFailed = false
            true
        } catch (e: Exception) {
            logError(
                "save failed path=" + file.absolutePath +
                    " error=" + e.javaClass.simpleName + ": " + e.message
            )
            false
        }
    }

    /** Bukti file terbentuk sejak start + log key persis yang dibaca. */
    @Synchronized
    fun ensureFileAndLogStartup(key: String) {
        val existed = file.exists()
        if ((!existed || file.length() == 0L) && !loadFailed) save()
        logInfo(
            "startup read key='" + key + "' value=" + values[key]?.get("value") +
                " path=" + file.absolutePath + " existed=" + existed +
                " existsNow=" + file.exists() + " loadFailed=" + loadFailed
        )
    }

    private fun flowFor(key: String): MutableStateFlow<JsonObject?> =
        flows.getOrPut(key) { MutableStateFlow(values[key]) }

    private inner class Pref<T>(
        private val key: String,
        private val defaultValue: T,
        private val type: String,
        private val encode: (T) -> JsonElement,
        private val decode: (JsonElement) -> T?,
    ) : PreferenceData<T> {
        override fun key(): String = key
        override fun get(): T {
            val env = values[key] ?: return defaultValue
            val envType = (env["type"] as? JsonPrimitive)?.contentOrNull
            val raw = env["value"] ?: return defaultValue
            val numeric = setOf("int", "long", "float")
            if (envType != type && !(envType in numeric && type in numeric)) return defaultValue
            return runCatching { decode(raw) }.getOrNull() ?: defaultValue
        }
        override fun isSet(): Boolean = values.containsKey(key)
        override fun delete() {
            values.remove(key); flowFor(key).value = null
            synchronized(this@DesktopPreferenceStore) { save() }
        }
        override fun defaultValue(): T = defaultValue
        override fun changes(): Flow<T> =
            kotlinx.coroutines.flow.flow {
                flowFor(key).collect { emit(get()) }
            }
        override fun stateIn(scope: CoroutineScope): StateFlow<T> {
            return changes().stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, get())
        }
        override fun set(value: T) {
            val env = envelope(type, encode(value))
            values[key] = env
            flowFor(key).value = env
            // Tulis langsung sinkron tanpa debounce: data kecil, proses
            // Windows bisa mati sebelum coroutine debounce kelar.
            val ok = synchronized(this@DesktopPreferenceStore) { save() }
            logInfo("set key='" + key + "' type=" + type + " path=" + file.absolutePath + " success=" + ok)
        }
    }

    override fun getString(key: String, defaultValue: String): PreferenceData<String> =
        Pref(key, defaultValue, "string", { JsonPrimitive(it) },
            { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content })

    override fun getLong(key: String, defaultValue: Long): PreferenceData<Long> =
        Pref(key, defaultValue, "long", { JsonPrimitive(it) },
            { (it as? JsonPrimitive)?.longOrNull })

    override fun getInt(key: String, defaultValue: Int): PreferenceData<Int> =
        Pref(key, defaultValue, "int", { JsonPrimitive(it) },
            { (it as? JsonPrimitive)?.intOrNull })

    override fun getFloat(key: String, defaultValue: Float): PreferenceData<Float> =
        Pref(key, defaultValue, "float", { JsonPrimitive(it) },
            { (it as? JsonPrimitive)?.floatOrNull })

    override fun getBoolean(key: String, defaultValue: Boolean): PreferenceData<Boolean> =
        Pref(key, defaultValue, "boolean", { JsonPrimitive(it) },
            { (it as? JsonPrimitive)?.booleanOrNull })

    override fun getStringSet(key: String, defaultValue: Set<String>): PreferenceData<Set<String>> =
        Pref(key, defaultValue, "stringSet",
            { set -> JsonArray(set.map { JsonPrimitive(it) }) },
            { raw -> (raw as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() })

    override fun <T> getObjectFromString(
        key: String, defaultValue: T,
        serializer: (T) -> String, deserializer: (String) -> T,
    ): PreferenceData<T> = Pref(key, defaultValue, "string",
        { JsonPrimitive(serializer(it)) },
        { raw -> (raw as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.let(deserializer) })

    override fun <T> getObjectFromInt(
        key: String, defaultValue: T,
        serializer: (T) -> Int, deserializer: (Int) -> T,
    ): PreferenceData<T> = Pref(key, defaultValue, "int",
        { JsonPrimitive(serializer(it)) },
        { raw -> (raw as? JsonPrimitive)?.intOrNull?.let(deserializer) })

    override fun <T> getObjectSetFromStringSet(
        key: String, defaultValue: Set<T>,
        serializer: (T) -> String, deserializer: (String) -> T?,
    ): PreferenceData<Set<T>> = Pref(key, defaultValue, "stringSet",
        { set -> JsonArray(set.map { JsonPrimitive(serializer(it)) }) },
        { raw -> (raw as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.mapNotNull(deserializer)?.toSet() })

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

    private fun logInfo(msg: String) {
        try { com.lagradost.api.Log.i("DesktopPrefs", msg) } catch (_: Exception) {}
    }
    private fun logWarn(msg: String) {
        try { com.lagradost.api.Log.w("DesktopPrefs", msg) } catch (_: Exception) {}
    }
    private fun logError(msg: String) {
        try { com.lagradost.api.Log.e("DesktopPrefs", msg) } catch (_: Exception) {}
    }

    private companion object {
        val KNOWN_TYPES = setOf("string", "long", "int", "float", "boolean", "stringSet")
    }
}
