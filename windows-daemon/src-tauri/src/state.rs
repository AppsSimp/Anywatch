use std::sync::Arc;
use std::time::Duration;

use futures_util::stream::SplitSink;
use futures_util::SinkExt;
use axum::extract::ws::{Message, WebSocket};
use serde_json::json;
use tauri::{Emitter, Manager};
use tokio::sync::{mpsc, oneshot, Mutex, RwLock};
use windows::core::PCWSTR;
use windows::Win32::UI::Shell::ShellExecuteW;
use windows::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;

use crate::discovery::DiscoveryService;
use crate::protocol::{
    AppProfile, ExtensionCommand, ExtensionState, GameModeAction, GameModePayload, HandoffMode,
    HandoffPayload, CANCEL_TOAST_DURATION_MS, DEFAULT_MOONLIGHT_APP_NAME, EXTRACT_COMMAND,
    PORT_DEVICE_HTTP_WS, PROTOCOL_VERSION,
};
use crate::wol;

#[derive(Default)]
pub struct ExtensionBridge {
    pub ws_sender: Mutex<Option<mpsc::UnboundedSender<String>>>,
    pub pending_extract: Mutex<Option<oneshot::Sender<ExtensionState>>>,
    pub last_state: RwLock<Option<ExtensionState>>,
}

impl ExtensionBridge {
    pub fn new() -> Self {
        Self::default()
    }

    pub async fn set_ws_sender(&self, sender: Option<mpsc::UnboundedSender<String>>) {
        let mut guard = self.ws_sender.lock().await;
        *guard = sender;
    }

    pub async fn update_state(&self, state: ExtensionState) {
        {
            let mut last = self.last_state.write().await;
            *last = Some(state.clone());
        }
        let mut pending = self.pending_extract.lock().await;
        if let Some(tx) = pending.take() {
            let _ = tx.send(state);
        }
    }

    /// Sends `{ "command": "EXTRACT_AND_PAUSE" }` over WebSocket and awaits response with timeout.
    pub async fn request_extract_and_pause(&self, timeout: Duration) -> Option<ExtensionState> {
        let sender_opt = { self.ws_sender.lock().await.clone() };
        if let Some(sender) = sender_opt {
            let (tx, rx) = oneshot::channel();
            {
                let mut pending = self.pending_extract.lock().await;
                *pending = Some(tx);
            }

            let cmd = ExtensionCommand {
                command: EXTRACT_COMMAND.to_string(),
            };
            if let Ok(json_str) = serde_json::to_string(&cmd) {
                if sender.send(json_str).is_ok() {
                    if let Ok(Ok(state)) = tokio::time::timeout(timeout, rx).await {
                        return Some(state);
                    }
                }
            }
            // Clear pending if timed out or send failed
            let mut pending = self.pending_extract.lock().await;
            *pending = None;
        }

        // Fallback to last cached state if available
        self.last_state.read().await.clone()
    }
}

pub type WsSink = SplitSink<WebSocket, Message>;

pub async fn forward_ws_outbound(mut rx: mpsc::UnboundedReceiver<String>, mut sink: WsSink) {
    while let Some(text) = rx.recv().await {
        if sink.send(Message::Text(text)).await.is_err() {
            break;
        }
    }
}

#[derive(Clone)]
pub struct AppState {
    pub device_id: String,
    pub device_name: String,
    pub local_ip: String,
    pub local_mac: Option<String>,
    pub profiles: Arc<RwLock<Vec<AppProfile>>>,
    pub discovery: DiscoveryService,
    pub extension_bridge: Arc<ExtensionBridge>,
    pub app_handle: Arc<RwLock<Option<tauri::AppHandle>>>,
    pub active_app: Arc<RwLock<Option<String>>>,
    pub game_mode_cancel_tx: Arc<Mutex<Option<oneshot::Sender<()>>>>,
    pub tv_webhook_url: Arc<RwLock<Option<String>>>,
    pub preferred_tv_mac: Arc<RwLock<Option<String>>>,
    pub last_extracted_state: Arc<RwLock<Option<ExtensionState>>>,
}

impl AppState {
    pub async fn set_app_handle(&self, handle: tauri::AppHandle) {
        let mut guard = self.app_handle.write().await;
        *guard = Some(handle);
    }

    pub async fn show_overlay_mode(&self, mode: &str, data: serde_json::Value, interactive: bool) {
        let handle_opt = self.app_handle.read().await.clone();
        if let Some(app) = handle_opt {
            if let Some(window) = app.get_webview_window("overlay") {
                let _ = window.set_ignore_cursor_events(!interactive);
                let _ = window.show();
                let _ = window.set_always_on_top(true);
                let payload = json!({
                    "mode": mode,
                    "data": data,
                });
                let _ = app.emit("overlay-mode", payload);
            }
        }
    }

    pub async fn hide_overlay(&self) {
        let handle_opt = self.app_handle.read().await.clone();
        if let Some(app) = handle_opt {
            if let Some(window) = app.get_webview_window("overlay") {
                let _ = window.set_ignore_cursor_events(true);
                let _ = window.hide();
            }
        }
    }

