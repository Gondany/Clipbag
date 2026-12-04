import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Datos de la llave de firma (se guardan aparte, nunca dentro del código)
// Se busca en «firma» junto al código o, si no está, en la carpeta de al lado (android\firma)
val carpetaFirma = listOf(rootProject.file("firma"), rootProject.file("../firma"))
    .firstOrNull { it.resolve("firma.properties").exists() } ?: rootProject.file("firma")
val firma = Properties().apply {
    val archivo = carpetaFirma.resolve("firma.properties")
    if (archivo.exists()) archivo.inputStream().use { load(it) }
}

android {
    namespace = "com.descargador.mp3mp4"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.descargador.mp3mp4"
        minSdk = 24
        targetSdk = 35
        versionCode = 9
        versionName = "1.6.1"
    }

    signingConfigs {
        create("release") {
            storeFile = carpetaFirma.resolve(firma.getProperty("archivo") ?: "descargador.jks")
            storePassword = firma.getProperty("clave")
            keyAlias = firma.getProperty("alias")
            keyPassword = firma.getProperty("clave")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    // Una APK por tipo de procesador, para que pese menos
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    // Python, ffmpeg y QuickJS se ejecutan desde la carpeta de librerías: deben ir descomprimidos
    packaging {
        jniLibs { useLegacyPackaging = true }
        // el diccionario japonés trae archivos de texto repetidos que no hacen falta en la app
        resources { excludes += setOf("META-INF/CONTRIBUTORS.md", "META-INF/LICENSE.md", "META-INF/NOTICE.md") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    val motor = "0.18.1"
    implementation("io.github.junkfood02.youtubedl-android:library:$motor")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$motor")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Reproductor de música y video (el oficial de Google, sin anuncios)
    val media3 = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.palette:palette-ktx:1.0.0")  // colores de la portada para el fondo
    implementation("com.atilika.kuromoji:kuromoji-ipadic:0.9.0")  // leer kanji para mostrar letras en romaji
}
