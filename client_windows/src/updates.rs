//! New versions from the releases on GitHub: the same page and the same kind of manifest as those of the Android app.

use crate::install::{self, FRESH};
use crate::model::{Error, Result};
use crate::{net, re};
use reqwest::{Client, Url};
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::io::Write;
use std::path::Path;
use std::sync::Mutex;

const RELEASES: &str = "https://github.com/tandefal/vk-music-android/releases";
/// GitHub sends to its storage for the files.
const HOSTS: &[&str] = &["github.com", "githubusercontent.com"];
const AGENT: &str = "MusicHub";

#[derive(Clone, Debug, Deserialize)]
struct Release {
    version: String,
    sha256: String,
}

pub struct Updates {
    http: Client,
    found: Mutex<Option<Release>>,
}

impl Updates {
    pub fn new() -> Self {
        Self { http: net::builder().build().expect("HTTP client"), found: Mutex::default() }
    }

    /// The version of the latest release, when it is newer than this one.
    pub async fn check(&self) -> Result<Option<String>> {
        // The release may carry this app unchanged, so the manifest names the version and not the tag.
        let manifest = net::read(self.open("latest/download/windows.json").await?, 4_096).await?;
        let release = parse(&manifest)?;
        let newer = number(&release.version) > number(env!("CARGO_PKG_VERSION"));
        *self.found.lock().unwrap() = newer.then(|| release.clone());
        Ok(newer.then_some(release.version))
    }

    /// Downloads the version `check` has found and leaves it next to the app. `progress` goes from 0 to 1.
    pub async fn load(&self, progress: impl Fn(f64)) -> Result<()> {
        let release = self.found.lock().unwrap().clone().ok_or_else(|| Error::fault("Сначала проверьте обновление"))?;
        let fresh = install::folder()?.join(FRESH);
        // Put off last time, it is here already.
        if std::fs::read(&fresh).is_ok_and(|body| hex(&Sha256::digest(body)) == release.sha256) {
            return Ok(());
        }
        let part = fresh.with_extension("part");
        let done = self.write(&part, &release, progress).await;
        if done.is_err() {
            let _ = std::fs::remove_file(&part);
        }
        done?;
        Ok(std::fs::rename(&part, &fresh)?)
    }

    async fn write(&self, part: &Path, release: &Release, progress: impl Fn(f64)) -> Result<()> {
        let mut response = self.open(&format!("download/v{}/MusicHub.exe", release.version)).await?;
        let size = response.content_length().unwrap_or(0);
        let mut file = std::fs::File::create(part)?;
        let (mut hash, mut here, mut told) = (Sha256::new(), 0, 0);
        while let Some(chunk) = response.chunk().await? {
            file.write_all(&chunk)?;
            hash.update(&chunk);
            here += chunk.len() as u64;
            let percent = (here * 100).checked_div(size).unwrap_or(0);
            if percent > told {
                told = percent;
                progress(percent as f64 / 100.0);
            }
        }
        file.sync_all()?;
        if hex(&hash.finalize()) == release.sha256 { Ok(()) } else { Err(Error::fault("Обновление скачалось с ошибкой")) }
    }

    async fn open(&self, path: &str) -> Result<reqwest::Response> {
        let url = Url::parse(&format!("{}/{path}", releases())).expect("release address");
        let response = net::get(&self.http, &url, HOSTS, AGENT, None).await?;
        if response.status() == 200 { Ok(response) } else { Err(Error::fault("Выпуск не найден")) }
    }
}

/// A copy for checks takes releases from another place.
fn releases() -> String {
    let other = if cfg!(feature = "checks") { std::env::var("MUSICHUB_RELEASES").ok() } else { None };
    other.unwrap_or_else(|| RELEASES.into())
}

fn parse(manifest: &[u8]) -> Result<Release> {
    let release: Release = serde_json::from_slice(manifest)?;
    // The version becomes a part of the address.
    let good = re!(r"^\d{1,5}\.\d{1,5}\.\d{1,5}$").is_match(&release.version) && re!("^[0-9a-f]{64}$").is_match(&release.sha256);
    if good { Ok(release) } else { Err(Error::fault("Сведения о выпуске повреждены")) }
}

fn number(version: &str) -> Vec<u32> {
    version.split('.').filter_map(|part| part.parse().ok()).collect()
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

#[test]
fn reads_only_a_whole_manifest() {
    let sha = "a".repeat(64);
    let manifest = |version: &str, sha: &str| parse(format!(r#"{{"version": "{version}", "sha256": "{sha}"}}"#).as_bytes());
    assert_eq!(manifest("0.10.2", &sha).unwrap().version, "0.10.2");
    for (version, sha) in [("0.10", sha.as_str()), ("1.0.0/../x", &sha), ("1.0.0-beta", &sha), ("1.0.0", "abc"), ("1.0.0", &"A".repeat(64))] {
        assert!(manifest(version, sha).is_err(), "{version} {sha}");
    }
    assert!(parse(b"<html>").is_err());
    assert!(number("0.10.0") > number("0.9.12") && number("1.0.0") > number("0.99.99") && number("0.8.0") == number("0.8.0"));
}
