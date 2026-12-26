#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod audio;
mod hls;
mod install;
mod library;
mod login;
mod lyrics;
mod model;
mod net;
mod originals;
mod settings;
mod transport;
mod tray;
mod updates;
mod vk;
mod window;
mod yandex;
mod youtube;

use audio::{Link, Player, Sound};
use library::{Library, Saved};
use lyrics::Lyrics;
use model::*;
use originals::{Base, Originals};
use serde::Serialize;
use serde_json::{Value, json};
use settings::{Secrets, Settings};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};
use std::time::Duration;
use tauri::http::{Response, StatusCode, header};
use tauri::{AppHandle, Emitter, Manager, RunEvent, State, WebviewWindowBuilder, WindowEvent};
use tokio::sync::Notify;
use updates::Updates;
use vk::Vk;
use yandex::Yandex;
use youtube::Youtube;

const PAGE_OF_APP: &str = "https://github.com/tandefal/vk-music-android";

struct Hub {
    folder: PathBuf,
    settings: RwLock<Settings>,
    changed: Notify,
    secrets: Mutex<Secrets>,
    vk: Vk,
    yandex: Yandex,
    youtube: Youtube,
    originals: Originals,
    library: Library,
    player: Player,
    updates: Updates,
}

impl Hub {
    fn new(app: &AppHandle) -> tauri::Result<Self> {
        let folder = app.path().app_data_dir()?;
        std::fs::create_dir_all(&folder)?;
        let mut settings: Settings = settings::load(&folder.join("settings.json")).unwrap_or_default();
        if settings.folder.as_os_str().is_empty() {
            settings.folder = app.path().audio_dir().or_else(|_| app.path().home_dir())?.join("MusicHub");
        }
        let secrets = settings::load_secrets(&folder.join("secrets.bin"));
        Ok(Self {
            vk: Vk::new(),
            yandex: Yandex::new(secrets.yandex.clone()),
            youtube: Youtube::new(secrets.youtube.clone(), folder.clone()),
            originals: Originals::new(folder.join("originals")),
            library: Library::new(&folder),
            player: Player::default(),
            updates: Updates::new(),
            settings: RwLock::new(settings),
            changed: Notify::new(),
            secrets: Mutex::new(secrets),
            folder,
        })
    }

    fn settings(&self) -> Settings {
        self.settings.read().unwrap().clone()
    }

    fn online(&self) -> Result<()> {
        if self.settings().offline { Err(Error::refusal("Включён офлайн-режим")) } else { Ok(()) }
    }

    /// None while «Без цензуры» is switched off.
    fn base(&self) -> Option<Arc<Base>> {
        self.originals.base().filter(|_| self.settings().uncensored)
    }

    fn has_original(&self, track: &Track) -> bool {
        self.base().is_some_and(|base| base.find(track).is_some())
    }

    async fn service_link(&self, app: &AppHandle, track: &Track) -> Result<Link> {
        match Service::of(&track.key) {
            Service::Vk => self.vk.link(app, track).await,
            Service::Yandex => self.yandex.link(track).await,
            Service::Youtube => self.youtube.link(track).await,
        }
    }

    /// The sound of a track: a file of «Загрузки», the original, or the audio of its service. A censored file gives way to an
    /// original and plays only while that is out of reach.
    async fn sound(&self, app: &AppHandle, track: &Track, fresh: bool) -> Result<Arc<Sound>> {
        let settings = self.settings();
        let original = self.has_original(track);
        let file = self.library.find(track);
        if let Some(file) = &file
            && (settings.offline || file.track.original || !original)
        {
            return Ok(self.file(file));
        }
        if settings.offline {
            return Err(Error::refusal("Включён офлайн-режим, а этот трек не скачан"));
        }
        let name = format!("{}|{original}", track.key);
        if fresh {
            self.player.forget(&track.key);
        } else if let Some(known) = self.player.known(&name) {
            return Ok(known);
        }
        match self.open(app, track, original).await {
            Ok(sound) => Ok(self.player.add(&name, sound)),
            Err(error) => file.map(|file| self.file(&file)).ok_or(error),
        }
    }

    /// The same sound each time: the player may still be reading the one it has.
    fn file(&self, saved: &Saved) -> Arc<Sound> {
        let known = self.player.known(&saved.track.key);
        known.unwrap_or_else(|| self.player.add(&saved.track.key, Sound::file(saved.file.clone(), saved.track.original)))
    }

