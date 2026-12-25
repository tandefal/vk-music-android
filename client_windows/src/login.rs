//! The sign-in pages of the services in a window of their own. The app takes what it signs requests with and closes it.

use crate::model::*;
use crate::vk::Vk;
use crate::{vk, yandex, youtube};
use reqwest::Url;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tauri::{AppHandle, Manager, WebviewUrl, WebviewWindow, WebviewWindowBuilder};

const WINDOW: &str = "login";

/// What the service signs requests with, empty for VK, whose cookies stay in WebView2; None when the user has closed the window.
/// `proxy` is the way of the window to pages the provider closes.
pub async fn ask(app: &AppHandle, vk: &Vk, service: Service, proxy: Option<String>) -> Result<Option<String>> {
    if let Some(open) = app.get_webview_window(WINDOW) {
        let _ = open.set_focus();
        return Ok(None);
    }
    let (start, title) = match service {
        // The mobile site fits the window, and its session is the one the requests of the app belong to.
        Service::Vk => ("https://m.vk.ru/", "Вход в VK"),
        Service::Yandex => (yandex::LOGIN_URL, "Вход в Яндекс"),
        Service::Youtube => (youtube::LOGIN_URL, "Вход в YouTube"),
    };
    // Yandex returns the token in the address of a page, which need not load.
    let token = Arc::new(Mutex::new(None));
    let seen = token.clone();
    let mut builder = WebviewWindowBuilder::new(app, WINDOW, WebviewUrl::External(start.parse().expect("sign-in address")))
        .title(format!("{title} — MusicHub"))
        .inner_size(520.0, 760.0)
        .center()
        .on_navigation(move |link| {
            let found = yandex::token(link);
            let go = found.is_none() && matches!(link.scheme(), "https" | "about");
            if found.is_some() {
                *seen.lock().unwrap() = found;
            }
            go
        });
    if service != Service::Vk {
        // Its cookies vanish with the window, so the rest of the account does not stay in the app.
        builder = builder.incognito(true);
    }
    if let Some(proxy) = proxy.and_then(|proxy| proxy.parse().ok()) {
        // A browser with other options needs a folder of its own.
        let folder = app.path().app_local_data_dir().map_err(|error| Error::fault(format!("Нет папки приложения: {error}")))?;
        builder = builder.proxy_url(proxy).data_directory(folder.join("sign-in"));
    }
    let window = builder.build().map_err(|error| Error::fault(format!("Окно входа не открылось: {error}")))?;

    let mut checked = String::new();
    loop {
        tokio::time::sleep(Duration::from_millis(700)).await;
        if app.get_webview_window(WINDOW).is_none() {
            return Ok(None);
        }
        let found = match service {
            Service::Yandex => token.lock().unwrap().take(),
            Service::Youtube => window.url().ok().and_then(|link| youtube::cookies(&link, cookies(&window, youtube::SITE))),
            Service::Vk => {
                // VK is asked again only after the page has changed something.
                let current = cookies(&window, vk::TOKEN_URL);
                if current != checked && vk.accepts(&current).await {
                    Some(String::new())
                } else {
                    checked = current;
                    None
                }
            }
        };
        if found.is_some() {
            let _ = window.destroy();
            return Ok(found);
        }
    }
}

pub fn cookies(window: &WebviewWindow, link: &str) -> String {
    let link = Url::parse(link).expect("cookie address");
    let cookies = window.cookies_for_url(link).unwrap_or_default();
    cookies.iter().map(|cookie| format!("{}={}", cookie.name(), cookie.value())).collect::<Vec<_>>().join("; ")
}

/// The sign-in of VK is its cookies.
pub fn forget_vk(app: &AppHandle) -> Result<()> {
    let window = app.get_webview_window("main").ok_or_else(|| Error::fault("Окно закрыто"))?;
    let cookies = window.cookies().map_err(|error| Error::fault(format!("Нет доступа к cookies: {error}")))?;
    let of_vk = |domain: &str| ["vk.ru", "vk.com"].iter().any(|site| domain.trim_start_matches('.').ends_with(site));
    for cookie in cookies.into_iter().filter(|cookie| cookie.domain().is_some_and(of_vk)) {
        window.delete_cookie(cookie).map_err(|error| Error::fault(format!("Вход не удалён: {error}")))?;
    }
    Ok(())
}
