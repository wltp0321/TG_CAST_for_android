plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "org.tgcast.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.tgcast.android"
        minSdk = 26          // Android 8.0: USB host + MediaProjection + MediaCodec surface input
        targetSdk = 35
        versionCode = 7
        versionName = "0.2.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so the APK installs as-is; use your own key for distribution (README).
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation(bom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")

    testImplementation("junit:junit:4.13.2")
    // screen-size checks: the Compose screens rendered on the JVM (Robolectric native graphics)
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// The JVM tests can run the streaming protocol against the goggles' PC Display bridge built for the host
// (tinkerglass: mods/pcdisplay/bridge/build.sh); point HOST_BRIDGE at that binary to enable them.
tasks.withType<Test>().configureEach {
    System.getenv("HOST_BRIDGE")?.let { environment("HOST_BRIDGE", it) }
    System.getenv("CONTROL_VECTORS")?.let { environment("CONTROL_VECTORS", it) }
    testLogging { events("passed", "skipped", "failed"); showStandardStreams = true }
}
