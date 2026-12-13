import java.net.URI
import java.nio.file.Files
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

        // Generate the Chit-Chat Notes grammar using the vocabulary shipped with the model.
        // Never feed unknown token strings into Sherpa's native keyword parser.
        val folder = destination.resolve("voice-keyword")
        val tokens = folder.resolve("tokens.txt").readLines()
            .map { it.substringBeforeLast(' ') }.toSet()
        fun encodings(word: String, limit: Int = 3): List<String> {
            val text = "▁" + word
            val paths = Array(text.length + 1) { emptyList<List<String>>() }
            paths[0] = listOf(emptyList())
            for (end in 1..text.length) {
                val candidates = mutableListOf<List<String>>()
                for (start in 0 until end) {
                    val token = text.substring(start, end)
                    if (token in tokens) paths[start].forEach { candidates.add(it + token) }
                }
                paths[end] = candidates.distinct().sortedWith(
                    compareBy<List<String>> { it.size }.thenByDescending { it.firstOrNull()?.length ?: 0 }
                ).take(limit)
            }
            return paths.last().map { it.joinToString(" ") }
        }
        val prefixes = linkedSetOf<String>()
        val shortPrefixes = linkedSetOf<String>()
        // Encode each spoken word separately so both CHIT and CHAT keep their word boundary.
        // Also cover the joined spelling emitted by some speech recognizers.
        val nameVariants = listOf(listOf("CHIT", "CHAT"), listOf("CHITCHAT"))
        val noteVariants = listOf("NOTES", "NODES", "NOTS", "NUTS", "NOTE")
        for (nameWords in nameVariants) {
            var namePaths = listOf("")
            for (word in nameWords) {
                val alternatives = encodings(word, 2)
                namePaths = namePaths.flatMap { prefix ->
                    alternatives.map { tokenPath -> if (prefix.isEmpty()) tokenPath else "$prefix $tokenPath" }
                }
            }
            shortPrefixes.addAll(namePaths)
            for (note in noteVariants) {
                // The pinned model's SentencePiece encoding for NODES is ▁NO DE S;
                // it ranks after the equally vocabulary-valid ▁NO D ES in this search.
                val notePaths = encodings(note, if (note == "NOTES" || note == "NODES") 2 else 1)
                if (note == "NODES") check("▁NO DE S" in notePaths) {
                    "Missing the model's canonical NODES keyword path"
                }
                for (namePath in namePaths) for (notePath in notePaths) prefixes.add("$namePath $notePath")
            }
        }
        check(prefixes.isNotEmpty() && listOf("CHIT", "CHAT", "NOTES").all { encodings(it).isNotEmpty() }) {
            "The speech model cannot encode Chit-Chat Notes"
        }
        fun lines(suffix: String, label: String, addresses: Collection<String> = prefixes) = addresses.map {
            if (suffix.isBlank()) "$it @$label" else "$it $suffix @$label"
        }
        fun write(name: String, lines: List<String>) {
            for (line in lines) check(line.substringBeforeLast(" @").split(' ').all { it in tokens }) {
                "Invalid keyword token in $name: $line"
            }
            folder.resolve(name).writeText(lines.distinct().joinToString("\n", postfix = "\n"))
        }
        // Verified with the pinned model's SentencePiece BPE: BACK is the single token ▁BACK.
        val back = "▁BACK"
        check(encodings("BACK", 1).singleOrNull() == back) { "Missing the model's canonical BACK keyword path" }
        // This is a wake/intent tag only. Capture the complete utterance before deciding
        // whether Back means the default ten seconds or has a number following it.
        write("chit_chat_wake.txt", lines("", "chit_chat_wake") + lines(back, "chit_chat_back", shortPrefixes))
        // Retain the established token sequence for STOP and the other command words.
        val stop = "▁ST O P"
        val rewind = "▁RE W IN D"
        write("chit_chat_stop.txt", lines(stop, "chit_chat_notes_stop"))
        val backPrefixes = prefixes + shortPrefixes
        write("chit_chat_rewind.txt", lines(rewind, "rewind") + lines(back, "rewind", backPrefixes))
        val commandLines = mutableListOf<String>()
        for ((suffix, label) in listOf(
            "▁RE C OR D" to "record", stop to "stop", "▁PA U SE" to "pause", "▁PLAY" to "play",
            "▁RE P LA Y" to "reject"
        )) commandLines.addAll(lines(suffix, label))
        for ((duration, word) in listOf(10 to "▁T EN", 20 to "▁TWENTY", 30 to "▁TH IR TY",
            40 to "▁FOR TY", 50 to "▁FI F TY", 60 to "▁SIX TY", 15 to "▁FI F TE EN")) {
            val label = if (duration == 15) "reject" else "rewind_$duration"
            commandLines.addAll(lines("$rewind $word", label))
            commandLines.addAll(lines("$rewind $word ▁SECOND S", label))
            commandLines.addAll(lines("$back $word", label, backPrefixes))
            commandLines.addAll(lines("$back $word ▁SECOND S", label, backPrefixes))
        }
        write("chit_chat_commands.txt", commandLines)
        println("Rider Notes: generated ${prefixes.size} Chit-Chat Notes keyword paths")
        println("Rider Notes: generated ${shortPrefixes.size} short Chit-Chat Back wake paths")
    }
}

