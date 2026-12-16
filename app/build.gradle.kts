plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "net.pocketlab.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "net.pocketlab.app"
        minSdk = 28          // Android 9.0
        targetSdk = 35
        versionCode = 3
        versionName = "0.2.0"
    }

    // Her mimari için ayrı (küçük) APK + hepsini içeren evrensel APK.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    // Release imzası CI'da ortam değişkenlerinden gelir (anahtar depoya girmez). Yoksa release derlenmez, debug kullanılır.
    val keystorePath: String? = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    packaging {
        jniLibs {
            // Servis ikilileri lib*.so adıyla gelir; kurulumda nativeLibraryDir'e çıkarılırlar (exec için şart).
            useLegacyPackaging = true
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

dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")
}
