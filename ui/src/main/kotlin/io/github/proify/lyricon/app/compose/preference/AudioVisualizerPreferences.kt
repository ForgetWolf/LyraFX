package io.github.proify.lyricon.app.compose.preference

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import io.github.proify.lyricon.app.R
import io.github.proify.lyricon.app.compose.IconActions
import io.github.proify.lyricon.app.compose.color.ColorBox
import io.github.proify.lyricon.app.compose.color.ColorPaletteDialog
import io.github.proify.lyricon.lyric.style.AudioVisualizerPrefs
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlaySpinnerPreference

@Composable
fun AudioVisualizerPreferences(preferences: SharedPreferences) {
    var mode by rememberIntPreference(
        preferences, AudioVisualizerPrefs.KEY_COLOR_MODE, AudioVisualizerPrefs.COLOR_COVER
    )
    var color by rememberIntPreference(
        preferences, AudioVisualizerPrefs.KEY_FIXED_COLOR, AudioVisualizerPrefs.DEFAULT_COLOR
    )
    val dialog = remember { mutableStateOf(false) }
    OverlaySpinnerPreference(
        title = stringResource(R.string.item_visualizer_color_mode),
        startAction = { IconActions(painterResource(R.drawable.ic_palette)) },
        items = listOf(
            DropdownItem(title = stringResource(R.string.option_visualizer_cover)),
            DropdownItem(title = stringResource(R.string.option_visualizer_fixed)),
            DropdownItem(title = stringResource(R.string.option_visualizer_monet)),
        ),
        selectedIndex = mode.coerceIn(0, 2),
        onSelectedIndexChange = { mode = it },
    )
    if (mode == AudioVisualizerPrefs.COLOR_FIXED) {
        val title = stringResource(R.string.item_visualizer_fixed_color)
        ColorPaletteDialog(
            title = title,
            show = dialog,
            initialColor = Color(color),
            onDelete = { color = AudioVisualizerPrefs.DEFAULT_COLOR },
            onConfirm = { color = it.toArgb() },
        )
        ArrowPreference(
            title = title,
            startAction = { IconActions(painterResource(R.drawable.ic_palette)) },
            endActions = { ColorBox(colors = listOf(Color(color))) },
            onClick = { dialog.value = true },
        )
    }
    var backend by rememberIntPreference(
        preferences, AudioVisualizerPrefs.KEY_CAPTURE_BACKEND, AudioVisualizerPrefs.BACKEND_AUDIO_POLICY
    )
    OverlaySpinnerPreference(
        title = stringResource(R.string.item_visualizer_backend),
        startAction = { IconActions(painterResource(R.drawable.ic_music_note)) },
        items = listOf(
            DropdownItem(title = stringResource(R.string.option_visualizer_backend_policy)),
            DropdownItem(title = stringResource(R.string.option_visualizer_backend_visualizer)),
        ),
        selectedIndex = backend.coerceIn(0, 1),
        onSelectedIndexChange = { backend = it },
    )
    var layer by rememberIntPreference(
        preferences, AudioVisualizerPrefs.KEY_DISPLAY_LAYER, AudioVisualizerPrefs.LAYER_BACKGROUND
    )
    OverlaySpinnerPreference(
        title = stringResource(R.string.item_visualizer_layer),
        startAction = { IconActions(painterResource(R.drawable.ic_stack)) },
        items = listOf(
            DropdownItem(title = stringResource(R.string.option_visualizer_background)),
            DropdownItem(title = stringResource(R.string.option_visualizer_foreground)),
        ),
        selectedIndex = layer.coerceIn(0, 1),
        onSelectedIndexChange = { layer = it },
    )
    var heightPercent by rememberIntPreference(
        preferences, AudioVisualizerPrefs.KEY_MAX_HEIGHT_PERCENT, AudioVisualizerPrefs.DEFAULT_HEIGHT_PERCENT
    )
    IntInputPreference(
        preferences = preferences,
        key = AudioVisualizerPrefs.KEY_MAX_HEIGHT_PERCENT,
        title = stringResource(R.string.item_visualizer_height),
        dialogSummary = stringResource(R.string.dialog_visualizer_height),
        defaultValue = AudioVisualizerPrefs.DEFAULT_HEIGHT_PERCENT,
        range = AudioVisualizerPrefs.HEIGHT_PERCENT_RANGE,
        value = heightPercent,
        onValueChange = { heightPercent = AudioVisualizerPrefs.clampHeightPercent(it ?: AudioVisualizerPrefs.DEFAULT_HEIGHT_PERCENT) },
        summary = { "${it ?: AudioVisualizerPrefs.DEFAULT_HEIGHT_PERCENT}%" },
        startAction = { IconActions(painterResource(R.drawable.ic_padding)) },
        label = "%",
    )
    var barCount by rememberIntPreference(
        preferences, AudioVisualizerPrefs.KEY_BAR_COUNT, AudioVisualizerPrefs.DEFAULT_BAR_COUNT
    )
    IntInputPreference(
        preferences = preferences,
        key = AudioVisualizerPrefs.KEY_BAR_COUNT,
        title = stringResource(R.string.item_visualizer_count),
        dialogSummary = stringResource(R.string.dialog_visualizer_count),
        defaultValue = AudioVisualizerPrefs.DEFAULT_BAR_COUNT,
        range = AudioVisualizerPrefs.BAR_COUNT_RANGE,
        value = barCount,
        onValueChange = { barCount = AudioVisualizerPrefs.clampBarCount(it ?: AudioVisualizerPrefs.DEFAULT_BAR_COUNT) },
        summary = { "${it ?: AudioVisualizerPrefs.DEFAULT_BAR_COUNT}" },
        startAction = { IconActions(painterResource(R.drawable.ic_stack)) },
    )
    var barWidthPercent by rememberIntPreference(
        preferences, AudioVisualizerPrefs.KEY_BAR_WIDTH_PERCENT, AudioVisualizerPrefs.DEFAULT_BAR_WIDTH_PERCENT
    )
    IntInputPreference(
        preferences = preferences,
        key = AudioVisualizerPrefs.KEY_BAR_WIDTH_PERCENT,
        title = stringResource(R.string.item_visualizer_width),
        dialogSummary = stringResource(R.string.dialog_visualizer_width),
        defaultValue = AudioVisualizerPrefs.DEFAULT_BAR_WIDTH_PERCENT,
        range = AudioVisualizerPrefs.BAR_WIDTH_PERCENT_RANGE,
        value = barWidthPercent,
        onValueChange = { barWidthPercent = AudioVisualizerPrefs.clampBarWidthPercent(it ?: AudioVisualizerPrefs.DEFAULT_BAR_WIDTH_PERCENT) },
        summary = { "${it ?: AudioVisualizerPrefs.DEFAULT_BAR_WIDTH_PERCENT}%" },
        startAction = { IconActions(painterResource(R.drawable.ic_width_normal)) },
        label = "%",
    )
}
