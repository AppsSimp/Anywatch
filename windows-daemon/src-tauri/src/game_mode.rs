use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};

use tokio::sync::mpsc;
use windows::Win32::Foundation::HWND;
use windows::Win32::UI::Accessibility::{SetWinEventHook, UnhookWinEvent, HWINEVENTHOOK};
use windows::Win32::UI::WindowsAndMessaging::{
    DispatchMessageW, GetClassNameW, GetMessageW, GetWindowTextW, TranslateMessage,
    EVENT_OBJECT_CREATE, EVENT_SYSTEM_FOREGROUND, MSG, WINEVENT_OUTOFCONTEXT,
    WINEVENT_SKIPOWNPROCESS,
};

use crate::state::AppState;

static GAME_MODE_TX: OnceLock<mpsc::UnboundedSender<()>> = OnceLock::new();
static LAST_TRIGGER_EPOCH_MS: AtomicU64 = AtomicU64::new(0);
const DEBOUNCE_COOLDOWN_MS: u64 = 15_000;

pub fn spawn_game_mode_monitor(state: AppState) {
    let (tx, mut rx) = mpsc::unbounded_channel::<()>();
    let _ = GAME_MODE_TX.set(tx);

    // Async consumer that triggers the 3-second cancel toast on the overlay
    tokio::spawn(async move {
        while rx.recv().await.is_some() {
            tracing::info!("Steam Big Picture window detected — triggering 3s cancel toast");
            state.trigger_game_mode_toast().await;
        }
    });

    // Dedicated Win32 thread with message loop for WINEVENT_OUTOFCONTEXT hooks
    std::thread::Builder::new()
        .name("anywatch-win-event-hook".to_string())
        .spawn(|| unsafe {
            let hook_fg: HWINEVENTHOOK = SetWinEventHook(
                EVENT_SYSTEM_FOREGROUND,
                EVENT_SYSTEM_FOREGROUND,
                None,
                Some(win_event_proc),
                0,
                0,
                WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS,
            );

            let hook_create: HWINEVENTHOOK = SetWinEventHook(
                EVENT_OBJECT_CREATE,
                EVENT_OBJECT_CREATE,
                None,
                Some(win_event_proc),
                0,
                0,
                WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS,
            );

            if hook_fg.is_invalid() && hook_create.is_invalid() {
                tracing::error!("Failed to install SetWinEventHook for Steam Big Picture detection");
                return;
            }

            tracing::info!("Installed Windows SetWinEventHook for Steam Big Picture detection");

            let mut msg = MSG::default();
            while GetMessageW(&mut msg, None, 0, 0).as_bool() {
                let _ = TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }

            if !hook_fg.is_invalid() {
                let _ = UnhookWinEvent(hook_fg);
            }
            if !hook_create.is_invalid() {
                let _ = UnhookWinEvent(hook_create);
            }
        })
        .ok();
}

unsafe extern "system" fn win_event_proc(
    _h_win_event_hook: HWINEVENTHOOK,
    event: u32,
    hwnd: HWND,
    id_object: i32,
    _id_child: i32,
    _id_event_thread: u32,
    _dwms_event_time: u32,
) {
    // Only inspect top-level window objects (OBJID_WINDOW == 0)
    if hwnd.is_invalid() || id_object != 0 {
        return;
    }

    if event != EVENT_SYSTEM_FOREGROUND && event != EVENT_OBJECT_CREATE {
        return;
    }

    let mut title_buf = [0u16; 256];
    let title_len = GetWindowTextW(hwnd, &mut title_buf);
    if title_len <= 0 {
        return;
    }
    let title = String::from_utf16_lossy(&title_buf[..title_len as usize]);

    let mut class_buf = [0u16; 128];
    let class_len = GetClassNameW(hwnd, &mut class_buf);
    let class_name = if class_len > 0 {
        String::from_utf16_lossy(&class_buf[..class_len as usize])
    } else {
        String::new()
    };

    if is_steam_big_picture(&title, &class_name) {
        let now_ms = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as u64)
            .unwrap_or(0);

        let prev = LAST_TRIGGER_EPOCH_MS.load(Ordering::Relaxed);
        if now_ms.saturating_sub(prev) >= DEBOUNCE_COOLDOWN_MS
            && LAST_TRIGGER_EPOCH_MS
                .compare_exchange(prev, now_ms, Ordering::SeqCst, Ordering::Relaxed)
                .is_ok()
        {
            if let Some(tx) = GAME_MODE_TX.get() {
                let _ = tx.send(());
            }
        }
    }
}

fn is_steam_big_picture(title: &str, class_name: &str) -> bool {
    let title_lower = title.to_lowercase();
    if title_lower.contains("steam big picture") {
        return true;
    }
    // Steam Big Picture on Windows often uses SDL_app class with "Steam" title
    if class_name == "SDL_app" && title_lower.contains("steam") {
        return true;
    }
    false
}
