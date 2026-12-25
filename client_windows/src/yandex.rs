//! Yandex Music through the unofficial API of its app. The requests are those of `YandexMusicClient.kt`.
//! Without a token Yandex still answers the chart, the search and previews.

use crate::audio::Link;
use crate::lyrics::{self, Lyrics};
use crate::model::*;
use crate::originals::Base;
use crate::{net, re};
use base64::{Engine, prelude::BASE64_STANDARD};
use hmac::{Hmac, Mac};
use md5::{Digest, Md5};
use reqwest::{Client, Url};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, RwLock};
use std::time::{SystemTime, UNIX_EPOCH};

/// The Yandex Music app's own sign-in: Yandex ID returns the token in the fragment of a music.yandex.ru link.
pub const LOGIN_URL: &str = "https://oauth.yandex.ru/authorize?response_type=token&client_id=23cabbbdc6cd418abb4b39c32c41195d";
pub const API: &str = "https://api.music.yandex.net";
pub const AGENT: &str = "Yandex-Music-API";
const HOSTS: &[&str] = &["yandex.net", "yandex.ru"];
const COVER_HOSTS: &[&str] = &["avatars.yandex.net", "music-avatars.music.yandex.net"];
const PAGE: usize = 100;
const WAVE_BATCH: usize = 15;

#[derive(Default)]
struct Wave {
    session: String,
    queue: Vec<String>,
}

pub struct Yandex {
    http: Client,
    token: RwLock<Option<String>>,
    uid: Mutex<Option<i64>>,
    /// All ids of a list, whose tracks load in pages.
    ids: Mutex<HashMap<String, Vec<String>>>,
    wave: tokio::sync::Mutex<Wave>,
}

impl Yandex {
    pub fn new(token: Option<String>) -> Self {
        let http = net::builder().build().expect("HTTP client");
        Self { http, token: RwLock::new(token), uid: Mutex::default(), ids: Mutex::default(), wave: Default::default() }
    }

    pub fn signed_in(&self) -> bool {
        self.token.read().unwrap().is_some()
    }

    pub fn sign(&self, token: Option<String>) {
        *self.token.write().unwrap() = token;
        *self.uid.lock().unwrap() = None;
        self.ids.lock().unwrap().clear();
    }

    /// The login of the account and what its subscription allows.
    pub async fn account(&self) -> Result<String> {
        let status = self.get("/account/status").await?;
        // Without a valid token Yandex still answers, but with an anonymous account.
        let uid = status["account"]["uid"].as_i64().filter(|uid| *uid > 0).ok_or_else(|| Error::login("Яндекс Музыку"))?;
        *self.uid.lock().unwrap() = Some(uid);
        let login = text(&status["account"]["login"]).unwrap_or_else(|| "Аккаунт Яндекса".into());
        let plus = status["plus"]["hasPlus"].as_bool() == Some(true);
        Ok(format!("{login} · {}", if plus { "Плюс активен" } else { "без Плюса треки не играют" }))
    }

    async fn uid(&self) -> Result<i64> {
        if !self.signed_in() {
            return Err(Error::login("Яндекс Музыку"));
        }
        let known = *self.uid.lock().unwrap();
        if known.is_none() {
            self.account().await?;
        }
        let uid = *self.uid.lock().unwrap();
        uid.ok_or_else(|| Error::login("Яндекс Музыку"))
    }

    pub async fn list(&self, source: Source, query: &str, cursor: Option<&str>, base: Option<Arc<Base>>) -> Result<Page> {
        let offset: usize = cursor.and_then(|cursor| cursor.parse().ok()).unwrap_or(0);
        let base = base.as_deref();
        let whole = |tracks| Ok(Page { tracks, ..Page::default() });
        match source {
            Source::Mix => self.wave(offset, base).await,
            Source::Chart => whole(nested(&self.get("/landing3/chart/russia").await?["chart"]["tracks"], base)),
            Source::Search => {
                let mut url = Url::parse(&format!("{API}/search?type=track&page=0")).expect("search address");
                url.query_pairs_mut().append_pair("text", query);
                let answer = self.call(self.http.get(url)).await?;
                whole(unique(items(&answer["tracks"]["results"]).iter().filter_map(|item| track(item, base))))
            }
            Source::Collection | Source::Playlist => {
                let known = (offset > 0).then(|| self.ids.lock().unwrap().get(query).cloned()).flatten();
                let all = match known {
                    Some(all) => all,
                    None => {
                        let all = self.read_ids(query).await?;
                        self.ids.lock().unwrap().insert(query.to_owned(), all.clone());
                        all
                    }
                };
                let page = all.get(offset..).unwrap_or_default().iter().take(PAGE).cloned().collect::<Vec<_>>();
                let next = (offset + PAGE < all.len()).then(|| (offset + PAGE).to_string());
                Ok(Page { tracks: self.tracks(&page, base).await?, next, total: Some(all.len() as u64) })
            }
        }
    }

