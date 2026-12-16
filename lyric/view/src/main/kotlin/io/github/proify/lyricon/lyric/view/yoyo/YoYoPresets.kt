/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.lyric.view.yoyo

import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.daimajia.androidanimations.library.Techniques

object YoYoPresets {

    private fun pair(
        outTech: Techniques,
        outDur: Long,
        outInterp: Interpolator,
        inTech: Techniques,
        inDur: Long,
        inInterp: Interpolator
    ): Pair<AnimConfig, AnimConfig> =
        AnimConfig(outTech, outDur, outInterp) to AnimConfig(inTech, inDur, inInterp)

    fun fadeOutFadeIn(speed: AnimSpeed) = when (speed) {
        AnimSpeed.Fast -> pair(
            Techniques.FadeOut, 150L, speed.defaultOutInterpolator,
            Techniques.FadeIn, 150L, speed.defaultInInterpolator
        )

        AnimSpeed.Normal -> pair(
            Techniques.FadeOut, 300L, speed.defaultOutInterpolator,
            Techniques.FadeIn, 300L, FastOutSlowInInterpolator()
        )

        AnimSpeed.Slow -> pair(
            Techniques.FadeOut, 520L, speed.defaultOutInterpolator,
            Techniques.FadeIn, 520L, speed.defaultInInterpolator
        )
    }

    private fun fadeOutLeftFadeInRight(speed: AnimSpeed) = when (speed) {
        AnimSpeed.Fast -> pair(
            Techniques.FadeOutLeft, 250L, speed.defaultOutInterpolator,
            Techniques.FadeInRight, 350L, OvershootInterpolator(2f)
        )

        AnimSpeed.Normal -> pair(
            Techniques.FadeOutLeft, 350L, speed.defaultOutInterpolator,
            Techniques.FadeInRight, 450L, OvershootInterpolator(2f)
        )

        AnimSpeed.Slow -> pair(
            Techniques.FadeOutLeft, 450L, speed.defaultOutInterpolator,
            Techniques.FadeInRight, 550L, OvershootInterpolator(2.5f)
        )
    }

    private fun fadeOutLeftFadeInUp(speed: AnimSpeed) = when (speed) {
        AnimSpeed.Fast -> pair(
            Techniques.FadeOutLeft, 150L, speed.defaultOutInterpolator,
            Techniques.FadeInUp, 250L, speed.defaultInInterpolator
        )

        AnimSpeed.Normal -> pair(
            Techniques.FadeOutLeft, 300L, speed.defaultOutInterpolator,
            Techniques.FadeInUp, 450L, FastOutSlowInInterpolator()
        )

        AnimSpeed.Slow -> pair(
            Techniques.FadeOutLeft, 500L, speed.defaultOutInterpolator,
            Techniques.FadeInUp, 750L, speed.defaultInInterpolator
        )
    }

    private fun fadeOutRightFadeInLeft(speed: AnimSpeed) = when (speed) {
        AnimSpeed.Fast -> pair(
            Techniques.FadeOutRight, 150L, speed.defaultOutInterpolator,
            Techniques.FadeInLeft, 250L, OvershootInterpolator(2.4f)
        )

        AnimSpeed.Normal -> pair(
            Techniques.FadeOutRight, 300L, speed.defaultOutInterpolator,
            Techniques.FadeInLeft, 450L, OvershootInterpolator(1.6f)
        )

        AnimSpeed.Slow -> pair(
            Techniques.FadeOutRight, 500L, speed.defaultOutInterpolator,
            Techniques.FadeInLeft, 750L, OvershootInterpolator(1.1f)
        )
    }

    private fun fadeOutRightFadeInUp(speed: AnimSpeed) = when (speed) {
        AnimSpeed.Fast -> pair(
            Techniques.FadeOutRight, 150L, speed.defaultOutInterpolator,
            Techniques.FadeInUp, 250L, speed.defaultInInterpolator
        )

        AnimSpeed.Normal -> pair(
            Techniques.FadeOutRight, 300L, speed.defaultOutInterpolator,
            Techniques.FadeInUp, 450L, FastOutSlowInInterpolator()
        )

        AnimSpeed.Slow -> pair(
            Techniques.FadeOutRight, 500L, speed.defaultOutInterpolator,
            Techniques.FadeInUp, 750L, speed.defaultInInterpolator
        )
    }

    private fun fadeOutUpFadeInUp(speed: AnimSpeed) = when (speed) {
        AnimSpeed.Fast -> pair(
            Techniques.FadeOutUp, 150L, speed.defaultOutInterpolator,
            Techniques.FadeInUp, 250L, speed.defaultInInterpolator
        )

        AnimSpeed.Normal -> pair(
            Techniques.FadeOutUp, 300L, speed.defaultOutInterpolator,
            Techniques.FadeInUp, 450L, FastOutSlowInInterpolator()
        )

        AnimSpeed.Slow -> pair(
            Techniques.FadeOutUp, 500L, speed.defaultOutInterpolator,
            Techniques.FadeInUp, 750L, speed.defaultInInterpolator
        )
    }

    private fun fadeOutDownFadeInDown(speed: AnimSpeed) = when (speed) {
        AnimSpeed.Fast -> pair(
            Techniques.FadeOutDown, 150L, speed.defaultOutInterpolator,
            Techniques.FadeInDown, 250L, speed.defaultInInterpolator
        )

        AnimSpeed.Normal -> pair(
            Techniques.FadeOutDown, 300L, speed.defaultOutInterpolator,
            Techniques.FadeInDown, 450L, FastOutSlowInInterpolator()
        )

        AnimSpeed.Slow -> pair(
            Techniques.FadeOutDown, 500L, speed.defaultOutInterpolator,
            Techniques.FadeInDown, 750L, speed.defaultInInterpolator
        )
    }

    val registry: Map<String, (AnimSpeed) -> Pair<AnimConfig, AnimConfig>> by lazy {
        mapOf(
            "default" to ::fadeOutLeftFadeInRight,
            "fade_out_fade_in" to ::fadeOutFadeIn,
            "fade_out_up_fade_in_up" to ::fadeOutUpFadeInUp,
            "fade_out_down_fade_in_down" to ::fadeOutDownFadeInDown,
            "fade_out_left_fade_in_right" to ::fadeOutLeftFadeInRight,
            "fade_out_left_fade_in_up" to ::fadeOutLeftFadeInUp,
            "fade_out_right_fade_in_left" to ::fadeOutRightFadeInLeft,
            "fade_out_right_fade_in_up" to ::fadeOutRightFadeInUp,
        )
    }

    fun getById(id: String?, speed: AnimSpeed = AnimSpeed.Normal): Pair<AnimConfig, AnimConfig>? =
        (registry[id] ?: registry.getValue("default")).invoke(speed)
}
