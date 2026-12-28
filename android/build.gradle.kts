import com.ncorti.ktfmt.gradle.tasks.KtfmtCheckTask
import com.ncorti.ktfmt.gradle.tasks.KtfmtFormatTask

plugins {
    base
    alias(libs.plugins.ktfmt)
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.wire) apply false
}

ktfmt {
    kotlinLangStyle()
    maxWidth = 120
}

// One task for every Kotlin file in every module, so a new module is formatted and checked without setting anything up.
val kotlinFiles =
    fileTree(rootDir) {
        include("**/*.kt", "**/*.kts")
        exclude("**/build/**", "**/.gradle/**")
    }

tasks.register<KtfmtFormatTask>("format") { source = kotlinFiles }

val formatCheck = tasks.register<KtfmtCheckTask>("formatCheck") { source = kotlinFiles }

tasks.check { dependsOn(formatCheck) }