    async fn open(&self, app: &AppHandle, track: &Track, original: bool) -> Result<Sound> {
        if original && let Some(link) = self.originals.link(track).await && let Ok(sound) = Sound::open(link).await {
            return Ok(sound);
        }
        if !self.settings().enabled(Service::of(&track.key)) {
            return Err(Error::refusal("Сервис этого трека выключен в настройках"));
        }
        Sound::open(self.service_link(app, track).await?).await
    }

    async fn save(&self, app: &AppHandle, track: &Track, sound: &Sound) -> Result<Saved> {
        let progress = |part: f64| {
            let _ = app.emit("progress", json!({ "key": track.key, "part": part }));
        };
        // A track is kept without its cover when the picture cannot be downloaded.
        let cover = match track.cover_large.as_deref().or(track.cover.as_deref()) {
            Some(link) if Service::of(&track.key) == Service::Youtube => self.youtube.picture(link).await.ok(),
            Some(link) => self.library.picture(link).await,
            None => None,
        };
        let saved = self.library.save(track, sound, &self.settings().folder, cover, progress).await?;
        if let Ok(Some(words)) = self.words(app, track).await {
            self.library.set_words(&track.key, &words);
        }
        Ok(saved)
    }

    async fn words(&self, app: &AppHandle, track: &Track) -> Result<Option<Lyrics>> {
        if self.has_original(track) && let Some(words) = self.originals.words(track).await {
            return Ok(Some(words));
        }
        match Service::of(&track.key) {
            Service::Vk => self.vk.lyrics(app, track).await,
            Service::Yandex => self.yandex.lyrics(track).await,
            // YouTube has none outside of its closed Music.
            Service::Youtube => Ok(None),
        }
    }

    /// The tracks saved with censorship, for which the base has an original, are replaced one by one.
    async fn replace_censored(&self, app: &AppHandle) {
        for saved in self.library.list() {
            if self.online().is_err() || saved.track.original || !self.has_original(&saved.track) {
                continue;
            }
            let Some(link) = self.originals.link(&saved.track).await else { continue };
            let Ok(sound) = Sound::open(link).await else { continue };
            if self.save(app, &saved.track, &sound).await.is_ok() {
                self.player.forget(&saved.track.key);
                let _ = app.emit("saved", ());
            }
        }
    }

    /// Signs in to Yandex Music or YouTube, or out of it with None. The sign-in of VK is its cookies in WebView2.
    fn sign(&self, service: Service, credential: Option<String>) -> Result<()> {
        let mut secrets = self.secrets.lock().unwrap();
        match service {
            Service::Vk => return Ok(()),
            Service::Yandex => {
                self.yandex.sign(credential.clone());
                secrets.yandex = credential;
            }
            Service::Youtube => {
                self.youtube.sign(credential.clone());
                secrets.youtube = credential;
            }
        }
        settings::save_secrets(&self.folder.join("secrets.bin"), &secrets)
    }

    /// A service that no longer takes the stored sign-in goes on with a guest: the chart and the search need no account.
    fn settle<T>(&self, service: Service, answer: Result<T>) -> Result<T> {
        let signed_in = match service {
            Service::Vk => false,
            Service::Yandex => self.yandex.signed_in(),
            Service::Youtube => self.youtube.signed_in(),
        };
        if signed_in && answer.as_ref().is_err_and(|error| error.kind == Kind::Login) {
            self.sign(service, None)?;
        }
        answer
    }
}

/// The base of originals is renewed once a day; the page then marks its tracks anew. New settings wake the loop at once.
async fn watch_originals(app: AppHandle) {
    let hub = app.state::<Hub>();
    loop {
        let settings = hub.settings();
        if settings.uncensored && !settings.offline {
            if hub.originals.refresh().await {
                let _ = app.emit("originals", ());
            }
            hub.replace_censored(&app).await;
        }
        let _ = tokio::time::timeout(Duration::from_secs(15 * 60), hub.changed.notified()).await;
    }
}

