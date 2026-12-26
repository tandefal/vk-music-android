//! YouTube through the unofficial API of its website and apps. The requests are those of `YouTubeMusicClient.kt`.
//! Without the cookies of a sign-in it serves a guest.

use crate::audio::Link;
use crate::model::*;
use crate::transport::Transport;
use crate::{net, re};
use base64::{Engine, prelude::BASE64_URL_SAFE_NO_PAD};
use reqwest::{Client, RequestBuilder, Response, Url};
use serde_json::{Value, json};
use sha1::{Digest, Sha1};
use std::path::PathBuf;
use std::sync::{Mutex, RwLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub const LOGIN_URL: &str = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F";
pub const SITE: &str = "https://www.youtube.com";
const APP_HOST: &str = "youtubei.googleapis.com";
const AUDIO_HOSTS: &[&str] = &["googlevideo.com"];
const COVER_HOSTS: &[&str] = &["googleusercontent.com", "ggpht.com", "ytimg.com"];
const BROWSER: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36";
/// The answer to the cookie question of the EU, which the site otherwise asks instead of answering.
const CONSENT: &str = "SOCS=CAI";
/// The playlist YouTube keeps the likes in.
const LIKES: &str = "LL";
/// Starts the id of the playlist that is the radio of a track.
const RADIO: &str = "RD";
const AAC: i64 = 140;
const VIDEO: i64 = 18;

const SILENT: &str = "Сервер YouTube с этим треком не отвечает";
const REFUSED: &str = "YouTube не разрешил воспроизведение";
const OUTDATED: &str = "YouTube больше не отдаёт звук этой версии приложения. Обновите приложение";

/// An app as YouTube knows it. The first ones give plain audio links without an account, the last one gives the sound only
/// with a picture. YouTube shuts such apps out one by one. When nothing plays any more, take new values from yt-dlp
/// (extractor/youtube/_base.py) or NewPipeExtractor (ClientsConstants.java), for Android as well.
struct App {
    host: &'static str,
    agent: &'static str,
    client: &'static str,
    number: Option<&'static str>,
    format: Option<&'static str>,
}

const APPS: [App; 3] = [
    App {
        host: "www.youtube.com",
        agent: "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15",
        client: r#"{"clientName":"VISIONOS","clientVersion":"0.1","deviceMake":"Apple","deviceModel":"RealityDevice14,1","osName":"VISION_OS","osVersion":"1.3","platform":"MOBILE","hl":"en"}"#,
        number: Some("101"),
        format: Some("1"),
    },
    App {
        host: APP_HOST,
        agent: "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; GB)",
        client: r#"{"clientName":"VISIONOS","clientVersion":"1.04","deviceMake":"Apple","deviceModel":"RealityDevice17,1","osName":"visionOS","osVersion":"26.6.0.23O770","platform":"MOBILE","clientScreen":"WATCH","hl":"en-GB","gl":"GB","utcOffsetMinutes":0}"#,
        number: None,
        format: Some("2"),
    },
    App {
        host: "www.youtube.com",
        agent: "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        client: r#"{"clientName":"IOS_PRODUCER","clientVersion":"0.147.945","deviceMake":"Apple","deviceModel":"iPhone16,2","osName":"iPhone","osVersion":"18.3.2.22D82","hl":"en"}"#,
        number: Some("92"),
        format: None,
    },
];

/// YouTube knows a browser by its visitor id. All pages of a list must go to the same one, or its tracks repeat; so the apps,
/// whose guest is replaced at every refusal, have a guest of their own.
#[derive(Default)]
struct Visitors {
    guest: Option<String>,
    app: Option<String>,
    account: Option<String>,
}

pub struct Youtube {
    transport: Transport,
    cookies: RwLock<Option<String>>,
    visitors: Mutex<Visitors>,
}

impl Youtube {
    /// `folder` is where the way to YouTube is remembered.
    pub fn new(cookies: Option<String>, folder: PathBuf) -> Self {
        Self { transport: Transport::new(folder), cookies: RwLock::new(cookies), visitors: Mutex::default() }
    }

    pub fn signed_in(&self) -> bool {
        self.cookies.read().unwrap().is_some()
    }

    pub fn sign(&self, cookies: Option<String>) {
        *self.cookies.write().unwrap() = cookies;
        *self.visitors.lock().unwrap() = Visitors::default();
    }

    fn account_cookies(&self) -> Result<String> {
        self.cookies.read().unwrap().clone().ok_or_else(|| Error::login("YouTube"))
    }

    pub async fn account(&self) -> Result<String> {
        let answer = self.call("account/account_menu", json!({}), Some(self.account_cookies()?)).await?;
        find(&answer, &["accountName"]).first().and_then(|name| words(name)).ok_or_else(|| Error::fault("YouTube не назвал аккаунт"))
    }

    pub async fn playlists(&self) -> Result<Vec<Card>> {
        let cookies = self.account_cookies()?;
        let mut found: Vec<Card> = Vec::new();
        let mut body = json!({ "browseId": "FEplaylists" });
        loop {
            let answer = self.call("browse", body, Some(cookies.clone())).await?;
            let known = found.len();
            for playlist in playlists(&answer) {
                if found.iter().all(|known| known.id != playlist.id) {
                    found.push(playlist);
                }
            }
            match continuation(&answer).filter(|_| found.len() > known) {
                Some(next) => body = json!({ "continuation": next }),
                None => break,
            }
        }
        // The likes are «Моя музыка» here, and «Смотреть позже» is not about music.
        found.retain(|playlist| playlist.id != LIKES && playlist.id != "WL");
        Ok(found)
    }

    pub async fn list(&self, source: Source, query: &str, cursor: Option<&str>) -> Result<Page> {
        if cursor.is_some_and(|cursor| !is_token(cursor)) {
            return Err(Error::fault("Неверная страница YouTube"));
        }
        let cookies = self.cookies.read().unwrap().clone();
        match (source, cursor) {
            (Source::Search, None) => self.search(query).await,
            // The charts of YouTube Music are closed to guests, so ordinary YouTube is asked for music.
            (Source::Chart, None) => self.search("music").await,
            (Source::Search | Source::Chart, Some(next)) => Ok(videos(&self.call("search", json!({ "continuation": next }), None).await?)),
            (Source::Collection, _) => self.playlist(LIKES, cursor, Some(self.account_cookies()?)).await,
            (Source::Playlist, _) => self.playlist(query, cursor, cookies).await,
            (Source::Mix, Some(next)) => self.radio(next.strip_prefix(RADIO).unwrap_or(next)).await,
            (Source::Mix, None) => {
                let start = self.search("music").await?.tracks;
                // Another one at every start.
                let at = now() as usize % start.len().max(1);
                self.radio(start.get(at).ok_or_else(|| Error::fault("YouTube не нашёл музыку"))?.id()).await
            }
            (Source::Artist | Source::Album | Source::Person, _) => Err(Error::fault("На YouTube этого нет")),
        }
    }

    async fn search(&self, query: &str) -> Result<Page> {
        // «Видео» only: the other kinds of results do not play.
        Ok(videos(&self.call("search", json!({ "query": query, "params": "EgIQAQ==" }), None).await?))
    }

    async fn playlist(&self, id: &str, next: Option<&str>, cookies: Option<String>) -> Result<Page> {
        if !re!("^[A-Za-z0-9_-]{2,120}$").is_match(id) {
            return Err(Error::fault("Неверный плейлист YouTube"));
        }
        let body = next.map_or_else(|| json!({ "browseId": format!("VL{id}") }), |next| json!({ "continuation": next }));
        Ok(videos(&self.call("browse", body, cookies).await?))
    }

    /// The endless radio of a video; where YouTube ends it, the radio of its last track goes on.
    async fn radio(&self, id: &str) -> Result<Page> {
        let id = checked(id)?;
        let body = json!({ "videoId": id, "playlistId": format!("{RADIO}{id}") });
        let cookies = self.cookies.read().unwrap().clone();
        let tracks = queue(&self.call("next", body, cookies).await?);
        let next = tracks.last().map(|track| format!("{RADIO}{}", track.id()));
        Ok(Page { tracks, next, ..Page::default() })
    }

    pub async fn like(&self, track: &Track, add: bool) -> Result<()> {
        let body = json!({ "target": { "videoId": checked(track.id())? } });
        self.call(if add { "like/like" } else { "like/removelike" }, body, Some(self.account_cookies()?)).await?;
        Ok(())
    }

    /// The account stays out of it: the apps that get plain links have no sign-in.
    pub async fn link(&self, track: &Track) -> Result<Link> {
        let id = checked(track.id())?;
        let mut failure = None;
        for app in &APPS {
            match self.ask(app, id).await {
                Ok(link) => return Ok(link),
                // A lost connection would fail the next app as well, and the servers of the video are the same for all of them.
                Err(error) if error.kind == Kind::Network || error.message == SILENT => return Err(error),
                Err(error) => {
                    // The distrust sticks to the guest, so the next app comes as a new one.
                    self.visitors.lock().unwrap().app = None;
                    failure = failure.or(Some(error));
                }
            }
        }
        Err(failure.unwrap_or_else(|| Error::refusal(REFUSED)))
    }

    async fn ask(&self, app: &App, id: &str) -> Result<Link> {
        let known = self.visitors.lock().unwrap().app.clone();
        let guest = match known {
            Some(guest) => guest,
            None => self.new_visitor().await?,
        };
        self.visitors.lock().unwrap().app = Some(guest.clone());

        let mut client: Value = serde_json::from_str(app.client).expect("client");
        client["visitorData"] = guest.clone().into();
        let more = if app.host == APP_HOST { format!("&t={}&id={id}", random(12)) } else { String::new() };
        let origin = format!("https://{}", app.host);
        let version = client["clientVersion"].as_str().unwrap_or("").to_owned();
        let mut headers = vec![("User-Agent", app.agent.to_owned()), ("X-Goog-Visitor-Id", guest)];
        headers.extend(app.format.map(|format| ("X-Goog-Api-Format-Version", format.to_owned())));
        if let Some(number) = app.number {
            headers.extend([("X-YouTube-Client-Name", number.to_owned()), ("X-YouTube-Client-Version", version)]);
            headers.extend([("Origin", origin.clone()), ("X-Origin", origin.clone()), ("Referer", format!("{origin}/"))]);
        }
        let body = json!({ "context": { "client": client }, "videoId": id, "cpn": random(16), "contentCheckOk": true, "racyCheckOk": true });
        let answer = match self.post(&format!("{origin}/youtubei/v1/player?prettyPrint=false{more}"), headers, body).await? {
            Ok(answer) => answer,
            Err(403 | 429) => return Err(Error::refusal(REFUSED)),
            Err(code) if code < 500 => return Err(Error::refusal(OUTDATED)),
            Err(code) => return Err(Error::refusal(format!("YouTube не ответил (HTTP {code})"))),
        };
        let format = pick_audio(&answer, id)?;
        let url = format["url"].as_str().and_then(plain_link).ok_or_else(|| Error::refusal(OUTDATED))?;
        // A distrusted guest gets only about the first megabyte, then HTTP 403. A byte from behind it tells before the track starts.
        let end = format["contentLength"].as_str().and_then(|length| length.parse::<u64>().ok()).unwrap_or(u64::MAX) - 1;
        let probe = end.min(1_100_000);
        let mut link = Link::new(self.transport.client().await?, url, AUDIO_HOSTS, app.agent);
        loop {
            let answer = net::get(&link.http, &link.url, link.hosts, &link.agent, Some((probe, probe)));
            match tokio::time::timeout(Duration::from_secs(4), answer).await {
                Ok(Ok(response)) if response.status() == 206 => return Ok(link),
                Ok(Ok(response)) if response.status().as_u16() < 500 => return Err(Error::refusal(REFUSED)),
                // This server is silent, but the link names another one with the same video.
                _ => link.url = other_server(&link.url).ok_or_else(|| Error::fault(SILENT))?,
            }
        }
    }

    async fn new_visitor(&self) -> Result<String> {
        let answer = self.send("visitor_id", json!({}), None, None).await?;
        visitor(&answer).ok_or_else(|| Error::fault("YouTube не принял приложение"))
    }

    /// A request of the website, as a guest or with the cookies of an account.
    async fn call(&self, path: &str, body: Value, cookies: Option<String>) -> Result<Value> {
        let guest = cookies.is_none();
        let known = {
            let visitors = self.visitors.lock().unwrap();
            if guest { visitors.guest.clone() } else { visitors.account.clone() }
        };
        let known = match known {
            None if guest => {
                let fresh = self.new_visitor().await?;
                self.visitors.lock().unwrap().guest = Some(fresh.clone());
                Some(fresh)
            }
            known => known,
        };
        let answer = self.send(path, body, cookies, known).await?;
        if !guest {
            // Expired cookies may also get the answer of a guest.
            let signed_out = (find(&answer["responseContext"], &["params"]).into_iter().flat_map(items))
                .any(|param| param["key"] == "logged_in" && param["value"] == "0");
            if signed_out {
                return Err(Error::login("YouTube"));
            }
            self.visitors.lock().unwrap().account.get_or_insert_with(|| visitor(&answer).unwrap_or_default());
        }
        Ok(answer)
    }

    async fn send(&self, path: &str, mut body: Value, cookies: Option<String>, visitor: Option<String>) -> Result<Value> {
        // The website is rebuilt almost daily and named after the day.
        let version = format!("2.{}.00.00", day(now()));
        let mut headers = vec![
            ("User-Agent", BROWSER.to_owned()),
            ("Origin", SITE.to_owned()),
            ("Referer", format!("{SITE}/")),
            ("Cookie", cookies.clone().unwrap_or_else(|| CONSENT.into())),
            ("X-YouTube-Client-Name", "1".to_owned()),
            ("X-YouTube-Client-Version", version.clone()),
        ];
        if let Some(cookies) = &cookies {
            let sign = signature(cookies, now()).ok_or_else(|| Error::login("YouTube"))?;
            headers.extend([("Authorization", sign), ("X-Goog-AuthUser", "0".to_owned()), ("X-Origin", SITE.to_owned())]);
        }
        headers.extend(visitor.filter(|visitor| !visitor.is_empty()).map(|visitor| ("X-Goog-Visitor-Id", visitor)));
        body["context"] = json!({ "client": { "clientName": "WEB", "clientVersion": version, "hl": "ru" } });
        match self.post(&format!("{SITE}/youtubei/v1/{path}?prettyPrint=false"), headers, body).await? {
            Ok(answer) => Ok(answer),
            Err(401) if cookies.is_some() => Err(Error::login("YouTube")),
            Err(403 | 429) => {
                // A new guest may be let in at the next try.
                self.visitors.lock().unwrap().guest = None;
                Err(Error::refusal(REFUSED))
            }
            Err(code) => Err(Error::refusal(format!("YouTube не ответил (HTTP {code})"))),
        }
    }

    /// The answer or the HTTP code of a refusal.
    async fn post(&self, link: &str, headers: Vec<(&str, String)>, body: Value) -> Result<std::result::Result<Value, u16>> {
        let body = body.to_string();
        let ask = |http: &Client| {
            let request = http.post(link).header("Content-Type", "application/json").body(body.clone());
            headers.iter().fold(request, |request, (name, value)| request.header(*name, value))
        };
        let response = self.request(ask).await?;
        if response.status() != 200 {
            return Ok(Err(response.status().as_u16()));
        }
        Ok(Ok(serde_json::from_slice(&net::read(response, 8_000_000).await?)?))
    }
}

impl Youtube {
    /// When connections stop opening, the filter of the provider may have learned the way, and another one is looked for.
    async fn request(&self, ask: impl Fn(&Client) -> RequestBuilder) -> Result<Response> {
        let http = self.transport.client().await?;
        match net::send(|| ask(&http)).await {
            Err(error) if error.is_connect() => self.transport.forget().await,
            answer => return Ok(answer?),
        }
        let http = self.transport.client().await?;
        Ok(net::send(|| ask(&http)).await?)
    }

    pub async fn proxy(&self) -> Option<String> {
        self.transport.proxy().await
    }

    /// A picture of YouTube, whose servers are as closed as the site itself.
    pub async fn picture(&self, link: &str) -> Result<Vec<u8>> {
        let url = net::allowed(link, COVER_HOSTS).ok_or_else(|| Error::fault("Неверный адрес обложки"))?;
        let response = net::get(&self.transport.client().await?, &url, COVER_HOSTS, BROWSER, None).await?;
        if response.status() == 200 { net::read(response, 5_000_000).await } else { Err(Error::fault("Обложки нет")) }
    }
}

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |now| now.as_secs())
}

