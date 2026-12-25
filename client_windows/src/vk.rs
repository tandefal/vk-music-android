//! VK Music through the API of the VK website, signed by the cookies the sign-in window has left in WebView2.
//! The requests are those of `VkMusicListClient.kt`.

use crate::audio::Link;
use crate::lyrics::{Line, Lyrics};
use crate::model::*;
use crate::{install, net, re, window};
use reqwest::{Client, Url};
use serde_json::Value;
use std::collections::HashMap;
use std::sync::OnceLock;
use tauri::{AppHandle, Manager};
use tokio::sync::Mutex;

pub const TOKEN_URL: &str = "https://login.vk.ru/?act=web_token";
const API: &str = "https://web.api.vk.ru/method";
const VERSION: &str = "5.291";
const CLIENT: &str = "7879029";
const MOBILE: &str = "https://m.vk.ru";
/// Only the full website shows words, so VK may refuse them to the token of the mobile one.
const SITE_CLIENT: &str = "6287487";
const SITE: &str = "https://vk.ru";
const NO_LYRICS: i64 = 104;
/// «Россия: Топ-100» of VK Music.
const CHART: &str = "-147845620_2735_c3c868612654f6a991";
/// DASH streams come from vkuser and okcdn, MP3 files and HLS parts from vkuseraudio.
const AUDIO_HOSTS: &[&str] = &["vkuser.net", "okcdn.ru", "vkuseraudio.ru", "vkuseraudio.net"];
/// One request covers about an hour of the mix, so the stream rarely asks VK for more.
const MIX_BATCH: usize = 20;
/// The first page comes fast, the ones after it are long: a big collection takes fewer requests.
const FIRST_PAGE: usize = 200;
const PAGE: usize = 1000;

struct User {
    id: i64,
    name: String,
}

pub struct Vk {
    http: Client,
    /// The browser VK has given the cookies to.
    pub agent: OnceLock<String>,
    token: Mutex<Option<String>>,
    user: Mutex<Option<User>>,
    /// The copy VK made in My Music of each track added in this session, by the key of the track.
    copies: Mutex<HashMap<String, String>>,
}

type Params<'a> = Vec<(&'a str, String)>;

impl Vk {
    pub fn new() -> Self {
        let http = net::builder().build().expect("HTTP client");
        Self { http, agent: OnceLock::new(), token: Mutex::default(), user: Mutex::default(), copies: Mutex::default() }
    }

    /// The name of the account. VK gives a token only to those who are signed in, so there is an account even when it does not
    /// tell the name.
    pub async fn account(&self, app: &AppHandle) -> Result<String> {
        self.token(app).await?;
        if let Err(error) = self.me(app).await
            && error.kind == Kind::Login
        {
            return Err(error);
        }
        let name = self.user.lock().await.as_ref().map(|user| user.name.clone());
        Ok(name.filter(|name| !name.is_empty()).unwrap_or_else(|| "Аккаунт VK".into()))
    }

    /// What is known about the account, after it has changed.
    pub async fn forget(&self) {
        *self.token.lock().await = None;
        *self.user.lock().await = None;
        self.copies.lock().await.clear();
    }

    async fn me(&self, app: &AppHandle) -> Result<i64> {
        if let Some(user) = &*self.user.lock().await {
            return Ok(user.id);
        }
        let answer = self.call(app, "users.get", vec![]).await?;
        let user = &answer[0];
        let id = user["id"].as_i64().ok_or_else(|| Error::fault("VK не назвал аккаунт"))?;
        let name = [&user["first_name"], &user["last_name"]].into_iter().filter_map(text).collect::<Vec<_>>().join(" ");
        *self.user.lock().await = Some(User { id, name });
        Ok(id)
    }

