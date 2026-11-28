#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod discovery;
mod game_mode;
mod protocol;
mod server;
mod state;
mod wol;

use std::net::UdpSocket as StdUdpSocket;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use serde_json::json;
use tauri::{
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    Manager, State,
};
use tauri_plugin_global_shortcut::{Code, GlobalShortcutExt, Modifiers, Shortcut, ShortcutState};
use tokio::sync::{Mutex, RwLock};
use uuid::Uuid;

use crate::discovery::{DiscoveredDeviceDto, DiscoveryService};
use crate::protocol::{
    AppProfile, DeviceType, ExtensionState, HandoffInnerPayload, HandoffMetadata, HandoffMode,
    HandoffPayload, SenderDevice, DEFAULT_TTL_SECONDS, PROTOCOL_VERSION,
};
use crate::state::{AppState, ExtensionBridge};

fn load_profiles() -> Vec<AppProfile> {
    let mut profiles = Vec::new();
    let candidate_dirs = [
        PathBuf::from("../profiles"),
        PathBuf::from("../../profiles"),
        PathBuf::from("../../../profiles"),
        PathBuf::from("profiles"),
    ];

    for dir in &candidate_dirs {
        if dir.is_dir() {
            if let Ok(entries) = std::fs::read_dir(dir) {
                for entry in entries.flatten() {
                    let path = entry.path();
                    if path.extension().and_then(|s| s.to_str()) == Some("json") {
                        if let Ok(content) = std::fs::read_to_string(&path) {
                            if let Ok(profile) = serde_json::from_str::<AppProfile>(&content) {
                                profiles.push(profile);
                            }
                        }
                    }
                }
            }
            if !profiles.is_empty() {
                tracing::info!("Loaded {} profile(s) from {:?}", profiles.len(), dir);
                return profiles;
            }
        }
    }

    // Embedded fallbacks from /profiles/*.json
    let embedded = [
        include_str!("../../../profiles/youtube.json"),
        include_str!("../../../profiles/kinopoisk.json"),
        include_str!("../../../profiles/browser_generic.json"),
    ];
    for raw in embedded {
        if let Ok(profile) = serde_json::from_str::<AppProfile>(raw) {
            profiles.push(profile);
        }
    }
    tracing::info!("Loaded {} embedded fallback profile(s)", profiles.len());
    profiles
}

fn get_local_ip() -> String {
    if let Ok(sock) = StdUdpSocket::bind("0.0.0.0:0") {
        if sock.connect("8.8.8.8:80").is_ok() {
            if let Ok(addr) = sock.local_addr() {
                return addr.ip().to_string();
            }
        }
    }
    "127.0.0.1".to_string()
}

fn get_local_mac() -> Option<String> {
    use windows::Win32::NetworkManagement::IpHelper::{
        GetAdaptersAddresses, GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_DNS_SERVER,
        GAA_FLAG_SKIP_MULTICAST, IP_ADAPTER_ADDRESSES_LH,
    };
    use windows::Win32::NetworkManagement::Ndis::IfOperStatusUp;
    use windows::Win32::Networking::WinSock::AF_INET;

    let mut buf_len: u32 = 15000;
    let mut buf = vec![0u8; buf_len as usize];
    let flags = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;

    let res = unsafe {
        GetAdaptersAddresses(
            AF_INET.0 as u32,
            flags,
            None,
            Some(buf.as_mut_ptr() as *mut IP_ADAPTER_ADDRESSES_LH),
            &mut buf_len,
        )
    };

    if res != 0 {
        return None;
    }

    let mut ptr = buf.as_ptr() as *const IP_ADAPTER_ADDRESSES_LH;
    while !ptr.is_null() {
        let adapter = unsafe { &*ptr };
        if adapter.OperStatus == IfOperStatusUp && adapter.PhysicalAddressLength == 6 {
            let mac = &adapter.PhysicalAddress[..6];
            if mac.iter().any(|&b| b != 0) {
                return Some(format!(
                    "{:02X}:{:02X}:{:02X}:{:02X}:{:02X}:{:02X}",
                    mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]
                ));
            }
        }
        ptr = adapter.Next;
    }
    None
}

fn get_device_name() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "Windows PC".to_string())
}

#[tauri::command]
async fn get_lan_devices(state: State<'_, AppState>) -> Result<Vec<DiscoveredDeviceDto>, String> {
    Ok(state.discovery.list_devices().await)
}

