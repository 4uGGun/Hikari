package app.hikari.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.hikari.data.AppTheme
import app.hikari.ui.theme.fontFamily
import app.hikari.ui.theme.resolveTheme

/** A theme in a nutshell: its background, a card with text in its font, the accent and the button colour. */
@Composable
internal fun ThemeSwatches(theme: AppTheme, dark: Boolean, modifier: Modifier = Modifier) {
    val r = remember(theme, dark) { resolveTheme(theme, dark, false) }
    val shape = RoundedCornerShape((12 * theme.corners).dp)
    Row(
        modifier
            .clip(shape)
            .background(r.scheme.background)
            .border(1.dp, r.scheme.outlineVariant, shape)
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(RoundedCornerShape((8 * theme.corners).dp))
                .background(r.scheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Text("Аа", color = r.scheme.onSurface, style = MaterialTheme.typography.titleSmall, fontFamily = fontFamily(theme.font))
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(r.colors.accent))
            Box(Modifier.size(14.dp).clip(CircleShape).background(r.colors.cta))
        }
    }
}