    pub async fn list(&self, app: &AppHandle, source: Source, query: &str, cursor: Option<&str>) -> Result<Page> {
        let offset: usize = cursor.and_then(|cursor| cursor.parse().ok()).unwrap_or(0);
        match source {
            Source::Mix => {
                // 0 starts the stream anew, 1 continues the one VK is already serving.
                let append = if offset > 0 { "1" } else { "0" };
                let params = vec![("mix_id", "common".into()), ("count", MIX_BATCH.to_string()), ("append", append.into())];
                let tracks = tracks(&self.call(app, "audio.getStreamMixAudios", params).await?);
                let next = (!tracks.is_empty()).then(|| (offset + tracks.len()).to_string());
                Ok(Page { tracks, next, total: None })
            }
            Source::Collection => self.audios(app, vec![], offset).await,
            Source::Chart => {
                let page = self.audios(app, playlist_params(CHART)?, offset).await?;
                Ok(Page { next: None, ..page })
            }
            Source::Playlist => self.audios(app, playlist_params(query)?, offset).await,
            Source::Search => {
                let params = vec![("query", query.into()), ("need_blocks", "1".into()), ("screen_ref", "search_music_service".into())];
                let tracks = found(&self.call(app, "catalog.getAudioSearch", params).await?);
                Ok(Page { tracks, ..Page::default() })
            }
        }
    }

    async fn audios(&self, app: &AppHandle, mut params: Params<'_>, offset: usize) -> Result<Page> {
        let size = if offset == 0 { FIRST_PAGE } else { PAGE };
        params.extend([("count", size.to_string()), ("offset", offset.to_string())]);
        let answer = self.call(app, "audio.get", params).await?;
        // The next page starts after every track VK counted, also those left out here.
        let (count, end) = (answer["count"].as_u64().unwrap_or(0), offset + items(&answer["items"]).len());
        let next = (end > offset && (end as u64) < count).then(|| end.to_string());
        Ok(Page { tracks: tracks(&answer["items"]), next, total: Some(count) })
    }

    /// The playlists and albums of the account, its own and the ones it added.
    pub async fn playlists(&self, app: &AppHandle) -> Result<Vec<Playlist>> {
        let owner = self.me(app).await?;
        let answer = self.call(app, "audio.getPlaylists", vec![("owner_id", owner.to_string()), ("count", "100".into())]).await?;
        Ok(items(&answer["items"]).iter().filter_map(playlist).collect())
    }

    /// `copy` is the track as the loaded part of My Music has it.
    pub async fn like(&self, app: &AppHandle, track: &Track, copy: Option<String>, add: bool) -> Result<()> {
        if add {
            let (owner, id) = split_key(&track.key)?;
            if owner == self.me(app).await?.to_string() {
                // Just taken out of My Music: VK puts it back at its place, as the plus of its website does.
                let params = vec![("owner_id", owner.into()), ("audio_id", id.into())];
                let answer = self.call(app, "audio.restore", params).await?;
                let back = answer["owner_id"].as_i64().zip(answer["id"].as_i64()).map(|(owner, id)| format!("{owner}_{id}"));
                return if back.as_ref() == Some(&track.key) { Ok(()) } else { Err(Error::fault("VK не вернул трек")) };
            }
            let mut params = vec![("owner_id", owner.into()), ("audio_id", id.into())];
            params.extend(access(track).map(|key| ("access_key", key.to_owned())));
            let answer = self.call(app, "audio.add", params).await?;
            let added = &answer["items"][0];
            let (owner, id) = (added["new_owner_id"].as_i64().unwrap_or(0), added["new_audio_id"].as_i64().unwrap_or(0));
            if owner == 0 || id <= 0 || answer["errors_count"].as_i64().unwrap_or(0) != 0 {
                return Err(Error::fault("VK не добавил трек"));
            }
            self.copies.lock().await.insert(track.key.clone(), format!("{owner}_{id}"));
            return Ok(());
        }
        let known = self.copies.lock().await.remove(&track.key).or(copy);
        let key = match known {
            Some(key) => key,
            // A track liked elsewhere: the tracks added last are on the first page.
            None => (self.audios(app, vec![], 0).await?.tracks.into_iter().find(|saved| saved.same(track)))
                .map(|saved| saved.key)
                .ok_or_else(|| Error::fault("Этого трека нет среди последних в «Моей музыке»"))?,
        };
        let (owner, id) = split_key(&key)?;
        let answer = self.call(app, "audio.delete", vec![("owner_id", owner.into()), ("audio_id", id.into())]).await?;
        // 1, or since API 5.289 the keys it took out.
        if answer.as_i64() == Some(1) || items(&answer["audio_ids"]).iter().any(|deleted| deleted.as_str() == Some(&key)) {
            Ok(())
        } else {
            Err(Error::fault("VK не убрал трек"))
        }
    }

