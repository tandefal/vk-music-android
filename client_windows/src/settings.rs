//! What the app keeps between starts in its folder of AppData.

use crate::model::{Result, Service};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use std::path::{Path, PathBuf};
use windows::Win32::Foundation::{HLOCAL, LocalFree};
use windows::Win32::Security::Cryptography::{CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptProtectData, CryptUnprotectData};

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Settings {
    pub vk: bool,
    pub yandex: bool,
    pub youtube: bool,
    /// Where new downloads go.
    pub folder: PathBuf,
    /// Whether the originals of censored tracks play instead of the audio of VK and Yandex Music.
    pub uncensored: bool,
    pub offline: bool,
    /// Whether the cross hides the window in the tray instead of closing the app.
    pub tray: bool,
    /// Whether a new version is downloaded by itself and then offered.
    pub auto_update: bool,
    /// How much of what is behind shows through the small player, in percent.
    pub mini_fade: u8,
}

impl Default for Settings {
    fn default() -> Self {
        Self { vk: true, yandex: true, youtube: true, folder: PathBuf::new(), uncensored: true, offline: false, tray: true, auto_update: true, mini_fade: 0 }
    }
}

impl Settings {
    pub fn enabled(&self, service: Service) -> bool {
        match service {
            Service::Vk => self.vk,
            Service::Yandex => self.yandex,
            Service::Youtube => self.youtube,
        }
    }
}

/// The sign-ins, which open whole accounts. VK's is not here: its cookies stay in WebView2, which guards them itself.
#[derive(Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct Secrets {
    pub yandex: Option<String>,
    pub youtube: Option<String>,
}

/// None when the file is not there or is damaged.
pub fn load<T: DeserializeOwned>(file: &Path) -> Option<T> {
    serde_json::from_slice(&std::fs::read(file).ok()?).ok()
}

pub fn save<T: Serialize>(file: &Path, value: &T) -> Result<()> {
    replace(file, &serde_json::to_vec_pretty(value)?)
}

/// Writes next to the file first, so a crash leaves the old one whole.
pub fn replace(file: &Path, body: &[u8]) -> Result<()> {
    let fresh = file.with_extension("tmp");
    std::fs::write(&fresh, body)?;
    Ok(std::fs::rename(&fresh, file)?)
}

pub fn load_secrets(file: &Path) -> Secrets {
    (std::fs::read(file).ok()).and_then(|body| dpapi(&body, false)).and_then(|body| serde_json::from_slice(&body).ok()).unwrap_or_default()
}

pub fn save_secrets(file: &Path, secrets: &Secrets) -> Result<()> {
    let body = dpapi(&serde_json::to_vec(secrets)?, true).ok_or_else(|| crate::model::Error::fault("Windows не зашифровала вход"))?;
    replace(file, &body)
}

/// Windows encrypts for this user of this computer only.
fn dpapi(data: &[u8], protect: bool) -> Option<Vec<u8>> {
    let input = CRYPT_INTEGER_BLOB { cbData: data.len() as u32, pbData: data.as_ptr().cast_mut() };
    let mut output = CRYPT_INTEGER_BLOB::default();
    // SAFETY: `input` points to `data` for both calls, and `output` is copied before Windows gets it back.
    unsafe {
        match protect {
            true => CryptProtectData(&input, None, None, None, None, CRYPTPROTECT_UI_FORBIDDEN, &mut output),
            false => CryptUnprotectData(&input, None, None, None, None, CRYPTPROTECT_UI_FORBIDDEN, &mut output),
        }
        .ok()?;
        let copy = std::slice::from_raw_parts(output.pbData, output.cbData as usize).to_vec();
        LocalFree(Some(HLOCAL(output.pbData.cast())));
        Some(copy)
    }
}

#[test]
fn secrets_come_back_and_are_not_plain() {
    let file = std::env::temp_dir().join(format!("musichub-secrets-{}", std::process::id()));
    save_secrets(&file, &Secrets { yandex: Some("y0_token".into()), youtube: None }).unwrap();
    assert!(!String::from_utf8_lossy(&std::fs::read(&file).unwrap()).contains("y0_token"));
    assert_eq!(load_secrets(&file).yandex.as_deref(), Some("y0_token"));
    std::fs::write(&file, b"damaged").unwrap();
    assert!(load_secrets(&file).yandex.is_none());
    std::fs::remove_file(&file).unwrap();
}
