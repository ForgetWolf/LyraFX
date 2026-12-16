/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.app.activity.lyric.pkg.page

import android.content.Context
import io.github.proify.lyricon.app.R

object YoYoTranslates {

    fun getLabel(context: Context, id: String?): String {
        val resId = getLabelResId(id)
        if (resId == -1) return id ?: ""
        return context.getString(resId)
    }

    private fun getLabelResId(id: String?): Int = when (id) {
        "default" -> R.string.yoyo_default
        "fade_out_fade_in" -> R.string.yoyo_fade_out_fade_in
        "fade_out_up_fade_in_up" -> R.string.yoyo_fade_out_up_fade_in_up
        "fade_out_down_fade_in_down" -> R.string.yoyo_fade_out_down_fade_in_down
        "fade_out_left_fade_in_right" -> R.string.yoyo_fade_out_left_fade_in_right
        "fade_out_left_fade_in_up" -> R.string.yoyo_fade_out_left_fade_in_up
        "fade_out_right_fade_in_left" -> R.string.yoyo_fade_out_right_fade_in_left
        "fade_out_right_fade_in_up" -> R.string.yoyo_fade_out_right_fade_in_up
        else -> -1
    }
}