    pub async fn link(&self, app: &AppHandle, track: &Track) -> Result<Link> {
        let answer = self.call(app, "audio.getById", vec![("audios", audio_id(track)?)]).await?;
        let audio = &answer[0];
        if self::track(audio).is_none_or(|found| found.key != track.key) {
            return Err(Error::fault("Этот трек недоступен в VK"));
        }
        let expected = audio["duration"].as_u64().unwrap_or(0) * 1000;
        let links = links(audio);
        let mut failure = None;
        for url in links.iter().filter(|link| link.0 == Format::Dash).map(|link| &link.1) {
            match self.manifest(url, expected).await {
                Ok(Some(file)) => return Ok(self.found(file)),
                Ok(None) => {}
                // Another link may work; with none left, this error tells why the track did not play.
                Err(error) => failure = failure.or(Some(error)),
            }
        }
        let format = |wanted| links.iter().find(|link| link.0 == wanted).map(|link| link.1.clone());
        // Lossless goes last as the heaviest.
        match format(Format::File).or_else(|| format(Format::Lossless)) {
            Some(file) => Ok(self.found(file)),
            None => match format(Format::Hls) {
                Some(playlist) => Ok(Link { hls: true, ..self.found(playlist) }),
                None => Err(failure.unwrap_or_else(|| Error::fault("VK не дал ссылку на этот трек"))),
            },
        }
    }

    fn found(&self, url: Url) -> Link {
        Link::new(self.http.clone(), url, AUDIO_HOSTS, self.agent())
    }

    async fn manifest(&self, url: &Url, expected: u64) -> Result<Option<Url>> {
        let response = net::get(&self.http, url, AUDIO_HOSTS, self.agent(), None).await?;
        if response.status() != 200 {
            return Err(Error::fault("VK не отдал описание трека"));
        }
        let xml = net::read(response, 256_000).await?;
        manifest_file(&String::from_utf8_lossy(&xml), url, expected)
    }

    /// The words of a track, or None when VK has none.
    pub async fn lyrics(&self, app: &AppHandle, track: &Track) -> Result<Option<Lyrics>> {
        let params = vec![("audio_id", audio_id(track)?)];
        let answer = match self.request(app, "audio.getLyrics", params.clone()).await? {
            Ok(answer) => answer,
            Err(NO_LYRICS) => return Ok(None),
            Err(code) if is_limit(code) => return Err(refused(code)),
            Err(code) => {
                let token = self.fetch_token(&cookies(app)?, SITE_CLIENT, "1", SITE).await?.ok_or_else(|| refused(code))?;
                let mut form = params;
                form.push(("access_token", token));
                let url = format!("{API}/audio.getLyrics?v={VERSION}&client_id={SITE_CLIENT}");
                let mut answer = self.post(&url, &form, None, SITE).await?;
                match answer["error"]["error_code"].as_i64() {
                    Some(NO_LYRICS) => return Ok(None),
                    Some(code) => return Err(refused(code)),
                    None => answer["response"].take(),
                }
            }
        };
        Ok(words(&answer["lyrics"]))
    }

    async fn call(&self, app: &AppHandle, method: &str, params: Params<'_>) -> Result<Value> {
        self.request(app, method, params).await?.map_err(refused)
    }

    /// The answer or the code of VK's refusal; an expired token is replaced once.
    async fn request(&self, app: &AppHandle, method: &str, mut params: Params<'_>) -> Result<std::result::Result<Value, i64>> {
        let url = format!("{API}/{method}?v={VERSION}&client_id={CLIENT}&vk_platform=mvk");
        for _ in 0..2 {
            let token = self.token(app).await?;
            params.push(("access_token", token.clone()));
            let mut answer = self.post(&url, &params, None, MOBILE).await?;
            params.pop();
            match answer["error"]["error_code"].as_i64() {
                None => return Ok(Ok(answer["response"].take())),
                Some(5) => {
                    let mut current = self.token.lock().await;
                    if current.as_ref() == Some(&token) {
                        *current = None;
                    }
                }
                Some(code) => return Ok(Err(code)),
            }
        }
        Err(Error::login("VK"))
    }

