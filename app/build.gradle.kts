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

abstract class PrepareRecordingVadAssets : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val model: RegularFileProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun prepare() {
        val destination = assets.get().asFile.resolve("voice-vad/silero_vad.onnx")
        destination.parentFile.mkdirs()
        model.get().asFile.copyTo(destination, overwrite = true)
    }
}

abstract class PreparePersonalVoiceAssets : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val model: RegularFileProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun prepare() {
        val destination = assets.get().asFile.resolve("voice-signature/campplus.onnx")
        destination.parentFile.mkdirs()
        model.get().asFile.copyTo(destination, overwrite = true)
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

        // Generate all spoken addresses against the vocabulary shipped with the pinned model.
        // Never feed unknown token strings into Sherpa's native keyword parser.
        val folder = destination.resolve("voice-keyword")
        val tokens = folder.resolve("tokens.txt").readLines()
            .map { it.substringBeforeLast(' ') }.toSet()
        // Canonical SentencePiece paths were verified from this archive's bpe.model:
        // SHA-256 c8a2a0129c4ab8e463164c142f82d25649661b122c8cd0b7aab5c9e80b90ad24.
        // A shortest-token search alone can omit preferred paths, notably NODES and NUTS.
        val canonical = mapOf(
            "CHIT" to "▁CHI T", "CHAT" to "▁CHA T", "CHITCHAT" to "▁CHI T CH AT",
            "TIK" to "▁T I K", "TICK" to "▁T IC K", "TIC" to "▁T IC",
            "TIKTIK" to "▁T I K TI K", "TIKTICK" to "▁T I K TIC K", "TIKTIC" to "▁T I K TIC",
            "TICKTIK" to "▁T IC K TI K", "TICKTICK" to "▁T IC K TIC K", "TICKTIC" to "▁T IC K TIC",
            "TICTIK" to "▁T IC TI K", "TICTICK" to "▁T IC TIC K", "TICTIC" to "▁T IC TIC",
            "PANDA" to "▁PA ND A", "PONDA" to "▁PO ND A", "POUND" to "▁PO UN D", "PAN" to "▁PA N",
            "HEY" to "▁HE Y",
            "RIDER" to "▁RI DER", "WRITER" to "▁W RI TER", "WRITE" to "▁W RI TE",
            "RIGHT" to "▁RIGHT", "AT" to "▁AT", "OR" to "▁OR",
            "RAIDER" to "▁RA ID ER", "RIDAR" to "▁RI D AR", "RADAR" to "▁RA D AR", "WIDER" to "▁W ID ER",
            "NOTES" to "▁NOT ES", "NODES" to "▁NO DE S", "NOTS" to "▁NOT S",
            "NUTS" to "▁ N U T S", "NOTE" to "▁NOT E", "NUDES" to "▁ N U DE S",
            "RECORD" to "▁RE C OR D", "RECORDING" to "▁RE C OR D ING",
            "STOP" to "▁ST O P", "TOP" to "▁TO P", "END" to "▁EN D", "EXIT" to "▁EX IT", "PAUSE" to "▁PA U SE",
            "BUS" to "▁BU S", "BOSE" to "▁BO SE", "BOSS" to "▁BO S S",
            "BROWSE" to "▁B ROW SE", "PUSS" to "▁P US S",
            "WAIT" to "▁WA IT", "WEIGHT" to "▁WE IGHT", "WAY" to "▁WAY",
            "EIGHT" to "▁E IGHT", "ATE" to "▁A TE",
            "PLAY" to "▁PLAY", "CLAY" to "▁C LA Y", "PRAY" to "▁P RA Y", "PREY" to "▁PRE Y",
            "REPLAY" to "▁RE P LA Y", "REWIND" to "▁RE W IN D", "BACK" to "▁BACK",
            "BAG" to "▁BA G", "PACK" to "▁PA CK",
            "TEN" to "▁T EN", "TWENTY" to "▁TWENTY", "THIRTY" to "▁TH IR TY",
            "FORTY" to "▁FOR TY", "FIFTY" to "▁FI F TY", "SIXTY" to "▁SIX TY",
            "FIFTEEN" to "▁FI F TE EN", "SECONDS" to "▁SECOND S"
        )
        for ((word, path) in canonical) check(
            path.split(' ').all { it in tokens } && path.replace(" ", "") == "▁$word"
        ) { "Invalid canonical keyword path for $word" }