#[tauri::command]
async fn send_handoff(
    target_device_id: String,
    state: State<'_, AppState>,
) -> Result<String, String> {
    let target = state
        .discovery
        .get_device(&target_device_id)
        .await
        .ok_or_else(|| format!("Target device '{}' not found or offline", target_device_id))?;

    let extracted = state.last_extracted_state.read().await.clone();
    let profiles = state.profiles.read().await.clone();

    let (app_id, mode, timestamp_ms, title, direct_url) = match extracted {
        Some(ext) => {
            let domain_hint = ext.domain.as_deref().unwrap_or(&ext.url);
            let matched = state.match_profile_by_domain(domain_hint, &profiles);
            let app_id = matched
                .as_ref()
                .map(|p| p.app_id.clone())
                .unwrap_or_else(|| "org.chromium.generic".to_string());
            let mode = matched
                .as_ref()
                .map(|p| p.default_mode)
                .unwrap_or(HandoffMode::DirectParse);
            let url = ext.direct_url.or(Some(ext.url));
            (app_id, mode, ext.timestamp_ms, ext.title, url)
        }
        None => (
            "org.chromium.generic".to_string(),
            HandoffMode::DirectParse,
            0,
            None,
            None,
        ),
    };

    let payload = HandoffPayload {
        protocol_version: PROTOCOL_VERSION.to_string(),
        event_id: Uuid::new_v4().to_string(),
        sender_device: SenderDevice {
            device_id: state.device_id.clone(),
            device_name: state.device_name.clone(),
            device_type: DeviceType::WindowsPc,
        },
        payload: HandoffInnerPayload {
            app_id,
            mode,
            timestamp_ms,
            metadata: HandoffMetadata {
                title,
                subtitle: None,
                artwork_url: None,
            },
            direct_url,
        },
        ttl_seconds: DEFAULT_TTL_SECONDS,
    };

    let url = format!("http://{}:{}/handoff", target.ip, target.beacon.http_port);
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(5))
        .build()
        .map_err(|e| format!("Failed to create HTTP client: {}", e))?;

    let resp = client
        .post(&url)
        .json(&payload)
        .send()
        .await
        .map_err(|e| format!("Failed to send handoff to {}: {}", url, e))?;

    let status_text = resp.status().to_string();
    tracing::info!(target = %url, status = %status_text, "Sent POST /handoff");

    // Play outgoing NameDrop-style animation and then hide overlay
    let state_clone = state.inner().clone();
    tokio::spawn(async move {
        state_clone
            .show_overlay_mode("animation", json!({ "outgoing": true }), false)
            .await;
        tokio::time::sleep(Duration::from_millis(1800)).await;
        state_clone.hide_overlay().await;
    });

    Ok(status_text)
}

#[tauri::command]
async fn start_sunshine_stream(
    target_device_id: String,
    app_name: Option<String>,
    launch_big_picture: Option<bool>,
    state: State<'_, AppState>,
) -> Result<(), String> {
    let app = app_name.unwrap_or_else(|| "Desktop".to_string());
    let big_pic = launch_big_picture.unwrap_or(false);
    let st = state.inner().clone();
    tokio::spawn(async move {
        st.show_overlay_mode("animation", json!({ "title": format!("Sunshine • {}", app) }), false)
            .await;
        st.execute_sunshine_stream(Some(&target_device_id), &app, big_pic)
            .await;
        tokio::time::sleep(Duration::from_millis(1600)).await;
        st.hide_overlay().await;
    });
    Ok(())
}

#[tauri::command]
async fn cancel_game_mode(state: State<'_, AppState>) -> Result<(), String> {
    state.cancel_game_mode().await;
    Ok(())
}

#[tauri::command]
async fn hide_overlay(state: State<'_, AppState>) -> Result<(), String> {
    state.hide_overlay().await;
    Ok(())
}

#[tauri::command]
async fn set_overlay_interactive(
    interactive: bool,
    state: State<'_, AppState>,
) -> Result<(), String> {
    state.set_overlay_interactive(interactive).await;
    Ok(())
}

