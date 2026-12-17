@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.forgetwolf.lyrafx.visualizer.ui

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.forgetwolf.lyrafx.visualizer.LyraFXApplication
import com.forgetwolf.lyrafx.visualizer.config.*
import kotlin.math.roundToInt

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
    Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0)) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())) {
            StatusHeader(state, retry)
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Spacer(Modifier.height(8.dp))
                Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.fillMaxWidth().toggleable(value = config.enabled, role = Role.Switch,
                        onValueChange = { value -> update { it.copy(enabled = value) } }).padding(24.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("启用音频可视化", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Switch(checked = config.enabled, onCheckedChange = null)
                    }
                }
                Section("颜色")
                Choices("取色方式", ColorMode.entries, config.colorMode,
                    { when (it) { ColorMode.COVER -> "封面取色"; ColorMode.FIXED -> "固定颜色"; ColorMode.MONET -> "系统取色" } }) {
                    value -> update { it.copy(colorMode = value) }
                }
                if (config.colorMode == ColorMode.FIXED) {
                    FixedColorSettings(config.fixedColor) { value -> update { it.copy(fixedColor = value) } }
                }
                Section("布局")
                Choices("显示层级", DisplayLayer.entries, config.layer,
                    { if (it == DisplayLayer.BACKGROUND) "背景层" else "前景层" }) { value -> update { it.copy(layer = value) } }
                IntSetting("最大高度", config.heightPercent, 10..100, "%") { value -> update { it.copy(heightPercent = value) } }
                IntSetting("柱子数量", config.barCount, 8..96) { value -> update { it.copy(barCount = value) } }
                IntSetting("柱宽比例", config.barWidthPercent, 20..100, "%") { value -> update { it.copy(barWidthPercent = value) } }
                Section("音频采集")
                Choices("采集方式", CaptureBackend.entries, config.backend,
                    { if (it == CaptureBackend.AUDIO_POLICY) "AudioPolicy" else "Visualizer" }) { value -> update { it.copy(backend = value) } }
                Spacer(Modifier.height(12.dp).navigationBarsPadding())
            }
        }
    }
}

@Composable private fun StatusHeader(state: PrefsState, retry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(if (state.frameworkReady) colors.primaryContainer else colors.errorContainer, label = "statusBackground")
    val foreground by animateColorAsState(if (state.frameworkReady) colors.onPrimaryContainer else colors.onErrorContainer, label = "statusForeground")
    val systemVersion = remember { systemVersionLabel() }
    Surface(color = container, contentColor = foreground, shape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)) {
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("LyraFX Visualizer", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            Text(if (state.frameworkReady) "已启用" else "未启用", style = MaterialTheme.typography.headlineLarge)
            Text("0.1.Beta", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(4.dp))
            val framework = state.frameworkName?.let { name -> "$name · API ${state.frameworkApi}" } ?: "框架未连接"
            Text(framework, style = MaterialTheme.typography.titleMedium)
            Text(systemVersion, style = MaterialTheme.typography.titleMedium)
            Text(when (state.status) {
                PublishStatus.WAITING -> "等待框架连接"
                PublishStatus.PUBLISHED -> "配置已同步"
                PublishStatus.LOCAL_SAVE_FAILED -> "本机保存失败，未更改原设置"
                PublishStatus.REMOTE_SAVE_FAILED -> "本机已保存，同步失败"
                PublishStatus.SCOPE_MISSING -> "请勾选系统界面和系统框架作用域"
            }, style = MaterialTheme.typography.bodySmall)
            if (state.status == PublishStatus.REMOTE_SAVE_FAILED) {
                TextButton(onClick = retry, colors = ButtonDefaults.textButtonColors(contentColor = foreground)) { Text("重试同步") }
            }
        }
    }
}

private fun systemVersionLabel(): String {
    fun property(key: String): String = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, key) as? String ?: ""
    } catch (_: Exception) { "" }
    val version = property("ro.mi.os.version.incremental").ifBlank { Build.VERSION.INCREMENTAL }
    val name = property("ro.mi.os.version.name")
    val major = Regex("(?:^|[^A-Za-z0-9])OS([0-9]+)(?:\\.|$)", RegexOption.IGNORE_CASE)
        .find(version)?.groupValues?.get(1) ?: Regex("OS([0-9]+)", RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)
    return if (major != null) "HyperOS $major · $version" else "Android ${Build.VERSION.RELEASE} · $version"
}

@Composable private fun Section(title: String) {
    Text(title, Modifier.padding(start = 4.dp, top = 12.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
}

@Composable private fun SettingRow(title: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable private fun <T> Choices(title: String, options: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    SettingRow(title, label(selected)) { open = true }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(title) }, text = {
        Column {
            options.forEach { value ->
                Row(Modifier.fillMaxWidth().selectable(selected == value, role = Role.RadioButton,
                    onClick = { choose(value); open = false }).padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selected == value, onClick = null)
                    Text(label(value), Modifier.padding(start = 16.dp))
                }
            }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } })
}

@Composable private fun IntSetting(title: String, value: Int, range: IntRange, unit: String = "", save: (Int) -> Unit) {
    var draft by remember(value) { mutableFloatStateOf(value.toFloat()) }
    var open by rememberSaveable(title) { mutableStateOf(false) }
    var buffer by rememberSaveable(title) { mutableStateOf("") }
    Column {
        SettingRow(title, "${draft.roundToInt()}$unit") { buffer = draft.roundToInt().toString(); open = true }
        Slider(value = draft, onValueChange = { draft = it.roundToInt().toFloat() },
            onValueChangeFinished = { save(draft.roundToInt()) }, valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = range.last - range.first - 1)
    }
    if (open) {
        val parsed = buffer.toIntOrNull()
        val valid = parsed != null && parsed in range
        AlertDialog(onDismissRequest = { open = false }, title = { Text(title) }, text = {
            OutlinedTextField(value = buffer, onValueChange = { buffer = it }, singleLine = true,
                isError = !valid, supportingText = { Text("${range.first}–${range.last}$unit") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }, confirmButton = {
            TextButton(enabled = valid, onClick = { parsed?.let { draft = it.toFloat(); save(it) }; open = false }) { Text("保存") }
        }, dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } })
    }
}
