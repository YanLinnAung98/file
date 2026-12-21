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
    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}


// TEMP diagnostic hook (remove before final): surface lint/test failure
// details as workflow annotations since run logs are not public.
gradle.buildFinished {
    val failure = this.failure
    if (failure != null) {
        fun esc(s: String) = s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        var cause: Throwable? = failure
        while (cause != null) {
            println("::error title=CI-DIAG::" + esc(cause.javaClass.simpleName + ": " + (cause.message ?: "")))
            cause = cause.cause
        }
        val lintReport = file("build/reports/lint-results-debug.txt")
        if (lintReport.exists()) {
            lintReport.readText().lines().filter { it.contains("Error:") || it.contains("error:") }
                .take(40).forEach { println("::error title=CI-LINT::" + esc(it)) }
        }
        // Kotlin compiler errors land in the Gradle daemon log, not the
        // exception chain; surface them as annotations.
        val home = file(System.getProperty("user.home"))
        listOf(java.io.File(home, ".gradle/daemon"), java.io.File(home, ".kotlin")).forEach { dir ->
            if (dir.exists()) {
                dir.walkTopDown().filter { it.isFile && it.extension == "log" }
                    .sortedByDescending { it.lastModified() }.take(3).forEach { log ->
                        runCatching {
                            log.readLines().filter { it.startsWith("e: ") || it.contains("error: ") }
                                .takeLast(60).forEach { println("::error title=CI-KOTLIN::" + esc(it.take(900))) }
                        }
                    }
            }
        }
        file("build/test-results").walkTopDown().filter { it.extension == "xml" }.forEach { xml ->
            xml.readText().lines().filter { it.contains("<failure") || it.contains("<error") }
                .take(10).forEach { println("::error title=CI-TEST::" + esc(it.trim())) }
        }
    }
}
