import com.android.build.api.artifact.SingleArtifact
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.ByteArrayOutputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

// Host-only configuration. Files here are referenced by path only: never printed, never copied into the repo.
val claHomeConfigDir = File(System.getProperty("user.home"), ".config/cla-home")

// SHA-1 of the AOSP test platform certificate the head unit trusts (docs/SPEC.md section 1).
val platformCertSha1 = "27196e386b875e76adf700e7ea84e4c6eee33dfa"

// Spotify client id, read at configuration time. It is a public PKCE client id but is still kept out of git
// and logs. Missing file means "" and Spotify sign-in reports itself as unavailable.
val spotifyClientId: String = providers
    .fileContents(objects.fileProperty().fileValue(claHomeConfigDir.resolve("spotify_client_id")))
    .asText
    .map { it.trim() }
    .getOrElse("")
    .also { id ->
        if (!id.matches(Regex("[A-Za-z0-9]*"))) {
            throw GradleException("spotify_client_id must be alphanumeric (value not shown)")
        }
    }

// The ntfy.sh topic for "Send to CLA" (docs/REQUIREMENTS.md C6) is deliberately NOT read here: it must never be in
// the APK. deploy/provision-ntfy.sh (run by deploy/install.sh) writes it into the app's device-protected storage on
// the unit, and the relay reads it at runtime (system/sendtocar/NtfyTopicStore.kt).

