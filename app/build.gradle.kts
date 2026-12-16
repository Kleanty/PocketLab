plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "net.pocketlab.spike"
    compileSdk = 35

    defaultConfig {
        applicationId = "net.pocketlab.spike"
        minSdk = 28          // Android 9.0 (karar: PocketLab alt sınırı)
        targetSdk = 35       // Faz 0'ın asıl sorusu: bu hedefle ikili çalışıyor mu?
        versionCode = 1
        versionName = "0.0.1-spike"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    packaging {
        jniLibs {
            // İkililer lib*.so adıyla jniLibs içinde gelir; kurulumda nativeLibraryDir'e
            // çıkarılmaları (exec edilebilmeleri) için eski paketleme şart.
            useLegacyPackaging = true
            // Bunlar gerçek .so değil, çalıştırılabilir dosyalar: strip etme.
            keepDebugSymbols += "**/*.so"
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
