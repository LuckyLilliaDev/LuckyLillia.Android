package io.luckylillia.android.runtime

enum class BotStatus {
    STOPPED,
    EXTRACTING,
    STARTING,
    RUNNING,
    STOPPING,
    ERROR,
}

data class BundledPluginManifest(
    val name: String,
    val version: String,
    val archive: String,
    val sha256: String,
    /** `"overlay"` updates only when already installed (preserving native `node_modules`); `"full"` installs fresh or overlays. */
    val mode: String = "overlay",
)

data class BundleManifest(
    val schemaVersion: Int,
    val generatedAt: String,
    val nodeVersion: String,
    val nodeSha256: String,
    val botVersion: String,
    val botArchive: String,
    val botSha256: String,
    val tlsAsset: String,
    val tlsSha256: String,
    val plugins: List<BundledPluginManifest> = emptyList(),
)

data class RuntimeSnapshot(
    val status: BotStatus = BotStatus.STOPPED,
    val pid: Int? = null,
    val host: String = "127.0.0.1",
    val port: Int = 3080,
    val startedAtMillis: Long? = null,
    val statusMessage: String = "已停止",
    val errorMessage: String? = null,
    val bundle: BundleManifest? = null,
) {
    val localWebUiUrl: String
        get() = "http://127.0.0.1:$port/"

    val isActive: Boolean
        get() = status == BotStatus.EXTRACTING || status == BotStatus.STARTING || status == BotStatus.RUNNING

    val isBusy: Boolean
        get() = status == BotStatus.EXTRACTING || status == BotStatus.STARTING || status == BotStatus.STOPPING
}
