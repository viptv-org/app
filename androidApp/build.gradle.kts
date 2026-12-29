import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("androidx.baselineprofile")
}
// Shipped ABIs: each has the Rust engine, the FFmpeg audio decoder and the torrent runtime.
val shippedAbis = listOf("armeabi-v7a", "arm64-v8a", "x86_64")
// -Pviptv.abis=x86_64 (comma list) builds and packages only those ABIs, for fast emulator loops.
// Without it every shipped ABI is built. Builds that are distributed must not pass it.
val selectedAbis: List<String> = providers.gradleProperty("viptv.abis").orNull?.let { value ->
    val requested = value.split(",").map(String::trim).filter(String::isNotEmpty)
    val unknown = requested - shippedAbis
    if (requested.isEmpty() || unknown.isNotEmpty()) {
        throw GradleException("viptv.abis: unknown ABI ${unknown.joinToString().ifEmpty { "(empty)" }}; supported: ${shippedAbis.joinToString()}")
    }
    shippedAbis.filter { it in requested }
} ?: shippedAbis
// An opt-in benchmark install keeps the normal package and its sessions intact.
val performanceQa = providers.gradleProperty("viptv.performanceQa").orNull == "true"
val abiSplits = providers.gradleProperty("viptv.abiSplits").orNull == "true" ||
    providers.environmentVariable("VIPTV_ANDROID_ABI_SPLITS").orNull == "true"