// Read DT_NEEDED from an Android ELF library (32- or 64-bit), without requiring an NDK.
fun neededNativeLibraries(bytes: ByteArray): Set<String> {
    require(bytes.size >= 64 && bytes[0] == 0x7f.toByte() &&
        bytes[1] == 'E'.code.toByte() && bytes[2] == 'L'.code.toByte() &&
        bytes[3] == 'F'.code.toByte()) { "Invalid native ELF library" }
    val is64 = bytes[4].toInt() == 2
    require(is64 || bytes[4].toInt() == 1) { "Unsupported ELF class" }
    val buf = ByteBuffer.wrap(bytes).order(
        when (bytes[5].toInt()) {
            1 -> ByteOrder.LITTLE_ENDIAN
            2 -> ByteOrder.BIG_ENDIAN
            else -> error("Unsupported ELF byte order")
        }
    )
    fun u16(at: Int) = buf.getShort(at).toInt() and 0xffff
    fun u32(at: Int) = buf.getInt(at).toLong() and 0xffffffffL
    fun word(at: Int) = if (is64) buf.getLong(at) else u32(at)
    data class Segment(val type: Int, val offset: Long, val address: Long, val size: Long)
    val phoff = word(if (is64) 32 else 28)
    val phentsize = u16(if (is64) 54 else 42)
    val phnum = u16(if (is64) 56 else 44)
    val segments = (0 until phnum).map { i ->
        val p = Math.toIntExact(phoff + i.toLong() * phentsize)
        Segment(buf.getInt(p), word(p + if (is64) 8 else 4),
            word(p + if (is64) 16 else 8), word(p + if (is64) 32 else 16))
    }
    val dynamic = segments.single { it.type == 2 } // PT_DYNAMIC
    val entrySize = if (is64) 16 else 8
    val needed = mutableListOf<Long>()
    var strtab = -1L
    var strsz = -1L
    var at = dynamic.offset
    while (at + entrySize <= dynamic.offset + dynamic.size) {
        val p = Math.toIntExact(at)
        val tag = word(p)
        val value = word(p + entrySize / 2)
        if (tag == 0L) break
        when (tag) {
            1L -> needed.add(value) // DT_NEEDED
            5L -> strtab = value    // DT_STRTAB
            10L -> strsz = value   // DT_STRSZ
        }
        at += entrySize
    }
    if (needed.isEmpty()) return emptySet()
    require(strtab >= 0 && strsz > 0) { "Missing ELF dynamic string table" }
    val load = segments.first { it.type == 1 && strtab >= it.address &&
        strtab - it.address < it.size } // PT_LOAD
    val start = load.offset + strtab - load.address
    return needed.map { offset ->
        require(offset >= 0 && offset < strsz) { "Invalid ELF string offset" }
        val from = Math.toIntExact(start + offset)
        val limit = Math.toIntExact(start + strsz)
        require(from < bytes.size && limit <= bytes.size) { "Invalid ELF string bounds" }
        var end = from
        while (end < limit && bytes[end] != 0.toByte()) end++
        require(end < limit) { "Unterminated ELF string" }
        String(bytes, from, end - from, Charsets.UTF_8)
    }.toSet()
}

fun fileSha256(file: java.io.File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return HexFormat.of().formatHex(digest.digest())
}

