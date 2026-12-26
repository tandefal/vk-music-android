//! «Без цензуры»: the uncensored recordings of the open base F_ckCensor for the tracks of VK and Yandex Music, and the music
//! Yandex has removed. The matching is that of `Originals.kt`.

use crate::audio::Link;
use crate::lyrics::{self, Lyrics};
use crate::model::*;
use crate::{net, re, yandex};
use reqwest::{Client, Url};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, RwLock};
use std::time::Duration;

const HOSTS: &[&str] = &["s3.spb.sprinthost.ru", "raw.githubusercontent.com"];
/// The first opens in Russia without a VPN; the base is made on the second.
const MIRRORS: [&str; 2] =
    ["https://s3.spb.sprinthost.ru/s3-1030490/", "https://raw.githubusercontent.com/fcensor-data/FkCensorData/refs/heads/main/"];
const AGENT: &str = "MusicHub";
const DAY: Duration = Duration::from_secs(24 * 60 * 60);

pub struct Original {
    audio: Url,
    duration: Option<u64>,
    words: Option<Url>,
}

/// The true title and artists of a track, where the base tells them: Yandex may have changed the title, and somebody may have
/// uploaded the track again under other names. The base has no recording of some of these.
pub struct Name {
    pub title: Option<String>,
    pub artists: Vec<Artist>,
}

/// Ids are those of Yandex Music; `lengths` tells how long Yandex has the censored version.
#[derive(Default)]
pub struct Base {
    by_id: HashMap<String, Original>,
    by_title: HashMap<String, Vec<(HashSet<String>, String)>>,
    lengths: HashMap<String, u64>,
    names: HashMap<String, Name>,
    /// The tracks Yandex has removed, as rows like any other.
    removed: BTreeMap<String, Track>,
    albums: BTreeMap<String, Album>,
    /// The place of a track among the popular ones of its artist.
    popular: HashMap<String, usize>,
}

/// An album as it came out. Yandex may have lost some of its tracks or all of it, changed the title, or have it only under the
/// name of somebody who has uploaded it again.
pub struct Album {
    pub title: Option<String>,
    pub cover: Option<String>,
    pub tracks: Vec<String>,
    artists: Vec<String>,
    /// «2019-02-01T00:00:00+03:00»
    date: String,
}

impl Album {
    /// Whether Yandex has nothing of it, so there is nothing to ask there.
    pub fn is_gone(&self) -> bool {
        self.title.is_some() && !self.tracks.is_empty() && self.tracks.iter().all(|id| is_removed(id))
    }
}

/// The base numbers the tracks Yandex has removed by itself, with 15 digits. Yandex refuses a whole request for one such id.
pub fn is_removed(id: &str) -> bool {
    id.len() > 12 && id.bytes().all(|digit| digit.is_ascii_digit())
}

/// What the base adds to a search: tracks the text names, those it names only by the artist, and the artists.
#[derive(Default)]
pub struct Found {
    pub tracks: Vec<Track>,
    pub others: Vec<Track>,
    pub artists: Vec<Card>,
}

impl Base {
    pub fn yandex(&self, id: &str) -> Option<&Original> {
        self.by_id.get(id)
    }

    pub fn name(&self, id: &str) -> Option<&Name> {
        self.names.get(id)
    }

    pub fn removed(&self, id: &str) -> Option<&Track> {
        self.removed.get(id)
    }

    pub fn album(&self, id: &str) -> Option<&Album> {
        self.albums.get(id)
    }

    /// The removed tracks that `fit`, the popular ones first.
    fn pick(&self, fit: impl Fn(&Track) -> bool) -> Vec<Track> {
        let mut found: Vec<_> = self.removed.values().filter(|track| fit(track)).cloned().collect();
        found.sort_by_key(|track| self.popular.get(track.id()).copied().unwrap_or(usize::MAX));
        found
    }

