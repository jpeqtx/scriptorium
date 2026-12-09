plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "jp.vwe.editor"
    compileSdk = 34

    defaultConfig {
        applicationId = "jp.vwe.editor"
        minSdk = 26
        targetSdk = 34
        versionCode = 122
        versionName = "0.3.95"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    // The signing key lives in the project folder (persistent storage),
    // never in the build machine's home: a machine replacement once
    // regenerated the default debug key and silently changed the APK
    // signature, which would have blocked updating the installed app.
    signingConfigs {
        create("persistent") {
            storeFile = file("../../../signing/scriptorium.keystore")
            storePassword = "scriptorium"
            keyAlias = "scriptorium"
            keyPassword = "scriptorium"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("persistent")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("persistent")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("net.java.dev.jna:jna:5.14.0@aar")
    // usb-serial-for-android 3.5.1 (Apache License 2.0, mik3y):
    // CDC ACM / FTDI / CP210x / CH340 / Prolific USB serial drivers
    // for the serial console (spec item B7). Vendored as an AAR so
    // the offline build keeps working; license text in
    // assets/licenses/usb-serial-for-android-LICENSE.txt.
    implementation(files("libs/usb-serial-for-android-3.5.1.aar"))
    implementation(files("libs/jsch-0.2.21.jar"))
}
