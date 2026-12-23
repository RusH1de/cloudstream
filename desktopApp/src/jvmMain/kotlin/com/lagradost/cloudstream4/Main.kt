package com.lagradost.cloudstream4

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.lagradost.cloudstream4.compose.BlackButton
import com.lagradost.cloudstream4.compose.LocalFocusOutlineDefault
import com.lagradost.cloudstream4.compose.WhiteButton
import com.lagradost.cloudstream4.generated.resources.Res
import com.lagradost.cloudstream4.generated.resources.app_name
import com.lagradost.cloudstream4.generated.resources.default_icon
import com.lagradost.cloudstream4.generated.resources.preview
import com.lagradost.cloudstream4.theme.CloudStreamTheme
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import com.lagradost.api.Log
import com.mihon.presentation.settings.widget.SwitchPreferenceWidget
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

fun main() {
    // 2b: pastikan folder prefs/cookie + logs terbentuk sejak start.
    AppPaths.roamingDir.mkdirs()
    AppPaths.logsDir.mkdirs()
    AppPaths.cacheDir.mkdirs()
    Log.i(
        "Desktop",
        "CloudStream desktop start version=1.0.5 dataDir=" + AppPaths.roamingDir.absolutePath +
            " prefsFile=" + AppPaths.preferencesFile.absolutePath +
            " logsDir=" + AppPaths.logsDir.absolutePath +
            " appdataEnv=" + (System.getenv("APPDATA") ?: "<null>") +
            " localAppdataEnv=" + (System.getenv("LOCALAPPDATA") ?: "<null>")
    )
    initDesktopPreferences()
    application {
    Window(
        onCloseRequest = {
            // Flush preference sebelum keluar: save ter-debounce 300ms,
            // tanpa ini toggle yang baru diubah bisa hilang saat ditutup.
            flushDesktopPreferences()
            exitApplication()
        },
        title = stringResource(Res.string.app_name),
        icon = painterResource(Res.drawable.default_icon)
    ) {
        CloudStreamTheme(mode = CloudStreamThemeMode.Dark) {
            CompositionLocalProvider(LocalFocusOutlineDefault provides false) {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground
                ) {
                    Column {
                        Text("Hello, World!")
                        Row {
                            WhiteButton("Hello in White") {
                            }
                            BlackButton("Hello in Black") {
                            }
                        }
                        // Toggle stub terhubung ke preference persisten asli
                        // (DesktopPreferenceStore JSON %APPDATA%), bukan
                        // remember lokal: nilai bertahan sesudah restart.
                        val settings = rememberAppSettings()
                        val togglePref = settings.ui.showClock
                        // Tanpa state lokal terpisah: UI membaca langsung
                        // dari store lewat changes(), handler menulis
                        // langsung ke store.
                        val checked by togglePref.changes().collectAsState(initial = togglePref.get())
                        remember { Log.i("Desktop", "toggle startup read key='" + togglePref.key() + "' value=" + togglePref.get()); true }
                        SwitchPreferenceWidget(
                            title = "hello", subtitle = "world", icon = painterResource(
                                Res.drawable.preview
                            ),
                            checked = checked,
                            onCheckedChanged = {
                                // Langsung store.set (tulis sinkron di
                                // dalam set), bukan nunggu recomposition.
                                togglePref.set(it)
                                Log.i("Desktop", "toggle written key='" + togglePref.key() + "' value=" + it)
                            }
                        )
                    }
                }
            }

        }
    }
}
}