    pub async fn set_overlay_interactive(&self, interactive: bool) {
        let handle_opt = self.app_handle.read().await.clone();
        if let Some(app) = handle_opt {
            if let Some(window) = app.get_webview_window("overlay") {
                let _ = window.set_ignore_cursor_events(!interactive);
            }
        }
    }

    pub async fn resolve_url_for_handoff(&self, payload: &HandoffPayload) -> Option<String> {
        if let Some(ref url) = payload.payload.direct_url {
            let trimmed = url.trim();
            if !trimmed.is_empty() {
                return Some(trimmed.to_string());
            }
        }

        if payload.payload.mode == HandoffMode::AccountSync {
            let profiles = self.profiles.read().await;
            if let Some(profile) = profiles
                .iter()
                .find(|p| p.app_id == payload.payload.app_id)
            {
                if let Some(domain) = profile.web_domains.first() {
                    if domain != "*" {
                        if domain.starts_with("http://") || domain.starts_with("https://") {
                            return Some(domain.clone());
                        }
                        return Some(format!("https://{}", domain));
                    }
                }
            }
        }

        None
    }

    pub async fn handle_incoming_handoff(&self, payload: HandoffPayload) -> String {
        tracing::info!(
            event_id = %payload.event_id,
            app_id = %payload.payload.app_id,
            mode = ?payload.payload.mode,
            sender = %payload.sender_device.device_name,
            "Received incoming handoff"
        );

        {
            let mut active = self.active_app.write().await;
            *active = Some(payload.payload.app_id.clone());
        }

        let target_url = self.resolve_url_for_handoff(&payload).await;
        let state_clone = self.clone();

        tokio::spawn(async move {
            state_clone
                .show_overlay_mode(
                    "animation",
                    json!({
                        "title": payload.payload.metadata.title,
                        "sender": payload.sender_device.device_name,
                    }),
                    false,
                )
                .await;

            if let Some(url) = target_url {
                tokio::time::sleep(Duration::from_millis(350)).await;
                open_url_shell(&url);
            } else {
                tracing::warn!(app_id = %payload.payload.app_id, "No target URL resolved for handoff");
            }

            tokio::time::sleep(Duration::from_millis(1500)).await;
            state_clone.hide_overlay().await;
        });

        "executed".to_string()
    }

    pub async fn handle_incoming_game_mode(&self, payload: GameModePayload) -> String {
        tracing::info!(
            action = ?payload.action,
            launch_big_picture = payload.launch_big_picture,
            host_ip = %payload.host_ip,
            "Received incoming game-mode request"
        );

        match payload.action {
            GameModeAction::StartStream => {
                ensure_sunshine_running().await;
                if payload.launch_big_picture {
                    open_url_shell("steam://open/bigpicture");
                }
                "started".to_string()
            }
            GameModeAction::CancelStream | GameModeAction::StopStream => {
                self.cancel_game_mode().await;
                "cancelled".to_string()
            }
        }
    }

    pub async fn trigger_game_mode_toast(&self) {
        // Cancel any previously running toast countdown
        self.cancel_game_mode().await;

        let (tx, mut rx) = oneshot::channel::<()>();
        {
            let mut guard = self.game_mode_cancel_tx.lock().await;
            *guard = Some(tx);
        }

        self.show_overlay_mode(
            "game_toast",
            json!({
                "duration_ms": CANCEL_TOAST_DURATION_MS,
                "message": "Anywatch: передаю Steam Big Picture на ТВ..."
            }),
            true,
        )
        .await;

        let state_clone = self.clone();
        tokio::spawn(async move {
            tokio::select! {
                _ = &mut rx => {
                    tracing::info!("Game mode handoff cancelled by user");
                    state_clone.hide_overlay().await;
                }
                _ = tokio::time::sleep(Duration::from_millis(CANCEL_TOAST_DURATION_MS)) => {
                    {
                        let mut guard = state_clone.game_mode_cancel_tx.lock().await;
                        *guard = None;
                    }
                    state_clone.hide_overlay().await;
                    state_clone.execute_game_mode_to_tv().await;
                }
            }
        });
    }

    pub async fn cancel_game_mode(&self) {
        let mut guard = self.game_mode_cancel_tx.lock().await;
        if let Some(tx) = guard.take() {
            let _ = tx.send(());
        }
    }

    async fn execute_game_mode_to_tv(&self) {
        self.execute_sunshine_stream(None, DEFAULT_MOONLIGHT_APP_NAME, true)
            .await;
    }

