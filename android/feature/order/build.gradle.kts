plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.multiplatform.compose)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        val triple = when (target.name) {
            "iosArm64" -> "aarch64-apple-ios"
            "iosSimulatorArm64" -> "aarch64-apple-ios-sim"
            else -> error("target iOS tanpa padanan Rust: ${target.name}")
        }
        val rustRoot = rootProject.layout.projectDirectory.dir("../rust-core")
        val rustLib = rustRoot.dir("target/$triple/debug")
        // Kotlin/Native can call the plain C export ABI, but the static
        // library has to be built for the same architecture first. Only test
        // binaries link it: the iOS app already links `report-ffi` from Swift,
        // and two copies of the same symbols would fail the final link.
        val buildReportFfi = tasks.register<Exec>("buildReportFfi${target.name.replaceFirstChar { it.uppercase() }}") {
            val cargo = providers.environmentVariable("CARGO").orNull
                ?: "${System.getProperty("user.home")}/.cargo/bin/cargo"
            commandLine(
                cargo,
                "build",
                "--manifest-path",
                rustRoot.file("Cargo.toml").asFile.absolutePath,
                "-p",
                "report-ffi",
                "--target",
                triple,
            )
        }
        mapOf(
            "shopyooExport" to "shopyoo_export.def",
            "shopyooImport" to "shopyoo_import.def",
            "shopyooReport" to "shopyoo_report.def",
        ).forEach { (name, defName) ->
            target.compilations.getByName("main").cinterops.create(name) {
                defFile(project.file("src/nativeInterop/cinterop/$defName"))
                compilerOpts("-I${rustRoot.dir("report-ffi/include").asFile.absolutePath}")
            }
        }
        // Only `debugTest`/`releaseTest` end with `Test`; the main framework must
        // not link a second copy of the Rust symbols.
        target.binaries.all {
            if (name.endsWith("Test")) {
                linkerOpts("-L${rustLib.asFile.absolutePath}", "-lreport_ffi", "-lsqlite3")
            }
        }
        // Test schedulers run after every task they name, so the Rust archive
        // exists before the linker is invoked. Wiring it onto the link task
        // itself is not enough: Kotlin/Native runs linking from its own
        // execution graph, where a plain `dependsOn` is ignored.
        tasks.matching { it.name == "linkDebugTest${target.name.replaceFirstChar { it.uppercase() }}" }
            .configureEach { dependsOn(buildReportFfi) }
    }

    // The parity fixture is one file for both sides: Rust reads it with
    // `include_str!`, Kotlin/Native gets it as a generated constant so the
    // simulator does not depend on the checkout path at runtime.
    val parityFixture = rootProject.layout.projectDirectory.file("../testdata/parity/room19_parity.sql")
    val generateParityFixture = tasks.register("generateParityFixtureSql") {
        inputs.file(parityFixture)
        val outputDir = layout.buildDirectory.dir("generated/parity")
        outputs.dir(outputDir)
        doLast {
            val text = parityFixture.asFile.readText().trim()
            require(!text.contains("$") && !text.contains("\"\"\"")) {
                "fixture must stay free of Kotlin templates and raw-string terminators"
            }
            val file = outputDir.get().file("ParityFixtureSql.kt").asFile
            file.parentFile.mkdirs()
            file.writeText(
                buildString {
                    appendLine("package id.warung.monitor.feature.order.data")
                    appendLine()
                    appendLine("// Generated from testdata/parity/room19_parity.sql; do not edit.")
                    appendLine("internal val parityFixtureSql: String = \"\"\"")
                    appendLine(text)
                    appendLine("\"\"\"")
                },
            )
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":core:ui"))
            implementation(project(":core:database"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
            implementation(libs.kotlinx.io.core)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.server.core)
            implementation(libs.ktor.server.cio)
            implementation(libs.ktor.server.status.pages)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }

        androidMain.dependencies {
            implementation(libs.androidx.lifecycle.runtime.compose)
            implementation(libs.androidx.room.ktx)
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.exifinterface)
            implementation(libs.androidx.activity.compose)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.okhttp)
        }

        iosMain.dependencies {
            implementation(libs.ktor.client.cio)
            // The iOS import bridge receives batches as JSON; Android decodes
            // them through UniFFI records instead.
            implementation(libs.kotlinx.serialization.json)
        }

        androidUnitTest.dependencies {
            implementation(libs.junit)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.room.runtime)
            implementation(libs.androidx.compose.ui.test.junit4)
            implementation(libs.androidx.compose.ui.test.manifest)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.okhttp)
        }

        iosTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.cio)
            // Seeds the shared report parity fixture with raw SQL.
            implementation(libs.androidx.sqlite.bundled)
        }
        sourceSets.getByName("iosTest").kotlin.srcDir(generateParityFixture)
    }
}

android {
    namespace = "id.warung.monitor.feature.order"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

}

dependencies {
    debugImplementation(libs.androidx.compose.ui.tooling)
}
