package app.hikari.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.hikari.data.AppSettings
import app.hikari.data.DetailsLook
import app.hikari.data.StudioLook
import app.hikari.ui.components.Pill
import app.hikari.ui.theme.Hikari

/** The steps of «Страница аниме», in the order of the sheet. */
private val PAGE_STEPS = listOf(
    StudioSection.PAGE_HEADER,
    StudioSection.PAGE_TITLE,
    StudioSection.PAGE_ORDER,
    StudioSection.PAGE_EPISODES,
    StudioSection.PAGE_BUTTONS,
    StudioSection.PAGE_COVER,
)

/**
 * «Настроить страницу» right on the anime page: the steps of «Страница аниме» of the studio in a sheet that does
 * not dim the page, so every tap shows on the page behind at once. [onChange] gets the page as it is now.
 */
@Composable
fun PageCustomizeSheet(
    settings: AppSettings,
    look: DetailsLook,
    onChange: (DetailsLook) -> Unit,
    onOpenStudio: () -> Unit,
    onDismiss: () -> Unit,
) {
    var step by rememberSaveable { mutableStateOf(StudioSection.PAGE_HEADER) }
    val studio = StudioLook.of(settings).copy(details = look)
    val edit: LookEdit = { _, block -> onChange(block(studio).details) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(step.title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                    Text(step.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                TextButton(onClick = onOpenStudio) { Text("Вся студия", color = Hikari.colors.accent) }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(vertical = 10.dp),
            ) {
                items(PAGE_STEPS) { s -> Pill(s.title, s == step, { step = s }) }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .height(290.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                PageStepContent(step, studio, Hikari.colors.isDark, settings.amoled, edit)
            }
        }
    }
}
