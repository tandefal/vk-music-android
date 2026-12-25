//! One file for everything. Started from any other place it is the installer: it puts itself and one more copy of itself, the
//! updater, into the folder of the app. The updater changes the file of the app for a new version while the app is closed.

use crate::model::{Error, Result};
use crate::{Hub, settings};
use serde::Serialize;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::{Duration, Instant};
use tauri::{AppHandle, Manager, WebviewUrl, WebviewWindowBuilder};
use windows::Win32::Foundation::{CloseHandle, WAIT_OBJECT_0};
use windows::Win32::System::Com::{CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED, CoCreateInstance, CoInitializeEx, CoUninitialize, IPersistFile};
use windows::Win32::System::Threading::{OpenProcess, PROCESS_SYNCHRONIZE, PROCESS_TERMINATE, TerminateProcess, WaitForSingleObject};
use windows::Win32::UI::Shell::{IShellLinkW, ShellLink};
use windows::Win32::UI::WindowsAndMessaging::{FindWindowW, GetWindowThreadProcessId};
use windows::core::{HSTRING, Interface};

pub const WINDOW: &str = "setup";
const APP: &str = "MusicHub.exe";
/// Next to it the exe is the app and not the installer. The name is its own: a folder with downloads may hold any updater.exe.
const UPDATER: &str = "MusicHubUpdater.exe";
/// A new version that is here and checked.
pub const FRESH: &str = "MusicHub.new.exe";
/// Tells the updater to work, with the number of the process to wait for.
pub const UPDATE: &str = "--update";
/// Tells the app that runs to close.
pub const QUIT: &str = "--quit";

pub fn folder() -> std::io::Result<PathBuf> {
    Ok(std::env::current_exe()?.parent().expect("the folder of the exe").to_owned())
}

pub fn installed() -> bool {
    folder().is_ok_and(|folder| folder.join(UPDATER).is_file())
}

pub fn window(app: &AppHandle) -> tauri::Result<()> {
    WebviewWindowBuilder::new(app, WINDOW, WebviewUrl::App("setup.html".into()))
        .title("Установка MusicHub")
        .inner_size(520.0, 590.0)
        .resizable(false)
        .maximizable(false)
        .decorations(false)
        .center()
        .build()?;
    Ok(())
}

#[derive(Serialize)]
pub struct Plan {
    /// Where the app is already, or where it goes by default.
    folder: PathBuf,
    /// What it takes there, in bytes: the app and its updater.
    size: u64,
}

#[tauri::command]
pub async fn plan(app: AppHandle) -> Result<Plan> {
    let known: Option<PathBuf> = settings::load(&note(&app)?);
    let folder = match known.filter(|folder| folder.join(APP).is_file()) {
        Some(folder) => folder,
        None => app.path().data_dir()?.join("MusicHub"),
    };
    Ok(Plan { folder, size: 2 * std::fs::metadata(std::env::current_exe()?)?.len() })
}

/// The app writes down where it lives, so a newer installer finds it in a folder the user has picked.
fn note(app: &AppHandle) -> Result<PathBuf> {
    Ok(app.path().app_data_dir()?.join("installed.json"))
}

/// Puts the files in their places. Then the window offers the sign-ins, which are kept where the app will find them, so from here
/// on the installer has the core of the app. `agent` is what WebView2 calls itself, as in `start`.
#[tauri::command]
pub async fn install(app: AppHandle, folder: PathBuf, shortcut: bool, agent: String) -> Result<()> {
    let refused = |_| Error::refusal("В эту папку установить не получилось. Выберите другую");
    let me = std::env::current_exe()?;
    let body = std::fs::read(&me)?;
    std::fs::create_dir_all(&folder).map_err(refused)?;
    close(&app)?;
    if me != folder.join(APP) {
        // Written anew, not copied: Windows would keep asking about a copy of a downloaded file.
        std::fs::write(folder.join(FRESH), &body).map_err(refused)?;
        let placed = place(&folder, Duration::from_secs(5));
        if placed.is_err() {
            let _ = std::fs::remove_file(folder.join(FRESH));
        }
        placed.map_err(refused)?;
    }
    std::fs::write(folder.join(UPDATER), &body).map_err(refused)?;
    if shortcut {
        link(&app.path().desktop_dir()?.join("MusicHub.lnk"), &folder.join(APP)).map_err(|error| Error::fault(format!("Ярлык не создан: {error}")))?;
    }
    if app.manage(Hub::new(&app)?) {
        let _ = app.state::<Hub>().vk.agent.set(agent);
    }
    Ok(())
}

/// The installer has done its work, and the app begins.
#[tauri::command]
pub async fn finish(app: AppHandle, folder: PathBuf) -> Result<()> {
    start(&folder)?;
    app.exit(0);
    Ok(())
}

/// Closes the app that runs, from whatever folder and maybe in the tray: it holds its file, and it would take the new one for a
/// second copy of itself.
fn close(app: &AppHandle) -> Result<()> {
    // By this window the copies of the app find each other: see tauri-plugin-single-instance.
    let [class, name] = ["sic", "siw"].map(|end| HSTRING::from(format!("{}-{end}", app.config().identifier)));
    // SAFETY: the handle is checked, used only here and closed.
    unsafe {
        let Ok(window) = FindWindowW(&class, &name) else { return Ok(()) };
        let mut id = 0;
        GetWindowThreadProcessId(window, Some(&mut id));
        let Ok(process) = OpenProcess(PROCESS_SYNCHRONIZE | PROCESS_TERMINATE, false, id) else { return Ok(()) };
        Command::new(std::env::current_exe()?).arg(QUIT).spawn()?;
        if WaitForSingleObject(process, 4_000) != WAIT_OBJECT_0 {
            // It hangs, or it is older than this word.
            let _ = TerminateProcess(process, 0);
            WaitForSingleObject(process, 4_000);
        }
        let _ = CloseHandle(process);
    }
    Ok(())
}