/// "20261225" of a Unix time, by Howard Hinnant's calendar arithmetic.
fn day(seconds: u64) -> String {
    let days = seconds / 86_400 + 719_468;
    let (era, of_era) = (days / 146_097, days % 146_097);
    let year = (of_era - of_era / 1_460 + of_era / 36_524 - of_era / 146_096) / 365;
    let of_year = of_era - (365 * year + year / 4 - year / 100);
    let shifted = (5 * of_year + 2) / 153;
    let (day, month) = (of_year - (153 * shifted + 2) / 5 + 1, if shifted < 10 { shifted + 3 } else { shifted - 9 });
    format!("{:04}{month:02}{day:02}", era * 400 + year + u64::from(month <= 2))
}

/// Letters YouTube takes for the random ids of a playback.
fn random(length: usize) -> String {
    use std::hash::{BuildHasher, Hasher, RandomState};
    let bytes: Vec<u8> = (0..length).map(|_| RandomState::new().build_hasher().finish() as u8).collect();
    BASE64_URL_SAFE_NO_PAD.encode(bytes)[..length].to_owned()
}

fn checked(id: &str) -> Result<&str> {
    if re!("^[A-Za-z0-9_-]{11}$").is_match(id) { Ok(id) } else { Err(Error::fault("Неверный номер видео YouTube")) }
}

