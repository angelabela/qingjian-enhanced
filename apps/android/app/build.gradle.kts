import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Gradle Test tasks own testLogging; keep this outside Android's UnitTestOptions DSL.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}

// 仓库根（ime/）：Rust workspace 与随包数据都从这里取。
val repoRoot = rootDir.resolve("../..").canonicalFile
val nativeLibs = layout.buildDirectory.dir("native/jniLibs")
val bundledAssets = layout.buildDirectory.dir("bundled/assets")

// 版本号取 core/Cargo.toml；versionCode = 主*10000 + 次*100 + 修订，-dev 与正式版同号
val appVersion = rootDir.resolve("core/Cargo.toml").readLines()
    .first { it.startsWith("version = ") }
    .substringAfter('"').substringBefore('"')
val appVersionCode = appVersion.substringBefore('-').split('.').map(String::toInt)
    .let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }

// 发版 CI 从 Secrets 注入，见 docs/notes/release.md
val releaseKeystore = System.getenv("QINGJIAN_ANDROID_KEYSTORE")?.takeIf { it.isNotEmpty() }

android {
    namespace = "app.qingjian.inputmethod"
    compileSdk = 36
    ndkVersion = "29.0.13599879"

    defaultConfig {
        applicationId = "app.qingjian.inputmethod"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    if (releaseKeystore != null) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("QINGJIAN_ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("QINGJIAN_ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("QINGJIAN_ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    buildTypes {
        debug {
            // 手机上装着发版签名的包时并排装调试版（-PsideBySide），不用卸载、不丢数据
            if (project.hasProperty("sideBySide")) applicationIdSuffix = ".dev"
        }
        release {
            isMinifyEnabled = false
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    sourceSets["main"].apply {
        jniLibs.srcDir(nativeLibs)
        assets.srcDir(bundledAssets)
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}


// FFmpeg 0.18.1 的 fontconfig 缺 libexpat.so.1，libsrt 缺 OpenSSL 3 的 libcrypto.so.3。
// CI 使用 Android NDK 构建两项 arm64 依赖并随 APK 原生库打包。
val stageExpat by tasks.registering(Exec::class) {
    group = "qingjian"
    description = "Build and package Android arm64 libexpat.so.1 required by FFmpeg fontconfig"
    val ndkDir = android.sdkDirectory.resolve("ndk/${android.ndkVersion}")
    commandLine(
        "bash", repoRoot.resolve("tools/release/build-android-expat.sh").absolutePath,
        ndkDir.absolutePath, nativeLibs.get().asFile.absolutePath,
    )
    outputs.upToDateWhen { false }
}

// youtubedl-android 的 FFmpeg libglib 需要 libandroid-support.so，但上游只把它放在 Python ZIP 内，
// Android linker 不会从 app 私有 no_backup 目录自动搜索。构建时从 AAR 内的 libpython.zip.so
// 提取到应用 jniLibs，确保它与 libffmpeg.so 一起位于 Android linker 的原生库搜索路径。
val stageAndroidSupport by tasks.registering {
    group = "qingjian"
    description = "Extract libandroid-support.so from bundled Python ZIP into app native library search path"
    val output = nativeLibs.get().asFile.resolve("arm64-v8a/libandroid-support.so")
    outputs.file(output)
    doLast {
        output.parentFile.mkdirs()
        var extracted = false
        configurations.getByName("debugRuntimeClasspath").files
            .filter { it.extension == "aar" }
            .forEach { aar ->
                if (extracted) return@forEach
                ZipFile(aar).use { archive ->
                    val pythonZipEntry = archive.getEntry("jni/arm64-v8a/libpython.zip.so") ?: return@use
                    archive.getInputStream(pythonZipEntry).use { packagedZip ->
                        ZipInputStream(packagedZip).use { pythonZip ->
                            var entry = pythonZip.nextEntry
                            while (entry != null && !extracted) {
                                if (!entry.isDirectory && entry.name.endsWith("usr/lib/libandroid-support.so")) {
                                    output.outputStream().use { sink -> pythonZip.copyTo(sink) }
                                    extracted = output.isFile && output.length() > 0L
                                }
                                pythonZip.closeEntry()
                                entry = pythonZip.nextEntry
                            }
                        }
                    }
                }
            }
        if (!extracted) throw GradleException("Could not extract usr/lib/libandroid-support.so from youtubedl-android libpython.zip.so")
        logger.lifecycle("Staged app native dependency: ${output.absolutePath} (${output.length()} bytes)")
    }
}

// youtubedl-android FFmpeg 0.18.1 的 librubberband.so 依赖 libc++_shared.so，
// 但上游 ffmpeg AAR / 私有运行时 ZIP 漏打包该库。用同一 Android NDK 的 arm64 libc++
// 放入 APK 的 native library 搜索路径，供 FFmpeg 私有目录内的 librubberband.so 动态链接。
val stageLibcxxShared by tasks.registering {
    group = "qingjian"
    description = "Package NDK libc++_shared.so required by bundled FFmpeg librubberband"
    val ndkDir = android.sdkDirectory.resolve("ndk/${android.ndkVersion}")
    val output = nativeLibs.get().asFile.resolve("arm64-v8a/libc++_shared.so")
    outputs.file(output)
    doLast {
        // NDK r23+ relocated libc++ into the LLVM sysroot; older NDKs use sources/cxx-stl.
        // Try Linux and Darwin CI layouts so the staging task is portable.
        val candidates = listOf(
            ndkDir.resolve("sources/cxx-stl/llvm-libc++/libs/arm64-v8a/libc++_shared.so"),
            ndkDir.resolve("toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"),
            ndkDir.resolve("toolchains/llvm/prebuilt/darwin-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"),
        )
        val source = candidates.firstOrNull { it.isFile && it.length() > 0L }
            ?: throw GradleException("NDK libc++_shared.so not found under ${ndkDir}; checked: ${candidates.joinToString()}")
        output.parentFile.mkdirs()
        source.copyTo(output, overwrite = true)
        if (!output.isFile || output.length() != source.length()) {
            throw GradleException("Failed to stage libc++_shared.so to ${output.absolutePath}")
        }
        logger.lifecycle("Staged NDK libc++_shared.so: ${source.absolutePath} -> ${output.absolutePath} (${output.length()} bytes)")
    }
}

// Rust 侧：cargo ndk 编出 libqingjian_android.so，放进 jniLibs 源目录。要先 `cargo install cargo-ndk`。
val cargoNdk by tasks.registering(Exec::class) {
    group = "qingjian"
    description = "cargo ndk 编译 qingjian-android（arm64-v8a，release）"
    workingDir = repoRoot
    val ndkDir = android.sdkDirectory.resolve("ndk/${android.ndkVersion}")
    environment("ANDROID_NDK_HOME", ndkDir.absolutePath)
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "--platform", "26",
        "-o", nativeLibs.get().asFile.absolutePath,
        "build", "-p", "qingjian-android", "--release", "--locked",
    )
    // 增量交给 cargo 判断，这里每次都跑
    outputs.upToDateWhen { false }
}

// 随包数据：data/generated/ 的产品数据优先，没有就退回 assets/sample/ 样例（与 mac 的 bundle.sh 同一规矩）。
val stageData by tasks.registering(Sync::class) {
    group = "qingjian"
    description = "把随包数据放进 assets/data/"
    val generated = repoRoot.resolve("data/generated")
    val hasGenerated = generated.resolve("dict.qj").isFile
    into(bundledAssets.map { it.dir("data") })
    if (hasGenerated) {
        from(generated) {
            // 学习语言可选，几门语言的释义表都带上（共约 65 MB）
            include("dict.qj", "lm.qj", "glossary-*.qj", "english.tsv")
        }
        // 随包领域词库（与 PC 同一份），词库页里勾选
        from(generated.resolve("dicts")) { into("dicts") }
        // 本地含章·通变 P2C 模型：Android 也使用与桌面端相同的拼音到整句生成能力。
        from(repoRoot.resolve("data/models/hanzhang-tongbian")) {
            include("hanzhang-tongbian-small.qjm")
        }
    } else {
        from(repoRoot.resolve("assets/sample")) { include("dict.tsv", "glossary-en.tsv", "english.tsv") }
    }
    from(repoRoot.resolve("assets/emoji")) { include("emoji-zh.tsv", "emoji-en.tsv") }
    // 词汇等级表（英语 CEFR、日语 JLPT），生词本按级筛与统计页按级分用
    from(repoRoot.resolve("assets/levels")) { include("levels-*.tsv") }
    // 五笔码表（形码方案用，与 PC 随包的同一份），解出来仍叫 wubi86.tsv
    from(repoRoot.resolve("assets/schemes/wubi86")) {
        include("table.tsv")
        rename { "wubi86.tsv" }
    }
}

// Noto Emoji 与离线手写模型由本仓库的 android-runtime-assets-v1 Release 提供；构建不再访问上游资源仓库。
val stageNotoEmoji by tasks.registering(Sync::class) {
    group = "qingjian"
    description = "Stage repository-owned Noto Emoji Lottie animations"
    val source = repoRoot.resolve("assets/android-runtime/noto-emoji")
    val countFile = source.resolve("catalog-count.txt")
    doFirst {
        val animationCount = source.listFiles()?.count { it.isFile && it.extension == "json" } ?: 0
        if (!countFile.isFile || animationCount < 500 || !source.resolve("LICENSE.txt").isFile) {
            throw GradleException("Repository-owned Noto Emoji assets are missing or incomplete; run tools/release/android-assets-fetch.sh")
        }
    }
    from(source)
    into(bundledAssets.map { it.dir("noto-emoji") })
}

// 手写识别模型和索引也从本仓库的运行时资源包读取。
stageData.configure {
    val handwriting = repoRoot.resolve("assets/android-runtime/handwriting")
    doFirst {
        if (!handwriting.resolve("ochw_model_fp16.safetensors").isFile ||
            !handwriting.resolve("char_index.json").isFile ||
            !handwriting.resolve("LICENSE-MIT.txt").isFile) {
            throw GradleException("Repository-owned handwriting assets are missing; run tools/release/android-assets-fetch.sh")
        }
    }
    from(handwriting) { into("handwriting") }
}

tasks.named("preBuild") {
    dependsOn(cargoNdk, stageData, stageNotoEmoji, stageExpat, stageAndroidSupport, stageLibcxxShared)
}

dependencies {
    // Lightweight HTML DOM parsing and adaptive image extraction for network emoji search.
    implementation("org.jsoup:jsoup:1.18.3")
    // Download Pro: local yt-dlp runtime and FFmpeg muxing for supported public video URLs (GPL-3.0).
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
    // Format decoders for imported GIF, Animated WebP and APNG sources (Apache-2.0).
    implementation("com.github.penfeizhou.android.animation:gif:3.0.5")
    implementation("com.github.penfeizhou.android.animation:awebp:3.0.5")
    implementation("com.github.penfeizhou.android.animation:apng:3.0.5")
    testImplementation("junit:junit:4.13.2")
    // StripImage serializes geometry with org.json; use the real implementation in local JVM tests.
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    // 本地 AI：LiteRT-LM 0.19.0 支持 Qwen3-0.6B INT4 的 Android GPU/CPU 推理。
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.0")
    // 260：持续相机预览与本机条码识别（不上传扫描内容）
    implementation("androidx.activity:activity:1.10.1")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("androidx.core:core-ktx:1.15.0")
    // 剪贴板与常用语列表的惯性滑动和弹簧回弹。
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    // 实时物体数量识别：默认模型本机运行，不上传相机画面。
    implementation("com.google.mlkit:object-detection:17.0.2")
    // 拍照识图：中文与英文文字在本机识别，不上传照片。
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    // 剪贴板搜索：预生成逐字拼音首字母，支持多音字。
    implementation("com.belerweb:pinyin4j:2.5.1")
    // 剪贴板文字二维码生成（本机处理，不上传内容）。
    implementation("com.airbnb.android:lottie:6.6.7")
    // Glide GIF encoder：支持 GIF89a 透明色索引，离线导出 Lottie 动画。
    implementation("com.google.zxing:core:3.5.3")
    // Binary Eye 同源的 ZXing-C++ Android 官方绑定（Apache-2.0）。
    implementation("io.github.zxing-cpp:android:3.1.1")
}
