import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The server address, the fingerprint of its key and the device key live outside the sources.
val secrets = Properties().apply { rootDir.resolve("../.secrets/device.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
val signing = Properties().apply { rootDir.resolve("../.secrets/release.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
fun secret(name: String) = "\"${secrets.getProperty(name, "")}\""

android {
    namespace = "io.github.qd3uss.overform"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "io.github.qd3uss.overform"
        minSdk = 34
        targetSdk = 37
        versionCode = 3
        versionName = "0.2.1"
        buildConfigField("String", "SERVER_URL", secret("url"))
        buildConfigField("String", "SERVER_PIN", secret("pin"))
        buildConfigField("String", "DEVICE_TOKEN", secret("token"))
    }
    // One key for both builds: the debug one can be installed over the release one and back without losing permissions.
    signingConfigs {
        if (signing.containsKey("store")) create("own") {
            storeFile = rootDir.resolve("../.secrets/release.jks"); keyAlias = "overform"
            storePassword = signing.getProperty("store"); keyPassword = signing.getProperty("store")
        }
    }
    buildTypes {
        val own = signingConfigs.findByName("own")
        debug { own?.let { signingConfig = it } }
        release {
            own?.let { signingConfig = it }
            isMinifyEnabled = true; isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213") // Android's own is only a stub in unit tests.
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
}
