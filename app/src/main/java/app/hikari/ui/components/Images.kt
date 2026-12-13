package app.hikari.ui.components

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import app.hikari.AppContainer
import app.hikari.container
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.delay
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource

@Composable
fun CoverImage(
    url: String?,
    sourceId: Long?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    onBitmap: ((Bitmap) -> Unit)? = null,
) {
    val context = LocalContext.current
    Box(
        modifier.background(
            Brush.linearGradient(
                listOf(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.surfaceContainerHighest),
            ),
        ),
    ) {
        if (url.isNullOrBlank()) {
            Icon(
                Icons.Rounded.Movie,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                modifier = Modifier.align(Alignment.Center).size(28.dp),
            )
            return@Box
        }
        // A cover of «Избранное» kept on the phone shows without the internet.
        val local = remember(url) { runCatching { context.container.offlineCovers.local(url) }.getOrNull() }
        val request = remember(url, sourceId, onBitmap != null, local) {
            ImageRequest.Builder(context)
                .data(local ?: url)
                .apply {
                    if (sourceId != null) {
                        val builder = NetworkHeaders.Builder()
                        val source = runCatching { context.container.sources.get(sourceId) }.getOrNull()
                        (source as? AnimeHttpSource)?.let { s ->
                            runCatching { s.headers }.getOrNull()?.forEach { (k, v) -> builder.set(k, v) }
                        }
                        builder.set(AppContainer.SOURCE_HEADER, sourceId.toString())
                        httpHeaders(builder.build())
                    }
                    if (onBitmap != null) allowHardware(false)
                }
                .build()
        }
        // A shimmer under the picture while it loads: the cover fades in over it instead of popping up on a flat box.
        // It stays through the crossfade of the image loader (220 ms), then stops.
        var loading by remember(url) { mutableStateOf(true) }
        var arrived by remember(url) { mutableStateOf(false) }
        LaunchedEffect(arrived) {
            if (arrived) {
                delay(260)
                loading = false
            }
        }
        if (loading) Box(Modifier.fillMaxSize().shimmer())
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = contentScale,
            alignment = alignment,
            modifier = Modifier.fillMaxSize(),
            onSuccess = { state ->
                arrived = true
                onBitmap?.let { cb -> runCatching { cb(state.result.image.toBitmap()) } }
            },
            onError = { loading = false },
        )
    }
}

@Composable
fun DrawableIcon(drawable: Drawable?, modifier: Modifier = Modifier, size: Dp = 40.dp, fallbackUrl: String? = null) {
    val bitmap = remember(drawable) { drawable?.let { runCatching { it.toBitmap(128, 128).asImageBitmap() }.getOrNull() } }
    val shape = RoundedCornerShape(size * 0.28f)
    when {
        bitmap != null -> Image(bitmap, null, modifier.size(size).clip(shape))
        fallbackUrl != null -> CoverImage(fallbackUrl, null, modifier.size(size).clip(shape), contentScale = ContentScale.Fit)
        else -> Box(
            modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Extension, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(size * 0.5f))
        }
    }
}