    /// «Мне нравится» under an empty name, otherwise the playlist "owner:kind".
    async fn read_ids(&self, list: &str) -> Result<Vec<String>> {
        let uid = self.uid().await?;
        let found = if list.is_empty() {
            self.get(&format!("/users/{uid}/likes/tracks")).await?["library"]["tracks"].take()
        } else {
            let parts = re!(r"^(\d+):(\d+)$").captures(list).ok_or_else(|| Error::fault("Неверный плейлист Яндекса"))?;
            self.get(&format!("/users/{}/playlists/{}", &parts[1], &parts[2])).await?["tracks"].take()
        };
        let mut seen = std::collections::HashSet::new();
        Ok(items(&found).iter().filter_map(|item| checked(&id_text(&item["id"])?)).filter(|id| seen.insert(id.clone())).collect())
    }

    async fn tracks(&self, ids: &[String], base: Option<&Base>) -> Result<Vec<Track>> {
        if ids.is_empty() {
            return Ok(vec![]);
        }
        let form = [("track-ids", ids.join(",")), ("with-positions", "false".into())];
        let found = self.call(self.http.post(format!("{API}/tracks")).form(&form)).await?;
        Ok(unique(items(&found).iter().filter_map(|item| track(item, base))))
    }

    /// My Wave: a new session at the start, then its next batches after the tracks already given.
    async fn wave(&self, offset: usize, base: Option<&Base>) -> Result<Page> {
        self.uid().await?;
        let mut wave = self.wave.lock().await;
        if offset == 0 {
            *wave = Wave::default();
        }
        let mut found: Vec<Track> = Vec::new();
        // Yandex gives five tracks at a time, too few for a page.
        for _ in 0..4 {
            let batch = match checked_wave(&wave.session) {
                Some(session) => {
                    let request = self.http.post(format!("{API}/rotor/session/{session}/tracks")).header("Content-Type", "application/json");
                    self.call(request.body(json!({ "queue": wave.queue }).to_string())).await
                }
                None => {
                    let seeds = json!({ "seeds": ["user:onyourwave"], "includeTracksInResponse": true });
                    let request = self.http.post(format!("{API}/rotor/session/new")).header("Content-Type", "application/json");
                    self.call(request.body(seeds.to_string())).await
                }
            };
            let tracks = match batch {
                Ok(answer) => {
                    // Only a new session is named in the answer.
                    if let Some(session) = answer["radioSessionId"].as_str().and_then(checked_wave) {
                        wave.session = session;
                    }
                    nested(&answer["sequence"], base)
                }
                Err(error) if error.kind == Kind::Fault => vec![],
                Err(error) => return Err(error),
            };
            if tracks.is_empty() {
                // A session that Yandex has dropped is replaced with a new one.
                wave.session.clear();
                continue;
            }
            wave.queue.extend(tracks.iter().map(|track| track.id().to_owned()));
            let extra = wave.queue.len().saturating_sub(20);
            wave.queue.drain(..extra);
            found = unique(found.into_iter().chain(tracks));
            if found.len() >= WAVE_BATCH {
                break;
            }
        }
        if found.is_empty() {
            return Err(Error::fault("Яндекс не открыл Мою волну"));
        }
        Ok(Page { next: Some((offset + found.len()).to_string()), tracks: found, total: None })
    }

    pub async fn playlists(&self) -> Result<Vec<Playlist>> {
        let uid = self.uid().await?;
        let (own, liked) = (format!("/users/{uid}/playlists/list"), format!("/users/{uid}/likes/playlists"));
        let (own, liked) = tokio::try_join!(self.get(&own), self.get(&liked))?;
        let mut found: Vec<Playlist> = Vec::new();
        for item in items(&own).iter().chain(items(&liked).iter().map(|item| &item["playlist"])) {
            if let Some(playlist) = playlist(item).filter(|playlist| found.iter().all(|known| known.id != playlist.id)) {
                found.push(playlist);
            }
        }
        Ok(found)
    }

