plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ydl = "0.18.1"

android {
    namespace = "com.kabi.grab"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kabi.grab"
        minSdk = 29
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"

        // Xiaomi 17 is arm64. Dropping other ABIs makes the APK much smaller.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            // Personal sideload build: signed with the auto-generated debug key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    // Required by youtubedl-android: native binaries must be extracted to disk.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module")
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("io.github.junkfood02.youtubedl-android:library:$ydl")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ydl")
    implementation("io.github.junkfood02.youtubedl-android:aria2c:$ydl")
}
