//! The sound of the player. The page asks the protocol `stream` for a track, and this module reads it in parts: from a file
//! of «Загрузки», from memory or from the server. What has been read stays in memory, so a seek back, a repeat and saving
//! the playing track download nothing twice.

use crate::model::{Error, Kind, Result};
use crate::{hls, net};
use reqwest::{Client, Url, header::CONTENT_RANGE};
use std::collections::{HashMap, VecDeque};
use std::io::{Read, Seek, SeekFrom};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;
use tauri::http::{Request, Response, StatusCode, header};

/// Servers slow longer requests down, and the player starts after the first part.
const PART: u64 = 256 * 1024;
/// No track is longer: a set of several hours at 320 kbit/s.
const LIMIT: u64 = 500 * 1024 * 1024;
/// How much of the played tracks stays in memory.
const MEMORY: usize = 160 * 1024 * 1024;

/// An audio link of a service; `hosts` are the only ones allowed to serve it, also after a redirect.
#[derive(Clone)]
pub struct Link {
    pub http: Client,
    pub url: Url,
    pub hosts: &'static [&'static str],
    pub agent: String,
    /// A playlist of parts instead of a file.
    pub hls: bool,
    /// The uncensored recording from the base of F_ckCensor and not the audio of the service.
    pub original: bool,
}

impl Link {
    pub fn new(http: Client, url: Url, hosts: &'static [&'static str], agent: &str) -> Self {
        Self { http, url, hosts, agent: agent.to_owned(), hls: false, original: false }
    }
}

enum Body {
    File(PathBuf),
    Link(Link),
    /// Joined from the parts of a playlist.
    Memory(Vec<u8>),
}

pub struct Sound {
    pub id: u64,
    pub original: bool,
    body: Body,
    size: OnceLock<u64>,
    parts: Mutex<HashMap<u64, Arc<Vec<u8>>>>,
    /// One request at a time, so a part that is on its way is not asked for again.
    turn: tokio::sync::Mutex<()>,
}

impl Sound {
    fn new(body: Body, original: bool) -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(1);
        Self { id: NEXT.fetch_add(1, Ordering::Relaxed), original, body, size: OnceLock::new(), parts: Mutex::default(), turn: Default::default() }
    }

    pub fn file(path: PathBuf, original: bool) -> Self {
        Self::new(Body::File(path), original)
    }

    /// Ready to play: the first part has come, so a dead link shows up here and not in the player.
    pub async fn open(link: Link) -> Result<Self> {
        let original = link.original;
        let body = if link.hls { Body::Memory(hls::join(&link).await?) } else { Body::Link(link) };
        let sound = Self::new(body, original);
        if format(&*sound.part(0).await?).is_none() {
            return Err(Error::fault("Вместо трека пришло что-то другое"));
        }
        Ok(sound)
    }

    pub fn is_file(&self) -> bool {
        matches!(self.body, Body::File(_))
    }

    /// The size is known once a part has been read.
    pub fn size(&self) -> u64 {
        self.size.get().copied().unwrap_or(0)
    }

    pub fn count(&self) -> u64 {
        self.size().div_ceil(PART)
    }

    pub async fn part(&self, index: u64) -> Result<Arc<Vec<u8>>> {
        let known = || self.parts.lock().unwrap().get(&index).cloned();
        if let Some(part) = known() {
            return Ok(part);
        }
        let _turn = self.turn.lock().await;
        if let Some(part) = known() {
            return Ok(part);
        }
        let start = index * PART;
        let part = Arc::new(match &self.body {
            Body::Link(link) => self.fetch_again(link, start).await?,
            Body::Memory(whole) => {
                let _ = self.size.set(whole.len() as u64);
                whole.get(start as usize..).unwrap_or_default().iter().take(PART as usize).copied().collect()
            }
            Body::File(path) => {
                let mut file = std::fs::File::open(path)?;
                let _ = self.size.set(file.metadata()?.len());
                let mut part = Vec::new();
                file.seek(SeekFrom::Start(start))?;
                file.take(PART).read_to_end(&mut part)?;
                // The disk is as good as memory, and an open file would keep the user from moving it.
                return Ok(Arc::new(part));
            }
        });
        self.parts.lock().unwrap().insert(index, part.clone());
        Ok(part)
    }

    /// A connection that has fallen silent is given up for a new one; a slow one gets more time at each try.
    async fn fetch_again(&self, link: &Link, start: u64) -> Result<Vec<u8>> {
        for seconds in [5, 10] {
            match tokio::time::timeout(Duration::from_secs(seconds), self.fetch(link, start)).await {
                Err(_) => {}
                Ok(Err(error)) if error.kind == Kind::Network => {}
                Ok(answer) => return answer,
            }
        }
        self.fetch(link, start).await
    }

    async fn fetch(&self, link: &Link, start: u64) -> Result<Vec<u8>> {
        let response = net::get(&link.http, &link.url, link.hosts, &link.agent, Some((start, start + PART - 1))).await?;
        let status = response.status().as_u16();
        if status == 206 {
            let range = response.headers().get(CONTENT_RANGE).and_then(|value| value.to_str().ok()).and_then(content_range);
            let (from, size) = range.filter(|range| range.0 == start && range.1 <= LIMIT).ok_or_else(wrong_part)?;
            if *self.size.get_or_init(|| size) != size {
                return Err(wrong_part());
            }
            let part = net::read(response, PART as usize).await?;
            let expected = PART.min(size - from);
            return if part.len() as u64 == expected { Ok(part) } else { Err(wrong_part()) };
        }
        if status != 200 {
            return Err(Error::fault(format!("Сервер не отдал трек (HTTP {status})")));
        }
        // A server that knows no parts gives the whole file at once.
        let whole = net::read(response, LIMIT as usize).await?;
        if *self.size.get_or_init(|| whole.len() as u64) != whole.len() as u64 {
            return Err(wrong_part());
        }
        let mut parts = self.parts.lock().unwrap();
        for (index, part) in whole.chunks(PART as usize).enumerate() {
            parts.insert(index as u64, Arc::new(part.to_vec()));
        }
        parts.get(&(start / PART)).map(|part| part.to_vec()).ok_or_else(wrong_part)
    }

    fn memory(&self) -> usize {
        self.parts.lock().unwrap().values().map(|part| part.len()).sum()
    }
}

