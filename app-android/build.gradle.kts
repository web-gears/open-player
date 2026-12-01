import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinAndroid)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

val keystorePropertiesFile = listOf(
    rootProject.file("key.properties"),
    rootProject.file("keystore.properties")
).firstOrNull { it.exists() }
val keystoreProperties = Properties()
if (keystorePropertiesFile != null) {
    keystoreProperties.load(FileInputStream(keystorePropertiesFile))
}

android {
    namespace = "org.openplayer.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.openplayer"
        minSdk = 26
        targetSdk = 36
        versionCode = 1025
        versionName = "1.0.9"
    }

    signingConfigs {
        create("release") {
            val storeFilePath = keystoreProperties.getProperty("storeFile") ?: System.getenv("KEYSTORE_FILE")
            if (storeFilePath != null) {
                val candidateFile = file(storeFilePath)
                storeFile = if (candidateFile.isAbsolute) candidateFile else rootProject.file(storeFilePath)
                storePassword = keystoreProperties.getProperty("storePassword") ?: System.getenv("KEYSTORE_PASSWORD")
                keyAlias = keystoreProperties.getProperty("keyAlias") ?: System.getenv("KEY_ALIAS")
                keyPassword = keystoreProperties.getProperty("keyPassword") ?: System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk {
                debugSymbolLevel = "FULL"
            }
            val releaseSigning = signingConfigs.findByName("release")
            if (releaseSigning?.storeFile?.exists() == true) {
                signingConfig = releaseSigning
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(projects.shared.coreModel)
    implementation(projects.shared.coreBilling)
    implementation(projects.shared.coreDatabase)
    implementation(projects.shared.corePlayback)
    implementation(projects.shared.uiMobile)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.play.services.cast.framework)
    implementation(libs.androidx.mediarouter)
}

// Automatically approve App Links on all connected devices/emulators after install so
// https://openplayer.org/jam links open the app directly without browser redirect.
// IMPORTANT ORDER INVARIANT:
// 1. `pm set-app-links --package org.openplayer 2 all` MUST run FIRST because it resets per-user Selection state.
// 2. `pm set-app-links-allowed --user cur --package org.openplayer true` runs SECOND.
// 3. `pm set-app-links-user-selection --user cur --package org.openplayer true all` MUST run LAST so
//    `Selection state: Enabled` persists even if Android's background StatementService re-evaluates domains.
fun approveAppLinksOnConnectedDevices() {
    runCatching {
        val adb = android.adbExecutable.absolutePath
        val proc = ProcessBuilder(adb, "devices").start()
        val text = proc.inputStream.bufferedReader().readText()
        proc.waitFor()
        for (line in text.lines()) {
            val parts = line.trim().split("\\s+".toRegex())
            if (parts.size >= 2 && parts[1] == "device") {
                val deviceId = parts[0]
                ProcessBuilder(adb, "-s", deviceId, "shell", "pm", "set-app-links", "--package", "org.openplayer", "2", "all").start().waitFor()
                ProcessBuilder(adb, "-s", deviceId, "shell", "pm", "set-app-links-allowed", "--user", "cur", "--package", "org.openplayer", "true").start().waitFor()
                ProcessBuilder(adb, "-s", deviceId, "shell", "pm", "set-app-links-user-selection", "--user", "cur", "--package", "org.openplayer", "true", "all").start().waitFor()
            }
        }
    }
}

val approveAppLinksTask = tasks.register("approveAppLinks") {
    group = "verification"
    description = "Approves Android 12+ App Links for org.openplayer on all connected adb devices."
    doLast {
        approveAppLinksOnConnectedDevices()
    }
}

tasks.matching { it.name.startsWith("install") }.configureEach {
    finalizedBy(approveAppLinksTask)
    doLast {
        approveAppLinksOnConnectedDevices()
    }
}