// Every build gets its own version from git (docs/APP_UPDATES.md): versionCode is a base plus the
// commit count, so a later commit on main always has a higher one, and the same commit always
// builds the same version. Without git (a source archive) the build is 0.1.0+unknown.
val versionCodeBase = 1000
fun gitOutput(vararg args: String): String? = try {
    providers.exec { commandLine("git", *args); workingDir = rootDir; isIgnoreExitValue = true }
        .standardOutput.asText.get().trim().takeIf { it.isNotEmpty() }
} catch (_: Exception) { null }
val commitCount = gitOutput("rev-list", "--count", "HEAD")?.toIntOrNull()
val commitSha = gitOutput("rev-parse", "--short=7", "HEAD")
val appVersionCode = versionCodeBase + (commitCount ?: 0)
val appVersionName = if (commitCount != null && commitSha != null) "0.1.$commitCount+$commitSha" else "0.1.0+unknown"
android {
    namespace = "org.viptv.experiment"
    compileSdk = 37
    defaultConfig {
        applicationId = "org.viptv.experiment"; minSdk = 26; targetSdk = 36; versionCode = appVersionCode; versionName = appVersionName
        // Package only ABIs with both the Rust engine and FFmpeg audio decoder.
        ndk { abiFilters += selectedAbis }
        // Optional prefilled sign-in server for dev builds: -Pviptv.defaultServer=https://host
        val defaultServer = providers.gradleProperty("viptv.defaultServer").orNull.orEmpty()
        require(defaultServer.isEmpty() || Regex("https://[A-Za-z0-9.-]+(:[0-9]+)?").matches(defaultServer)) { "viptv.defaultServer must be an https origin" }
        val serverUri = defaultServer.takeIf(String::isNotEmpty)?.let(URI::create)
        require(serverUri == null || (serverUri.host != null && (serverUri.port == -1 || serverUri.port in 1..65535))) {
            "viptv.defaultServer must have a valid host and HTTPS port"
        }
        buildConfigField("String", "DEFAULT_SERVER", "\"$defaultServer\"")
        buildConfigField("String", "BUILD_COMMIT", "\"${commitSha ?: "unknown"}\"")
        for ((property, field) in listOf("viptv.updateFeed" to "UPDATE_FEED", "viptv.updateFallback" to "UPDATE_FALLBACK")) {
            val address = providers.gradleProperty(property).orNull.orEmpty()
            require(address.isEmpty() || Regex("(https://|http://(127\\.0\\.0\\.1|localhost)(:[0-9]+)?/)[^\"\\\\\\s]*").matches(address)) {
                "$property must be an https URL (plain http only on 127.0.0.1 or localhost)" }
            buildConfigField("String", field, "\"$address\"")
        }
        buildConfigField("boolean", "APP_UPDATES", "true")
        val serverHost = serverUri?.host?.lowercase()
        manifestPlaceholders["viptvLinkHost"] = serverHost ?: "viptv-links.invalid"
        resValue("string", "asset_statements",
            serverHost?.let { "[{\\\"include\\\": \\\"https://$it/.well-known/assetlinks.json\\\"}]" } ?: "[]")
    }
    buildFeatures { compose = true; buildConfig = true; resValues = true }
    signingConfigs {
        create("release") {
            providers.environmentVariable("ANDROID_RELEASE_KEYSTORE_PATH").orNull?.let { storeFile = file(it) }
            storePassword = providers.environmentVariable("ANDROID_RELEASE_STORE_PASSWORD").orNull
            keyAlias = providers.environmentVariable("ANDROID_RELEASE_KEY_ALIAS").orNull
            keyPassword = providers.environmentVariable("ANDROID_RELEASE_KEY_PASSWORD").orNull
        }
    }
    buildTypes {
        getByName("debug") {
            if (providers.gradleProperty("viptv.torrentQa").orNull == "true") {
                applicationIdSuffix = ".torrentqa"
                // The feed's APK is org.viptv.experiment; this package cannot install it over itself.
                buildConfigField("boolean", "APP_UPDATES", "false")
            }
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("qa") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        create("nonMinifiedRelease") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        create("benchmarkRelease") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            if (performanceQa) {
                applicationIdSuffix = ".motion"
                buildConfigField("boolean", "APP_UPDATES", "false")
            }
        }
    }
    packaging.jniLibs.useLegacyPackaging = true
    if (abiSplits) {
        splits {
            abi {
                isEnable = true
                reset()
                include(*selectedAbis.toTypedArray())
                isUniversalApk = true
            }
        }
    }
    if (performanceQa) sourceSets["benchmarkRelease"].res.srcDir("src/performanceQa/res")
    sourceSets["qa"].apply {
        kotlin.srcDir("src/debug/kotlin")
        res.srcDir("src/debug/res")
        manifest.srcFile("src/debug/AndroidManifest.xml")
    }
    if (providers.gradleProperty("viptv.torrentQa").orNull == "true") {
        sourceSets["debug"].kotlin.srcDir("src/torrentQa/kotlin")
        sourceSets["debug"].res.srcDir("src/torrentQa/res")
        sourceSets["debug"].manifest.srcFile("src/torrentQa/AndroidManifest.xml")
    }
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/rustJni").get().asFile)
    // Shared torrent runtime (TORRENT_RUNTIME_REF). Without it the app never advertises native torrents.
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/torrentRuntime/jniLibs").get().asFile)
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/torrentRuntime/assets").get().asFile)
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/subtitleLicenses").get().asFile)
}
androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) {
    it.packaging.dex.useLegacyPackaging.set(false)
}