    /// The keys of all liked tracks, for the hearts in the lists.
    pub async fn likes(&self) -> Result<Vec<String>> {
        Ok(self.read_ids("").await?.into_iter().map(|id| format!("ym:{id}")).collect())
    }

    pub async fn like(&self, track: &Track, add: bool) -> Result<()> {
        let uid = self.uid().await?;
        let id = checked(track.id()).ok_or_else(wrong_id)?;
        let action = if add { "add-multiple" } else { "remove" };
        let url = format!("{API}/users/{uid}/likes/tracks/{action}");
        self.call(self.http.post(url).form(&[("track-ids", &id)])).await?;
        // The next page of «Мне нравится» is counted in these ids.
        if let Some(all) = self.ids.lock().unwrap().get_mut("") {
            all.retain(|known| *known != id);
            if add {
                all.insert(0, id);
            }
        }
        Ok(())
    }

    /// The best full MP3; previews alone mean the account has no Plus.
    pub async fn link(&self, track: &Track) -> Result<Link> {
        let id = checked(track.id()).ok_or_else(wrong_id)?;
        let options = self.get(&format!("/tracks/{id}/download-info")).await?;
        let info = pick_download(items(&options), self.signed_in())?;
        let xml = String::from_utf8_lossy(&self.fetch(self.http.get(info.clone()), info.host_str() == Some("api.music.yandex.net")).await?).into_owned();
        Ok(Link::new(self.http.clone(), mp3_url(&xml)?, HOSTS, AGENT))
    }

    /// With the times of the lines when Yandex has them; some older words are only in the supplement.
    pub async fn lyrics(&self, track: &Track) -> Result<Option<Lyrics>> {
        let id = checked(track.id()).ok_or_else(wrong_id)?;
        for format in ["LRC", "TEXT"] {
            let time = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |now| now.as_secs());
            let mut url = Url::parse(&format!("{API}/tracks/{id}/lyrics?format={format}&timeStamp={time}")).expect("lyrics address");
            url.query_pairs_mut().append_pair("sign", &lyrics_sign(&id, time));
            let answer = match self.call(self.http.get(url)).await {
                Ok(answer) => answer,
                Err(error) if error.kind == Kind::Fault => continue,
                Err(error) => return Err(error),
            };
            let Some(file) = answer["downloadUrl"].as_str().and_then(|link| net::allowed(link, HOSTS)) else { continue };
            let words = self.fetch(self.http.get(file), false).await?;
            if let Some(words) = lyrics::parse(&String::from_utf8_lossy(&words)) {
                return Ok(Some(words));
            }
        }
        let supplement = self.get(&format!("/tracks/{id}/supplement")).await?;
        Ok(supplement["lyrics"]["fullLyrics"].as_str().and_then(lyrics::parse))
    }

    async fn get(&self, path: &str) -> Result<Value> {
        self.call(self.http.get(format!("{API}{path}"))).await
    }

    async fn call(&self, request: reqwest::RequestBuilder) -> Result<Value> {
        let mut answer: Value = serde_json::from_slice(&self.fetch(request, true).await?)?;
        Ok(answer["result"].take())
    }

    /// `auth` is only for the API itself: the token goes to no other host.
    async fn fetch(&self, mut request: reqwest::RequestBuilder, auth: bool) -> Result<Vec<u8>> {
        request = request.header("User-Agent", AGENT).header("Accept-Language", "ru");
        let token = self.token.read().unwrap().clone();
        if auth {
            request = request.header("X-Yandex-Music-Client", "YandexMusicAndroid/24023621");
            if let Some(token) = &token {
                request = request.header("Authorization", format!("OAuth {token}"));
            }
        }
        let response = request.send().await?;
        match response.status().as_u16() {
            200 => net::read(response, 8_000_000).await,
            401 | 403 if auth => Err(Error::login("Яндекс Музыку")),
            400..500 => Err(Error::fault("В Яндекс Музыке этого нет")),
            code => Err(Error::refusal(format!("Яндекс Музыка не ответила (HTTP {code})"))),
        }
    }
}

fn wrong_id() -> Error {
    Error::fault("Неверный номер трека Яндекса")
}

