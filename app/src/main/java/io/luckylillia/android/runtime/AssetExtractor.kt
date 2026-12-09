package io.luckylillia.android.runtime

import android.content.Context
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * Unpacks bundled LLBot runtime assets (`llbot-dist.zip` and `tls/cert.pem`) on first launch
 * or whenever `bundle-manifest.json` hashes change.
 *
 * Strictly preserves user data (`filesDir/data/instances`, configs, databases, and all
 * user-installed plugins under `filesDir/data/plugins`).
 */
object AssetExtractor {

    private const val MANIFEST_ASSET = "bundle-manifest.json"
    private const val STATE_FILE_NAME = ".extracted-state.json"

    fun readManifest(context: Context): BundleManifest? = runCatching {
        val raw = context.assets.open(MANIFEST_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        parseManifest(JSONObject(raw))
    }.getOrNull()

    @Throws(IOException::class)
    fun ensureExtracted(context: Context, log: LogBuffer): BundleManifest {
        val manifestText = context.assets.open(MANIFEST_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val manifest = parseManifest(JSONObject(manifestText))

        val runtimeDir = File(context.filesDir, "runtime").apply { mkdirs() }
        val dataDir = File(context.filesDir, "data").apply { mkdirs() }
        File(dataDir, "logs").mkdirs()
        File(dataDir, "state").mkdirs()
        File(dataDir, "plugins").mkdirs()
        File(context.cacheDir, "llbot-tmp").mkdirs()

        val stateFile = File(runtimeDir, STATE_FILE_NAME)
        val savedState = readStateJson(stateFile)
        var stateChanged = false

        // 1. LLBot dist bundle -> filesDir/runtime/dist
        val distDir = File(runtimeDir, "dist")
        val distEntry = File(distDir, "llbot.js")
        if (savedState.optString("botSha256") != manifest.botSha256 || !distEntry.isFile) {
            log.system("正在解压 LLBot 核心运行时 (v${manifest.botVersion})…")
            extractZipAtomically(
                context = context,
                assetPath = manifest.botArchive,
                targetDir = distDir,
                stagingDir = File(runtimeDir, "dist.staging"),
            )
            savedState.put("botSha256", manifest.botSha256)
            savedState.put("botVersion", manifest.botVersion)
            stateChanged = true
            log.system("LLBot 核心运行时解压完成")
        }

        // 2. TLS CA bundle -> filesDir/runtime/tls/cert.pem
        val tlsDir = File(runtimeDir, "tls").apply { mkdirs() }
        val certFile = File(tlsDir, "cert.pem")
        if (savedState.optString("tlsSha256") != manifest.tlsSha256 || !certFile.isFile) {
            log.system("正在同步 TLS 根证书包…")
            val tmpCert = File(tlsDir, "cert.pem.tmp")
            context.assets.open(manifest.tlsAsset).use { input ->
                FileOutputStream(tmpCert).use { output ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                }
            }
            if (certFile.exists()) certFile.delete()
            if (!tmpCert.renameTo(certFile)) {
                tmpCert.copyTo(certFile, overwrite = true)
                tmpCert.delete()
            }
            savedState.put("tlsSha256", manifest.tlsSha256)
            stateChanged = true
        }

        // 3. Optional bundled plugin packages -> filesDir/data/plugins/<name>
        //    - mode="overlay": updates only when already installed (strictly preserving `node_modules/`
        //      such as Android arm64 native binaries).
        //    - mode="full": installs into `data/plugins/<name>` if absent, or overlays in-place if
        //      already installed (still preserving any existing `node_modules/`).
        //    Never downgrades a newer version installed from the Plugin Market.
        if (manifest.plugins.isNotEmpty()) {
            val pluginsRoot = File(dataDir, "plugins")
            val pluginsCanonical = pluginsRoot.canonicalPath + File.separator
            val savedPlugins = savedState.optJSONObject("plugins") ?: JSONObject().also {
                savedState.put("plugins", it)
            }

            for (plugin in manifest.plugins) {
                val pluginTargetDir = File(pluginsRoot, plugin.name)
                if (!pluginTargetDir.canonicalPath.startsWith(pluginsCanonical)) continue

                val installedPkg = File(pluginTargetDir, "package.json")
                val installedNodeModules = File(pluginTargetDir, "node_modules")
                val alreadyInstalled = installedPkg.isFile || installedNodeModules.isDirectory
                val pluginState = savedPlugins.optJSONObject(plugin.name)
                val savedSha = pluginState?.optString("sha256", "")
                    ?.ifEmpty { null }
                    // Back-compat with prior single-plugin state key
                    ?: if (plugin.name == "@luckylillia-dev/plugin-nt-protocol") {
                        savedState.optString("ntProtocolSha256", "").ifEmpty { null }
                    } else {
                        null
                    }
                val alreadyApplied = savedSha == plugin.sha256 && File(pluginTargetDir, "lib/index.js").isFile

                if (!alreadyInstalled && plugin.mode != "full") {
                    log.system("未检测到已安装的 ${plugin.name}，跳过内嵌补丁覆盖")
                    continue
                }
                if (alreadyApplied) continue

                val installedVersion = readInstalledVersion(installedPkg)
                if (installedVersion != null && plugin.version.isNotEmpty() &&
                    compareSemver(installedVersion, plugin.version) > 0
                ) {
                    log.system("已安装更新版本 ${plugin.name} (v$installedVersion > v${plugin.version})，保留当前插件")
                    savedPlugins.put(
                        plugin.name,
                        JSONObject().put("sha256", plugin.sha256).put("version", installedVersion),
                    )
                    stateChanged = true
                    continue
                }

                val actionLabel = if (alreadyInstalled) "同步内嵌插件" else "安装内嵌插件"
                log.system("正在$actionLabel ${plugin.name} (v${plugin.version})…")
                val safeStagingName = "plugin-${plugin.archive.removeSuffix(".zip")}.staging"
                overlayZipPreservingNodeModules(
                    context = context,
                    assetPath = plugin.archive,
                    targetDir = pluginTargetDir,
                    stagingDir = File(runtimeDir, safeStagingName),
                )
                savedPlugins.put(
                    plugin.name,
                    JSONObject().put("sha256", plugin.sha256).put("version", plugin.version),
                )
                stateChanged = true
                log.system("内嵌插件 ${plugin.name} 同步完成")
            }
        }

        if (stateChanged) {
            savedState.put("schemaVersion", manifest.schemaVersion)
            savedState.put("nodeVersion", manifest.nodeVersion)
            savedState.put("generatedAt", manifest.generatedAt)
            writeStateJson(stateFile, savedState)
        }

        return manifest
    }

    private fun extractZipAtomically(
        context: Context,
        assetPath: String,
        targetDir: File,
        stagingDir: File,
    ) {
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        stagingDir.mkdirs()

        val stagingCanonical = stagingDir.canonicalPath + File.separator
        val buffer = ByteArray(64 * 1024)

        try {
            context.assets.open(assetPath).use { raw ->
                ZipInputStream(BufferedInputStream(raw, 64 * 1024)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val normalizedName = entry.name.replace('\\', '/').trimStart('/')
                        if (normalizedName.isNotEmpty()) {
                            val outFile = File(stagingDir, normalizedName)
                            val outCanonical = outFile.canonicalPath
                            if (!outCanonical.startsWith(stagingCanonical) && outCanonical != stagingDir.canonicalPath) {
                                throw IOException("拒绝非法压缩包路径: ${entry.name}")
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    while (true) {
                                        val read = zis.read(buffer)
                                        if (read <= 0) break
                                        fos.write(buffer, 0, read)
                                    }
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            throw t
        }

        val backupDir = File(targetDir.parentFile, ".${targetDir.name}.old")
        if (backupDir.exists()) backupDir.deleteRecursively()

        val hadExisting = targetDir.exists()
        if (hadExisting && !targetDir.renameTo(backupDir)) {
            targetDir.deleteRecursively()
        }

        if (!stagingDir.renameTo(targetDir)) {
            if (backupDir.exists() && !targetDir.exists()) {
                backupDir.renameTo(targetDir)
            }
            stagingDir.deleteRecursively()
            throw IOException("无法原子替换目录: ${targetDir.absolutePath}")
        }

        if (backupDir.exists()) {
            backupDir.deleteRecursively()
        }
    }

    /**
     * Extracts [assetPath] into [stagingDir], then replaces each top-level entry in [targetDir]
     * one by one while NEVER modifying or deleting `node_modules/` or unrelated files.
     */
    private fun overlayZipPreservingNodeModules(
        context: Context,
        assetPath: String,
        targetDir: File,
        stagingDir: File,
    ) {
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        stagingDir.mkdirs()

        val stagingCanonical = stagingDir.canonicalPath + File.separator
        val buffer = ByteArray(64 * 1024)

        try {
            context.assets.open(assetPath).use { raw ->
                ZipInputStream(BufferedInputStream(raw, 64 * 1024)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val normalizedName = entry.name.replace('\\', '/').trimStart('/')
                        if (normalizedName.isNotEmpty() &&
                            normalizedName != "node_modules" &&
                            !normalizedName.startsWith("node_modules/")
                        ) {
                            val outFile = File(stagingDir, normalizedName)
                            val outCanonical = outFile.canonicalPath
                            if (!outCanonical.startsWith(stagingCanonical) && outCanonical != stagingDir.canonicalPath) {
                                throw IOException("拒绝非法压缩包路径: ${entry.name}")
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    while (true) {
                                        val read = zis.read(buffer)
                                        if (read <= 0) break
                                        fos.write(buffer, 0, read)
                                    }
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }

            targetDir.mkdirs()
            val stagedEntries = stagingDir.listFiles()?.sortedBy { it.name } ?: emptyList()
            for (staged in stagedEntries) {
                if (staged.name == "node_modules") continue
                val dest = File(targetDir, staged.name)
                if (staged.isDirectory) {
                    val backup = File(targetDir, ".${staged.name}.old")
                    if (backup.exists()) backup.deleteRecursively()
                    val hadDest = dest.exists()
                    if (hadDest && !dest.renameTo(backup)) {
                        dest.deleteRecursively()
                    }
                    if (!staged.renameTo(dest)) {
                        staged.copyRecursively(dest, overwrite = true)
                    }
                    if (backup.exists()) backup.deleteRecursively()
                } else {
                    val tmp = File(targetDir, ".${staged.name}.tmp")
                    if (tmp.exists()) tmp.delete()
                    if (!staged.renameTo(tmp)) {
                        staged.copyTo(tmp, overwrite = true)
                    }
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                }
            }
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun readInstalledVersion(pkgFile: File): String? {
        if (!pkgFile.isFile) return null
        return runCatching {
            JSONObject(pkgFile.readText(Charsets.UTF_8)).optString("version", "").trim().ifEmpty { null }
        }.getOrNull()
    }

    private fun compareSemver(a: String, b: String): Int {
        val pa = a.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun readStateJson(file: File): JSONObject {
        if (!file.isFile) return JSONObject()
        return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
    }

    private fun writeStateJson(file: File, json: JSONObject) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.toString(2) + "\n", Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun parseManifest(root: JSONObject): BundleManifest {
        val node = root.getJSONObject("node")
        val bot = root.getJSONObject("bot")
        val tls = root.getJSONObject("tls")
        val plugins = mutableListOf<BundledPluginManifest>()
        val pluginsArray = root.optJSONArray("plugins")
        if (pluginsArray != null) {
            for (i in 0 until pluginsArray.length()) {
                val obj = pluginsArray.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                val archive = obj.optString("archive", "").trim()
                val sha256 = obj.optString("sha256", "").trim()
                if (name.isEmpty() || archive.isEmpty() || sha256.isEmpty()) continue
                plugins += BundledPluginManifest(
                    name = name,
                    version = obj.optString("version", "").trim(),
                    archive = archive,
                    sha256 = sha256,
                    mode = obj.optString("mode", "overlay").trim().ifEmpty { "overlay" },
                )
            }
        } else {
            val legacyNt = root.optJSONObject("ntProtocol")
            if (legacyNt != null) {
                val name = legacyNt.optString("name", "").trim()
                val archive = legacyNt.optString("archive", "").trim()
                val sha256 = legacyNt.optString("sha256", "").trim()
                if (name.isNotEmpty() && archive.isNotEmpty() && sha256.isNotEmpty()) {
                    plugins += BundledPluginManifest(
                        name = name,
                        version = legacyNt.optString("version", "").trim(),
                        archive = archive,
                        sha256 = sha256,
                        mode = "overlay",
                    )
                }
            }
        }
        return BundleManifest(
            schemaVersion = root.optInt("schemaVersion", 2),
            generatedAt = root.optString("generatedAt", ""),
            nodeVersion = node.optString("version", "unknown"),
            nodeSha256 = node.optString("sha256", ""),
            botVersion = bot.optString("version", "unknown"),
            botArchive = bot.optString("archive", "llbot-dist.zip"),
            botSha256 = bot.getString("sha256"),
            tlsAsset = tls.optString("asset", "tls/cert.pem"),
            tlsSha256 = tls.getString("sha256"),
            plugins = plugins,
        )
    }
}
