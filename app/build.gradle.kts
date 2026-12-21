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
    lint { abortOnError = false }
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

listOf("compileDebugKotlin").forEach { taskName ->
    val probeName = "probe_" + taskName
    tasks.register(probeName) {
        doLast {
            System.out.println("::error title=CI-TASK::finalized " + taskName)
            val daemonDir = java.io.File(System.getProperty("user.home"), ".gradle/daemon")
            var found = 0
            if (daemonDir.exists()) {
                daemonDir.walkTopDown().filter { it.isFile && it.name.endsWith(".log") }.forEach { logFile ->
                    logFile.useLines { lines ->
                        lines.filter { it.contains("e: ") || it.contains("error:") }.take(15).forEach { line ->
                            if (found < 15) {
                                found++
                                val clean = line.replace("%", "%25").replace("\r", " ").take(800)
                                System.out.println("::error title=CI-LOG::" + clean)
                            }
                        }
                    }
                }
            }
            System.out.println("::error title=CI-TASK::scan found " + found)
            System.out.flush()
        }
    }
    tasks.matching { it.name == taskName }.configureEach { finalizedBy(probeName) }
}
