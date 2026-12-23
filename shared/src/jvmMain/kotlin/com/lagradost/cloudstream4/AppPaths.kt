package com.lagradost.cloudstream4

import java.io.File

/** Satu-satunya sumber path desktop. Prefs+cookie di %APPDATA%\CloudStreamDesktop,
 * logs+cache di %LOCALAPPDATA%\CloudStreamDesktop — root beda, tidak dobel,
 * anti-nested (env yang sudah menunjuk folder aplikasi tidak ditambah lagi).
 * Fallback Linux ~/.config + ~/.cache buat test headless. */
object AppPaths {
    const val APP_FOLDER = "CloudStreamDesktop"

    private fun appDir(envValue: String?, fallbackBase: File): File {
        var base = if (!envValue.isNullOrBlank()) File(envValue) else fallbackBase
        // Anti-nyasar: env menunjuk ...\CloudStreamDesktop\logs|cache -> naik ke folder aplikasi.
        if ((base.name == "logs" || base.name == "cache") && base.parentFile?.name == APP_FOLDER) {
            base = base.parentFile
        }
        // Anti-nested: env sudah folder aplikasi -> jangan tambah CloudStreamDesktop lagi.
        val dir = if (base.name == APP_FOLDER) base else File(base, APP_FOLDER)
        return dir.apply { mkdirs() }
    }

    val roamingDir: File by lazy {
        appDir(System.getenv("APPDATA"), File(System.getProperty("user.home"), ".config"))
    }

    val localDir: File by lazy {
        appDir(System.getenv("LOCALAPPDATA"), File(System.getProperty("user.home"), ".cache"))
    }

    val preferencesFile: File get() = File(roamingDir, "preferences.json")
    val cookiesFile: File get() = File(roamingDir, "cookies.json")
    val cacheDir: File get() = File(localDir, "cache").apply { mkdirs() }
    val logsDir: File get() = File(localDir, "logs").apply { mkdirs() }
}
