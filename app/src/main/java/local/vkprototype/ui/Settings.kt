package local.vkprototype.ui

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import local.vkprototype.BuildConfig
import local.vkprototype.data.EqualizerSettings

internal val THEMES = listOf("Системная", "Светлая", "Тёмная")

internal fun tracksCount(count: Int): String {
    val word = when {
        count % 100 in 11..14 -> "треков"
        count % 10 == 1 -> "трек"
        count % 10 in 2..4 -> "трека"
        else -> "треков"
    }
    return "$count $word"
}

internal fun downloadsSummary(context: Context, count: Int, bytes: Long?): String =
    if (count == 0) "Пока ничего не скачано"
    else tracksCount(count) + (bytes?.let { " · " + Formatter.formatShortFileSize(context, it) } ?: "")

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun SettingsScreen(
    diagnostic: suspend () -> String?,
    theme: String,
    onTheme: (String) -> Unit,
    equalizer: EqualizerSettings,
    onEqualizer: () -> Unit,
    downloads: String,
    onDownloads: () -> Unit,
    autoDownload: Boolean,
    onAutoDownload: (Boolean) -> Unit,
    canClearDownloads: Boolean,
    onClearDownloads: () -> Unit,
    canClearCache: Boolean,
    onClearCache: () -> Unit,
    canSignOut: Boolean,
    onSignOut: () -> Unit,
    yandexEnabled: Boolean,
    onYandexEnabled: (Boolean) -> Unit,
    yandexAccount: String?,
    onYandexAccount: () -> Unit,
    updateLabel: String,
    updateEnabled: Boolean,
    onUpdate: () -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        if (BuildConfig.DEBUG) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val status = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("Запустить") }
            SettingsSection("Тестирование")
            SettingRow(AppIcons.Refresh, "Проверка музыки", status.value, Modifier.clickable(enabled = status.value != "Проверка…") {
                status.value = "Проверка…"
                scope.launch { status.value = diagnostic() ?: "Нет сессии" }
            })
        }
        SettingsSection("Внешний вид")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
            THEMES.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = theme == option,
                    onClick = { onTheme(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, THEMES.size),
                    icon = {},
                ) { Text(option, maxLines = 1) }
            }
        }

        SettingsSection("Воспроизведение")
        SettingRow(AppIcons.Tune, "Эквалайзер", if (equalizer.enabled) equalizer.preset ?: "Своя настройка" else "Выключен",
            Modifier.clickable(role = Role.Button, onClick = onEqualizer))

        SettingsSection("Загрузки")
        SettingRow(AppIcons.Download, "Загруженные треки", downloads, Modifier.clickable(role = Role.Button, onClick = onDownloads))
        SettingRow(
            AppIcons.Downloading,
            "Скачивать при прослушивании",
            "Треки из «Моей музыки» сохраняются на телефон, пока играют",
            Modifier.toggleable(autoDownload, role = Role.Switch, onValueChange = onAutoDownload),
        ) { Switch(autoDownload, null) }
        SettingRow(AppIcons.Delete, "Удалить все загрузки", null,
            Modifier.clickable(enabled = canClearDownloads, role = Role.Button, onClick = onClearDownloads),
            enabled = canClearDownloads)

        SettingsSection("Аккаунт")
        SettingRow(AppIcons.Refresh, "Сбросить кэш списков",
            if (yandexEnabled) "Списки VK и Яндекс Музыки загрузятся заново" else "«Моя музыка» и чарт заново загрузятся из VK",
            Modifier.clickable(enabled = canClearCache, role = Role.Button, onClick = onClearCache), enabled = canClearCache)
        SettingRow(AppIcons.Logout, "Выйти из аккаунта VK", null,
            Modifier.clickable(enabled = canSignOut, role = Role.Button, onClick = onSignOut), enabled = canSignOut)

        SettingsSection("Яндекс Музыка")
        SettingRow(
            AppIcons.MusicNote,
            "Яндекс Музыка",
            "Поиск, Моя волна, «Мне нравится» и плейлисты рядом с VK",
            Modifier.toggleable(yandexEnabled, role = Role.Switch, onValueChange = onYandexEnabled),
        ) { Switch(yandexEnabled, null) }
        if (yandexEnabled) {
            // The account line is the sign-out button once signed in.
            SettingRow(
                if (yandexAccount != null) AppIcons.Logout else AppIcons.FavoriteBorder,
                if (yandexAccount != null) "Выйти из Яндекс Музыки" else "Войти в Яндекс Музыку",
                yandexAccount ?: "Для прослушивания нужна подписка Плюс",
                Modifier.clickable(role = Role.Button, onClick = onYandexAccount),
            )
        }

        SettingsSection("О приложении")
        SettingRow(AppIcons.Update, updateLabel, "Версия ${BuildConfig.VERSION_NAME}",
            Modifier.clickable(enabled = updateEnabled, role = Role.Button, onClick = onUpdate), enabled = updateEnabled)
    }
}

@Composable
private fun SettingsSection(title: String) {
    Text(title, Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    modifier: Modifier,
    enabled: Boolean = true,
    trailing: @Composable () -> Unit = {
        Icon(AppIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    },
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 10.dp)
            .alpha(if (enabled) 1f else 0.38f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}
