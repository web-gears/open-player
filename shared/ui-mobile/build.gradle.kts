plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    listOf(
        iosX64(),
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "shared"
            isStatic = true
            export(projects.shared.coreModel)
            export(projects.shared.coreBilling)
            export(projects.shared.coreProvider)
            export(projects.shared.coreDatabase)
            export(projects.shared.coreCache)
            export(projects.shared.corePlayback)
            export(projects.shared.coreJam)
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.shared.coreModel)
            api(projects.shared.coreBilling)
            api(projects.shared.coreProvider)
            api(projects.shared.coreProvider.providerJellyfin)
            api(projects.shared.coreProvider.providerNavidrome)
            api(projects.shared.coreDatabase)
            api(projects.shared.coreCache)
            api(projects.shared.corePlayback)
            api(projects.shared.coreJam)
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(compose.materialIconsExtended)
        }
        androidMain.dependencies {
            implementation(libs.zxing.core)
            implementation(libs.androidx.activity.compose)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

android {
    namespace = "org.openplayer.ui.mobile"
    compileSdk = 36
    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}
