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

// TEMP diagnostic hook (remove before final).
gradle.buildFinished {
    val failure = this.failure
    if (failure != null) {
        fun esc(s: String) = s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        var cause: Throwable? = failure
        while (cause != null) {
            println("::error title=CI-DIAG::" + esc(cause.javaClass.simpleName + ": " + (cause.message ?: "")))
            cause = cause.cause
        }
        try {
            val roots = arrayOf(
                java.io.File(System.getProperty("user.home"), ".gradle/daemon"),
                java.io.File(System.getProperty("user.home"), ".kotlin")
            )
            var printed = 0
            for (root in roots) {
                val stack = java.util.ArrayDeque<java.io.File>()
                if (root.exists()) stack.push(root)
                while (!stack.isEmpty() && printed < 40) {
                    val f = stack.pop()
                    if (f.isDirectory) {
                        val kids = f.listFiles()
                        if (kids != null) for (k in kids) stack.push(k)
                    } else if (f.name.endsWith(".log") && f.length() < 20000000L) {
                        val reader = java.io.BufferedReader(java.io.FileReader(f))
                        var line = reader.readLine()
                        while (line != null && printed < 40) {
                            if (line.startsWith("e: ")) {
                                val b64 = java.util.Base64.getEncoder()
                                    .encodeToString(line.take(900).toByteArray(Charsets.UTF_8))
                                println("::error title=CI-KOTLIN64::" + b64)
                                printed++
                            }
                            line = reader.readLine()
                        }
                        reader.close()
                    }
                }
            }
            println("::error title=CI-DIAG::kotlin lines=" + printed)
        } catch (e: Throwable) {
            println("::error title=CI-DIAG::scan failed " + esc(e.toString()))
        }
    }
}