// Monotonic version (docs/CAR-TEST.md "Fast iteration"): versionCode = 1000 + the number of commits on HEAD.
// deploy/update.sh installs new builds as an update of the /system app (kept in /data/app). Android keeps a /data
// update over the /system copy unless the /system copy has the higher versionCode, so every later build, wherever it
// is installed, must carry a higher code than every earlier one. providers.exec is configuration-cache safe (Gradle
// re-runs the command to check a cached configuration). No git (a source tarball): versionCode 1000, with a warning;
// the build never fails over this.
val gitCommitCount: Int? = runCatching {
    providers.exec {
        commandLine("git", "rev-list", "--count", "HEAD")
        workingDir(rootDir)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().toIntOrNull()
}.getOrNull()
val gitShortSha: String? = runCatching {
    providers.exec {
        commandLine("git", "rev-parse", "--short=8", "HEAD")
        workingDir(rootDir)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().takeIf { it.matches(Regex("[0-9a-f]{4,40}")) }
}.getOrNull()
val claHomeVersionCode: Int = 1000 + (gitCommitCount ?: 0)
val claHomeVersionName: String = "0.1.${gitCommitCount ?: 0}-${gitShortSha ?: "nogit"}"
if (gitCommitCount == null) {
    logger.warn("CLA Home: git unavailable, versionCode falls back to 1000. deploy/update.sh and install.sh compare versionCodes: build from a git checkout before deploying.")
}

android {
    namespace = "app.clahome"
    compileSdk = 34
    buildToolsVersion = libs.versions.buildTools.get()

    defaultConfig {
        applicationId = "app.clahome"
        minSdk = 28
        targetSdk = 28
        versionCode = claHomeVersionCode
        versionName = claHomeVersionName
        buildConfigField("String", "SPOTIFY_CLIENT_ID", "\"$spotifyClientId\"")
        // MT6771 head unit: ARM only (the only native code is a tiny androidx.graphics helper).
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildTypes {
        debug {
            // Signed with the normal debug key.
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // No signingConfig on purpose: the unsigned APK is signed with the platform key by
            // signReleaseWithPlatformKey (below), which runs after assembleRelease.
            signingConfig = null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // Robolectric native graphics, required by Roborazzi to render real pixels.
                // Default device (1920x720 px, density 240, SDK 28) is in src/test/resources/robolectric.properties.
                test.systemProperty("robolectric.graphicsMode", "NATIVE")
                // docs/MOTION.md recordings (MotionRecordings): only with -Pmotion.record=true.
                test.systemProperty("motion.record", providers.gradleProperty("motion.record").getOrElse("false"))
                test.maxHeapSize = "2g"
                // DeployScriptsTest and ManifestPolicyTest read ../deploy: a change there must re-run the tests.
                // deploy/backups/ holds device backups from real deploys, never test input.
                test.inputs.files(rootProject.fileTree("deploy") { exclude("backups/**") })
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                    .withPropertyName("deployScripts")
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        // targetSdk 28 is fixed by the device (Android 9 head unit, never distributed through Play), and
        // dependency versions are pinned on purpose (see gradle/libs.versions.toml). The APK is ARM-only on
        // purpose (abiFilters above): it only ever runs on the MT6771 unit, never on ChromeOS.
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi", "GradleDependency", "AndroidGradlePluginVersion", "ChromeOsAbiSupport")
        abortOnError = true
        checkReleaseBuilds = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

roborazzi {
    // Golden images live next to the tests so they can be reviewed in git.
    outputDir.set(file("src/test/screenshots"))
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.zxing.core) // QR code for the Send-to-CLA setup (Settings)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    // Hosts ComponentActivity for createComposeRule() under Robolectric. Debug only.
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.ktx)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.lifecycle.service)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.palette.ktx)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}

/**
 * Signs the unsigned release APK with the AOSP test platform key and checks the result.
 * Key files are @Internal so Gradle never fingerprints or caches key material.
 */
abstract class SignWithPlatformKeyTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val unsignedApk: RegularFileProperty

    @get:Internal
    abstract val buildToolsDir: DirectoryProperty

    @get:Internal
    abstract val platformKey: RegularFileProperty

    @get:Internal
    abstract val platformCert: RegularFileProperty

    @get:Input
    abstract val expectedCertSha1: Property<String>

    /** REQUIREMENTS J4: the signed APK must stay under this many bytes (it lives in /system/priv-app). */
    @get:Input
    abstract val maxApkBytes: Property<Long>

    @get:OutputFile
    abstract val signedApk: RegularFileProperty

    @get:Inject
    abstract val execOps: ExecOperations

    init {
        group = "build"
        description = "Signs the release APK with the platform key and verifies the signer certificate."
        // Key material is not a declared input, so never trust a previous result.
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun sign() {
        val key = platformKey.get().asFile
        val cert = platformCert.get().asFile
        if (!key.isFile || !cert.isFile) {
            throw GradleException("Platform key/cert not found in ${key.parentFile}. Release builds must be platform-signed.")
        }
        val tools = buildToolsDir.get().asFile
        val zipalign = tools.resolve("zipalign")
        val apksigner = tools.resolve("apksigner")
        if (!apksigner.canExecute() || !zipalign.canExecute()) {
            throw GradleException("apksigner/zipalign not found in $tools (install build-tools ${tools.name}).")
        }

        val output = signedApk.get().asFile
        output.parentFile.mkdirs()
        output.delete()
        val aligned = File(temporaryDir, "aligned-unsigned.apk")

        execOps.exec {
            commandLine(zipalign.path, "-f", "-p", "4", unsignedApk.get().asFile.path, aligned.path)
        }
        execOps.exec {
            commandLine(
                apksigner.path, "sign",
                "--key", key.path,
                "--cert", cert.path,
                // v2 + v3 (both understood by Android 9); v1 isn't needed for minSdk 28, v4 is for incremental installs.
                "--v1-signing-enabled", "false",
                "--v2-signing-enabled", "true",
                "--v3-signing-enabled", "true",
                "--v4-signing-enabled", "false",
                "--out", output.path,
                aligned.path,
            )
        }

        val verifyOut = ByteArrayOutputStream()
        execOps.exec {
            commandLine(apksigner.path, "verify", "--print-certs", output.path)
            standardOutput = verifyOut
        }
        val report = verifyOut.toString(Charsets.UTF_8)
        val signers = Regex("""Signer #\d+ certificate SHA-1 digest: ([0-9a-fA-F]+)""")
            .findAll(report).map { it.groupValues[1].lowercase() }.toList()
        val expected = expectedCertSha1.get().lowercase()
        if (signers != listOf(expected)) {
            output.delete()
            throw GradleException("Release APK signer SHA-1 $signers does not match the platform cert $expected.")
        }
        aligned.delete()
        val size = output.length()
        val budget = maxApkBytes.get()
        if (size > budget) {
            output.delete()
            throw GradleException("Release APK is $size bytes, over the $budget byte budget (REQUIREMENTS J4).")
        }
        logger.lifecycle("Platform-signed APK: ${output.path} (signer SHA-1 $expected, $size of $budget bytes)")
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val apkDir = variant.artifacts.get(SingleArtifact.APK)
        val loader = variant.artifacts.getBuiltArtifactsLoader()
        tasks.register<SignWithPlatformKeyTask>("signReleaseWithPlatformKey") {
            unsignedApk.set(
                apkDir.map { dir ->
                    val apk = loader.load(dir)?.elements?.singleOrNull()?.outputFile
                        ?: throw GradleException("Expected exactly one release APK in ${dir.asFile}")
                    dir.file(File(apk).name)
                },
            )
            buildToolsDir.set(
                androidComponents.sdkComponents.sdkDirectory.map { it.dir("build-tools/${libs.versions.buildTools.get()}") },
            )
            platformKey.set(claHomeConfigDir.resolve("keys/platform.pk8"))
            platformCert.set(claHomeConfigDir.resolve("keys/platform.x509.pem"))
            expectedCertSha1.set(platformCertSha1)
            maxApkBytes.set(4L * 1024 * 1024)
            signedApk.set(layout.buildDirectory.file("outputs/apk/release/ClaHome-release.apk"))
        }
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    finalizedBy("signReleaseWithPlatformKey")
}
