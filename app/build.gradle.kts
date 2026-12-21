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
kotlin {
    compilerOptions {
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
        optIn.add("androidx.compose.foundation.ExperimentalFoundationApi")
        optIn.add("androidx.compose.foundation.layout.ExperimentalLayoutApi")
        optIn.add("androidx.compose.animation.ExperimentalAnimationApi")
        optIn.add("androidx.compose.ui.ExperimentalComposeUiApi")
    }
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


// TEMP diagnostic hook (remove before final): surface failure details
// as workflow annotations since run logs are not public.
gradle.buildFinished {
    val failure = this.failure
    if (failure != null) {
        fun esc(s: String): String {
            return s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        }
        var cause: Throwable? = failure
        while (cause != null) {
            println("::error title=CI-DIAG::" + esc(cause.javaClass.simpleName + ": " + (cause.message ?: "")))
            cause = cause.cause
        }
        try {
            val homeDir = java.io.File(System.getProperty("user.home"))
            val daemonDir = java.io.File(homeDir, ".gradle/daemon")
            val logs = mutableListOf<java.io.File>()
            if (daemonDir.exists()) {
                daemonDir.walkTopDown().forEach { f ->
                    if (f.isFile && f.extension == "log") logs.add(f)
                }
            }
            logs.sortByDescending { it.lastModified() }
            var printed = 0
            for (log in logs.take(2)) {
                for (line in log.readLines()) {
                    if ((line.startsWith("e: ") || line.contains("error: ")) && printed < 60) {
                        println("::error title=CI-KOTLIN::" + esc(line.take(900)))
                        printed++
                    }
                }
            }
            println("::error title=CI-DIAG::daemon logs scanned=" + logs.size + " kotlin lines=" + printed)
        } catch (e: Exception) {
            println("::error title=CI-DIAG::scan failed: " + esc(e.toString()))
        }
        try {
            val lintReport = file("build/reports/lint-results-debug.txt")
            if (lintReport.exists()) {
                for (line in lintReport.readLines()) {
                    if (line.contains("Error:") || line.contains("error:")) {
                        println("::error title=CI-LINT::" + esc(line.take(900)))
                    }
                }
            }
        } catch (e: Exception) {
            println("::error title=CI-DIAG::lint scan failed: " + esc(e.toString()))
        }
    }
}
