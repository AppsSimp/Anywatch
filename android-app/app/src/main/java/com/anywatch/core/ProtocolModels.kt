package com.anywatch.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object ProtocolConstants {
    const val PROTOCOL_VERSION = "1.0"

    const val PORT_DISCOVERY_UDP = 45454
    const val PORT_DEVICE_HTTP_WS = 45455
    const val PORT_WOL_UDP = 9

    const val BROADCAST_ADDRESS = "255.255.255.255"
    const val BEACON_INTERVAL_MS = 3000L
    const val DEVICE_OFFLINE_TTL_MS = 10000L

    const val BEACON_TYPE = "BEACON"
    const val DISCOVER_TYPE = "DISCOVER"

    const val DEFAULT_TTL_SECONDS = 60

    const val MODE_DIRECT_PARSE = "direct_parse"
    const val MODE_ACCOUNT_SYNC = "account_sync"

    const val DEVICE_TYPE_ANDROID_MOBILE = "android_mobile"
    const val DEVICE_TYPE_ANDROID_TV = "android_tv"
    const val DEVICE_TYPE_WINDOWS_PC = "windows_pc"

    const val CAPABILITY_VIDEO_HANDOFF = "video_handoff"
    const val CAPABILITY_GAME_MODE_RECEIVER = "game_mode_receiver"
    const val CAPABILITY_GAME_MODE_SENDER = "game_mode_sender"

    const val DEFAULT_MOONLIGHT_APP_NAME = "Steam Big Picture"

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }
}

@Serializable
data class DiscoveryBeacon(
    val type: String,
    val protocol_version: String = ProtocolConstants.PROTOCOL_VERSION,
    val device_id: String,
    val device_name: String,
    val device_type: String,
    val http_port: Int = ProtocolConstants.PORT_DEVICE_HTTP_WS,
    val mac_address: String? = null,
    val capabilities: List<String> = emptyList()
)

@Serializable
data class SenderDevice(
    val device_id: String,
    val device_name: String,
    val device_type: String
)

@Serializable
data class HandoffMetadata(
    val title: String? = null,
    val subtitle: String? = null,
    val artwork_url: String? = null
)

@Serializable
data class HandoffInnerPayload(
    val app_id: String,
    val mode: String,
    val timestamp_ms: Long,
    val metadata: HandoffMetadata = HandoffMetadata(),
    val direct_url: String? = null
)

@Serializable
data class HandoffPayload(
    val protocol_version: String = ProtocolConstants.PROTOCOL_VERSION,
    val event_id: String,
    val sender_device: SenderDevice,
    val payload: HandoffInnerPayload,
    val ttl_seconds: Int = ProtocolConstants.DEFAULT_TTL_SECONDS
)

@Serializable
data class GameModePayload(
    val protocol_version: String = ProtocolConstants.PROTOCOL_VERSION,
    val action: String,
    val host_ip: String,
    val host_mac: String,
    val monitor_index: Int = 0,
    val launch_big_picture: Boolean = true,
    val moonlight_app_name: String = ProtocolConstants.DEFAULT_MOONLIGHT_APP_NAME
)

@Serializable
data class AccountSyncStep(
    val action: String,
    val value: String? = null,
    val target_text: String? = null,
    val timeout_ms: Long? = null,
    val delay_ms: Long? = null
)

@Serializable
data class DirectParseConfig(
    val supports_deeplink_time: Boolean,
    val deeplink_template: String? = null
)

@Serializable
data class AppProfile(
    val app_id: String,
    val display_name: String,
    val package_android: String? = null,
    val package_tv: String? = null,
    val web_domains: List<String> = emptyList(),
    val default_mode: String,
    val pause_before_handoff: Boolean,
    val sync_delay_ms: Long,
    val account_sync_steps: List<AccountSyncStep> = emptyList(),
    val direct_parse: DirectParseConfig
)

@Serializable
data class HealthResponse(
    val status: String,
    val app: String,
    val device_id: String
)

@Serializable
data class StatusResponse(
    val is_locked: Boolean,
    val active_app: String? = null
)

@Serializable
data class HandoffResponse(
    val status: String
)

@Serializable
data class GameModeResponse(
    val status: String
)

data class DiscoveredDevice(
    val beacon: DiscoveryBeacon,
    val ipAddress: String,
    val lastSeenMs: Long
)