    async fn token(&self, app: &AppHandle) -> Result<String> {
        // Held while asking, so the lists of a screen that load at once share one token.
        let mut token = self.token.lock().await;
        if token.is_none() {
            *token = self.fetch_token(&cookies(app)?, CLIENT, VERSION, MOBILE).await?;
        }
        token.clone().ok_or_else(|| Error::login("VK"))
    }

    /// None when the cookies hold no sign-in.
    pub async fn fetch_token(&self, cookies: &str, client: &str, version: &str, origin: &str) -> Result<Option<String>> {
        if cookies.is_empty() {
            return Ok(None);
        }
        let answer = self.post(TOKEN_URL, &[("app_id", client.into()), ("version", version.into())], Some(cookies), origin).await?;
        Ok(text_whole(&answer["data"]["access_token"]))
    }

    /// Whether `cookies` of the sign-in window belong to an account.
    pub async fn accepts(&self, cookies: &str) -> bool {
        matches!(self.fetch_token(cookies, CLIENT, VERSION, MOBILE).await, Ok(Some(_)))
    }

    async fn post(&self, url: &str, form: &[(&str, String)], cookies: Option<&str>, origin: &str) -> Result<Value> {
        let mut request = (self.http.post(url).form(form))
            .header("User-Agent", self.agent())
            .header("Origin", origin)
            .header("Referer", format!("{origin}/"));
        if let Some(cookies) = cookies {
            request = request.header("Cookie", cookies);
        }
        let response = request.send().await?;
        if response.status() != 200 {
            return Err(Error::refusal(format!("VK не ответил (HTTP {})", response.status().as_u16())));
        }
        Ok(serde_json::from_slice(&net::read(response, 8_000_000).await?)?)
    }

    fn agent(&self) -> &str {
        self.agent.get().map_or("Mozilla/5.0", String::as_str)
    }
}

/// What WebView2 would send to the address that gives tokens.
pub fn cookies(app: &AppHandle) -> Result<String> {
    let window = [window::MAIN, install::WINDOW].iter().find_map(|label| app.get_webview_window(label));
    let window = window.ok_or_else(|| Error::fault("Окно закрыто"))?;
    let url = Url::parse(TOKEN_URL).expect("token address");
    let cookies = window.cookies_for_url(url).map_err(|error| Error::fault(format!("Нет доступа к cookies: {error}")))?;
    Ok(cookies.iter().map(|cookie| format!("{}={}", cookie.name(), cookie.value())).collect::<Vec<_>>().join("; "))
}

/// Too many requests and the captcha: about the account, so another token does not help.
fn is_limit(code: i64) -> bool {
    matches!(code, 6 | 9 | 14 | 29)
}

fn refused(code: i64) -> Error {
    Error::refusal(match code {
        6 | 9 | 29 => "VK ограничил число запросов. Подождите минуту и повторите".into(),
        14 => "VK просит пройти проверку. Подождите несколько минут и повторите".into(),
        _ => format!("VK отклонил запрос (код {code})"),
    })
}

fn text_whole(value: &Value) -> Option<String> {
    value.as_str().filter(|text| !text.is_empty()).map(str::to_owned)
}

fn split_key(key: &str) -> Result<(&str, &str)> {
    if re!(r"^-?\d+_\d+$").is_match(key) { key.split_once('_') } else { None }.ok_or_else(|| Error::fault("Неверный номер трека VK"))
}

fn access(track: &Track) -> Option<&str> {
    track.access_key.as_deref().filter(|key| re!("^[a-zA-Z0-9]{1,100}$").is_match(key))
}

/// The key of a track with the access key VK asks of some tracks.
fn audio_id(track: &Track) -> Result<String> {
    split_key(&track.key)?;
    Ok(access(track).map_or_else(|| track.key.clone(), |access| format!("{}_{access}", track.key)))
}

/// A playlist is known by "owner_id" with an access key after it when VK gives one.
fn playlist_params(key: &str) -> Result<Params<'static>> {
    let parts = re!(r"^(-?\d+)_(\d+)(?:_([a-zA-Z0-9]{1,100}))?$").captures(key).ok_or_else(|| Error::fault("Неверный плейлист VK"))?;
    let names = ["owner_id", "playlist_id", "access_key"];
    Ok(names.into_iter().zip(1..).filter_map(|(name, at)| Some((name, parts.get(at)?.as_str().to_owned()))).collect())
}

