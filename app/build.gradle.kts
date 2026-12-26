plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
// Release signing comes from environment variables (never from files in the repo):
// PALMFORGE_KEYSTORE (path), PALMFORGE_KEYSTORE_PASSWORD, PALMFORGE_KEY_ALIAS, PALMFORGE_KEY_PASSWORD.
val releaseKeystore: String? = System.getenv("PALMFORGE_KEYSTORE")?.takeIf { it.isNotBlank() && file(it).exists() }
val hasReleaseSigning = releaseKeystore != null

android {
    namespace = "dev.aienv"
    compileSdk = 35
    defaultConfig { applicationId = "dev.aienv"; minSdk = 26; targetSdk = 35; versionCode = 22; versionName = "0.21" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystore!!)
                storePassword = System.getenv("PALMFORGE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PALMFORGE_KEY_ALIAS")
                keyPassword = System.getenv("PALMFORGE_KEY_PASSWORD") ?: System.getenv("PALMFORGE_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("release") {
            isDebuggable = false
            isJniDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
    }
    lint {
        // Release builds fail on lint errors (not warnings) so release regressions are caught.
        checkReleaseBuilds = true
        abortOnError = true
        warningsAsErrors = false
        // The Termux bash path is intentionally fixed by Termux's RUN_COMMAND contract.
        disable += setOf("SdCardPath")
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20160810")
}