/// Page tokens and visitor ids come already escaped for an address.
fn is_token(text: &str) -> bool {
    re!("^[A-Za-z0-9_%=+/-]+$").is_match(text) && text.len() <= 20_000
}

fn visitor(answer: &Value) -> Option<String> {
    answer["responseContext"]["visitorData"].as_str().filter(|visitor| is_token(visitor)).map(str::to_owned)
}

/// The cookies that sign the requests, once the sign-in has come back to YouTube.
pub fn cookies(link: &Url, cookies: String) -> Option<String> {
    let back = link.scheme() == "https" && link.host_str() == Some("www.youtube.com");
    (back && signing_cookie(&cookies).is_some() && cookies.len() <= 16_384 && cookies.chars().all(|letter| (' '..='~').contains(&letter))).then_some(cookies)
}

fn signing_cookie(cookies: &str) -> Option<&str> {
    let value = |name: &str| {
        let mut pairs = cookies.split(';').filter_map(|pair| pair.trim().split_once('='));
        pairs.find(|(known, value)| *known == name && !value.is_empty()).map(|(_, value)| value)
    };
    ["SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID"].into_iter().find_map(value)
}

/// The website signs a request with the time, one of the cookies and its own address.
fn signature(cookies: &str, seconds: u64) -> Option<String> {
    let hash = Sha1::digest(format!("{seconds} {} {SITE}", signing_cookie(cookies)?));
    Some(format!("SAPISIDHASH {seconds}_{}", hash.iter().map(|byte| format!("{byte:02x}")).collect::<String>()))
}

