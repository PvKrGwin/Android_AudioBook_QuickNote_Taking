import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

abstract class FetchKeywordArchive : DefaultTask() {
    @get:Input
    abstract val downloadUrl: Property<String>

    @get:Input
    abstract val sha256: Property<String>

    @get:OutputFile
    abstract val archive: RegularFileProperty

    @TaskAction
    fun fetch() {
        val target = archive.get().asFile.toPath()
        val expected = sha256.get()
        fun matchesChecksum(path: java.nio.file.Path): Boolean {
            if (!Files.isRegularFile(path)) return false
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return HexFormat.of().formatHex(digest.digest()) == expected
        }

        if (matchesChecksum(target)) return
        Files.createDirectories(target.parent)
        val temporary = Files.createTempFile(target.parent, "voice-keyword-", ".partial")
        try {
            val connection = URI.create(downloadUrl.get()).toURL().openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 120_000
            }
            connection.getInputStream().use { input ->
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING)
            }
            check(matchesChecksum(temporary)) { "SHA-256 mismatch for ${target.fileName}" }
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}

abstract class ExtractKeywordAssets : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val archive: RegularFileProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @get:Inject
    abstract val archiveOperations: ArchiveOperations

    @get:Inject
    abstract val fileSystemOperations: FileSystemOperations

    @TaskAction
    fun extract() {
        val upstreamFolder = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
        val files = listOf(
            "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
            "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
            "tokens.txt",
            "README.md",
        )
        val destination = assets.get().asFile
        fileSystemOperations.sync {
            into(destination)
            from(archiveOperations.tarTree(archive)) {
                include(files.map { "$upstreamFolder/$it" })
                eachFile { path = "voice-keyword/$name" }
                includeEmptyDirs = false
            }
        }
        for (file in files) {
            check(destination.resolve("voice-keyword/$file").isFile) { "Voice keyword archive is missing $file" }
        }
    }
}

// Use Sherpa's official static-ORT AAR: the existing keyword/stop engine keeps its
// own ONNX Runtime, while openWakeWord keeps the matching Java/JNI/shared ORT pair.
val fetchKeywordLibrary = tasks.register<FetchKeywordArchive>("fetchKeywordLibrary") {
    downloadUrl.set("https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar")
    sha256.set("0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087")
    archive.set(layout.buildDirectory.file("voice-keyword/sherpa-onnx-static-link-onnxruntime-2.0.4.aar"))
}

val fetchKeywordModel = tasks.register<FetchKeywordArchive>("fetchKeywordModel") {
    val model = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2"
    downloadUrl.set("https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/$model")
    sha256.set("f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a")
    archive.set(layout.buildDirectory.file("voice-keyword/$model"))
}

val extractKeywordAssets = tasks.register<ExtractKeywordAssets>("extractKeywordAssets") {
    archive.set(fetchKeywordModel.flatMap { it.archive })
    assets.set(layout.buildDirectory.dir("generated/voice-keyword-assets"))
}

android {
    namespace = "com.praveen.ridernotes"
    compileSdk = 37

    sourceSets.named("main") {
        kotlin.directories += rootProject.file("shared/src/main/kotlin").absolutePath
    }

    defaultConfig {
        applicationId = "com.praveen.ridernotes"
        minSdk = 28
        targetSdk = 37
        versionCode = 5
        versionName = "0.2.1-milestone17.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The Kotlin wrapper loads the JNI library. It does not use either C API library.
    packaging.jniLibs.excludes += setOf(
        "**/libsherpa-onnx-c-api.so",
        "**/libsherpa-onnx-cxx-api.so",
    )

    // Do not pickFirst libonnxruntime.so: mismatched JNI and native symbol versions
    // can build successfully but fail on-device with OrtGetApiBase. Fail on duplicates.
    packaging.jniLibs.pickFirsts += "**/libc++_shared.so"

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(extractKeywordAssets, ExtractKeywordAssets::assets)
}

dependencies {
    implementation("com.github.msnilsen:openwakeword-android:0.1.0")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.documentfile)
    implementation(files(fetchKeywordLibrary.flatMap { it.archive }).builtBy(fetchKeywordLibrary))

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.json)
}