/// `agent` is what WebView2 calls itself: VK has given the cookies to this browser.
#[tauri::command]
async fn start(hub: State<'_, Hub>, agent: String) -> Result<Value> {
    let _ = hub.vk.agent.set(agent);
    let playlists: Value = settings::load(&hub.folder.join("playlists.json")).unwrap_or_else(|| json!([]));
    Ok(json!({ "version": env!("CARGO_PKG_VERSION"), "settings": hub.settings(), "saved": hub.library.list(), "playlists": playlists }))
}

/// The name of the account; None for a guest.
#[tauri::command]
async fn account(app: AppHandle, hub: State<'_, Hub>, service: Service) -> Result<Option<String>> {
    hub.online()?;
    let name = match service {
        Service::Vk => hub.vk.account(&app).await,
        Service::Yandex if hub.yandex.signed_in() => hub.yandex.account().await,
        Service::Youtube if hub.youtube.signed_in() => hub.youtube.account().await,
        _ => return Ok(None),
    };
    match hub.settle(service, name) {
        Err(error) if error.kind == Kind::Login => Ok(None),
        name => name.map(Some),
    }
}

#[tauri::command]
async fn list(app: AppHandle, hub: State<'_, Hub>, service: Service, source: Source, query: String, cursor: Option<String>) -> Result<Page> {
    hub.online()?;
    let base = hub.base();
    let cursor = cursor.as_deref();
    let page = match service {
        Service::Vk => hub.vk.list(&app, source, &query, cursor).await,
        Service::Yandex => hub.yandex.list(source, &query, cursor, base.clone()).await,
        Service::Youtube => hub.youtube.list(source, &query, cursor).await,
    };
    let mut page = hub.settle(service, page)?;
    for track in &mut page.tracks {
        track.original = base.as_ref().is_some_and(|base| base.find(track).is_some());
    }
    Ok(page)
}

/// Which of the tracks the page already shows have an original.
#[tauri::command]
async fn mark(hub: State<'_, Hub>, tracks: Vec<Track>) -> Result<Vec<bool>> {
    let base = hub.base();
    Ok(tracks.iter().map(|track| base.as_ref().is_some_and(|base| base.find(track).is_some())).collect())
}

#[tauri::command]
async fn playlists(app: AppHandle, hub: State<'_, Hub>, service: Service) -> Result<Vec<Card>> {
    hub.online()?;
    let found = match service {
        Service::Vk => hub.vk.playlists(&app).await,
        Service::Yandex => hub.yandex.playlists().await,
        Service::Youtube => hub.youtube.playlists().await,
    };
    hub.settle(service, found)
}

/// The friends of the account in VK, the only service that has them.
#[tauri::command]
async fn friends(app: AppHandle, hub: State<'_, Hub>) -> Result<Vec<Card>> {
    hub.online()?;
    hub.vk.friends(&app).await
}

/// People of VK by a name, a link or an id.
#[tauri::command]
async fn people(app: AppHandle, hub: State<'_, Hub>, text: String) -> Result<Vec<Card>> {
    hub.online()?;
    hub.vk.people(&app, text.trim()).await
}

/// The keys of all liked tracks, when the service gives them at once.
#[tauri::command]
async fn likes(hub: State<'_, Hub>, service: Service) -> Result<Vec<String>> {
    hub.online()?;
    if service == Service::Yandex && hub.yandex.signed_in() { hub.yandex.likes().await } else { Ok(vec![]) }
}

#[tauri::command]
async fn like(app: AppHandle, hub: State<'_, Hub>, track: Track, copy: Option<String>, add: bool) -> Result<()> {
    hub.online()?;
    let service = Service::of(&track.key);
    let done = match service {
        Service::Vk => hub.vk.like(&app, &track, copy, add).await,
        Service::Yandex => hub.yandex.like(&track, add).await,
        Service::Youtube => hub.youtube.like(&track, add).await,
    };
    hub.settle(service, done)
}

#[derive(Serialize)]
struct Prepared {
    url: String,
    original: bool,
    file: bool,
}

/// Opens a track, so the player starts at once. `fresh` asks for a new link after the old one has failed.
#[tauri::command]
async fn prepare(app: AppHandle, hub: State<'_, Hub>, track: Track, fresh: bool) -> Result<Prepared> {
    let sound = hub.sound(&app, &track, fresh).await?;
    Ok(Prepared { url: format!("http://stream.localhost/{}", sound.id), original: sound.original, file: sound.is_file() })
}

