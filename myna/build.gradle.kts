// SPDX-License-Identifier: GPL-3.0-only
import java.util.Properties
// Myna: the speech engine (transcribe.cpp, via CMake), dictation, history, custom words, sharing,
// over-the-air updates and the app's own screens. It knows nothing about the keyboard; the keyboard
// (:app, HeliBoard) calls into it through VoicePanel.
plugins {
    id("com.android.library")
}

val mynaVersionCode: String = providers.gradleProperty("mynaVersionCode").get()
val mynaVersionName: String = providers.gradleProperty("mynaVersionName").get()
// -PmynaEmulator=true also builds the engine for x86_64, so it runs in the Android emulator.
val forEmulator = providers.gradleProperty("mynaEmulator").orNull == "true"
// Anonymous usage counts (Analytics.kt): the PostHog project key lives in secrets.properties, never in the
// public source. A build without it sends nothing.
val secrets = Properties().apply {
    rootProject.file("../secrets.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.aniket.voicebubble"
    compileSdk = 37
    ndkVersion = "27.1.12297006"

    defaultConfig {
        minSdk = 28
        ndk {
            abiFilters.clear()
            abiFilters += "arm64-v8a"
            if (forEmulator) abiFilters += "x86_64"
        }
        externalNativeBuild {
            cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static") }
        }
        buildConfigField("String", "HF_REPO", "\"aniketshaw06/voice-bubble-model\"")
        // No token inside the app since app 8: the update repo is public.
        buildConfigField("String", "HF_READ_TOKEN", "\"\"")
        buildConfigField("int", "VERSION_CODE", mynaVersionCode)
        buildConfigField("String", "VERSION_NAME", "\"$mynaVersionName\"")
        buildConfigField("String", "POSTHOG_KEY", "\"${secrets.getProperty("POSTHOG_KEY", "")}\"")
        buildConfigField("String", "POSTHOG_HOST", "\"${secrets.getProperty("POSTHOG_HOST", "https://us.i.posthog.com")}\"")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint { abortOnError = false }
}

dependencies {
    // WordFixTest: the rules for your words, as plain JVM tests.
    testImplementation("junit:junit:4.13.2")
}
