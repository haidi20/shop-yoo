plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// Optional release keystore, read from keystore.properties at the android/
// root (git-ignored). Without it the release build is signed with the debug key.
val releaseKeystore: Map<String, String>? = rootProject.file("keystore.properties")
    .takeIf { it.exists() }
    ?.readLines()
    ?.mapNotNull { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) {
            null
        } else {
            val (key, value) = trimmed.split("=", limit = 2)
            key.trim() to value.trim()
        }
    }
    ?.toMap()

// Google OAuth client id for Drive sync. The value is not a secret, but the
// local file is git-ignored so each developer/CI can point at their own
// Cloud project. `-PgoogleOAuthClientId=...` and the environment variable win
// over `android/google-oauth.properties`.
val googleOAuthProperties: Map<String, String>? = rootProject.file("google-oauth.properties")
    .takeIf { it.exists() }
    ?.readLines()
    ?.mapNotNull { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) {
            null
        } else {
            val (key, value) = trimmed.split("=", limit = 2)
            key.trim() to value.trim()
        }
    }
    ?.toMap()
val googleOAuthClientId: String = (project.findProperty("googleOAuthClientId") as String?)
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: System.getenv("GOOGLE_OAUTH_CLIENT_ID")?.trim()?.takeIf { it.isNotEmpty() }
    ?: googleOAuthProperties?.get("GOOGLE_OAUTH_CLIENT_ID")?.trim()
    ?: ""
val googleOAuthRedirectScheme: String = (project.findProperty("googleOAuthRedirectScheme") as String?)
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: System.getenv("GOOGLE_OAUTH_REDIRECT_SCHEME")?.trim()?.takeIf { it.isNotEmpty() }
    ?: googleOAuthProperties?.get("GOOGLE_OAUTH_REDIRECT_SCHEME")?.trim()
    ?: "id.warung.monitor"

fun buildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// Every packaging build (assemble/bundle/install/package/connected/build)
// bumps `versionCode` by one and the patch of `versionName` by one, so a newly
// built APK can always replace the one already installed on a shop phone.
// `android/version.properties` keeps the last value between runs and CI
// checkouts; `-PversionCode` and `-PversionName` still override a build, and
// the override is written back so the next automatic bump continues above it.
val versionFile = rootProject.file("version.properties")
val storedVersion: Map<String, String> = versionFile
    .takeIf { it.isFile }
    ?.readLines()
    ?.mapNotNull { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) {
            null
        } else {
            val (key, value) = trimmed.split("=", limit = 2)
            key.trim() to value.trim()
        }
    }
    ?.toMap()
    ?: emptyMap()
val storedVersionCode = storedVersion["versionCode"]?.trim()?.toIntOrNull() ?: 16
val storedVersionName = storedVersion["versionName"]?.trim()?.takeIf { it.isNotEmpty() } ?: "0.2.10"

fun isAppPackagingTask(taskName: String): Boolean {
    val module = taskName.substringBeforeLast(':', "")
    if (module.isNotEmpty() && module != ":app") return false
    val leaf = taskName.substringAfterLast(':')
    return leaf == "build" ||
        leaf.startsWith("assemble") ||
        leaf.startsWith("bundle") ||
        leaf.startsWith("install") ||
        leaf.startsWith("package") ||
        leaf.startsWith("connected")
}

fun bumpPatch(versionName: String): String {
    val parts = versionName.split('.')
    val patch = parts.lastOrNull()?.toIntOrNull()
    return if (parts.size >= 3 && patch != null) {
        (parts.dropLast(1) + (patch + 1).toString()).joinToString(".")
    } else {
        "$versionName.1"
    }
}

val bumpsVersion = gradle.startParameter.taskNames.any(::isAppPackagingTask)
val overrideVersionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull()
val overrideVersionName = (project.findProperty("versionName") as String?)?.trim()?.takeIf { it.isNotEmpty() }
val buildVersionCode = overrideVersionCode ?: if (bumpsVersion) storedVersionCode + 1 else storedVersionCode
val buildVersionName = overrideVersionName ?: if (bumpsVersion) bumpPatch(storedVersionName) else storedVersionName

