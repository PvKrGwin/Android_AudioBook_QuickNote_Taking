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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.text.rememberTextMeasurer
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

internal fun storyArtRoot(context: Context): File = File(context.noBackupFilesDir,"story-art")

@Composable
fun ThemeArtwork(theme: ArtTheme, strength: Float, modifier: Modifier = Modifier, revision: Long = 0L, preview: Boolean = false) {
    val context = LocalContext.current
    val measurer = rememberTextMeasurer()
    val loaded = key(theme.id, revision) {
        produceState<Pair<Bitmap?, Boolean>?>(null, theme.id, revision) {
            value = withContext(Dispatchers.IO) {
                val full = CharacterScenes.asset(theme.id)?.let { path ->
                    runCatching { context.assets.open(path).use { BitmapFactory.decodeStream(it) } }.getOrNull()
                }
                if (full != null) full to true else runCatching {
                    val legacy = if (theme.motif == ArtMotif.CUSTOM) {
                        BitmapFactory.decodeFile(PersonalArtwork.file(context).absolutePath)
                    } else {
                        val imported = StoryArtPack.asset(storyArtRoot(context),theme.id)
                        if (imported != null) BitmapFactory.decodeFile(imported.absolutePath)
                        else StoryArtPack.bundledAsset(theme.id)?.let { path ->
                            context.assets.open(path).use { BitmapFactory.decodeStream(it) }
                        }
                    }
                    legacy to false
                }.getOrNull()
            }
        }.value
    }
    val bitmap = loaded?.first
    val fullScene = loaded?.second == true
    BoxWithConstraints(modifier.background(Color(theme.base))) {
        if (theme.hasArtwork) {
            val wide = maxWidth.value > maxHeight.value * 1.12f
            val scene = theme.id in StoryArtPack.divineIds && bitmap != null
            if (fullScene && bitmap != null) {
                Image(bitmap.asImageBitmap(), contentDescription = null,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                    alignment = Alignment.BottomEnd)
            } else if (theme.motif == ArtMotif.CUSTOM && bitmap != null) {
                Image(bitmap.asImageBitmap(), contentDescription = null,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Canvas(Modifier.fillMaxSize()) {
                    // A scene has its own figure, so draw only the symbolic halo underneath it.
                    paintTheme(if(scene) theme.copy(motif=ArtMotif.MANDALA) else theme)
                    drawStoryChapter(theme,measurer)
                    if (theme.id == "bhaskara" || theme.id == "madhava") drawAncientScholar(theme)
                }
                if (bitmap != null) {
                    if(scene) {
                        Image(bitmap.asImageBitmap(),contentDescription=null,
                            modifier=Modifier.align(Alignment.BottomCenter).fillMaxWidth(.98f)
                                .fillMaxHeight(if(wide).79f else .70f),
                            contentScale=ContentScale.Fit,alignment=Alignment.BottomCenter,
                            alpha=if(preview)1f else ThemeStories.DIVINE_OPACITY)
                    } else {
                        val tesla=theme.id=="tesla"
                        Image(bitmap.asImageBitmap(), contentDescription = null,
                            modifier=Modifier.align(Alignment.BottomEnd)
                                .fillMaxWidth(if(tesla && !wide).64f else ThemeStories.portraitWidth(wide))
                                .fillMaxHeight(if(tesla && !wide).49f else ThemeStories.portraitHeight(wide)),
                            contentScale=ContentScale.Fit,alignment=Alignment.BottomEnd,
                            alpha=if(preview).94f else ThemeStories.PORTRAIT_OPACITY)
                    }
                }
            }
            // Applied only to wallpaper; foreground popups and controls remain fully opaque.
            if (!preview) {
                val alpha = if (fullScene) CharacterScenes.scrimAlpha(strength) else ThemeCatalog.scrimAlpha(strength)
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = alpha)))
                if (fullScene) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .46f),
                    .38f to Color.Black.copy(alpha = .18f),
                    .68f to Color.Transparent, 1f to Color.Transparent)))
            }
        }
    }
}
