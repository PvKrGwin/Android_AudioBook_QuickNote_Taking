package com.praveen.ridernotes.voice

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Embeddings are sensitive biometric templates. Keep both drafts and saved
 * profiles in encrypted, app-private no-backup storage, outside note/sync
 * directories. No enrollment PCM is written to disk.
 */
internal class VoiceSignatureStore(context: Context) {
    private val folder = File(context.applicationContext.noBackupFilesDir, "personal-voice-signature")

    fun read(route: VoiceSignatureRoute): VoiceSignatureProfile = synchronized(lock) {
        val file = file(route)
        val ciphertext = try {
            file.openRead().use {
                check(it.available() in 13..MAX_BYTES) { "Voice profile has invalid size" }
                it.readBytes()
            }
        } catch (_: java.io.FileNotFoundException) {
            return@synchronized VoiceSignatureProfile()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, ciphertext.copyOfRange(0, 12)))
        cipher.updateAAD(route.name.toByteArray(Charsets.UTF_8))
        val plain = cipher.doFinal(ciphertext, 12, ciphertext.size - 12)
        try { VoiceSignatureProfileCodec.decode(plain) } finally { plain.fill(0) }
    }

    fun write(route: VoiceSignatureRoute, profile: VoiceSignatureProfile) = synchronized(lock) {
        check(folder.isDirectory || folder.mkdirs()) { "Cannot create private voice profile directory" }
        val plain = VoiceSignatureProfileCodec.encode(profile)
        val encrypted = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
            check(cipher.iv.size == 12)
            cipher.updateAAD(route.name.toByteArray(Charsets.UTF_8))
            cipher.iv + cipher.doFinal(plain)
        } finally { plain.fill(0) }
        val file = file(route)
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        } finally { encrypted.fill(0) }
    }

    fun delete(route: VoiceSignatureRoute) = synchronized(lock) { file(route).delete() }

    private fun file(route: VoiceSignatureRoute) = AtomicFile(File(folder, "${route.name.lowercase()}.bin"))

    private fun key(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        check(create) { "Voice profile key unavailable; explicitly delete and enroll again" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    private companion object {
        val lock = Any()
        const val KEY_ALIAS = "RiderNotes.PersonalVoiceSignature.v1"
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}

/** Bounded, versioned binary schema: no raw audio or user name fields. */
internal object VoiceSignatureProfileCodec {
    fun encode(profile: VoiceSignatureProfile): ByteArray = ByteArrayOutputStream().use { buffer ->
        DataOutputStream(buffer).use { output ->
            output.writeUTF(VOICE_SIGNATURE_MODEL_ID)
            output.writeMap(profile.saved, true)
            output.writeMap(profile.draft, false)
        }
        buffer.toByteArray()
    }

    fun decode(bytes: ByteArray): VoiceSignatureProfile = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        require(input.readUTF() == VOICE_SIGNATURE_MODEL_ID) { "Different voice model; re-enrollment required" }
        val saved = input.readMap(true)
        val draft = input.readMap(false)
        require(input.read() == -1) { "Unexpected profile data" }
        VoiceSignatureProfile(saved, draft)
    }

    private fun DataOutputStream.writeMap(map: Map<String, List<FloatArray>>, complete: Boolean) {
        require(map.size <= VoiceSignatureCatalog.phrases.size)
        writeInt(map.size)
        map.forEach { (id, samples) ->
            require(VoiceSignatureCatalog.phrases.any { it.id == id })
            require(samples.size in 1..VOICE_SIGNATURE_SAMPLES)
            require(!complete || samples.size == VOICE_SIGNATURE_SAMPLES)
            writeUTF(id)
            writeInt(samples.size)
            samples.forEach { value ->
                val normalized = requireNotNull(VoiceSignatureMatch.normalized(value))
                writeInt(normalized.size)
                normalized.forEach { writeFloat(it) }
            }
        }
    }

    private fun DataInputStream.readMap(complete: Boolean): Map<String, List<FloatArray>> {
        val size = readInt()
        require(size in 0..VoiceSignatureCatalog.phrases.size)
        val map = linkedMapOf<String, List<FloatArray>>()
        repeat(size) {
            val id = readUTF()
            require(id !in map && VoiceSignatureCatalog.phrases.any { it.id == id })
            val count = readInt()
            require(count in 1..VOICE_SIGNATURE_SAMPLES && (!complete || count == VOICE_SIGNATURE_SAMPLES))
            map[id] = List(count) {
                val dim = readInt()
                require(dim in 1..1024)
                requireNotNull(VoiceSignatureMatch.normalized(FloatArray(dim) { readFloat() }))
            }.also { vectors -> require(vectors.all { it.size == vectors.first().size }) }
        }
        return map
    }
}
