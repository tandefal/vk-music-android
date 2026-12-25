package local.vkprototype.modules

import local.vkprototype.vkweb.MusicRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginalsTest {
    private val base = parseOriginals("""{"sources":[{
        "tracks":{
            "11":{"title":"Кокаин","__fckCensor":{"lyrics":"s3.spb.sprinthost.ru/b/lyrics/11.lrc?v=5"}},
            "600000001000001":{"title":"Удалённая","artists":[{"id":1,"name":"FACE"}]}
        },
        "tracksStorages":[
            {"urlTemplate":"s3.spb.sprinthost.ru/b/tracks/%%",
             "trackIds":[11,{"id":12,"durationMs":200000,"v":1796836772},{"id":13,"durationMs":90000},14,{"id":600000001000001,"durationMs":100500}]},
            {"urlTemplate":"https://evil.example/%%","trackIds":[15]}
        ]}]}""", """
        | | Название | Исполнители |
        |  | Без ссылки |  |
        | <img src="https://avatars.yandex.net/1/200x200"> | [Кокаин](https://music.yandex.ru/track/11) | [Не будите спящих](https://music.yandex.ru/artist/1) |
        | <img src="https://avatars.yandex.net/1/200x200"> | [Море (feat. ATL &amp; Ёж)](https://music.yandex.ru/track/12) | [MAYOT](https://music.yandex.ru/artist/2), [Слава \[КПСС\]](https://music.yandex.ru/artist/3) |
        |  | [Море](https://music.yandex.ru/track/13) | [MAYOT](https://music.yandex.ru/artist/2) |
        |  | [Slip &amp; Slide \*](https://music.yandex.ru/track/14) | [Miyagi &amp; Эндшпиль](https://music.yandex.ru/artist/4) |
        |  | [Чужая](https://music.yandex.ru/track/15) | [MAYOT](https://music.yandex.ru/artist/2) |
    """.trimIndent())
        // Yandex Music has the 11 cut to a minute.
        .measured(mapOf("11" to 60_000L, "14" to 180_000L))

    private fun vk(title: String, artist: String, seconds: Long?) =
        base.find(MusicRow("-1_2", 0, title, artist, "", durationMs = seconds?.times(1_000)))?.id

    @Test fun findsATrackOfYandexByItsId() {
        val original = base.yandex("12")!!
        assertEquals("https://s3.spb.sprinthost.ru/b/tracks/12?v=1796836772", original.audio.toString())
        assertEquals(200_000L, original.durationMs)
        assertEquals("https://s3.spb.sprinthost.ru/b/tracks/11", base.yandex("11")!!.audio.toString())
        assertEquals("https://s3.spb.sprinthost.ru/b/lyrics/11.lrc?v=5", base.yandex("11")!!.words.toString())
        assertEquals("Кокаин", base.yandex("11")!!.title)
        assertNull(base.yandex("99"))
    }

    @Test fun takesNoFileFromAnUnknownHost() {
        assertNull(base.yandex("15"))
        assertEquals(5, base.size)
    }

    @Test fun findsATrackOfVkByArtistAndTitle() {
        assertEquals("13", vk("МОРЕ", "Mayot", 90))
        assertEquals("14", vk("Slip & Slide (prod. by Someone)", "MiyaGi & Эндшпиль, Рем Дигга", 180))
        assertEquals("14", vk("Slip & Slide", "Someone feat. Miyagi", 180))
        assertEquals("600000001000001", vk("Удаленная", "Face", 100))
        assertNull(vk("Море", "Другой исполнитель", 90))
        assertNull(vk("Море (Remix)", "MAYOT", 90))
        assertNull(vk("", "", 90))
    }

    @Test fun theLengthTellsRecordingsWithOneNameApart() {
        assertEquals("12", vk("Море", "MAYOT", 201))
        assertEquals("12", vk("Море", "Слава КПСС, MAYOT", 198))
        // As long as neither of the two: a concert or a remix that VK does not name so.
        assertNull(vk("Море", "MAYOT", 170))
        assertEquals("11", vk("Кокаин", "Не будите спящих", 61))
        assertNull(vk("Кокаин", "Не будите спящих", 200))
        assertNull(vk("Кокаин", "Не будите спящих", null))
    }

    @Test fun readsTheLengthOfAFileOnlyWhenItsNameIsInTheBase() {
        val other = MusicRow("-1_2", 0, "Нет в базе", "MAYOT", "")
        assertFalse(base.mayHave(other))
        assertNull(base.find(other) { throw AssertionError("The file was read") })
        val sea = other.copy(title = "Море")
        assertTrue(base.mayHave(sea))
        assertEquals("13", base.find(sea) { 90_000 }?.id)
        // A track of Yandex needs no length at all.
        assertEquals("12", base.find(MusicRow("ym:12", 0, "", "", "")) { throw AssertionError("The file was read") }?.id)
        assertNull(base.find(MusicRow("yt:12", 0, "Море", "MAYOT", "", durationMs = 90_000)))
    }

    @Test fun asksYandexOnlyForLengthsItCanTell() {
        // Not for the ones known already and not for the base's own number.
        assertEquals(listOf("12", "13"), base.unmeasured.sorted())
    }
}