/// All values called one of `names`, however deep: YouTube moves its lists between layouts but keeps their names.
fn find<'a>(node: &'a Value, names: &[&str]) -> Vec<&'a Value> {
    let mut found = Vec::new();
    match node {
        Value::Object(fields) => {
            for (name, value) in fields {
                if names.contains(&name.as_str()) {
                    found.push(value);
                } else {
                    found.extend(find(value, names));
                }
            }
        }
        Value::Array(list) => found.extend(list.iter().flat_map(|value| find(value, names))),
        _ => {}
    }
    found
}

fn words(node: &Value) -> Option<String> {
    let runs: String = items(&node["runs"]).iter().filter_map(|run| run["text"].as_str()).collect();
    if runs.trim().is_empty() { text(&node["simpleText"]) } else { text(&runs.into()) }
}

/// "1:02:03" in milliseconds.
fn clock(text: &str) -> Option<u64> {
    re!(r"^(?:\d{1,2}:)?\d{1,2}:\d{2}$").is_match(text).then(|| text.split(':').fold(0, |total, part| total * 60 + part.parse::<u64>().unwrap_or(0)) * 1000)
}

/// The largest picture of `node`. Covers of songs come in any size asked for, frames of videos only in the one they are signed for.
fn cover(node: &Value) -> Option<String> {
    let link = items(find(node, &["thumbnails"]).first()?).last()?["url"].as_str()?;
    let link = if link.starts_with("//") { format!("https:{link}") } else { link.to_owned() };
    net::allowed(&re!(r"=w\d+-h\d+").replace(&link, "=w544-h544"), COVER_HOSTS).map(|url| url.to_string())
}

