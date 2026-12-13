package app.hikari

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlin.math.abs
import kotlin.random.Random

/** Robolectric application that never touches the real container and serves generated artwork. */
class TestApp : Application(), SingletonImageLoader.Factory {
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(FakeImageInterceptor) }
            .coroutineContext(Dispatchers.Unconfined)
            .build()
}

object FakeImageInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val key = chain.request.data.toString()
        val wide = "wide" in key || "banner" in key
        val bitmap = if (wide) FakeArt.scene(key, 960, 540) else FakeArt.scene(key, 360, 540)
        return SuccessResult(image = bitmap.asImage(), request = chain.request, dataSource = DataSource.MEMORY)
    }
}

/** Generates pleasant lo-fi landscape "key art" so screenshots look like a real catalogue. */
object FakeArt {
    private val palettes = listOf(
        intArrayOf(0xFF1B1464.toInt(), 0xFFB24592.toInt(), 0xFFFFC371.toInt()),
        intArrayOf(0xFF0F2027.toInt(), 0xFF2C5364.toInt(), 0xFF7FDBDA.toInt()),
        intArrayOf(0xFF42275A.toInt(), 0xFF734B6D.toInt(), 0xFFF8B195.toInt()),
        intArrayOf(0xFF141E30.toInt(), 0xFF35577D.toInt(), 0xFFB993D6.toInt()),
        intArrayOf(0xFF3A1C71.toInt(), 0xFFD76D77.toInt(), 0xFFFFAF7B.toInt()),
        intArrayOf(0xFF0B486B.toInt(), 0xFF3B8686.toInt(), 0xFFCFF09E.toInt()),
        intArrayOf(0xFF200122.toInt(), 0xFF8E2DE2.toInt(), 0xFFFF9A8B.toInt()),
        intArrayOf(0xFF1D2B64.toInt(), 0xFF6A82FB.toInt(), 0xFFFC5C7D.toInt()),
    )

    fun scene(seed: String, width: Int, height: Int): Bitmap {
        val hash = seed.hashCode()
        val rnd = Random(hash)
        val p = palettes[abs(hash % palettes.size)]
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val w = width.toFloat()
        val h = height.toFloat()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        paint.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(p[0], p[1], p[2]), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        repeat(70) {
            paint.color = Color.argb(rnd.nextInt(60, 220), 255, 255, 255)
            c.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h * 0.55f, rnd.nextFloat() * 1.6f + 0.4f, paint)
        }

        val cx = w * (0.25f + rnd.nextFloat() * 0.5f)
        val cy = h * (0.26f + rnd.nextFloat() * 0.14f)
        val r = minOf(w, h) * (0.13f + rnd.nextFloat() * 0.07f)
        paint.shader = RadialGradient(cx, cy, r * 3.2f, intArrayOf(withAlpha(p[2], 170), withAlpha(p[2], 0)), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r * 3.2f, paint)
        paint.shader = RadialGradient(cx - r * 0.3f, cy - r * 0.3f, r * 1.2f, intArrayOf(Color.WHITE, p[2]), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, paint)
        paint.shader = null

        // Soft clouds
        paint.maskFilter = BlurMaskFilter(r * 0.5f, BlurMaskFilter.Blur.NORMAL)
        repeat(3) {
            paint.color = withAlpha(Color.WHITE, 40 + rnd.nextInt(40))
            val y = h * (0.35f + rnd.nextFloat() * 0.2f)
            val x = rnd.nextFloat() * w
            c.drawOval(x - w * 0.3f, y - r * 0.25f, x + w * 0.3f, y + r * 0.25f, paint)
        }
        paint.maskFilter = null

        // Layered mountains
        for (layer in 0 until 4) {
            val base = h * (0.56f + layer * 0.11f)
            val path = Path()
            path.moveTo(0f, h)
            path.lineTo(0f, base)
            var x = 0f
            while (x < w) {
                val step = w * (0.08f + rnd.nextFloat() * 0.14f)
                val peak = base - h * (0.04f + rnd.nextFloat() * (0.16f - layer * 0.025f))
                path.quadTo(x + step / 2, peak, x + step, base - rnd.nextFloat() * h * 0.03f)
                x += step
            }
            path.lineTo(w, h)
            path.close()
            paint.color = blend(p[0], Color.BLACK, 0.15f + layer * 0.2f, alpha = 235)
            c.drawPath(path, paint)
        }

        // Tiny silhouette with a cape on the nearest ridge
        val fx = w * (0.18f + rnd.nextFloat() * 0.6f)
        val fy = h * 0.83f
        val s = minOf(w, h) * 0.045f
        paint.color = blend(p[0], Color.BLACK, 0.85f)
        c.drawCircle(fx, fy - s * 2.2f, s * 0.42f, paint)
        val body = Path().apply {
            moveTo(fx - s * 0.45f, fy - s * 1.75f)
            lineTo(fx + s * 0.45f, fy - s * 1.75f)
            lineTo(fx + s * 0.9f, fy)
            lineTo(fx - s * 0.7f, fy)
            close()
        }
        c.drawPath(body, paint)

        paint.shader = LinearGradient(0f, h * 0.7f, 0f, h, intArrayOf(Color.TRANSPARENT, Color.argb(120, 0, 0, 0)), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, h * 0.7f, w, h, paint)
        return bmp
    }

    private fun withAlpha(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun blend(a: Int, b: Int, t: Float, alpha: Int = 255): Int = Color.argb(
        alpha,
        (Color.red(a) * (1 - t) + Color.red(b) * t).toInt(),
        (Color.green(a) * (1 - t) + Color.green(b) * t).toInt(),
        (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt(),
    )
}

/** Minimal player that reports a fixed "playing" state for UI rendering. */
class FakePlayer(private val durationMs: Long, private val positionMs: Long, private val playing: Boolean = true) :
    SimpleBasePlayer(Looper.getMainLooper()) {
    override fun getState(): State = State.Builder()
        .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
        .setPlaylist(
            listOf(
                MediaItemData.Builder("episode")
                    .setDurationUs(durationMs * 1000)
                    .setIsSeekable(true)
                    .build(),
            ),
        )
        .setCurrentMediaItemIndex(0)
        .setContentPositionMs(positionMs)
        .setContentBufferedPositionMs(PositionSupplier.getConstant(positionMs + 240_000))
        .setPlaybackState(Player.STATE_READY)
        .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .build()

    /** Seeking is accepted and ignored: the picture stays at the fixed position. */
    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) =
        com.google.common.util.concurrent.Futures.immediateVoidFuture()
}
