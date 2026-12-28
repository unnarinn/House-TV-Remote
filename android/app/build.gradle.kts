plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.houseremote"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        // Never change this: phones would see a different app, and Play would refuse the update.
        applicationId = "app.houseremote"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "0.2"
    }

    buildTypes {
        release {
            optimization { enable = true }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint { warningsAsErrors = true }

    packaging {
        // BouncyCastle ships the same two files in each of its parts.
        resources.pickFirsts += listOf("META-INF/LICENSE.md", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation(libs.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    lintChecks(libs.compose.lints)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.json)
    testImplementation(libs.junit)
}
