plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val build = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.ozan.popcorn"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.ozan.popcorn"
        minSdk = 26
        targetSdk = 34
        versionCode = build
        versionName = "1.$build"
        buildConfigField("String", "TMDB_KEY", "\"cec4c021a8399b5679d58056647adc22\"")
        buildConfigField("String", "CHARTS_KEY", "\"motn-key-v4-y7v1mnv12moVLdz8TrKkfXBnRSQzR3a5\"")
    }
    // One fixed key, so that every version installs over the one before it.
    signingConfigs {
        create("own") {
            storeFile = file("popcorn.jks")
            storePassword = "popcorn"
            keyAlias = "popcorn"
            keyPassword = "popcorn"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard.pro")
            signingConfig = signingConfigs.getByName("own")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("mp4", "wav", "webp") }
    lint { checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.leanback:leanback:1.0.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    // DTS and TrueHD, for a TV that doesn't know them itself.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1")
}
