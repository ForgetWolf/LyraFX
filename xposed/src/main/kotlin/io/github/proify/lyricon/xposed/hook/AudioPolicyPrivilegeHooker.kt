/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.hook

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.os.Binder
import android.os.Process
import io.github.libxposed.api.XposedModule
import io.github.proify.lyricon.common.PackageNames

/**
 * 仅对本模块标记的单 UID 媒体回环（48 kHz 单声道 PCM16）在当前线程调用栈期间
 * 放宽 AudioMix 特权采集格式校验；完全保留 AudioService 原有的权限检查。
 */
internal object AudioPolicyPrivilegeHooker {
    const val RULE_TAG = "lyrafx_visualizer"
    const val SAMPLE_RATE = 48_000
    const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    const val CHANNEL_MASK = AudioFormat.CHANNEL_OUT_MONO
    const val ROUTE_RENDER_LOOPBACK = 3

    private val access = HostAccess()
    private val allowedFormat = ThreadLocal<AudioFormat?>()
    @Volatile private var systemUiUid = -1
    @Volatile private var installedHandle: AutoCloseable? = null

    @SuppressLint("BlockedPrivateApi")
    fun install(module: XposedModule, loader: ClassLoader, systemServer: Boolean) {
        if (installedHandle != null) return
        val hook = BaseHook(module, "AudioPolicyHook")
        installedHandle = hook.transaction(if (systemServer) "audio-policy.system" else "audio-policy.systemui") {
            val mixClass = Class.forName("android.media.audiopolicy.AudioMix", false, loader)
            val builderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder", false, loader)
            val validate = mixClass.getDeclaredMethod("canBeUsedForPrivilegedMediaCapture", AudioFormat::class.java)
            check(validate.returnType == String::class.java) { "Unexpected privileged format validator" }
            val build = builderClass.getDeclaredMethod("build")

            intercept(validate, "validate") { chain ->
                val target = chain.args.getOrNull(0) as? AudioFormat
                val scoped = allowedFormat.get()
                if (scoped != null && target == scoped) null else chain.proceed()
            }

            intercept(build, "build", deoptimize = true) { chain ->
                val format = inspect(hook, "build") {
                    if (!isTrustedCaller(systemServer)) return@inspect null
                    val builder = chain.thisObject ?: return@inspect null
                    eligibleFormat(
                        access.nullableField(builder, "mRule"),
                        access.nullableField(builder, "mRouteFlags") as? Int,
                        access.nullableField(builder, "mFormat") as? AudioFormat,
                    )
                }
                if (format == null) chain.proceed() else withAllowedFormat(format) { chain.proceed() }
            }

            if (systemServer) {
                val serviceClass = Class.forName("com.android.server.audio.AudioService", false, loader)
                val configClass = Class.forName("android.media.audiopolicy.AudioPolicyConfig", false, loader)
                val projectionClass = Class.forName("android.media.projection.IMediaProjection", false, loader)
                val isAllowed = serviceClass.getDeclaredMethod(
                    "isPolicyRegisterAllowed", configClass,
                    Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, projectionClass,
                )
                intercept(isAllowed, "policy", deoptimize = true) { chain ->
                    val format = inspect(hook, "policy") {
                        if (!isTrustedCaller(true)) return@inspect null
                        val config = chain.args.getOrNull(0) ?: return@inspect null
                        val mixes = access.callNullable(config, "getMixes") as? List<*> ?: return@inspect null
                        val mix = mixes.singleOrNull() ?: return@inspect null
                        eligibleFormat(
                            access.callNullable(mix, "getRule"),
                            access.callNullable(mix, "getRouteFlags") as? Int,
                            access.callNullable(mix, "getFormat") as? AudioFormat,
                        )
                    }
                    if (format == null) chain.proceed() else withAllowedFormat(format) { chain.proceed() }
                }
            }
        }
    }

    private inline fun <T> withAllowedFormat(format: AudioFormat, block: () -> T): T {
        val previous = allowedFormat.get()
        allowedFormat.set(format)
        return try {
            block()
        } finally {
            if (previous == null) allowedFormat.remove() else allowedFormat.set(previous)
        }
    }

    private fun isTrustedCaller(systemServer: Boolean): Boolean {
        val caller = Binder.getCallingUid()
        if (!systemServer) return caller == Process.myUid()
        // Match the resolved SystemUI UID, including ROMs sharing a platform UID.
        // AudioService still performs every original permission check.
        val cached = systemUiUid
        if (cached >= 0) return caller == cached
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("currentActivityThread").invoke(null) ?: return false
        val context = activityThread.getMethod("getSystemContext").invoke(thread) as? Context ?: return false
        val uid = context.packageManager.getApplicationInfo(PackageNames.SYSTEM_UI, 0).uid
        systemUiUid = uid
        return caller == uid
    }

    private fun eligibleFormat(rule: Any?, routes: Int?, format: AudioFormat?): AudioFormat? {
        if (rule == null || routes != ROUTE_RENDER_LOOPBACK || format == null) return null
        if (format.sampleRate != SAMPLE_RATE ||
            format.encoding != ENCODING ||
            format.channelMask != CHANNEL_MASK
        ) return null
        if (access.callNullable(rule, "getTargetMixRole") != 0 ||
            access.callNullable(rule, "allowPrivilegedMediaPlaybackCapture") != true ||
            access.callNullable(rule, "voiceCommunicationCaptureAllowed") != false ||
            access.callNullable(rule, "isForCallRedirection") != false
        ) return null
        val criteria = access.callNullable(rule, "getCriteria") as? List<*> ?: return null
        if (criteria.size != 2) return null
        var uid = -1
        var markedMedia = false
        for (criterion in criteria) {
            if (criterion == null) return null
            when (access.callNullable(criterion, "getRule")) {
                4 -> uid = access.callNullable(criterion, "getIntProp") as? Int ?: return null
                1 -> {
                    val attributes = access.callNullable(criterion, "getAudioAttributes") as? AudioAttributes
                        ?: return null
                    val tags = access.callNullable(attributes, "getTags") as? Set<*> ?: return null
                    markedMedia = attributes.usage == AudioAttributes.USAGE_MEDIA &&
                        tags.size == 1 && RULE_TAG in tags
                }
                else -> return null
            }
        }
        return if (uid >= 10000 && markedMedia) format else null
    }

    private inline fun inspect(hook: BaseHook, point: String, action: () -> AudioFormat?): AudioFormat? = try {
        action()
    } catch (error: Exception) {
        hook.failure("inspect.$point", error)
        null
    } catch (error: LinkageError) {
        hook.failure("inspect.$point.link", error)
        null
    }
}