async fn trigger_picker_flow(state: AppState, extract_from_browser: bool) {
    let mut media_info: Option<ExtensionState> = None;
    if extract_from_browser {
        media_info = state
            .extension_bridge
            .request_extract_and_pause(Duration::from_millis(2500))
            .await;
        let mut last = state.last_extracted_state.write().await;
        *last = media_info.clone();
    }

    let _ = state.discovery.send_discover_broadcast().await;
    tokio::time::sleep(Duration::from_millis(150)).await;
    let devices = state.discovery.list_devices().await;

    state
        .show_overlay_mode(
            "picker",
            json!({
                "devices": devices,
                "media": media_info,
            }),
            true,
        )
        .await;
}

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| tracing_subscriber::EnvFilter::new("info")),
        )
        .init();

    let device_id = Uuid::new_v4().to_string();
    let device_name = get_device_name();
    let local_ip = get_local_ip();
    let local_mac = get_local_mac();
    let profiles = load_profiles();

    tracing::info!(
        device_id = %device_id,
        device_name = %device_name,
        local_ip = %local_ip,
        local_mac = ?local_mac,
        "Starting Anywatch Windows Daemon"
    );

    let discovery = DiscoveryService::new(
        device_id.clone(),
        device_name.clone(),
        local_mac.clone(),
    )
    .expect("Failed to initialize UDP discovery service on port 45454");

    let app_state = AppState {
        device_id,
        device_name,
        local_ip,
        local_mac,
        profiles: Arc::new(RwLock::new(profiles)),
        discovery: discovery.clone(),
        extension_bridge: Arc::new(ExtensionBridge::new()),
        app_handle: Arc::new(RwLock::new(None)),
        active_app: Arc::new(RwLock::new(None)),
        game_mode_cancel_tx: Arc::new(Mutex::new(None)),
        tv_webhook_url: Arc::new(RwLock::new(None)),
        preferred_tv_mac: Arc::new(RwLock::new(None)),
        last_extracted_state: Arc::new(RwLock::new(None)),
    };

    // Start background services
    discovery.spawn_tasks();
    server::spawn_servers(app_state.clone());
    game_mode::spawn_game_mode_monitor(app_state.clone());

    let state_for_setup = app_state.clone();
    let hotkey = Shortcut::new(Some(Modifiers::CONTROL | Modifiers::SHIFT), Code::KeyH);

    tauri::Builder::default()
        .manage(app_state.clone())
        .plugin(
            tauri_plugin_global_shortcut::Builder::new()
                .with_handler(move |app, shortcut, event| {
                    if shortcut == &hotkey && event.state() == ShortcutState::Pressed {
                        tracing::info!("Global hotkey Ctrl+Shift+H pressed");
                        let st = app.state::<AppState>().inner().clone();
                        tokio::spawn(async move {
                            trigger_picker_flow(st, true).await;
                        });
                    }
                })
                .build(),
        )
        .setup(move |app| {
            let handle = app.handle().clone();
            let st = state_for_setup.clone();
            tokio::spawn(async move {
                st.set_app_handle(handle).await;
            });

            // Register Ctrl+Shift+H global shortcut
            if let Err(e) = app.global_shortcut().register(hotkey) {
                tracing::error!("Failed to register Ctrl+Shift+H global shortcut: {}", e);
            } else {
                tracing::info!("Registered global shortcut Ctrl+Shift+H");
            }

            // Build system tray menu
            let status_item = MenuItem::with_id(app, "status", "Статус: Активен", true, None::<&str>)?;
            let devices_item = MenuItem::with_id(app, "devices", "Список устройств в сети", true, None::<&str>)?;
            let sunshine_item = MenuItem::with_id(app, "sunshine_desktop", "Демка экрана на ТВ (Sunshine)", true, None::<&str>)?;
            let settings_item = MenuItem::with_id(app, "settings", "Настройки (Ctrl+Shift+H)", true, None::<&str>)?;
            let quit_item = MenuItem::with_id(app, "quit", "Выход", true, None::<&str>)?;

            let menu = Menu::with_items(
                app,
                &[&status_item, &devices_item, &sunshine_item, &settings_item, &quit_item],
            )?;

            let mut tray_builder = TrayIconBuilder::new()
                .menu(&menu)
                .tooltip("Anywatch — LAN Handoff Daemon")
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "status" => {
                        let st = app.state::<AppState>().inner().clone();
                        tokio::spawn(async move {
                            let count = st.discovery.list_devices().await.len();
                            tracing::info!(devices = count, "Tray Status clicked");
                            trigger_picker_flow(st, false).await;
                        });
                    }
                    "devices" | "sunshine_desktop" => {
                        let st = app.state::<AppState>().inner().clone();
                        tokio::spawn(async move {
                            trigger_picker_flow(st, false).await;
                        });
                    }
                    "settings" => {
                        let st = app.state::<AppState>().inner().clone();
                        tokio::spawn(async move {
                            trigger_picker_flow(st, false).await;
                        });
                    }
                    "quit" => {
                        tracing::info!("Tray Quit clicked");
                        app.exit(0);
                    }
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        let st = tray.app_handle().state::<AppState>().inner().clone();
                        tokio::spawn(async move {
                            trigger_picker_flow(st, false).await;
                        });
                    }
                });

            if let Some(icon) = app.default_window_icon() {
                tray_builder = tray_builder.icon(icon.clone());
            }

            tray_builder.build(app)?;

            // Ensure overlay starts click-through
            if let Some(window) = app.get_webview_window("overlay") {
                let _ = window.set_ignore_cursor_events(true);
            }

            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            get_lan_devices,
            send_handoff,
            start_sunshine_stream,
            cancel_game_mode,
            hide_overlay,
            set_overlay_interactive
        ])
        .run(tauri::generate_context!())
        .expect("error while running Anywatch Tauri application");
}