android {
    namespace = "id.warung.monitor"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.warung.monitor"
        minSdk = 29
        targetSdk = 36
        versionCode = buildVersionCode
        // Seri 0.x selama pilot: patch untuk perbaikan, minor untuk fitur
        // baru, dan 1.0.0 setelah alur order/struk stabil di warung nyata.
        // The `-dev` suffix is added only by the debug build below.
        versionName = buildVersionName
        manifestPlaceholders["appAuthRedirectScheme"] = googleOAuthRedirectScheme
        buildConfigField("String", "GOOGLE_OAUTH_CLIENT_ID", buildConfigString(googleOAuthClientId))
        buildConfigField(
            "String",
            "GOOGLE_OAUTH_REDIRECT_SCHEME",
            buildConfigString(googleOAuthRedirectScheme),
        )
        // The on-device benchmark is an instrumented test, so it needs a runner.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Only the ABIs in docs/release.md section 4. JNA and onnxruntime ship
        // extra prebuilt ABIs (x86, mips) this project never targets; keeping
        // them would inflate the APK without a supported device.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    // The prod build ships one APK per ABI so a shop device installs only its
    // own native libraries. The per-variant wiring below keeps the debug build
    // as a single universal APK, so existing install scripts keep working.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // R-P1-2: Build the JNI wrapper (decoder_jni.cpp) that calls into Rust core_ffi (libcore_ffi.so).
    // Expected workflow (see also app/src/main/cpp/CMakeLists.txt):
    //   1) Build Rust Android cdylibs from rust-core/:
    //        cargo ndk --target aarch64-linux-android build --release
    //        cargo ndk --target armeabi-v7a-linux-androideabi build --release
    //        cargo ndk --target x86_64-linux-android build --release
    //   2) Copy outputs to jniLibs:
    //        target/<triple>/release/libcore_ffi.so -> app/src/main/jniLibs/<abi>/libcore_ffi.so
    //      where <abi> is arm64-v8a / armeabi-v7a / x86_64 respectively.
    //   3) Then build this Android app (Gradle will invoke CMake for decoder_jni).
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].kotlin.srcDir("src/main/kotlin")
    sourceSets["main"].kotlin.srcDir("build/generated/uniffi/kotlin")
    sourceSets["test"].kotlin.srcDir("src/test/kotlin")
    sourceSets["androidTest"].kotlin.srcDir("src/androidTest/kotlin")
    sourceSets["androidTest"].assets.srcDir(rootProject.file("../contracts/fixtures/media"))

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    // Release signing: the real key lives in CI (docs/release.md). Locally the
    // release variant falls back to the debug key so a split APK can be
    // sideloaded for testing; never distribute a debug-signed release APK.
    signingConfigs {
        if (releaseKeystore != null) {
            val configuredStoreFile = releaseKeystore["storeFile"]?.trim().orEmpty()
            if (configuredStoreFile.isEmpty()) {
                throw org.gradle.api.GradleException(
                    "android/keystore.properties is missing 'storeFile'.",
                )
            }
            val resolvedStoreFile = rootProject.file(configuredStoreFile)
            if (!resolvedStoreFile.isFile) {
                throw org.gradle.api.GradleException(
                    "Keystore file not found for signing config 'release': ${resolvedStoreFile.path}. " +
                        "'storeFile' in android/keystore.properties is relative to the android/ directory.",
                )
            }
            create("release") {
                // `storeFile` in android/keystore.properties is relative to the
                // android/ root, matching the release workflow that writes
                // android/release.jks and storeFile=release.jks.
                storeFile = resolvedStoreFile
                storePassword = releaseKeystore["storePassword"]
                keyAlias = releaseKeystore["keyAlias"]
                keyPassword = releaseKeystore["keyPassword"]
            }
        }
    }

    buildTypes {
        debug {
            // Dev mode adds a "devel" label and seeds a local video camera.
            // Release keeps it off so a shop device never shows test footage.
            buildConfigField("boolean", "DEV_MODE", "true")
            // The APK shared with a warung is a release build without this
            // suffix; debug installs stay clearly marked as dev.
            versionNameSuffix = "-dev"
        }
        release {
            isMinifyEnabled = false
            buildConfigField("boolean", "DEV_MODE", "false")
            signingConfig = if (releaseKeystore != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
}

androidComponents {
    onVariants { variant ->
        val isRelease = variant.buildType == "release"
        variant.outputs.forEach { output ->
            val isAbiSplit = output.filters.any {
                it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI
            }
            // Release: only the per-ABI APKs. Debug: only the universal APK.
            output.enabled.set(if (isRelease) isAbiSplit else !isAbiSplit)
        }
    }
}

if (bumpsVersion) {
    val recordVersionBump = tasks.register("recordVersionBump") {
        outputs.upToDateWhen { false }
        doLast {
            versionFile.writeText(
                "versionCode=$buildVersionCode\nversionName=$buildVersionName\n",
                Charsets.UTF_8,
            )
        }
    }
    tasks.matching { it.name == "preBuild" }.configureEach {
        dependsOn(recordVersionBump)
    }
}

val coreFfiAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val verifyCoreFfiStaging = tasks.register("verifyCoreFfiStaging") {
    group = "verification"
    description = "Fails when staged libcore_ffi.so files are out of sync with generated UniFFI bindings."
    doLast {
        val bindingFile = file(
            "build/generated/uniffi/kotlin/id/warung/monitor/core/core_ffi.kt",
        )
        if (!bindingFile.isFile) {
            throw org.gradle.api.GradleException(
                "Generated UniFFI binding is missing: ${bindingFile.path}. Run " +
                    "tools/android-build/build-rust.sh Release (macOS/Linux) or " +
                    "tools/android-build/build-rust.ps1 (Windows) before building Android.",
            )
        }
        val symbols = Regex("uniffi_core_ffi_[A-Za-z0-9_]+")
            .findAll(bindingFile.readText())
            .map { it.value }
            .toSet()
            .sorted()
        if (symbols.isEmpty()) {
            throw org.gradle.api.GradleException(
                "No UniFFI symbols found in ${bindingFile.path}.",
            )
        }
        val failures = buildList {
            for (abi in coreFfiAbis) {
                val library = file("src/main/jniLibs/$abi/libcore_ffi.so")
                if (!library.isFile) {
                    add("$abi: missing ${library.path}")
                    continue
                }
                val binaryText = library.readBytes().toString(Charsets.ISO_8859_1)
                val missing = symbols.filterNot { symbol ->
                    binaryText.contains("$symbol\u0000")
                }
                if (missing.isNotEmpty()) {
                    add("$abi: missing ${missing.size} (${missing.take(3).joinToString()})")
                }
            }
        }
        if (failures.isNotEmpty()) {
            throw org.gradle.api.GradleException(
                "Staged libcore_ffi.so is out of sync with ${bindingFile.name}: " +
                    failures.joinToString("; ") + ". Run tools/android-build/build-rust.sh Release " +
                    "(macOS/Linux) or tools/android-build/build-rust.ps1 (Windows) before building.",
            )
        }
    }
}

tasks.matching { it.name == "preDebugBuild" || it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyCoreFfiStaging)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:ui"))
    implementation(project(":core:database"))
    implementation(project(":core:sync"))
    implementation(project(":feature:cameras"))
    implementation(project(":feature:tables"))
    implementation(project(":feature:auth"))
    implementation(project(":feature:home"))
    implementation(project(":feature:onboarding"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:order"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    implementation(libs.androidx.work.runtime)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.appauth)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.datastore.preferences)
    // Media3 is still compiled in by the unused CCTV preview screen, so it
    // stays until that code is deleted. JNA is the runtime of the generated
    // UniFFI bindings, which still compile even though the Rust library is
    // not shipped. ONNX Runtime only serves the CCTV engine and is left out.
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.rtsp)
    implementation(libs.androidx.media3.ui)
    implementation(libs.jna) { artifact { type = "aar" } }
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.turbine)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.room.runtime)
    androidTestImplementation(libs.kotlinx.datetime)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
