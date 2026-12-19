import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

// Baked defaults (gitignored damage-secrets.properties at the repo root):
//   token=...            the content/transport token from ~/.damage/config.json
//   serverHost=...       beardos's tailscale address
// Runtime Settings can override both; baking just makes the sideloaded APK
// work with zero setup (the G2CC harness pattern).
val secrets = Properties().apply {
    val f = rootProject.file("damage-secrets.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "wm.damage.phone"
    compileSdk = 35
    // /opt/android-sdk holds exactly build-tools 35.0.0 and is system-owned;
    // pin so AGP never tries to auto-install another (the G2CC lesson).
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "wm.damage.phone"
        // 31+: the modern BLE permission model only — the legacy
        // BLUETOOTH/ACCESS_FINE_LOCATION pair is deliberately not carried
        // (the target device is a Pixel 10a)
        minSdk = 31
        targetSdk = 35
        // Bump BOTH on every build Adam installs (monotonic versionCode makes a
        // stale Downloads-folder APK refuse to install over a newer one).
        versionCode = 88
        versionName = "0.88"

        buildConfigField("String", "DAMAGE_TOKEN", "\"${secrets.getProperty("token", "")}\"")
        buildConfigField("String", "SERVER_HOST", "\"${secrets.getProperty("serverHost", "100.107.139.121")}\"")
        buildConfigField("int", "CONTENT_PORT", secrets.getProperty("contentPort", "7401"))
        buildConfigField("int", "TRANSPORT_PORT", secrets.getProperty("transportPort", "7402"))
        buildConfigField("int", "REPLICA_PORT", secrets.getProperty("replicaPort", "7403"))
        buildConfigField("int", "MEDIA_PORT", secrets.getProperty("mediaPort", "7404"))
    }

    // ONE canonical signing identity, pinned, with NO exists() fallback: a
    // missing keystore fails the build loudly rather than silently signing
    // with whatever ambient debug key the session resolves (the G2CC
    // "App not installed" roulette, ended the same way).
    signingConfigs {
        create("damage") {
            storeFile = file(System.getProperty("user.home") + "/.damage/damage-debug.keystore")
            storePassword = "damagewm"
            keyAlias = "damage"
            keyPassword = "damagewm"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("damage")
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("damage")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }
    sourceSets {
        getByName("main") { java.srcDirs("src/main/kotlin") }
    }
}

// Stage the built APK where the /setup page's /damage-apk endpoint serves it
// from (2026-08-31, Adam's ask: the Damage APK on the same setup page as the
// G2CC one; since 2026-09-10 the damage service serves that page itself —
// desktop/SetupServer.kt, same port and token). The endpoint stamps the
// download filename from this file's mtime, so restaging is all a new build needs.
// The staged APK is the `release` variant (Adam, 2026-11-30; measured that day: the mirror's scan 23.1 → 7.8 µs a row);
// the debug type stays buildable. `tools/check_apk_wiring.py` reads the same variant's outputs.
// Before the copy, the APK is checked to carry the PC's token (`check_apk_wiring.py --for-staging`, which reads
// ~/.damage/config.json when it runs): an APK built without damage-secrets.properties, or with another token, is
// refused and nothing is copied. It runs when the task executes, never at configuration; its lines name no value.
val repoRoot: File = rootProject.projectDir
tasks.register<Copy>("stageApk") {
    dependsOn("assembleRelease")
    doFirst {
        val check = ProcessBuilder("python3", "tools/check_apk_wiring.py", "--for-staging")
            .directory(repoRoot).redirectErrorStream(true).start()
        check.inputStream.bufferedReader().forEachLine { logger.lifecycle(it) }
        val rc = check.waitFor()
        if (rc != 0) throw GradleException("tools/check_apk_wiring.py --for-staging exited $rc: the APK was not staged")
    }
    from(layout.buildDirectory.file("outputs/apk/release/phone-release.apk"))
    into(File(System.getProperty("user.home"), ".damage"))
    rename { "damage-wm.apk" }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // BLE driver — same library G2CC ships on. LIVE on hardware since
    // 2026-08-31 (the phone owns the radio all day); the capability gate
    // still refuses any non-CFW firmware.
    implementation(libs.nordic.ble)
    implementation(libs.nordic.ble.ktx)
    // Music (MUSIC.md §7): the ExoPlayer sink + the media session the
    // earbuds' taps route through
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
}
