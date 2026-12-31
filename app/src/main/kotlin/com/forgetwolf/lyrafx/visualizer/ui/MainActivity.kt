@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.forgetwolf.lyrafx.visualizer.ui

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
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
    val supportsIsland = remember { com.forgetwolf.lyrafx.visualizer.hook.HyperOsProfile.compatibility().supportsIsland }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(modifier = Modifier.dismissOnBlankTap { pickerOpen = false; focus.clearFocus() }
        .nestedScroll(scroll.nestedScrollConnection), topBar = {
        VisualizerTitleBar(scroll)
    }) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(key = "status") { StatusHeader(state, retry) }
            item(key = "enabled") {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().toggleable(value = config.enabled, role = Role.Switch,
                        onValueChange = { value -> update { it.copy(enabled = value) } }).padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("启用音频可视化", Modifier.weight(1f), style = subItemTextStyle())
                        Switch(checked = config.enabled, onCheckedChange = null)
                    }
                }
            }
            if (supportsIsland) item(key = "island") {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().toggleable(value = config.islandEnabled, role = Role.Switch,
                        onValueChange = { value -> update { it.copy(islandEnabled = value) } }).padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("超级岛真实采样", Modifier.weight(1f), style = subItemTextStyle())
                        Switch(checked = config.islandEnabled, onCheckedChange = null)
                    }
                }
            }
            item(key = "color") {
                SettingsCard("颜色") {
                    Choices("取色方式", ColorMode.entries, config.colorMode,
                        { when (it) { ColorMode.COVER -> "封面取色"; ColorMode.FIXED -> "固定颜色"; ColorMode.MONET -> "系统取色" } }) {
                        value -> pickerOpen = false; update { it.copy(colorMode = value) }
                    }
                    if (config.colorMode == ColorMode.FIXED) {
                        FixedColorSettings(config.fixedColor, pickerOpen, { pickerOpen = it }) { value -> update { it.copy(fixedColor = value) } }
                    }
                }
            }
            item(key = "layout") {
                SettingsCard("布局") {
                    Choices("显示层级", DisplayLayer.entries, config.layer,
                        { if (it == DisplayLayer.BACKGROUND) "背景层" else "前景层" }) { value -> update { it.copy(layer = value) } }
                    IntSetting("最大高度", config.heightPercent, 10..100, "%") { value -> update { it.copy(heightPercent = value) } }
                    IntSetting("柱子数量", config.barCount, 8..96) { value -> update { it.copy(barCount = value) } }
                    IntSetting("柱宽比例", config.barWidthPercent, 20..100, "%") { value -> update { it.copy(barWidthPercent = value) } }
                }
            }
            item(key = "capture") {
                SettingsCard("音频采集") {
                    Choices("采集方式", CaptureBackend.entries, config.backend,
                        { if (it == CaptureBackend.AUDIO_POLICY) "AudioPolicy" else "Visualizer" }) { value -> update { it.copy(backend = value) } }
                }
            }
        }
    }
}

/** Use Material3's native title transition; customize only the expanded height. */
@Composable private fun VisualizerTitleBar(scroll: TopAppBarScrollBehavior) {
    val titleLineHeight = MaterialTheme.typography.headlineMedium.lineHeight
    val expandedHeight = with(LocalDensity.current) { titleLineHeight.toDp() } + 88.dp
    LargeTopAppBar(
        title = { Text("LyraFX") },
        expandedHeight = expandedHeight,
        scrollBehavior = scroll,
    )
}

@Composable internal fun subItemTextStyle() = MaterialTheme.typography.bodyLarge.let {
    it.copy(fontSize = it.fontSize * 0.8f, lineHeight = it.lineHeight * 0.8f)
}

