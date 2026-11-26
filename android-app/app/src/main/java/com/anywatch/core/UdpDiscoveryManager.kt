package com.anywatch.core

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

class UdpDiscoveryManager(
    private val context: Context,
    private val settings: AnywatchSettings
) {
    private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val devices: StateFlow<List<DiscoveredDevice>> = _devices.asStateFlow()

    private val deviceMap = ConcurrentHashMap<String, DiscoveredDevice>()
    private var socket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var jobs: List<Job> = emptyList()

    fun start(scope: CoroutineScope) {
        if (jobs.isNotEmpty()) return

        acquireMulticastLock()
        val localMac = getLocalMacAddress()

        val newSocket = DatagramSocket(null).apply {
            reuseAddress = true
            broadcast = true
            soTimeout = 2000
            bind(InetSocketAddress(ProtocolConstants.PORT_DISCOVERY_UDP))
        }
        socket = newSocket

        val receiveJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(4096)
            while (isActive) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    newSocket.receive(packet)
                    val senderIp = packet.address?.hostAddress ?: continue
                    val jsonStr = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    val beacon = ProtocolConstants.json.decodeFromString<DiscoveryBeacon>(jsonStr)

                    if (beacon.device_id == settings.deviceId) continue

                    val now = System.currentTimeMillis()
                    deviceMap[beacon.device_id] = DiscoveredDevice(
                        beacon = beacon,
                        ipAddress = senderIp,
                        lastSeenMs = now
                    )
                    publishDevices()

                    if (beacon.type == ProtocolConstants.DISCOVER_TYPE) {
                        sendBeacon(newSocket, localMac, senderIp)
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    // Expected timeout to check isActive
                } catch (e: Exception) {
                    if (isActive) {
                        Log.w(TAG, "UDP receive error: ${e.message}")
                    }
                }
            }
        }

        val broadcastJob = scope.launch(Dispatchers.IO) {
            // Send an initial DISCOVER so peers respond immediately
            sendPacket(newSocket, buildBeacon(ProtocolConstants.DISCOVER_TYPE, localMac), ProtocolConstants.BROADCAST_ADDRESS)
            while (isActive) {
                sendBeacon(newSocket, localMac, ProtocolConstants.BROADCAST_ADDRESS)
                delay(ProtocolConstants.BEACON_INTERVAL_MS)
            }
        }

        val cleanupJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                val now = System.currentTimeMillis()
                val removed = deviceMap.entries.removeIf {
                    now - it.value.lastSeenMs > ProtocolConstants.DEVICE_OFFLINE_TTL_MS
                }
                if (removed) {
                    publishDevices()
                }
                delay(2000L)
            }
        }

        jobs = listOf(receiveJob, broadcastJob, cleanupJob)
    }

    fun sendDiscoverNow(scope: CoroutineScope) {
        val activeSocket = socket ?: return
        scope.launch(Dispatchers.IO) {
            sendPacket(
                activeSocket,
                buildBeacon(ProtocolConstants.DISCOVER_TYPE, getLocalMacAddress()),
                ProtocolConstants.BROADCAST_ADDRESS
            )
        }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        runCatching { socket?.close() }
        socket = null
        releaseMulticastLock()
    }

    private fun buildBeacon(type: String, mac: String?): DiscoveryBeacon {
        return DiscoveryBeacon(
            type = type,
            protocol_version = ProtocolConstants.PROTOCOL_VERSION,
            device_id = settings.deviceId,
            device_name = settings.deviceName,
            device_type = settings.deviceType,
            http_port = ProtocolConstants.PORT_DEVICE_HTTP_WS,
            mac_address = mac,
            capabilities = settings.capabilities
        )
    }

    private fun sendBeacon(sock: DatagramSocket, mac: String?, targetIp: String) {
        sendPacket(sock, buildBeacon(ProtocolConstants.BEACON_TYPE, mac), targetIp)
    }

    private fun sendPacket(sock: DatagramSocket, beacon: DiscoveryBeacon, targetIp: String) {
        try {
            val bytes = ProtocolConstants.json.encodeToString(beacon).toByteArray(Charsets.UTF_8)
            val address = InetAddress.getByName(targetIp)
            val packet = DatagramPacket(bytes, bytes.size, address, ProtocolConstants.PORT_DISCOVERY_UDP)
            sock.send(packet)
        } catch (e: Exception) {
            Log.w(TAG, "UDP send error to $targetIp: ${e.message}")
        }
    }

    private fun publishDevices() {
        _devices.value = deviceMap.values.sortedBy { it.beacon.device_name.lowercase() }
    }

    private fun acquireMulticastLock() {
        try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifiManager?.createMulticastLock("anywatch_udp_discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire MulticastLock: ${e.message}")
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
        multicastLock = null
    }

    private fun getLocalMacAddress(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                val macBytes = nif.hardwareAddress ?: continue
                if (macBytes.size != 6) continue
                return macBytes.joinToString(":") { "%02X".format(it) }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val TAG = "UdpDiscoveryManager"
    }
}
