package app.hikari.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hikari.R
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.widget.AppShortcuts
import app.hikari.util.Diag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Alias IDs are persisted by Android across upgrades. Never renumber them. */
@androidx.annotation.Keep
internal enum class LauncherIcon(val art: Int) {
    Launcher01(R.drawable.launcher_art_01),
    Launcher02(R.drawable.launcher_art_02),
    Launcher03(R.drawable.launcher_art_03),
    Launcher04(R.drawable.launcher_art_04),
    Launcher05(R.drawable.launcher_art_05),
    Launcher06(R.drawable.launcher_art_06),
    Launcher07(R.drawable.launcher_art_07),
    Launcher08(R.drawable.launcher_art_08),
    Launcher09(R.drawable.launcher_art_09),
    Launcher10(R.drawable.launcher_art_10),
    Launcher11(R.drawable.launcher_art_11),
    Launcher12(R.drawable.launcher_art_12),
    Launcher13(R.drawable.launcher_art_13),
    Launcher14(R.drawable.launcher_art_14),
    Launcher15(R.drawable.launcher_art_15),
    Launcher16(R.drawable.launcher_art_16),
    Launcher17(R.drawable.launcher_art_17),
    Launcher18(R.drawable.launcher_art_18),
    Launcher19(R.drawable.launcher_art_19),
    ;

    fun component(context: Context) = ComponentName(context.packageName, "${context.packageName}.$name")

    private fun enabled(context: Context): Boolean =
        when (context.packageManager.getComponentEnabledSetting(component(context))) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> this == Launcher01
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> false
        }

    companion object {
        fun current(context: Context) = entries.firstOrNull { it.enabled(context) } ?: Launcher01

        @Synchronized
        fun select(context: Context, icon: LauncherIcon) {
            val pm = context.packageManager
            val active = entries.filter { it.enabled(context) }
            if (active.singleOrNull() == icon) return
            // On older devices enable the replacement first, even if the process is interrupted.
            val changes = buildList {
                if (icon !in active) add(icon.component(context) to PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
                for (old in active) if (old != icon) {
                    add(old.component(context) to PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                pm.setComponentEnabledSettings(changes.map { (component, state) ->
                    PackageManager.ComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                })
            } else {
                for ((component, state) in changes) {
                    pm.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                }
            }
            AppShortcuts.onLauncherChanged(context)
        }
    }
}

@Composable
internal fun LauncherIconPicker(bottom: Dp) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var selected by remember { mutableStateOf<LauncherIcon?>(null) }
    var changing by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        selected = withContext(Dispatchers.IO) { LauncherIcon.current(context) }
    }
    val colors = MaterialTheme.colorScheme
    LazyVerticalGrid(
        columns = GridCells.Adaptive(76.dp),
        modifier = Modifier.fillMaxSize().selectableGroup(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottom + 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(LauncherIcon.entries.size) { index ->
            val icon = LauncherIcon.entries[index]
            val checked = selected == icon
            val shape = RoundedCornerShape(24)
            Box(
                Modifier.aspectRatio(1f).clip(shape)
                    .then(if (checked) Modifier.border(3.dp, colors.primary, shape) else Modifier)
                    .selectable(checked, enabled = !changing && selected != null, role = Role.RadioButton) {
                        if (checked || changing) return@selectable
                        changing = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { LauncherIcon.select(context, icon) }
                                selected = icon
                            } catch (e: RuntimeException) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                Diag.w("Launcher", "Не удалось сменить иконку: " + e.message)
                                scope.launch { snackbar.showSnackbar("Не удалось сменить иконку") }
                            } finally {
                                changing = false
                            }
                        }
                    },
            ) {
                Image(
                    painterResource(icon.art),
                    if (index == 0) "Стандартная иконка" else "Иконка ${index + 1}",
                    Modifier.fillMaxSize().padding(6.dp),
                )
                if (checked) Icon(
                    Icons.Rounded.Check, null, tint = colors.onPrimary,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).size(24.dp)
                        .background(colors.primary, CircleShape).padding(4.dp),
                )
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                "На рабочем столе иконка может обновиться с задержкой.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            )
        }
    }
}
