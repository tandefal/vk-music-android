//! «Загрузки»: the audio lies in the folder the user has picked under names other players understand, and the list of it, the
//! covers and the words are in the app's own folder.

use crate::audio::{Sound, format};
use crate::lyrics::Lyrics;
use crate::model::*;
use crate::{net, re, settings};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

const COVER_HOSTS: &[&str] = &["vkuserphoto.ru", "userapi.com", "avatars.yandex.net", "music-avatars.music.yandex.net", "s3.spb.sprinthost.ru"];

/// Its `original` tells whether the file is the uncensored recording.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Saved {
    #[serde(flatten)]
    pub track: Track,
    pub file: PathBuf,
    pub size: u64,
    /// When it was saved, in milliseconds of the Unix time.
    pub added: u64,
}

pub struct Library {
    http: Client,
    index: PathBuf,
    /// Covers and words by the key of the track.
    extras: PathBuf,
    saved: Mutex<Vec<Saved>>,
}

impl Library {
    pub fn new(folder: &Path) -> Self {
        let index = folder.join("downloads.json");
        let saved = settings::load(&index).unwrap_or_default();
        Self { http: net::builder().build().expect("HTTP client"), index, extras: folder.join("downloads"), saved: Mutex::new(saved) }
    }

    /// The newest first. A file the user has deleted or moved is not listed; it comes back when it does.
    pub fn list(&self) -> Vec<Saved> {
        self.saved.lock().unwrap().iter().filter(|saved| saved.file.is_file()).cloned().collect()
    }

    pub fn find(&self, track: &Track) -> Option<Saved> {
        self.saved.lock().unwrap().iter().find(|saved| saved.track.same(track) && saved.file.is_file()).cloned()
    }

    /// Saves the track or puts a new file in the place of its old one. `progress` goes from 0 to 1.
    pub async fn save(&self, track: &Track, sound: &Sound, folder: &Path, cover: Option<Vec<u8>>, progress: impl Fn(f64)) -> Result<Saved> {
        let unavailable = |_| Error::refusal("Папка для загрузок недоступна. Выберите другую в настройках");
        std::fs::create_dir_all(folder).map_err(unavailable)?;
        std::fs::create_dir_all(&self.extras)?;
        let part = folder.join(format!("{}.part", stem(&track.key)));
        let written = self.write(&part, sound, progress).await;
        if let Err(error) = written {
            let _ = std::fs::remove_file(&part);
            return Err(error);
        }
        if let Some(cover) = cover.filter(|body| image(body).is_some()) {
            let _ = std::fs::write(self.extra(&track.key, "cover"), cover);
        }

        let extension = format(&*sound.part(0).await?).map_or("mp3", |(_, extension)| extension);
        let mut list = self.saved.lock().unwrap();
        let old = list.iter().position(|saved| saved.track.same(track)).map(|at| (at, list[at].clone()));
        // The new file takes the name of the old one, so playlists of other players still find it.
        let name = old.as_ref().map(|(_, old)| old.file.clone()).filter(|file| file.extension().is_some_and(|known| known == extension));
        let file = name.unwrap_or_else(|| free_name(folder, &file_name(&track.artist, &track.title), extension));
        if let Err(error) = std::fs::rename(&part, &file) {
            let _ = std::fs::remove_file(&part);
            return Err(error.into());
        }
        if let Some((_, old)) = old.as_ref().filter(|(_, old)| old.file != file) {
            let _ = std::fs::remove_file(&old.file);
        }
        let now = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |now| now.as_millis() as u64);
        let track = Track { original: sound.original, ..track.clone() };
        let saved = Saved { track, file, size: sound.size(), added: old.as_ref().map_or(now, |(_, old)| old.added) };
        match old {
            Some((at, _)) => list[at] = saved.clone(),
            None => list.insert(0, saved.clone()),
        }
        settings::save(&self.index, &*list)?;
        Ok(saved)
    }

    async fn write(&self, part: &Path, sound: &Sound, progress: impl Fn(f64)) -> Result<()> {
        let mut file = std::fs::File::create(part)?;
        let mut index = 0;
        // The first part tells how many there are.
        while index == 0 || index < sound.count() {
            file.write_all(&*sound.part(index).await?)?;
            index += 1;
            progress(index as f64 / sound.count() as f64);
        }
        Ok(file.sync_all()?)
    }

    pub async fn picture(&self, link: &str) -> Option<Vec<u8>> {
        let response = net::get(&self.http, &net::allowed(link, COVER_HOSTS)?, COVER_HOSTS, "Mozilla/5.0", None).await.ok()?;
        if response.status() == 200 { net::read(response, 5_000_000).await.ok() } else { None }
    }

    pub fn cover(&self, key: &str) -> Option<Vec<u8>> {
        std::fs::read(self.extra(key, "cover")).ok()
    }

    pub fn words(&self, key: &str) -> Option<Lyrics> {
        settings::load(&self.extra(key, "words"))
    }

    pub fn set_words(&self, key: &str, words: &Lyrics) {
        if std::fs::create_dir_all(&self.extras).is_ok() {
            let _ = settings::save(&self.extra(key, "words"), words);
        }
    }

    pub fn remove(&self, key: &str) -> Result<()> {
        let mut list = self.saved.lock().unwrap();
        let Some(at) = list.iter().position(|saved| saved.track.key == key) else { return Ok(()) };
        if list[at].file.is_file() {
            std::fs::remove_file(&list[at].file)?;
        }
        list.remove(at);
        for kind in ["cover", "words"] {
            let _ = std::fs::remove_file(self.extra(key, kind));
        }
        settings::save(&self.index, &*list)
    }

    fn extra(&self, key: &str, kind: &str) -> PathBuf {
        self.extras.join(format!("{}.{kind}", stem(key)))
    }
}

