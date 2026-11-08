plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.rmssdwatch.phone"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        // The Wear OS Data Layer only delivers between matching package IDs.
        applicationId = "com.example.rmssdwatch"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.play.services.wearable)
    testImplementation(libs.junit4)
    testImplementation(libs.json.test)
}
