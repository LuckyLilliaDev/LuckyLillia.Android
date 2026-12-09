#!/usr/bin/env node
/**
 * Syncs upstream ARM64 Android Node.js runtime and LuckyLillia.Bot dist into
 * LuckyLillia.Android/app/src/main/{jniLibs,assets}.
 *
 * Slim standalone runtime: protocol & feature plugins (e.g. plugin-nt-protocol)
 * are installed dynamically by users from the WebUI Plugin Market.
 *
 * Pure Node.js built-ins only (zero npm dependencies).
 */
import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import zlib from 'node:zlib'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const PROJECT_ROOT = path.resolve(__dirname, '..')
const WORKSPACE_ROOT = path.resolve(PROJECT_ROOT, '..')

const NODE_RUNTIME_DIR = path.resolve(
  process.env.ANDROID_NODE_RUNTIME_DIR ||
    process.env.LLBOT_ANDROID_NODE_RUNTIME_DIR ||
    path.join(WORKSPACE_ROOT, 'NodeRuntime', 'dist', 'android-arm64'),
)
const BOT_DIST_DIR = path.resolve(
  process.env.LLBOT_DIST_DIR ||
    (process.env.LLBOT_ANDROID_BOT_DIR
      ? path.join(process.env.LLBOT_ANDROID_BOT_DIR, 'dist')
      : path.join(WORKSPACE_ROOT, 'LuckyLillia.Bot', 'dist')),
)
const BOT_DIR = path.dirname(BOT_DIST_DIR)

const BUNDLED_PLUGINS = [
  {
    envDir: 'LLBOT_ANDROID_NTQQ_PLUGIN_DIR',
    envToggle: 'LLBOT_ANDROID_BUNDLE_NTQQ',
    defaultDir: path.join(WORKSPACE_ROOT, 'LuckyLillia.Plugins', 'lucky-lillia-plugin-ntqq-protocol'),
    archive: 'plugin-nt-protocol.zip',
    mode: 'overlay',
    requiredFiles: ['package.json', 'lib/index.js', 'lib/client/index.js', 'lib/client/style.css'],
  },
  {
    envDir: 'LLBOT_ANDROID_WEBQQ_PLUGIN_DIR',
    envToggle: 'LLBOT_ANDROID_BUNDLE_WEBQQ',
    defaultDir: path.join(WORKSPACE_ROOT, 'LuckyLillia.Plugins', 'lucky-lillia-plugin-webqq'),
    archive: 'plugin-webqq.zip',
    mode: 'full',
    requiredFiles: ['package.json', 'lib/index.js', 'lib/client/index.js', 'lib/client/style.css', 'assets/icon.svg'],
  },
]

const ALREADY_COMPRESSED_EXT = /\.(?:png|jpe?g|webp|gif|avif|woff2?|zip|gz|tgz|br|mp4|webm|ogg|mp3)$/i

const APP_MAIN_DIR = path.join(PROJECT_ROOT, 'app', 'src', 'main')
const JNI_OUT_DIR = path.join(APP_MAIN_DIR, 'jniLibs', 'arm64-v8a')
const ASSETS_OUT_DIR = path.join(APP_MAIN_DIR, 'assets')

const VALID_SO_NAME = /^lib[A-Za-z0-9_+.-]+\.so$/

// --- CRC-32 table for deterministic PKZIP output ---
const CRC32_TABLE = new Uint32Array(256)
for (let i = 0; i < 256; i++) {
  let c = i
  for (let k = 0; k < 8; k++) {
    c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
  }
  CRC32_TABLE[i] = c >>> 0
}

function crc32(buf) {
  let crc = 0xffffffff
  for (let i = 0; i < buf.length; i++) {
    crc = CRC32_TABLE[(crc ^ buf[i]) & 0xff] ^ (crc >>> 8)
  }
  return (crc ^ 0xffffffff) >>> 0
}

