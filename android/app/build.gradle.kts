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
        versionCode = 3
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
        // Files from the libraries that nothing here reads. Those in META-INF/services have to stay: in a release,
        // coroutines find the main thread only through them.
        resources.excludes +=
            listOf(
                "DebugProbesKt.bin",
                "META-INF/LICENSE.md",
                "META-INF/androidx/**/LICENSE.txt",
                "kotlin/**",
                "org/bouncycastle/**",
            )
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation(libs.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    lintChecks(libs.compose.lints)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.json)
    testImplementation(libs.junit)
}
