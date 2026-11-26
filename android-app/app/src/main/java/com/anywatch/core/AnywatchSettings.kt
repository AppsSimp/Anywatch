package com.anywatch.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.util.UUID

enum class RemoteTriggerType {
    SINGLE,
    DOUBLE,
    LONG,
    SEQUENCE
}

@Serializable
data class RemoteTriggerConfig(
    val type: RemoteTriggerType = RemoteTriggerType.LONG,
    val keyCode1: Int = KeyEvent.KEYCODE_MENU,
    val keyCode2: Int = KeyEvent.KEYCODE_DPAD_CENTER,
    val longPressMs: Long = 650L,
    val enabled: Boolean = true
)

class AnywatchSettings(context: Context) {
    private val prefs = context.getSharedPreferences("anywatch_prefs", Context.MODE_PRIVATE)
    val isTv: Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    private val _preferredMode = MutableStateFlow(loadPreferredMode())
    val preferredMode: StateFlow<String> = _preferredMode.asStateFlow()

    private val _remoteTrigger = MutableStateFlow(loadRemoteTrigger())
    val remoteTrigger: StateFlow<RemoteTriggerConfig> = _remoteTrigger.asStateFlow()

    val deviceId: String
        get() {
            var id = prefs.getString(KEY_DEVICE_ID, null)
            if (id.isNullOrBlank()) {
                id = UUID.randomUUID().toString()
                prefs.edit().putString(KEY_DEVICE_ID, id).apply()
            }
            return id
        }

    var deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() }
            ?: Build.MODEL.orEmpty().ifBlank { if (isTv) "Android TV" else "Android Phone" }
        set(value) {
            prefs.edit().putString(KEY_DEVICE_NAME, value.trim()).apply()
        }

    val deviceType: String
        get() = if (isTv) ProtocolConstants.DEVICE_TYPE_ANDROID_TV else ProtocolConstants.DEVICE_TYPE_ANDROID_MOBILE

    val capabilities: List<String>
        get() = if (isTv) {
            listOf(
                ProtocolConstants.CAPABILITY_VIDEO_HANDOFF,
                ProtocolConstants.CAPABILITY_GAME_MODE_RECEIVER
            )
        } else {
            listOf(
                ProtocolConstants.CAPABILITY_VIDEO_HANDOFF,
                ProtocolConstants.CAPABILITY_GAME_MODE_SENDER
            )
        }

    private fun loadPreferredMode(): String {
        return prefs.getString(KEY_PREFERRED_MODE, ProtocolConstants.MODE_ACCOUNT_SYNC)
            ?: ProtocolConstants.MODE_ACCOUNT_SYNC
    }

    fun setPreferredMode(mode: String) {
        prefs.edit().putString(KEY_PREFERRED_MODE, mode).apply()
        _preferredMode.value = mode
    }

    var profileRepoBaseUrl: String
        get() = prefs.getString(
            KEY_PROFILE_REPO_URL,
            "https://raw.githubusercontent.com/anywatch/anywatch/main/profiles/"
        ) ?: "https://raw.githubusercontent.com/anywatch/anywatch/main/profiles/"
        set(value) {
            prefs.edit().putString(KEY_PROFILE_REPO_URL, value.trim()).apply()
        }

    var lastProfileRefreshMs: Long
        get() = prefs.getLong(KEY_LAST_PROFILE_REFRESH, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_PROFILE_REFRESH, value).apply()
        }

    var wakeScreenOnLockedHandoff: Boolean
        get() = prefs.getBoolean(KEY_WAKE_ON_LOCK, true)
        set(value) {
            prefs.edit().putBoolean(KEY_WAKE_ON_LOCK, value).apply()
        }

    var tvWebhookUrl: String
        get() = prefs.getString(KEY_TV_WEBHOOK_URL, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_TV_WEBHOOK_URL, value.trim()).apply()
        }

    var tvMacAddress: String
        get() = prefs.getString(KEY_TV_MAC, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_TV_MAC, value.trim()).apply()
        }

    var tvBtDeviceName: String
        get() = prefs.getString(KEY_TV_BT_NAME, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_TV_BT_NAME, value.trim()).apply()
        }

    var pcHostIp: String
        get() = prefs.getString(KEY_PC_HOST_IP, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_PC_HOST_IP, value.trim()).apply()
        }

    var pcHostMac: String
        get() = prefs.getString(KEY_PC_HOST_MAC, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_PC_HOST_MAC, value.trim()).apply()
        }

    var moonlightAppName: String
        get() = prefs.getString(KEY_MOONLIGHT_APP_NAME, ProtocolConstants.DEFAULT_MOONLIGHT_APP_NAME)
            ?: ProtocolConstants.DEFAULT_MOONLIGHT_APP_NAME
        set(value) {
            prefs.edit().putString(KEY_MOONLIGHT_APP_NAME, value.trim()).apply()
        }

    private fun loadRemoteTrigger(): RemoteTriggerConfig {
        val raw = prefs.getString(KEY_REMOTE_TRIGGER, null) ?: return RemoteTriggerConfig()
        return runCatching {
            ProtocolConstants.json.decodeFromString<RemoteTriggerConfig>(raw)
        }.getOrDefault(RemoteTriggerConfig())
    }

    fun saveRemoteTrigger(config: RemoteTriggerConfig) {
        val raw = ProtocolConstants.json.encodeToString(config)
        prefs.edit().putString(KEY_REMOTE_TRIGGER, raw).apply()
        _remoteTrigger.value = config
    }

    fun toSenderDevice(): SenderDevice = SenderDevice(
        device_id = deviceId,
        device_name = deviceName,
        device_type = deviceType
    )

    companion object {
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_PREFERRED_MODE = "preferred_mode"
        private const val KEY_PROFILE_REPO_URL = "profile_repo_url"
        private const val KEY_LAST_PROFILE_REFRESH = "last_profile_refresh"
        private const val KEY_WAKE_ON_LOCK = "wake_on_lock"
        private const val KEY_TV_WEBHOOK_URL = "tv_webhook_url"
        private const val KEY_TV_MAC = "tv_mac_address"
        private const val KEY_TV_BT_NAME = "tv_bt_name"
        private const val KEY_PC_HOST_IP = "pc_host_ip"
        private const val KEY_PC_HOST_MAC = "pc_host_mac"
        private const val KEY_MOONLIGHT_APP_NAME = "moonlight_app_name"
        private const val KEY_REMOTE_TRIGGER = "remote_trigger_config"
    }
}
