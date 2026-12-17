plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.nataliagonza.videoslivianos"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.nataliagonza.videoslivianos"
        minSdk = 29
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0.$versionCode"
        ndk {
            // Celulares de 64 y de 32 bits. El emulador de pruebas usa x86_64.
            abiFilters += if (System.getenv("PARA_EMULADOR") == "1") listOf("x86_64")
                          else listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // La firma identifica al autor: Android solo actualiza la app si la firma no cambia.
    val llave = System.getenv("LLAVE_ARCHIVO")
    if (llave != null) {
        signingConfigs.create("propia") {
            storeFile = file(llave)
            storePassword = System.getenv("LLAVE_CLAVE")
            keyAlias = "videos"
            keyPassword = System.getenv("LLAVE_CLAVE")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("propia") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // yt-dlp y ffmpeg son ejecutables: Android tiene que extraerlos al instalar
    packaging { jniLibs { useLegacyPackaging = true } }
    lint { checkReleaseBuilds = false }
}

dependencies {
    val motor = "0.18.1"
    implementation("io.github.junkfood02.youtubedl-android:library:$motor")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$motor")
}
