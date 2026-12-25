package local.vkprototype.ui

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import local.vkprototype.BuildConfig
import local.vkprototype.data.EqualizerSettings
import local.vkprototype.modules.MusicService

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

/** The section of a module; [account] names who is signed in, or is null when nobody is. */
internal class ModuleSetting(
    val service: MusicService, val enabled: Boolean, val account: String?, val onEnabled: (Boolean) -> Unit, val onAccount: () -> Unit,
)

@Composable
internal fun SettingsScreen(
    diagnostic: suspend () -> String?,
    appearance: String,
    onAppearance: () -> Unit,
    equalizer: EqualizerSettings,
    onEqualizer: () -> Unit,
    uncensored: Boolean,
    onUncensored: (Boolean) -> Unit,
    originals: Int?,
    downloads: String,
    onDownloads: () -> Unit,
    autoDownload: Boolean,
    onAutoDownload: (Boolean) -> Unit,
    saveFolder: String?,
    onSaveFolder: () -> Unit,
    onOwnMemory: () -> Unit,
    canClearDownloads: Boolean,
    onClearDownloads: () -> Unit,
    vkPlaylists: Boolean,
    onVkPlaylists: (Boolean) -> Unit,
    canClearCache: Boolean,
    onClearCache: () -> Unit,
    canSignOut: Boolean,
    onSignOut: () -> Unit,
    modules: List<ModuleSetting>,
    updateLabel: String,
    updateEnabled: Boolean,
    onUpdate: () -> Unit,
    autoUpdate: Boolean,
    onAutoUpdate: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(barsPadding(bottom = 16.dp))) {
        if (BuildConfig.DEBUG) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val status = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("Запустить") }
            SettingsSection("Тестирование")
            SettingsGroup {
                SettingRow(AppIcons.Refresh, "Проверка музыки", status.value, Modifier.clickable(enabled = status.value != "Проверка…") {
                    status.value = "Проверка…"
                    scope.launch { status.value = diagnostic() ?: "Нет сессии" }
                })
            }
        }
        SettingsSection("Внешний вид")
        SettingsGroup {
            SettingRow(AppIcons.DarkMode, "Оформление", appearance, Modifier.clickable(role = Role.Button, onClick = onAppearance))
        }

        SettingsSection("Воспроизведение")
        SettingsGroup {
            SettingRow(AppIcons.Tune, "Эквалайзер", if (equalizer.enabled) equalizer.preset ?: "Своя настройка" else "Выключен",
                Modifier.clickable(role = Role.Button, onClick = onEqualizer))
            SettingRow(
                AppIcons.MusicNote,
                "Без цензуры",
                "Оригиналы вместо зацензуренных треков VK и Яндекс Музыки" + when {
                    !uncensored -> ""
                    originals == null -> ". База F_ckCensor ещё не загружена"
                    else -> ". В базе F_ckCensor ${tracksCount(originals)}"
                },
                Modifier.toggleable(uncensored, role = Role.Switch, onValueChange = onUncensored),
            ) { Switch(uncensored, null) }
        }

        SettingsSection("Загрузки")
        SettingsGroup {
            SettingRow(AppIcons.Download, "Загруженные треки", downloads, Modifier.clickable(role = Role.Button, onClick = onDownloads))
            SettingRow(
                AppIcons.Downloading,
                "Скачивать при прослушивании",
                "Треки из «Моей музыки» и плейлистов сохраняются на телефон, пока играют",
                Modifier.toggleable(autoDownload, role = Role.Switch, onValueChange = onAutoDownload),
            ) { Switch(autoDownload, null) }
            SettingRow(AppIcons.Folder, "Папка для новых треков", saveFolder ?: "Память приложения",
                Modifier.clickable(role = Role.Button, onClick = onSaveFolder)) {
                if (saveFolder != null) IconButton(onClick = onOwnMemory) { Icon(AppIcons.Close, "Сохранять в память приложения") }
                else Icon(AppIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SettingRow(AppIcons.Delete, "Удалить все загрузки", null,
                Modifier.clickable(enabled = canClearDownloads, role = Role.Button, onClick = onClearDownloads),
                enabled = canClearDownloads)
        }

        SettingsSection("VK")
        SettingsGroup {
            SettingRow(
                AppIcons.MusicNote,
                "Показывать плейлисты",
                "Плейлисты аккаунта над треками «Моей музыки»",
                Modifier.toggleable(vkPlaylists, role = Role.Switch, onValueChange = onVkPlaylists),
            ) { Switch(vkPlaylists, null) }
            SettingRow(AppIcons.Refresh, "Сбросить кэш списков",
                if (modules.any { it.enabled }) "Списки всех сервисов загрузятся заново" else "«Моя музыка» и чарт заново загрузятся из VK",
                Modifier.clickable(enabled = canClearCache, role = Role.Button, onClick = onClearCache), enabled = canClearCache)
            SettingRow(AppIcons.Logout, "Выйти из аккаунта VK", null,
                Modifier.clickable(enabled = canSignOut, role = Role.Button, onClick = onSignOut), enabled = canSignOut)
        }

        for (module in modules) {
            SettingsSection(module.service.title)
            SettingsGroup {
                SettingRow(
                    AppIcons.MusicNote,
                    module.service.title,
                    when (module.service) {
                        MusicService.YOUTUBE -> "Поиск, подборки и плейлисты YouTube. Без VPN."
                        else -> "Поиск, Моя волна, «Мне нравится» и плейлисты рядом с VK"
                    },
                    Modifier.toggleable(module.enabled, role = Role.Switch, onValueChange = module.onEnabled),
                ) { Switch(module.enabled, null) }
                if (module.enabled && module.service == MusicService.YOUTUBE) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    val status = androidx.compose.runtime.remember {
                        androidx.compose.runtime.mutableStateOf(
                            local.vkprototype.ytmusic.ByeDpiConfigs.downloadedCount(context).let {
                                if (it == 0) "Конфигурации не загружены" else "Загружено: $it вариантов"
                            }
                        )
                    }
                    SettingRow(AppIcons.Refresh, "Обновить конфигурации YouTube", status.value,
                        Modifier.clickable(enabled = status.value != "Обновление…", role = Role.Button) {
                            status.value = "Обновление…"
                            scope.launch {
                                status.value = try { "Обновлено: "+local.vkprototype.ytmusic.ByeDpiConfigs.refresh(context)+" вариантов" }
                                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {
                                    if (local.vkprototype.ytmusic.ByeDpiConfigs.downloadedCount(context) == 0) "Не удалось загрузить конфигурации. Попробуйте через Wi-Fi"
                                    else "Не удалось обновить, прежние настройки сохранены"
                                }
                            }
                        })
                }
                if (module.enabled) {
                    // The account line is the sign-out button once signed in.
                    SettingRow(
                        if (module.account != null) AppIcons.Logout else AppIcons.FavoriteBorder,
                        if (module.account != null) "Выйти из ${module.service.of}" else "Войти в ${module.service.to}",
                        module.account ?: if (module.service == MusicService.YANDEX) "Для прослушивания нужна подписка Плюс"
                            else "Без входа нет «Мне нравится» и плейлистов",
                        Modifier.clickable(role = Role.Button, onClick = module.onAccount),
                    )
                }
            }
        }

        SettingsSection("О приложении")
        SettingsGroup {
            SettingRow(
                AppIcons.Downloading,
                "Автообновление",
                "Новая версия скачивается сама при входе в приложение и предлагается к установке",
                Modifier.toggleable(autoUpdate, role = Role.Switch, onValueChange = onAutoUpdate),
            ) { Switch(autoUpdate, null) }
            SettingRow(AppIcons.Update, updateLabel, "Версия ${BuildConfig.VERSION_NAME}",
                Modifier.clickable(enabled = updateEnabled, role = Role.Button, onClick = onUpdate), enabled = updateEnabled)
        }
    }
}