fn checked(id: &str) -> Option<String> {
    re!("^[A-Za-z0-9_-]{1,64}$").is_match(id).then(|| id.to_owned())
}

fn checked_wave(id: &str) -> Option<String> {
    re!("^[A-Za-z0-9_.:-]{1,200}$").is_match(id).then(|| id.to_owned())
}

/// The token in the link Yandex ID returns to.
pub fn token(link: &Url) -> Option<String> {
    if link.scheme() != "https" || !re!(r"^music\.yandex\.[a-z]{2,3}$").is_match(link.host_str()?) {
        return None;
    }
    let token = link.fragment()?.split('&').find_map(|part| part.strip_prefix("access_token="))?;
    re!("^[A-Za-z0-9_.-]{20,400}$").is_match(token).then(|| token.to_owned())
}

/// Chart and wave items wrap the track in an object of their own.
fn nested(list: &Value, base: Option<&Base>) -> Vec<Track> {
    unique(items(list).iter().filter_map(|item| track(&item["track"], base)))
}

fn track(item: &Value, base: Option<&Base>) -> Option<Track> {
    let id = checked(&id_text(&item["id"])?)?;
    let original = base.and_then(|base| base.yandex(&id));
    // Tracks that are closed in the region or withdrawn cannot be played, unless there is an original.
    if original.is_none() && item["available"].as_bool() == Some(false) {
        return None;
    }
    let title = original.and_then(|original| original.title.clone()).or_else(|| text(&item["title"]))?;
    let template = item["coverUri"].as_str();
    Some(Track {
        key: format!("ym:{id}"),
        title: text(&item["version"]).map_or(title.clone(), |version| format!("{title} ({version})")),
        artist: items(&item["artists"]).iter().filter_map(|artist| text(&artist["name"])).collect::<Vec<_>>().join(", "),
        album: text(&item["albums"][0]["title"]),
        cover: cover(template, "400x400"),
        cover_large: cover(template, "1000x1000"),
        duration: item["durationMs"].as_u64().unwrap_or(0),
        ..Track::default()
    })
}

/// Yandex links covers as templates with %% in place of the size.
fn cover(template: Option<&str>, size: &str) -> Option<String> {
    let parts = re!(r"^([a-z.-]+)(/[A-Za-z0-9/._-]{1,500})/%%(\?[0-9]{1,20})?$").captures(template?)?;
    let version = parts.get(3).map_or("", |version| version.as_str());
    COVER_HOSTS.contains(&&parts[1]).then(|| format!("https://{}{}/{size}{version}", &parts[1], &parts[2]))
}

fn playlist(item: &Value) -> Option<Playlist> {
    let owner = item["uid"].as_i64().or_else(|| item["owner"]["uid"].as_i64()).filter(|uid| *uid > 0)?;
    // A playlist without its own picture shows a mosaic of its track covers; the first one stands for it.
    let pictures = [&item["cover"]["uri"], &item["cover"]["itemsUri"][0], &item["ogImage"]];
    Some(Playlist {
        id: format!("{owner}:{}", item["kind"].as_u64()?),
        title: text(&item["title"])?,
        count: item["trackCount"].as_u64(),
        cover: pictures.into_iter().find_map(|picture| cover(picture.as_str(), "400x400")),
    })
}

fn pick_download(options: &[Value], signed_in: bool) -> Result<Url> {
    let (previews, full): (Vec<_>, Vec<_>) =
        options.iter().filter(|option| option["codec"] == "mp3").partition(|option| option["preview"].as_bool() == Some(true));
    let best = full.into_iter().max_by_key(|option| option["bitrateInKbps"].as_i64());
    match best.and_then(|option| net::allowed(option["downloadInfoUrl"].as_str()?, HOSTS)) {
        Some(url) => Ok(url),
        None if best.is_none() && !previews.is_empty() && !signed_in => Err(Error::login("Яндекс Музыку, чтобы слушать целые треки")),
        None if best.is_none() && !previews.is_empty() => Err(Error::refusal("Для полных треков нужна подписка Яндекс Плюс")),
        None => Err(Error::fault("Яндекс Музыка не даёт этот трек")),
    }
}

/// Requests for lyrics carry the track and the time signed with the key of the Yandex Music app.
fn lyrics_sign(id: &str, seconds: u64) -> String {
    let mut mac = Hmac::<sha2::Sha256>::new_from_slice(b"p93jhgh689SBReK6ghtw62").expect("key");
    mac.update(format!("{id}{seconds}").as_bytes());
    BASE64_STANDARD.encode(mac.finalize().into_bytes())
}

