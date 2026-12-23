package app.cooloo.android.data.repo

import android.content.Context
import android.content.SharedPreferences
import app.cooloo.android.protocol.CoolooConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { SYSTEM, DARK, LIGHT }

data class AppSettings(
    val host: String = CoolooConnection.DEFAULT_HOST,
    val port: Int = CoolooConnection.DEFAULT_PORT,
    val keepAliveEnabled: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val cachedNick: String? = null
)

class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("cooloo_prefs", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun load(): AppSettings {
        val themeStr = prefs.getString("theme_mode", ThemeMode.DARK.name)
        val theme = runCatching { ThemeMode.valueOf(themeStr ?: ThemeMode.DARK.name) }
            .getOrDefault(ThemeMode.DARK)
        return AppSettings(
            host = prefs.getString("host", CoolooConnection.DEFAULT_HOST)
                ?: CoolooConnection.DEFAULT_HOST,
            port = prefs.getInt("port", CoolooConnection.DEFAULT_PORT),
            keepAliveEnabled = prefs.getBoolean("keep_alive", false),
            themeMode = theme,
            cachedNick = prefs.getString("cached_nick", null)
        )
    }

    fun updateServer(host: String, port: Int) {
        val cleanHost = host.trim().ifEmpty { CoolooConnection.DEFAULT_HOST }
        val validPort = if (port in 1..65535) port else CoolooConnection.DEFAULT_PORT
        prefs.edit()
            .putString("host", cleanHost)
            .putInt("port", validPort)
            .apply()
        _settings.value = load()
    }

    fun setKeepAliveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("keep_alive", enabled).apply()
        _settings.value = load()
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString("theme_mode", mode.name).apply()
        _settings.value = load()
    }

    fun setCachedNick(nick: String?) {
        prefs.edit().putString("cached_nick", nick).apply()
        _settings.value = load()
    }
}
