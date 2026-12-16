/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.lyric.processor

import io.github.proify.lyricon.lyric.model.Song
import io.github.proify.lyricon.lyric.style.LyricStyle
import io.github.proify.lyricon.xposed.systemui.lyric.LyricPrefs

/**
 * 歌词数据加工引擎
 * 负责执行前置清洗、后置增强与显示层变换。
 */
object LyricDataProcessor {

    private const val TAG = "LyricDataProcessor"

    /**
     * 执行前置加工。
     * 职责：处理屏蔽词等基础数据清洗。
     */
    fun executePreProcessing(song: Song): Song {
        return filterBlockedWords(song)
    }

    /**
     * 执行显示层加工。
     * 职责：应用只影响展示、不应参与 数据增强步骤的变换。
     */
    fun executeDisplayProcessing(song: Song, style: LyricStyle): Song {
        return applyTranslationOnly(song, style)
    }

    // --- 内部基础处理方法 ---

    private fun filterBlockedWords(song: Song): Song {
        val regex = LyricPrefs.baseStyle.blockedWordsRegex ?: return song
        return song.copy(lyrics = song.lyrics?.filter { line ->
            line.text?.let { !regex.containsMatchIn(it) } ?: true
        })
    }

    private fun applyTranslationOnly(song: Song, style: LyricStyle): Song {
        if (!style.packageStyle.text.isTranslationOnly) return song

        return song.copy(lyrics = song.lyrics?.map { line ->
            if (!line.translation.isNullOrBlank()) {
                line.copy(
                    text = line.translation,
                    words = line.translationWords,
                    translation = null,
                    translationWords = null
                )
            } else {
                line
            }
        })
    }
}
