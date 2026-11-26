use serde::{Deserialize, Serialize};

// Protocol constants matching /protocol/constants.json
pub const PROTOCOL_VERSION: &str = "1.0";

pub const PORT_DISCOVERY_UDP: u16 = 45454;
pub const PORT_DEVICE_HTTP_WS: u16 = 45455;
pub const PORT_LOCAL_EXTENSION_BRIDGE: u16 = 45456;
pub const PORT_WOL_UDP: u16 = 9;

pub const BROADCAST_ADDRESS: &str = "255.255.255.255";
pub const BEACON_INTERVAL_MS: u64 = 3000;
pub const DEVICE_OFFLINE_TTL_MS: u64 = 10000;

pub const DEFAULT_TTL_SECONDS: u64 = 60;
pub const CANCEL_TOAST_DURATION_MS: u64 = 3000;
pub const DEFAULT_MOONLIGHT_APP_NAME: &str = "Steam Big Picture";

pub const LOCAL_BRIDGE_HOST: &str = "127.0.0.1";
pub const LOCAL_BRIDGE_WS_PATH: &str = "/ws/extension";
pub const LOCAL_BRIDGE_STATE_PATH: &str = "/extension/state";
pub const EXTRACT_COMMAND: &str = "EXTRACT_AND_PAUSE";

pub const CAPABILITY_VIDEO_HANDOFF: &str = "video_handoff";
pub const CAPABILITY_GAME_MODE_RECEIVER: &str = "game_mode_receiver";
pub const CAPABILITY_GAME_MODE_SENDER: &str = "game_mode_sender";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DeviceType {
    AndroidMobile,
    AndroidTv,
    WindowsPc,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum BeaconType {
    Beacon,
    Discover,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DiscoveryBeacon {
    #[serde(rename = "type")]
    pub msg_type: BeaconType,
    pub protocol_version: String,
    pub device_id: String,
    pub device_name: String,
    pub device_type: DeviceType,
    pub http_port: u16,
    #[serde(default)]
    pub mac_address: Option<String>,
    pub capabilities: Vec<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HandoffMode {
    DirectParse,
    AccountSync,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SenderDevice {
    pub device_id: String,
    pub device_name: String,
    pub device_type: DeviceType,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HandoffMetadata {
    pub title: Option<String>,
    #[serde(default)]
    pub subtitle: Option<String>,
    #[serde(default)]
    pub artwork_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HandoffInnerPayload {
    pub app_id: String,
    pub mode: HandoffMode,
    pub timestamp_ms: u64,
    pub metadata: HandoffMetadata,
    #[serde(default)]
    pub direct_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HandoffPayload {
    pub protocol_version: String,
    pub event_id: String,
    pub sender_device: SenderDevice,
    pub payload: HandoffInnerPayload,
    pub ttl_seconds: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum GameModeAction {
    StartStream,
    StopStream,
    CancelStream,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GameModePayload {
    pub protocol_version: String,
    pub action: GameModeAction,
    pub host_ip: String,
    pub host_mac: String,
    pub monitor_index: u32,
    pub launch_big_picture: bool,
    pub moonlight_app_name: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SyncStepAction {
    LaunchApp,
    WaitForText,
    ClickFirstChild,
    ClickText,
    Delay,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AccountSyncStep {
    pub action: SyncStepAction,
    #[serde(default)]
    pub value: Option<String>,
    #[serde(default)]
    pub target_text: Option<String>,
    #[serde(default)]
    pub timeout_ms: Option<u64>,
    #[serde(default)]
    pub delay_ms: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DirectParseConfig {
    pub supports_deeplink_time: bool,
    #[serde(default)]
    pub deeplink_template: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AppProfile {
    pub app_id: String,
    pub display_name: String,
    #[serde(default)]
    pub package_android: Option<String>,
    #[serde(default)]
    pub package_tv: Option<String>,
    pub web_domains: Vec<String>,
    pub default_mode: HandoffMode,
    pub pause_before_handoff: bool,
    pub sync_delay_ms: u64,
    pub account_sync_steps: Vec<AccountSyncStep>,
    pub direct_parse: DirectParseConfig,
}

// HTTP API responses on port 45455
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HealthResponse {
    pub status: String,
    pub app: String,
    pub device_id: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StatusResponse {
    pub is_locked: bool,
    pub active_app: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HandoffResponse {
    pub status: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GameModeResponse {
    pub status: String,
}

// Local extension bridge (127.0.0.1:45456)
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ExtensionCommand {
    pub command: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ExtensionState {
    pub url: String,
    #[serde(default)]
    pub title: Option<String>,
    #[serde(default)]
    pub timestamp_ms: u64,
    #[serde(default)]
    pub domain: Option<String>,
    #[serde(default)]
    pub direct_url: Option<String>,
}
