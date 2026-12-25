import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
}

// Single source of truth: `version` in the workspace Cargo.toml.
val appVersion: String = rootProject.file("../Cargo.toml").readLines()
    .first { it.startsWith("version = ") }
    .substringAfter('"').substringBefore('"')
val appVersionCode: Int = appVersion.split(".").map { it.toInt() }
    .let { (major, minor, patch) -> major * 1_000_000 + minor * 1_000 + patch }

// Optional android/release-key.properties: storeFile, storePassword, keyAlias, keyPassword.
val releaseKey = Properties().apply {
    rootProject.file("release-key.properties").takeIf { it.exists() }
        ?.inputStream()?.use { load(it) }
}

// Shared with scripts/ and the release workflow.
val assets = Properties().apply { rootProject.file("../scripts/assets.env").inputStream().use { load(it) } }
val assetsVersion: String = assets.getProperty("ASSETS_VERSION")
val assetManifestUrl: String = (findProperty("assetManifestUrl") as String?)
    ?: "https://github.com/kouzen-neo/vpetrs-mobile/releases/download/assets-v$assetsVersion/manifest.json"

android {
    namespace = "org.vpet.mobile"
    compileSdk = 35

    signingConfigs {
        create("release") {
            val debugKeystore = File(System.getProperty("user.home"), ".android/debug.keystore")
            if (!releaseKey.isEmpty) {
                storeFile = rootProject.file(releaseKey.getProperty("storeFile"))
                storePassword = releaseKey.getProperty("storePassword")
                keyAlias = releaseKey.getProperty("keyAlias")
                keyPassword = releaseKey.getProperty("keyPassword")
            } else if (debugKeystore.exists()) {
                logger.warn("release-key.properties not found: signing the release with the debug key")
                storeFile = debugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    defaultConfig {
        applicationId = "org.vpet.mobile"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersion

        buildConfigField("int", "ASSETS_VERSION", assetsVersion)
        buildConfigField("String", "ASSET_MANIFEST_URL", "\"$assetManifestUrl\"")

        ndk {
            abiFilters.add("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
