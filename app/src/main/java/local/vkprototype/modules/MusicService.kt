package local.vkprototype.modules

import local.vkprototype.vkweb.MusicRow
import java.io.IOException

/**
 * Where music comes from. [prefix] starts the keys of its tracks; the keys of VK are "owner_id" and have none.
 * [tab] is the short name for the tabs, [mix] the endless mix of the main screen, [to] and [of] the title after «в» and «из».
 */
internal enum class MusicService(
    val title: String, val tab: String, val mix: String, val prefix: String, val to: String = title, val of: String = title,
) {
    VK("VK", "VK", "VK Микс", ""),
    YANDEX("Яндекс Музыка", "Яндекс", "Моя волна", "ym:", "Яндекс Музыку", "Яндекс Музыки"),
    YOUTUBE("YouTube Music", "YouTube", "YouTube Микс", "yt:");

    /** What to check when the service does not answer. */
    val unreachable: String get() = if (this == YOUTUBE) "Проверьте интернет и VPN: в России YouTube открывается только через VPN"
        else "Проверьте подключение к интернету"
}

/** The empty prefix of VK fits every key, so the last match is the service of the track. */
internal fun serviceOf(key: String): MusicService = MusicService.entries.last { key.startsWith(it.prefix) }

internal val MusicRow.service: MusicService get() = serviceOf(key)

/** The id of the track inside its service. */
internal val MusicRow.serviceId: String get() = key.removePrefix(service.prefix)

/** The service refuses for a reason that is not in the track or the connection; the message tells the user what to do. */
internal open class ServiceRefusal(message: String) : IOException(message)

/** The service wants its account: there is none yet, or it no longer takes the stored sign-in. */
internal open class ServiceLoginRequired(service: MusicService) : ServiceRefusal("Войдите в ${service.to}")
