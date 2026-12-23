package com.lagradost.api

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * Log desktop (2b): println + file async %LOCALAPPDATA%\CloudStreamDesktop\logs.
 * Rotasi harian, maks 5 MB per file, simpan 7 file. Gagal tulis log tidak
 * boleh menjatuhkan aplikasi.
 */
actual object Log {
    private const val MAX_BYTES = 5L * 1024 * 1024
    private const val KEEP_FILES = 7
    private val dayFormat = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val tsFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "desktop-log-writer").apply { isDaemon = true }
    }

    init {
        // Flush antrean log saat proses ditutup/dibunuh (Task Manager).
        Runtime.getRuntime().addShutdownHook(Thread {
            try {
                executor.shutdown()
                executor.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: Exception) {}
        })
    }

    private fun logsDir(): File {
        val localAppData = System.getenv("LOCALAPPDATA")
        val base = if (!localAppData.isNullOrBlank()) File(localAppData)
        else File(System.getProperty("user.home"), ".cache")
        return File(base, "CloudStreamDesktop/logs").apply { mkdirs() }
    }

    private fun write(level: String, tag: String, message: String) {
        println("$level $tag: $message")
        executor.execute {
            try {
                val dir = logsDir()
                val today = LocalDate.now().format(dayFormat)
                var file = File(dir, "app-$today.log")
                if (file.exists() && file.length() >= MAX_BYTES) {
                    file = File(dir, "app-$today-1.log")
                }
                val line = "${LocalDateTime.now().format(tsFormat)} $level $tag: $message\n"
                file.appendText(line, Charsets.UTF_8)
                // Rotasi: simpan 7 file terbaru.
                dir.listFiles { f -> f.name.startsWith("app-") && f.name.endsWith(".log") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(KEEP_FILES)
                    ?.forEach { it.delete() }
            } catch (_: Exception) { /* log tidak boleh crash aplikasi */ }
        }
    }

    actual fun d(tag: String, message: String) = write("DEBUG", tag, message)
    actual fun i(tag: String, message: String) = write("INFO", tag, message)
    actual fun w(tag: String, message: String) = write("WARNING", tag, message)
    actual fun e(tag: String, message: String) = write("ERROR", tag, message)
}