#[tauri::command]
async fn lyrics(app: AppHandle, hub: State<'_, Hub>, track: Track) -> Result<Option<Lyrics>> {
    if let Some(words) = hub.library.words(&track.key) {
        return Ok(Some(words));
    }
    hub.online()?;
    hub.words(&app, &track).await
}

#[tauri::command]
async fn save(app: AppHandle, hub: State<'_, Hub>, track: Track) -> Result<Saved> {
    hub.online()?;
    let sound = hub.sound(&app, &track, false).await?;
    if sound.is_file() {
        return hub.library.find(&track).ok_or_else(|| Error::fault("Файл трека пропал"));
    }
    hub.save(&app, &track, &sound).await
}

#[tauri::command]
async fn saved(hub: State<'_, Hub>) -> Result<Vec<Saved>> {
    Ok(hub.library.list())
}

#[tauri::command]
async fn remove(hub: State<'_, Hub>, key: String) -> Result<()> {
    hub.player.forget(&key);
    hub.library.remove(&key)
}

#[tauri::command]
async fn change(app: AppHandle, hub: State<'_, Hub>, settings: Settings) -> Result<()> {
    settings::save(&hub.folder.join("settings.json"), &settings)?;
    tray::keep(&app, settings.tray);
    *hub.settings.write().unwrap() = settings;
    hub.changed.notify_one();
    Ok(())
}

/// The playlists of MusicHub itself belong to the page; here they only get a safe place.
#[tauri::command]
async fn keep_playlists(hub: State<'_, Hub>, playlists: Value) -> Result<()> {
    settings::save(&hub.folder.join("playlists.json"), &playlists)
}

#[tauri::command]
async fn pick_folder(app: AppHandle, title: String) -> Result<Option<PathBuf>> {
    use tauri_plugin_dialog::DialogExt;
    let picked = tauri::async_runtime::spawn_blocking(move || app.dialog().file().set_title(title).blocking_pick_folder()).await;
    Ok(picked.ok().flatten().and_then(|folder| folder.into_path().ok()))
}

#[tauri::command]
async fn sign_in(app: AppHandle, hub: State<'_, Hub>, service: Service) -> Result<bool> {
    let proxy = if service == Service::Youtube { hub.youtube.proxy().await } else { None };
    let Some(credential) = login::ask(&app, &hub.vk, service, proxy).await? else { return Ok(false) };
    // VK may be another account now, so what is known about the last one goes.
    hub.vk.forget().await;
    hub.sign(service, Some(credential))?;
    Ok(true)
}

#[tauri::command]
async fn sign_out(app: AppHandle, hub: State<'_, Hub>, service: Service) -> Result<()> {
    if service == Service::Vk {
        login::forget_vk(&app)?;
        hub.vk.forget().await;
    }
    hub.sign(service, None)
}

/// Shows a saved track, or the whole folder, in the Explorer.
#[tauri::command]
async fn reveal(hub: State<'_, Hub>, key: Option<String>) -> Result<()> {
    use std::os::windows::process::CommandExt;
    let file = key.and_then(|key| hub.library.list().into_iter().find(|saved| saved.track.key == key)).map(|saved| saved.file);
    let mut explorer = std::process::Command::new("explorer.exe");
    match file {
        // Explorer reads the line by itself, and only in this form.
        Some(file) => explorer.raw_arg(format!("/select,\"{}\"", file.display())),
        None => {
            let folder = hub.settings().folder;
            std::fs::create_dir_all(&folder)?;
            explorer.arg(folder)
        }
    };
    explorer.spawn()?;
    Ok(())
}

#[tauri::command]
async fn open_page() -> Result<()> {
    std::process::Command::new("explorer.exe").arg(PAGE_OF_APP).spawn()?;
    Ok(())
}

/// The version of a newer release, if there is one.
#[tauri::command]
async fn check_update(hub: State<'_, Hub>) -> Result<Option<String>> {
    hub.updates.check().await
}

#[tauri::command]
async fn load_update(app: AppHandle, hub: State<'_, Hub>) -> Result<()> {
    hub.updates.load(|part| drop(app.emit("update", part))).await
}

