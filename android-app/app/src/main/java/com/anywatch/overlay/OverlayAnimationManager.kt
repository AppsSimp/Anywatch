package com.anywatch.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.RuntimeShader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.anywatch.core.DiscoveredDevice
import com.anywatch.core.ProtocolConstants

private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    fun onCreate() {
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }
}

class OverlayAnimationManager(private val context: Context) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var waveView: ComposeView? = null
    private var waveLifecycle: OverlayLifecycleOwner? = null

    private var pickerView: ComposeView? = null
    private var pickerLifecycle: OverlayLifecycleOwner? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun showTransitionWave(durationMs: Long = 1800L) {
        if (!canDrawOverlays()) return
        mainHandler.post {
            dismissWaveInternal()

            val lifecycleOwner = OverlayLifecycleOwner().apply { onCreate() }
            val composeView = ComposeView(context).apply {
                setViewTreeLifecycleOwner(lifecycleOwner)
                setViewTreeSavedStateRegistryOwner(lifecycleOwner)
                setContent {
                    EdgeWaveOverlay(durationMs = durationMs)
                }
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )

            runCatching {
                windowManager.addView(composeView, params)
                waveView = composeView
                waveLifecycle = lifecycleOwner
                mainHandler.postDelayed({ dismissWaveInternal() }, durationMs + 100L)
            }.onFailure {
                lifecycleOwner.onDestroy()
            }
        }
    }

    fun showDevicePicker(
        devices: List<DiscoveredDevice>,
        onSelectDevice: (DiscoveredDevice) -> Unit,
        onSelectGameMode: (DiscoveredDevice) -> Unit,
        onDismiss: () -> Unit = {}
    ) {
        if (!canDrawOverlays()) return
        mainHandler.post {
            dismissPickerInternal()

            val lifecycleOwner = OverlayLifecycleOwner().apply { onCreate() }
            val composeView = ComposeView(context).apply {
                setViewTreeLifecycleOwner(lifecycleOwner)
                setViewTreeSavedStateRegistryOwner(lifecycleOwner)
                setContent {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        DevicePickerOverlayContent(
                            devices = devices,
                            onSelectDevice = {
                                dismissPickerInternal()
                                onSelectDevice(it)
                            },
                            onSelectGameMode = {
                                dismissPickerInternal()
                                onSelectGameMode(it)
                            },
                            onDismiss = {
                                dismissPickerInternal()
                                onDismiss()
                            }
                        )
                    }
                }
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            runCatching {
                windowManager.addView(composeView, params)
                pickerView = composeView
                pickerLifecycle = lifecycleOwner
            }.onFailure {
                lifecycleOwner.onDestroy()
            }
        }
    }

    fun dismissPicker() {
        mainHandler.post { dismissPickerInternal() }
    }

    fun release() {
        mainHandler.post {
            dismissWaveInternal()
            dismissPickerInternal()
        }
    }

    private fun dismissWaveInternal() {
        waveView?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        waveLifecycle?.onDestroy()
        waveView = null
        waveLifecycle = null
    }

    private fun dismissPickerInternal() {
        pickerView?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        pickerLifecycle?.onDestroy()
        pickerView = null
        pickerLifecycle = null
    }
}

@Composable
private fun EdgeWaveOverlay(durationMs: Long) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(durationMs) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = durationMs.toInt(), easing = LinearEasing)
        )
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        AgslEdgeWaveCanvas(progress = progress.value)
    } else {
        FallbackEdgeWaveCanvas(progress = progress.value)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AgslEdgeWaveCanvas(progress: Float) {
    val shader = remember {
        RuntimeShader(
            """
            uniform float2 iResolution;
            uniform float iProgress;

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / iResolution;
                float edgeX = min(uv.x, 1.0 - uv.x);
                float edgeY = min(uv.y, 1.0 - uv.y);
                float edgeDist = min(edgeX, edgeY);

                float envelope = sin(iProgress * 3.14159265);
                float wave = 0.5 + 0.5 * sin(uv.y * 8.0 - iProgress * 12.0 + uv.x * 4.0);
                float glow = exp(-edgeDist * 14.0) * envelope * (0.65 + 0.35 * wave);

                half3 cyan = half3(0.18, 0.78, 1.0);
                half3 violet = half3(0.55, 0.36, 1.0);
                half3 col = mix(cyan, violet, half(wave));
                return half4(col * half(glow), half(clamp(glow * 0.92, 0.0, 0.92)));
            }
            """.trimIndent()
        )
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        shader.setFloatUniform("iResolution", size.width, size.height)
        shader.setFloatUniform("iProgress", progress)
        drawRect(brush = ShaderBrush(shader))
    }
}

@Composable
private fun FallbackEdgeWaveCanvas(progress: Float) {
    val alpha = kotlin.math.sin(progress * Math.PI).toFloat().coerceIn(0f, 1f)
    val sweepOffset = progress * 360f
    Canvas(modifier = Modifier.fillMaxSize()) {
        val strokeWidth = size.minDimension * 0.08f
        val gradient = Brush.sweepGradient(
            colors = listOf(
                Color(0xFF2EC8FF).copy(alpha = 0.85f * alpha),
                Color(0xFF8C5CFF).copy(alpha = 0.85f * alpha),
                Color(0xFF2EC8FF).copy(alpha = 0.45f * alpha),
                Color(0xFF8C5CFF).copy(alpha = 0.85f * alpha)
            ),
            center = Offset(
                size.width / 2f + kotlin.math.cos(Math.toRadians(sweepOffset.toDouble())).toFloat() * 40f,
                size.height / 2f
            )
        )
        drawRoundRect(
            brush = gradient,
            cornerRadius = CornerRadius(36f, 36f),
            style = Stroke(width = strokeWidth),
            blendMode = BlendMode.SrcOver
        )
    }
}

@Composable
private fun DevicePickerOverlayContent(
    devices: List<DiscoveredDevice>,
    onSelectDevice: (DiscoveredDevice) -> Unit,
    onSelectGameMode: (DiscoveredDevice) -> Unit,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.58f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .widthIn(min = 280.dp, max = 440.dp)
                .padding(20.dp)
                .clickable(enabled = false, onClick = {}),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF161A23))
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = "Anywatch • Передать на устройство",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(12.dp))

                if (devices.isEmpty()) {
                    Text(
                        text = "Устройства в локальной сети не найдены (UDP 45454).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF9AA4B2)
                    )
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(devices, key = { it.beacon.device_id }) { device ->
                            val isPc = device.beacon.device_type == ProtocolConstants.DEVICE_TYPE_WINDOWS_PC
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF212734))
                                    .focusable()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = device.beacon.device_name,
                                        color = Color.White,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "${device.beacon.device_type} • ${device.ipAddress}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF9AA4B2)
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(onClick = { onSelectDevice(device) }) {
                                        Text("Видео")
                                    }
                                    if (isPc) {
                                        OutlinedButton(onClick = { onSelectGameMode(device) }) {
                                            Text("Игра")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Закрыть")
                    }
                }
            }
        }
    }
}