fun downloadVerified(url: String, expected: String, file: java.io.File, offline: Boolean) {
    if (file.isFile && fileSha256(file) == expected) return
    check(!offline) { "Voice library is not cached; disable Gradle offline mode for the first sync." }
    val temporary = Files.createTempFile(file.parentFile.toPath(), "voice-keyword-", ".partial")
    try {
        URI.create(url).toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 120_000
        }.getInputStream().use { input ->
            Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING)
        }
        check(fileSha256(temporary.toFile()) == expected) { "SHA-256 mismatch for ${file.name}" }
        Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary)
    }
}

// AGP resolves local AARs during IDE sync, before Gradle tasks execute. Prepare this
// dependency at configuration time in a persistent cache (outside app/build).
// Keep Sherpa's static JNI, but never let its AAR supply Microsoft's shared ORT.
fun prepareKeywordLibrary(cache: java.io.File, offline: Boolean): java.io.File {
    val expected = "0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"
    val sourceName = "sherpa-onnx-static-link-onnxruntime-2.0.4.aar"
    val source = cache.resolve(sourceName)
    val prepared = cache.resolve("sherpa-onnx-2.0.4-isolated-ort-v2.aar")
    val stamp = cache.resolve("${prepared.name}.sha256")
    Files.createDirectories(cache.toPath())
    FileChannel.open(cache.resolve("prepare.lock").toPath(),
        StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
        channel.lock().use {
            if (prepared.isFile && stamp.isFile && stamp.readText().trim() == fileSha256(prepared)) {
                return prepared
            }
            downloadVerified(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/$sourceName",
                expected, source, offline
            )
            val temporary = Files.createTempFile(cache.toPath(), "sherpa-isolated-", ".aar")
            try {
                ZipFile(source).use { input ->
                    val entries = input.entries().asSequence().toList()
                    // The upstream x86 (32-bit Intel) build is still dynamically linked even
                    // in the static AAR. Keep only ABIs with independently linked Sherpa JNI.
                    // ARM64 is mandatory; ARMv7 and x86_64 remain available when verified.
                    val abis = linkedSetOf<String>()
                    for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
                        val jni = input.getEntry("jni/$abi/libsherpa-onnx-jni.so") ?: continue
                        val libraries = input.getInputStream(jni).use { neededNativeLibraries(it.readBytes()) }
                        if (libraries.any { it.startsWith("libonnxruntime.so") }) {
                            println("Rider Notes: excluding $abi; Sherpa requires shared ONNX Runtime")
                        } else {
                            abis.add(abi)
                            println("Rider Notes: verified independent Sherpa JNI for $abi")
                        }
                    }
                    check("arm64-v8a" in abis) {
                        "Sherpa ARM64 must be statically linked to coexist with openWakeWord"
                    }
                    ZipOutputStream(Files.newOutputStream(temporary).buffered()).use { output ->
                        for (entry in entries) {
                            if (entry.name.startsWith("jni/")) {
                                val abi = entry.name.split('/').getOrNull(1).orEmpty()
                                if (abi.isNotEmpty() && abi !in abis) continue
                                if (entry.name.substringAfterLast('/') in setOf("libonnxruntime.so", "libonnxruntime4j_jni.so")) continue
                            }
                            output.putNextEntry(ZipEntry(entry.name))
                            if (!entry.isDirectory) input.getInputStream(entry).use { it.copyTo(output) }
                            output.closeEntry()
                        }
                    }
                }
                Files.move(temporary, prepared.toPath(), StandardCopyOption.REPLACE_EXISTING)
                stamp.writeText(fileSha256(prepared))
            } finally {
                Files.deleteIfExists(temporary)
            }
        }
    }
    return prepared
}

val keywordLibrary = prepareKeywordLibrary(
    gradle.gradleUserHomeDir.resolve("caches/rider-notes/voice-keyword/2.0.4-0a8a733a"),
    gradle.startParameter.isOffline
)

// Match the entire APK's native architectures to the verified Sherpa AAR,
// not just the Sherpa libraries (otherwise an unsupported ABI could install).
val supportedVoiceAbis = ZipFile(keywordLibrary).use { aar ->
    aar.entries().asSequence()
        .filter { it.name.startsWith("jni/") && it.name.endsWith("/libsherpa-onnx-jni.so") }
        .map { it.name.split('/')[1] }
        .toSet()
}
check("arm64-v8a" in supportedVoiceAbis) { "Prepared Sherpa AAR missing ARM64 JNI" }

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
        ndk {
            abiFilters.addAll(supportedVoiceAbis)
        }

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
    implementation(files(keywordLibrary))

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.json)
}

