//! Yandex Music through the unofficial API of its app. The requests are those of `YandexMusicClient.kt`.
//! Without a token Yandex still answers the chart, the search, artists, albums and previews.

use crate::audio::Link;
use crate::lyrics::{self, Lyrics};
use crate::model::*;
use crate::originals::{Album, Base, is_removed};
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
        match source {
            Source::Mix => self.wave(offset, base).await,
            Source::Chart => {
                let tracks = nested(&self.get("/landing3/chart/russia").await?["chart"]["tracks"], base);
                Ok(Page { tracks, ..Page::default() })
            }
            Source::Search => {
                let mut url = Url::parse(&format!("{API}/search?type=all&page=0")).expect("search address");
                url.query_pairs_mut().append_pair("text", query);
                Ok(search_page(&self.call(self.http.get(url)).await?, query, base))
            }
            Source::Album => self.album(query, base).await,
            Source::Person => Err(Error::fault("В Яндекс Музыке этого нет")),
            Source::Collection | Source::Playlist | Source::Artist => {
                let known = (offset > 0).then(|| self.ids.lock().unwrap().get(query).cloned()).flatten();
                let (all, about) = match known {
                    Some(all) => (all, Page::default()),
                    None => {
                        let (all, about) = match source {
                            Source::Artist => self.artist(query, base).await?,
                            _ => (self.read_ids(query).await?, Page::default()),
                        };
                        self.ids.lock().unwrap().insert(query.to_owned(), all.clone());
                        (all, about)
                    }
                };
                let page = all.get(offset..).unwrap_or_default().iter().take(PAGE).cloned().collect::<Vec<_>>();
                let next = (offset + PAGE < all.len()).then(|| (offset + PAGE).to_string());
                let mut tracks = self.tracks(&page, base).await?;
                for card in &about.cards {
                    if let Some(base) = base && let Some(album) = base.album(&card.id) {
                        dress(&mut tracks, base, album, Some(&card.title), card.cover.as_ref());
                    }
                }
                Ok(Page { tracks, next, total: Some(all.len() as u64), ..about })
            }
        }
    }

    /// The ids of all tracks of an artist and a page with what stands above them.
    async fn artist(&self, id: &str, base: Option<&Base>) -> Result<(Vec<String>, Page)> {
        let id = number(id)?;
        let tracks = format!("/artists/{id}/track-ids-by-rating");
        // shortcut: the hundred newest albums, ask for more pages when somebody misses the older ones.
        let albums = format!("/artists/{id}/direct-albums?page=0&page-size=100&sort-by=year");
        let (answer, albums) = tokio::join!(self.get(&tracks), self.get(&albums));
        // The tracks are worth showing without the albums too.
        Ok(artist_page(&answer?, &albums.unwrap_or_default(), id, base))
    }

    async fn album(&self, id: &str, base: Option<&Base>) -> Result<Page> {
        let id = number(id)?;
        let whole = base.and_then(|base| base.album(id));
        let answer = if whole.is_some_and(Album::is_gone) { Value::Null } else { self.get(&format!("/albums/{id}/with-tracks")).await? };
        let mut tracks: Vec<_> = items(&answer["volumes"]).iter().flat_map(items).filter_map(|item| track(item, base)).collect();
        if let Some(album) = whole {
            // Yandex may have moved a part of its tracks to another album.
            let lost: Vec<_> = album.tracks.iter().filter(|id| tracks.iter().all(|track| track.id() != id.as_str())).cloned().collect();
            tracks.extend(self.tracks(&lost, base).await?);
        }
        Ok(album_page(&answer, tracks, id, base))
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

    /// The tracks Yandex has removed come from the base: it must not be asked for them.
    async fn tracks(&self, ids: &[String], base: Option<&Base>) -> Result<Vec<Track>> {
        let (removed, asked): (Vec<&str>, Vec<&str>) = ids.iter().map(String::as_str).partition(|id| is_removed(id));
        let mut found: Vec<_> = removed.iter().filter_map(|id| base?.removed(id).cloned()).collect();
        if !asked.is_empty() {
            let form = [("track-ids", asked.join(",")), ("with-positions", "false".into())];
            let answer = self.call(self.http.post(format!("{API}/tracks")).form(&form)).await?;
            found.extend(items(&answer).iter().filter_map(|item| track(item, base)));
        }
        if !removed.is_empty() {
            arrange(&mut found, ids);
        }
        Ok(unique(found))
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
        Ok(Page { next: Some((offset + found.len()).to_string()), tracks: found, ..Page::default() })
    }

    pub async fn playlists(&self) -> Result<Vec<Card>> {
        let uid = self.uid().await?;
        let (own, liked) = (format!("/users/{uid}/playlists/list"), format!("/users/{uid}/likes/playlists"));
        let (own, liked) = tokio::try_join!(self.get(&own), self.get(&liked))?;
        let mut found: Vec<Card> = Vec::new();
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
        let id = id_of(track)?;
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
        let id = id_of(track)?;
        let options = self.get(&format!("/tracks/{id}/download-info")).await?;
        let info = pick_download(items(&options), self.signed_in())?;
        let xml = String::from_utf8_lossy(&self.fetch(self.http.get(info.clone()), info.host_str() == Some("api.music.yandex.net")).await?).into_owned();
        Ok(Link::new(self.http.clone(), mp3_url(&xml)?, HOSTS, AGENT))
    }

    /// With the times of the lines when Yandex has them; some older words are only in the supplement.
    pub async fn lyrics(&self, track: &Track) -> Result<Option<Lyrics>> {
        let id = id_of(track)?;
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

/// The id to ask Yandex about, which it no longer knows of a track it has removed.
fn id_of(track: &Track) -> Result<String> {
    let id = checked(track.id()).ok_or_else(|| Error::fault("Неверный номер трека Яндекса"))?;
    if is_removed(&id) { Err(Error::fault("Яндекс Музыка удалила этот трек, а его оригинал сейчас недоступен")) } else { Ok(id) }
}

/// The id of an artist or an album.
fn number(id: &str) -> Result<&str> {
    if re!(r"^\d{1,12}$").is_match(id) { Ok(id) } else { Err(Error::fault("Неверный номер Яндекс Музыки")) }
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
    let name = base.and_then(|base| base.name(&id));
    let title = name.and_then(|name| name.title.clone()).or_else(|| text(&item["title"]))?;
    let (line, artists): (Vec<_>, _) = match name.filter(|name| !name.artists.is_empty()) {
        Some(name) => (name.artists.iter().map(|artist| artist.name.clone()).collect(), name.artists.clone()),
        None => (items(&item["artists"]).iter().filter_map(|artist| text(&artist["name"])).collect(), artists(&item["artists"])),
    };
    let template = item["coverUri"].as_str();
    Some(Track {
        key: format!("ym:{id}"),
        title: titled(title, &item["version"]),
        artist: line.join(", "),
        artists,
        album: text(&item["albums"][0]["title"]),
        cover: cover(template, "400x400"),
        cover_large: cover(template, "1000x1000"),
        duration: item["durationMs"].as_u64().unwrap_or(0),
        ..Track::default()
    })
}

fn artist(item: &Value) -> Option<Card> {
    Some(Card {
        source: Source::Artist,
        id: id_text(&item["id"])?,
        title: text(&item["name"])?,
        cover: cover(item["cover"]["uri"].as_str(), "400x400"),
        ..Card::default()
    })
}

fn album(item: &Value) -> Option<Card> {
    if item["available"].as_bool() == Some(false) {
        return None;
    }
    Some(Card {
        source: Source::Album,
        id: id_text(&item["id"])?,
        title: titled(text(&item["title"])?, &item["version"]),
        count: item["trackCount"].as_u64(),
        cover: cover(item["coverUri"].as_str(), "400x400"),
        year: item["year"].as_u64(),
        ..Card::default()
    })
}

/// What Yandex has removed stands before the rest where the text names it, and after it where the text names only the artist.
fn search_page(answer: &Value, query: &str, base: Option<&Base>) -> Page {
    let removed = base.map(|base| base.search(query)).unwrap_or_default();
    let tracks = items(&answer["tracks"]["results"]).iter().filter_map(|item| track(item, base));
    let known: Vec<_> = items(&answer["artists"]["results"]).iter().filter_map(artist).collect();
    // An artist without a single track left is not in the answer.
    let mut cards = removed.artists;
    cards.retain(|card| known.iter().all(|other| other.id != card.id));
    cards.extend(known);
    Page { cards, tracks: unique(removed.tracks.into_iter().chain(tracks).chain(removed.others)), ..Page::default() }
}

/// The tracks only the base names go first, and the albums it adds stand among the others by the time they came out.
fn artist_page(answer: &Value, albums: &Value, id: &str, base: Option<&Base>) -> (Vec<String>, Page) {
    let listed: Vec<_> = items(&answer["tracks"]).iter().filter_map(|id| checked(&id_text(id)?)).collect();
    let ids = match base {
        Some(base) => base.tracks_of(id, listed),
        None => listed,
    };
    let own = items(&albums["albums"]).iter().filter_map(|item| {
        let mut card = album(item)?;
        if let Some(known) = base.and_then(|base| base.album(&card.id)) {
            card.title = known.title.clone().unwrap_or(card.title);
            card.cover = known.cover.clone().or(card.cover);
        }
        Some((text(&item["releaseDate"]).or_else(|| id_text(&item["year"])).unwrap_or_default(), card))
    });
    let mut albums: Vec<_> = own.collect();
    for (date, card) in base.map(|base| base.albums_of(id)).unwrap_or_default() {
        if albums.iter().all(|(_, known)| known.id != card.id) {
            albums.push((date, card));
        }
    }
    // An album sold again keeps its first year, but the date is of the new sale.
    albums.sort_by(|(date, card), (other_date, other)| (other.year, other_date).cmp(&(card.year, date)));
    let (title, cover) = artist(&answer["artist"]).map_or((None, None), |card| (Some(card.title), card.cover));
    (ids, Page { title, cover, cards: albums.into_iter().map(|(_, card)| card).collect(), ..Page::default() })
}

/// An album the base knows gets its first order back, and what Yandex has added since goes to the end.
fn album_page(answer: &Value, mut tracks: Vec<Track>, id: &str, base: Option<&Base>) -> Page {
    let mut title = text(&answer["title"]).map(|title| titled(title, &answer["version"]));
    let mut cover = cover(answer["coverUri"].as_str(), "400x400");
    if let Some(base) = base && let Some(album) = base.album(id) {
        title = album.title.clone().or(title);
        cover = album.cover.clone().or(cover);
        arrange(&mut tracks, &album.tracks);
        dress(&mut tracks, base, album, title.as_ref(), cover.as_ref());
    }
    let tracks = unique(tracks);
    Page { total: Some(tracks.len() as u64), tracks, title, cover, ..Page::default() }
}

/// Puts the tracks in the order of `ids` and those it does not name after them.
fn arrange(tracks: &mut [Track], ids: &[String]) {
    tracks.sort_by_cached_key(|track| ids.iter().position(|id| id == track.id()).unwrap_or(usize::MAX));
}

/// Gives the tracks of an album its title and picture where they have none or those of a stranger. The base has no picture for an
/// album Yandex still shows, and a track somebody has uploaded again stands there under another album.
fn dress(tracks: &mut [Track], base: &Base, album: &Album, title: Option<&String>, cover: Option<&String>) {
    let strange = |track: &Track| !is_removed(track.id()) && base.name(track.id()).is_some_and(|name| !name.artists.is_empty());
    for track in tracks.iter_mut().filter(|track| (track.cover.is_none() || strange(track)) && album.tracks.iter().any(|id| id == track.id())) {
        track.album = title.cloned();
        track.cover = cover.cloned();
        track.cover_large = None;
    }
}

/// Yandex links covers as templates with %% in place of the size.
pub fn cover(template: Option<&str>, size: &str) -> Option<String> {
    let parts = re!(r"^([a-z.-]+)(/[A-Za-z0-9/._-]{1,500})/%%(\?[0-9]{1,20})?$").captures(template?)?;
    let version = parts.get(3).map_or("", |version| version.as_str());
    COVER_HOSTS.contains(&&parts[1]).then(|| format!("https://{}{}/{size}{version}", &parts[1], &parts[2]))
}

fn playlist(item: &Value) -> Option<Card> {
    let owner = item["uid"].as_i64().or_else(|| item["owner"]["uid"].as_i64()).filter(|uid| *uid > 0)?;
    // A playlist without its own picture shows a mosaic of its track covers; the first one stands for it.
    let pictures = [&item["cover"]["uri"], &item["cover"]["itemsUri"][0], &item["ogImage"]];
    Some(Card {
        id: format!("{owner}:{}", item["kind"].as_u64()?),
        title: text(&item["title"])?,
        count: item["trackCount"].as_u64(),
        cover: pictures.into_iter().find_map(|picture| cover(picture.as_str(), "400x400")),
        ..Card::default()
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
    use crate::originals::sample;

    #[test]
    fn reads_a_track_and_its_cover() {
        let item = json!({"id": 28123935, "title": "Ночь", "version": "Live", "artists": [{"id": 7, "name": "А"}, {"name": "Б"}], "albums": [{"title": "Альбом"}],
            "durationMs": 222220, "coverUri": "avatars.yandex.net/get-music-content/1/2.a.3-1/%%"});
        let found = track(&item, None).unwrap();
        assert_eq!((found.key.as_str(), found.title.as_str(), found.artist.as_str()), ("ym:28123935", "Ночь (Live)", "А, Б"));
        assert_eq!(found.artists, [Artist { id: "7".into(), name: "А".into() }], "the other one has no page");
        let again = json!({"id": 142464338, "title": "л&н", "artists": [{"id": 8, "name": "tkzwsize"}]});
        let again = track(&again, Some(&sample())).unwrap();
        assert_eq!((again.title.as_str(), again.artist.as_str(), again.artists[0].id.as_str()), ("Лиза, Настя", "CUPSIZE", "10946087"), "uploaded again under other names");
        assert_eq!(found.cover.as_deref(), Some("https://avatars.yandex.net/get-music-content/1/2.a.3-1/400x400"));
        assert!(track(&json!({"id": "1", "title": "x", "available": false}), None).is_none());
        assert_eq!(cover(Some("evil.com/get/%%"), "400x400"), None);
    }

    fn titles<'a>(titles: impl IntoIterator<Item = &'a String>) -> String {
        titles.into_iter().cloned().collect::<Vec<_>>().join(", ")
    }

    #[test]
    fn an_artist_without_a_track_left_has_the_removed_ones() {
        let answer = json!({"artist": {"id": "5330511", "name": "FACE", "cover": {"uri": "avatars.yandex.net/get-music-content/4716681/130980d9.p.5330511/%%"},
            "counts": {"tracks": 0}}, "tracks": []});
        let albums = json!({"pager": {"page": 0, "perPage": 0, "total": 0}, "albums": []});
        let (ids, page) = artist_page(&answer, &albums, "5330511", Some(&sample()));
        assert_eq!(ids, ["600000001000087", "600000001000047", "600000001000046", "600000001000052", "600000001000093"]);
        assert_eq!(page.title.as_deref(), Some("FACE"));
        assert_eq!(page.cover.as_deref(), Some("https://avatars.yandex.net/get-music-content/4716681/130980d9.p.5330511/400x400"));
        assert_eq!(titles(page.cards.iter().map(|card| &card.title)), "SLIME, БУРГЕР");
        let (ids, page) = artist_page(&answer, &albums, "5330511", None);
        assert!(ids.is_empty() && page.cards.is_empty(), "«Без цензуры» is off");
    }

    #[test]
    fn an_artist_with_something_left_has_both() {
        let answer = json!({"artist": {"id": "5934411", "name": "DK", "cover": {}}, "tracks": ["124663095", 70281650]});
        let album = |id: i64, title: &str, year: i64, date: &str| json!({"id": id, "title": title, "year": year, "releaseDate": date, "trackCount": 6,
            "coverUri": "avatars.yandex.net/get-music-content/20840698/4774e850.a.11856084-1/%%", "available": id != 1});
        let albums = json!({"albums": [album(12676563, "Под луной", 2020, "2020-11-06T00:00:00+03:00"), album(11856084, "SYNONIM", 2020, "2020-08-21T00:00:00+03:00"),
            album(1, "Недоступный", 2020, "2020-01-01T00:00:00+03:00"), album(6947909, "Гена Букин", 2019, "2019-02-21T00:00:00+03:00"),
            album(2, "Переиздание", 2016, "2020-10-09T00:00:00+03:00")]});
        let (ids, page) = artist_page(&answer, &albums, "5934411", Some(&sample()));
        assert_eq!(ids, ["600000001000194", "600000001000195", "600000001000221", "124663095", "70281650"]);
        assert_eq!(titles(page.cards.iter().map(|card| &card.title)), "Под луной, SYNONIM, Ненаход, Гена Букин, Переиздание", "the newest first");
        assert_eq!((page.cards[1].source, page.cards[1].year, page.cards[1].count), (Source::Album, Some(2020), Some(6)));
        let again = json!({"albums": [album(41831097, "1 мая", 2022, "2022-05-01T00:00:00+03:00")]});
        let (_, page) = artist_page(&answer, &again, "7081546", Some(&sample()));
        assert_eq!(titles(page.cards.iter().map(|card| &card.title)), "Kaidan", "once and under its true name");
    }

    #[test]
    fn tracks_stand_in_the_order_of_their_ids() {
        let answer = json!({"artist": {"id": "10946087", "name": "CUPSIZE"}, "tracks": ["128462878", 142464338]});
        let page = |base: Option<&Base>| artist_page(&answer, &Value::Null, "10946087", base).0;
        assert_eq!(page(Some(&sample())), ["110945085", "600000001000045", "128462878"]);
        assert_eq!(page(None), ["128462878", "142464338"], "«Без цензуры» is off");
        let row = |id: &str| Track { key: format!("ym:{id}"), ..Track::default() };
        let mut rows = [row("9"), row("600000001000045"), row("110945085")];
        arrange(&mut rows, &["110945085".into(), "600000001000045".into()]);
        assert_eq!(rows.map(|row| row.id().to_owned()), ["110945085", "600000001000045", "9"]);
    }

    #[test]
    fn an_album_gets_its_first_order_back() {
        let base = sample();
        let item = |id: &str, title: &str| json!({"id": id, "title": title, "available": true, "coverUri": "avatars.yandex.net/get-music-content/2/a.a.1-1/%%", "albums": [{"title": "SYNONIM"}]});
        let answer = json!({"id": 11856084, "title": "SYNONIM", "year": 2020, "coverUri": "avatars.yandex.net/get-music-content/20840698/4774e850.a.11856084-1/%%",
            "volumes": [[item("99", "Новый"), item("70281650", "Интро"), item("69984549", "Всё в порядке")]]});
        let known = |ids: &[&str]| ids.iter().map(|id| base.removed(id).unwrap().clone()).collect::<Vec<_>>();
        let rows = items(&answer["volumes"][0]).iter().filter_map(|item| track(item, Some(&base)));
        let page = album_page(&answer, rows.chain(known(&["600000001000195", "600000001000194"])).collect(), "11856084", Some(&base));
        assert_eq!(titles(page.tracks.iter().map(|track| &track.title)), "Интро, По необъятной, Буду, Всё в порядке, Новый");
        assert_eq!((page.tracks[1].album.as_deref(), &page.tracks[1].cover), (Some("SYNONIM"), &page.cover), "the base has no picture of it");
        assert_eq!((page.title.as_deref(), page.total), (Some("SYNONIM"), Some(5)));

        let page = album_page(&Value::Null, known(&["600000001000052", "600000001000046", "600000001000047"]), "2000000004", Some(&base));
        assert_eq!(titles(page.tracks.iter().map(|track| &track.title)), "ПОДРУГА ПОДРУГ, РЫТЬ, ЭТО FACE");
        assert_eq!(page.title.as_deref(), Some("SLIME"));
        assert!(page.cover.unwrap().ends_with("2000000004.jpg"));
    }

    #[test]
    fn a_track_uploaded_again_takes_the_picture_of_its_album() {
        let base = sample();
        let item = |id: &str| json!({"id": id, "title": "Трек", "artists": [{"id": 8, "name": "tkzwsize"}], "albums": [{"title": "Чужой"}], "coverUri": "avatars.yandex.net/get-music-content/2/a.a.1-1/%%"});
        let answer = json!({"id": 24720439, "title": "М******", "coverUri": "avatars.yandex.net/get-music-content/17659240/6634021c.a.24720439-4/%%"});
        let rows = ["110945099", "110945085"].iter().filter_map(|id| track(&item(id), Some(&base)));
        let page = album_page(&answer, rows.chain(base.removed("600000001000045").cloned()).collect(), "24720439", Some(&base));
        let [again, removed, ordinary] = &page.tracks[..] else { panic!("three tracks") };
        assert_eq!((again.title.as_str(), again.artist.as_str(), again.album.as_deref()), ("Папик", "CUPSIZE", Some("Малышка")));
        assert_eq!((&again.cover, &again.cover_large), (&page.cover, &None), "and nothing of the stranger's in the big player");
        assert!(again.cover.as_ref().unwrap().ends_with("2000000004.png") && removed.cover == again.cover);
        assert_eq!((ordinary.id(), ordinary.album.as_deref()), ("110945099", Some("Чужой")));
        assert!(ordinary.cover_large.as_ref().unwrap().ends_with("/a.a.1-1/1000x1000"), "what the base does not name keeps its own");
    }

    #[test]
    fn a_search_has_tracks_and_artists() {
        let answer = json!({"tracks": {"results": [{"id": 119890662, "title": "FACE", "available": true, "artists": [{"id": 1, "name": "Кто-то"}]}]},
            "artists": {"results": [{"id": 305418, "name": "Face", "cover": {"uri": "avatars.yandex.net/get-music-content/98892/a499220b.a.4767255-1/%%"}, "counts": {"tracks": 99}}]}});
        let base = sample();
        let page = search_page(&answer, "face", Some(&base));
        assert_eq!(titles(page.tracks.iter().map(|track| &track.title)), "ЭТО FACE, FACE, Гоша рубчинский, РЫТЬ, ПОДРУГА ПОДРУГ, БУРГЕР");
        assert_eq!(page.cards.iter().map(|card| card.id.as_str()).collect::<Vec<_>>(), ["5330511", "305418"]);
        let page = search_page(&answer, "face", None);
        assert_eq!((page.tracks.len(), page.cards.len()), (1, 1), "«Без цензуры» is off");
        let shown = json!({"artists": {"results": [{"id": "5330511", "name": "FACE"}]}});
        assert_eq!(search_page(&shown, "face", Some(&base)).cards.len(), 1, "once, when Yandex shows the artist too");
    }

    #[test]
    fn yandex_never_hears_of_a_removed_track() {
        assert!(id_of(sample().removed("600000001000047").unwrap()).is_err());
        assert_eq!(id_of(&Track { key: "ym:28123935".into(), ..Track::default() }).unwrap(), "28123935");
        assert!(number("5330511").is_ok() && number("5330511/x").is_err() && number("").is_err());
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