    /// The ids of the tracks of an artist, for whom Yandex gives those `listed`. Before them go the tracks only the base names, the
    /// popular ones first: Yandex has removed them or has them under other names.
    pub fn tracks_of(&self, artist: &str, listed: Vec<String>) -> Vec<String> {
        let own = self.names.iter().filter(|(_, name)| name.artists.iter().any(|known| known.id == artist)).map(|(id, _)| id);
        let mut ids: Vec<_> = own.filter(|id| !listed.contains(id) && (!is_removed(id) || self.removed.contains_key(*id))).cloned().collect();
        // The base numbers album by album.
        ids.sort_by_cached_key(|id| (self.popular.get(id).copied().unwrap_or(usize::MAX), id.len(), id.clone()));
        ids.extend(listed);
        // A removed track that somebody has uploaded again would stand here twice.
        let title = |id: &str| self.names.get(id)?.title.as_deref().map(plain_name);
        let removed: HashSet<_> = ids.iter().filter(|id| is_removed(id)).filter_map(|id| title(id)).collect();
        ids.retain(|id| is_removed(id) || title(id).is_none_or(|title| !removed.contains(&title)));
        ids
    }

    /// The albums the base names for an artist, each with the date it came out. Yandex may have some of them too.
    pub fn albums_of(&self, artist: &str) -> Vec<(String, Card)> {
        let own = self.albums.iter().filter(|(_, album)| album.artists.iter().any(|known| known == artist));
        own.filter_map(|(id, album)| {
            let year = album.date.get(..4).and_then(|year| year.parse().ok());
            let card = Card { source: Source::Album, id: id.clone(), title: album.title.clone()?, cover: album.cover.clone(), year, ..Card::default() };
            Some((album.date.clone(), card))
        })
        .collect()
    }

    pub fn search(&self, text: &str) -> Found {
        // One letter begins too many names.
        if plain_name(text).chars().count() < 2 {
            return Found::default();
        }
        let by_artist = |track: &Track| fits(text, &track.artist) && !fits(text, &track.title);
        // The text may name both.
        let by_title = |track: &Track| !by_artist(track) && fits(text, &format!("{} {}", track.artist, track.title));
        let artists = self.removed.values().flat_map(|track| &track.artists).filter(|artist| fits(text, &artist.name));
        let artists: BTreeMap<_, _> = artists.map(|artist| (&artist.id, &artist.name)).collect();
        // The base has no photos.
        let cover = |id: &str| self.albums_of(id).into_iter().max_by(|one, other| one.0.cmp(&other.0)).and_then(|(_, album)| album.cover);
        let cards = artists.into_iter().map(|(id, name)| Card { source: Source::Artist, id: id.clone(), title: name.clone(), cover: cover(id), ..Card::default() });
        Found { tracks: self.pick(by_title), others: self.pick(by_artist), artists: cards.collect() }
    }

    pub fn find(&self, track: &Track) -> Option<&Original> {
        match Service::of(&track.key) {
            Service::Yandex => self.yandex(track.id()),
            Service::Vk => self.vk(track),
            Service::Youtube => None,
        }
    }

    /// A concert recording or another song may have the same artist and title, so the length decides: a censored track is as
    /// long as its original or, when it was cut, as Yandex Music has it.
    fn vk(&self, track: &Track) -> Option<&Original> {
        let artists = artist_names(&track.artist);
        let named: Vec<_> = (self.by_title.get(&plain_name(&track.title))?.iter())
            .filter(|(names, _)| !names.is_disjoint(&artists))
            .filter_map(|(_, id)| Some((self.by_id.get(id)?, self.lengths.get(id).copied())))
            .collect();
        let fits = |length: Option<u64>| length.is_some_and(|length| length > 0 && length.abs_diff(track.duration) <= 3_000);
        let found = named.iter().find(|(original, _)| fits(original.duration)).or_else(|| named.iter().find(|(_, censored)| fits(*censored)));
        found.map(|(original, _)| *original)
    }
}

