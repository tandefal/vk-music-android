package local.vkprototype.modules

import local.vkprototype.vkweb.MusicArtist
import local.vkprototype.vkweb.MusicCard
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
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
        assertEquals("Кокаин", base.names("11")!!.title)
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

    // What the base had on 2026-12-26 of an artist with nothing left at Yandex Music (FACE), and of one with a part left (DK).
    private val removed = parseOriginals("""{"sources":[{
        "tracks":{
            "600000001000000":{"artists":[{"id":4865954,"name":"GONE.Fludd"},{"id":5278742,"name":"M00NCHILD"}],"title":"Уле=Еле"},
            "600000001000047":{"__fckCensor":{"lyrics":"s3.spb.sprinthost.ru/b/lyrics/600000001000047.lrc?v=1"},"artists":[{"id":5330511,"name":"FACE"}],"title":"РЫТЬ"},
            "600000001000085":{"artists":[{"id":5330511,"name":"FACE"}],"title":"Forever Young"},
            "600000001000087":{"artists":[{"id":"5330511","name":"FACE"}],"title":"Гоша рубчинский"},
            "600000001000093":{"artists":[{"id":5330511,"name":"FACE"}],"title":"БУРГЕР"},
            "600000001000099":{"artists":[{"id":5330511,"name":"FACE"}],"title":"Без файла"},
            "600000001000195":{"artists":[{"id":5934411,"name":"DK"}],"title":"Буду"},
            "110945089":{"artists":[{"id":5934411,"name":"DK"}]},
            "142464338":{"artists":[{"id":5934411,"name":"DK"}],"title":"Под чужим именем"}
        },
        "albums":{
            "2000000008":{"artists":[{"id":5330511,"name":"FACE"}],"coverUri":"s3.spb.sprinthost.ru/b/covers/2000000008.jpg","releaseDate":"2016-03-07T00:00:00+03:00","title":"VLONE","volumes":[[{"id":"600000001000085"}]]},
            "2000000012":{"artists":[{"id":"5330511","name":"FACE"}],"coverUri":"s3.spb.sprinthost.ru/b/covers/2000000012.jpg","releaseDate":"2017-06-07T00:00:00+03:00","title":"БУРГЕР","volumes":[[{"id":"600000001000093"}]]},
            "11856084":{"volumes":[[{"id":"70281650"},{"id":"600000001000195"}],[{"id":"69984549"}]]},
            "28396377":{"coverUri":"avatars.yandex.net/get-music-content/16406615/5c99d5c5.a.28396377-2/%%","volumes":[[{"id":"1"}]]},
            "31515159":{"artists":[{"id":7081546,"name":"zavet"}],"coverUri":"t2.genius.com/unsafe/%%/https%3A%2F%2Fimages.genius.com%2Fbb.png","title":"Атана"}
        },
        "artists":{"5330511":{"__fckCensor":{"popular":["600000001000087","600000001000047","110945089"]}}},
        "tracksStorages":[{"urlTemplate":"s3.spb.sprinthost.ru/b/tracks/%%","trackIds":[{"id":600000001000000,"durationMs":150000},{"id":600000001000047,"durationMs":141949},
            {"id":600000001000085,"durationMs":120000},{"id":600000001000087,"durationMs":168072},{"id":600000001000093,"durationMs":130000},{"id":600000001000195,"durationMs":61000}]}]}]}""", "")

    @Test fun aRemovedTrackIsARowOfYandexMusic() {
        assertEquals(MusicRow("ym:600000001000093", 0, "БУРГЕР", "FACE", "2:10", cover = "https://s3.spb.sprinthost.ru/b/covers/2000000012.jpg",
            durationMs = 130_000, artists = listOf(MusicArtist("5330511", "FACE"))), removed.removed("600000001000093"))
        val row = removed.removed("600000001000047")!!
        assertTrue(row.removed)
        assertEquals(MusicService.YANDEX, row.service)
        // It plays and shows its words like any original.
        assertEquals("https://s3.spb.sprinthost.ru/b/tracks/600000001000047", removed.find(row)?.audio.toString())
        assertEquals("https://s3.spb.sprinthost.ru/b/lyrics/600000001000047.lrc?v=1", removed.find(row)?.words.toString())
        assertEquals("GONE.Fludd, M00NCHILD", removed.removed("600000001000000")?.artist)
        assertNull(removed.removed("600000001000099"))
        assertNull(removed.removed("110945089"))
    }

    @Test fun onlyTheNumbersOfTheBaseAreRemovedTracks() {
        assertTrue(isRemoved("600000001000001"))
        assertFalse(isRemoved("110945089"))
        // A track a user has uploaded to Yandex Music.
        assertFalse(isRemoved("6a1b2c3d-0000-4000-8000-1234567890ab"))
        assertFalse(MusicRow("-600000001000001_600000001000001", 0, "", "", "").removed)
        assertFalse(MusicRow("yt:600000001000001", 0, "", "", "").removed)
    }

    @Test fun anArtistHasThePopularTracksFirstAndTheNewestAlbumFirst() {
        assertEquals(listOf("600000001000087", "600000001000047", "600000001000085", "600000001000093"), removed.tracksOf("5330511", emptyList()))
        // With those Yandex Music has under other names, also without a file in the base; what it lists itself keeps its place.
        assertEquals(listOf("142464338", "600000001000195", "7", "110945089"), removed.tracksOf("5934411", listOf("7", "110945089")))
        assertEquals(listOf("7"), removed.tracksOf("1", listOf("7")))
        assertEquals(listOf("БУРГЕР", "VLONE"), removed.albumsOf("5330511").map { it.title })
        // An album without a name in the base is still at Yandex Music, which tells the rest.
        assertEquals(emptyList<OriginalAlbum>(), removed.albumsOf("5934411"))
        assertEquals(listOf("70281650", "600000001000195", "69984549"), removed.album("11856084")?.tracks)
        assertNull(removed.album("1"))
    }

    @Test fun aRemovedTrackStandsInsteadOfItsCopyUploadedAgain() {
        fun named(id: String, title: String?, artist: Int = 7) = "\"$id\":{\"artists\":[{\"id\":$artist,\"name\":\"A\"}]" + (title?.let { ",\"title\":\"$it\"" } ?: "") + "}"
        val base = parseOriginals("""{"sources":[{"tracks":{${named("600000001000045", "лиза, настя")},${named("600000001000046", "Лиза (Настя)")},
            ${named("142464338", "Лиза, Настя")},${named("142464339", null)},${named("142464340", "Другая")},${named("142464341", "лиза, настя", artist = 8)}},
            "tracksStorages":[{"urlTemplate":"s3.spb.sprinthost.ru/b/%%","trackIds":[600000001000045,600000001000046]}]}]}""", "")
        // Two removed ones may be two versions, one without a title may be anything, and the same title of another artist is another song.
        assertEquals(listOf("142464339", "142464340", "600000001000045", "600000001000046"), base.tracksOf("7", emptyList()))
        assertEquals(listOf("142464341"), base.tracksOf("8", emptyList()))
        // Also when Yandex Music lists the copy itself; a track the base knows nothing of stays.
        assertEquals(listOf("142464340", "600000001000045", "600000001000046", "5", "142464339"), base.tracksOf("7", listOf("142464338", "5", "142464339")))
    }

    @Test fun takesCoversFromTheBaseAndFromYandexMusicAlone() {
        assertEquals("https://s3.spb.sprinthost.ru/b/covers/2000000008.jpg", removed.album("2000000008")?.cover)
        assertEquals("https://avatars.yandex.net/get-music-content/16406615/5c99d5c5.a.28396377-2/400x400", removed.album("28396377")?.cover)
        assertNull(removed.album("31515159")?.cover)
    }

    @Test fun aSearchFindsRemovedTracksByTitleBeforeThoseOfTheArtist() {
        fun found(text: String) = removed.search(text).let { (titled, ofArtist) -> titled.map { it.title } to ofArtist.map { it.title } }
        assertEquals(listOf("БУРГЕР") to emptyList<String>(), found("бургер"))
        assertEquals(listOf("БУРГЕР") to emptyList<String>(), found("Face — Бург"))
        assertEquals(listOf("Forever Young") to emptyList<String>(), found("forever"))
        assertEquals(emptyList<String>() to listOf("РЫТЬ", "Forever Young", "Гоша рубчинский", "БУРГЕР"), found("face"))
        assertEquals(emptyList<String>() to listOf("Уле=Еле"), found("gone fludd"))
        assertEquals(emptyList<String>() to listOf("Уле=Еле"), found("gonefludd"))
        assertEquals(listOf("Уле=Еле") to emptyList<String>(), found("уле еле"))
        // From the beginning of a word, and never by one letter.
        for (text in listOf("ургер", "ever", "f", "Б", "!", "", "бургер кинг")) assertEquals(text, emptyList<String>() to emptyList<String>(), found(text))
    }

    @Test fun aSearchNamesTheArtistsOfRemovedTracks() {
        assertEquals(listOf(MusicCard(MusicListKey(MusicSource.ARTIST, "5330511"), "FACE", "Исполнитель", "https://s3.spb.sprinthost.ru/b/covers/2000000012.jpg")),
            removed.artists("Face"))
        assertEquals(listOf("M00NCHILD"), removed.artists("m00n").map { it.title })
        assertEquals(emptyList<MusicCard>(), removed.artists("бургер") + removed.artists("d") + removed.artists("dkk"))
    }

    @Test fun aTypedTextFitsTheBeginningsOfTheWordsOfAName() {
        for (text in listOf("иван", "пет ив", "Петров, Иван", "")) assertTrue(text, nameFits(text, "Иван Петров"))
        for (text in listOf("ван", "иван сидоров", "петрова")) assertFalse(text, nameFits(text, "Иван Петров"))
        assertTrue(nameFits("семен", "Семён Орлов"))
    }

    @Test fun asksYandexOnlyForLengthsItCanTell() {
        // Not for the ones known already and not for the base's own number.
        assertEquals(listOf("12", "13"), base.unmeasured.sorted())
    }
}
