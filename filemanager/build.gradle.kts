plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// ---------------------------------------------------------------------------------------------
// Rust core: rust-core/ is compiled to libfm_core.so for every ABI with cargo-ndk and dropped
// into src/main/jniLibs, right before Android resources / dex / packaging run.
//
//   ./gradlew :filemanager:assembleDebug                  -> builds Rust too
//   ./gradlew :filemanager:assembleDebug -PskipRust       -> reuse the .so files already in jniLibs
//
// Needs: rustup targets (aarch64-linux-android, armv7-linux-androideabi, x86_64-linux-android),
// `cargo install cargo-ndk`, and an Android NDK (ANDROID_NDK_HOME or <sdk>/ndk/<version>).
// ---------------------------------------------------------------------------------------------
val rustDir = rootProject.layout.projectDirectory.dir("rust-core")
val jniLibsDir = layout.projectDirectory.dir("src/main/jniLibs")
val skipRust = providers.gradleProperty("skipRust").isPresent

val cargoNdkBuild = tasks.register<Exec>("cargoNdkBuild") {
    group = "rust"
    description = "Builds rust-core (libfm_core.so) for arm64-v8a, armeabi-v7a and x86_64 with cargo-ndk"
    workingDir = rustDir.asFile
    environment("CARGO_NDK_PLATFORM", "23") // = minSdk
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "-t", "armeabi-v7a",
        "-t", "x86_64",
        "-o", jniLibsDir.asFile.absolutePath,
        "build", "--release"
    )
    inputs.dir(rustDir.dir("src"))
    inputs.file(rustDir.file("Cargo.toml"))
    outputs.dir(jniLibsDir)
    // A plain boolean (no lambda): lambdas in the build script capture the script object, which the
    // configuration cache cannot serialize.
    enabled = !skipRust
}

// Run before anything reads src/main/jniLibs (explicit link: Gradle validates task inputs/outputs).
tasks.named("preBuild") {
    dependsOn(cargoNdkBuild)
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(cargoNdkBuild)
}

android {
    namespace = "com.glassfm.files"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.glassfm.files"
        minSdk = 23
        targetSdk = 37
        versionCode = 2
        versionName = "0.2.0-phase2"
        androidResources.localeFilters += arrayOf("en")

        ndk {
            // Only the ABIs rust-core is built for (keeps androidx native libs consistent).
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    buildTypes {
        release {
            // Phase 1 ships debug APKs only. R8 keep rules for the JNI classes are in proguard-rules.pro
            // and get switched on together with release signing in a later phase.
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += arrayOf(
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "kotlin/**",
                "META-INF/*.version",
                "META-INF/**/LICENSE.txt"
            )
        }
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.kotlinx.coroutines.android)

    // Phase 2: Liquid Glass (vendored Kyant backdrop library, Android-only) + its shape primitives.
    implementation(project(":backdrop-android"))
    implementation(libs.kyant.shapes)
}