/// `list` is list_v2.json of the base and `table` its README, the only place where it names most of the tracks.
fn parse(list: &str, table: &str, lengths: HashMap<String, u64>) -> Result<Base> {
    let list: Value = serde_json::from_str(list)?;
    let mut base = Base { lengths, ..Base::default() };
    let mut names: Vec<(String, String, Vec<String>)> = Vec::new();
    for source in items(&list["sources"]) {
        let details = &source["tracks"];
        for storage in items(&source["tracksStorages"]) {
            for item in items(&storage["trackIds"]) {
                // A bare id or an object, where «v» changes together with the file.
                let Some(id) = id_text(if item.is_object() { &item["id"] } else { item }) else { continue };
                let version = id_text(&item["v"]).map_or(String::new(), |version| format!("?v={version}"));
                let template = storage["urlTemplate"].as_str().unwrap_or("");
                let Some(audio) = base_link(&(template.replace("%%", &id) + &version)) else { continue };
                let detail = &details[&id];
                let original = Original {
                    audio,
                    duration: item["durationMs"].as_u64().filter(|length| *length > 0),
                    words: detail["__fckCensor"]["lyrics"].as_str().and_then(base_link),
                };
                base.by_id.insert(id, original);
            }
        }
        for (id, album) in source["albums"].as_object().into_iter().flatten() {
            let album = Album {
                title: text(&album["title"]),
                cover: album["coverUri"].as_str().and_then(cover),
                tracks: items(&album["volumes"]).iter().flat_map(items).filter_map(|track| id_text(&track["id"])).collect(),
                artists: artists(&album["artists"]).into_iter().map(|artist| artist.id).collect(),
                date: text(&album["releaseDate"]).unwrap_or_default(),
            };
            base.albums.insert(id.clone(), album);
        }
        for artist in source["artists"].as_object().into_iter().flat_map(|artists| artists.values()) {
            base.popular.extend(items(&artist["__fckCensor"]["popular"]).iter().filter_map(id_text).zip(0..));
        }
        // Tracks Yandex Music no longer has at all are named here.
        for (id, detail) in details.as_object().into_iter().flatten() {
            let (title, artists) = (text(&detail["title"]), artists(&detail["artists"]));
            if title.is_some() || !artists.is_empty() {
                base.names.insert(id.clone(), Name { title: title.clone(), artists: artists.clone() });
            }
            let Some(title) = title else { continue };
            let line: Vec<_> = items(&detail["artists"]).iter().filter_map(|artist| text(&artist["name"])).collect();
            if is_removed(id) && let Some(original) = base.by_id.get(id) {
                let album = base.albums.values().find(|album| album.tracks.contains(id));
                let track = Track {
                    key: format!("ym:{id}"),
                    title: title.clone(),
                    artist: line.join(", "),
                    artists,
                    album: album.and_then(|album| album.title.clone()),
                    cover: album.and_then(|album| album.cover.clone()),
                    duration: original.duration.unwrap_or(0),
                    original: true,
                    ..Track::default()
                };
                base.removed.insert(id.clone(), track);
            }
            names.push((id.clone(), title, line));
        }
    }
    for line in table.lines() {
        let line = re!(r"&(?:[a-z]+|#\d+);").replace_all(line, "&");
        let row = re!(r"\| \[(.*)\]\(https://music\.yandex\.ru/track/(\d+)\) \| (.*) \|\s*$").captures(&line);
        if let Some(row) = row {
            let artists = re!(r"\[(.*?)\]\(https://music\.yandex\.ru/artist/\d+\)").captures_iter(&row[3]).map(|artist| artist[1].to_owned());
            names.push((row[2].to_owned(), row[1].to_owned(), artists.collect()));
        }
    }
    for (id, title, artists) in names {
        if base.by_id.contains_key(&id) {
            let artists = artists.iter().flat_map(|artist| artist_names(artist)).collect();
            base.by_title.entry(plain_name(&title)).or_default().push((artists, id));
        }
    }
    Ok(base)
}

