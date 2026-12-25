//! The main window: its small form on top of the others and its way to the tray and back.

use crate::model::Result;
use crate::{Hub, settings};
use serde::{Deserialize, Serialize};
use std::sync::Mutex;
use std::time::Duration;
use tauri::{AppHandle, LogicalSize, Manager, PhysicalPosition, PhysicalRect, PhysicalSize, State, WebviewWindow};
use windows::Win32::Foundation::{COLORREF, HWND};
use windows::Win32::UI::WindowsAndMessaging::{
    GWL_EXSTYLE, GetWindowLongPtrW, HWND_TOPMOST, LWA_ALPHA, SWP_ASYNCWINDOWPOS, SWP_NOACTIVATE, SWP_NOMOVE, SWP_NOSIZE, SetLayeredWindowAttributes, SetWindowLongPtrW,
    SetWindowPos, WS_EX_LAYERED, WS_EX_TOPMOST,
};

pub const MAIN: &str = "main";
const SMALL: LogicalSize<f64> = LogicalSize::new(440.0, 156.0);
/// Everything in the small window still has its place at this size.
const SMALLEST: LogicalSize<f64> = LogicalSize::new(360.0, 156.0);
/// The user has to find the window again, so a fifth of it always stays.
const FADED: u8 = 80;

/// The size of the big window and whether it filled the screen, kept while the window is small.
#[derive(Default)]
pub struct Big(Mutex<Option<(LogicalSize<f64>, bool)>>);

/// Where the user has put the small window and how large it was there.
#[derive(Serialize, Deserialize)]
struct Place {
    position: PhysicalPosition<i32>,
    size: LogicalSize<f64>,
}

const PLACE: &str = "small.json";

/// The small window opens where it stood the last time, also after the app has closed.
pub fn remember(app: &AppHandle) {
    let (Some(window), Some(big)) = (app.get_webview_window(MAIN), app.try_state::<Big>()) else { return };
    if big.0.lock().unwrap().is_some() {
        let _ = keep_place(&window);
    }
}

fn keep_place(window: &WebviewWindow) -> Result<()> {
    // Windows takes a minimized window far away from any screen.
    if window.is_minimized()? {
        return Ok(());
    }
    let place = Place { position: window.outer_position()?, size: window.inner_size()?.to_logical(window.scale_factor()?) };
    settings::save(&window.state::<Hub>().folder.join(PLACE), &place)
}

/// Whether the middle of the window is on one of the screens, each with its scale: the user may have taken one away since.
fn seen(place: &Place, screens: &[(PhysicalRect<i32, u32>, f64)]) -> bool {
    screens.iter().any(|(screen, scale)| {
        let size = place.size.to_physical::<i32>(*scale);
        let within = |at: i32, size: i32, from: i32, room: u32| (from..from + room as i32).contains(&(at + size / 2));
        within(place.position.x, size.width, screen.position.x, screen.size.width)
            && within(place.position.y, size.height, screen.position.y, screen.size.height)
    })
}

/// Turns the window into the small player over the other windows or back. The big one comes to the middle of the screen the
/// small one stood on: grown from a corner, most of it would be out of sight.
#[tauri::command]
pub fn set_mini(window: WebviewWindow, hub: State<Hub>, big: State<Big>, on: bool) -> Result<()> {
    let mut big = big.0.lock().unwrap();
    if on == big.is_some() {
        return Ok(());
    }
    if on {
        window.set_fullscreen(false)?;
        let full = window.is_maximized()?;
        window.unmaximize()?;
        *big = Some((window.inner_size()?.to_logical(window.scale_factor()?), full));
        limit(&window, SMALLEST)?;
        let screens: Vec<_> = window.available_monitors()?.iter().map(|screen| (*screen.work_area(), screen.scale_factor())).collect();
        let place = settings::load::<Place>(&hub.folder.join(PLACE)).filter(|place| seen(place, &screens));
        // The place first: another screen may have another scale.
        if let Some(place) = &place {
            window.set_position(place.position)?;
        }
        window.set_size(place.map_or(SMALL, |place| place.size))?;
        window.set_always_on_top(true)?;
        // Without it Windows does not blow the player up when it is dragged to an edge of the screen.
        window.set_maximizable(false)?;
        tauri::async_runtime::spawn(stay_on_top(window.app_handle().clone(), window.hwnd()?.0 as isize));
        return fade(window, hub.settings().mini_fade);
    }
    let (size, full) = big.take().expect("the size of the big window");
    keep_place(&window)?;
    // Asked before the window grows, which may put most of it on the next screen.
    let screen = window.current_monitor()?;
    window.set_always_on_top(false)?;
    window.set_maximizable(true)?;
    let config = &window.app_handle().config().app.windows[0];
    limit(&window, LogicalSize::new(config.min_width.unwrap_or_default(), config.min_height.unwrap_or_default()))?;
    if let Some(screen) = screen {
        let area = screen.work_area();
        let size: PhysicalSize<u32> = size.to_physical(screen.scale_factor());
        let edge = edge(&window)?;
        let size = PhysicalSize::new(size.width.min(area.size.width), size.height.min(area.size.height));
        window.set_position(middle(area, PhysicalSize::new(size.width + edge.width, size.height + edge.height)))?;
        window.set_size(size)?;
    } else {
        window.set_size(size)?;
    }
    fade(window.clone(), 0)?;
    if full {
        window.maximize()?;
    }
    Ok(())
}

