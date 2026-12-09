import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

fun resolveBotVersion(): String {
    val manifestFile = file("src/main/assets/bundle-manifest.json")
    if (manifestFile.isFile) {
        val text = manifestFile.readText(Charsets.UTF_8)
        val botSection = Regex(""""bot"\s*:\s*\{[^}]*"version"\s*:\s*"([^"]+)"""")
            .find(text)?.groupValues?.get(1)?.trim()
        if (!botSection.isNullOrEmpty() && botSection != "unknown") {
            return botSection
        }
    }
    val envDistDir = System.getenv("LLBOT_DIST_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
    val botCandidates = buildList {
        if (envDistDir != null) add(File(envDistDir, "package.json"))
        add(File(rootProject.projectDir.parentFile, "LuckyLillia.Bot/dist/package.json"))
        add(File(rootProject.projectDir.parentFile, "LuckyLillia.Bot/package-dist.json"))
    }
    for (candidate in botCandidates) {
        if (candidate.isFile) {
            val match = Regex(""""version"\s*:\s*"([^"]+)"""")
                .find(candidate.readText(Charsets.UTF_8))?.groupValues?.get(1)?.trim()
            if (!match.isNullOrEmpty()) return match
        }
    }
    return "9.0.12"
}

val resolvedVersionName = System.getenv("ANDROID_VERSION_NAME")?.takeIf { it.isNotBlank() }
    ?: resolveBotVersion()
val resolvedVersionCode = System.getenv("ANDROID_VERSION_CODE")?.toIntOrNull()?.takeIf { it > 0 } ?: 1

// Local signing settings for keystore/release.jks live in the untracked keystore.properties;
// CI passes them through ANDROID_KEYSTORE_PASSWORD / ANDROID_KEY_ALIAS / ANDROID_KEY_PASSWORD instead.
val localSigningProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

fun localSigningProperty(name: String): String? =
    localSigningProperties.getProperty(name)?.takeIf { it.isNotBlank() }

android {
    namespace = "io.luckylillia.android"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.luckylillia.android"
        minSdk = 28
        targetSdk = 35
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        val envKeystorePath = System.getenv("ANDROID_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
            ?: System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
        val localKeystoreFile = rootProject.file("keystore/release.jks")
        val keystoreFile = envKeystorePath?.let(::File) ?: localKeystoreFile

        if (keystoreFile.isFile) {
            val usingLocalDefault = envKeystorePath == null && keystoreFile == localKeystoreFile
            val resolvedStorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
                ?: System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
                ?: if (usingLocalDefault) localSigningProperty("storePassword") else null
            val resolvedKeyAlias = System.getenv("ANDROID_KEY_ALIAS")?.takeIf { it.isNotBlank() }
                ?: System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() }
                ?: if (usingLocalDefault) localSigningProperty("keyAlias") else null
            val resolvedKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
                ?: System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() }
                ?: (if (usingLocalDefault) localSigningProperty("keyPassword") else null)
                ?: resolvedStorePassword

            if (resolvedStorePassword != null && resolvedKeyAlias != null && resolvedKeyPassword != null) {
                create("release") {
                    storeFile = keystoreFile
                    storePassword = resolvedStorePassword
                    keyAlias = resolvedKeyAlias
                    keyPassword = resolvedKeyPassword
                    enableV1Signing = false
                    enableV2Signing = true
                    enableV3Signing = true
                }
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            isDebuggable = true
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Required so Android PackageManager extracts libnode_exec.so and all lib*.so
            // into applicationInfo.nativeLibraryDir (executable under SELinux untrusted_app).
            useLegacyPackaging = true
            // Preserve pre-built binaries verbatim (never strip or mutate SHA-256).
            keepDebugSymbols += "**/*.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
}
