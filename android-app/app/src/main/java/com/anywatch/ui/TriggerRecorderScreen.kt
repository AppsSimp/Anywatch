package com.anywatch.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anywatch.core.AnywatchSettings
import com.anywatch.core.RemoteTriggerType
import com.anywatch.services.RemoteKeyRecorder

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TriggerRecorderScreen(
    settings: AnywatchSettings,
    modifier: Modifier = Modifier
) {
    val currentConfig by settings.remoteTrigger.collectAsState()

    var selectedType by remember(currentConfig) { mutableStateOf(currentConfig.type) }
    var keyCode1 by remember(currentConfig) { mutableIntStateOf(currentConfig.keyCode1) }
    var keyCode2 by remember(currentConfig) { mutableIntStateOf(currentConfig.keyCode2) }
    var enabled by remember(currentConfig) { mutableStateOf(currentConfig.enabled) }
    var isRecording by remember { mutableStateOf(false) }
    var recordingStep by remember { mutableIntStateOf(1) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            RemoteKeyRecorder.stopRecording()
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Записать триггер пульта",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Switch(
                        checked = enabled,
                        onCheckedChange = {
                            enabled = it
                            settings.saveRemoteTrigger(
                                currentConfig.copy(
                                    type = selectedType,
                                    keyCode1 = keyCode1,
                                    keyCode2 = keyCode2,
                                    enabled = it
                                )
                            )
                        }
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Выберите тип нажатия и нажмите кнопку на пульте ТВ для привязки вызова Anywatch.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF9AA4B2)
                )

                Spacer(modifier = Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TriggerTypeChip("Одиночное", RemoteTriggerType.SINGLE, selectedType) { selectedType = it }
                    TriggerTypeChip("Двойное", RemoteTriggerType.DOUBLE, selectedType) { selectedType = it }
                    TriggerTypeChip("Долгое", RemoteTriggerType.LONG, selectedType) { selectedType = it }
                    TriggerTypeChip("2 кнопки (ИК)", RemoteTriggerType.SEQUENCE, selectedType) { selectedType = it }
                }

                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Кнопка 1: ${KeyEvent.keyCodeToString(keyCode1)} ($keyCode1)",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (selectedType == RemoteTriggerType.SEQUENCE) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Кнопка 2: ${KeyEvent.keyCodeToString(keyCode2)} ($keyCode2)",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                statusMessage?.let { msg ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = msg,
                        color = Color(0xFF56CCF2),
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            if (isRecording) {
                                RemoteKeyRecorder.stopRecording()
                                isRecording = false
                                statusMessage = "Запись отменена."
                            } else {
                                recordingStep = 1
                                isRecording = true
                                statusMessage = "Нажмите кнопку 1 на пульте..."
                                RemoteKeyRecorder.startRecording { capturedCode ->
                                    if (recordingStep == 1) {
                                        keyCode1 = capturedCode
                                        if (selectedType == RemoteTriggerType.SEQUENCE) {
                                            recordingStep = 2
                                            statusMessage = "Кнопка 1 записана. Теперь нажмите кнопку 2..."
                                        } else {
                                            RemoteKeyRecorder.stopRecording()
                                            isRecording = false
                                            statusMessage = "Записана кнопка: ${KeyEvent.keyCodeToString(capturedCode)}"
                                        }
                                    } else {
                                        keyCode2 = capturedCode
                                        RemoteKeyRecorder.stopRecording()
                                        isRecording = false
                                        statusMessage = "Последовательность записана!"
                                    }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isRecording) Color(0xFFE05353) else MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Text(if (isRecording) "Отменить запись" else "Записать триггер пульта")
                    }

                    OutlinedButton(
                        onClick = {
                            RemoteKeyRecorder.stopRecording()
                            isRecording = false
                            settings.saveRemoteTrigger(
                                currentConfig.copy(
                                    type = selectedType,
                                    keyCode1 = keyCode1,
                                    keyCode2 = keyCode2,
                                    enabled = enabled
                                )
                            )
                            statusMessage = "Триггер сохранён."
                        }
                    ) {
                        Text("Сохранить")
                    }
                }
            }
        }
    }
}

@Composable
private fun TriggerTypeChip(
    label: String,
    type: RemoteTriggerType,
    selected: RemoteTriggerType,
    onSelect: (RemoteTriggerType) -> Unit
) {
    FilterChip(
        selected = type == selected,
        onClick = { onSelect(type) },
        label = { Text(label) }
    )
}