@Composable private fun StatusHeader(state: PrefsState, retry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(if (state.frameworkReady) colors.primary else colors.errorContainer, label = "statusBackground")
    val foreground by animateColorAsState(if (state.frameworkReady) colors.onPrimary else colors.onErrorContainer, label = "statusForeground")
    val systemVersion = remember { systemVersionLabel() }
    Surface(color = container, contentColor = foreground, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(19.2.dp), verticalArrangement = Arrangement.spacedBy(4.8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (state.frameworkReady) "已启用" else "未启用", style = MaterialTheme.typography.titleLarge.let { it.copy(fontSize = it.fontSize * 0.8f, lineHeight = it.lineHeight * 0.8f) })
                Text("0.1", style = MaterialTheme.typography.bodyMedium.let { it.copy(fontSize = it.fontSize * 0.8f, lineHeight = it.lineHeight * 0.8f) })
            }
            val framework = state.frameworkName?.let { name -> "$name · API ${state.frameworkApi}" } ?: "框架未连接"
            Text(framework, style = MaterialTheme.typography.bodyMedium.let { it.copy(fontSize = it.fontSize * 0.8f, lineHeight = it.lineHeight * 0.8f) })
            Text(systemVersion, style = MaterialTheme.typography.bodyMedium.let { it.copy(fontSize = it.fontSize * 0.8f, lineHeight = it.lineHeight * 0.8f) })
            if (state.status != PublishStatus.PUBLISHED) {
                Text(when (state.status) {
                    PublishStatus.WAITING -> "等待框架连接"
                    PublishStatus.LOCAL_SAVE_FAILED -> "本机保存失败，未更改原设置"
                    PublishStatus.REMOTE_SAVE_FAILED -> "本机已保存，同步失败"
                    PublishStatus.SCOPE_MISSING -> "请勾选系统界面和系统框架作用域"
                    PublishStatus.PUBLISHED -> ""
                }, style = MaterialTheme.typography.bodySmall.let { it.copy(fontSize = it.fontSize * 0.8f, lineHeight = it.lineHeight * 0.8f) })
            }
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
    val lineage = property("ro.lineage.version")
    if (lineage.isNotBlank()) return "LineageOS $lineage · Android ${Build.VERSION.RELEASE}"
    val version = property("ro.mi.os.version.incremental").ifBlank { Build.VERSION.INCREMENTAL }
    val name = property("ro.mi.os.version.name")
    val major = Regex("(?:^|[^A-Za-z0-9])OS([0-9]+)(?:\\.|$)", RegexOption.IGNORE_CASE)
        .find(version)?.groupValues?.get(1) ?: Regex("OS([0-9]+)", RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)
    return if (major != null) "HyperOS $major · $version" else "Android ${Build.VERSION.RELEASE} · $version"
}

@Composable private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

internal val SettingsFieldWidth = 123.dp
internal val SettingsFieldHeight = 42.dp

/** Only a completed tap left unconsumed by children dismisses the inline picker. */
@Composable private fun Modifier.dismissOnBlankTap(dismiss: () -> Unit): Modifier {
    val latestDismiss by rememberUpdatedState(dismiss)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var handled = false
            var moved = false
            var finishedAt = down.uptimeMillis
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
                handled = handled || event.changes.any { it.isConsumed } || event.changes.size > 1
                moved = moved || event.changes.any { (it.position - down.position).getDistance() > viewConfiguration.touchSlop }
                finishedAt = event.changes.maxOfOrNull { it.uptimeMillis } ?: finishedAt
            } while (event.changes.any { it.pressed })
            if (!handled && !moved && finishedAt - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) latestDismiss()
        }
    }
}

@Composable private fun <T> Choices(title: String, options: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    val style = subItemTextStyle()
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val textHeight = with(density) { options.maxOf { measure.measure(AnnotatedString(label(it)), style).size.height }.toDp() }
    val arrowEndInset = ((SettingsFieldHeight - textHeight) / 2).coerceAtLeast(0.dp)
    val arrowWidth = 8.dp
    val textStart = arrowEndInset
    val textWidth = (SettingsFieldWidth - textStart - arrowEndInset - arrowWidth).coerceAtLeast(0.dp)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(title, Modifier.weight(1f), style = style)
        Box(Modifier.width(SettingsFieldWidth)) {
            Box(Modifier.fillMaxWidth().height(SettingsFieldHeight).clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .clickable(role = Role.Button) { open = !open }, contentAlignment = Alignment.Center) {
                // Match the left text inset to its vertical inset. Reserve arrow space
                // separately so labels stay left-aligned without overlapping the arrow.
                Box(Modifier.align(Alignment.CenterStart).padding(start = textStart).width(textWidth),
                    contentAlignment = Alignment.CenterStart) {
                    Text(label(selected), style = style, textAlign = TextAlign.Start,
                        modifier = Modifier.fillMaxWidth(), maxLines = 1, softWrap = false,
                        color = MaterialTheme.colorScheme.onSecondaryContainer, overflow = TextOverflow.Ellipsis)
                }
                val arrowColor = MaterialTheme.colorScheme.onSecondaryContainer
                Canvas(Modifier.align(Alignment.CenterEnd).padding(end = arrowEndInset).size(arrowWidth)) {
                    drawPath(Path().apply {
                        moveTo(0f, size.height / 3f); lineTo(size.width, size.height / 3f)
                        lineTo(size.width / 2f, size.height * 2f / 3f); close()
                    }, arrowColor)
                }
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.width(SettingsFieldWidth),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.small) {
                options.forEach { option ->
                    DropdownMenuItem(text = { Text(label(option), style = style, maxLines = 1) },
                        modifier = Modifier.height(SettingsFieldHeight).padding(horizontal = 4.dp).clip(MaterialTheme.shapes.small)
                            .then(if (option == selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier),
                        onClick = { choose(option); open = false })
                }
            }
        }
    }
}