/** The look of the app: its theme, light or dark colors and the accent color. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun AppearanceScreen(
    style: AppStyle,
    onStyle: (AppStyle) -> Unit,
    theme: String,
    onTheme: (String) -> Unit,
    accent: Accent,
    onAccent: (Accent) -> Unit,
    hideTabLabels: Boolean,
    onHideTabLabels: (Boolean) -> Unit,
) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val tabs = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(barsPadding(bottom = 16.dp))) {
        SettingsSection("Тема")
        GlassTabs(AppStyle.entries.map { it.title }, style.ordinal, { onStyle(AppStyle.entries[it]) }, tabs)
        SettingsSection("Цветовая схема")
        GlassTabs(THEMES, THEMES.indexOf(theme).coerceAtLeast(0), { onTheme(THEMES[it]) }, tabs)
        SettingsSection("Акцентный цвет")
        FlowRow(
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Accent.entries.forEach { option ->
                val color = if (dark) option.dark else option.light
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(color)
                        .selectable(option == accent, role = Role.RadioButton) { onAccent(option) }
                        .semantics { contentDescription = option.title },
                    contentAlignment = Alignment.Center,
                ) {
                    if (option == accent) Icon(AppIcons.Check, null, tint = if (color.luminance() > 0.36f) Color.Black else Color.White)
                }
            }
        }
        Text(accent.title, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        SettingsSection("Меню")
        SettingsGroup {
            SettingRow(
                AppIcons.Home,
                "Скрывать подписи",
                "На вкладках внизу останутся только значки",
                Modifier.toggleable(hideTabLabels, role = Role.Switch, onValueChange = onHideTabLabels),
            ) { Switch(hideTabLabels, null) }
        }
    }
}

@Composable
private fun SettingsSection(title: String) {
    Text(title, Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

/** The rows of a section; the glass style sets them on a pane of glass. */
@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    if (LocalGlass.current) {
        Glass(Modifier.padding(horizontal = 12.dp).fillMaxWidth(), MaterialTheme.shapes.extraLarge) { Column(content = content) }
    } else {
        Column(content = content)
    }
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