fn start(folder: &Path) -> std::io::Result<()> {
    Command::new(folder.join(APP)).current_dir(folder).spawn().map(drop)
}

/// Puts the new version in the place of the old one, which may need a while to let go of its file.
fn place(folder: &Path, patience: Duration) -> std::io::Result<()> {
    let began = Instant::now();
    loop {
        match std::fs::rename(folder.join(FRESH), folder.join(APP)) {
            Err(error) if error.kind() != std::io::ErrorKind::NotFound && began.elapsed() < patience => std::thread::sleep(Duration::from_millis(100)),
            done => return done,
        }
    }
}

fn link(file: &Path, target: &Path) -> windows::core::Result<()> {
    // SAFETY: plain COM calls on this thread, and everything they get outlives them.
    unsafe {
        let ready = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
        let made = (|| {
            let link: IShellLinkW = CoCreateInstance(&ShellLink, None, CLSCTX_INPROC_SERVER)?;
            link.SetPath(&HSTRING::from(target))?;
            link.SetWorkingDirectory(&HSTRING::from(target.parent().expect("the folder of the app")))?;
            link.cast::<IPersistFile>()?.Save(&HSTRING::from(file), true)
        })();
        if ready.is_ok() {
            CoUninitialize();
        }
        made
    }
}

/// The app starts its updater and closes.
#[tauri::command]
pub async fn restart(app: AppHandle) -> Result<()> {
    let folder = folder()?;
    Command::new(folder.join(UPDATER)).args([UPDATE, &std::process::id().to_string()]).current_dir(&folder).spawn()?;
    app.exit(0);
    Ok(())
}

/// The whole work of the updater. When the new version cannot take the place, the old one starts again.
pub fn update(process: Option<&str>) {
    if let Some(process) = process.and_then(|process| process.parse().ok()) {
        // SAFETY: the handle is used only here and closed.
        unsafe {
            if let Ok(process) = OpenProcess(PROCESS_SYNCHRONIZE, false, process) {
                WaitForSingleObject(process, 30_000);
                let _ = CloseHandle(process);
            }
        }
    }
    if let Ok(folder) = folder() {
        let _ = place(&folder, Duration::from_secs(20));
        let _ = start(&folder);
    }
}

/// After an update the updater next to the app is still the old one, and it may be closing right now.
pub async fn settle(app: AppHandle) {
    tokio::time::sleep(Duration::from_secs(5)).await;
    let _ = (|| -> Result<()> {
        let (folder, body) = (folder()?, std::fs::read(std::env::current_exe()?)?);
        if std::fs::read(folder.join(UPDATER))? != body {
            settings::replace(&folder.join(UPDATER), &body)?;
        }
        settings::save(&note(&app)?, &folder)
    })();
}

#[cfg(test)]
mod tests {
    use super::*;

    fn scratch(name: &str) -> PathBuf {
        let folder = std::env::temp_dir().join(format!("musichub-{name}-{}", std::process::id()));
        std::fs::create_dir_all(&folder).unwrap();
        folder
    }

    #[test]
    fn a_new_version_waits_until_the_old_one_has_closed() {
        let folder = scratch("update");
        // A program that runs for two seconds stands in for the app.
        std::fs::copy(r"C:\Windows\System32\PING.EXE", folder.join(APP)).unwrap();
        std::fs::write(folder.join(FRESH), b"new").unwrap();
        let mut app = Command::new(folder.join(APP)).args(["-n", "3", "127.0.0.1"]).stdout(std::process::Stdio::null()).spawn().unwrap();
        assert!(place(&folder, Duration::ZERO).is_err(), "its file is taken");
        assert_ne!(std::fs::read(folder.join(APP)).unwrap(), b"new", "and stays whole");
        place(&folder, Duration::from_secs(15)).unwrap();
        assert_eq!(std::fs::read(folder.join(APP)).unwrap(), b"new");
        assert!(app.try_wait().unwrap().is_some(), "only after it has closed");
        assert!(!folder.join(FRESH).exists());
        let began = Instant::now();
        assert!(place(&folder, Duration::from_secs(15)).is_err() && began.elapsed() < Duration::from_secs(1), "nothing to wait for");
        std::fs::remove_dir_all(&folder).unwrap();
    }

    #[test]
    fn the_shortcut_opens_the_app() {
        let folder = scratch("shortcut");
        let (file, target) = (folder.join("MusicHub.lnk"), folder.join(APP));
        std::fs::write(&target, b"").unwrap();
        link(&file, &target).unwrap();
        // Windows itself tells where it leads; the folders above may have a short and a long name.
        let end = Path::new(folder.file_name().unwrap()).join(APP);
        let ask = format!("(New-Object -ComObject WScript.Shell).CreateShortcut('{}').TargetPath -like '*\\{}'", file.display(), end.display());
        let answer = Command::new("powershell").args(["-NoProfile", "-Command", &ask]).output().unwrap();
        assert_eq!(String::from_utf8_lossy(&answer.stdout).trim(), "True");
        std::fs::remove_dir_all(&folder).unwrap();
    }
}
