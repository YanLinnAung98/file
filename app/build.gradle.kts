import java.io.File as JFile
import java.nio.file.Files as JFiles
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

// CI diagnostic daemon scan.
gradle.buildFinished {
    if (failure != null) {
        val home = System.getProperty("user.home")
        println("::error::DIAGHOME " + home)
        val daemonRoot = JFile(home, ".gradle/daemon")
        val versions = daemonRoot.listFiles()
        println("::error::DIAGVERS " + (versions?.size ?: -1))
        if (versions != null) {
            for (v in versions) {
                val files = v.listFiles()
                if (files != null) {
                    for (f in files) {
                        if (f.name.endsWith(".log")) {
                            val text = String(JFiles.readAllBytes(f.toPath()), Charsets.UTF_8)
                            val idx = text.indexOf("What went wrong")
                            println("::error::DIAGLOG " + f.name + " idx " + idx)
                            if (idx >= 0) {
                                val end = minOf(text.length, idx + 3500)
                                val snippet = text.substring(idx, end)
                                println("::error::KERRSNIP " + snippet.replace("%", "%25").replace("\n", "%0A"))
                            }
                        }
                    }
                }
            }
        }
        val lintTxt = JFile(projectDir, "build/reports/lint-results-debug.txt")
        println("::error::LINTEXISTS " + lintTxt.exists())
        if (lintTxt.exists()) {
            val lt = String(JFiles.readAllBytes(lintTxt.toPath()), Charsets.UTF_8)
            val errIdx = lt.indexOf(": Error:")
            println("::error::LINTERRIDX " + errIdx + " len " + lt.length)
            if (errIdx >= 0) {
                val start = maxOf(0, errIdx - 400)
                println("::error::LINTSNIP " + lt.substring(start, minOf(lt.length, errIdx + 3000)).replace("%", "%25").replace("\n", "%0A"))
            } else {
                println("::error::LINTSNIP " + lt.takeLast(3000).replace("%", "%25").replace("\n", "%0A"))
            }
        }
        val testDir = JFile(projectDir, "build/test-results/testDebugUnitTest")
        val testFiles = testDir.listFiles()
        println("::error::TESTFILES " + (testFiles?.size ?: -1))
        if (testFiles != null) {
            for (tf in testFiles) {
                if (tf.name.endsWith(".xml")) {
                    val tt = String(JFiles.readAllBytes(tf.toPath()), Charsets.UTF_8)
                    if (tt.contains("failures=\"") && !tt.contains("failures=\"0\"")) {
                        println("::error::TESTSNIP " + tf.name + " " + tt.take(2000).replace("%", "%25").replace("\n", "%0A"))
                    }
                }
            }
        }
    }
}
