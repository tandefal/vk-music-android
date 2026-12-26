package local.vkprototype.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.nameFits
import local.vkprototype.vkweb.ListHead
import local.vkprototype.vkweb.MusicCard
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.VkWebSession

/** A page over the tabs: a list of [service], and what the card or the menu item that opened it says of the list. */
internal data class MusicPage(
    val service: MusicService, val list: MusicListKey, val title: String, val note: String = "", val cover: String? = null,
)

/** The pages as plain text: the next version of the app may be the one to read them, and a saved class could stop it. */
internal val pagesSaver: Saver<List<MusicPage>, Any> = listSaver(
    save = { pages -> pages.flatMap { listOf(it.service.name, it.list.source.name, it.list.query, it.title, it.note, it.cover.orEmpty()) } },
    restore = { saved ->
        saved.chunked(6).mapNotNull { text ->
            runCatching {
                MusicPage(MusicService.valueOf(text[0]), MusicListKey(MusicSource.valueOf(text[1]), text[2]), text[3], text[4], text[5].ifEmpty { null })
            }.getOrNull()
        }
    },
)

/** What a page is. A playlist of a person opens like an album; VK keeps the albums of artists with owners of their own. */
internal fun pageKind(list: MusicListKey): String = when (list.source) {
    MusicSource.ARTIST -> "Исполнитель"
    MusicSource.ALBUM -> if ('_' !in list.query || list.query.startsWith("-2000")) "Альбом" else "Плейлист"
    MusicSource.PERSON -> "Музыка"
    else -> if (list.query.isEmpty()) "Друзья" else "Люди VK"
}

/** The list a track plays from, as the full player names it. */
internal fun playsFrom(list: MusicListKey, title: String?): String = pageKind(list).let { kind ->
    if (title == null) kind else if (list.source == MusicSource.PERSON) "$kind: $title" else "$kind «$title»"
}

/** The picture and the name of what a page shows. */
@Composable
private fun PageHead(page: MusicPage, head: ListHead?) {
    val album = page.list.source == MusicSource.ALBUM
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(head?.cover ?: page.cover, null, Modifier.size(96.dp), if (album) 14.dp else 48.dp, maxSize = 256,
            icon = if (album) AppIcons.MusicNote else AppIcons.Person)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(head?.title ?: page.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            // The card of an artist says «Исполнитель», which the header over the page has said already.
            if (page.note.isNotEmpty() && page.note != pageKind(page.list)) {
                Text(page.note, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** What stands over the rows of a list: the head of its page and the cards it brings. Null when there is neither. */
internal fun listTop(page: MusicPage?, head: ListHead?, onOpen: (MusicCard) -> Unit): (@Composable () -> Unit)? {
    val cards = head?.cards.orEmpty()
    return if (page == null && cards.isEmpty()) null else ({
        Column {
            if (page != null) PageHead(page, head)
            if (cards.isNotEmpty()) MusicCards(cards, onOpen)
        }
    })
}

/** While a page has no list to show, its head stands over the reason. */
@Composable
internal fun PageFrame(page: MusicPage?, content: @Composable () -> Unit) {
    if (page == null) content()
    else Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) { PageHead(page, null) }
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable
private fun MusicCards(cards: List<MusicCard>, onOpen: (MusicCard) -> Unit) {
    LazyRow(
        // The row runs to the edges of the screen, past the margins of the list it stands in.
        Modifier.layout { measurable, constraints ->
            val margin = 12.dp.roundToPx()
            val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + 2 * margin))
            layout(constraints.maxWidth, placeable.height) { placeable.place(-margin, 0) }
        },
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(cards) { card ->
            val artist = card.list?.source == MusicSource.ARTIST
            PlaylistCard(card.title, card.note, null, { onOpen(card) }) { corner ->
                Artwork(card.cover, null, Modifier.fillMaxSize(), if (artist) 48.dp else corner, maxSize = 256,
                    icon = if (artist) AppIcons.Person else AppIcons.MusicNote)
            }
        }
    }
}

/** The field of the search and of the people of VK: a pane of glass with the keyboard's Search. */
@Composable
internal fun SearchField(
    text: String, onText: (String) -> Unit, placeholder: String, clearable: Boolean, onClear: () -> Unit, onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Glass(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        TextField(
            text, { onText(it.take(160)) },
            modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = {
                IconButton(onClick = onSearch, enabled = text.isNotBlank()) { Icon(AppIcons.Search, "Найти") }
            },
            trailingIcon = {
                if (clearable) IconButton(onClick = onClear) { Icon(AppIcons.Close, "Очистить") }
            },
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        )
    }
}

/**
 * The friends on VK, narrowed down by what is typed. [asked] is what the user has looked for among all people of VK, whose
 * list then takes the place of the friends until the text changes.
 */
@Composable
internal fun PeopleScreen(session: VkWebSession, asked: String, onAsk: (String) -> Unit, onRetry: () -> Unit, onOpen: (MusicCard) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    fun search() {
        if (text.isBlank()) return
        focus.clearFocus()
        onAsk(text.trim())
    }
    val people = session.listSnapshot(MusicSource.PEOPLE, asked)?.head?.cards
    val shown = remember(people, asked, text) { if (asked.isEmpty()) people?.filter { nameFits(text, it.title) } else people }
    Column(Modifier.fillMaxSize()) {
        SearchField(text, { text = it; if (asked.isNotEmpty()) onAsk("") }, "Имя или ссылка на страницу", clearable = text.isNotEmpty(),
            onClear = { text = ""; onAsk("") }, onSearch = { search() })
        // Also over a list of friends that does not load.
        if (asked.isEmpty() && text.isNotBlank()) {
            PersonRow("Искать «${text.trim()}» среди всех", "", onClick = { search() }, Modifier.padding(horizontal = 12.dp)) {
                Icon(AppIcons.Search, null, Modifier.padding(16.dp).size(24.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        when {
            shown != null && shown.isNotEmpty() -> LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding()) {
                items(shown) { card ->
                    PersonRow(card.title, card.note, onClick = if (card.list != null) ({ onOpen(card) }) else null) {
                        Artwork(card.cover, null, Modifier.size(56.dp), 28.dp, icon = AppIcons.Person)
                    }
                }
            }
            shown != null -> StateMessage(AppIcons.SearchOff, when {
                asked.isNotEmpty() -> "Никого не нашли"
                people.isNullOrEmpty() -> "Друзей пока нет"
                else -> "Среди друзей никого не нашли"
            }, if (asked.isNotEmpty()) "Проверьте имя или ссылку" else "Поищите по имени или ссылке среди всех")
            session.isLoadingList(MusicSource.PEOPLE, asked) -> SkeletonList()
            else -> {
                val failure = session.listFailure(MusicSource.PEOPLE, asked)
                StateMessage(AppIcons.CloudOff, failure?.title ?: "Не удалось получить список VK", failure?.hint ?: "Проверьте подключение к интернету") {
                    OutlinedButton(onClick = onRetry) { Text("Повторить") }
                }
            }
        }
    }
}

/** A row of the people; without [onClick] it is dimmed, as there is nothing to open. */
@Composable
private fun PersonRow(name: String, note: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier, picture: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .clickable(enabled = onClick != null, role = Role.Button) { onClick?.invoke() }
            .alpha(if (onClick != null) 1f else 0.5f).heightIn(min = 72.dp).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        picture()
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (note.isNotEmpty()) {
                Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
