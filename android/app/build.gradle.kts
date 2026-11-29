plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "de.phoneipnumber"
    compileSdk = 35

    defaultConfig {
        applicationId = "de.phoneipnumber"
        minSdk = 28
        targetSdk = 35
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("VERSION_CODE") ?: "0")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    flavorDimensions += "app"
    productFlavors {
        create("user") {
            dimension = "app"
            buildConfigField("boolean", "ADMIN", "false")
            resValue("string", "app_name", "PhoneIPNumber")
        }
        create("admin") {
            dimension = "app"
            applicationIdSuffix = ".admin"
            buildConfigField("boolean", "ADMIN", "true")
            resValue("string", "app_name", "PhoneIPNumber Admin")
        }
    }

    // Public repo: no key in git. Own key via CI secrets KEYSTORE_BASE64 + KEYSTORE_PASSWORD;
    // otherwise the build machine's random debug key (secure, but updates need a reinstall).
    val ownKey = rootProject.file("release.jks")
    val ownPw = System.getenv("KEYSTORE_PASSWORD")
    val hasOwnKey = ownKey.exists() && !ownPw.isNullOrEmpty()
    signingConfigs {
        create("release") {
            if (hasOwnKey) {
                storeFile = ownKey; storePassword = ownPw; keyPassword = ownPw
                keyAlias = "phoneipnumber"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (hasOwnKey) "release" else "debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.getstream:stream-webrtc-android:1.3.10")
}
