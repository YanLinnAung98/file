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
        versionCode = 5
        versionName = "0.5.0"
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

// CI diagnostic: surface lint/test failure details as GitHub annotations
// (job logs are not readable through the connector). Harmless locally.
gradle.buildFinished {
    if (failure != null) {
        val lintTxt = layout.projectDirectory.file("build/reports/lint-results-debug.txt").asFile
        if (lintTxt.exists()) {
            lintTxt.readLines()
                .filter { it.contains("Error:") || it.contains("error:") }
                .take(40)
                .forEach { println("::error::LINT " + it.replace("%", "%25")) }
        } else {
            println("::error::NO_LINT_REPORT")
        }
        val testDir = layout.projectDirectory.dir("build/test-results/testDebugUnitTest").asFile
        testDir.listFiles { f -> f.name.endsWith(".xml") }?.forEach { xml ->
            xml.readLines().filter { it.contains("<failure") || it.contains("<error") }
                .take(10)
                .forEach { println("::error::TEST " + it.trim().replace("%", "%25")) }
        }
        println("::error::BUILD_FAILURE " + (failure?.message ?: "unknown").replace("%", "%25"))
    }
}

// CI diagnostic 2: capture compiler output for annotations.
System.setProperty("kotlin.compiler.execution.strategy", "in-process")
val capturedLog = java.util.Collections.synchronizedList(mutableListOf<String>())
logging.addStandardOutputListener { capturedLog.add(it.toString()) }
logging.addStandardErrorListener { capturedLog.add(it.toString()) }
gradle.buildFinished {
    if (failure != null) {
        val errs = capturedLog.filter { it.contains("e: ") || it.contains("error:") || it.contains("Unresolved") }
        if (errs.isEmpty()) println("::error::NO_CAPTURED_COMPILER_OUTPUT lines=" + capturedLog.size)
        errs.take(40).forEach { println("::error::KOTLIN " + it.trim().replace("%", "%25").take(400)) }
    }
}

// CI diagnostic 3: internal log listener, single packed annotation.
val logEvents = java.util.Collections.synchronizedList(mutableListOf<String>())
try {
    val lm = gradle.services.get(org.gradle.internal.logging.LoggingManagerInternal::class.java)
    lm.addOutputEventListener { event ->
        if (event is org.gradle.internal.logging.events.LogEvent) {
            val msg = event.message ?: ""
            if (msg.contains("e: ") || msg.contains("error:") || msg.contains("Unresolved")) logEvents.add(msg)
        }
    }
} catch (t: Throwable) {
    println("::error::LOG_LISTENER_FAILED " + t.message)
}
gradle.buildFinished {
    if (failure != null) {
        val packed = logEvents.distinct().take(30).joinToString("%0A") { it.trim().replace("%", "%25").replace("\n", "%0A").take(300) }
        println("::error::KOTLIN_PACKED " + if (packed.isEmpty()) "EMPTY" else packed)
    }
}
