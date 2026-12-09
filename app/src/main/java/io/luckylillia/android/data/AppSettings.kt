package io.luckylillia.android.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BotSettings(
    val webuiPort: Int = DEFAULT_PORT,
    val allowLan: Boolean = false,
    val autoStartOnLaunch: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    val keepAliveWakeLock: Boolean = true,
    val floatingHandleOnRight: Boolean = true,
    val floatingHandleVerticalFraction: Float = DEFAULT_HANDLE_VERTICAL_FRACTION,
) {
    val bindHost: String
        get() = if (allowLan) "0.0.0.0" else "127.0.0.1"

    companion object {
        const val DEFAULT_PORT = 3080
        const val DEFAULT_HANDLE_VERTICAL_FRACTION = 0.72f
    }
}

class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(read())
    val state: StateFlow<BotSettings> = _state.asStateFlow()

    val current: BotSettings
        get() = _state.value

    private fun read(): BotSettings = BotSettings(
        webuiPort = prefs.getInt(KEY_WEBUI_PORT, BotSettings.DEFAULT_PORT).coerceIn(1, 65535),
        allowLan = prefs.getBoolean(KEY_ALLOW_LAN, false),
        autoStartOnLaunch = prefs.getBoolean(KEY_AUTO_START_LAUNCH, false),
        autoStartOnBoot = prefs.getBoolean(KEY_AUTO_START_BOOT, false),
        keepAliveWakeLock = prefs.getBoolean(KEY_KEEP_ALIVE_WAKELOCK, true),
        floatingHandleOnRight = prefs.getBoolean(KEY_HANDLE_ON_RIGHT, true),
        floatingHandleVerticalFraction = prefs
            .getFloat(KEY_HANDLE_VERTICAL_FRACTION, BotSettings.DEFAULT_HANDLE_VERTICAL_FRACTION)
            .coerceIn(0.10f, 0.88f),
    )

    fun update(transform: (BotSettings) -> BotSettings) {
        val next = transform(_state.value).let {
            it.copy(
                webuiPort = it.webuiPort.coerceIn(1, 65535),
                floatingHandleVerticalFraction = it.floatingHandleVerticalFraction.coerceIn(0.10f, 0.88f),
            )
        }
        prefs.edit()
            .putInt(KEY_WEBUI_PORT, next.webuiPort)
            .putBoolean(KEY_ALLOW_LAN, next.allowLan)
            .putBoolean(KEY_AUTO_START_LAUNCH, next.autoStartOnLaunch)
            .putBoolean(KEY_AUTO_START_BOOT, next.autoStartOnBoot)
            .putBoolean(KEY_KEEP_ALIVE_WAKELOCK, next.keepAliveWakeLock)
            .putBoolean(KEY_HANDLE_ON_RIGHT, next.floatingHandleOnRight)
            .putFloat(KEY_HANDLE_VERTICAL_FRACTION, next.floatingHandleVerticalFraction)
            .apply()
        _state.value = next
    }

    fun setWebuiPort(port: Int) = update { it.copy(webuiPort = port) }
    fun setAllowLan(enabled: Boolean) = update { it.copy(allowLan = enabled) }
    fun setAutoStartOnLaunch(enabled: Boolean) = update { it.copy(autoStartOnLaunch = enabled) }
    fun setAutoStartOnBoot(enabled: Boolean) = update { it.copy(autoStartOnBoot = enabled) }
    fun setKeepAliveWakeLock(enabled: Boolean) = update { it.copy(keepAliveWakeLock = enabled) }
    fun setFloatingHandlePosition(onRight: Boolean, verticalFraction: Float) = update {
        it.copy(
            floatingHandleOnRight = onRight,
            floatingHandleVerticalFraction = verticalFraction,
        )
    }

    companion object {
        private const val PREFS_NAME = "llbot_android_settings"
        private const val KEY_WEBUI_PORT = "webui_port"
        private const val KEY_ALLOW_LAN = "allow_lan"
        private const val KEY_AUTO_START_LAUNCH = "auto_start_on_launch"
        private const val KEY_AUTO_START_BOOT = "auto_start_on_boot"
        private const val KEY_KEEP_ALIVE_WAKELOCK = "keep_alive_wakelock"
        private const val KEY_HANDLE_ON_RIGHT = "floating_handle_on_right"
        private const val KEY_HANDLE_VERTICAL_FRACTION = "floating_handle_vertical_fraction"
    }
}
