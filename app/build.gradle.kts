import java.security.MessageDigest

import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kover)
}

// Version: app/version.properties (written by the release workflow), or -PappVersion=1.2.3.
val appVersion: String = providers.gradleProperty("appVersion").orNull
    ?: Properties().also { p -> file("version.properties").takeIf { it.exists() }?.inputStream()?.use { p.load(it) } }
        .getProperty("version", "0.0.0")
/** 1.2.3 -> 1_002_003, so every release installs over the previous one. */
fun versionCodeOf(v: String): Int {
    val (major, minor, patch) = (v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)).take(3)
    require(minor < 1000 && patch < 1000) { "Version part too large for versionCode: $v" }
    return major * 1_000_000 + minor * 1_000 + patch
}

android {
    namespace = "app.stillwater"
    // Native part-isolation engine (app/src/main/cpp): BSRoformer.cpp + ggml, built per ABI.
    ndkVersion = "30.0.16248370"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.wavepool"
        minSdk = 26
        targetSdk = 37
        versionCode = versionCodeOf(appVersion).coerceAtLeast(1)
        versionName = appVersion

        externalNativeBuild {
            cmake {
                // The ABIs come from the APK splits below (ndk.abiFilters can't be combined with them).
                // Always optimised: a debug-built model would be far too slow to use.
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    // Release signing comes from the environment (CI secrets); without it, release APKs are
    // unsigned. Updates only install over an app signed with the same key, so keep the key safe.
    signingConfigs {
        create("release") {
            val keystore = System.getenv("WAVE_POOL_KEYSTORE_FILE")
            if (keystore != null && file(keystore).exists()) {
                storeFile = file(keystore)
                storePassword = System.getenv("WAVE_POOL_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("WAVE_POOL_KEY_ALIAS")
                keyPassword = System.getenv("WAVE_POOL_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // yt-dlp ships Python + ffmpeg as native binaries (~50 MB per ABI), so build one APK per
    // ABI instead of a ~200 MB universal APK.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    packaging {
        // youtubedl-android executes Python/ffmpeg from the extracted native library directory.
        jniLibs {
            useLegacyPackaging = true
            // These are zip archives named .so, not ELF files; with an NDK configured, stripping them only logs errors.
            keepDebugSymbols += setOf("**/libffmpeg.zip.so", "**/libpython.zip.so")
            // sherpa-onnx's C and C++ API libraries: its JNI library needs only libonnxruntime.so.
            excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/INDEX.LIST",
                "/META-INF/io.netty.versions.properties",
                "/META-INF/versions/9/previous-compilation-data.bin",
            )
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    // Robolectric unit tests read assets from the tested (debug) variant, so the exported Room
    // schemas are added there for MigrationTestHelper. Release builds don't include them.
    sourceSets {
        getByName("debug").assets.srcDir("$projectDir/schemas")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

kover {
    // The coverage agent breaks Robolectric native graphics, so render runs are uninstrumented.
    currentProject {
        instrumentation {
            disabledForAll.set(providers.gradleProperty("stillwater.render").isPresent)
        }
    }
    reports {
        filters {
            excludes {
                // Generated code: Room DAO/database implementations and Compose lambdas holders.
                classes("*_Impl", "*_Impl\$*", "*ComposableSingletons*", "*.BuildConfig")
            }
        }
    }
}

// The sherpa-onnx AAR comes from a GitHub release asset, which Gradle can't verify on its own: pin its SHA-256
// (update both when bumping sherpaOnnx in libs.versions.toml).
val sherpaOnnxSha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
val verifySherpaOnnx by tasks.registering {
    val aar = configurations.detachedConfiguration(
        dependencies.create("com.k2fsa.sherpa.onnx:sherpa-onnx:${libs.versions.sherpaOnnx.get()}@aar"),
    )
    inputs.files(aar)
    doLast {
        val bytes = aar.singleFile.readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(digest == sherpaOnnxSha256) { "sherpa-onnx AAR checksum mismatch: $digest" }
    }
}
tasks.named("preBuild") { dependsOn(verifySherpaOnnx) }

// ShellRenderTest renders screenshots for the docs. Robolectric's native graphics can't share a
// JVM with the other Robolectric tests (or a long-lived Gradle daemon), so it only runs on request:
//   ./scripts/render-screens.sh
tasks.withType<Test>().configureEach {
    // Show each failure's message and stack in the console: CI's report artifact isn't always reachable.
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        events("failed")
    }
    systemProperty("stillwater.render", providers.gradleProperty("stillwater.render").getOrElse("false"))
    // OpenCodeLiveTest drives a real `opencode serve` when given one (scripts/opencode-live-check.sh); skipped otherwise.
    listOf("wavepool.opencode.url", "wavepool.opencode.password", "wavepool.opencode.workspace").forEach { name ->
        providers.gradleProperty(name).orNull?.let { systemProperty(name, it) }
    }
    if (providers.gradleProperty("stillwater.render").isPresent) {
        // The render script selects one method per invocation. Exclude other classes before forking.
        include("**/ShellRenderTest.class")
        // Native graphics can be initialised only once per JVM: one fresh JVM per render.
        forkEvery = 1
    } else {
        filter.excludeTestsMatching("*ShellRenderTest")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.window.size)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.tink.android)
    implementation(libs.markdown.renderer)
    implementation(libs.markdown.renderer.m3)
    implementation(libs.markdown.renderer.coil3)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment) // biometric 1.1.0 pulls an older Fragment
    implementation(libs.androidx.webkit) // browser sessions: ProfileStore, MULTI_PROFILE

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)

    implementation(libs.ink.authoring)
    implementation(libs.ink.brush)
    implementation(libs.ink.geometry)
    implementation(libs.ink.rendering)
    implementation(libs.ink.strokes)
    implementation(libs.ink.storage)

    implementation(libs.youtubedl.library)
    implementation(libs.youtubedl.ffmpeg)
    // Bzip2 + tar for the sherpa-onnx model release; also replaces the old 1.12 that youtubedl-android pulls in.
    implementation(libs.commons.compress)

    // Streaming speech recognition (#72). Only its JNI library and ONNX Runtime are packaged (see packaging).
    implementation(libs.sherpa.onnx) { artifact { type = "aar" } }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.room.testing)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.androidx.work.testing)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