/// The base writes some of its links without https.
fn base_link(link: &str) -> Option<Url> {
    if link.contains("://") { net::allowed(link, HOSTS) } else { net::allowed(&format!("https://{link}"), HOSTS) }
}

/// The base has pictures of its own for the albums Yandex has lost and takes the others from there.
fn cover(uri: &str) -> Option<String> {
    base_link(uri).map(|link| link.to_string()).or_else(|| yandex::cover(Some(uri), "400x400"))
}

/// Letters and digits alone: the services write one name with different marks and put «feat.» and «prod.» in different places.
fn plain_words(name: &str) -> Vec<String> {
    let bare = re!(r"(?i)([\s(\[;])(?:feat|ft|prod)\b[^)\];]*").replace_all(name, "$1").to_lowercase().replace('ё', "е");
    bare.split(|letter: char| !letter.is_alphanumeric()).filter(|word| !word.is_empty()).map(str::to_owned).collect()
}

fn plain_name(name: &str) -> String {
    plain_words(name).concat()
}

/// Each artist of the line and the whole line, as some names have a comma or an ampersand of their own.
fn artist_names(line: &str) -> HashSet<String> {
    let parts = re!(r"(?i)[,;/&]|\s(?:feat|ft)\b|\s[xх×и]\s").split(line);
    parts.chain([line]).map(plain_name).filter(|name| !name.is_empty()).collect()
}

/// Whether each word of `text` begins a word of `name`, whose words may run on: «acdc» fits «AC/DC».
fn fits(text: &str, name: &str) -> bool {
    let words = plain_words(name);
    plain_words(text).iter().all(|typed| (0..words.len()).any(|at| words[at..].concat().starts_with(typed)))
}

/// The base kept in `folder` and renewed once a day.
pub struct Originals {
    http: Client,
    folder: PathBuf,
    base: RwLock<Option<Arc<Base>>>,
}

impl Originals {
    pub fn new(folder: PathBuf) -> Self {
        Self { http: net::builder().build().expect("HTTP client"), folder, base: RwLock::default() }
    }

    pub fn base(&self) -> Option<Arc<Base>> {
        self.base.read().unwrap().clone()
    }

    fn read(&self) -> Option<Base> {
        let file = |name: &str| std::fs::read_to_string(self.folder.join(name)).ok();
        let lengths = file("lengths.json").and_then(|text| serde_json::from_str(&text).ok()).unwrap_or_default();
        parse(&file("list_v2.json")?, &file("README.md")?, lengths).ok()
    }

    /// Reads the base from the disk, then renews it when it is a day old. Returns whether the tracks have changed.
    pub async fn refresh(&self) -> bool {
        let mut changed = self.base().is_none() && self.adopt();
        let age = std::fs::metadata(self.folder.join("list_v2.json")).and_then(|file| file.modified()).ok().and_then(|time| time.elapsed().ok());
        if self.base().is_none() || age.is_none_or(|age| age > DAY) {
            for mirror in MIRRORS {
                if self.renew(mirror).await.is_ok() && self.adopt() {
                    changed = true;
                    break;
                }
            }
        }
        // Without the lengths a cut track of VK is not recognised. Asked once: only new ids are unknown.
        if self.ask_lengths().await.is_ok_and(|asked| asked) {
            changed |= self.adopt();
        }
        changed
    }

    fn adopt(&self) -> bool {
        let base = self.read().map(Arc::new);
        let found = base.is_some();
        if found {
            *self.base.write().unwrap() = base;
        }
        found
    }

    async fn renew(&self, mirror: &str) -> Result<()> {
        std::fs::create_dir_all(&self.folder)?;
        let mut files = Vec::new();
        for name in ["list_v2.json", "README.md"] {
            let url = Url::parse(&format!("{mirror}{name}")).expect("mirror address");
            let response = net::get(&self.http, &url, HOSTS, AGENT, None).await?;
            if response.status() != 200 {
                return Err(Error::fault("База оригиналов не отвечает"));
            }
            files.push((name, net::read(response, 8_000_000).await?));
        }
        parse(&String::from_utf8_lossy(&files[0].1), &String::from_utf8_lossy(&files[1].1), HashMap::new())?;
        for (name, body) in files {
            crate::settings::replace(&self.folder.join(name), &body)?;
        }
        Ok(())
    }