/// The signed file link built from the download info, as the Yandex Music apps do.
fn mp3_url(xml: &str) -> Result<Url> {
    let tag = |pattern: &regex::Regex| pattern.captures(xml).map(|found| found[1].to_owned());
    let host = tag(re!(r"<host>\s*([a-z0-9.-]+\.yandex\.net)\s*</host>"));
    let path = tag(re!(r"<path>\s*(/[A-Za-z0-9/._=-]+)\s*</path>"));
    let ts = tag(re!(r"<ts>\s*([A-Za-z0-9]+)\s*</ts>"));
    let s = tag(re!(r"<s>\s*([A-Za-z0-9_=-]+)\s*</s>"));
    let (Some(host), Some(path), Some(ts), Some(s)) = (host, path, ts, s) else {
        return Err(Error::fault("Яндекс Музыка прислала неверную ссылку"));
    };
    let sign: String = Md5::digest(format!("XGRlBW9FXlekgbPrRHuSiA{}{s}", &path[1..])).iter().map(|byte| format!("{byte:02x}")).collect();
    net::allowed(&format!("https://{host}/get-mp3/{sign}/{ts}{path}"), HOSTS).ok_or_else(|| Error::fault("Яндекс Музыка прислала неверную ссылку"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_a_track_and_its_cover() {
        let item = json!({"id": 28123935, "title": "Ночь", "version": "Live", "artists": [{"name": "А"}, {"name": "Б"}], "albums": [{"title": "Альбом"}],
            "durationMs": 222220, "coverUri": "avatars.yandex.net/get-music-content/1/2.a.3-1/%%"});
        let found = track(&item, None).unwrap();
        assert_eq!((found.key.as_str(), found.title.as_str(), found.artist.as_str()), ("ym:28123935", "Ночь (Live)", "А, Б"));
        assert_eq!(found.cover.as_deref(), Some("https://avatars.yandex.net/get-music-content/1/2.a.3-1/400x400"));
        assert!(track(&json!({"id": "1", "title": "x", "available": false}), None).is_none());
        assert_eq!(cover(Some("evil.com/get/%%"), "400x400"), None);
    }

    #[test]
    fn takes_the_token_only_from_yandex_music() {
        let link = |text: &str| Url::parse(text).unwrap();
        let token_text = "y0_AgAAAABkQEXAMPLE-token_1234567890";
        assert_eq!(token(&link(&format!("https://music.yandex.ru/#access_token={token_text}&token_type=bearer"))).as_deref(), Some(token_text));
        assert_eq!(token(&link(&format!("https://music.yandex.ru.evil.com/#access_token={token_text}"))), None);
        assert_eq!(token(&link("https://music.yandex.ru/#access_token=short")), None);
    }

    #[test]
    fn signs_links_like_the_app() {
        // The values of the Android tests.
        let xml = "<download-info><host>s12.storage.yandex.net</host><path>/rmusic/U2Fsd/a.mp3</path><ts>0005f</ts><s>abc</s></download-info>";
        let sign = Md5::digest("XGRlBW9FXlekgbPrRHuSiArmusic/U2Fsd/a.mp3abc").iter().map(|byte| format!("{byte:02x}")).collect::<String>();
        assert_eq!(mp3_url(xml).unwrap().as_str(), format!("https://s12.storage.yandex.net/get-mp3/{sign}/0005f/rmusic/U2Fsd/a.mp3"));
        assert!(mp3_url("<host>evil.com</host>").is_err());
        assert_eq!(lyrics_sign("1", 2).len(), 44);
    }

    #[test]
    fn tells_a_preview_from_a_track() {
        let option = |bitrate: i64, preview: bool| json!({"codec": "mp3", "bitrateInKbps": bitrate, "preview": preview,
            "downloadInfoUrl": format!("https://storage.mds.yandex.net/{bitrate}")});
        assert_eq!(pick_download(&[option(192, false), option(320, false), option(320, true)], true).unwrap().path(), "/320");
        assert_eq!(pick_download(&[option(192, true)], true).unwrap_err().kind, Kind::Refusal);
        assert_eq!(pick_download(&[option(192, true)], false).unwrap_err().kind, Kind::Login);
    }
}
