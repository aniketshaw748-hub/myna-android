// SPDX-License-Identifier: GPL-3.0-only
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
