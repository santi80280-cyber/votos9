import java.util.Properties

plugins {
    id("com.android.application") version "8.5.2"
    id("org.jetbrains.kotlin.android") version "1.9.24"
}

val firma = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    // V7.21b: librerías nativas comprimidas dentro del APK (descarga más liviana; Android las extrae al instalar)
    packaging { jniLibs { useLegacyPackaging = true } }
    namespace = "co.santiago.senales60s"
    compileSdk = 34

    defaultConfig {
        applicationId = "co.santiago.senalesvotos9"
        minSdk = 26
        targetSdk = 34
        versionCode = 137
        versionName = "V9.0 Visual"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // V7 · FIRMA SEGURA: ninguna contraseña ni archivo de firma vive en el código.
    // La firma se toma de keystore.properties (en la raíz, fuera del control de versiones) o de variables de entorno:
    //   SV_KEYSTORE_FILE, SV_KEYSTORE_PASSWORD, SV_KEY_ALIAS, SV_KEY_PASSWORD
    // Sin ellas se compila con la firma de depuración de Android (sirve para probar, pero NO se instala encima de la app).
    fun secreto(k: String, env: String): String? = (firma.getProperty(k) ?: System.getenv(env))?.takeIf { it.isNotBlank() }
    val ksFile = secreto("storeFile", "SV_KEYSTORE_FILE")
    signingConfigs {
        if (ksFile != null && file(ksFile).exists()) {
            create("privada") {
                storeFile = file(ksFile)
                storePassword = secreto("storePassword", "SV_KEYSTORE_PASSWORD")
                keyAlias = secreto("keyAlias", "SV_KEY_ALIAS")
                keyPassword = secreto("keyPassword", "SV_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfigs.findByName("privada")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("privada")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("com.google.mlkit:text-recognition:16.0.1")
    testImplementation("junit:junit:4.13.2")
    // V7: JSON real en las pruebas (sin esto, org.json de Android devuelve vacío y no se prueba la migración)
    testImplementation("org.json:json:20231013")
}
