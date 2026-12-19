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
        versionCode = 2
        versionName = "0.2.0"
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

// TEMP DIAGNOSTIC (remove after CI is green): surface failure details as
// GitHub annotations so they are visible without log access.
gradle.buildFinished {
    val failure = this.failure
    if (failure != null) {
        var e: Throwable? = failure
        var depth = 0
        while (e != null && depth < 6) {
            e.message?.lineSequence()?.take(100)?.forEach { println("::error::BUILD $it") }
            e = e.cause
            depth++
        }
        val report = file("build/reports/lint-results-debug.txt")
        if (report.exists()) {
            report.readLines().filter { it.contains("Error:") || it.contains("error:") }
                .take(60).forEach { println("::error::LINT $it") }
        }
        file("build/test-results/testDebugUnitTest").listFiles()
            ?.filter { it.name.endsWith(".xml") }
            ?.forEach { xml ->
                xml.readLines().filter { it.contains("<failure") || it.contains("<error") }
                    .take(20).forEach { println("::error::TEST $it") }
            }
    }
}
