//! The icon near the clock. Its menu is a page of the app in the style of the player, not the one Windows draws.

use crate::model::Result;
use crate::{Hub, window};
use serde::Deserialize;
use std::time::Duration;
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, LogicalSize, Manager, PhysicalPosition, PhysicalRect, PhysicalSize, State, WebviewUrl, WebviewWindow, WebviewWindowBuilder, Window};
use tokio::sync::Mutex;
use windows::Win32::UI::WindowsAndMessaging::GetForegroundWindow;

pub const MENU: &str = "tray";
const ICON: &str = "icon";
/// The menu of tray.html with the room for its shadow.
const SIZE: LogicalSize<f64> = LogicalSize::new(228.0, 176.0);
/// That room: the corner of the menu itself comes to the pointer.
const ROOM: f64 = 14.0;

/// Whether music plays, or None while the player is empty. The player tells it, the menu asks.
#[derive(Default)]
pub struct Playing(std::sync::Mutex<Option<bool>>);

#[tauri::command]
pub async fn report(app: AppHandle, state: State<'_, Playing>, playing: Option<bool>) -> Result<()> {
    *state.0.lock().unwrap() = playing;
    Ok(app.emit_to(MENU, "playing", playing)?)
}

#[tauri::command]
pub async fn playing(state: State<'_, Playing>) -> Result<Option<bool>> {
    Ok(*state.0.lock().unwrap())
}

pub fn build(app: &AppHandle) -> tauri::Result<()> {
    let icon = app.default_window_icon().expect("the icon of the app").clone();
    let tray = TrayIconBuilder::with_id(ICON).icon(icon).tooltip("MusicHub").on_tray_icon_event(|tray, event| {
        let app = tray.app_handle().clone();
        match event {
            // The page takes a moment to load, and the pointer comes to the icon before it clicks.
            TrayIconEvent::Enter { .. } => drop(tauri::async_runtime::spawn(async move { menu(&app).await.map(drop) })),
            TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } => window::open(&app),
            TrayIconEvent::Click { button: MouseButton::Right, button_state: MouseButtonState::Up, position, .. } => {
                tauri::async_runtime::spawn(async move { show(&app, position).await });
            }
            _ => {}
        }
    });
    tray.build(app)?;
    keep(app, app.state::<Hub>().settings().tray);
    Ok(())
}

/// Without «Сворачивать в трей» the app has no icon there.
pub fn keep(app: &AppHandle, on: bool) {
    if let Some(tray) = app.tray_by_id(ICON) {
        let _ = tray.set_visible(on);
    }
}

/// Made once and then only hidden. Must not run on the main thread: WebView2 would wait for itself.
async fn menu(app: &AppHandle) -> tauri::Result<WebviewWindow> {
    static ONE: Mutex<()> = Mutex::const_new(());
    let _one = ONE.lock().await;
    if let Some(menu) = app.get_webview_window(MENU) {
        return Ok(menu);
    }
    WebviewWindowBuilder::new(app, MENU, WebviewUrl::App("tray.html".into()))
        .title("MusicHub")
        .inner_size(SIZE.width, SIZE.height)
        .resizable(false)
        .decorations(false)
        .transparent(true)
        .shadow(false)
        .always_on_top(true)
        .skip_taskbar(true)
        .visible(false)
        .build()
}

async fn show(app: &AppHandle, pointer: PhysicalPosition<f64>) -> tauri::Result<()> {
    let menu = menu(app).await?;
    let screen = menu.monitor_from_point(pointer.x, pointer.y)?.or(menu.primary_monitor()?);
    if let Some(screen) = screen {
        let scale = screen.scale_factor();
        menu.set_position(place(screen.work_area(), pointer, SIZE.to_physical(scale), (ROOM * scale) as i32))?;
        // Another screen may have another scale.
        menu.set_size(SIZE)?;
    }
    menu.show()?;
    menu.set_focus()
}

/// The menu goes away once the user turns to anything else. WebView2 also loses the focus for a moment while it is getting it,
/// so what counts is the window that is in front a little later.
pub fn leave(menu: &Window) {
    let menu = menu.clone();
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(Duration::from_millis(120)).await;
        // SAFETY: it takes nothing and only tells a handle.
        if menu.hwnd().is_ok_and(|menu| menu != unsafe { GetForegroundWindow() }) {
            let _ = menu.hide();
        }
    });
}

/// Above the pointer and to the right of it, moved to where the whole menu fits.
fn place(area: &PhysicalRect<i32, u32>, pointer: PhysicalPosition<f64>, size: PhysicalSize<i32>, room: i32) -> PhysicalPosition<i32> {
    let fit = |at: i32, from: i32, length: u32, size: i32| at.min(from + length as i32 - size + room).max(from - room);
    PhysicalPosition::new(
        fit(pointer.x as i32 - room, area.position.x, area.size.width, size.width),
        fit(pointer.y as i32 - size.height + room, area.position.y, area.size.height, size.height),
    )
}

#[derive(Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Choice {
    Open,
    Toggle,
    Quit,
    /// Esc: nothing is chosen.
    None,
}

#[tauri::command]
pub async fn choose(app: AppHandle, choice: Choice) {
    if let Some(menu) = app.get_webview_window(MENU) {
        let _ = menu.hide();
    }
    match choice {
        Choice::Open => window::open(&app),
        Choice::Toggle => drop(app.emit_to(window::MAIN, "toggle", ())),
        Choice::Quit => app.exit(0),
        Choice::None => {}
    }
}

#[test]
fn the_menu_stays_on_the_screen() {
    let screen = |x, y, width, height| PhysicalRect { position: PhysicalPosition::new(x, y), size: PhysicalSize::new(width, height) };
    let at = |area, x, y| place(&area, PhysicalPosition::new(x, y), PhysicalSize::new(228, 176), 14);
    assert_eq!(at(screen(0, 0, 1920, 1040), 1000.0, 1060.0), PhysicalPosition::new(986, 878), "over the taskbar, not on it");
    assert_eq!(at(screen(0, 0, 1920, 1040), 1900.0, 1060.0), PhysicalPosition::new(1706, 878), "at the right edge");
    assert_eq!(at(screen(0, 40, 1920, 1040), 1000.0, 20.0), PhysicalPosition::new(986, 26), "under a taskbar on the top");
    assert_eq!(at(screen(-1280, 0, 1280, 1000), -1270.0, 500.0), PhysicalPosition::new(-1284, 338), "on another screen");
}