    /// Yandex Music tells the lengths without an account.
    async fn ask_lengths(&self) -> Result<bool> {
        let Some(base) = self.base() else { return Ok(false) };
        let mut lengths = base.lengths.clone();
        let unknown: Vec<_> = base.by_id.keys().filter(|id| !is_removed(id) && !lengths.contains_key(*id)).cloned().collect();
        for ids in unknown.chunks(250) {
            let request = (self.http.post(format!("{}/tracks", yandex::API))).header("User-Agent", yandex::AGENT);
            let response = request.form(&[("track-ids", ids.join(",")), ("with-positions", "false".into())]).send().await?;
            let answer: Value = serde_json::from_slice(&net::read(response, 8_000_000).await?)?;
            // 0 for the tracks Yandex no longer has, so they are not asked about again.
            lengths.extend(ids.iter().map(|id| (id.clone(), 0)));
            let found = items(&answer["result"]).iter().filter_map(|item| Some((id_text(&item["id"])?, item["durationMs"].as_u64()?)));
            lengths.extend(found.filter(|(id, _)| base.by_id.contains_key(id)));
        }
        if !unknown.is_empty() {
            crate::settings::replace(&self.folder.join("lengths.json"), &serde_json::to_vec(&lengths)?)?;
        }
        Ok(!unknown.is_empty())
    }

    /// None when there is no original or its server is silent: then the service's own audio plays.
    pub async fn link(&self, track: &Track) -> Option<Link> {
        let audio = self.base()?.find(track)?.audio.clone();
        // Asked before the player, which would wait for a silent server much longer.
        let request = self.http.head(audio.clone()).header("User-Agent", AGENT).timeout(Duration::from_secs(4));
        let answers = request.send().await.is_ok_and(|response| response.status() == 200);
        answers.then(|| Link { original: true, ..Link::new(self.http.clone(), audio, HOSTS, AGENT) })
    }

    pub async fn words(&self, track: &Track) -> Option<Lyrics> {
        let link = self.base()?.find(track)?.words.clone()?;
        let response = net::get(&self.http, &link, HOSTS, AGENT, None).await.ok().filter(|response| response.status() == 200)?;
        lyrics::parse(&String::from_utf8_lossy(&net::read(response, 500_000).await.ok()?))
    }
}

