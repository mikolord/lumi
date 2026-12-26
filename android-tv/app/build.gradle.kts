plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "club.netcraze.phototv"
    buildToolsVersion = "35.0.1"
    compileSdk = libs.versions.compileSdk.get().toInt()

    // Keep test installs and their update channel separate from the original signed app.
    val sideBySide = providers.gradleProperty("lumiPreview").orNull == "true"
    defaultConfig {
        applicationId = "club.netcraze.lumi"
        manifestPlaceholders["lumiLabel"] = if (sideBySide) "Lumi Beta" else "@string/app_name"
        minSdk = 26
        targetSdk = 34
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 22
        versionName = "0.9.0-beta4"
    }

    buildTypes {
        debug {
            if (sideBySide) applicationIdSuffix = ".preview"
        }
        release {
            isMinifyEnabled = false
            if (sideBySide) applicationIdSuffix = ".beta"
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        // PlayerView/DefaultMediaSourceFactory из Media3 помечены @UnstableApi — это нормально для клиентского приложения.
        disable += "UnsafeOptInUsageError"
        abortOnError = false
    }
}

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation(libs.okhttp)
    implementation(libs.coil)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.zxing.core)
    implementation(libs.recyclerview)
}