/// Once seen in the checks: the small window was no longer on top, though nobody had asked for that. It climbs back within a second.
async fn stay_on_top(app: AppHandle, window: isize) {
    while app.state::<Big>().0.lock().unwrap().is_some() {
        let window = HWND(window as *mut _);
        // SAFETY: Windows refuses the handle of a window that is gone.
        unsafe {
            if GetWindowLongPtrW(window, GWL_EXSTYLE) & WS_EX_TOPMOST.0 as isize == 0 {
                let _ = SetWindowPos(window, Some(HWND_TOPMOST), 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS);
            }
        }
        tokio::time::sleep(Duration::from_secs(1)).await;
    }
}

/// How far the window goes beyond what is seen of it: Windows keeps an invisible edge for the pointer.
fn edge(window: &WebviewWindow) -> tauri::Result<PhysicalSize<u32>> {
    let (outer, inner) = (window.outer_size()?, window.inner_size()?);
    Ok(PhysicalSize::new(outer.width - inner.width, outer.height - inner.height))
}

/// The least size counts the invisible edge in, so without it the window would become smaller than asked.
fn limit(window: &WebviewWindow, least: LogicalSize<f64>) -> tauri::Result<()> {
    let edge = edge(window)?.to_logical::<f64>(window.scale_factor()?);
    window.set_min_size(Some(LogicalSize::new(least.width + edge.width, least.height + edge.height)))
}

fn middle(area: &PhysicalRect<i32, u32>, size: PhysicalSize<u32>) -> PhysicalPosition<i32> {
    let at = |from: i32, room: u32, size: u32| from + (room as i32 - size as i32) / 2;
    PhysicalPosition::new(at(area.position.x, area.size.width, size.width), at(area.position.y, area.size.height, size.height))
}

/// Lets other windows show through this one, by `percent`.
#[tauri::command]
pub fn fade(window: WebviewWindow, percent: u8) -> Result<()> {
    let handle = window.hwnd()?;
    let layered = WS_EX_LAYERED.0 as isize;
    // SAFETY: the window is alive while its command runs, and the calls change only how it is drawn.
    unsafe {
        let style = GetWindowLongPtrW(handle, GWL_EXSTYLE);
        SetWindowLongPtrW(handle, GWL_EXSTYLE, if percent > 0 { style | layered } else { style & !layered });
        if percent > 0 {
            let left = 255 * u32::from(100 - percent.min(FADED)) / 100;
            let _ = SetLayeredWindowAttributes(handle, COLORREF(0), left as u8, LWA_ALPHA);
        }
    }
    Ok(())
}

/// Out of sight, while the music goes on. The page knows it is hidden and draws nothing.
pub fn hide(app: &AppHandle) {
    if let Some(window) = app.get_webview_window(MAIN) {
        let _ = window.hide();
        let _ = AsRef::<tauri::Webview>::as_ref(&window).hide();
    }
}

pub fn open(app: &AppHandle) {
    let Some(window) = app.get_webview_window(MAIN) else { return };
    let _ = AsRef::<tauri::Webview>::as_ref(&window).show();
    let _ = window.show();
    let _ = window.unminimize();
    let _ = window.set_focus();
    // Showing a window draws it anew, in full.
    if app.state::<Big>().0.lock().unwrap().is_some() {
        let _ = fade(window, app.state::<Hub>().settings().mini_fade);
    }
}

#[test]
fn a_place_on_a_screen_that_is_gone_does_not_count() {
    let screen = |x, y, width, height| PhysicalRect { position: PhysicalPosition::new(x, y), size: PhysicalSize::new(width, height) };
    let screens = [(screen(0, 0, 1920, 1032), 1.0), (screen(-2560, 0, 2560, 1400), 1.5)];
    let at = |x, y| seen(&Place { position: PhysicalPosition::new(x, y), size: SMALL }, &screens);
    assert!(at(1464, 867) && at(-2560, 1100), "in the corners");
    assert!(at(-200, 100), "between the two screens");
    assert!(!at(1800, 100) && !at(500, 1000), "mostly outside");
    assert!(!at(1950, 100) && !at(-32000, -32000), "nowhere");
}

#[test]
fn the_middle_of_any_screen() {
    let screen = |x, y, width, height| PhysicalRect { position: PhysicalPosition::new(x, y), size: PhysicalSize::new(width, height) };
    assert_eq!(middle(&screen(0, 0, 1920, 1040), PhysicalSize::new(1240, 800)), PhysicalPosition::new(340, 120));
    assert_eq!(middle(&screen(-2560, 40, 2560, 1400), PhysicalSize::new(1240, 800)), PhysicalPosition::new(-1900, 340), "on the left of the main one");
    assert_eq!(middle(&screen(0, 0, 1000, 700), PhysicalSize::new(1016, 709)), PhysicalPosition::new(-8, -4), "only the invisible edge is outside");
}