fn wrong_part() -> Error {
    Error::fault("Сервер отдал не ту часть трека")
}

/// Where the part starts and how long the whole file is, of "bytes 0-1023/9106727".
fn content_range(value: &str) -> Option<(u64, u64)> {
    let (range, size) = value.strip_prefix("bytes ")?.split_once('/')?;
    let (from, size) = (range.split_once('-')?.0.parse().ok()?, size.parse().ok()?);
    (from < size).then_some((from, size))
}

/// The type and the extension of audio by its first bytes: services call it anything, down to application/octet-stream.
pub fn format(start: &[u8]) -> Option<(&'static str, &'static str)> {
    Some(match start {
        [b'I', b'D', b'3', ..] => ("audio/mpeg", "mp3"),
        [_, _, _, _, b'f', b't', b'y', b'p', ..] => ("audio/mp4", "m4a"),
        [b'f', b'L', b'a', b'C', ..] => ("audio/flac", "flac"),
        [b'O', b'g', b'g', b'S', ..] => ("audio/ogg", "ogg"),
        [0x1A, 0x45, 0xDF, 0xA3, ..] => ("audio/webm", "webm"),
        // The sync word of a frame; layer 0 is ADTS, the wrapping of plain AAC.
        [0xFF, second, ..] if second & 0xF6 == 0xF0 => ("audio/aac", "aac"),
        [0xFF, second, ..] if second & 0xE0 == 0xE0 => ("audio/mpeg", "mp3"),
        _ => return None,
    })
}

/// The tracks opened lately, the newest last.
#[derive(Default)]
pub struct Player {
    sounds: Mutex<VecDeque<(String, Arc<Sound>)>>,
}

impl Player {
    pub fn known(&self, key: &str) -> Option<Arc<Sound>> {
        let mut sounds = self.sounds.lock().unwrap();
        let at = sounds.iter().position(|(known, _)| known == key)?;
        // Playing again, so it is the last to be forgotten.
        let found = sounds.remove(at)?;
        sounds.push_back(found.clone());
        Some(found.1)
    }

    pub fn add(&self, key: &str, sound: Sound) -> Arc<Sound> {
        let sound = Arc::new(sound);
        let mut sounds = self.sounds.lock().unwrap();
        sounds.retain(|(known, _)| known != key);
        sounds.push_back((key.to_owned(), sound.clone()));
        // The playing track and the one prepared after it always stay.
        while sounds.len() > 2 && (sounds.len() > 50 || sounds.iter().map(|(_, sound)| sound.memory()).sum::<usize>() > MEMORY) {
            sounds.pop_front();
        }
        sound
    }

    /// Everything known about the track `key`, whose sounds are named "key" or "key|more".
    pub fn forget(&self, key: &str) {
        self.sounds.lock().unwrap().retain(|(known, _)| known.split('|').next() != Some(key));
    }