fn tracks(list: &Value) -> Vec<Track> {
    unique(items(list).iter().filter_map(track))
}

fn track(audio: &Value) -> Option<Track> {
    let (owner, id) = (audio["owner_id"].as_i64()?, audio["id"].as_i64()?);
    let title = text(&audio["title"])?;
    if owner == 0 || id <= 0 {
        return None;
    }
    let thumb = if audio["thumb"].is_object() { &audio["thumb"] } else { &audio["album"]["thumb"] };
    Some(Track {
        key: format!("{owner}_{id}"),
        // VK keeps «Remix» or «Remastered 2014» apart from the name.
        title: text(&audio["subtitle"]).map_or(title.clone(), |version| format!("{title} ({version})")),
        artist: text(&audio["artist"]).unwrap_or_default(),
        album: text(&audio["album"]["title"]),
        cover: picture(&thumb["photo_300"]),
        cover_large: picture(&thumb["photo_600"]).or_else(|| picture(&thumb["photo_1200"])),
        duration: audio["duration"].as_u64().unwrap_or(0) * 1000,
        access_key: text(&audio["access_key"]),
        track_id: audio["track_id"].as_i64().filter(|id| *id > 0),
        liked: audio["like"].as_bool() == Some(true),
        ..Track::default()
    })
}

fn picture(link: &Value) -> Option<String> {
    link.as_str().filter(|link| link.starts_with("https://") && link.len() <= 2048).map(str::to_owned)
}

/// The tracks of a search in the order of its blocks.
fn found(answer: &Value) -> Vec<Track> {
    let catalog = &answer["catalog"];
    let all: HashMap<_, _> = tracks(&answer["audios"]).into_iter().map(|track| (track.key.clone(), track)).collect();
    let section = items(&catalog["sections"]).iter().find(|section| section["id"] == catalog["default_section"]);
    let blocks = section.map_or(&[][..], |section| items(&section["blocks"]));
    let ids = blocks.iter().flat_map(|block| items(&block["audios_ids"])).filter_map(Value::as_str);
    // An id may end with an access key.
    unique(ids.filter_map(|id| all.get(&id.splitn(3, '_').take(2).collect::<Vec<_>>().join("_")).cloned()))
}

