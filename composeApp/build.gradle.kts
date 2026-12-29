import viptv.CheckLicencesTask
import viptv.GenerateLicencesTask
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "org.viptv.app.shared"; compileSdk = 37; minSdk = 26; androidResources.enable = true
        // Robolectric host tests run Media3's real subtitle parsers and SubtitleView drawing on the JVM.
        withHostTest { isIncludeAndroidResources = true }
    }
    jvm("desktop")
    wasmJs { browser(); binaries.executable() }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework { baseName = "VIPTVShared"; isStatic = true }
    }
    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation("com.composables:icons-lucide-cmp:2.2.1")
            implementation("com.composables:composeunstyled-toggle-switch:2.10.0")
            implementation("io.github.alexzhirkevich:qrose:1.3.1")
            implementation("dev.chrisbanes.haze:haze-blur:2.0.1")
            implementation(compose.components.resources)
            implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
            implementation("org.jetbrains.androidx.navigationevent:navigationevent-compose:1.1.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:atomicfu:0.28.0")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
            implementation("io.ktor:ktor-client-core:3.4.0")
            implementation("io.coil-kt.coil3:coil-compose:3.6.3")
            implementation("io.coil-kt.coil3:coil-network-ktor3:3.6.3")
        }
        val nativePlayerMain by creating {
            dependsOn(commonMain.get())
            kotlin.srcDir(rootProject.file("native/core/generated/native-kotlin"))
            dependencies {
                implementation("io.ktor:ktor-client-core:3.4.0")
                implementation("io.ktor:ktor-client-okhttp:3.4.0")
            }
        }
        androidMain {
            dependsOn(nativePlayerMain)
            if (providers.gradleProperty("viptv.torrentQa").orNull == "true") {
                kotlin.srcDir("src/androidTorrentQa/kotlin")
            }
            dependencies {
                implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
                implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
                implementation("androidx.activity:activity-compose:1.10.1")
                // Add a device reads the TV's pairing QR with CameraX and ML Kit, whose barcode model ships in the APK.
                listOf("camera-core", "camera-camera2", "camera-lifecycle", "camera-view").forEach { implementation("androidx.camera:$it:1.6.1") }
                implementation("com.google.mlkit:barcode-scanning:17.3.0")
                implementation("net.java.dev.jna:jna:5.17.0@aar")
                implementation(project(":media3-ffmpeg"))
                implementation("com.squareup.okhttp3:okhttp:4.12.0")
                implementation("com.google.android.gms:play-services-cast-framework:22.3.1")
                listOf("credentials", "credentials-play-services-auth").forEach { implementation("androidx.credentials:$it:1.6.0") }
                implementation("androidx.mediarouter:mediarouter:1.8.1")
                implementation("androidx.tvprovider:tvprovider:1.1.0")
                listOf("media3-exoplayer", "media3-exoplayer-hls", "media3-exoplayer-dash", "media3-ui", "media3-session").forEach { implementation("androidx.media3:$it:1.11.1") }
                listOf("ass-kt", "ass-media").forEach { implementation("io.github.peerless2012:$it:0.5.1") }
            }
        }
        // Desktop and web draw every popup as a layer on the window's own canvas.
        val canvasLayersMain by creating { dependsOn(commonMain.get()) }
        wasmJsMain { dependsOn(canvasLayersMain) }
        val desktopMain by getting {
            dependsOn(nativePlayerMain)
            dependsOn(canvasLayersMain)
            resources.srcDir(layout.buildDirectory.dir("nativeResources"))
            resources.srcDir(layout.buildDirectory.dir("torrentResources"))
            resources.srcDir(layout.buildDirectory.dir("mpvResources"))
            dependencies {
                implementation(compose.desktop.currentOs); implementation("net.java.dev.jna:jna:5.17.0")
            }
        }
        val desktopTest by getting {
            dependencies {
                implementation(kotlin("test-junit"))
                implementation("junit:junit:4.13.2")
                implementation("org.brotli:dec:0.1.2")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-debug:1.10.2")
                implementation("org.junit.platform:junit-platform-launcher:1.14.5")
                runtimeOnly("org.junit.vintage:junit-vintage-engine:5.14.5")
            }
        }
        // The manual nativePlayerMain dependsOn edges disable the default
        // hierarchy template, so the iOS source set must be wired explicitly.
        val iosMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                implementation("io.ktor:ktor-client-darwin:3.4.0")
            }
        }
        val iosArm64Main by getting { dependsOn(iosMain) }
        val iosSimulatorArm64Main by getting { dependsOn(iosMain) }
        wasmJsMain.dependencies {
            implementation(npm("hls.js", "1.7.3"))
            implementation("org.jetbrains.kotlinx:kotlinx-browser:0.5.0")
            implementation("io.ktor:ktor-client-core:3.4.0")
            implementation("io.ktor:ktor-client-js:3.4.0")
        }
        getByName("androidHostTest").dependencies {
            implementation(kotlin("test-junit"))
            implementation("junit:junit:4.13.2")
            implementation("org.robolectric:robolectric:4.17")
            implementation("org.junit.platform:junit-platform-launcher:1.14.5")
            runtimeOnly("org.junit.vintage:junit-vintage-engine:5.14.5")
            // AndroidForegroundTest: a real activity lifecycle against a fake server.
            implementation("androidx.activity:activity:1.10.1")
            implementation("io.ktor:ktor-client-mock:3.4.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
            implementation("com.squareup.okhttp3:okhttp-tls:5.3.2")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("io.ktor:ktor-client-mock:3.4.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
    }
}

// On the JUnit Platform the Android plugin asks for kotlin-test-junit5, whose @Test the vintage engine skips.
configurations.matching { it.name == "androidHostTestCompileClasspath" || it.name == "androidHostTestRuntimeClasspath" }.configureEach {
    resolutionStrategy.capabilitiesResolution.withCapability("org.jetbrains.kotlin:kotlin-test-framework-impl") {
        select("org.jetbrains.kotlin:kotlin-test-junit:0")
    }
}

// Robolectric's native graphics reach raw FileDescriptor internals on JDK 17+.
tasks.withType<Test>().matching { it.name == "testAndroidHostTest" }.configureEach {
    useJUnitPlatform()
    jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
    // Every simulated SDK adds about 60 MB of live heap to this one JVM.
    maxHeapSize = "1g"
}

tasks.withType<Test>().matching { it.name == "desktopTest" }.configureEach {
    val forks = providers.gradleProperty("viptv.desktopTestForks").orNull?.toInt() ?: 1
    maxParallelForks = minOf(forks, gradle.startParameter.maxWorkerCount)
    systemProperty("viptv.disableImageDiskCache", "true")
    useJUnitPlatform()
    val guardrailReports = layout.buildDirectory.dir("reports/test-guardrails")
    systemProperty("viptv.testTimeoutSeconds", providers.gradleProperty("viptv.testTimeoutSeconds").orElse("60").get())
    environment("DBUS_SESSION_BUS_ADDRESS", "unix:path=/dev/null") // Skiko's system theme query waits out the desktop portal's D-Bus timeout on the first frame.
    systemProperty("viptv.testLeakCheck", providers.gradleProperty("viptv.testLeakCheck").orElse("true").get())
    systemProperty("viptv.testGuardrailReports", "build/reports/test-guardrails")
    systemProperty("java.util.prefs.userRoot", "build/tmp/desktopTest/preferences")
    systemProperty("viptv.precompressWebScript", rootProject.file("tools/precompress-web.mjs").absolutePath)
    jvmArgs("-XX:+EnableDynamicAgentLoading", "-Djdk.attach.allowAttachSelf=true")
    doFirst { guardrailReports.get().asFile.deleteRecursively() }
    doLast {
        val leaks = guardrailReports.get().dir("leaks").asFile.listFiles().orEmpty().map { it.nameWithoutExtension }.sorted()
        if (leaks.isNotEmpty()) throw GradleException("Tests left ApplicationController coroutines running (reports in ${guardrailReports.get().asFile}/leaks):\n" + leaks.joinToString("\n"))
        val crashes = guardrailReports.get().dir("crashes").asFile.listFiles().orEmpty().map { it.nameWithoutExtension }.sorted()
        if (crashes.isNotEmpty()) throw GradleException("Tests threw uncaught exceptions (reports in ${guardrailReports.get().asFile}/crashes):\n" + crashes.joinToString("\n"))
    }
}

// The desktop updater, tools/publish_desktop_update.py, the web page and tools/build_ios_app.sh read the version from these values.
fun desktopGitOutput(vararg args: String): String? = try {
    providers.exec { commandLine("git", *args); workingDir = rootDir; isIgnoreExitValue = true }
        .standardOutput.asText.get().trim().takeIf { it.isNotEmpty() }
} catch (_: Exception) { null }
val desktopCommitCount = desktopGitOutput("rev-list", "--count", "HEAD")?.toIntOrNull()
val desktopCommitSha = desktopGitOutput("rev-parse", "--short=7", "HEAD")
val desktopVersionCode = 1000 + (desktopCommitCount ?: 0)
val desktopVersionName = if (desktopCommitCount != null && desktopCommitSha != null) "0.1.$desktopCommitCount+$desktopCommitSha" else "0.1.0+unknown"
val buildVersionFile = layout.buildDirectory.file("version/build-version.properties")
tasks.register("writeBuildVersion") {
    val code = desktopVersionCode
    val name = desktopVersionName
    inputs.property("code", code)
    inputs.property("name", name)
    outputs.file(buildVersionFile)
    doLast {
        buildVersionFile.get().asFile.apply { parentFile.mkdirs() }.writeText("code=$code\nname=$name\n")
    }
}

tasks.matching { it.name == "wasmJsBrowserDistribution" }.configureEach {
    val nodeExecutor = rootProject.provider {
        val spec = rootProject.extensions.findByName("kotlinWasmNodeJsSpec")
            as? org.jetbrains.kotlin.gradle.targets.web.nodejs.BaseNodeJsEnvSpec
        spec?.executable?.orNull ?: "node"
    }
    val distributionDir = layout.buildDirectory.dir("dist/wasmJs/productionExecutable")
    val script = rootProject.file("tools/precompress-web.mjs")
    val version = desktopVersionName
    doLast {
        val index = distributionDir.get().asFile.resolve("index.html")
        val html = index.readText()
        val meta = "<meta name=\"viptv-version\" content=\"$version\">"
        val anchor = "<meta name=\"color-scheme\" content=\"dark\">"
        val stamped = when {
            Regex("<meta name=\"viptv-version\"[^>]*>").containsMatchIn(html) -> html.replace(Regex("<meta name=\"viptv-version\"[^>]*>"), meta)
            anchor in html -> html.replaceFirst(anchor, "$anchor\n    $meta")
            else -> throw GradleException("index.html has no color-scheme meta to place the build version after")
        }
        index.writeText(stamped)
        check(meta in index.readText()) { "index.html is missing the build version meta tag" }
        val process = ProcessBuilder(nodeExecutor.get(), script.absolutePath, distributionDir.get().asFile.absolutePath)
            .inheritIO()
            .start()
        val exit = process.waitFor()
        if (exit != 0) throw GradleException("Web precompression failed with exit code $exit")
    }
}

tasks.register("resolveDesktopTestRuntimeClasspath") {
    val runtime = files(configurations.named("desktopTestRuntimeClasspath"))
    inputs.files(runtime).withNormalizer(ClasspathNormalizer::class)
    doLast { check(!runtime.isEmpty) }
}

tasks.register("writeAndroidHostTestRuntimeClasspath") {
    val hostTest = tasks.named<Test>("testAndroidHostTest")
    doLast {
        val runtime = hostTest.get().classpath.files
        check(runtime.isNotEmpty())
        val target = layout.buildDirectory.file("robolectric-classpath.txt").get().asFile
        target.parentFile.mkdirs()
        target.writeText(runtime.joinToString("\n") { it.absolutePath })
    }
}

val hostPlatform = "${System.getProperty("os.name")}:${System.getProperty("os.arch")}"
val hostIsMacOs = hostPlatform.startsWith("Mac")

val mpvFingerprint = providers.exec {
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/build_mpv.py", "--fingerprint")
    isIgnoreExitValue = true
}.standardOutput.asText.map(String::trim)

val buildDesktopMpv by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/build_mpv.py")
    inputs.files(
        rootProject.file("tools/build_mpv.py"),
        rootProject.file("tools/build_mpv_macos.py"),
        rootProject.file("tools/build_mpv_windows.py"),
        rootProject.file("tools/macos-deployment-target.txt"),
        rootProject.file("tools/macos_signing.py"),
        rootProject.file("tools/desktop_native_cache.py"),
        rootProject.fileTree("native/mpv"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("platform", hostPlatform)
    inputs.property("runtime", providers.environmentVariable("VIPTV_MPV_RUNTIME_DIR").orElse(""))
    inputs.property("mpvFingerprint", mpvFingerprint)
    providers.environmentVariable("VIPTV_MPV_RUNTIME_DIR").orNull?.let {
        inputs.dir(it).withPathSensitivity(PathSensitivity.RELATIVE)
    }
    outputs.dir(layout.buildDirectory.dir("mpvResources"))
    val fingerprint = mpvFingerprint
    outputs.cacheIf { fingerprint.get().isNotEmpty() }
}
tasks.matching { it.name == "desktopProcessResources" }.configureEach { dependsOn(buildDesktopMpv) }

val buildDesktopEngine by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/build_engine.py", "desktop")
    inputs.files(
        rootProject.fileTree("native/core") { exclude(".git", "target/**", "**/__pycache__/**", "generated/**") },
        rootProject.file("tools/build_engine.py"),
        rootProject.file("tools/macos-deployment-target.txt"),
        rootProject.file("tools/macos_signing.py"),
        rootProject.file("tools/desktop_native_cache.py"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("platform", hostPlatform)
    inputs.property("rustupToolchain", providers.environmentVariable("RUSTUP_TOOLCHAIN").orElse(""))
    inputs.property("rustflags", providers.environmentVariable("RUSTFLAGS").orElse(""))
    inputs.property("cargoEncodedRustflags", providers.environmentVariable("CARGO_ENCODED_RUSTFLAGS").orElse(""))
    outputs.dir(layout.buildDirectory.dir("nativeResources"))
    outputs.cacheIf { true }
    val nativePrebuilt = providers.environmentVariable("VIPTV_NATIVE_PREBUILT")
    onlyIf { !nativePrebuilt.isPresent }
}
tasks.matching { it.name == "desktopProcessResources" }.configureEach { dependsOn(buildDesktopEngine) }

val buildDesktopTorrent by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/build_desktop_torrent.py")
    inputs.files(
        rootProject.file("TORRENT_RUNTIME_REF"),
        rootProject.file("tools/build_desktop_torrent.py"),
        rootProject.file("tools/macos-deployment-target.txt"),
        rootProject.file("tools/playback_gateway.py"),
        rootProject.file("tools/source_archive.py"),
        rootProject.file("tools/desktop_native_cache.py"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("platform", hostPlatform)
    val candidate = providers.environmentVariable("VIPTV_TORRENT_CANDIDATE")
    inputs.property("candidate", candidate.orElse(""))
    candidate.orNull?.let {
        inputs.files(fileTree(it) { include("**/*.go", "go.mod", "go.sum") })
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
    outputs.dir(layout.buildDirectory.dir("torrentResources"))
    outputs.cacheIf { candidate.orNull.isNullOrBlank() }
    val nativePrebuilt = providers.environmentVariable("VIPTV_NATIVE_PREBUILT")
    onlyIf { !nativePrebuilt.isPresent }
}
tasks.matching { it.name == "desktopProcessResources" }.configureEach { dependsOn(buildDesktopTorrent) }
// Same Java version can have different native dependencies across JDK vendors.
// Compose's default runtime cache metadata does not distinguish those builds.
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask>().configureEach {
    inputs.property("viptvPackagingJdkHome", javaHome)
    inputs.file(javaHome.map { file("$it/release") }).withPathSensitivity(PathSensitivity.NONE)
}

val desktopUpdateFeeds = listOf("viptv.updateFeed" to "viptv.update.feed", "viptv.updateFallback" to "viptv.update.fallback")
    .mapNotNull { (property, argument) ->
        val address = providers.gradleProperty(property).orNull.orEmpty()
        require(address.isEmpty() || Regex("(https://|http://(127\\.0\\.0\\.1|localhost)(:[0-9]+)?/)[^\"\\\\\\s]*").matches(address)) {
            "$property must be an https URL (plain http only on 127.0.0.1 or localhost)" }
        address.takeIf(String::isNotEmpty)?.let { "-D$argument=$it" }
    }

val desktopHostOs = System.getProperty("os.name").orEmpty().lowercase()
if (desktopHostOs.startsWith("linux")) {
    tasks.matching { it.name == "createDistributable" }.configureEach {
        val images = layout.buildDirectory.dir("compose/binaries/main/app")
        val legacyLauncherScript = rootProject.file("packaging/linux/legacy-launcher.sh")
        val legacyIcon = rootProject.file("composeApp/src/desktopMain/resources/viptv-app-icon-256.png")
        doLast {
            val image = images.get().asFile.resolve("VIPTV")
            val legacyLauncher = File(image, "bin/VIPTV-Experiment")
            legacyLauncherScript.copyTo(legacyLauncher, overwrite = true)
            legacyLauncher.setExecutable(true, false)
            legacyIcon.copyTo(File(image, "lib/VIPTV-Experiment.png"), overwrite = true)
            // jpackage's Linux launcher reads its launch data with one pipe read and crashes when more than 4096 bytes arrive in pieces.
            images.get().asFile.walk().filter { it.extension == "cfg" && it.parentFile.name == "app" }.forEach { config ->
                val lines = config.readLines()
                val main = lines.first { it.startsWith("app.classpath=") }
                config.writeText(lines.filter { it == main || !it.startsWith("app.classpath=") }
                    .joinToString("\n", postfix = "\n") { if (it == main) "$it\napp.classpath=\$APPDIR/*" else it })
            }
        }
    }
}
compose.resources {
    publicResClass = true; packageOfResClass = "org.viptv.app.resources"
    customDirectory("androidMain", layout.buildDirectory.dir("licences/android/resources"))
    customDirectory("desktopMain", layout.buildDirectory.dir("licences/desktop/resources"))
    customDirectory("iosMain", layout.buildDirectory.dir("licences/ios/resources"))
    customDirectory("wasmJsMain", layout.buildDirectory.dir("licences/web/resources"))
}
compose.desktop {
    application {
        mainClass = "org.viptv.app.MainKt"
        val desktopJvmArgs = mutableListOf(
            "-Dviptv.version.code=$desktopVersionCode",
            "-Dviptv.version.name=$desktopVersionName",
        )
        if (desktopHostOs.startsWith("linux")) desktopJvmArgs += "--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED"
        jvmArgs += desktopJvmArgs
        jvmArgs += desktopUpdateFeeds
        if (hostIsMacOs) jvmArgs += listOf("-Dapple.awt.application.appearance=NSAppearanceNameDarkAqua", "-Dapple.awt.application.name=VIPTV")
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "VIPTV"
            packageVersion = "0.1.${desktopCommitCount ?: 0}"
            macOS {
                packageName = "VIPTV"
                packageVersion = "1.0.${desktopCommitCount ?: 0}"
                bundleID = "org.viptv.app"
                appCategory = "public.app-category.entertainment"
                dockName = "VIPTV"
                minimumSystemVersion = rootProject.file("tools/macos-deployment-target.txt").readText().trim()
                iconFile.set(project.file("src/desktopMain/resources/viptv-app-icon.icns"))
                infoPlist {
                    extraKeysRawXml = """
                        <key>CFBundleDisplayName</key>
                        <string>VIPTV</string>
                        <key>NSLocalNetworkUsageDescription</key>
                        <string>VIPTV searches your local network only to find your TV.</string>
                        <key>NSRequiresAquaSystemAppearance</key>
                        <false/>
                    """.trimIndent()
                }
            }
            windows {
                iconFile.set(project.file("src/desktopMain/resources/viptv-app-icon.ico"))
                menu = false
                shortcut = false
                perUserInstall = true
                upgradeUuid = "a5a940a6-54e6-45e7-b1b0-ee0842d07620"
            }
            linux {
                packageName = "viptv-experiment"
                iconFile.set(project.file("src/desktopMain/resources/viptv-app-icon-256.png"))
                appCategory = "video"
                menuGroup = "AudioVideo;Video;Player"
                shortcut = true
            }
        }
    }
}
tasks.matching { it.name == "packageDeb" || it.name == "packageMsi" }.configureEach {
    val target = if (name == "packageDeb") "linux" else "windows"
    val outputName = if (name == "packageDeb") "deb" else "msi"
    val appImage = layout.buildDirectory.dir("compose/binaries/main/app/VIPTV")
    val outputDir = layout.buildDirectory.dir("compose/binaries/main/$outputName")
    val packagingJdk = System.getProperty("java.home")
    val installerScript = rootProject.file("tools/package_desktop_installer.py")
    val portableScript = rootProject.file("tools/make_deb_portable.py")
    if (target == "linux") inputs.file(portableScript)
    doLast {
        val process = ProcessBuilder(
            "python3",
            installerScript.absolutePath,
            "--os", target,
            "--app-image", appImage.get().asFile.absolutePath,
            "--output-dir", outputDir.get().asFile.absolutePath,
            "--java-home", packagingJdk,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exit = process.waitFor()
        if (exit != 0) throw GradleException("Desktop installer packaging failed with exit code $exit\n$output")
        if (target == "linux") {
            val portable = ProcessBuilder("python3", portableScript.path, outputDir.get().asFile.path).inheritIO().start()
            check(portable.waitFor() == 0) { "Making the .deb portable failed" }
        }
    }
}

tasks.register<Sync>("prepareDesktopNativeImage") {
    group = "distribution"
    description = "Stages the full desktop app and GraalVM reachability metadata for Native Image."
    into(layout.buildDirectory.dir("native-image-input"))
    from(tasks.matching { it.name == "packageUberJarForCurrentOS" }) { rename { "viptv.jar" } }
    from(tasks.named("writeBuildVersion"))
    from("graalvm") { into("META-INF/native-image/org.viptv") }
}

val iosSimulatorXcframework by tasks.registering(Exec::class) {
    dependsOn("linkDebugFrameworkIosSimulatorArm64", "assembleIosSimulatorArm64MainResources")
    workingDir(rootProject.projectDir)
    val framework = layout.buildDirectory.dir("bin/iosSimulatorArm64/debugFramework/VIPTVShared.framework")
    val output = rootProject.file("iosApp/Frameworks/VIPTVShared.xcframework")
    inputs.dir(framework)
    outputs.dir(output)
    doFirst { output.deleteRecursively() }
    commandLine(
        "xcodebuild", "-create-xcframework",
        "-framework", framework.get().asFile.absolutePath,
        "-output", output.absolutePath,
    )
}


val licenceGeneratorScript = rootProject.file("tools/generate_licences.py")
val licencePython = providers.environmentVariable("PYTHON").orElse(
    providers.gradleProperty("viptv.python")
).orElse(if (System.getProperty("os.name").orEmpty().startsWith("Windows")) "python" else "python3")
val licenceExtraStore = rootProject.file("licenses/extra")
val licenceCargoInputs = files(
    rootProject.file("native/core/Cargo.lock"),
    rootProject.file("native/core/Cargo.toml"),
    rootProject.fileTree("native/core") { include("crates/*/Cargo.toml") },
    rootProject.file("tools/build_engine.py"),
    rootProject.file("tools/android-toolchains.json"),
)
val licenceGoInputs = files(
    rootProject.file("TORRENT_RUNTIME_REF"),
    rootProject.file("tools/playback_gateway.py"),
    rootProject.file("tools/go_module_licences.py"),
)

fun licenceMavenArtifacts(configuration: String) =
    configurations.named(configuration).map { it.incoming.artifactView { lenient(true) }.files }

val generateAndroidLicences = tasks.register<GenerateLicencesTask>("generateAndroidLicences") {
    platform.set("android")
    pythonExecutable.set(licencePython)
    script.set(licenceGeneratorScript)
    mavenArtifacts.from(licenceMavenArtifacts("androidRuntimeClasspath"))
    extraInputs.from(licenceCargoInputs, licenceGoInputs, licenceExtraStore)
    outputDir.set(layout.buildDirectory.dir("licences/android"))
}

val licenceHostPrefix = when {
    System.getProperty("os.name").orEmpty().startsWith("Windows") -> "win32"
    System.getProperty("os.name").orEmpty().startsWith("Mac") -> "darwin"
    else -> "linux"
}
val licenceHostArch = System.getProperty("os.arch").orEmpty().lowercase().let { if (it == "aarch64" || it == "arm64") "aarch64" else "x86-64" }
fun licenseRuntimeFiles(directory: File) = fileTree(directory) {
    include("*LICENSE*", "*LICENCE*", "*COPYING*", "*COPYRIGHT*", "*NOTICE*", "*.txt", "*.TXT", "*.md", "*.MD", "manifest.json")
}

val licenceRuntimeDir = layout.buildDirectory.dir("mpvResources/mpv-runtime/$licenceHostPrefix-$licenceHostArch").get().asFile

val licenceConfiguredRuntime = providers.environmentVariable("VIPTV_MPV_RUNTIME_DIR").orNull
val licencePrebuilt = providers.environmentVariable("VIPTV_NATIVE_PREBUILT").isPresent
val licenceRestoredManifest = layout.buildDirectory.file(
    "processedResources/desktop/main/mpv-runtime/$licenceHostPrefix-$licenceHostArch/manifest.json").get().asFile.isFile
val licenceUsesPackagedRuntime = licenceConfiguredRuntime != null || (licencePrebuilt && licenceRestoredManifest)
val generateDesktopLicences = tasks.register<GenerateLicencesTask>("generateDesktopLicences") {
    platform.set("desktop")
    pythonExecutable.set(licencePython)
    script.set(licenceGeneratorScript)
    mavenArtifacts.from(licenceMavenArtifacts("desktopRuntimeClasspath"))
    extraInputs.from(licenceCargoInputs, licenceGoInputs, licenceExtraStore)
    if (licenceConfiguredRuntime != null) {
        extraInputs.from(licenseRuntimeFiles(file(licenceConfiguredRuntime)))
    } else if (!licenceUsesPackagedRuntime) {
        dependsOn(buildDesktopMpv)
        extraInputs.from(licenseRuntimeFiles(licenceRuntimeDir))
    }
    outputDir.set(layout.buildDirectory.dir("licences/desktop"))
}

val generateIosLicences = tasks.register<GenerateLicencesTask>("generateIosLicences") {
    platform.set("ios")
    pythonExecutable.set(licencePython)
    script.set(licenceGeneratorScript)
    mavenArtifacts.from(licenceMavenArtifacts("iosSimulatorArm64CompileKlibraries"))
    extraInputs.from(licenceExtraStore)
    outputDir.set(layout.buildDirectory.dir("licences/ios"))
}

val generateWebLicences = tasks.register<GenerateLicencesTask>("generateWebLicences") {
    platform.set("web")
    pythonExecutable.set(licencePython)
    script.set(licenceGeneratorScript)
    dependsOn(":kotlinWasmStoreYarnLock")
    mavenArtifacts.from(licenceMavenArtifacts("wasmJsRuntimeClasspath"))
    extraInputs.from(
        licenceExtraStore,
        rootProject.file("kotlin-js-store/wasm/yarn.lock"),
        rootProject.fileTree("composeApp/src/wasmJsMain/kotlin"),
        rootProject.fileTree(rootProject.layout.buildDirectory.dir("wasm/node_modules")) {
            include("**/package.json", "**/LICENSE*", "**/LICENCE*", "**/COPYING*", "**/NOTICE*")
        },
    )
    outputDir.set(layout.buildDirectory.dir("licences/web"))
}

val checkLicences = tasks.register<CheckLicencesTask>("checkLicences") {
    pythonExecutable.set(licencePython)
    script.set(licenceGeneratorScript)
    reportsDir.set(layout.buildDirectory.dir("licences"))
    marker.set(layout.buildDirectory.file("generated/licence-check.txt"))
    dependsOn(generateAndroidLicences, generateDesktopLicences, generateIosLicences, generateWebLicences)
}

kotlin.sourceSets.named("androidMain").configure { kotlin.srcDir(layout.buildDirectory.dir("licences/android/kotlin")) }
kotlin.sourceSets.named("desktopMain").configure { kotlin.srcDir(layout.buildDirectory.dir("licences/desktop/kotlin")) }
kotlin.sourceSets.named("iosMain").configure { kotlin.srcDir(layout.buildDirectory.dir("licences/ios/kotlin")) }
kotlin.sourceSets.named("wasmJsMain").configure { kotlin.srcDir(layout.buildDirectory.dir("licences/web/kotlin")) }

tasks.configureEach {
    val lower = name.lowercase()
    when {
        name != "generateAndroidLicences" && lower.contains("android") -> dependsOn(generateAndroidLicences)
        name != "generateDesktopLicences" && lower.contains("desktop") && !name.startsWith("buildDesktop") -> dependsOn(generateDesktopLicences)
        name != "generateIosLicences" && (lower.contains("ios") || lower.contains("uikit")) -> dependsOn(generateIosLicences)
        name != "generateWebLicences" && lower.contains("wasm") && !lower.contains("packagejson") -> dependsOn(generateWebLicences)
    }
}