        fun encodings(word: String, limit: Int = 2): List<String> {
            require(limit > 0)
            val preferred = canonical.getValue(word)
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
            return (listOf(preferred) + paths.last().map { it.joinToString(" ") }).distinct().take(limit)
        }

        data class WakeFamily(val stem: String, val nameVariants: List<List<String>>)
        val tikSyllables = listOf("TIK", "TICK", "TIC")
        val families = listOf(
            WakeFamily("chit_chat", listOf(listOf("CHIT", "CHAT"), listOf("CHITCHAT"))),
            WakeFamily("tik_tik", tikSyllables.flatMap { first ->
                tikSyllables.flatMap { second -> listOf(listOf(first, second), listOf(first + second)) }
            }),
            WakeFamily("panda", listOf(listOf("PANDA"), listOf("PONDA"), listOf("POUND"), listOf("PAN"))),
            WakeFamily("hey", listOf(listOf("HEY"))),
            WakeFamily("rider", listOf(listOf("RIDER"), listOf("WRITER"), listOf("WRITE", "AT"),
                listOf("RIGHT", "AT"), listOf("RIGHT", "OR"), listOf("WRITE", "OR"),
                listOf("RAIDER"), listOf("RIDAR"), listOf("RADAR"), listOf("WIDER")))
        )
        val noteVariants = listOf("NOTES", "NODES", "NUTS", "NOTS", "NOTE", "NUDES")
        val familyPrefixes = linkedMapOf<String, List<String>>()
        val familyShortPrefixes = linkedMapOf<String, List<String>>()
        for (family in families) {
            val canonicalNames = family.nameVariants.map { words ->
                words.joinToString(" ") { canonical.getValue(it) }
            }.toSet()
            val shortPrefixes = linkedSetOf<String>()
            for (nameWords in family.nameVariants) {
                // Natural tick/tic spellings get their canonical path only, keeping
                // the graph bounded while primary names retain pronunciation alternatives.
                // Rider spellings also use one verified path per word.
                val limit = if (family.stem == "rider" || (family.stem == "tik_tik" &&
                    nameWords != listOf("TIK", "TIK") && nameWords != listOf("TIKTIK"))) 1 else 2
                var namePaths = listOf("")
                for (word in nameWords) {
                    namePaths = namePaths.flatMap { prefix ->
                        encodings(word, limit).map { tokenPath ->
                            if (prefix.isEmpty()) tokenPath else "$prefix $tokenPath"
                        }
                    }
                }
                shortPrefixes.addAll(namePaths)
            }
            val prefixes = linkedSetOf<String>()
            for (namePath in shortPrefixes) for (note in noteVariants) {
                // Preserve every existing path. New Nudes combinations use only
                // canonical names; Rider uses canonical Notes suffixes as well.
                if (note == "NUDES" && namePath !in canonicalNames) continue
                val notePaths = encodings(note,
                    if (family.stem != "rider" && (note == "NOTES" || note == "NODES")) 2 else 1)
                prefixes.addAll(notePaths.map { "$namePath $it" })
            }
            check(prefixes.isNotEmpty()) { "The speech model cannot encode ${family.stem}" }
            familyPrefixes[family.stem] = prefixes.toList()
            familyShortPrefixes[family.stem] = shortPrefixes.toList()
        }
        val prefixes = familyPrefixes.values.flatten().distinct()
        val shortPrefixes = familyShortPrefixes.values.flatten().distinct()
        fun lines(suffix: String, label: String, addresses: Collection<String> = prefixes) = addresses.map {
            if (suffix.isBlank()) "$it @$label" else "$it $suffix @$label"
        }
        fun write(name: String, lines: List<String>) {
            for (line in lines) check(line.substringBeforeLast(" @").split(' ').all { it in tokens }) {
                "Invalid keyword token in $name: $line"
            }
            folder.resolve(name).writeText(lines.distinct().joinToString("\n", postfix = "\n"))
        }
        // All three spellings retain the same Back intent labels and use only
        // their verified canonical suffix, keeping the idle graph bounded.
        val backPaths = listOf("BACK", "BAG", "PACK").map { canonical.getValue(it) }
        val stop = canonical.getValue("STOP")
        // TOP is the requested Stop recognition tolerance. Its exact BPE path
        // was verified from the same pinned bpe.model as the other commands.
        // Keep it under the existing recording-stop labels and wake gate.
        val top = canonical.getValue("TOP")
        val end = canonical.getValue("END")
        val recordingStopPaths = listOf(stop, end, top)
        val recording = canonical.getValue("RECORDING")
        val rewind = canonical.getValue("REWIND")
        // EXIT's SentencePiece path was verified from the same pinned bpe.model.
        // As with Stop/End/Top, use one suffix path to bound recording's live grammar.
        val exitPaths = encodings("EXIT", limit = 1)
        // Back is only a wake/intent tag. Capture the complete utterance before
        // deciding whether it includes a duration or needs the number follow-up.
        val wakeLines = families.flatMap { family ->
            lines("", "${family.stem}_wake", familyPrefixes.getValue(family.stem)) +
                backPaths.flatMap { back ->
                    lines(back, "${family.stem}_back", familyShortPrefixes.getValue(family.stem))
                }
        }.distinct()
        val stopLines = families.flatMap { family ->
            recordingStopPaths.flatMap { word ->
                lines(word, "${family.stem}_notes_stop", familyPrefixes.getValue(family.stem))
            }
        }.distinct()
        val exitLines = families.flatMap { family ->
            exitPaths.flatMap { word ->
                lines(word, "${family.stem}_notes_exit", familyPrefixes.getValue(family.stem))
            }
        }.distinct()
        // Canonical Rider/Nudes variants produce 495 wake, 1053 stop and 351 exit
        // paths, retaining the existing alternatives without multiplying new ones.
        check(wakeLines.size <= 500) { "Wake grammar exceeded its bounded path budget" }
        check(stopLines.size <= 1060) { "Recording Stop/End/Top grammar exceeded its bounded path budget" }
        check(exitLines.size <= 355) { "Addressed Exit grammar exceeded its bounded path budget" }
        // Check the preferred full-phrase paths independently of the alternative
        // search. Every family/spelling must keep every Notes tolerance and addressed Stop.
        for (family in families) for (nameWords in family.nameVariants) {
            val name = nameWords.joinToString(" ") { canonical.getValue(it) }
            for (back in backPaths) check("$name $back @${family.stem}_back" in wakeLines) {
                "Missing canonical short Back/Bag/Pack path"
            }
            for (note in noteVariants) {
                val address = "$name ${canonical.getValue(note)}"
                check("$address @${family.stem}_wake" in wakeLines) { "Missing canonical wake path: $address" }
                check("$address $stop @${family.stem}_notes_stop" in stopLines) { "Missing addressed Stop: $address" }
                check("$address $end @${family.stem}_notes_stop" in stopLines) { "Missing addressed End: $address" }
                check("$address $top @${family.stem}_notes_stop" in stopLines) { "Missing addressed Top: $address" }
                for (exit in exitPaths) check("$address $exit @${family.stem}_notes_exit" in exitLines) {
                    "Missing addressed Exit: $address"
                }
            }
        }
        check(stopLines.none { it.substringBeforeLast(" @") in recordingStopPaths }) {
            "Addressed Stop/End/Top paths must retain their wake prefix"
        }
        check(exitLines.none { it.substringBeforeLast(" @") in exitPaths }) {
            "Addressed Exit paths must retain their wake prefix"
        }
        // The recording-specific gate ignores the bare-command label until a
        // full wake phrase is accepted. Keep wake, cue and Stop on the same PCM
        // stream so recording never needs a competing microphone recognizer.
        val recordingWakeLines = families.flatMap { family ->
            lines("", "${family.stem}_wake", familyPrefixes.getValue(family.stem))
        }
        val recordingCommandLines = recordingStopPaths.flatMap { listOf(it, "$it $recording") }
            .map { "$it @recording_stop_command" }
        check(recordingCommandLines.size == 6 && "$top @recording_stop_command" in recordingCommandLines &&
            "$top $recording @recording_stop_command" in recordingCommandLines) {
            "Recording Top paths must keep the existing gated Stop label"
        }
        val recordingExitLines = exitPaths.map { "$it @recording_exit_command" }
        val recordingLines = (stopLines + exitLines + recordingWakeLines + recordingCommandLines + recordingExitLines).distinct()
        check(recordingLines.size <= 1770) { "Recording wake/Stop/Top/Exit grammar exceeded its bounded path budget" }
        write("chit_chat_wake.txt", wakeLines)
        write("chit_chat_stop.txt", recordingLines)
        val backPrefixes = (prefixes + shortPrefixes).distinct()
        write("chit_chat_rewind.txt", lines(rewind, "rewind") +
            backPaths.flatMap { back -> lines(back, "rewind", backPrefixes) })
        val commandLines = mutableListOf<String>()
        for ((word, label) in listOf(
            "RECORD" to "record", "STOP" to "stop", "END" to "stop", "PAUSE" to "pause",
            "BUS" to "pause", "BOSE" to "pause", "BOSS" to "pause", "BROWSE" to "pause", "PUSS" to "pause",
            "WAIT" to "pause", "WEIGHT" to "pause", "WAY" to "pause", "EIGHT" to "pause", "ATE" to "pause",
            "PLAY" to "play", "CLAY" to "play", "PRAY" to "play", "PREY" to "play", "REPLAY" to "reject"
        )) commandLines.addAll(lines(canonical.getValue(word), label))
        for (exit in exitPaths) commandLines.addAll(lines(exit, "exit"))
        for ((duration, word) in listOf(10 to "TEN", 20 to "TWENTY", 30 to "THIRTY",
            40 to "FORTY", 50 to "FIFTY", 60 to "SIXTY", 15 to "FIFTEEN")) {
            val label = if (duration == 15) "reject" else "rewind_$duration"
            val amount = canonical.getValue(word)
            val seconds = canonical.getValue("SECONDS")
            commandLines.addAll(lines("$rewind $amount", label))
            commandLines.addAll(lines("$rewind $amount $seconds", label))
            for (back in backPaths) {
                commandLines.addAll(lines("$back $amount", label, backPrefixes))
                commandLines.addAll(lines("$back $amount $seconds", label, backPrefixes))
            }
        }
        write("chit_chat_commands.txt", commandLines)
        println("Rider Notes: generated ${prefixes.size} addressed keyword paths across ${families.size} wake families")
        println("Rider Notes: generated ${shortPrefixes.size * backPaths.size} short Back/Bag/Pack wake paths; ${wakeLines.size} wake paths total")
        println("Rider Notes: generated ${stopLines.size} addressed Stop/End/Top paths, ${exitLines.size} addressed Exit paths; ${recordingLines.size} gated recording paths total")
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

// Small, pinned speech-activity model; reuses the already isolated Sherpa JNI runtime.
val fetchRecordingVadModel = tasks.register<FetchKeywordArchive>("fetchRecordingVadModel") {
    downloadUrl.set("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx")
    sha256.set("9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6")
    archive.set(layout.buildDirectory.file("voice-vad/silero_vad.onnx"))
}

val prepareRecordingVadAssets = tasks.register<PrepareRecordingVadAssets>("prepareRecordingVadAssets") {
    model.set(fetchRecordingVadModel.flatMap { it.archive })
    assets.set(layout.buildDirectory.dir("generated/recording-vad-assets"))
}

// Pinned offline CAM++ speaker embedding model. No enrollment audio is sent to its publisher.
val fetchPersonalVoiceModel = tasks.register<FetchKeywordArchive>("fetchPersonalVoiceModel") {
    val name = "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
    downloadUrl.set("https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/$name")
    sha256.set("98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5")
    archive.set(layout.buildDirectory.file("voice-signature/$name"))
}

val preparePersonalVoiceAssets = tasks.register<PreparePersonalVoiceAssets>("preparePersonalVoiceAssets") {
    model.set(fetchPersonalVoiceModel.flatMap { it.archive })
    assets.set(layout.buildDirectory.dir("generated/personal-voice-assets"))
}

android {
    namespace = "com.praveen.ridernotes"
    compileSdk = 37

    sourceSets.named("main") {
        kotlin.directories += rootProject.file("shared/src/main/kotlin").absolutePath
    }

    defaultConfig {
        applicationId = "com.praveen.ridernotes"
        manifestPlaceholders["riderAppLabel"] = "Rider Notes"
        minSdk = 28
        targetSdk = 37
        versionCode = 9
        versionName = "0.2.1-milestone17.4-motion"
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
        debug {
            // Optional isolated install if the existing build has a different
            // debug signer. Never uninstall or migrate the user's main app.
            if (providers.gradleProperty("riderComparisonInstall").orNull == "true") {
                applicationIdSuffix = ".comparison9"
                manifestPlaceholders["riderAppLabel"] = "Rider Notes M17.4 Test"
            }
        }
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
    variant.sources.assets?.addGeneratedSourceDirectory(prepareRecordingVadAssets, PrepareRecordingVadAssets::assets)
    variant.sources.assets?.addGeneratedSourceDirectory(preparePersonalVoiceAssets, PreparePersonalVoiceAssets::assets)
}

dependencies {
    implementation("com.github.msnilsen:openwakeword-android:0.1.0")
    implementation("com.google.mlkit:genai-speech-recognition:1.0.0-beta1")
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
