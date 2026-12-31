import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.aurora"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.aurora.iptv"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("versionCode").orNull?.toInt() ?: 10
        versionName = "1.9"
        // Where the app looks for newer versions; see scripts/publish.py.
        val feed = providers.gradleProperty("updateFeed").orNull ?: "https://raw.githubusercontent.com/tiagofdias/Aurora/android/update.json"
        buildConfigField("String", "UPDATE_FEED", "\"$feed\"")
    }

    // Signing details live outside the source: -PauroraKeystore=... -PauroraPassword=...
    val keystore = providers.gradleProperty("auroraKeystore").orNull
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = providers.gradleProperty("auroraPassword").get()
            keyAlias = "aurora"
            keyPassword = storePassword
        }
    }

    buildTypes {
        // -PforceTv builds the TV screens for a phone emulator, installed next to the phone app.
        val forceTv = providers.gradleProperty("forceTv").isPresent
        all { buildConfigField("boolean", "FORCE_TV", "false") }
        debug {
            buildConfigField("boolean", "FORCE_TV", "$forceTv")
            if (forceTv) applicationIdSuffix = ".tv"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    // The video engines are native code, so each kind of processor gets its own small APK. Phones are
    // arm64; Chromecast with Google TV runs 32-bit apps.
    val abis = providers.gradleProperty("abis").orNull?.split(',') ?: listOf("arm64-v8a", "armeabi-v7a")
    splits.abi {
        isEnable = true
        reset()
        include(*abis.toTypedArray())
        isUniversalApk = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures.compose = true
    buildFeatures.buildConfig = true
    // Compressed native code makes a much smaller download.
    packaging.jniLibs.useLegacyPackaging = true
    packaging.resources.excludes += listOf("META-INF/*.version", "META-INF/{AL2.0,LGPL2.1}", "kotlin/**", "DebugProbesKt.bin")
    testOptions.unitTests.isIncludeAndroidResources = true
    testOptions.unitTests.all {
        it.maxHeapSize = "2g"
        it.maxParallelForks = 2
        it.systemProperty("robolectric.graphicsMode", "NATIVE")
        it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
        it.systemProperty("roborazzi.test.record", "true")
    }
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

dependencies {
    implementation(project(":core"))
    implementation(libs.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    implementation(libs.media3.rtsp)
    implementation(libs.media3.okhttp)
    implementation(libs.media3.ui)
    implementation(libs.media3.ffmpeg)
    implementation(libs.vlc)
    implementation(libs.cast)
    implementation(libs.mediarouter)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.zxing)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.compose.ui.test)
    debugImplementation(libs.compose.ui.test.manifest)
}
