plugins {
    id("com.android.test")
    id("androidx.baselineprofile")
}

val baselineMediaUri = providers.gradleProperty("viptv.baselineMediaUri").orNull
    ?: "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"

android {
    namespace = "org.viptv.baselineprofile"
    compileSdk = 37
    targetProjectPath = ":androidApp"
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR"
        buildConfigField("String", "MEDIA_URI", "\"$baselineMediaUri\"")
    }
    buildTypes {
        create("qa") { }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
}

baselineProfile {
    skipBenchmarksOnEmulator = false
    useConnectedDevices = true
}

dependencies {
    implementation("androidx.benchmark:benchmark-macro-junit4:1.5.0")
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation("androidx.test.ext:junit:1.3.0")
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.21")
}
