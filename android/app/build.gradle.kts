plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.zapp.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.zapp.android"
        minSdk = 26
        targetSdk = 35
        versionCode = System.getenv("ZAPP_BUILD")?.toInt() ?: 1
        versionName = "1.1.$versionCode"
    }

    val releaseStore = System.getenv("ZAPP_STORE")
    if (releaseStore != null) signingConfigs.create("distribution") {
        storeFile = file(releaseStore)
        storeType = "PKCS12"
        storePassword = System.getenv("ZAPP_ANDROID_PASSWORD")
        keyAlias = "zapp"
        keyPassword = storePassword
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (releaseStore == null) "debug" else "distribution")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
