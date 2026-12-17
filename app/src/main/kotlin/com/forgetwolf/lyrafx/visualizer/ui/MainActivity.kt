@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.forgetwolf.lyrafx.visualizer.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.forgetwolf.lyrafx.visualizer.LyraFXApplication
import com.forgetwolf.lyrafx.visualizer.config.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = (application as LyraFXApplication).prefs
        setContent {
            val context = LocalContext.current
            val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            MaterialTheme(colorScheme = colors) {
                val state by prefs.state.collectAsStateWithLifecycle()
                SettingsPage(state, prefs::update, prefs::retryPublish)
            }
        }
    }
}

@Composable
private fun SettingsPage(state: PrefsState, update: ((VisualizerConfig) -> VisualizerConfig) -> Unit, retry: () -> Unit) {
    val config = state.config
    Scaffold { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.height(8.dp))
            Text("LyraFX Visualizer", style = MaterialTheme.typography.headlineMedium)
            Text("0.1.Beta · HyperOS 3 / 4", style = MaterialTheme.typography.bodyMedium)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("仅适配 HyperOS 3 / 4；请启用模块并勾选系统界面和系统框架作用域。")
                    Text(when (state.status) {
                        PublishStatus.WAITING -> "设置保存在本机，等待框架连接"
                        PublishStatus.PUBLISHED -> "设置已发布到框架"
                        PublishStatus.LOCAL_SAVE_FAILED -> "本机保存失败，未更改原设置"
                        PublishStatus.REMOTE_SAVE_FAILED -> "本机已保存，发布到框架失败"
                        PublishStatus.SCOPE_MISSING -> "设置已发布，请在框架中勾选系统界面和系统框架作用域"
                    }, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = retry) { Text("重新同步") }
                }
            }
            Section("音频可视化")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("启用音频可视化")
                    Text("通知中心和锁屏显示，控制中心与息屏时隐藏", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = config.enabled, onCheckedChange = { value -> update { it.copy(enabled = value) } })
            }
            Section("颜色")
            Choices("取色方式", ColorMode.entries, config.colorMode,
                { when (it) { ColorMode.COVER -> "封面"; ColorMode.FIXED -> "固定"; ColorMode.MONET -> "莫奈" } }) {
                value -> update { it.copy(colorMode = value) }
            }
            if (config.colorMode == ColorMode.FIXED) {
                val color = "%08X".format(config.fixedColor)
                EditValue("固定颜色", "#$color", color, KeyboardType.Text,
                    { it.matches(Regex("#?([0-9a-fA-F]{6}|[0-9a-fA-F]{8})")) }, "输入 6 位 RGB 或 8 位 ARGB 十六进制颜色") { value ->
                    val digits = value.removePrefix("#")
                    val parsed = (if (digits.length == 6) "FF$digits" else digits).toLong(16).toInt()
                    update { it.copy(fixedColor = parsed) }
                }
            }
            Section("布局")
            Choices("显示层级", DisplayLayer.entries, config.layer,
                { if (it == DisplayLayer.BACKGROUND) "背景" else "前景" }) { value -> update { it.copy(layer = value) } }
            IntSetting("最大高度", config.heightPercent, 10..100, "%") { value -> update { it.copy(heightPercent = value) } }
            IntSetting("柱子数量", config.barCount, 8..96) { value -> update { it.copy(barCount = value) } }
            IntSetting("柱宽比例", config.barWidthPercent, 20..100, "%") { value -> update { it.copy(barWidthPercent = value) } }
            Section("音频采集")
            Choices("采集方式", CaptureBackend.entries, config.backend,
                { if (it == CaptureBackend.AUDIO_POLICY) "AudioPolicy" else "Visualizer" }) { value -> update { it.copy(backend = value) } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 8.dp))
    Text(title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
}

@Composable private fun <T> Choices(title: String, options: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Column {
        options.forEach { value ->
            FilterChip(selected = selected == value, onClick = { choose(value) }, label = { Text(label(value)) })
        }
    }
}

@Composable private fun IntSetting(title: String, value: Int, range: IntRange, unit: String = "", save: (Int) -> Unit) {
    EditValue(title, "$value$unit", value.toString(), KeyboardType.Number,
        { text -> text.toIntOrNull()?.let { it in range } == true }, "请输入 ${range.first}–${range.last}$unit 范围内的整数") { save(it.toInt()) }
}

@Composable private fun EditValue(title: String, summary: String, initial: String,
    keyboard: KeyboardType, valid: (String) -> Boolean, hint: String, save: (String) -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    var buffer by rememberSaveable(title) { mutableStateOf(initial) }
    OutlinedCard(onClick = { buffer = initial; open = true }, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title)
            Text(summary, color = MaterialTheme.colorScheme.primary)
        }
    }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(title) }, text = {
        OutlinedTextField(value = buffer, onValueChange = { buffer = it }, singleLine = true,
            isError = !valid(buffer), supportingText = { Text(hint) }, keyboardOptions = KeyboardOptions(keyboardType = keyboard))
    }, confirmButton = {
        TextButton(enabled = valid(buffer), onClick = { save(buffer); open = false }) { Text("保存") }
    }, dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } })
}