    pub async fn execute_sunshine_stream(
        &self,
        target_device_id: Option<&str>,
        moonlight_app_name: &str,
        launch_big_picture: bool,
    ) {
        // 0. Ensure Sunshine is running on this PC
        ensure_sunshine_running().await;

        // 1. Optional TV Webhook (e.g. Home Assistant / smart plug / IR blaster)
        if let Some(webhook_url) = self.tv_webhook_url.read().await.clone() {
            if !webhook_url.is_empty() {
                let client = reqwest::Client::new();
                if let Err(e) = client.post(&webhook_url).send().await {
                    tracing::warn!("Failed to call TV webhook {}: {}", webhook_url, e);
                }
            }
        }

        // 2. Find target device (explicit ID or first Android TV) from LAN discovery
        let devices = self.discovery.list_devices().await;
        let tv_opt = match target_device_id {
            Some(id) => devices.into_iter().find(|d| d.device_id == id),
            None => devices
                .into_iter()
                .find(|d| d.device_type == crate::protocol::DeviceType::AndroidTv),
        };

        let tv_mac = tv_opt
            .as_ref()
            .and_then(|d| d.mac_address.clone())
            .or_else(|| self.preferred_tv_mac.try_read().ok().and_then(|g| g.clone()));

        if let Some(mac) = tv_mac {
            if let Err(e) = wol::send_wol(&mac).await {
                tracing::warn!("WoL failed for TV MAC {}: {}", mac, e);
            }
        }

        if let Some(tv) = tv_opt {
            let url = format!("http://{}:{}/game-mode", tv.ip, tv.http_port);
            let payload = GameModePayload {
                protocol_version: PROTOCOL_VERSION.to_string(),
                action: GameModeAction::StartStream,
                host_ip: self.local_ip.clone(),
                host_mac: self
                    .local_mac
                    .clone()
                    .unwrap_or_else(|| "00:00:00:00:00:00".to_string()),
                monitor_index: 0,
                launch_big_picture,
                moonlight_app_name: moonlight_app_name.to_string(),
            };

            let client = reqwest::Client::builder()
                .timeout(Duration::from_secs(5))
                .build()
                .unwrap_or_else(|_| reqwest::Client::new());

            match client.post(&url).json(&payload).send().await {
                Ok(resp) => {
                    tracing::info!(
                        status = %resp.status(),
                        target = %url,
                        app = %moonlight_app_name,
                        "Sent POST /game-mode to target"
                    );
                }
                Err(e) => {
                    tracing::warn!(target = %url, "Failed to send POST /game-mode: {}", e);
                }
            }
        } else {
            tracing::warn!("No target device discovered on LAN for Sunshine stream");
        }
    }

    pub fn match_profile_by_domain(&self, domain_or_url: &str, profiles: &[AppProfile]) -> Option<AppProfile> {
        let lower = domain_or_url.to_lowercase();
        for profile in profiles {
            for d in &profile.web_domains {
                if d != "*" && lower.contains(&d.to_lowercase()) {
                    return Some(profile.clone());
                }
            }
        }
        profiles
            .iter()
            .find(|p| p.web_domains.iter().any(|d| d == "*"))
            .cloned()
    }
}

/// Opens a URL or protocol URI (e.g. https://... or steam://open/bigpicture) via Windows ShellExecuteW.
pub fn open_url_shell(target: &str) {
    let target_wide: Vec<u16> = target.encode_utf16().chain(std::iter::once(0)).collect();
    let open_wide: Vec<u16> = "open\0".encode_utf16().collect();

    unsafe {
        ShellExecuteW(
            None,
            PCWSTR(open_wide.as_ptr()),
            PCWSTR(target_wide.as_ptr()),
            PCWSTR::null(),
            PCWSTR::null(),
            SW_SHOWNORMAL,
        );
    }
    tracing::info!(target = %target, "Executed ShellExecuteW");
}

/// Ensures Sunshine is running locally, launching `D:\Programs\Sunshine.lnk` (or fallback paths) if needed.
pub async fn ensure_sunshine_running() {
    let already_up = tokio::task::spawn_blocking(|| {
        use std::net::{SocketAddr, TcpStream};
        for port in [47989u16, 47990u16, 47984u16] {
            let addr: SocketAddr = ([127, 0, 0, 1], port).into();
            if TcpStream::connect_timeout(&addr, Duration::from_millis(150)).is_ok() {
                return true;
            }
        }
        false
    })
    .await
    .unwrap_or(false);

    if already_up {
        tracing::info!("Sunshine is already running locally");
        return;
    }

    let mut candidates: Vec<String> = Vec::new();
    if let Ok(custom) = std::env::var("ANYWATCH_SUNSHINE_PATH") {
        if !custom.trim().is_empty() {
            candidates.push(custom);
        }
    }
    candidates.push(r"D:\Programs\Sunshine.lnk".to_string());
    candidates.push(r"D:\Programs\Sunshine\sunshine.exe".to_string());
    candidates.push(r"C:\Program Files\Sunshine\sunshine.exe".to_string());

    if let Some(path) = candidates.into_iter().find(|p| std::path::Path::new(p).exists()) {
        tracing::info!(path = %path, "Launching Sunshine for screen/game streaming");
        open_url_shell(&path);
        tokio::time::sleep(Duration::from_millis(1500)).await;
    } else {
        tracing::warn!("Sunshine executable/shortcut not found (checked D:\\Programs\\Sunshine.lnk)");
    }
}

pub fn local_http_port() -> u16 {
    PORT_DEVICE_HTTP_WS
}
