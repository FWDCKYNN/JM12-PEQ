import java.util.Base64

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "id.sigir.jm12peq"
    compileSdk = 35

    defaultConfig {
        applicationId = "id.sigir.jm12peq"
        minSdk = 28
        targetSdk = 35
        versionCode = 6
        versionName = "0.2.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    testImplementation(libs.junit)
}

// Ikon disimpan sebagai teks base64 karena push snapshot tidak bisa biner.
// Saat build, ikon di-decode ke folder mipmap.
val generateLauncherIcon by tasks.registering {
    val b64 = rootProject.file("assets/icon-192.png.b64")
    val densities = listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
    inputs.file(b64)
    outputs.files(densities.flatMap { d ->
        listOf(
            file("src/main/res/mipmap-$d/ic_launcher.png"),
            file("src/main/res/mipmap-$d/ic_launcher_round.png"),
        )
    })
    doLast {
        val bytes = Base64.getMimeDecoder().decode(b64.readText())
        densities.forEach { d ->
            val dir = file("src/main/res/mipmap-$d").apply { mkdirs() }
            dir.resolve("ic_launcher.png").writeBytes(bytes)
            dir.resolve("ic_launcher_round.png").writeBytes(bytes)
        }
    }
}
tasks.named("preBuild") { dependsOn(generateLauncherIcon) }
