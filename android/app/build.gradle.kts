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

android {
    namespace = "id.warung.monitor"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.warung.monitor"
        minSdk = 29
        targetSdk = 36
        // Nothing has been uploaded to Play Store yet. The test device
        // already holds versionCode 3, and Android refuses to install a lower
        // one, so every sideload or upload must keep increasing it.
        versionCode = 15
        // Seri 0.x selama pilot: patch untuk perbaikan, minor untuk fitur
        // baru, dan 1.0.0 setelah alur order/struk stabil di warung nyata.
        // The `-dev` suffix is added only by the debug build below.
        versionName = "0.2.10"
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

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // The order/receipt MVP does not use the Rust engine, so the Rust
        // cdylib staged in jniLibs is left out of the APK. The Kotlin code
        // degrades to `null` engine when the library is absent.
        jniLibs.excludes += "**/libcore_ffi.so"
    }

    // Release signing: the real key lives in CI (docs/release.md). Locally the
    // release variant falls back to the debug key so a split APK can be
    // sideloaded for testing; never distribute a debug-signed release APK.
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore["storeFile"])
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
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