    /// Answers the player of the page: /<id of the sound>.
    pub async fn serve(&self, request: &Request<Vec<u8>>) -> Response<Vec<u8>> {
        let id = request.uri().path().trim_start_matches('/').parse::<u64>().ok();
        let sound = self.sounds.lock().unwrap().iter().find(|(_, sound)| Some(sound.id) == id).map(|(_, sound)| sound.clone());
        let Some(sound) = sound else { return empty(StatusCode::NOT_FOUND) };
        let range = request.headers().get(header::RANGE).and_then(|value| value.to_str().ok());
        let (from, to) = range.and_then(asked_range).unwrap_or((0, None));
        let (first, part) = match tokio::try_join!(sound.part(0), sound.part(from / PART)) {
            Ok(parts) => parts,
            Err(error) => {
                eprintln!("stream: {}", error.message);
                return empty(StatusCode::BAD_GATEWAY);
            }
        };
        let part = part.get((from % PART) as usize..).unwrap_or_default();
        if part.is_empty() {
            return empty(StatusCode::RANGE_NOT_SATISFIABLE);
        }
        let part = &part[..part.len().min(to.map_or(usize::MAX, |to| (to + 1).saturating_sub(from) as usize))];
        Response::builder()
            .status(StatusCode::PARTIAL_CONTENT)
            .header(header::CONTENT_TYPE, format(&first).map_or("application/octet-stream", |(mime, _)| mime))
            .header(header::CONTENT_LENGTH, part.len())
            .header(header::CONTENT_RANGE, format!("bytes {from}-{}/{}", from + part.len() as u64 - 1, sound.size()))
            .header(header::ACCEPT_RANGES, "bytes")
            // Without it the equalizer and the spectrum of the page get silence.
            .header(header::ACCESS_CONTROL_ALLOW_ORIGIN, "*")
            .body(part.to_vec())
            .expect("response")
    }
}

pub fn empty(status: StatusCode) -> Response<Vec<u8>> {
    Response::builder().status(status).header(header::ACCESS_CONTROL_ALLOW_ORIGIN, "*").body(Vec::new()).expect("response")
}

/// "bytes=5-" or "bytes=5-9".
fn asked_range(value: &str) -> Option<(u64, Option<u64>)> {
    let (from, to) = value.strip_prefix("bytes=")?.split_once('-')?;
    let from = from.parse().ok()?;
    let to = if to.is_empty() { None } else { Some(to.parse().ok().filter(|to| *to >= from)?) };
    Some((from, to))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn knows_audio_by_its_start() {
        assert_eq!(format(b"ID3\x03").unwrap().1, "mp3");
        assert_eq!(format(&[0xFF, 0xFB, 0x90, 0]).unwrap().1, "mp3");
        assert_eq!(format(&[0xFF, 0xF1, 0x50, 0x80]).unwrap().1, "aac");
        assert_eq!(format(b"\0\0\0\x20ftypM4A ").unwrap().1, "m4a");
        assert_eq!(format(b"<html>"), None);
        assert_eq!(format(b""), None);
    }

    #[test]
    fn reads_ranges() {
        assert_eq!(content_range("bytes 0-1023/9106727"), Some((0, 9106727)));
        assert_eq!(content_range("bytes 5-1/3"), None);
        assert_eq!(asked_range("bytes=5-"), Some((5, None)));
        assert_eq!(asked_range("bytes=5-9"), Some((5, Some(9))));
        assert_eq!(asked_range("bytes=9-5"), None);
        assert_eq!(asked_range("bytes=-5"), None);
    }

    #[test]
    fn serves_a_file_in_parts() {
        let path = std::env::temp_dir().join(format!("musichub-sound-{}.mp3", std::process::id()));
        let body: Vec<u8> = b"ID3".iter().copied().chain((0..PART as usize + 10).map(|n| n as u8)).collect();
        std::fs::write(&path, &body).unwrap();
        let player = Player::default();
        let id = player.add("1_2", Sound::file(path.clone(), false)).id;
        let ask = |range: &str| {
            let request = Request::builder().uri(format!("stream://localhost/{id}")).header("Range", range).body(vec![]).unwrap();
            tauri::async_runtime::block_on(player.serve(&request))
        };
        let answer = ask("bytes=0-");
        assert_eq!((answer.status(), answer.body().len()), (StatusCode::PARTIAL_CONTENT, PART as usize));
        assert_eq!(answer.headers()["Content-Range"], format!("bytes 0-{}/{}", PART - 1, body.len()));
        assert_eq!(answer.headers()["Content-Type"], "audio/mpeg");
        assert_eq!(ask(&format!("bytes={}-", PART - 2)).body(), &body[PART as usize - 2..PART as usize], "up to the end of its part");
        assert_eq!(ask(&format!("bytes={PART}-")).body(), &body[PART as usize..], "the last part");
        assert_eq!(ask("bytes=2-4").body(), &body[2..5]);
        assert_eq!(ask("bytes=99999999-").status(), StatusCode::RANGE_NOT_SATISFIABLE);
        std::fs::remove_file(path).unwrap();
    }
}
