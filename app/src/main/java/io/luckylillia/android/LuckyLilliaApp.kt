package io.luckylillia.android

import android.app.Application
import io.luckylillia.android.data.AppSettings
import io.luckylillia.android.runtime.LogBuffer
import io.luckylillia.android.runtime.NodeProcessManager
import io.luckylillia.android.service.BotForegroundService

class LuckyLilliaApp : Application() {

    lateinit var settings: AppSettings
        private set

    lateinit var logBuffer: LogBuffer
        private set

    lateinit var processManager: NodeProcessManager
        private set

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        logBuffer = LogBuffer(this)
        processManager = NodeProcessManager(this, settings, logBuffer)
        BotForegroundService.ensureNotificationChannel(this)
    }
}
