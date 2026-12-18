import com.android.build.api.variant.ApplicationVariant
import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("plugin.serialization") version "2.4.0"
    kotlin("plugin.compose") version "2.4.0"
}

// Myna = HeliBoard (this module, the keyboard) + :myna (the speech engine and the app's own screens).
// It keeps the application id and signing key of the earlier Myna app, so it installs over it.
val mynaVersionCode: String = providers.gradleProperty("mynaVersionCode").get()
val mynaVersionName: String = providers.gradleProperty("mynaVersionName").get()
// -PmynaEmulator=true also packages x86_64 libraries, for the Android emulator.
val forEmulator = providers.gradleProperty("mynaEmulator").orNull == "true"
// The keystore password lives outside the code (never committed).
val secrets = Properties().apply {
    rootProject.file("../secrets.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    compileSdk = 37

    defaultConfig {
        applicationId = "com.aniket.voicebubble"
        minSdk = 28
        targetSdk = 35
        versionCode = mynaVersionCode.toInt()
        versionName = mynaVersionName
        ndk {
            abiFilters.clear()
            abiFilters += "arm64-v8a"
            if (forEmulator) abiFilters += "x86_64"
        }
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        // Myna: the GIF services' keys (MynaGif), from secrets.properties like POSTHOG_KEY, never in the public source.
        // Without them the build works and the GIF page says that GIF search needs a key.
        buildConfigField("String", "KLIPY_KEY", "\"${secrets.getProperty("KLIPY_KEY", "").replace("\"", "")}\"")
        buildConfigField("String", "GIPHY_KEY", "\"${secrets.getProperty("GIPHY_KEY", "").replace("\"", "")}\"")
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("../keystore/voicebubble.jks")
            storePassword = secrets.getProperty("KEYSTORE_PASSWORD", "")
            keyAlias = "voicebubble"
            keyPassword = secrets.getProperty("KEYSTORE_PASSWORD", "")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            isDebuggable = false
            isJniDebuggable = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // Same id and key as release, so a debug build installs over the real app and keeps its data.
            isMinifyEnabled = false
            isJniDebuggable = false
            signingConfig = signingConfigs.getByName("release")
        }

        androidComponents.onVariants { variant: ApplicationVariant ->
            variant.outputs.forEach { output ->
                if (output is com.android.build.api.variant.impl.VariantOutputImpl) {
                    output.outputFileName = "Myna_${defaultConfig.versionName}-${variant.buildType}.apk"
                }
            }
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        compose = true
    }

    externalNativeBuild {
        ndkBuild {
            path = File("src/main/jni/Android.mk")
        }
    }
    ndkVersion = "27.1.12297006"

    packaging {
        jniLibs {
            // shrinks APK by 3 MB, zipped size unchanged
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // see https://github.com/HeliBorg/HeliBoard/issues/477
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    namespace = "helium314.keyboard.latin"
    lint {
        abortOnError = false
    }
}

dependencies {
    implementation(project(":myna"))

    // androidx
    implementation("androidx.core:core-ktx:1.17.0") // 1.18.0 requires minSdk 23
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.autofill:autofill:1.3.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")

    // kotlin
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    // compose
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation(platform("androidx.compose:compose-bom:2025.11.01")) // newer requires minSdk 23
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.navigation:navigation-compose:2.9.8")
    implementation("sh.calvin.reorderable:reorderable:3.1.0") // for easier re-ordering
    implementation("com.github.skydoves:colorpicker-compose:1.1.3") // for user-defined colors, newer requires minSdk 23

    // test
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit")
    testImplementation("org.mockito:mockito-core:5.23.0")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test:runner:1.7.0")
    testImplementation("androidx.test:core:1.7.0")
}
