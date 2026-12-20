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

// CI diagnostic: print failure cause chain as annotations.
gradle.buildFinished {
    if (failure != null) {
        var t: Throwable? = failure
        var depth = 0
        while (t != null && depth < 6) {
            val msg = (t.javaClass.name + ": " + (t.message ?: "")).replace("%", "%25").replace("\n", "%0A")
            println("::error::CAUSE" + depth + " " + msg.take(900))
            t = t.cause
            depth++
        }
    }
}

// CI diagnostic: daemon log scan with plain java.io.
gradle.buildFinished {
    if (failure != null) {
        val daemonRoot = java.io.File(System.getProperty("user.home"), ".gradle/daemon")
        val versions = daemonRoot.listFiles()
        if (versions != null) {
            for (v in versions) {
                val files = v.listFiles()
                if (files != null) {
                    for (f in files) {
                        if (f.name.endsWith(".log")) {
                            println("::error::LOGFILE " + f.absolutePath)
                            val lines = f.readLines()
                            for (line in lines) {
                                if (line.contains("e: file:")) {
                                    println("::error::KERR " + line.trim().replace("%", "%25").take(320))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// CI diagnostic: packed daemon-log compiler errors, one annotation.
gradle.buildFinished {
    if (failure != null) {
        val sb = StringBuilder()
        val daemonRoot = java.io.File(System.getProperty("user.home"), ".gradle/daemon")
        val versions = daemonRoot.listFiles()
        if (versions != null) {
            for (v in versions) {
                val files = v.listFiles()
                if (files != null) {
                    for (f in files) {
                        if (f.name.endsWith(".log")) {
                            sb.append("LOG:").append(f.name).append("%0A")
                            val lines = f.readLines()
                            for (line in lines) {
                                if (line.contains("e: file:")) {
                                    sb.append(line.trim().replace("%", "%25").take(300)).append("%0A")
                                }
                            }
                        }
                    }
                }
            }
        }
        println("::error::KERRPACKED " + sb.toString().take(6000))
    }
}
