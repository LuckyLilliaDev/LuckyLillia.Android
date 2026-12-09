package io.luckylillia.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.MimeTypeMap
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import io.luckylillia.android.service.BotForegroundService
import io.luckylillia.android.ui.MainScreen
import io.luckylillia.android.ui.MainTab
import io.luckylillia.android.ui.theme.LuckyLilliaTheme

class MainActivity : ComponentActivity() {

    private val app: LuckyLilliaApp
        get() = application as LuckyLilliaApp

    private val selectedTabState = mutableStateOf(MainTab.WEBUI)
    private val menuExpandedState = mutableStateOf(false)
    private val batteryExemptState = mutableStateOf(false)
    private val notificationGrantedState = mutableStateOf(true)

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationGrantedState.value = granted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFileCallback
        pendingFileCallback = null
        if (callback == null) return@registerForActivityResult

        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            ?: result.data?.clipData?.let { clip ->
                Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
            }
        callback.onReceiveValue(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        refreshSystemPermissions()
        handleLaunchIntent(intent, isInitialCreate = savedInstanceState == null)

        setContent {
            LuckyLilliaTheme {
                MainScreen(
                    app = app,
                    selectedTab = selectedTabState.value,
                    onSelectTab = { selectedTabState.value = it },
                    isMenuExpanded = menuExpandedState.value,
                    onSetMenuExpanded = { menuExpandedState.value = it },
                    batteryExempt = batteryExemptState.value,
                    notificationGranted = notificationGrantedState.value,
                    onRequestBatteryExemption = { requestBatteryOptimizationExemption() },
                    onRequestNotificationPermission = { requestNotificationPermission() },
                    onShowFileChooser = { callback, params -> launchFileChooser(callback, params) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent, isInitialCreate = false)
    }

    override fun onResume() {
        super.onResume()
        refreshSystemPermissions()
    }

    private fun handleLaunchIntent(intent: Intent?, isInitialCreate: Boolean) {
        if (intent != null) {
            if (intent.hasExtra(EXTRA_WEBUI_PORT)) {
                val port = intent.getIntExtra(EXTRA_WEBUI_PORT, -1)
                if (port in 1..65535) {
                    app.settings.setWebuiPort(port)
                }
            }
            if (intent.hasExtra(EXTRA_ALLOW_LAN)) {
                app.settings.setAllowLan(intent.getBooleanExtra(EXTRA_ALLOW_LAN, false))
            }
            intent.getStringExtra(EXTRA_TAB)?.let { tabName ->
                MainTab.fromRoute(tabName)?.let { selectedTabState.value = it }
            }
            if (intent.hasExtra(EXTRA_SHOW_MENU)) {
                menuExpandedState.value = intent.getBooleanExtra(EXTRA_SHOW_MENU, false)
            }
            if (intent.getBooleanExtra(EXTRA_AUTO_START, false)) {
                BotForegroundService.startBot(this)
                return
            }
        }

        if (isInitialCreate && app.settings.current.autoStartOnLaunch && !app.processManager.state.value.isActive) {
            BotForegroundService.startBot(this)
        }
    }

    private fun refreshSystemPermissions() {
        val pm = getSystemService(PowerManager::class.java)
        batteryExemptState.value = pm?.isIgnoringBatteryOptimizations(packageName) == true

        notificationGrantedState.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationExemption() {
        runCatching {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }.onFailure {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun launchFileChooser(
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams?,
    ): Boolean {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = callback

        val chooserIntent = buildFileChooserIntent(params)

        return runCatching {
            fileChooserLauncher.launch(chooserIntent)
            true
        }.getOrElse {
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
            false
        }
    }

    /**
     * Builds a file-picker intent that supports multiple `accept` entries and non-standard
     * extensions (such as `.tgz` / `.tar.gz`). Android's default [WebChromeClient.FileChooserParams.createIntent]
     * only applies `acceptTypes[0]`, causing `<input accept=".zip,.tgz,.tar.gz">` to filter strictly
     * to `application/zip` and hide `.tgz` / `.tar.gz` files in DocumentsUI.
     */
    private fun buildFileChooserIntent(params: WebChromeClient.FileChooserParams?): Intent {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            if (params?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
        }

        val rawTokens = params?.acceptTypes
            ?.flatMap { it.split(',') }
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

        if (rawTokens.isEmpty() || rawTokens.any { it == "*" || it == "*/*" }) {
            intent.type = "*/*"
            return intent
        }

        val mimeMap = MimeTypeMap.getSingleton()
        val resolved = linkedSetOf<String>()
        var needsWildcard = false

        for (token in rawTokens) {
            if ('/' in token) {
                resolved += token
            } else if (token.startsWith('.')) {
                val ext = token.removePrefix(".")
                // Compound extensions (e.g. .tar.gz) and archive extensions like .tgz have
                // inconsistent MIME mappings across Android OEMs; fall back to */* so valid
                // files are never hidden by DocumentsUI.
                if (ext.isEmpty() || '.' in ext || ext in AMBIGUOUS_ARCHIVE_EXTENSIONS) {
                    needsWildcard = true
                    break
                }
                val mime = mimeMap.getMimeTypeFromExtension(ext)
                if (mime.isNullOrBlank()) {
                    needsWildcard = true
                    break
                }
                resolved += mime
            } else {
                needsWildcard = true
                break
            }
        }

        when {
            needsWildcard || resolved.isEmpty() -> intent.type = "*/*"
            resolved.size == 1 -> intent.type = resolved.first()
            else -> {
                intent.type = "*/*"
                intent.putExtra(Intent.EXTRA_MIME_TYPES, resolved.toTypedArray())
            }
        }
        return intent
    }

    companion object {
        const val EXTRA_AUTO_START = "auto_start"
        const val EXTRA_WEBUI_PORT = "webui_port"
        const val EXTRA_ALLOW_LAN = "allow_lan"
        const val EXTRA_TAB = "tab"
        const val EXTRA_SHOW_MENU = "show_menu"

        private val AMBIGUOUS_ARCHIVE_EXTENSIONS = setOf("tgz", "gz", "tar", "bz2", "xz", "7z", "rar")
    }
}
