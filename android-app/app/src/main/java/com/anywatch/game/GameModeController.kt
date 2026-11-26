package com.anywatch.game

import android.content.Context
import com.anywatch.core.AnywatchSettings
import com.anywatch.core.DiscoveredDevice
import com.anywatch.core.GameModePayload
import com.anywatch.core.GameModeResponse
import com.anywatch.core.HandoffClient
import com.anywatch.core.ProtocolConstants
import com.anywatch.core.WakeManager
import com.anywatch.overlay.OverlayAnimationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class GameModeController(
    context: Context,
    private val settings: AnywatchSettings,
    private val wakeManager: WakeManager,
    private val handoffClient: HandoffClient,
    private val overlayManager: OverlayAnimationManager
) {
    private val moonlightLauncher = MoonlightLauncher(context)
    private var activeLaunchJob: Job? = null

    fun handleIncomingGameMode(scope: CoroutineScope, payload: GameModePayload): GameModeResponse {
        return when (payload.action) {
            "start_stream" -> {
                activeLaunchJob?.cancel()
                activeLaunchJob = scope.launch(Dispatchers.Main) {
                    if (payload.host_mac.isNotBlank()) {
                        wakeManager.sendWolMagicPacket(payload.host_mac)
                    }
                    overlayManager.showTransitionWave(1800L)
                    moonlightLauncher.launchStream(
                        hostIp = payload.host_ip,
                        appName = payload.moonlight_app_name
                    )
                }
                GameModeResponse(status = "started")
            }
            "cancel_stream", "stop_stream" -> {
                activeLaunchJob?.cancel()
                activeLaunchJob = null
                GameModeResponse(status = "cancelled")
            }
            else -> GameModeResponse(status = "cancelled")
        }
    }

    suspend fun requestStreamFromPc(targetPc: DiscoveredDevice): Result<GameModeResponse> {
        val pcMac = settings.pcHostMac.ifBlank { targetPc.beacon.mac_address.orEmpty() }
        if (pcMac.isNotBlank()) {
            wakeManager.sendWolMagicPacket(pcMac)
        }

        val payload = GameModePayload(
            protocol_version = ProtocolConstants.PROTOCOL_VERSION,
            action = "start_stream",
            host_ip = targetPc.ipAddress,
            host_mac = pcMac,
            monitor_index = 0,
            launch_big_picture = true,
            moonlight_app_name = settings.moonlightAppName
        )

        val response = handoffClient.sendGameMode(
            targetIp = targetPc.ipAddress,
            port = targetPc.beacon.http_port,
            payload = payload
        )

        if (response.isSuccess && settings.isTv) {
            overlayManager.showTransitionWave(1800L)
            moonlightLauncher.launchStream(targetPc.ipAddress, settings.moonlightAppName)
        }

        return response
    }
}
