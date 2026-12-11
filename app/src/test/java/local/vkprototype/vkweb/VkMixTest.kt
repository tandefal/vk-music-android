package local.vkprototype.vkweb

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VkMixTest {
    private val settings = parseMixSettings(JSONObject("""
        {"settings":{"title":"Настроить VK Микс","multi_select":true,"mix_categories":[
          {"id":"mood","title":"Настроение","options":[
            {"id":"happy","title":"Радостно","selected":false},{"id":"calm","title":"Спокойно","selected":true},
            {"id":"bad id","title":"Пробел в id","selected":false},{"id":"happy","title":"Повтор","selected":false}]},
          {"id":"language","title":"Язык","options":[{"id":"russian","title":"Русский","selected":false}]},
          {"id":"empty","title":"Без вариантов","options":[]}]}}
    """.trimIndent()))

    @Test fun readsCategoriesAndDropsBrokenOptions() {
        assertEquals("Настроить VK Микс", settings.title)
        assertTrue(settings.multiSelect)
        assertEquals(listOf("mood", "language"), settings.categories.map { it.id })
        assertEquals(listOf("happy", "calm"), settings.categories[0].options.map { it.id })
        assertEquals(MixSettings("", emptyList(), false), parseMixSettings(JSONArray()))
    }

    @Test fun keepsOneOptionPerCategoryOrOneInAll() {
        val both = settings.toggle(settings.toggle(emptyMap(), "mood", "happy"), "language", "russian")
        assertEquals(mapOf("mood" to listOf("happy"), "language" to listOf("russian")), both)
        assertEquals(mapOf("mood" to listOf("calm"), "language" to listOf("russian")), settings.toggle(both, "mood", "calm"))
        assertEquals(mapOf("language" to listOf("russian")), settings.toggle(both, "mood", "happy"))
        val single = settings.copy(multiSelect = false)
        assertEquals(mapOf("language" to listOf("russian")), single.toggle(mapOf("mood" to listOf("happy")), "language", "russian"))
    }

    @Test fun storesChoiceAsVkOptionsAndReadsItBack() {
        val choice = mapOf("mood" to listOf("happy"), "language" to listOf("russian"))
        val options = mixOptions(choice, 42)
        val json = JSONObject(options)
        assertEquals(42L, json.getLong("id"))
        assertEquals("happy", json.getJSONArray("mood").getString(0))
        assertEquals(choice, settings.selection(options))
        assertEquals("Радостно · Русский", settings.label(choice))
        assertEquals("", mixOptions(mapOf("mood" to emptyList()), 42))
    }

    @Test fun startsFromVkMarksAndKeepsAReset() {
        assertEquals(mapOf("mood" to listOf("calm")), settings.selection(null))
        assertEquals(emptyMap<String, List<String>>(), settings.selection(""))
        assertEquals(mapOf("language" to listOf("russian")),
            settings.selection("""{"id":1,"mood":["gone"],"language":["russian"]}"""))
    }
}
