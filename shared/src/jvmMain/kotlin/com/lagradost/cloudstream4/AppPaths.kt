package com.lagradost.cloudstream4

import java.io.File

/** Satu-satunya sumber path desktop. Windows wajib env APPDATA/LOCALAPPDATA;
 * fallback Linux ~/.config + ~/.cache buat test headless. */
object AppPaths {
    const val APP_FOLDER = "CloudStreamDesktop"

    val roamingDir: File by lazy {
        val appData = System.getenv("APPDATA")
        val base = if (!appData.isNullOrBlank()) File(appData)
        else File(System.getProperty("user.home"), ".config")
        File(base, APP_FOLDER).apply { mkdirs() }
    }

    val localDir: File by lazy {
        val localAppData = System.getenv("LOCALAPPDATA")
        val base = if (!localAppData.isNullOrBlank()) File(localAppData)
        else File(System.getProperty("user.home"), ".cache")
        File(base, APP_FOLDER).apply { mkdirs() }
    }

    val preferencesFile: File get() = File(roamingDir, "preferences.json")
    val cookiesFile: File get() = File(roamingDir, "cookies.json")
    val cacheDir: File get() = File(localDir, "cache").apply { mkdirs() }
    val logsDir: File get() = File(localDir, "logs").apply { mkdirs() }
}
