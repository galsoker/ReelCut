import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// JavaCPP classifier of the machine building the desktop app (CI builds each OS on its own runner).
val javacppPlatform: String = run {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    val a = if (arch.contains("aarch64") || arch.contains("arm64")) "arm64" else "x86_64"
    when {
        os.contains("win") -> "windows-$a"
        os.contains("mac") -> "macosx-$a"
        else -> "linux-$a"
    }
}

kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        val commonMain by getting
        val androidMain by getting
        val desktopMain by getting

        // Everything shared by Android and Desktop: model, engine, renderer, whole Compose UI.
        val jvmCommonMain by creating { dependsOn(commonMain) }
        androidMain.dependsOn(jvmCommonMain)
        desktopMain.dependsOn(jvmCommonMain)
        // Same ONNX Runtime engine source for both platforms (each compiles it against its own ORT library).
        androidMain.kotlin.srcDir("src/onnxShared/kotlin")
        desktopMain.kotlin.srcDir("src/onnxShared/kotlin")

        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.materialIconsExtended)
            implementation(compose.ui)
            implementation(compose.components.resources)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
        }
        androidMain.dependencies {
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.lifecycle.service)
            implementation(libs.androidx.work)
            implementation(libs.media3.exoplayer)
            implementation(libs.media3.ui)
            implementation(libs.media3.transformer)
            implementation(libs.media3.effect)
            implementation(libs.media3.common)
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.onnxruntime.android)
        }
        desktopMain.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutines.swing)
            implementation("org.bytedeco:javacv:${libs.versions.javacv.get()}") { exclude(group = "org.bytedeco", module = "opencv") ; exclude(group = "org.bytedeco", module = "openblas"); exclude(group = "org.bytedeco", module = "flycapture"); exclude(group = "org.bytedeco", module = "libdc1394"); exclude(group = "org.bytedeco", module = "libfreenect"); exclude(group = "org.bytedeco", module = "libfreenect2"); exclude(group = "org.bytedeco", module = "librealsense"); exclude(group = "org.bytedeco", module = "librealsense2"); exclude(group = "org.bytedeco", module = "videoinput"); exclude(group = "org.bytedeco", module = "artoolkitplus"); exclude(group = "org.bytedeco", module = "flandmark"); exclude(group = "org.bytedeco", module = "leptonica"); exclude(group = "org.bytedeco", module = "tesseract") }
            // FFmpeg with libx264 (GPL build), native libraries for THIS OS only (keeps installers small).
            // Distributing the desktop app makes it GPL: publish its source.
            implementation("org.bytedeco:ffmpeg:${libs.versions.ffmpeg.get()}")
            implementation("org.bytedeco:ffmpeg:${libs.versions.ffmpeg.get()}:$javacppPlatform-gpl")
            implementation("org.bytedeco:javacpp:${libs.versions.javacv.get()}:$javacppPlatform")
            implementation(libs.onnxruntime.jvm)
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "il.reelcut.app.resources"
}

android {
    namespace = "il.reelcut.app"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    sourceSets["main"].manifest.srcFile("src/androidMain/AndroidManifest.xml")
    sourceSets["main"].res.srcDirs("src/androidMain/res")
    // The FAST Hebrew model (models/ggml-ozen-v1-q8_0.bin) is put here by CI or tools/build_fast_model.sh.
    sourceSets["main"].assets.srcDirs("src/androidMain/assets")

    defaultConfig {
        applicationId = "il.reelcut.app"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0) + 100
        versionName = "2.2." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        // Real phones: arm64. CI also builds an x86_64 copy (-Pabis=x86_64) for the emulator self-test.
        ndk { abiFilters += (project.findProperty("abis")?.toString()?.split(",") ?: listOf("arm64-v8a")) }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_shared")
                cppFlags += listOf("-std=c++17", "-O3")
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("../native/android/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    signingConfigs {
        // CI writes the release keystore to this path (from repo secrets, or a cached key as fallback).
        val ks = System.getenv("REELCUT_KEYSTORE")?.let { file(it) }
        if (ks != null && ks.exists()) create("release") {
            storeFile = ks
            storePassword = System.getenv("REELCUT_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("REELCUT_KEY_ALIAS") ?: "reelcut"
            keyPassword = System.getenv("REELCUT_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Same key on every build, so updates install over the old version and drafts survive.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    lint { disable += "UnsafeOptInUsageError" }
    androidResources { noCompress += listOf("bin", "onnx") } // model is copied out once; no point compressing it
}

// ---------------------------------------------------------------- Desktop: whisper.cpp native library
// Built with CMake on the developer's machine (Windows: Visual Studio Build Tools, macOS: Xcode CLT, Linux: gcc),
// optimized for that CPU, then shipped inside the app's resources folder.
val osFolder = System.getProperty("os.name").lowercase().let {
    when {
        it.contains("win") -> "windows"
        it.contains("mac") -> "macos"
        else -> "linux"
    }
}
val nativeDir = rootProject.file("native/desktop")
val whisperConfigure by tasks.registering(Exec::class) {
    workingDir = nativeDir
    commandLine("cmake", "-S", ".", "-B", "build", "-DCMAKE_BUILD_TYPE=Release")
}
val whisperBuild by tasks.registering(Exec::class) {
    dependsOn(whisperConfigure)
    workingDir = nativeDir
    commandLine("cmake", "--build", "build", "--config", "Release", "--parallel")
}
val copyWhisperNative by tasks.registering(Copy::class) {
    dependsOn(whisperBuild)
    from(fileTree(nativeDir.resolve("build")) { include("**/*whisper_jni.dll", "**/libwhisper_jni.so", "**/libwhisper_jni.dylib") })
    eachFile { path = name } // flatten
    includeEmptyDirs = false
    into(layout.projectDirectory.dir("desktopResources/$osFolder"))
}
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(copyWhisperNative) }

compose.desktop {
    application {
        mainClass = "il.reelcut.app.desktop.MainKt"
        jvmArgs += listOf("-Xmx4g")
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "ReelCut"
            packageVersion = "2.2." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
            description = "Short-video editor with offline Hebrew captions"
            vendor = "ReelCut"
            appResourcesRootDir.set(layout.projectDirectory.dir("desktopResources"))
            modules("java.net.http", "java.desktop", "jdk.unsupported")
            windows { menuGroup = "ReelCut"; perUserInstall = true; dirChooser = true }
        }
    }
}

// CI check of the fast speech engine (see .github/workflows/build.yml).
tasks.register<JavaExec>("asrEval") {
    val c = kotlin.targets.getByName("desktop").compilations.getByName("main")
    dependsOn(c.compileTaskProvider, copyWhisperNative)
    classpath = files(c.output.allOutputs, c.runtimeDependencyFiles)
    mainClass.set("il.reelcut.app.desktop.AsrEvalKt")
    jvmArgs("-Xmx6g")
    args = listOf("modelDir", "manifest", "turbo", "report").map { project.findProperty(it)?.toString() ?: "" }
}

tasks.register<JavaExec>("asrSmokeTest") {
    val c = kotlin.targets.getByName("desktop").compilations.getByName("main")
    dependsOn(c.compileTaskProvider)
    classpath = files(c.output.allOutputs, c.runtimeDependencyFiles)
    mainClass.set("il.reelcut.app.desktop.AsrSmokeTestKt")
    args = listOf(project.findProperty("modelDir")?.toString() ?: "", project.findProperty("audio")?.toString() ?: "", project.findProperty("gaps")?.toString() ?: "")
}