/// Cut from the real base: FACE, of whom Yandex has nothing left, and DK, whose album SYNONIM has lost some of its tracks there.
#[cfg(test)]
pub fn sample() -> Base {
    let list = r#"{"sources": [{
        "tracks": {
            "600000001000046": {"__fckCensor": {"lyrics": "s3.spb.sprinthost.ru/s3-1030490/lyrics/600000001000046.lrc?v=1"}, "artists": [{"id": 5330511, "name": "FACE"}], "title": "ПОДРУГА ПОДРУГ"},
            "600000001000047": {"artists": [{"id": 5330511, "name": "FACE"}], "title": "РЫТЬ"},
            "600000001000052": {"artists": [{"id": 5330511, "name": "FACE"}], "title": "ЭТО FACE"},
            "600000001000087": {"artists": [{"id": 5330511, "name": "FACE"}], "title": "Гоша рубчинский"},
            "600000001000093": {"artists": [{"id": 5330511, "name": "FACE"}], "title": "БУРГЕР"},
            "600000001000172": {"artists": [{"id": "3879764", "name": "kizaru"}, {"id": 4434246, "name": "Smokepurpp"}], "title": "Deep End"},
            "600000001000194": {"artists": [{"id": 5934411, "name": "DK"}], "title": "По необъятной"},
            "600000001000195": {"artists": [{"id": 5934411, "name": "DK"}], "title": "Буду"},
            "600000001000221": {"artists": [{"id": 5934411, "name": "DK"}], "title": "Ненаход"},
            "110945085": {"artists": [{"id": 10946087, "name": "CUPSIZE"}], "title": "Папик"},
            "600000001000045": {"artists": [{"id": 10946087, "name": "CUPSIZE"}], "title": "лиза, настя"},
            "142464338": {"artists": [{"id": 10946087, "name": "CUPSIZE"}], "title": "Лиза, Настя"},
            "144713884": {"artists": [{"id": 13739916, "name": "9mice"}]},
            "600000001000148": {"artists": [{"id": 8095900, "name": "Три дня дождя"}, {"id": 11872827, "name": "LYRIQ"}], "title": "Кристаллические лярвы"},
            "600000001000149": {"artists": [{"id": 8095900, "name": "Три дня дождя"}, {"id": 11872827, "name": "LYRIQ"}], "title": "Кристаллические лярвы"}},
        "albums": {
            "2000000004": {"artists": [{"id": 5330511, "name": "FACE"}], "coverUri": "s3.spb.sprinthost.ru/s3-1030490/covers/2000000004.jpg",
                "releaseDate": "2019-02-01T00:00:00+03:00", "title": "SLIME", "volumes": [[{"id": "600000001000046"}, {"id": "600000001000047"}, {"id": "600000001000052"}]]},
            "2000000012": {"artists": [{"id": 5330511, "name": "FACE"}], "coverUri": "s3.spb.sprinthost.ru/s3-1030490/covers/2000000012.jpg",
                "releaseDate": "2017-06-07T00:00:00+03:00", "title": "БУРГЕР", "volumes": [[{"id": "600000001000093"}]]},
            "2000000020": {"artists": [{"id": 5934411, "name": "DK"}], "coverUri": "t2.genius.com/unsafe/%%/https%3A%2F%2Fimages.genius.com%2Fa.png",
                "releaseDate": "2019-06-21T00:00:00+03:00", "title": "Ненаход", "volumes": [[{"id": "600000001000221"}]]},
            "11856084": {"volumes": [[{"id": "70281650"}, {"id": "600000001000194"}, {"id": "600000001000195"}, {"id": "69984549"}]]},
            "24720439": {"artists": [{"id": 10946087, "name": "CUPSIZE"}], "coverUri": "s3.spb.sprinthost.ru/s3-1030490/covers/2000000004.png",
                "releaseDate": "2023-01-27T00:00:00+03:00", "title": "Малышка", "volumes": [[{"id": "110945085"}, {"id": "600000001000045"}, {"id": "110945099"}]]},
            "41831097": {"__fckCensor": {"insertionIndex": -2}, "artists": [{"id": 7081546, "name": "zavet"}], "releaseDate": "2019-07-10T00:00:00+03:00",
                "title": "Kaidan", "coverUri": "avatars.yandex.net/get-music-content/142001/f498c5cb.a.7399294-1/%%", "volumes": [[{"id": "151000000"}]]}},
        "artists": {"5330511": {"__fckCensor": {"popular": ["600000001000087", "600000001000047", "600000001000046"]}}},
        "tracksStorages": [{"urlTemplate": "https://s3.spb.sprinthost.ru/s3-1030490/tracks/%%", "trackIds": [{"durationMs": 164963, "id": 600000001000046},
            {"durationMs": 141949, "id": 600000001000047}, {"durationMs": 203494, "id": 600000001000052}, {"durationMs": 168072, "id": 600000001000087},
            {"durationMs": 140131, "id": 600000001000093, "v": 1795090603}, {"durationMs": 272850, "id": 600000001000172}, {"durationMs": 158671, "id": 600000001000194},
            {"durationMs": 150000, "id": 600000001000195}, {"durationMs": 150000, "id": 600000001000221}, {"durationMs": 107677, "id": 600000001000045},
            {"durationMs": 150000, "id": 600000001000148}, {"durationMs": 150000, "id": 600000001000149}, 110945085]}]}]}"#;
    parse(list, "", HashMap::new()).unwrap()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn titles<'a>(tracks: impl IntoIterator<Item = &'a Track>) -> Vec<&'a str> {
        tracks.into_iter().map(|track| track.title.as_str()).collect()
    }

    #[test]
    fn a_removed_track_is_a_row_like_any_other() {
        let base = sample();
        let track = base.removed("600000001000047").unwrap();
        assert_eq!((track.key.as_str(), track.title.as_str(), track.artist.as_str(), track.duration), ("ym:600000001000047", "РЫТЬ", "FACE", 141_949));
        assert_eq!(track.album.as_deref(), Some("SLIME"));
        assert_eq!(track.cover.as_deref(), Some("https://s3.spb.sprinthost.ru/s3-1030490/covers/2000000004.jpg"));
        assert_eq!(track.artists, [Artist { id: "5330511".into(), name: "FACE".into() }]);
        assert!(track.original && base.find(track).is_some(), "it plays the original");
        assert_eq!(base.removed("600000001000172").unwrap().artist, "kizaru, Smokepurpp");
        assert_eq!(base.removed("600000001000221").unwrap().cover, None, "a picture from another server");
        assert!(is_removed("600000001000047") && !is_removed("152000000") && !is_removed("0a1b2c3d-1111-2222-3333-444455556666"), "a track somebody has uploaded");
    }

    #[test]
    fn an_artist_gets_the_removed_music_back() {
        let base = sample();
        let tracks = |artist: &str| titles(base.tracks_of(artist, vec![]).iter().filter_map(|id| base.removed(id)));
        assert_eq!(tracks("5330511"), ["Гоша рубчинский", "РЫТЬ", "ПОДРУГА ПОДРУГ", "ЭТО FACE", "БУРГЕР"], "the popular ones first");
        assert_eq!(tracks("3879764"), ["Deep End"], "an id may be a text");
        assert_eq!(tracks("8095900"), ["Кристаллические лярвы", "Кристаллические лярвы"], "one removed track does not hide another");
        let albums: Vec<_> = base.albums_of("5330511").into_iter().map(|(_, card)| (card.id, card.title, card.year)).collect();
        assert_eq!(albums, [("2000000004".into(), "SLIME".into(), Some(2019)), ("2000000012".into(), "БУРГЕР".into(), Some(2017))]);
        assert!(base.album("2000000004").unwrap().is_gone() && !base.album("11856084").unwrap().is_gone());
        assert_eq!(base.albums_of("7081546")[0].1.title, "Kaidan", "at Yandex under the name of somebody else");
        assert!(!base.album("41831097").unwrap().is_gone(), "so its tracks are there");
    }

    #[test]
    fn an_artist_gets_the_tracks_that_stand_under_other_names() {
        let base = sample();
        let tracks = |listed: &[&str]| base.tracks_of("10946087", listed.iter().map(|id| id.to_string()).collect());
        assert_eq!(tracks(&["128462878"]), ["110945085", "600000001000045", "128462878"], "142464338 is the removed one again");
        assert_eq!(tracks(&["128462878", "142464338", "110945085"]), ["600000001000045", "128462878", "110945085"], "once, when Yandex lists them too");
        assert_eq!(base.tracks_of("13739916", vec![]), ["144713884"], "without a title in the base nothing tells it is there twice");
        let again = base.name("142464338").unwrap();
        assert_eq!((again.title.as_deref(), again.artists[0].name.as_str()), (Some("Лиза, Настя"), "CUPSIZE"));
        assert!(base.yandex("142464338").is_none(), "the base has no recording of it");
    }

    #[test]
    fn a_search_finds_what_is_removed() {
        let base = sample();
        let found = |text: &str| {
            let found = base.search(text);
            let artists: Vec<_> = found.artists.iter().map(|card| card.title.clone()).collect();
            (titles(&found.tracks).join(","), titles(&found.others).join(","), artists.join(","))
        };
        let answer = |tracks: &str, others: &str, artists: &str| (tracks.to_owned(), others.to_owned(), artists.to_owned());
        assert_eq!(found("Бург"), answer("БУРГЕР", "", ""));
        assert_eq!(found("ургер"), answer("", "", ""), "not at the beginning of a word");
        assert_eq!(found("face"), answer("ЭТО FACE", "Гоша рубчинский,РЫТЬ,ПОДРУГА ПОДРУГ,БУРГЕР", "FACE"));
        assert_eq!(found("Face — рыть"), answer("РЫТЬ", "", ""), "the artist and the title");
        assert_eq!(found("рубч face"), answer("Гоша рубчинский", "", ""), "in any order");
        assert_eq!(found("deepend"), answer("Deep End", "", ""), "in one word");
        assert_eq!(found("smoke"), answer("", "Deep End", "Smokepurpp"));
        assert_eq!(found("б!"), answer("", "", ""), "one letter");
        let card = &base.search("face").artists[0];
        assert_eq!((card.source, card.id.as_str()), (Source::Artist, "5330511"));
        assert!(card.cover.as_ref().unwrap().ends_with("2000000004.jpg"), "the newest album");
    }

    fn base() -> Base {
        let list = r#"{"sources": [{"tracks": {"7": {"title": "Выпуская дым", "artists": [{"name": "Каспийский груз"}], "__fckCensor": {"lyrics": "s3.spb.sprinthost.ru/w/7.txt"}}},
            "tracksStorages": [{"urlTemplate": "https://s3.spb.sprinthost.ru/t/%%", "trackIds": ["5", {"id": 7, "v": 3, "durationMs": 180000}, "9"]},
            {"urlTemplate": "https://evil.com/%%", "trackIds": ["6"]}]}]}"#;
        let table = "| Трек | Исполнитель |\n| [Ау (feat. Кто-то)](https://music.yandex.ru/track/5) | [10AGE](https://music.yandex.ru/artist/1), [Ramil&#39;](https://music.yandex.ru/artist/2) |\n\
            | [Highway to Hell](https://music.yandex.ru/track/9) | [AC/DC](https://music.yandex.ru/artist/3) |";
        parse(list, table, HashMap::from([("5".into(), 150_000), ("9".into(), 265_000)])).unwrap()
    }

    fn vk(artist: &str, title: &str, duration: u64) -> Track {
        Track { key: "1_2".into(), artist: artist.into(), title: title.into(), duration, ..Track::default() }
    }

    #[test]
    fn finds_yandex_tracks_by_id() {
        let base = base();
        assert_eq!(base.yandex("7").unwrap().audio.as_str(), "https://s3.spb.sprinthost.ru/t/7?v=3");
        assert_eq!(base.name("7").unwrap().title.as_deref(), Some("Выпуская дым"));
        assert!(base.yandex("7").unwrap().words.is_some());
        assert!(base.yandex("6").is_none(), "another host");
    }

    #[test]
    fn finds_vk_tracks_by_name_and_length() {
        let base = base();
        assert!(base.find(&vk("10AGE, Ramil'", "АУ", 151_000)).is_some(), "as long as the censored version");
        assert!(base.find(&vk("Каспийский Груз", "Выпуская дым (prod. X)", 182_000)).is_some(), "as long as the original");
        assert!(base.find(&vk("Каспийский Груз", "Выпуская дым", 120_000)).is_none(), "another recording");
        assert!(base.find(&vk("AC/DC", "Highway To Hell", 208_000)).is_none(), "the studio version");
        assert!(base.find(&vk("Другой", "Ау", 150_000)).is_none(), "another artist");
        assert!(base.find(&Track { key: "yt:abc".into(), ..vk("10AGE", "Ау", 150_000) }).is_none(), "YouTube is left alone");
    }
}
