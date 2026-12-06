package com.praveen.ridernotes.appearance

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StoryArtPackTest {
    private fun png():ByteArray {
        val out=ByteArrayOutputStream()
        val data=DataOutputStream(out)
        data.write(byteArrayOf(137.toByte(),80,78,71,13,10,26,10))
        fun chunk(name:String,payload:ByteArray){
            val type=name.toByteArray(Charsets.US_ASCII)
            data.writeInt(payload.size);data.write(type);data.write(payload)
            val crc=CRC32();crc.update(type);crc.update(payload);data.writeInt(crc.value.toInt())
        }
        val ihdr=ByteArrayOutputStream()
        DataOutputStream(ihdr).use { it.writeInt(32);it.writeInt(32);it.write(byteArrayOf(8,6,0,0,0)) }
        chunk("IHDR",ihdr.toByteArray())
        val raw=ByteArrayOutputStream()
        DeflaterOutputStream(raw).use { it.write(ByteArray(32*(1+32*4))) }
        chunk("IDAT",raw.toByteArray());chunk("IEND",ByteArray(0))
        return out.toByteArray()
    }

    private fun zip(badHash:Boolean=false, unsafeName:Boolean=false):ByteArray {
        val img=png()
        val hash=MessageDigest.getInstance("SHA-256").digest(img)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val manifest=JSONObject().put("schema",1).put("assets",JSONArray().apply {
            StoryArtPack.portraitIds.sorted().forEachIndexed { index,id ->
                put(JSONObject().put("id",id).put("sha256",if(badHash && index==0)"0".repeat(64)else hash))
            }
        })
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z->
            fun add(name:String,b:ByteArray) { z.putNextEntry(ZipEntry(name));z.write(b);z.closeEntry() }
            add("manifest.json",manifest.toString().toByteArray())
            StoryArtPack.portraitIds.forEach { add("$it.png",img) }
            if(unsafeName)add("../outside.png",img)
        }
        return bytes.toByteArray()
    }

    @Test fun validatesAndActivatesCompletePackAtomically() {
        val root=Files.createTempDirectory("story-art-test").toFile()
        try {
            assertEquals(25,StoryArtPack.install(root,ByteArrayInputStream(zip())))
            val prior=requireNotNull(StoryArtPack.asset(root,"tesla"))
            assertTrue(prior.isFile)
            assertEquals(25,StoryArtPack.installedCount(root))
            assertNull(StoryArtPack.asset(root,"../tesla"))
            assertThrows(IllegalArgumentException::class.java){
                StoryArtPack.install(root,ByteArrayInputStream(zip(badHash=true)))
            }
            assertEquals(prior,StoryArtPack.asset(root,"tesla"))
            assertThrows(IllegalArgumentException::class.java){
                StoryArtPack.install(root,ByteArrayInputStream(zip(unsafeName=true)))
            }
            assertEquals(prior,StoryArtPack.asset(root,"tesla"))
        } finally {root.deleteRecursively()}
    }

    @Test fun storyCoverageAndForegroundBrightnessGuard() {
        assertEquals(StoryArtPack.portraitIds+setOf("bhaskara","madhava"),ThemeStories.chapters.keys)
        assertEquals("E = mc²",ThemeStories.chapter("einstein")?.signature)
        assertEquals("electric",ThemeStories.chapter("tesla")?.diagram)
        assertEquals(58,ThemeCatalog.themes.size)
        assertEquals(31,StoryArtPack.allowedIds.size)
        assertTrue(ThemeCatalog.scrimAlpha(.60f)<.76f)
        assertTrue((0..100).all { ThemeCatalog.scrimAlpha(it/100f)>=.639f })
        assertTrue((0..99).all { ThemeCatalog.scrimAlpha(it/100f)>=ThemeCatalog.scrimAlpha((it+1)/100f) })
        assertTrue(ThemeStories.PORTRAIT_OPACITY<.8f)
    }
}