@Composable private fun IntSetting(title: String, value: Int, range: IntRange, unit: String = "", save: (Int) -> Unit) {
    var draft by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val focus = LocalFocusManager.current
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, Modifier.weight(1f), style = subItemTextStyle())
            InlineValueField("${draft.roundToInt()}", title, Modifier.width(87.dp), KeyboardType.Number,
                suffix = unit, valid = { it.toIntOrNull()?.let { number -> number in range } == true },
                error = "${range.first}–${range.last}") { text ->
                val number = text.toInt()
                draft = number.toFloat()
                save(number)
            }
        }
        StraightSlider(value = draft, onValueChange = { focus.clearFocus(); draft = it.roundToInt().toFloat() },
            onValueChangeFinished = { save(draft.roundToInt()) }, valueRange = range.first.toFloat()..range.last.toFloat())
    }
}

@Composable internal fun InlineValueField(value: String, title: String, modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Ascii, suffix: String = "", valid: (String) -> Boolean,
    error: String, onEdit: ((String) -> Unit)? = null, save: (String) -> Unit) {
    var buffer by rememberSaveable(title) { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    LaunchedEffect(value, focused) { if (!focused) buffer = value }
    val isValid = valid(buffer)
    val colors = MaterialTheme.colorScheme
    val style = subItemTextStyle().copy(fontFeatureSettings = "tnum")
    Column(modifier) {
        BasicTextField(value = buffer, onValueChange = { buffer = it; onEdit?.invoke(it) }, singleLine = true,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title }.onFocusChanged { state ->
                if (focused && !state.isFocused && valid(buffer) && buffer != value) save(buffer)
                focused = state.isFocused
            }, textStyle = style.copy(color = colors.onSecondaryContainer, textAlign = TextAlign.Center),
            visualTransformation = if (suffix == "%") PercentTransformation else VisualTransformation.None,
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (valid(buffer)) focus.clearFocus() }),
            decorationBox = { input ->
                Box(Modifier.fillMaxWidth().height(SettingsFieldHeight).background(
                    if (isValid) colors.secondaryContainer else colors.errorContainer, MaterialTheme.shapes.small)
                    .padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    // Keep the real editor full width; a tight three-character viewport can clip
                    // the text and cursor. Percentage alignment is purely visual formatting.
                    input()
                }
            })
        if (!isValid) Text(error, color = colors.error, style = MaterialTheme.typography.labelSmall)
    }
}

/** Reserve a three-digit slot without modifying the stored/edited number. */
private val PercentTransformation = VisualTransformation { original ->
    val padding = (3 - original.length).coerceAtLeast(0)
    val formatted = buildAnnotatedString {
        append("0".repeat(padding))
        if (padding > 0) addStyle(SpanStyle(color = Color.Transparent), 0, padding)
        append(original)
        append(" %")
    }
    TransformedText(formatted, object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = padding + offset.coerceIn(0, original.length)
        override fun transformedToOriginal(offset: Int) = (offset - padding).coerceIn(0, original.length)
    })
}

@Composable internal fun StraightSlider(value: Float, onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, onValueChangeFinished: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Slider(value = value, onValueChange = onValueChange, valueRange = valueRange,
        onValueChangeFinished = onValueChangeFinished,
        thumb = { Box(Modifier.size(20.dp).background(colors.primary, CircleShape)) },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val fraction = ((state.value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
                drawLine(colors.secondaryContainer, Offset(0f, center.y), Offset(size.width, center.y),
                    strokeWidth = size.height, cap = StrokeCap.Round)
                if (fraction > 0f) drawLine(colors.primary, Offset(0f, center.y), Offset(size.width * fraction, center.y),
                    strokeWidth = size.height, cap = StrokeCap.Round)
            }
        })
}
