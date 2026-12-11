package local.vkprototype.vkweb

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class MixOption(val id: String, val title: String, val selected: Boolean)
internal data class MixCategory(val id: String, val title: String, val options: List<MixOption>)
internal data class MixSettings(val title: String, val categories: List<MixCategory>, val multiSelect: Boolean)

/** Category id to the chosen option ids, the shape `audio.getStreamMixAudios` takes as `options`. */
internal typealias MixSelection = Map<String, List<String>>

private val mixId = Regex("[A-Za-z0-9_-]{1,64}")

/** Reads `audio.getStreamMixSettings`, which answers with an empty array when the mix has nothing to tune. */
internal fun parseMixSettings(response: Any?): MixSettings {
    val settings = (response as? JSONObject)?.optJSONObject("settings") ?: return MixSettings("", emptyList(), false)
    val categories = settings.optJSONArray("mix_categories") ?: JSONArray()
    return MixSettings(
        settings.optString("title").trim().take(100),
        (0 until categories.length().coerceAtMost(20)).mapNotNull { index ->
            val category = categories.optJSONObject(index) ?: return@mapNotNull null
            val options = category.optJSONArray("options") ?: return@mapNotNull null
            MixCategory(category.optString("id"), category.optString("title").trim().take(100),
                (0 until options.length().coerceAtMost(50)).mapNotNull { i ->
                    options.optJSONObject(i)?.let {
                        MixOption(it.optString("id"), it.optString("title").trim().take(100), it.optBoolean("selected"))
                    }
                }.filter { it.id.matches(mixId) && it.title.isNotEmpty() }.distinctBy { it.id })
        }.filter { it.id.matches(mixId) && it.title.isNotEmpty() && it.options.isNotEmpty() }.distinctBy { it.id },
        settings.optBoolean("multi_select"),
    )
}

/** VK takes one option per category, and only one option in all unless the settings allow several categories. */
internal fun MixSettings.toggle(selection: MixSelection, category: String, option: String): MixSelection {
    val kept = if (multiSelect) selection - category else emptyMap()
    return if (selection[category]?.contains(option) == true) kept else kept + (category to listOf(option))
}

/** The stored choice, or VK's own marks before the first one. Options VK no longer offers are dropped. */
internal fun MixSettings.selection(options: String?): MixSelection {
    val stored = options?.let(::parseMixOptions)
    return categories.mapNotNull { category ->
        val chosen = category.options.filter { option ->
            if (stored != null) stored[category.id]?.contains(option.id) == true else option.selected
        }
        chosen.firstOrNull()?.let { category.id to listOf(it.id) }
    }.toMap()
}

internal fun MixSettings.label(selection: MixSelection): String = categories.flatMap { category ->
    category.options.filter { selection[category.id]?.contains(it.id) == true }.map { it.title }
}.joinToString(" · ")

/** VK's own dialog sends a choice with a fresh numeric id. Without a choice the mix gets no `options` at all. */
internal fun mixOptions(selection: MixSelection, id: Long): String {
    val chosen = selection.filterValues { it.isNotEmpty() }
    if (chosen.isEmpty()) return ""
    return JSONObject().apply {
        put("id", id)
        chosen.forEach { (category, options) -> put(category, JSONArray(options)) }
    }.toString()
}

private fun parseMixOptions(options: String): MixSelection = try {
    val json = JSONObject(options)
    json.keys().asSequence().filter { it != "id" }.associateWith { key ->
        json.optJSONArray(key)?.let { values -> List(values.length()) { values.optString(it) } }.orEmpty()
    }
} catch (_: JSONException) {
    emptyMap()
}
