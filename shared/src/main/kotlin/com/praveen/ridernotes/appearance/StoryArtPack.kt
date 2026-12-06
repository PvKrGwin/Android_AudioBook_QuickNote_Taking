package com.praveen.ridernotes.appearance

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** Local presentation-only data. Never touches note metadata, revision state or cloud folders. */
object StoryArtPack {
    val portraitIds: Set<String> get() = PortraitCatalog.sources.map { it.themeId }.toSet()
    val divineIds = setOf("krishna-reading", "saraswati-reading", "ganesha-reading",
        "vishnu-elegant", "rama-reading", "vishwaroopa-elegant")
    val allowedIds: Set<String> get() = portraitIds + divineIds
    private const val MAX_ENTRY_BYTES = 5 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 48L * 1024 * 1024
    private val packName = Regex("pack-[0-9a-f-]{36}")
    private val digestPattern = Regex("[0-9a-f]{64}")
    private val pngSignature = byteArrayOf(137.toByte(),80,78,71,13,10,26,10)

    fun bundledAsset(id: String): String? =
        id.takeIf { it in allowedIds }?.let { "theme-illustrations/$it.png" }

    private fun currentDirectory(root: File): File? {
        val name = runCatching { File(root,"active.txt").readText().trim() }.getOrNull()
            ?: return null
        if (!packName.matches(name)) return null
        return File(root,name).takeIf { it.isDirectory }
    }

    fun asset(root: File, id: String): File? =
        if (id !in allowedIds) null else currentDirectory(root)?.let { directory ->
            File(directory,"$id.png").takeIf { it.isFile && it.length() in 1L..MAX_ENTRY_BYTES.toLong() }
        }

    fun installedCount(root: File): Int = allowedIds.count { asset(root,it) != null }

    /** Validate bounded PNGs and hashes before atomically selecting a newly imported pack. */
    @Synchronized
    fun install(root: File, stream: InputStream): Int {
        require(root.mkdirs() || root.isDirectory) { "Could not create artwork storage." }
        val stage = File(root,"pack-${UUID.randomUUID()}")
        require(stage.mkdir()) { "Could not prepare artwork storage." }
        val seen = mutableSetOf<String>()
        val digests = mutableMapOf<String,String>()
        var total = 0L
        var committed = false
        var manifest: JSONObject? = null
        val previous = currentDirectory(root)
        try {
            ZipInputStream(stream).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    require(!entry.isDirectory && seen.add(name) && seen.size <= allowedIds.size + 1) {
                        "Unexpected or duplicate artwork file."
                    }
                    val id = name.removeSuffix(".png")
                    require(name == "manifest.json" || (name == "$id.png" && id in allowedIds)) {
                        "Unexpected artwork file: $name"
                    }
                    val limit = if (name == "manifest.json") 64 * 1024 else MAX_ENTRY_BYTES
                    val bytes = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(16384)
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        total += n
                        require(total <= MAX_TOTAL_BYTES && bytes.size() + n <= limit) { "Artwork pack is too large." }
                        bytes.write(buffer,0,n)
                    }
                    val data = bytes.toByteArray()
                    if (name == "manifest.json") {
                        manifest = JSONObject(data.toString(Charsets.UTF_8))
                    } else {
                        require(validPngHeader(data)) { "Invalid artwork PNG: $name" }
                        val hash = MessageDigest.getInstance("SHA-256").digest(data)
                            .joinToString("") { "%02x".format(it.toInt() and 255) }
                        digests[id] = hash
                        File(stage,name).writeBytes(data)
                    }
                    zip.closeEntry()
                }
            }
            val header = requireNotNull(manifest) { "Artwork manifest is missing." }
            require(header.optInt("schema") == 1) { "Unsupported artwork pack version." }
            val entries = header.getJSONArray("assets")
            require(entries.length() in 1..allowedIds.size) { "Empty or oversized artwork manifest." }
            val verified = mutableSetOf<String>()
            for (i in 0 until entries.length()) {
                val row = entries.getJSONObject(i)
                val id = row.getString("id")
                val hash = row.getString("sha256")
                require(id in allowedIds && verified.add(id) && digestPattern.matches(hash) &&
                    digests[id] == hash) { "Artwork integrity check failed for $id." }
            }
            require(verified == digests.keys && portraitIds.all { it in verified }) {
                "All personality illustrations are required."
            }
            File(stage,"manifest.json").writeText(header.toString(),Charsets.UTF_8)
            val pointer = File.createTempFile("active-",".tmp",root)
            try {
                pointer.writeText(stage.name)
                try {
                    Files.move(pointer.toPath(),File(root,"active.txt").toPath(),
                        StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                } catch (_:java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(pointer.toPath(),File(root,"active.txt").toPath(),StandardCopyOption.REPLACE_EXISTING)
                }
                committed = true
            } finally { pointer.delete() }
            // Retain at most the just-previous pack for readers already decoding it.
            root.listFiles()?.filter { it.isDirectory && packName.matches(it.name) &&
                it != stage && it != previous }?.forEach { runCatching { it.deleteRecursively() } }
            return verified.size
        } finally {
            if (!committed) stage.deleteRecursively()
        }
    }

    internal fun validPngHeader(data: ByteArray): Boolean {
        if (data.size < 33 || !data.copyOfRange(0,8).contentEquals(pngSignature)) return false
        if (data.copyOfRange(12,16).toString(Charsets.US_ASCII) != "IHDR") return false
        fun integer(start:Int):Long = (0..3).fold(0L) { v,i -> (v shl 8) or (data[start+i].toInt() and 255).toLong() }
        val width=integer(16)
        val height=integer(20)
        return integer(8)==13L && width in 32L..1600L && height in 32L..1600L && width*height <= 2_560_000L
    }
}
