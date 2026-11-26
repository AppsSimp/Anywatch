package com.anywatch.core

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

class WakeManager(
    private val context: Context,
    private val settings: AnywatchSettings,
    private val handoffClient: HandoffClient
) {
    private val webhookClient = HttpClient(CIO) {
        install(HttpTimeout) {
            connectTimeoutMillis = 3000
            requestTimeoutMillis = 5000
        }
    }

    /**
     * Cascade wake-up for Android TV / Smart TV:
     * 1. UDP Magic Packet (WoL)
     * 2. BluetoothHidDevice (Consumer Control Power 0x0030)
     * 3. ConsumerIrManager (NEC power frame if IR blaster exists)
     * 4. HTTP Webhook (ESP32 / Tuya / Home Assistant)
     */
    suspend fun wakeTargetTv(macAddress: String? = null) = withContext(Dispatchers.IO) {
        val resolvedMac = macAddress?.takeIf { it.isNotBlank() } ?: settings.tvMacAddress
        if (resolvedMac.isNotBlank()) {
            sendWolMagicPacket(resolvedMac)
        }

        triggerBluetoothHidPower()
        triggerConsumerIrPower()

        val webhookUrl = settings.tvWebhookUrl
        if (webhookUrl.isNotBlank()) {
            triggerWebhook(webhookUrl)
        }
    }

    /**
     * Sends handoff with sender-side 60s TTL retry loop in case target TV is waking up.
     */
    suspend fun sendHandoffWithWakeRetry(
        targetIp: String,
        targetPort: Int,
        targetMac: String?,
        payload: HandoffPayload,
        isTargetTv: Boolean
    ): Result<HandoffResponse> {
        val firstAttempt = handoffClient.sendHandoff(targetIp, targetPort, payload)
        if (firstAttempt.isSuccess) return firstAttempt

        if (isTargetTv) {
            wakeTargetTv(targetMac)
        } else if (!targetMac.isNullOrBlank()) {
            sendWolMagicPacket(targetMac)
        }

        val deadline = System.currentTimeMillis() + (payload.ttl_seconds.coerceAtLeast(1) * 1000L)
        var lastResult = firstAttempt
        while (System.currentTimeMillis() < deadline) {
            delay(RETRY_INTERVAL_MS)
            lastResult = handoffClient.sendHandoff(targetIp, targetPort, payload)
            if (lastResult.isSuccess) return lastResult
        }
        return lastResult
    }

    suspend fun sendWolMagicPacket(macAddress: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val macBytes = parseMacBytes(macAddress)
            val magicPacket = ByteArray(6 + 16 * macBytes.size)
            for (i in 0 until 6) {
                magicPacket[i] = 0xFF.toByte()
            }
            for (i in 6 until magicPacket.size step macBytes.size) {
                System.arraycopy(macBytes, 0, magicPacket, i, macBytes.size)
            }

            DatagramSocket().use { socket ->
                socket.broadcast = true
                val address = InetAddress.getByName(ProtocolConstants.BROADCAST_ADDRESS)
                val packet = DatagramPacket(
                    magicPacket,
                    magicPacket.size,
                    address,
                    ProtocolConstants.PORT_WOL_UDP
                )
                socket.send(packet)
            }
            Log.i(TAG, "WoL Magic Packet sent to $macAddress")
            true
        }.getOrElse {
            Log.w(TAG, "WoL failed for $macAddress: ${it.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun triggerBluetoothHidPower() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter: BluetoothAdapter = btManager.adapter ?: return
        if (!adapter.isEnabled) return

        val pairedDevices = adapter.bondedDevices ?: return
        val targetName = settings.tvBtDeviceName
        val targetDevice: BluetoothDevice = pairedDevices.firstOrNull { device ->
            targetName.isNotBlank() && device.name.equals(targetName, ignoreCase = true)
        } ?: pairedDevices.firstOrNull() ?: return

        adapter.getProfileProxy(
            context,
            object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (profile != BluetoothProfile.HID_DEVICE) return
                    val hidDevice = proxy as? BluetoothHidDevice ?: return
                    val sdp = BluetoothHidDeviceAppSdpSettings(
                        "Anywatch Remote",
                        "Anywatch Consumer Control",
                        "Anywatch",
                        BluetoothHidDevice.SUBCLASS1_COMBO,
                        CONSUMER_CONTROL_DESCRIPTOR
                    )
                    val executor = Executors.newSingleThreadExecutor()
                    hidDevice.registerApp(
                        sdp,
                        null,
                        null,
                        executor,
                        object : BluetoothHidDevice.Callback() {
                            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                                if (registered) {
                                    hidDevice.connect(targetDevice)
                                }
                            }

                            override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
                                if (state == BluetoothProfile.STATE_CONNECTED && device != null) {
                                    // Consumer Control Power (0x0030) press & release
                                    hidDevice.sendReport(device, 1, byteArrayOf(0x30, 0x00))
                                    hidDevice.sendReport(device, 1, byteArrayOf(0x00, 0x00))
                                    hidDevice.unregisterApp()
                                    adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hidDevice)
                                }
                            }
                        }
                    )
                }

                override fun onServiceDisconnected(profile: Int) = Unit
            },
            BluetoothProfile.HID_DEVICE
        )
    }

    private fun triggerConsumerIrPower() {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.TRANSMIT_IR
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val irManager = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager ?: return
        if (!irManager.hasIrEmitter()) return

        runCatching {
            // Standard 38kHz NEC-like power toggle pulse pattern (microseconds)
            val pattern = intArrayOf(
                9000, 4500,
                560, 560, 560, 560, 560, 1690, 560, 560,
                560, 560, 560, 560, 560, 560, 560, 560,
                560, 1690, 560, 1690, 560, 560, 560, 1690,
                560, 1690, 560, 1690, 560, 1690, 560, 1690,
                560, 560, 560, 560, 560, 1690, 560, 560,
                560, 560, 560, 560, 560, 560, 560, 560,
                560, 1690, 560, 1690, 560, 560, 560, 1690,
                560, 1690, 560, 1690, 560, 1690, 560, 1690,
                560
            )
            irManager.transmit(38000, pattern)
            Log.i(TAG, "IR power signal transmitted")
        }.onFailure {
            Log.w(TAG, "IR transmit failed: ${it.message}")
        }
    }

    private suspend fun triggerWebhook(url: String) {
        runCatching {
            val response = webhookClient.post(url)
            if (response.status.value !in 200..299) {
                webhookClient.get(url)
            }
            Log.i(TAG, "Webhook triggered: $url")
        }.onFailure {
            Log.w(TAG, "Webhook failed for $url: ${it.message}")
        }
    }

    private fun parseMacBytes(macStr: String): ByteArray {
        val hex = macStr.split(":", "-").filter { it.isNotBlank() }
        require(hex.size == 6) { "Invalid MAC address: $macStr" }
        return ByteArray(6) { idx -> hex[idx].toInt(16).toByte() }
    }

    fun close() {
        webhookClient.close()
    }

    companion object {
        private const val TAG = "WakeManager"
        private const val RETRY_INTERVAL_MS = 2000L

        // HID Report Descriptor for Consumer Control (Usage Page 0x0C, Power 0x0030)
        private val CONSUMER_CONTROL_DESCRIPTOR = byteArrayOf(
            0x05, 0x0C,       // Usage Page (Consumer)
            0x09, 0x01,       // Usage (Consumer Control)
            0xA1.toByte(), 0x01, // Collection (Application)
            0x85.toByte(), 0x01, //   Report ID (1)
            0x19, 0x00,       //   Usage Minimum (0)
            0x2A, 0x3C, 0x02, //   Usage Maximum (0x023C)
            0x15, 0x00,       //   Logical Minimum (0)
            0x26, 0x3C, 0x02, //   Logical Maximum (0x023C)
            0x95.toByte(), 0x01, //   Report Count (1)
            0x75, 0x10,       //   Report Size (16)
            0x81.toByte(), 0x00, //   Input (Data, Array)
            0xC0.toByte()     // End Collection
        )
    }
}