/// One the account added from someone else opens through its `original`, which holds the tracks.
fn playlist(item: &Value) -> Option<Playlist> {
    let original = item["original"].is_object().then(|| &item["original"]);
    let source = original.unwrap_or(item);
    let id = original.map_or(&item["id"], |original| &original["playlist_id"]).as_i64()?;
    let mut key = format!("{}_{id}", source["owner_id"].as_i64()?);
    if let Some(access) = text(&source["access_key"]) {
        key = format!("{key}_{access}");
    }
    playlist_params(&key).ok()?;
    let photo = if item["photo"].is_object() { &item["photo"] } else { &item["thumbs"][0] };
    Some(Playlist { id: key, title: text(&item["title"])?, count: item["count"].as_u64(), cover: picture(&photo["photo_300"]) })
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum Format {
    Dash,
    File,
    Lossless,
    Hls,
}

/// The audio links VK gave for the track on its own hosts: `audio_streams` in its order, then `url`.
fn links(audio: &Value) -> Vec<(Format, Url)> {
    let streams = items(&audio["audio_streams"]).iter().map(|stream| (stream["type"].as_str().unwrap_or("").to_lowercase(), &stream["url"]));
    streams
        .chain([(String::new(), &audio["url"])])
        .filter_map(|(kind, link)| {
            let url = net::allowed(link.as_str()?, AUDIO_HOSTS)?;
            let name = url.path().rsplit('/').next().unwrap_or("").to_lowercase();
            let extension = name.rsplit_once('.').map_or("", |(_, extension)| extension);
            let format = match (kind.as_str(), extension) {
                ("dash", _) | (_, "mpd") => Format::Dash,
                ("hls", _) | (_, "m3u8") => Format::Hls,
                ("flac", _) | (_, "flac") => Format::Lossless,
                ("mp3" | "aac" | "m4a" | "mp4" | "ogg" | "opus" | "webm", _) => Format::File,
                (_, "mp3" | "aac" | "m4a" | "mp4" | "ogg" | "opus" | "webm") => Format::File,
                _ => return None,
            };
            Some((format, url))
        })
        .collect()
}

/// The one audio file of a DASH stream, or None when it comes only in parts. AAC-LC goes first, then the best sound.
fn manifest_file(xml: &str, base: &Url, expected: u64) -> Result<Option<Url>> {
    let invalid = || Error::fault("VK прислал неверное описание трека");
    let document = roxmltree::Document::parse(xml).map_err(|_| invalid())?;
    let root = document.root_element();
    if !root.has_tag_name_local("MPD") || root.attribute("type").is_some_and(|kind| kind != "static") {
        return Err(invalid());
    }
    if root.descendants().any(|node| node.has_tag_name_local("ContentProtection")) {
        return Err(Error::fault("Этот трек защищён от воспроизведения"));
    }
    if root.children().filter(|node| node.has_tag_name_local("Period")).count() != 1 {
        return Ok(None);
    }
    let duration = root.attribute("mediaPresentationDuration").and_then(iso_ms).ok_or_else(invalid)?;
    // VK can give a preview instead of the track.
    if expected == 0 || duration.abs_diff(expected) > 2_000 {
        return Err(Error::fault("VK отдаёт только часть этого трека"));
    }
    let mut best: Option<((bool, i64), String)> = None;
    for node in root.descendants().filter(|node| node.has_tag_name_local("Representation")) {
        let inherited = |name| node.attribute(name).or_else(|| node.parent()?.attribute(name));
        let child = |name| node.children().find(|child| child.has_tag_name_local(name));
        let link = child("BaseURL").and_then(|base| base.text()).map(str::trim).filter(|link| !link.is_empty());
        let (Some(link), Some(_), Some(true)) = (link, child("SegmentBase"), inherited("mimeType").map(|mime| mime.starts_with("audio/"))) else {
            continue;
        };
        let bandwidth = node.attribute("bandwidth").and_then(|value| value.parse().ok()).unwrap_or(0);
        let rank = (inherited("codecs") == Some("mp4a.40.2"), bandwidth);
        if best.as_ref().is_none_or(|(known, _)| rank > *known) {
            best = Some((rank, link.to_owned()));
        }
    }
    let Some(url) = best.and_then(|(_, link)| net::allowed(base.join(&link).ok()?.as_str(), AUDIO_HOSTS)) else {
        return Ok(None);
    };
    if url.query_pairs().any(|(name, _)| name == "bytes") {
        return Err(Error::fault("VK отдаёт только часть этого трека"));
    }
    Ok(Some(url))
}

trait LocalName {
    fn has_tag_name_local(&self, name: &str) -> bool;
}

impl LocalName for roxmltree::Node<'_, '_> {
    fn has_tag_name_local(&self, name: &str) -> bool {
        self.is_element() && self.tag_name().name() == name
    }
}

/// "PT3M25.5S" in milliseconds.
fn iso_ms(text: &str) -> Option<u64> {
    let parts = re!(r"^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?$").captures(text)?;
    let part = |at| parts.get(at).map_or(Some(0.0), |value| value.as_str().parse::<f64>().ok());
    Some(((part(1)? * 3600.0 + part(2)? * 60.0 + part(3)?) * 1000.0).round() as u64).filter(|ms| *ms > 0)
}

/// Lines with their times in milliseconds or, for some tracks, only the text.
fn words(lyrics: &Value) -> Option<Lyrics> {
    let line = |value: &Value| value.as_str().unwrap_or("").trim().to_owned();
    let lines: Vec<Line> = match lyrics["timestamps"].as_array() {
        // A pause in the singing has times but no line.
        Some(timed) => timed.iter().map(|item| Line { text: line(&item["line"]), start: Some(item["begin"].as_u64().unwrap_or(0)) }).collect(),
        None => items(&lyrics["text"]).iter().map(|item| Line { text: line(item), start: None }).collect(),
    };
    lines.iter().any(|line| !line.text.is_empty()).then_some(lines)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn reads_a_track() {
        let audio = json!({"owner_id": -1, "id": 5, "title": " Ночь ", "subtitle": "Remix", "artist": "Кто-то", "duration": 61, "track_id": 77, "like": true,
            "album": {"title": "Альбом", "thumb": {"photo_300": "https://a.userapi.com/1", "photo_600": "https://a.userapi.com/2"}}});
        let track = track(&audio).unwrap();
        assert_eq!((track.key.as_str(), track.title.as_str(), track.duration), ("-1_5", "Ночь (Remix)", 61_000));
        assert_eq!((track.album.as_deref(), track.cover_large.as_deref()), (Some("Альбом"), Some("https://a.userapi.com/2")));
        assert!(track.liked);
        assert!(super::track(&json!({"owner_id": 1, "id": 0, "title": "x"})).is_none());
    }

    #[test]
    fn search_keeps_the_order_of_blocks() {
        let audio = |id: i64| json!({"owner_id": 1, "id": id, "title": format!("t{id}")});
        let answer = json!({"audios": [audio(1), audio(2), audio(3)], "catalog": {"default_section": "s", "sections": [
            {"id": "other", "blocks": [{"audios_ids": ["1_3"]}]},
            {"id": "s", "blocks": [{"audios_ids": ["1_2_abc"]}, {}, {"audios_ids": ["1_1", "1_2"]}]}]}});
        assert_eq!(found(&answer).iter().map(|track| track.key.as_str()).collect::<Vec<_>>(), ["1_2", "1_1"]);
    }

    #[test]
    fn an_added_playlist_opens_through_its_original() {
        let item = json!({"id": 9, "owner_id": 5, "title": "Чужой", "count": 3, "original": {"playlist_id": 2, "owner_id": -7, "access_key": "ab"},
            "thumbs": [{"photo_300": "https://a.userapi.com/c"}]});
        assert_eq!(playlist(&item).unwrap().id, "-7_2_ab");
        assert_eq!(playlist_params("-7_2_ab").unwrap().len(), 3);
        assert!(playlist_params("7_2; drop").is_err());
    }

    #[test]
    fn picks_the_best_aac_file_of_a_manifest() {
        let base = Url::parse("https://vkvd1.okcdn.ru/video.mpd").unwrap();
        let xml = |duration: &str, extra: &str| format!(
            r#"<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="{duration}"><Period>
            <AdaptationSet mimeType="audio/mp4" codecs="mp4a.40.2">{extra}
            <Representation bandwidth="128000"><BaseURL>/?a=1&amp;b=low</BaseURL><SegmentBase indexRange="1-2"/></Representation>
            <Representation bandwidth="256000"><BaseURL>/?a=1&amp;b=high</BaseURL><SegmentBase indexRange="1-2"/></Representation>
            <Representation bandwidth="900000" codecs="flac"><BaseURL>/?b=flac</BaseURL><SegmentBase/></Representation></AdaptationSet></Period></MPD>"#);
        let file = manifest_file(&xml("PT3M25.5S", ""), &base, 205_000).unwrap().unwrap();
        assert_eq!(file.as_str(), "https://vkvd1.okcdn.ru/?a=1&b=high");
        assert!(manifest_file(&xml("PT30S", ""), &base, 205_000).is_err(), "a preview");
        assert!(manifest_file(&xml("PT3M25S", "<ContentProtection/>"), &base, 205_000).is_err(), "DRM");
        assert!(manifest_file("<!DOCTYPE x [<!ENTITY a 'b'>]><MPD/>", &base, 1).is_err(), "a DTD");
    }

    #[test]
    fn sorts_links_by_format() {
        let audio = json!({"audio_streams": [{"type": "dash", "url": "https://vkvd1.okcdn.ru/x"}, {"type": "flac", "url": "https://a.vkuser.net/f"}],
            "url": "https://cs1.vkuseraudio.ru/s/v1/a.mp3?extra=1"});
        assert_eq!(links(&audio).iter().map(|link| link.0).collect::<Vec<_>>(), [Format::Dash, Format::Lossless, Format::File]);
        assert!(links(&json!({"url": "https://evil.com/a.mp3"})).is_empty());
    }

    #[test]
    fn reads_words_with_and_without_times() {
        let timed = words(&json!({"timestamps": [{"line": "а", "begin": 100}, {"line": null, "begin": 200}]})).unwrap();
        assert_eq!((timed[0].start, timed[1].text.as_str()), (Some(100), ""));
        assert_eq!(words(&json!({"text": ["а", ""]})).unwrap()[0].start, None);
        assert!(words(&json!({"text": [""]})).is_none());
    }
}
