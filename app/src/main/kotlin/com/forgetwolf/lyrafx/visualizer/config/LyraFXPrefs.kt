package com.forgetwolf.lyrafx.visualizer.config

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class PublishStatus { WAITING, PUBLISHED, LOCAL_SAVE_FAILED, REMOTE_SAVE_FAILED, SCOPE_MISSING }
data class PrefsState(
    val config: VisualizerConfig = VisualizerConfig(),
    val status: PublishStatus = PublishStatus.WAITING,
    val frameworkName: String? = null,
    val frameworkApi: Int? = null,
    val frameworkReady: Boolean = false,
)

/** Application-lifetime writer. Local storage is authoritative; publish again after reconnection. */
class LyraFXPrefs(context: Context) : XposedServiceHelper.OnServiceListener {
    private val local = context.createDeviceProtectedStorageContext()
        .getSharedPreferences(LyraFXKeys.GROUP, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var service: XposedService? = null
    private val mutable = MutableStateFlow(PrefsState(config = VisualizerConfig.decode(local.all)))
    val state = mutable.asStateFlow()
    private var started = false

    fun start() {
        if (started) return
        started = true
        XposedServiceHelper.registerListener(this)
    }

    fun update(transform: (VisualizerConfig) -> VisualizerConfig) {
        scope.launch {
            mutex.withLock {
                val next = transform(mutable.value.config).normalized()
                val saved = try { write(local, next) } catch (_: Exception) { false }
                if (!saved) {
                    mutable.value = mutable.value.copy(status = PublishStatus.LOCAL_SAVE_FAILED)
                    return@withLock
                }
                mutable.value = mutable.value.copy(config = next)
                publish()
            }
        }
    }

    fun retryPublish() { scope.launch { mutex.withLock { publish() } } }

    override fun onServiceBind(service: XposedService) {
        scope.launch { mutex.withLock { this@LyraFXPrefs.service = service; publish() } }
    }

    override fun onServiceDied(service: XposedService) {
        scope.launch {
            mutex.withLock {
                if (this@LyraFXPrefs.service === service) {
                    this@LyraFXPrefs.service = null
                    mutable.value = mutable.value.copy(status = PublishStatus.WAITING, frameworkName = null, frameworkApi = null, frameworkReady = false)
                }
            }
        }
    }

    private fun publish() {
        val current = service ?: run {
            mutable.value = mutable.value.copy(status = PublishStatus.WAITING, frameworkName = null, frameworkApi = null, frameworkReady = false)
            return
        }
        try {
            val name = current.frameworkName.takeIf { it.isNotBlank() } ?: "Xposed"
            val api = current.apiVersion
            val ready = setOf("com.android.systemui", "system").all { it in current.scope }
            mutable.value = mutable.value.copy(frameworkName = name, frameworkApi = api, frameworkReady = ready)
            check(write(current.getRemotePreferences(LyraFXKeys.GROUP), mutable.value.config))
            mutable.value = mutable.value.copy(status = if (ready)
                PublishStatus.PUBLISHED else PublishStatus.SCOPE_MISSING)
        } catch (_: Exception) {
            mutable.value = mutable.value.copy(status = PublishStatus.REMOTE_SAVE_FAILED, frameworkReady = false)
        }
    }

    private fun write(preferences: SharedPreferences, config: VisualizerConfig): Boolean {
        val editor = preferences.edit()
        config.encode().forEach { (key, value) ->
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                else -> error("Unsupported configuration field: $key")
            }
        }
        return editor.commit()
    }
}