fn track(item: &Value, artist: Option<String>) -> Option<Track> {
    let id = checked(item["videoId"].as_str()?).ok()?;
    // Live and upcoming videos have no length and cannot be sought or saved.
    let duration = clock(&words(&item["lengthText"])?)?;
    let playable = item["unplayableText"].is_null() && item["isPlayable"].as_bool() != Some(false);
    let cover = cover(&item["thumbnail"]);
    playable.then_some(Track { key: format!("yt:{id}"), title: words(&item["title"])?, artist: artist.unwrap_or_default(), cover, duration, ..Track::default() })
}

/// The rows of a search or a playlist in the order of the answer.
fn videos(answer: &Value) -> Page {
    let rows = find(answer, &["videoRenderer", "playlistVideoRenderer", "gridVideoRenderer", "compactVideoRenderer"]);
    let owner = |item: &Value| ["ownerText", "longBylineText", "shortBylineText"].into_iter().find_map(|name| words(&item[name]));
    Page { tracks: unique(rows.into_iter().filter_map(|item| track(item, owner(item)))), next: continuation(answer), ..Page::default() }
}

/// The tracks of a radio. A song may come wrapped together with its video, which would be the same track twice.
fn queue(answer: &Value) -> Vec<Track> {
    let wrapped = find(answer, &["playlistPanelVideoWrapperRenderer", "playlistPanelVideoRenderer"]).into_iter();
    let rows = wrapped.map(|item| if item["primaryRenderer"].is_object() { &item["primaryRenderer"]["playlistPanelVideoRenderer"] } else { item });
    // «artists • album • time».
    let artist = |item: &Value| words(&item["longBylineText"]).map(|line| line.split('•').next().unwrap_or("").trim().to_owned());
    unique(rows.filter_map(|item| track(item, artist(item))))
}

