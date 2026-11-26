package com.anywatch.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.anywatch.core.AnywatchSettings
import com.anywatch.core.DiscoveredDevice
import com.anywatch.core.ProtocolConstants
import com.anywatch.services.AnywatchAccessibilityService
import com.anywatch.services.AnywatchForegroundService
import com.anywatch.services.MediaListenerService
import com.anywatch.services.RemoteKeyRecorder
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var settings: AnywatchSettings

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = AnywatchSettings(applicationContext)

        if (intent?.action == ACTION_OPEN_PICKER_AND_FINISH) {
            AnywatchForegroundService.start(applicationContext)
            AnywatchForegroundService.openDevicePicker(applicationContext)
            finish()
            return
        }

        requestNotificationPermissionIfNeeded()
        AnywatchForegroundService.start(applicationContext)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                AnywatchMainScreen(
                    settings = settings,
                    onOpenAccessibilitySettings = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onOpenOverlaySettings = {
                        val uri = Uri.parse("package:$packageName")
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
                    },
                    onOpenNotificationListenerSettings = {
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    onRequestIgnoreBatteryOptimizations = {
                        requestBatteryOptimizationExemption()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_OPEN_PICKER_AND_FINISH) {
            AnywatchForegroundService.openDevicePicker(applicationContext)
            finish()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Fallback capture when AccessibilityService is not yet enabled
        if (RemoteKeyRecorder.isRecording && event?.repeatCount == 0) {
            if (RemoteKeyRecorder.dispatchCapturedKey(keyCode)) {
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationExemption() {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            runCatching { startActivity(intent) }
        }
    }

    companion object {
        const val ACTION_OPEN_PICKER_AND_FINISH = "com.anywatch.action.OPEN_PICKER_AND_FINISH"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnywatchMainScreen(
    settings: AnywatchSettings,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onRequestIgnoreBatteryOptimizations: () -> Unit
) {
    val devices by AnywatchForegroundService.devices.collectAsState()
    val isServiceRunning by AnywatchForegroundService.isRunning.collectAsState()
    val preferredMode by settings.preferredMode.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var actionStatus by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    Scaffold(
        containerColor = Color(0xFF0E1117)
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = if (settings.isTv) 36.dp else 16.dp, vertical = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Anywatch",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = "${settings.deviceName} (${settings.deviceType}) • ${if (isServiceRunning) "Сервис активен" else "Запуск..."}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isServiceRunning) Color(0xFF4ADE80) else Color(0xFFFBBF24)
                    )
                }
                OutlinedButton(
                    onClick = { AnywatchForegroundService.openDevicePicker(context) }
                ) {
                    Text("Оверлей")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TabChip("Устройства", 0, selectedTab) { selectedTab = it }
                TabChip("Триггер пульта", 1, selectedTab) { selectedTab = it }
                TabChip("Настройки", 2, selectedTab) { selectedTab = it }
                TabChip("Разрешения", 3, selectedTab) { selectedTab = it }
            }

            actionStatus?.let { status ->
                Text(
                    text = status,
                    color = Color(0xFF56CCF2),
                    style = MaterialTheme.typography.bodySmall
                )
            }

            when (selectedTab) {
                0 -> DevicesTab(
                    devices = devices,
                    preferredMode = preferredMode,
                    onModeSelected = { settings.setPreferredMode(it) },
                    onSendHandoff = { target ->
                        scope.launch {
                            val svc = AnywatchForegroundService.activeService
                            if (svc == null) {
                                actionStatus = "Фоновый сервис ещё запускается"
                                return@launch
                            }
                            actionStatus = "Отправка на ${target.beacon.device_name}..."
                            val res = svc.sendHandoffToDevice(target)
                            actionStatus = res.fold(
                                onSuccess = { "Успешно (${it.status}) → ${target.beacon.device_name}" },
                                onFailure = { "Ошибка: ${it.message}" }
                            )
                        }
                    },
                    onSendGameMode = { target ->
                        scope.launch {
                            val svc = AnywatchForegroundService.activeService ?: return@launch
                            actionStatus = "Запуск Game Mode → ${target.beacon.device_name}..."
                            svc.sendGameModeToDevice(target)
                            actionStatus = "Команда Game Mode отправлена"
                        }
                    }
                )
                1 -> TriggerRecorderScreen(settings = settings)
                2 -> SettingsTab(
                    settings = settings,
                    onRefreshProfiles = {
                        scope.launch {
                            val svc = AnywatchForegroundService.activeService ?: return@launch
                            val res = svc.refreshProfilesNow()
                            actionStatus = res.fold(
                                onSuccess = { "Обновлено профилей: $it" },
                                onFailure = { "Ошибка обновления профилей: ${it.message}" }
                            )
                        }
                    }
                )
                3 -> PermissionsTab(
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
                    onRequestIgnoreBatteryOptimizations = onRequestIgnoreBatteryOptimizations
                )
            }
        }
    }
}

@Composable
private fun TabChip(label: String, index: Int, selected: Int, onClick: (Int) -> Unit) {
    FilterChip(
        selected = index == selected,
        onClick = { onClick(index) },
        label = { Text(label) }
    )
}

@Composable
private fun DevicesTab(
    devices: List<DiscoveredDevice>,
    preferredMode: String,
    onModeSelected: (String) -> Unit,
    onSendHandoff: (DiscoveredDevice) -> Unit,
    onSendGameMode: (DiscoveredDevice) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Режим передачи видео",
                style = MaterialTheme.typography.titleSmall,
                color = Color.White
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = preferredMode == ProtocolConstants.MODE_ACCOUNT_SYNC,
                    onClick = { onModeSelected(ProtocolConstants.MODE_ACCOUNT_SYNC) },
                    label = { Text("account_sync") }
                )
                FilterChip(
                    selected = preferredMode == ProtocolConstants.MODE_DIRECT_PARSE,
                    onClick = { onModeSelected(ProtocolConstants.MODE_DIRECT_PARSE) },
                    label = { Text("direct_parse") }
                )
            }
        }
    }

    Text(
        text = "Устройства в сети (${devices.size})",
        style = MaterialTheme.typography.titleMedium,
        color = Color.White
    )

    if (devices.isEmpty()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Ожидание UDP-маяков на порту 45454...",
                modifier = Modifier.padding(16.dp),
                color = Color(0xFF9AA4B2)
            )
        }
    } else {
        devices.forEach { device ->
            val isPc = device.beacon.device_type == ProtocolConstants.DEVICE_TYPE_WINDOWS_PC
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = device.beacon.device_name,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "${device.beacon.device_type} • ${device.ipAddress}:${device.beacon.http_port}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF9AA4B2)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onSendHandoff(device) }) {
                            Text("Передать")
                        }
                        if (isPc) {
                            OutlinedButton(onClick = { onSendGameMode(device) }) {
                                Text("Game Mode")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    settings: AnywatchSettings,
    onRefreshProfiles: () -> Unit
) {
    var deviceName by remember { mutableStateOf(settings.deviceName) }
    var repoUrl by remember { mutableStateOf(settings.profileRepoBaseUrl) }
    var tvMac by remember { mutableStateOf(settings.tvMacAddress) }
    var tvWebhook by remember { mutableStateOf(settings.tvWebhookUrl) }
    var pcMac by remember { mutableStateOf(settings.pcHostMac) }
    var moonlightApp by remember { mutableStateOf(settings.moonlightAppName) }
    var wakeOnLock by remember { mutableStateOf(settings.wakeScreenOnLockedHandoff) }
    var savedBanner by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = deviceName,
                onValueChange = { deviceName = it },
                label = { Text("Имя устройства") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = repoUrl,
                onValueChange = { repoUrl = it },
                label = { Text("GitHub Raw URL профилей") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = tvMac,
                onValueChange = { tvMac = it },
                label = { Text("MAC-адрес ТВ (WoL)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = tvWebhook,
                onValueChange = { tvWebhook = it },
                label = { Text("HTTP Webhook пробуждения ТВ") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = pcMac,
                onValueChange = { pcMac = it },
                label = { Text("MAC-адрес ПК (WoL Game Mode)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = moonlightApp,
                onValueChange = { moonlightApp = it },
                label = { Text("Moonlight App Name") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Будить экран при TTL-очереди", color = Color.White)
                Switch(checked = wakeOnLock, onCheckedChange = { wakeOnLock = it })
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        settings.deviceName = deviceName
                        settings.profileRepoBaseUrl = repoUrl
                        settings.tvMacAddress = tvMac
                        settings.tvWebhookUrl = tvWebhook
                        settings.pcHostMac = pcMac
                        settings.moonlightAppName = moonlightApp
                        settings.wakeScreenOnLockedHandoff = wakeOnLock
                        savedBanner = true
                    }
                ) {
                    Text("Сохранить")
                }
                OutlinedButton(onClick = onRefreshProfiles) {
                    Text("Обновить профили")
                }
            }

            if (savedBanner) {
                Text("Настройки сохранены.", color = Color(0xFF4ADE80), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PermissionsTab(
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onRequestIgnoreBatteryOptimizations: () -> Unit
) {
    val context = LocalContext.current
    val accessibilityOk = AnywatchAccessibilityService.isEnabled(context)
    val overlayOk = Settings.canDrawOverlays(context)
    val notificationListenerOk = MediaListenerService.isPermissionGranted(context)
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val batteryOk = pm?.isIgnoringBatteryOptimizations(context.packageName) == true

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PermissionRow("AccessibilityService (UI & Пульт)", accessibilityOk, onOpenAccessibilitySettings)
        PermissionRow("Поверх других окон (SYSTEM_ALERT_WINDOW)", overlayOk, onOpenOverlaySettings)
        PermissionRow("Доступ к уведомлениям (MediaSession)", notificationListenerOk, onOpenNotificationListenerSettings)
        PermissionRow("Без оптимизации батареи", batteryOk, onRequestIgnoreBatteryOptimizations)
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    onConfigure: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, color = Color.White, fontWeight = FontWeight.Medium)
                Text(
                    text = if (granted) "Выдано" else "Требуется настройка",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (granted) Color(0xFF4ADE80) else Color(0xFFFBBF24)
                )
            }
            OutlinedButton(onClick = onConfigure) {
                Text(if (granted) "Открыть" else "Выдать")
            }
        }
    }
}
