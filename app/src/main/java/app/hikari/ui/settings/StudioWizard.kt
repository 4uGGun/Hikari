package app.hikari.ui.settings

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.palette.graphics.Palette
import app.hikari.container
import app.hikari.data.AppSettings
import app.hikari.data.AppTheme
import app.hikari.data.ClassicAccents
import app.hikari.data.ExtraAccents
import app.hikari.data.ThemeFont
import app.hikari.data.ThemeGenerator
import app.hikari.data.ThemeIntensity
import app.hikari.data.ThemeMode
import app.hikari.data.ThemePresets
import app.hikari.data.db.AnimeEntity
import app.hikari.ui.components.CoverImage
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.Pill
import app.hikari.ui.components.PrimaryButton
import app.hikari.ui.components.SoftButton
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.HikariTheme
import app.hikari.ui.theme.corner
import app.hikari.ui.theme.readable
import app.hikari.ui.theme.resolveTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val WIZARD_STEPS = listOf(
    "Какое настроение?" to "Начните с готовой темы — дальше подстроим её под вас",
    "Цвет акцента" to "Им окрасятся кнопки, прогресс и отметки",
    "Сколько цвета?" to "От спокойного серого до сочного цветного фона",
    "Форма и шрифт" to "Последний штрих",
)

private val WIZARD_CORNERS = listOf(0.25f to "Острые", 1f to "Мягкие", 1.6f to "Круглые")

/**
 * «Подбор за 30 секунд»: four steps with a big live preview — mood, accent, how much colour, shapes and font.
 * Nothing goes wrong on the way: every choice is one of the tried ones. [onDone] gets the theme and whether
 * the user wants to fine-tune it in the studio.
 */
