plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.profilemanager"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.profilemanager"
        minSdk = 26
        targetSdk = 35
        versionCode = 8
        versionName = "0.7.0"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-gif:2.7.0")
    implementation("io.coil-kt:coil-svg:2.7.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.guava:guava:32.1.2-android")
    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

// TEMP diagnostic hook (remove before final)
gradle.buildFinished {
    val failure = this.failure
    if (failure != null) {
        try {
            val daemonRoot = java.io.File(System.getProperty("user.home"), ".gradle/daemon")
            var count = 0
            daemonRoot.walkTopDown().filter { it.isFile && it.name.endsWith(".log") }.forEach { f ->
                f.forEachLine { line ->
                    if (count < 40 && (line.startsWith("e: ") || line.contains(": error:"))) {
                        println("::error title=CI-KOTLIN::" + line.replace("%", "%25").take(900))
                        count++
                    }
                }
            }
            println("::error title=CI-DIAG::kotlin error lines=" + count)
            val lint = java.io.File(project.projectDir, "build/reports/lint-results-debug.txt")
            println("::error title=CI-DIAG::lint report exists=" + lint.exists())
            if (lint.exists()) {
                var lintCount = 0
                lint.forEachLine { line ->
                    if (lintCount < 40 && line.contains("Error:")) {
                        println("::error title=CI-LINT::" + line.replace("%", "%25").take(900))
                        lintCount++
                    }
                }
                println("::error title=CI-DIAG::lint error lines=" + lintCount)
            }
            var cause: Throwable? = failure
            while (cause != null) {
                println("::error title=CI-DIAG::" + cause.javaClass.simpleName + ": " + (cause.message ?: "").replace("%", "%25").take(500))
                cause = cause.cause
            }
        } catch (t: Throwable) {
            println("::error title=CI-DIAG::scan failed " + t.javaClass.simpleName + " " + (t.message ?: ""))
        }
    }
}
