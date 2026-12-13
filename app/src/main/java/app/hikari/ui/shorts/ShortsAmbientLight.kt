package app.hikari.ui.shorts

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.math.min

/** A small reusable texture sample. Each edge has three independent light zones. */
internal class AmbientSampler {
    val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(24 * 24)

    fun sample(aspect: Float): AmbientPalette {
        bitmap.getPixels(pixels, 0, 24, 0, 0, 24, 24)
        fun zone(x: Int, y: Int, width: Int, height: Int): Color {
            var r = 0
            var g = 0
            var b = 0
            for (row in y until y + height) for (col in x until x + width) {
                val pixel = pixels[row * 24 + col]
                r += (pixel shr 16) and 255
                g += (pixel shr 8) and 255
                b += pixel and 255
            }
            val scale = 1f / (255 * width * height)
            val gray = (r + g + b) / 3f
            fun channel(value: Int) = ((value * 1.35f - gray * 0.35f) * scale).coerceIn(0f, 1f)
            return Color(channel(r), channel(g), channel(b))
        }
        return AmbientPalette(
            aspect,
            top = List(3) { zone(it * 8, 0, 8, 6) },
            bottom = List(3) { zone(it * 8, 18, 8, 6) },
            left = List(3) { zone(0, it * 8, 6, 8) },
            right = List(3) { zone(18, it * 8, 6, 8) },
        )
    }
}

internal data class AmbientPalette(
    val aspect: Float,
    val top: List<Color>,
    val bottom: List<Color>,
    val left: List<Color>,
    val right: List<Color>,
)

@Composable
internal fun ShortsAmbientLight(palette: AmbientPalette, zoom: Float) {
    // FIT leaves either horizontal or vertical bars. Draw only in those bars.
    val colors = (palette.top + palette.bottom + palette.left + palette.right).map {
        animateColorAsState(it, tween(320), label = "shorts-edge")
    }
    Canvas(Modifier.fillMaxSize()) {
        val width = size.width
        val height = size.height
        val frameWidth = min(width, height * palette.aspect) * zoom
        val frameHeight = frameWidth / palette.aspect
        val verticalGap = (height - frameHeight) / 2f
        val horizontalGap = (width - frameWidth) / 2f
        val dim = Color.Black.copy(alpha = 0.28f)
        fun edge(start: Int) = List(3) { colors[start + it].value }
        if (verticalGap > 0f) {
            val bar = Size(width, verticalGap)
            val bottom = Offset(0f, height - verticalGap)
            drawRect(Brush.horizontalGradient(edge(0)), size = bar)
            drawRect(Brush.verticalGradient(listOf(Color.Black, dim), 0f, verticalGap), size = bar)
            drawRect(Brush.horizontalGradient(edge(3)), bottom, bar)
            drawRect(Brush.verticalGradient(listOf(dim, Color.Black), bottom.y, height), bottom, bar)
        } else if (horizontalGap > 0f) {
            val bar = Size(horizontalGap, height)
            val right = Offset(width - horizontalGap, 0f)
            drawRect(Brush.verticalGradient(edge(6)), size = bar)
            drawRect(Brush.horizontalGradient(listOf(Color.Black, dim), 0f, horizontalGap), size = bar)
            drawRect(Brush.verticalGradient(edge(9)), right, bar)
            drawRect(Brush.horizontalGradient(listOf(dim, Color.Black), right.x, width), right, bar)
        }
    }
}