fn continuation(answer: &Value) -> Option<String> {
    let rows = find(answer, &["continuationItemRenderer"]).into_iter().flat_map(|row| find(row, &["continuationCommand"]));
    let old = find(answer, &["continuation"]).into_iter().filter_map(Value::as_str);
    rows.filter_map(|command| command["token"].as_str()).chain(old).find(|token| is_token(token)).map(str::to_owned)
}

fn playlists(answer: &Value) -> Vec<Card> {
    let known = |id: &Value| id.as_str().filter(|id| re!("^[A-Za-z0-9_-]{2,120}$").is_match(id)).map(str::to_owned);
    let old = find(answer, &["playlistRenderer", "gridPlaylistRenderer"]).into_iter().filter_map(|item| {
        let count = item["videoCount"].as_str().and_then(|count| count.parse().ok());
        Some(Card { id: known(&item["playlistId"])?, title: words(&item["title"])?, count, cover: cover(&item["thumbnail"]), ..Card::default() })
    });
    let new = find(answer, &["lockupViewModel"]).into_iter().filter(|item| item["contentType"] == "LOCKUP_CONTENT_TYPE_PLAYLIST").filter_map(|item| {
        let title = find(&item["metadata"], &["title"]).into_iter().find_map(|title| text(&title["content"]).or_else(|| words(title)))?;
        let picture = find(&item["contentImage"], &["sources"]).into_iter().find_map(|sources| {
            net::allowed(items(sources).last()?["url"].as_str()?, COVER_HOSTS).map(|url| url.to_string())
        });
        Some(Card { id: known(&item["contentId"])?, title, cover: picture, ..Card::default() })
    });
    old.chain(new).collect()
}

/// A link with `n` is slowed down until a script of the website changes it.
fn plain_link(link: &str) -> Option<Url> {
    net::allowed(link, AUDIO_HOSTS).filter(|url| url.query_pairs().all(|(name, _)| name != "n"))
}

