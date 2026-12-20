import java.util.Properties
import java.io.FileInputStream

// Probe HuBERT NPU (Task 22): aplikasi uji terpisah, tidak memengaruhi aplikasi utama.
// Tujuan: mereproduksi NaN keluaran NPU MediaTek pada graf HuBERT, menemukan operator/tahap
// penyebabnya lewat uji operator mini + bisect tahap, lalu menguji kandidat perbaikan.
plugins {
    id("com.android.application")
}

val litertVersion = "2.4.2"

android {
    namespace = "com.danzfadlullah.npuprobe"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.danzfadlullah.npuprobe"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "npuprobe-1.2-stages"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    val signingProps = (project.findProperty("signingProps") as String?)?.let { path ->
        Properties().apply { FileInputStream(path).use { load(it) } }
    }
    signingConfigs {
        if (signingProps != null) create("taocrypt") {
            storeFile = file(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
            storeType = "pkcs12"
        }
    }
    buildTypes {
        if (signingProps != null) {
            getByName("debug") { signingConfig = signingConfigs.getByName("taocrypt") }
            getByName("release") { signingConfig = signingConfigs.getByName("taocrypt") }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        // LiteRT / MediaTek dispatch memuat .so dari lib dir
        jniLibs { useLegacyPackaging = true }
    }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("com.google.ai.edge.litert:litert:$litertVersion")
    implementation("com.google.ai.edge.litert:litert-npu-runtime-mediatek:$litertVersion")
    implementation("com.google.flatbuffers:flatbuffers-java:24.3.25")
    testImplementation("junit:junit:4.13.2")
}