function sha256File(filePath) {
  const hash = crypto.createHash('sha256')
  hash.update(fs.readFileSync(filePath))
  return hash.digest('hex')
}

function sha256Buffer(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex')
}

function formatMiB(bytes) {
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`
}

function walkFiles(rootDir, { exclude = () => false } = {}) {
  const results = []
  const visit = (dir, relPrefix) => {
    const entries = fs.readdirSync(dir, { withFileTypes: true })
    entries.sort((a, b) => a.name.localeCompare(b.name))
    for (const entry of entries) {
      const fullPath = path.join(dir, entry.name)
      const relPath = relPrefix ? `${relPrefix}/${entry.name}` : entry.name
      if (exclude(relPath, entry)) continue
      if (entry.isDirectory()) {
        visit(fullPath, relPath)
      } else if (entry.isFile()) {
        results.push({ fullPath, relPath })
      } else if (entry.isSymbolicLink()) {
        const real = fs.statSync(fullPath)
        if (real.isDirectory()) {
          visit(fullPath, relPath)
        } else if (real.isFile()) {
          results.push({ fullPath, relPath })
        }
      }
    }
  }
  visit(rootDir, '')
  return results
}

/**
 * Writes a deterministic standard ZIP archive (DEFLATE level 9, UTF-8 filename flag bit 11).
 * Compatible with Android `java.util.zip.ZipInputStream`.
 */
function createZipFromEntries(files, outZipPath) {
  const localChunks = []
  const centralChunks = []
  let offset = 0
  let uncompressedBytes = 0

  // Fixed DOS timestamp: 2026-01-01 00:00:00 (for reproducible ZIP hashes)
  const dosTime = 0x0000
  const dosDate = ((2026 - 1980) << 9) | (1 << 5) | 1
  const utf8Flag = 0x0800

  for (const file of files) {
    const raw = fs.readFileSync(file.fullPath)
    uncompressedBytes += raw.length
    const nameBuf = Buffer.from(file.relPath, 'utf8')
    const checksum = crc32(raw)

    let method = 0 // STORE
    let payload = raw
    if (!ALREADY_COMPRESSED_EXT.test(file.relPath)) {
      const deflated = zlib.deflateRawSync(raw, { level: 9 })
      if (deflated.length < raw.length) {
        method = 8 // DEFLATE
        payload = deflated
      }
    }

    const localHeader = Buffer.alloc(30)
    localHeader.writeUInt32LE(0x04034b50, 0)
    localHeader.writeUInt16LE(20, 4) // version needed: 2.0
    localHeader.writeUInt16LE(utf8Flag, 6)
    localHeader.writeUInt16LE(method, 8)
    localHeader.writeUInt16LE(dosTime, 10)
    localHeader.writeUInt16LE(dosDate, 12)
    localHeader.writeUInt32LE(checksum, 14)
    localHeader.writeUInt32LE(payload.length, 18)
    localHeader.writeUInt32LE(raw.length, 22)
    localHeader.writeUInt16LE(nameBuf.length, 26)
    localHeader.writeUInt16LE(0, 28)

    localChunks.push(localHeader, nameBuf, payload)

    const centralHeader = Buffer.alloc(46)
    centralHeader.writeUInt32LE(0x02014b50, 0)
    centralHeader.writeUInt16LE((3 << 8) | 20, 4) // Unix + 2.0
    centralHeader.writeUInt16LE(20, 6)
    centralHeader.writeUInt16LE(utf8Flag, 8)
    centralHeader.writeUInt16LE(method, 10)
    centralHeader.writeUInt16LE(dosTime, 12)
    centralHeader.writeUInt16LE(dosDate, 14)
    centralHeader.writeUInt32LE(checksum, 16)
    centralHeader.writeUInt32LE(payload.length, 20)
    centralHeader.writeUInt32LE(raw.length, 24)
    centralHeader.writeUInt16LE(nameBuf.length, 28)
    centralHeader.writeUInt16LE(0, 30)
    centralHeader.writeUInt16LE(0, 32)
    centralHeader.writeUInt16LE(0, 34)
    centralHeader.writeUInt16LE(0, 36)
    centralHeader.writeUInt32LE((0o100644 << 16) >>> 0, 38)
    centralHeader.writeUInt32LE(offset, 42)

    centralChunks.push(centralHeader, nameBuf)
    offset += localHeader.length + nameBuf.length + payload.length
  }

  const centralSize = centralChunks.reduce((sum, b) => sum + b.length, 0)
  const eocd = Buffer.alloc(22)
  eocd.writeUInt32LE(0x06054b50, 0)
  eocd.writeUInt16LE(0, 4)
  eocd.writeUInt16LE(0, 6)
  eocd.writeUInt16LE(files.length, 8)
  eocd.writeUInt16LE(files.length, 10)
  eocd.writeUInt32LE(centralSize, 12)
  eocd.writeUInt32LE(offset, 16)
  eocd.writeUInt16LE(0, 20)

  const zipBuf = Buffer.concat([...localChunks, ...centralChunks, eocd])
  fs.mkdirSync(path.dirname(outZipPath), { recursive: true })
  fs.writeFileSync(outZipPath, zipBuf)

  return {
    filesCount: files.length,
    uncompressedBytes,
    compressedBytes: zipBuf.length,
    sha256: sha256Buffer(zipBuf),
    relPaths: files.map((f) => f.relPath),
  }
}

function createZipFromDirectory(srcDir, outZipPath, options = {}) {
  return createZipFromEntries(walkFiles(srcDir, options), outZipPath)
}

/**
 * Collects `package.json` plus every entry declared in `pkg.files` (excluding `*.map` sourcemaps
 * and never including `node_modules`).
 */
function collectPackageFiles(pkgDir, pkg) {
  const seen = new Set()
  const entries = []
  const addFile = (fullPath, relPath) => {
    const normalized = relPath.replace(/\\/g, '/').replace(/^\/+/, '')
    if (!normalized || normalized === 'node_modules' || normalized.startsWith('node_modules/')) return
    if (normalized.endsWith('.map')) return
    if (seen.has(normalized)) return
    seen.add(normalized)
    entries.push({ fullPath, relPath: normalized })
  }

  addFile(path.join(pkgDir, 'package.json'), 'package.json')
  for (const spec of Array.isArray(pkg.files) ? pkg.files : []) {
    const cleaned = String(spec || '').replace(/\\/g, '/').replace(/^\/+|\/+$/g, '')
    if (!cleaned || cleaned === 'node_modules' || cleaned.startsWith('node_modules/')) continue
    const target = path.join(pkgDir, cleaned)
    if (!fs.existsSync(target)) continue
    const stat = fs.statSync(target)
    if (stat.isDirectory()) {
      for (const f of walkFiles(target, { exclude: (rel) => rel.endsWith('.map') })) {
        addFile(f.fullPath, `${cleaned}/${f.relPath}`)
      }
    } else if (stat.isFile()) {
      addFile(target, cleaned)
    }
  }
  entries.sort((a, b) => a.relPath.localeCompare(b.relPath))
  return entries
}

function assertExists(targetPath, label) {
  if (!fs.existsSync(targetPath)) {
    throw new Error(`Missing required upstream artifact (${label}): ${targetPath}`)
  }
}

function main() {
  console.log('=== LuckyLillia.Android slim asset sync ===')
  console.log(`NodeRuntime: ${NODE_RUNTIME_DIR}`)
  console.log(`LLBot dist:  ${BOT_DIST_DIR}`)

  const nodeManifestPath = path.join(NODE_RUNTIME_DIR, 'manifest.json')
  const nodeJniSrcDir = path.join(NODE_RUNTIME_DIR, 'jniLibs', 'arm64-v8a')
  const tlsSrcPath = path.join(NODE_RUNTIME_DIR, 'assets', 'tls', 'cert.pem')
  const botDistPkgPath = path.join(BOT_DIST_DIR, 'package.json')
  const botDistFallbackPkgPath = path.join(BOT_DIR, 'package-dist.json')

  assertExists(nodeManifestPath, 'NodeRuntime manifest.json')
  assertExists(nodeJniSrcDir, 'NodeRuntime jniLibs/arm64-v8a')
  assertExists(tlsSrcPath, 'NodeRuntime tls/cert.pem')
  assertExists(BOT_DIST_DIR, 'LuckyLillia.Bot dist')
  const botVersionPkgPath = fs.existsSync(botDistPkgPath) ? botDistPkgPath : botDistFallbackPkgPath
  assertExists(botVersionPkgPath, 'LuckyLillia.Bot dist/package.json or package-dist.json')

  const nodeManifest = JSON.parse(fs.readFileSync(nodeManifestPath, 'utf8'))
  const botPkg = JSON.parse(fs.readFileSync(botVersionPkgPath, 'utf8'))
  const botVersion = String(botPkg.version || '').trim()
  if (!botVersion) {
    throw new Error(`Missing version field in ${botVersionPkgPath}`)
  }

  // Remove any legacy pre-bundled native .so so it never lingers in jniLibs
  fs.rmSync(path.join(JNI_OUT_DIR, 'liblucky_lillia_ntqq.so'), { force: true })

  // 1. Sync NodeRuntime jniLibs/arm64-v8a/*.so (only Node.js runtime + shared deps)
  fs.rmSync(JNI_OUT_DIR, { recursive: true, force: true })
  fs.mkdirSync(JNI_OUT_DIR, { recursive: true })

  const nodeSoNames = fs.readdirSync(nodeJniSrcDir).filter((name) => name.endsWith('.so')).sort()
  if (!nodeSoNames.includes('libnode_exec.so')) {
    throw new Error(`libnode_exec.so not found in ${nodeJniSrcDir}`)
  }

  let totalJniBytes = 0
  for (const name of nodeSoNames) {
    if (!VALID_SO_NAME.test(name)) {
      throw new Error(`Invalid Android jniLibs filename: ${name}`)
    }
    const src = path.join(nodeJniSrcDir, name)
    const dst = path.join(JNI_OUT_DIR, name)
    fs.copyFileSync(src, dst)
    totalJniBytes += fs.statSync(dst).size
  }

  const nodeExecSha256 = sha256File(path.join(JNI_OUT_DIR, 'libnode_exec.so'))
  console.log(
    `[jniLibs] Synced ${nodeSoNames.length} ARM64 Node runtime binaries (${formatMiB(totalJniBytes)} uncompressed)`,
  )

  // 2. Copy TLS CA bundle -> assets/tls/cert.pem
  const tlsOutPath = path.join(ASSETS_OUT_DIR, 'tls', 'cert.pem')
  fs.mkdirSync(path.dirname(tlsOutPath), { recursive: true })
  fs.copyFileSync(tlsSrcPath, tlsOutPath)
  const tlsText = fs.readFileSync(tlsOutPath, 'utf8')
  if (!tlsText.includes('-----BEGIN CERTIFICATE-----')) {
    throw new Error(`Invalid cert.pem at ${tlsSrcPath}`)
  }
  const tlsSha256 = sha256File(tlsOutPath)
  const tlsBytes = fs.statSync(tlsOutPath).size
  console.log(`[tls]     Copied cert.pem (${(tlsBytes / 1024).toFixed(1)} KiB)`)

  // 3. Package LuckyLillia.Bot/dist -> assets/llbot-dist.zip (excluding *.map sourcemaps)
  const botZipPath = path.join(ASSETS_OUT_DIR, 'llbot-dist.zip')
  const botZip = createZipFromDirectory(BOT_DIST_DIR, botZipPath, {
    exclude: (relPath) => relPath.endsWith('.map'),
  })
  for (const required of ['llbot.js', 'llbot-manager.js', 'llbot-core.js', 'webui/index.html']) {
    if (!botZip.relPaths.includes(required)) {
      throw new Error(`Missing required file in llbot-dist.zip: ${required}`)
    }
  }
  console.log(
    `[bot]     Packed llbot-dist.zip (v${botVersion} from ${path.basename(path.dirname(botVersionPkgPath))}/${path.basename(botVersionPkgPath)}): ${botZip.filesCount} files, ${formatMiB(botZip.uncompressedBytes)} -> ${formatMiB(botZip.compressedBytes)}`,
  )

  // 4. Optional bundled plugins -> assets/<archive>
  //    Packs `package.json` + `files` (excluding `*.map` and never `node_modules`).
  //    Preserves slim-APK fallback when disabled via env toggle (`=0`) or repo absent.
  const bundledPluginsManifest = []
  for (const spec of BUNDLED_PLUGINS) {
    const pluginDir = path.resolve(process.env[spec.envDir] || spec.defaultDir)
    const zipPath = path.join(ASSETS_OUT_DIR, spec.archive)
    const pkgPath = path.join(pluginDir, 'package.json')
    const entryPath = path.join(pluginDir, 'lib', 'index.js')

    if (process.env[spec.envToggle] !== '0' && fs.existsSync(pkgPath) && fs.existsSync(entryPath)) {
      const pkg = JSON.parse(fs.readFileSync(pkgPath, 'utf8'))
      const name = String(pkg.name || '').trim()
      const version = String(pkg.version || '').trim()
      const entries = collectPackageFiles(pluginDir, pkg)
      const zip = createZipFromEntries(entries, zipPath)
      for (const required of spec.requiredFiles) {
        if (!zip.relPaths.includes(required)) {
          throw new Error(`Missing required file in ${spec.archive}: ${required}`)
        }
      }
      bundledPluginsManifest.push({
        name,
        version,
        archive: spec.archive,
        mode: spec.mode,
        sha256: zip.sha256,
        files: zip.filesCount,
        uncompressedBytes: zip.uncompressedBytes,
        compressedBytes: zip.compressedBytes,
      })
      console.log(
        `[plugin]  Packed ${spec.archive} (${name}@${version}, mode=${spec.mode}): ${zip.filesCount} files, ${formatMiB(zip.uncompressedBytes)} -> ${formatMiB(zip.compressedBytes)}`,
      )
    } else {
      fs.rmSync(zipPath, { force: true })
      console.log(`[plugin]  Skipped ${spec.archive} (slim fallback)`)
    }
  }

  // 5. Write assets/bundle-manifest.json
  const bundleManifest = {
    schemaVersion: 2,
    generatedAt: new Date().toISOString(),
    node: {
      version: nodeManifest.nodeVersion || 'unknown',
      arch: 'arm64-v8a',
      executable: 'libnode_exec.so',
      sha256: nodeExecSha256,
      jniLibsCount: nodeSoNames.length,
    },
    bot: {
      version: botVersion,
      archive: 'llbot-dist.zip',
      sha256: botZip.sha256,
      files: botZip.filesCount,
      uncompressedBytes: botZip.uncompressedBytes,
      compressedBytes: botZip.compressedBytes,
    },
    tls: {
      asset: 'tls/cert.pem',
      sha256: tlsSha256,
      bytes: tlsBytes,
    },
    ...(bundledPluginsManifest.length > 0 ? { plugins: bundledPluginsManifest } : {}),
  }

  const manifestOutPath = path.join(ASSETS_OUT_DIR, 'bundle-manifest.json')
  fs.writeFileSync(manifestOutPath, JSON.stringify(bundleManifest, null, 2) + '\n', 'utf8')
  console.log(`[manifest] Wrote ${manifestOutPath}`)
  console.log('=== Slim asset sync complete ===')
}

main()
