package app.hikari.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.container
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.components.ScreenHeader

@Composable
fun OtherScreen(
    onOpenSettings: () -> Unit,
    onOpenNetwork: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val repo = context.container.settings
    val settings by repo.state.collectAsStateWithLifecycle()
    val bottom = LocalBottomBarPadding.current
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Другое")
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Group("Основное") {
                    OtherNavRow("Настройки", "Все параметры приложения по категориям", Icons.Rounded.Settings, onOpenSettings)
                }
            }
            item {
                Group("Быстрый доступ") {
                    OtherSwitchRow(
                        "Режим инкогнито",
                        "История, прогресс и поиск не сохраняются",
                        settings.incognito,
                        Icons.Rounded.VisibilityOff,
                    ) { repo.setIncognito(it) }
                    OtherNavRow("Статистика", "Серии, время просмотра и любимые жанры", Icons.Rounded.QueryStats, onOpenStats)
                }
            }
            item {
                Group("Подключение") {
                    OtherNavRow("Сеть", "DNS, прокси, VPN и Cloudflare", Icons.Rounded.Wifi, onOpenNetwork)
                }
            }
            item {
                Group("О Hikari") {
                    OtherNavRow("О приложении", "Обновления Hikari, версия и лицензии", Icons.Rounded.Info, onOpenAbout)
                }
            }
        }
    }
}

@Composable
private fun OtherNavRow(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun OtherSwitchRow(title: String, subtitle: String, checked: Boolean, icon: ImageVector, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(uncheckedBorderColor = androidx.compose.ui.graphics.Color.Transparent),
        )
    }
}
