plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.wire)
    alias(libs.plugins.android.lint)
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        // Hides what Java got after 17. Without it, removeFirst() on a list becomes a call that only Android 15 and
        // newer have, and lint does not look for such calls in a module without Android. What Java had by 17 and
        // Android got later still compiles, such as InputStream.readNBytes(int).
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

lint { warningsAsErrors = true }

wire {
    kotlin {}
}

dependencies {
    api(libs.coroutines.core)
    implementation(libs.serialization.json)
    implementation(libs.bouncycastle)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
}
