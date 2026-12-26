plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val buildNo = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.nb6rules.obraessentials"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.nb6rules.obraessentials"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNo
        versionName = "3.2.$buildNo"
    }
    signingConfigs {
        create("obra") {
            storeFile = rootProject.file("obra.keystore")
            storePassword = "obraessentials"
            keyAlias = "obra"
            keyPassword = "obraessentials"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("obra")
        }
        debug { signingConfig = signingConfigs.getByName("obra") }
    }
    // The 3D viewer and divider calculator are shared with the iPhone app.
    sourceSets["main"].assets.srcDirs("../../OBRAEssentials/Resources")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    androidResources { noCompress += listOf("wasm") }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    val camerax = "1.4.1"
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    // Bundled model: reads SMD codes offline.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.ar:core:1.47.0")
}