/// A key as a file name; keys come from the page, so nothing else may get into the path.
fn stem(key: &str) -> String {
    key.chars().map(|letter| if letter.is_ascii_alphanumeric() || letter == '-' { letter } else { '_' }).collect()
}

/// «Исполнитель — Название» without what Windows refuses in names.
fn file_name(artist: &str, title: &str) -> String {
    let name = [artist, title].into_iter().filter(|part| !part.trim().is_empty()).collect::<Vec<_>>().join(" — ");
    let clean: String = name.chars().map(|letter| if letter.is_control() || r#"\/:*?"<>|"#.contains(letter) { '_' } else { letter }).take(120).collect();
    let clean = clean.trim_matches([' ', '.']);
    match clean {
        "" => "Трек".into(),
        // Names of devices since DOS.
        _ if re!(r"(?i)^(con|prn|aux|nul|com\d|lpt\d)(\..*)?$").is_match(clean) => format!("_{clean}"),
        _ => clean.into(),
    }
}

fn free_name(folder: &Path, name: &str, extension: &str) -> PathBuf {
    let numbered = |number: u32| folder.join(if number < 2 { format!("{name}.{extension}") } else { format!("{name} ({number}).{extension}") });
    (1..).map(numbered).find(|path| !path.exists()).expect("a free name")
}

pub fn image(body: &[u8]) -> Option<&'static str> {
    match body {
        [0xFF, 0xD8, 0xFF, ..] => Some("image/jpeg"),
        [0x89, b'P', b'N', b'G', ..] => Some("image/png"),
        [b'R', b'I', b'F', b'F', _, _, _, _, b'W', b'E', b'B', b'P', ..] => Some("image/webp"),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_files_so_that_windows_takes_them() {
        assert_eq!(file_name("AC/DC", "Кто? Я: \"да\""), "AC_DC — Кто_ Я_ _да_");
        assert_eq!(file_name("", " ... "), "Трек");
        assert_eq!(file_name("", "CON"), "_CON");
        assert_eq!(stem("ym:12/../x"), "ym_12____x");
    }

    #[test]
    fn reads_what_older_versions_have_saved() {
        let old = r#"{"key": "1_2", "title": "Ночь", "artist": "А", "album": null, "cover": null, "coverLarge": null, "duration": 61000, "accessKey": null, "trackId": 5,
            "original": false, "liked": false, "file": "C:\\Music\\a.mp3", "size": 5, "added": 1}"#;
        let mut saved: Saved = serde_json::from_str(old).unwrap();
        assert!(saved.track.artists.is_empty() && saved.track.track_id == Some(5));
        saved.track.artists.push(Artist { id: "7".into(), name: "А".into() });
        let again: Saved = serde_json::from_str(&serde_json::to_string(&saved).unwrap()).unwrap();
        assert_eq!(again.track, saved.track);
    }

    #[test]
    fn saves_replaces_and_removes() {
        let folder = std::env::temp_dir().join(format!("musichub-library-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&folder);
        std::fs::create_dir_all(&folder).unwrap();
        let (music, source) = (folder.join("music"), folder.join("source.mp3"));
        let track = Track { key: "1_2".into(), title: "Ночь".into(), artist: "А".into(), ..Track::default() };
        let library = Library::new(&folder);
        let save = |body: &[u8], original: bool| {
            std::fs::write(&source, body).unwrap();
            tauri::async_runtime::block_on(library.save(&track, &Sound::file(source.clone(), original), &music, None, |_| {})).unwrap()
        };
        let long = [b"ID3".as_slice(), &[1; 600_000]].concat();
        let first = save(&long, false);
        assert_eq!(first.file, music.join("А — Ночь.mp3"));
        assert_eq!(std::fs::read(&first.file).unwrap(), long);
        assert!(!first.track.original);

        let second = save(b"ID3 original", true);
        assert_eq!((&second.file, second.added, second.track.original), (&first.file, first.added, true), "in the same place");
        assert_eq!(std::fs::read(&second.file).unwrap(), b"ID3 original");
        assert_eq!(std::fs::read_dir(&music).unwrap().count(), 1, "nothing is left behind");

        let again = Library::new(&folder);
        assert_eq!(again.list().len(), 1);
        std::fs::rename(&second.file, music.join("moved")).unwrap();
        assert_eq!(again.list().len(), 0, "a moved file is not listed");
        std::fs::rename(music.join("moved"), &second.file).unwrap();
        again.remove("1_2").unwrap();
        assert!(!second.file.exists() && Library::new(&folder).list().is_empty());
        std::fs::remove_dir_all(&folder).unwrap();
    }
}
