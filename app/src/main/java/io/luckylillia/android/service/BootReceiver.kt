package io.luckylillia.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.luckylillia.android.data.AppSettings

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val settings = AppSettings(context).current
        if (!settings.autoStartOnBoot) return

        runCatching {
            BotForegroundService.startBot(context)
        }.onFailure { err ->
            Log.w(TAG, "开机自启动前台服务被系统限制: ${err.message}")
        }
    }

    companion object {
        private const val TAG = "LLBotBootReceiver"
    }
}
