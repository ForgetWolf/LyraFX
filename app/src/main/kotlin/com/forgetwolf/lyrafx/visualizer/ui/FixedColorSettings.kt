package com.forgetwolf.lyrafx.visualizer.ui

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private val presets = listOf(0xFFB39DDB, 0xFFFFB1C8, 0xFFFFB59B, 0xFFFFC343, 0xFF7BD88A, 0xFF90CAF9)
    .map { it.toInt() }
private fun hex(color: Int) = "#%08X".format(Locale.ROOT, color)
private fun parseColor(text: String): Int? {
    val digits = text.trim().removePrefix("#")
    if (!digits.matches(Regex("[0-9a-fA-F]{6}|[0-9a-fA-F]{8}"))) return null
    return (if (digits.length == 6) "FF$digits" else digits).toLongOrNull(16)?.toInt()
}

@Composable internal fun FixedColorSettings(color: Int, save: (Int) -> Unit) {
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var inputOpen by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            presets.forEach { preset ->
                val selected = preset == color
                Box(Modifier.size(48.dp).background(Color(preset), CircleShape)
                    .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                    .selectable(selected, role = Role.RadioButton, onClick = { save(preset) })
                    .semantics { contentDescription = "预设颜色 ${hex(preset)}" }, contentAlignment = Alignment.Center) {
                    if (selected) Text("✓", color = if (AndroidColor.luminance(preset) > 0.5) Color.Black else Color.White)
                }
            }
            FilledTonalButton(onClick = { pickerOpen = true }, contentPadding = PaddingValues(horizontal = 16.dp)) { Text("自定义") }
        }
        Row(Modifier.fillMaxWidth().clickable { input = hex(color); inputOpen = true }.padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(28.dp).background(Color(color), CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
            Text("颜色值", Modifier.weight(1f))
            Text(hex(color), color = MaterialTheme.colorScheme.primary)
        }
    }
    if (inputOpen) {
        val parsed = parseColor(input)
        AlertDialog(onDismissRequest = { inputOpen = false }, title = { Text("颜色值") }, text = {
            OutlinedTextField(value = input, onValueChange = { input = it }, singleLine = true,
                isError = parsed == null, supportingText = { Text("#RRGGBB / #AARRGGBB") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
        }, confirmButton = {
            TextButton(enabled = parsed != null, onClick = { parsed?.let(save); inputOpen = false }) { Text("保存") }
        }, dismissButton = { TextButton(onClick = { inputOpen = false }) { Text("取消") } })
    }
    if (pickerOpen) ColorPicker(color, { pickerOpen = false }) { save(it); pickerOpen = false }
}

@Composable private fun ColorPicker(initial: Int, dismiss: () -> Unit, save: (Int) -> Unit) {
    var draft by rememberSaveable { mutableIntStateOf(initial) }
    var text by rememberSaveable { mutableStateOf(hex(initial)) }
    val hsv = FloatArray(3).also { AndroidColor.colorToHSV(draft, it) }
    // Retain hue at the centre and saturation at black, where RGB alone loses this information.
    var hue by rememberSaveable { mutableFloatStateOf(hsv[0]) }
    var saturation by rememberSaveable { mutableFloatStateOf(hsv[1]) }
    var brightness by rememberSaveable { mutableFloatStateOf(hsv[2]) }
    fun change(h: Float = hue, s: Float = saturation, v: Float = brightness) {
        hue = h; saturation = s; brightness = v
        draft = AndroidColor.HSVToColor(AndroidColor.alpha(draft), floatArrayOf(h, s, v))
        text = hex(draft)
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("自定义颜色") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HueSaturationWheel(hue, saturation, brightness) { h, s -> change(h = h, s = s) }
            Text("亮度")
            Slider(value = brightness, onValueChange = { change(v = it) }, valueRange = 0f..1f)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(40.dp).background(Color(draft), CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
                OutlinedTextField(value = text, onValueChange = { value ->
                    text = value
                    parseColor(value)?.let {
                        draft = it
                        val next = FloatArray(3).also { values -> AndroidColor.colorToHSV(it, values) }
                        hue = next[0]; saturation = next[1]; brightness = next[2]
                    }
                }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("颜色值") },
                    isError = parseColor(text) == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
            }
        }
    }, confirmButton = {
        TextButton(enabled = parseColor(text) != null, onClick = { parseColor(text)?.let(save) }) { Text("保存") }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable private fun HueSaturationWheel(hue: Float, saturation: Float, brightness: Float, change: (Float, Float) -> Unit) {
    val latestChange by rememberUpdatedState(change)
    val rainbow = remember { (0..6).map { Color(AndroidColor.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) } }
    Canvas(Modifier.fillMaxWidth().aspectRatio(1f)
        .semantics { contentDescription = "自定义色相和饱和度；也可在颜色值输入框输入" }
        .pointerInput(Unit) {
            fun report(position: Offset) {
                val radius = minOf(size.width, size.height) / 2f
                if (radius <= 0f) return
                val dx = position.x - size.width / 2f
                val dy = position.y - size.height / 2f
                val h = ((Math.toDegrees(atan2(dy, dx).toDouble()) + 360.0) % 360.0).toFloat()
                latestChange(h, (hypot(dx, dy) / radius).coerceIn(0f, 1f))
            }
            detectTapGestures { report(it) }
        }.pointerInput(Unit) {
            fun report(position: Offset) {
                val radius = minOf(size.width, size.height) / 2f
                if (radius <= 0f) return
                val dx = position.x - size.width / 2f
                val dy = position.y - size.height / 2f
                latestChange(((Math.toDegrees(atan2(dy, dx).toDouble()) + 360.0) % 360.0).toFloat(),
                    (hypot(dx, dy) / radius).coerceIn(0f, 1f))
            }
            detectDragGestures(onDragStart = { report(it) }) { event, _ -> event.consume(); report(event.position) }
        }) {
        val radius = size.minDimension / 2f
        drawCircle(Brush.sweepGradient(rainbow, center), radius)
        drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent), center, radius), radius)
        drawCircle(Color.Black.copy(alpha = 1f - brightness), radius)
        val radians = Math.toRadians(hue.toDouble())
        val point = center + Offset(cos(radians).toFloat(), sin(radians).toFloat()) * (saturation * (radius - 8.dp.toPx()))
        drawCircle(Color.Black, 7.dp.toPx(), point, style = Stroke(3.dp.toPx()))
        drawCircle(Color.White, 7.dp.toPx(), point, style = Stroke(1.5.dp.toPx()))
    }
}
