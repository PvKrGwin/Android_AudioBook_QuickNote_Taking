package com.praveen.ridernotes.appearance

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.*
import kotlin.random.Random

/** Private, bounded local artwork; no cloud writes or image permission needed after import. */
object PersonalArtwork {
    fun file(context: Context): File = File(context.noBackupFilesDir, "rider_m17_artwork.jpg")

    fun import(context: Context, uri: Uri) {
        val target = file(context)
        target.parentFile?.mkdirs()
        val tmp = File.createTempFile("rider-art-", ".jpg", target.parentFile)
        var bitmap: Bitmap? = null
        try {
            bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                require(w > 0 && h > 0)
                val scale = min(1.0, 1800.0 / max(w, h))
                decoder.setTargetSize(max(1, (w * scale).toInt()), max(1, (h * scale).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val decoded = requireNotNull(bitmap)
            tmp.outputStream().use { require(decoded.compress(Bitmap.CompressFormat.JPEG, 91, it)) }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            bitmap?.recycle()
            tmp.delete()
        }
    }
}

@Composable
fun ThemeArtwork(theme: ArtTheme, strength: Float, modifier: Modifier = Modifier, revision: Long = 0L, preview: Boolean = false) {
    val context = LocalContext.current
    val portrait = key(theme.id) {
        produceState<Bitmap?>(null, theme.id) {
            value = PortraitCatalog.find(theme.id)?.let { source ->
                withContext(Dispatchers.IO) {
                    runCatching { context.assets.open(source.asset).use { BitmapFactory.decodeStream(it) } }.getOrNull()
                }
            }
        }.value
    }
    val custom = produceState<Bitmap?>(null, theme.id, revision) {
        value = if (theme.motif == ArtMotif.CUSTOM) withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(PersonalArtwork.file(context).absolutePath) }.getOrNull()
        } else null
    }.value
    Box(modifier.background(Color(theme.base))) {
        if (theme.hasArtwork) {
            if (custom != null) {
                Image(custom.asImageBitmap(), contentDescription = null,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Canvas(Modifier.fillMaxSize()) {
                    paintTheme(theme)
                    if (theme.id == "bhaskara" || theme.id == "madhava") drawAncientScholar(theme)
                }
                if (portrait != null) {
                    // Feathered licensed image is part of the wallpaper, never part of content or a dialog.
                    // Tesla's face goes in the upper-left; the existing tower remains lower-right.
                    val isTesla = theme.id == "tesla"
                    Image(portrait.asImageBitmap(), contentDescription = null,
                        modifier = Modifier.align(if (isTesla) Alignment.TopStart else Alignment.TopCenter)
                            .fillMaxWidth(if (isTesla) .59f else .88f)
                            .fillMaxHeight(if (isTesla) .45f else .61f),
                        contentScale = ContentScale.Fit,
                        alpha = if (preview) 1f else .94f)
                }
            }
            if (!preview) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = ThemeCatalog.scrimAlpha(strength))))
        }
    }
}