/// The next server a media link names for itself: `mn` lists the nodes and `fvip` the number of the server there.
fn other_server(link: &Url) -> Option<Url> {
    let value = |name: &str| link.query_pairs().find(|(known, _)| known == name).map(|(_, value)| value.into_owned());
    let tried = value("fallback_count").and_then(|count| count.parse::<usize>().ok()).unwrap_or(0);
    let (nodes, number) = (value("mn")?, value("fvip")?);
    let node = nodes.split(',').nth(tried + 1)?;
    if !re!("^sn-[a-z0-9-]{1,50}$").is_match(node) || !re!("^[0-9]{1,3}$").is_match(&number) {
        return None;
    }
    // The rest of the query is signed, so it stays letter for letter.
    let signed = link.query()?.split('&').filter(|part| !part.starts_with("fallback_count="));
    let query = signed.map(str::to_owned).chain([format!("fallback_count={}", tried + 1)]).collect::<Vec<_>>().join("&");
    plain_link(&format!("https://rr{number}---{node}.googlevideo.com{}?{query}", link.path()))
}

/// The format of a `player` answer to play: the original before its dubs, the full dynamics before the levelled copy, then AAC,
/// which every player knows, then the best sound. A refusal that is only about this video is a [Kind::Fault].
fn pick_audio<'a>(answer: &'a Value, id: &str) -> Result<&'a Value> {
    let status = &answer["playabilityStatus"];
    if status["status"] != "OK" {
        // About the guest and not about the video.
        let distrust = re!(r"(?i)\bbot\b|captcha|try again later|VPN/Proxy").is_match(&status.to_string());
        return Err(if distrust { Error::refusal(REFUSED) } else { Error::fault("YouTube не даёт слушать это видео") });
    }
    // Instead of refusing a guest it distrusts, YouTube may answer with another video.
    if answer["videoDetails"]["videoId"] != id {
        return Err(Error::refusal(REFUSED));
    }
    let data = &answer["streamingData"];
    let plain = |format: &&Value| format["url"].as_str().and_then(plain_link).is_some();
    let rank = |format: &&Value| {
        (format["audioTrack"]["audioIsDefault"] == false, format["isDrc"] == true, format["itag"] != AAC, -format["bitrate"].as_i64().unwrap_or(0))
    };
    let sound = items(&data["adaptiveFormats"]).iter().filter(|format| format["mimeType"].as_str().is_some_and(|mime| mime.starts_with("audio/")));
    let video = || items(&data["formats"]).iter().filter(|format| format["itag"] == VIDEO).find(plain);
    sound.filter(plain).min_by_key(rank).or_else(video).ok_or_else(|| Error::refusal(OUTDATED))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Run it when YouTube stops playing: `tests.exe --ignored --nocapture youtube`. With a VPN on, the variable `MUSICHUB_CARD`
    /// holds the address of the network card, and the test goes past the VPN.
    #[test]
    #[ignore = "asks the real YouTube"]
    fn plays_from_the_real_youtube() {
        tauri::async_runtime::block_on(async {
            let folder = std::env::temp_dir().join("musichub-youtube");
            std::fs::create_dir_all(&folder).unwrap();
            let youtube = Youtube::new(None, folder);
            let began = std::time::Instant::now();
            youtube.transport.client().await.unwrap();
            println!("the way is found in {:.1?}", began.elapsed());
            let found = youtube.list(Source::Search, "daft punk get lucky", None).await.unwrap();
            println!("search: {} tracks, next page: {}, first: {:?}", found.tracks.len(), found.next.is_some(), found.tracks[0].title);
            println!("cover: {} bytes", youtube.picture(found.tracks[0].cover.as_ref().unwrap()).await.unwrap().len());
            let mix = youtube.list(Source::Mix, "", None).await.unwrap();
            println!("mix: {} tracks", mix.tracks.len());
            let began = std::time::Instant::now();
            let sound = crate::audio::Sound::open(youtube.link(&found.tracks[0]).await.unwrap()).await.unwrap();
            println!("sound: {} bytes, {:?}, opened in {:.1?}", sound.size(), crate::audio::format(&sound.part(0).await.unwrap()), began.elapsed());
            let began = std::time::Instant::now();
            for part in 1..8 {
                sound.part(part).await.unwrap();
            }
            println!("seven parts more in {:.1?}", began.elapsed());
        });
    }

    #[test]
    fn names_the_day() {
        assert_eq!(day(0), "19700101");
        assert_eq!(day(1_798_156_800), "20261225");
        assert_eq!(day(1_709_164_800), "20240229");
    }

    #[test]
    fn signs_with_the_cookie() {
        let expected = Sha1::digest(format!("5 abc {SITE}")).iter().map(|byte| format!("{byte:02x}")).collect::<String>();
        assert_eq!(signature("A=1; SAPISID=abc; B=2", 5).unwrap(), format!("SAPISIDHASH 5_{expected}"));
        let link = |text: &str| Url::parse(text).unwrap();
        assert!(cookies(&link("https://www.youtube.com/"), "SAPISID=abc".into()).is_some());
        assert!(cookies(&link("https://accounts.google.com/"), "SAPISID=abc".into()).is_none());
        assert!(cookies(&link("https://www.youtube.com/"), "A=1".into()).is_none());
    }

    #[test]
    fn reads_videos_and_the_next_page() {
        let row = |id: &str, length: Value| json!({ "videoRenderer": { "videoId": id, "title": { "runs": [{ "text": "Ночь" }] }, "ownerText": { "runs": [{ "text": "Канал" }] },
            "lengthText": length, "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/a/1.jpg" }] } } });
        let page = videos(&json!({ "contents": [row("aaaaaaaaaaa", json!({ "simpleText": "1:02:03" })), row("bbbbbbbbbbb", Value::Null),
            { "continuationItemRenderer": { "x": { "continuationCommand": { "token": "abc%3D" } } } }] }));
        assert_eq!(page.tracks.len(), 1, "a live video is left out");
        assert_eq!((page.tracks[0].key.as_str(), page.tracks[0].duration, page.next.as_deref()), ("yt:aaaaaaaaaaa", 3_723_000, Some("abc%3D")));
    }

    #[test]
    fn finds_the_other_servers_of_a_link() {
        let link = Url::parse("https://rr5---sn-one.googlevideo.com/videoplayback?mn=sn-one%2Csn-two&fvip=3&sig=a%3D%3D&lsig=b").unwrap();
        let other = other_server(&link).unwrap();
        assert_eq!(other.as_str(), "https://rr3---sn-two.googlevideo.com/videoplayback?mn=sn-one%2Csn-two&fvip=3&sig=a%3D%3D&lsig=b&fallback_count=1");
        assert!(other_server(&other).is_none(), "both have been tried");
        assert!(other_server(&Url::parse("https://rr5---sn-one.googlevideo.com/v?mn=sn-one,evil.com/&fvip=3").unwrap()).is_none());
    }

    #[test]
    fn picks_plain_audio() {
        let link = |more: &str| format!("https://rr1---sn-a.googlevideo.com/videoplayback?itag=1{more}");
        let answer = |formats: Value| json!({ "playabilityStatus": { "status": "OK" }, "videoDetails": { "videoId": "aaaaaaaaaaa" }, "streamingData": { "adaptiveFormats": formats } });
        let formats = json!([{ "itag": 251, "bitrate": 160_000, "mimeType": "audio/webm", "url": link("") }, { "itag": 140, "bitrate": 128_000, "mimeType": "audio/mp4", "url": link("") },
            { "itag": 141, "bitrate": 256_000, "mimeType": "audio/mp4", "url": link("&n=x") }]);
        assert_eq!(pick_audio(&answer(formats.clone()), "aaaaaaaaaaa").unwrap()["itag"], 140);
        assert_eq!(pick_audio(&answer(formats), "bbbbbbbbbbb").unwrap_err().kind, Kind::Refusal, "another video");
        let refusal = |reason: &str| pick_audio(&json!({ "playabilityStatus": { "status": "LOGIN_REQUIRED", "reason": reason } }), "a").unwrap_err().kind;
        assert_eq!((refusal("Sign in to confirm you're not a bot"), refusal("Private video")), (Kind::Refusal, Kind::Fault));
    }
}
