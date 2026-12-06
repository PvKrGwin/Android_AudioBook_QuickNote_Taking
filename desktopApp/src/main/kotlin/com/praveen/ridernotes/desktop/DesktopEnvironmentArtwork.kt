package com.praveen.ridernotes.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.praveen.ridernotes.appearance.ArtTheme
import com.praveen.ridernotes.appearance.paintTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import kotlin.math.roundToInt

internal fun decodeEnvironmentResource(directory: String, id: String, preview: Boolean): ImageBitmap? {
    val path = "/$directory/$id.webp"
    val resource = ArtTheme::class.java.getResourceAsStream(path) ?: return null
    return runCatching {
        val encoded = resource.use { it.readBytes() }
        Data.makeFromBytes(encoded).use { data ->
            Codec.makeFromData(data).use { codec ->
                val info = codec.imageInfo
                val longestEdge = if (preview) 384 else 3840
                val scale = (longestEdge.toDouble() / maxOf(info.width, info.height)).coerceAtMost(1.0)
                val image = ImageBitmap(
                    (info.width * scale).roundToInt().coerceAtLeast(1),
                    (info.height * scale).roundToInt().coerceAtLeast(1)
                )
                codec.readPixels(image.asSkiaBitmap())
                image
            }
        }
    }.getOrNull()
}

@Composable
internal fun DesktopEnvironmentArtwork(theme: ArtTheme, strength: Float, modifier: Modifier, preview: Boolean) {
    BoxWithConstraints(modifier.clipToBounds().background(Color(theme.base))) {
        val wide = maxWidth > maxHeight
        val bitmap by key(theme.id, preview) {
            produceState<ImageBitmap?>(null, wide) {
                value = withContext(Dispatchers.IO) {
                    val preferred = if (wide) "theme-environments-wide" else "theme-environments"
                    val fallback = if (wide) "theme-environments" else "theme-environments-wide"
                    decodeEnvironmentResource(preferred, theme.id, preview)
                        ?: decodeEnvironmentResource(fallback, theme.id, preview)
                }
            }
        }
        val scene = bitmap
        if (scene == null) {
            Canvas(Modifier.fillMaxSize()) { paintTheme(theme) }
        } else {
            val frameRatio = maxWidth.value / maxHeight.value.coerceAtLeast(1f)
            val imageRatio = scene.width.toFloat() / scene.height
            // For very different aspect ratios keep the whole tower, planet or corona in view.
            val fitsCrop = minOf(frameRatio / imageRatio, imageRatio / frameRatio) >= .80f
            if (!fitsCrop) {
                Image(scene, null, Modifier.fillMaxSize().blur(if (preview) 12.dp else 40.dp),
                    contentScale = ContentScale.Crop, alpha = .38f)
            }
            Image(scene, null, Modifier.fillMaxSize(), contentScale = if (fitsCrop) ContentScale.Crop else ContentScale.Fit)
        }
        if (!preview) PcArtworkScrim(strength, fullScene = true)
    }
}
