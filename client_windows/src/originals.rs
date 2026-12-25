//! «Без цензуры»: the uncensored recordings of the open base F_ckCensor for the tracks of VK and Yandex Music.
//! The matching is that of `Originals.kt`.

use crate::audio::Link;
use crate::lyrics::{self, Lyrics};
use crate::model::*;
use crate::{net, re, yandex};
use reqwest::{Client, Url};
use serde_json::Value;
use std::collections::{HashMap, HashSet};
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
    /// Set when the service has changed the name of the track.
    pub title: Option<String>,
}

/// Ids are those of Yandex Music; `lengths` tells how long Yandex has the censored version.
#[derive(Default)]
pub struct Base {
    by_id: HashMap<String, Original>,
    by_title: HashMap<String, Vec<(HashSet<String>, String)>>,
    lengths: HashMap<String, u64>,
}

impl Base {
    pub fn yandex(&self, id: &str) -> Option<&Original> {
        self.by_id.get(id)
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
                    title: text(&detail["title"]),
                };
                base.by_id.insert(id, original);
            }
        }
        // Tracks Yandex Music no longer has at all are named here.
        for (id, detail) in details.as_object().into_iter().flatten() {
            if let Some(title) = text(&detail["title"]) {
                names.push((id.clone(), title, items(&detail["artists"]).iter().filter_map(|artist| text(&artist["name"])).collect()));
            }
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

/// Letters and digits alone: the services write one name with different marks and put «feat.» and «prod.» in different places.
fn plain_name(name: &str) -> String {
    let bare = re!(r"(?i)([\s(\[;])(?:feat|ft|prod)\b[^)\];]*").replace_all(name, "$1");
    bare.to_lowercase().replace('ё', "е").chars().filter(|letter| letter.is_alphanumeric()).collect()
}

/// Each artist of the line and the whole line, as some names have a comma or an ampersand of their own.
fn artist_names(line: &str) -> HashSet<String> {
    let parts = re!(r"(?i)[,;/&]|\s(?:feat|ft)\b|\s[xх×и]\s").split(line);
    parts.chain([line]).map(plain_name).filter(|name| !name.is_empty()).collect()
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

    /// Yandex Music tells the lengths without an account. The base has some ids of its own, 15 digits long, which it refuses.
    async fn ask_lengths(&self) -> Result<bool> {
        let Some(base) = self.base() else { return Ok(false) };
        let mut lengths = base.lengths.clone();
        let unknown: Vec<_> = base.by_id.keys().filter(|id| id.len() <= 12 && !lengths.contains_key(*id)).cloned().collect();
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

#[cfg(test)]
mod tests {
    use super::*;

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
        assert_eq!(base.yandex("7").unwrap().title.as_deref(), Some("Выпуская дым"));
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