/// Covers for the page: /saved/<key of a track of «Загрузки»> or /<host>/<path> of YouTube, which the page cannot open itself.
async fn cover(app: &AppHandle, link: &str) -> Response<Vec<u8>> {
    let hub = app.state::<Hub>();
    let body = match link.strip_prefix("saved/") {
        Some(key) => hub.library.cover(&key.replace("%3A", ":")),
        None => hub.youtube.picture(&format!("https://{link}")).await.ok(),
    };
    match body.and_then(|body| Some((library::image(&body)?, body))) {
        Some((kind, body)) => {
            let response = Response::builder().header(header::CONTENT_TYPE, kind).header(header::CACHE_CONTROL, "max-age=86400");
            response.body(body).expect("response")
        }
        None => audio::empty(StatusCode::NOT_FOUND),
    }
}

/// Windows 10 may have no WebView2, and without it there is no window to say so in.
fn browser_missing() -> bool {
    use windows::Win32::UI::WindowsAndMessaging::{IDYES, MB_ICONINFORMATION, MB_YESNO, MessageBoxW};
    use windows::core::w;
    if tauri::webview_version().is_ok() {
        return false;
    }
    let text = w!("Для MusicHub нужен компонент Microsoft Edge WebView2. Скачать его с сайта Microsoft?");
    // SAFETY: both texts are constants.
    if unsafe { MessageBoxW(None, text, w!("MusicHub"), MB_YESNO | MB_ICONINFORMATION) } == IDYES {
        let _ = std::process::Command::new("explorer.exe").arg("https://go.microsoft.com/fwlink/p/?LinkId=2124703").spawn();
    }
    true
}

fn main() {
    let first = std::env::args().nth(1);
    if first.as_deref() == Some(install::UPDATE) {
        return install::update(std::env::args().nth(2).as_deref());
    }
    let (installed, quit) = (install::installed(), first.as_deref() == Some(install::QUIT));
    if browser_missing() {
        return;
    }
    let mut app = tauri::Builder::default().plugin(tauri_plugin_dialog::init());
    // The installer is a program of its own, next to the app that runs.
    if installed || quit {
        app = app.plugin(tauri_plugin_single_instance::init(|app, arguments, _| match arguments.iter().any(|argument| argument == install::QUIT) {
            true => app.exit(0),
            false => window::open(app),
        }));
    }
    app.register_asynchronous_uri_scheme_protocol("stream", |context, request, responder| {
        let app = context.app_handle().clone();
        tauri::async_runtime::spawn(async move { responder.respond(app.state::<Hub>().player.serve(&request).await) });
    })
    .register_asynchronous_uri_scheme_protocol("cover", |context, request, responder| {
        let app = context.app_handle().clone();
        let link = request.uri().path_and_query().map_or("", |link| link.as_str()).trim_start_matches('/').to_owned();
        tauri::async_runtime::spawn(async move { responder.respond(cover(&app, &link).await) });
    })
    .setup(move |app| {
        let app = app.handle();
        if quit {
            // The app that runs would have got the word by now, so there is none.
            std::process::exit(0);
        }
        if !installed {
            return Ok(install::window(app)?);
        }
        app.manage(Hub::new(app)?);
        app.manage(window::Big::default());
        app.manage(tray::Playing::default());
        WebviewWindowBuilder::from_config(app, &app.config().app.windows[0])?.build()?;
        tray::build(app)?;
        tauri::async_runtime::spawn(watch_originals(app.clone()));
        tauri::async_runtime::spawn(install::settle(app.clone()));
        Ok(())
    })
    .on_window_event(|window, event| match (window.label(), event) {
        (window::MAIN, WindowEvent::CloseRequested { api, .. }) => {
            let app = window.app_handle();
            // Its other windows would keep the app running without this one.
            if !app.state::<Hub>().settings().tray {
                return app.exit(0);
            }
            api.prevent_close();
            window::hide(app);
        }
        (tray::MENU, WindowEvent::Focused(false)) => tray::leave(window),
        _ => {}
    })
    .invoke_handler(tauri::generate_handler![
        start, account, list, mark, playlists, friends, people, likes, like, prepare, lyrics, save, saved, remove, change, keep_playlists, pick_folder,
        sign_in, sign_out, reveal, open_page, check_update, load_update, window::set_mini, window::fade, tray::report, tray::playing, tray::choose,
        install::plan, install::install, install::finish, install::restart
    ])
    .build(tauri::generate_context!())
    .expect("MusicHub не запустился")
    .run(|app, event| {
        if let RunEvent::ExitRequested { .. } = event {
            window::remember(app);
        }
    });
}