@Composable
internal fun ThemeWizard(
    start: AppTheme,
    settings: AppSettings,
    dark: Boolean,
    onDone: (AppTheme, fineTune: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var step by remember { mutableIntStateOf(0) }
    var theme by remember { mutableStateOf(start) }
    val tick = rememberTick()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler(step > 0) { step-- }
        CompositionLocalProvider(LocalDensity provides rawDensity()) {
            HikariTheme(settings.copy(theme = theme, themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT), scaleUi = false) {
                val scheme = MaterialTheme.colorScheme
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(scheme.background)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp),
                ) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        GlassIconButton(Icons.Rounded.Close, "Закрыть", onDismiss, size = 40.dp)
                        Spacer(Modifier.width(12.dp))
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            repeat(WIZARD_STEPS.size) { i ->
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .height(5.dp)
                                        .clip(CircleShape)
                                        .background(if (i <= step) Hikari.colors.accent else scheme.surfaceContainerHighest),
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Text("${step + 1} из ${WIZARD_STEPS.size}", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                    }
                    Text(WIZARD_STEPS[step].first, style = MaterialTheme.typography.headlineSmall, color = scheme.onBackground)
                    Text(WIZARD_STEPS[step].second, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    StudioPreview(
                        settings = settings,
                        theme = theme,
                        dark = dark,
                        page = PreviewPage.HOME,
                        focused = null,
                        glow = Color.Transparent,
                        onTarget = {},
                        onHold = {},
                        interactive = false,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    Spacer(Modifier.height(14.dp))
                    AnimatedContent(
                        step,
                        transitionSpec = {
                            val dir = if (targetState > initialState) 1 else -1
                            (slideInHorizontally { it / 3 * dir } + fadeIn()) togetherWith (slideOutHorizontally { -it / 3 * dir } + fadeOut())
                        },
                        label = "wizardStep",
                        modifier = Modifier.heightIn(min = 150.dp),
                    ) { s ->
                        Column {
                            when (s) {
                                0 -> MoodStep(theme, dark, settings.amoled) {
                                    tick()
                                    theme = it
                                }
                                1 -> AccentStep(theme, dark) { a ->
                                    tick()
                                    theme = theme.copy(accent = a.dark, accentLight = a.light, wallpaper = false)
                                }
                                2 -> IntensityStep(theme, dark, settings.amoled) { i ->
                                    tick()
                                    theme = theme.copy(colorful = i.colorful, tint = i.tint)
                                }
                                else -> ShapeStep(theme, { tick(); theme = theme.copy(corners = it) }, { tick(); theme = theme.copy(font = it) })
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (step > 0) SoftButton("Назад", { step-- }, height = 50.dp)
                        if (step < WIZARD_STEPS.lastIndex) {
                            PrimaryButton("Дальше", { step++ }, Modifier.weight(1f))
                        } else {
                            SoftButton("Тонкая настройка", { onDone(theme, true) }, Modifier.weight(1f), icon = Icons.Rounded.Tune, height = 50.dp)
                            PrimaryButton("Готово", { onDone(theme, false) }, Modifier.weight(1f), icon = Icons.Rounded.Check)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoodStep(theme: AppTheme, dark: Boolean, amoled: Boolean, onPick: (AppTheme) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(ThemePresets, key = { it.name }) { preset ->
            val r = remember(preset, dark, amoled) { resolveTheme(preset, dark, amoled) }
            ThemeCard(GalleryItem(preset), r, theme.name == preset.name, width = 104.dp) { onPick(preset) }
        }
    }
}

@Composable
private fun AccentStep(theme: AppTheme, dark: Boolean, onPick: (app.hikari.data.AccentPair) -> Unit) {
    val all = remember { ClassicAccents + ExtraAccents }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        all.chunked(7).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { a ->
                    val c = Color(if (dark) a.dark else a.light)
                    val on = !theme.wallpaper && theme.accent == a.dark && theme.accentLight == a.light
                    Box(
                        Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(CircleShape)
                            .background(c)
                            .border(if (on) 3.dp else 0.dp, if (on) MaterialTheme.colorScheme.onBackground else Color.Transparent, CircleShape)
                            .clickable { onPick(a) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (on) Icon(Icons.Rounded.Check, a.name, tint = c.readable())
                    }
                }
                repeat(7 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun IntensityStep(theme: AppTheme, dark: Boolean, amoled: Boolean, onPick: (ThemeIntensity) -> Unit) {
    val current = ThemeIntensity.of(theme)
    CardRow {
        ThemeIntensity.entries.forEach { i ->
            val t = theme.copy(colorful = i.colorful, tint = i.tint)
            val r = remember(t, dark, amoled) { resolveTheme(t, dark, amoled) }
            ChoiceCard(i.title, i == current, { onPick(i) }, cell(), subtitle = i.description) {
                MiniScreen(r, t, Modifier.fillMaxWidth().height(70.dp))
            }
        }
    }
}

@Composable
private fun ShapeStep(theme: AppTheme, onCorners: (Float) -> Unit, onFont: (ThemeFont) -> Unit) {
    val colors = Hikari.colors
    val chosen = WIZARD_CORNERS.minBy { kotlin.math.abs(it.first - theme.corners) }.first
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CardRow {
            WIZARD_CORNERS.forEach { (value, title) ->
                ChoiceCard(title, value == chosen, { onCorners(value) }, cell()) {
                    Box(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape((14 * value).dp)).background(colors.cta))
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ThemeFont.entries) { f -> Pill(f.title, theme.font == f, { onFont(f) }) }
        }
    }
}

// ─── Тема из постера ────────────────────────────────────────────────────────────────────────────

/** The telling colours of a picture: vibrant first, then the dominant and the dark ones. */
internal fun paletteColors(bitmap: Bitmap): List<Int> {
    val p = Palette.from(bitmap).maximumColorCount(24).generate()
    return listOfNotNull(
        p.vibrantSwatch,
        p.lightVibrantSwatch,
        p.dominantSwatch,
        p.darkVibrantSwatch,
        p.darkMutedSwatch,
        p.mutedSwatch,
    ).map { it.rgb }.distinct()
}

/** A picture of the gallery, made small enough for the palette. */
private fun decodeSmall(context: Context, uri: Uri): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 360) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
}.getOrNull()

/** The colours of the wallpaper (Android 8.1+, no permission needed). */
private fun wallpaperColors(context: Context): List<Int> {
    if (Build.VERSION.SDK_INT < 27) return emptyList()
    val colors = runCatching { WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM) }.getOrNull()
        ?: return emptyList()
    return listOfNotNull(colors.primaryColor, colors.secondaryColor, colors.tertiaryColor).map { it.toArgb() }
}

/**
 * «Тема из постера»: a poster of the library, any picture of the gallery or the wallpaper; the theme is made
 * from its colours with [base]'s shapes, font and effects.
 */
@Composable
internal fun PosterThemeSheet(base: AppTheme, onTheme: (AppTheme) -> Unit, onFail: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bitmaps = remember { mutableStateMapOf<Long, Bitmap>() }
    var favorites by remember { mutableStateOf<List<AnimeEntity>?>(null) }
    var working by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        favorites = withContext(Dispatchers.IO) {
            runCatching { context.container.database.animeDao().favorites() }.getOrDefault(emptyList())
        }.filter { !it.thumbnailUrl.isNullOrBlank() }.take(60)
    }
    fun make(colors: List<Int>, name: String) {
        val theme = ThemeGenerator.fromColors(colors, name, base)
        if (theme == null) onFail("Не получилось взять цвета — попробуйте другую картинку") else onTheme(theme)
    }
    fun fromBitmap(bitmap: Bitmap, name: String) {
        working = true
        scope.launch {
            val colors = withContext(Dispatchers.Default) { runCatching { paletteColors(bitmap) }.getOrDefault(emptyList()) }
            working = false
            make(colors, name)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            working = true
            scope.launch {
                val bitmap = withContext(Dispatchers.IO) { decodeSmall(context, uri) }
                working = false
                if (bitmap == null) onFail("Картинку не удалось открыть") else fromBitmap(bitmap, "Моя картинка")
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Тема из картинки", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (working) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
            Text(
                "Возьмём цвета постера: акцент, оттенок фона и кнопок. Формы и шрифт останутся вашими",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            ToolLink("Картинка из галереи", "Скриншот, арт или фото", Icons.Rounded.Image) {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            if (Build.VERSION.SDK_INT >= 27) {
                ToolLink("Обои телефона", "Цвета ваших обоев", Icons.Rounded.Wallpaper) {
                    val colors = wallpaperColors(context)
                    if (colors.isEmpty()) onFail("Android не отдал цвета обоев") else make(colors, "Мои обои")
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("Из библиотеки", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val list = favorites
            when {
                list == null -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                }
                list.isEmpty() -> Text(
                    "В библиотеке пока нет постеров — выберите картинку из галереи",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    modifier = Modifier.heightIn(max = 420.dp),
                ) {
                    items(list, key = { it.id }) { anime ->
                        Column(
                            Modifier.clickable {
                                val bitmap = bitmaps[anime.id]
                                if (bitmap == null) onFail("Постер ещё загружается") else fromBitmap(bitmap, "По «${anime.title}»".take(AppTheme.MAX_NAME))
                            },
                        ) {
                            CoverImage(
                                anime.thumbnailUrl,
                                anime.source,
                                Modifier.fillMaxWidth().aspectRatio(0.7f).clip(RoundedCornerShape(corner(12))),
                                onBitmap = { bitmaps[anime.id] = it },
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                anime.title,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}
