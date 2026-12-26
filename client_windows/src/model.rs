use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Service {
    Vk,
    Yandex,
    Youtube,
}

impl Service {
    /// Track keys of VK are "owner_id", the others start with the mark of their service.
    pub fn of(key: &str) -> Self {
        match key.split_once(':') {
            Some(("ym", _)) => Self::Yandex,
            Some(("yt", _)) => Self::Youtube,
            _ => Self::Vk,
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Source {
    Mix,
    Collection,
    Chart,
    Search,
    #[default]
    Playlist,
    Artist,
    Album,
    Person,
}

/// An artist with a page at the service.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Artist {
    pub id: String,
    pub name: String,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Track {
    pub key: String,
    pub title: String,
    pub artist: String,
    /// Those of `artist` the service knows; a track somebody has uploaded names none.
    pub artists: Vec<Artist>,
    pub album: Option<String>,
    pub cover: Option<String>,
    pub cover_large: Option<String>,
    /// Milliseconds, 0 when the service does not say.
    pub duration: u64,
    pub access_key: Option<String>,
    /// VK's shared id of the recording: the copy in My Music has a key of its own.
    pub track_id: Option<i64>,
    /// The uncensored recording plays instead of the audio of the service.
    pub original: bool,
    /// Already in the user's music, when the service tells it in its lists.
    pub liked: bool,
}

impl Track {
    /// The id inside the service.
    pub fn id(&self) -> &str {
        self.key.split_once(':').map_or(&self.key, |(_, id)| id)
    }

    pub fn same(&self, other: &Track) -> bool {
        self.key == other.key || self.track_id.is_some() && self.track_id == other.track_id
    }
}

/// `next` is what the service needs for the page after this one; the screen only hands it back.
#[derive(Debug, Default, Serialize)]
pub struct Page {
    pub tracks: Vec<Track>,
    pub next: Option<String>,
    pub total: Option<u64>,
    /// What the list is, when the service tells it together with the first tracks.
    pub title: Option<String>,
    pub cover: Option<String>,
    /// The lists this one leads to: artists of a search, albums of an artist, playlists of a person.
    pub cards: Vec<Card>,
}

/// A tile that opens the list `source` under the query `id`.
#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub struct Card {
    pub source: Source,
    pub id: String,
    pub title: String,
    pub count: Option<u64>,
    pub cover: Option<String>,
    /// When an album came out.
    pub year: Option<u64>,
    /// The person keeps the music from this account.
    pub closed: bool,
}

/// `Fault` is about one track, so the queue may pass over it; the others would meet every next track too. `Closed` is the music
/// of a person who does not show it.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    Login,
    Refusal,
    Network,
    Fault,
    Closed,
}

#[derive(Clone, Debug, Serialize)]
pub struct Error {
    pub kind: Kind,
    pub message: String,
}

pub type Result<T> = std::result::Result<T, Error>;

impl Error {
    pub fn login(service: &str) -> Self {
        Self { kind: Kind::Login, message: format!("Войдите в {service}") }
    }
    pub fn refusal(message: impl Into<String>) -> Self {
        Self { kind: Kind::Refusal, message: message.into() }
    }
    pub fn fault(message: impl Into<String>) -> Self {
        Self { kind: Kind::Fault, message: message.into() }
    }
}

impl From<reqwest::Error> for Error {
    fn from(error: reqwest::Error) -> Self {
        // The address may carry a token or a signature, so it stays out of the message.
        eprintln!("network: {}", error.without_url());
        Self { kind: Kind::Network, message: "Нет связи. Проверьте подключение к интернету".into() }
    }
}

impl From<serde_json::Error> for Error {
    fn from(_: serde_json::Error) -> Self {
        Self::fault("Сервис прислал непонятный ответ")
    }
}

impl From<tauri::Error> for Error {
    fn from(error: tauri::Error) -> Self {
        Self::fault(format!("Ошибка окна: {error}"))
    }
}

impl From<std::io::Error> for Error {
    fn from(error: std::io::Error) -> Self {
        Self::fault(format!("Ошибка файла: {error}"))
    }
}

/// A trimmed string that is not empty; longer ones than any real title are cut.
pub fn text(value: &Value) -> Option<String> {
    let text = value.as_str()?.trim();
    (!text.is_empty()).then(|| text.chars().take(300).collect())
}

/// The ids of the services come as numbers or as strings.
pub fn id_text(value: &Value) -> Option<String> {
    value.as_str().map(str::to_owned).or_else(|| value.as_i64().map(|id| id.to_string()))
}

pub fn items(value: &Value) -> &[Value] {
    value.as_array().map_or(&[], Vec::as_slice)
}

/// The services keep «Remix» or «Remastered 2014» apart from the name of a track or an album.
pub fn titled(title: String, version: &Value) -> String {
    match text(version) {
        Some(version) => format!("{title} ({version})"),
        None => title,
    }
}

pub fn artists(list: &Value) -> Vec<Artist> {
    items(list).iter().filter_map(|artist| Some(Artist { id: id_text(&artist["id"])?, name: text(&artist["name"])? })).collect()
}

pub fn unique(tracks: impl IntoIterator<Item = Track>) -> Vec<Track> {
    let mut seen = std::collections::HashSet::new();
    tracks.into_iter().filter(|track| seen.insert(track.key.clone())).collect()
}

/// A regex compiled once.
#[macro_export]
macro_rules! re {
    ($pattern:expr) => {{
        static RE: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| regex::Regex::new($pattern).unwrap());
        &*RE
    }};
}