dependencies {
    // Diagnostic semantics inspection must compile against the shared app's UI
    // version, rather than activity-compose's minimum Compose 1.0 API surface.
    "qaImplementation"("org.jetbrains.compose.ui:ui:1.13.0-alpha02")
    "debugImplementation"("org.jetbrains.compose.ui:ui:1.13.0-alpha02")
    listOf("media3-exoplayer", "media3-exoplayer-hls", "media3-ui").forEach { module ->
        "qaImplementation"("androidx.media3:$module:1.11.1")
        "debugImplementation"("androidx.media3:$module:1.11.1")
    }
    implementation(project(":composeApp"))
    baselineProfile(project(":baselineprofile"))
    implementation("androidx.activity:activity-compose:1.10.1")
    "qaImplementation"("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    "debugImplementation"("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
}
baselineProfile {
    saveInSrc = true
    dexLayoutOptimization = true
}

fun nativeFingerprint(component: String) = providers.exec {
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/android_native.py", "fingerprint", component, "--abis", selectedAbis.joinToString(","))
}.standardOutput.asText.map(String::trim)

val buildAndroidEngine by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/android_native.py", "build", "engine", "--abis", selectedAbis.joinToString(","))
    inputs.property("nativeFingerprint", nativeFingerprint("engine"))
    inputs.files(rootProject.fileTree("native/core") { exclude(".git", "target/**", "**/__pycache__/**") })
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(rootProject.file("tools/android_native.py"), rootProject.file("tools/build_engine.py"), rootProject.file("tools/macos_signing.py"), rootProject.file("tools/android-toolchains.json"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(layout.buildDirectory.dir("generated/rustJni"))
    outputs.dir(layout.buildDirectory.dir("generated/subtitleLicenses"))
    outputs.cacheIf { true }
}

val torrentRuntime = providers.gradleProperty("viptv.torrentRuntime").orNull != "false"
val buildTorrentRuntime by tasks.registering(Exec::class) {
    onlyIf { torrentRuntime }
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/android_native.py", "build", "torrent", "--abis", selectedAbis.joinToString(","))
    inputs.property("nativeFingerprint", nativeFingerprint("torrent"))
    inputs.files(rootProject.file("TORRENT_RUNTIME_REF"), rootProject.file("tools/android_native.py"), rootProject.file("tools/android-toolchains.json"), rootProject.file("tools/build_torrent_runtime.py"), rootProject.file("tools/playback_gateway.py"), file("src/main/java/org/playbackgateway/runtime/NativeRuntime.java"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(layout.buildDirectory.dir("generated/torrentRuntime"))
    outputs.cacheIf { true }
}

val verifyAndroidEngine by tasks.registering(Exec::class) {
    dependsOn(buildAndroidEngine)
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/android_native.py", "build", "engine", "--abis", selectedAbis.joinToString(","))
}
val verifyTorrentRuntime by tasks.registering(Exec::class) {
    dependsOn(buildTorrentRuntime)
    onlyIf { torrentRuntime }
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/android_native.py", "build", "torrent", "--abis", selectedAbis.joinToString(","))
}
tasks.named("preBuild") { dependsOn(verifyAndroidEngine, verifyTorrentRuntime) }
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val missingCredentials = listOf(
        "ANDROID_RELEASE_KEYSTORE_PATH",
        "ANDROID_RELEASE_STORE_PASSWORD",
        "ANDROID_RELEASE_KEY_ALIAS",
        "ANDROID_RELEASE_KEY_PASSWORD",
    ).filter { providers.environmentVariable(it).orNull.isNullOrBlank() }
    doFirst {
        check(missingCredentials.isEmpty()) {
            "Missing release signing credentials: ${missingCredentials.joinToString()}"
        }
    }
}

listOf("qa", "release").forEach { variant ->
    val capitalized = variant.replaceFirstChar(Char::uppercase)
    val check = tasks.register<Exec>("check${capitalized}ReflectiveConstructors") {
        group = "verification"
        dependsOn("minify${capitalized}WithR8")
        workingDir(rootProject.projectDir)
        val manifest = layout.buildDirectory.file("intermediates/merged_manifest/$variant/process${capitalized}MainManifest/AndroidManifest.xml")
        val seeds = layout.buildDirectory.file("outputs/mapping/$variant/seeds.txt")
        inputs.files(manifest, seeds, rootProject.file("tools/check_reflective_constructors.py"))
        commandLine("python3", "tools/check_reflective_constructors.py", manifest.get().asFile.path, seeds.get().asFile.path)
    }
    tasks.matching { it.name == "assemble$capitalized" }.configureEach { dependsOn(check) }
}

// Guard: the debug APK packages exactly the selected ABIs (all shipped ABIs without viptv.abis).
val checkDebugApkAbis by tasks.registering(Exec::class) {
    group = "verification"
    description = "Checks that the debug APK packages exactly the ABIs selected by viptv.abis."
    dependsOn("assembleDebug")
    workingDir(rootProject.projectDir)
    val apk = layout.buildDirectory.file("outputs/apk/debug/androidApp-debug" + (if (abiSplits) "-universal" else "") + ".apk")
    commandLine("python3", "tools/check_apk_abis.py", apk.get().asFile.path, selectedAbis.joinToString(","))
}
