package com.forgetwolf.lyrafx.visualizer.hook.engine

import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.util.concurrent.ConcurrentHashMap

/**
 * 轻量事务性 Hook 封装：
 * - 统一管理一组 HookHandle，安装中途失败自动全部回滚卸载；
 * - 同时捕获 Exception 与 LinkageError，避免系统升级改签名拖垮宿主；
 * - 同一失败点仅记录一次日志，防止高频回调刷屏。
 */
internal class BaseHook(private val module: XposedModule, private val tag: String = "LyraFXHook") {

    private val warned = ConcurrentHashMap.newKeySet<String>()

    fun log(message: String) = module.log(Log.INFO, tag, message)

    fun failure(id: String, error: Throwable) {
        if (warned.add(id)) {
            StartupTrace.event("hook.failure", "tag=$tag id=$id error=${error.javaClass.name} message=${error.message}")
            Log.w(tag, "$id: preserving host behavior (${error.javaClass.simpleName})", error)
            module.log(Log.ERROR, tag, "$id: preserving host behavior", error)
        }
    }

    fun transaction(id: String, install: Installation.() -> Unit): AutoCloseable? {
        StartupTrace.event("hook.install-begin", "tag=$tag id=$id")
        val installation = Installation(id)
        var complete = false
        return try {
            installation.install()
            log("$id: installed ${installation.handles.size} hooks")
            complete = true
            StartupTrace.event("hook.install-complete", "tag=$tag id=$id count=${installation.handles.size}")
            installation
        } catch (error: Exception) {
            failure("$id.install", error)
            null
        } catch (error: LinkageError) {
            failure("$id.link", error)
            null
        } finally {
            // Roll back even when a fatal framework error is propagated to its caller.
            if (!complete) installation.close()
        }
    }

    inner class Installation(private val id: String) : AutoCloseable {
        internal val handles = mutableListOf<XposedInterface.HookHandle>()

        /** 原始拦截由框架保护；proceed 抛出的宿主异常按原样传播。 */
        fun intercept(
            target: Executable,
            suffix: String,
            deoptimize: Boolean = false,
            callback: (XposedInterface.Chain) -> Any?,
        ) {
            val handle = module.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                callback(chain)
            }
            handles += handle
            if (deoptimize) check(module.deoptimize(target)) { "Cannot deoptimize $id.$suffix" }
        }

        /** 前置观察：不改参数、不改返回值，宿主方法严格执行一次。 */
        fun before(
            target: Executable,
            suffix: String,
            callback: (XposedInterface.Chain) -> Unit,
        ) {
            val handle = module.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                try {
                    callback(chain)
                } catch (error: Exception) {
                    failure("$id.$suffix.before", error)
                } catch (error: LinkageError) {
                    failure("$id.$suffix.before-link", error)
                }
                chain.proceed()
            }
            handles += handle
        }

        /** 后置观察：宿主方法严格执行一次，观察返回值但不替换。 */
        fun after(
            target: Executable,
            suffix: String,
            callback: (XposedInterface.Chain, Any?) -> Unit,
        ) {
            val handle = module.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                val result = chain.proceed()
                try {
                    callback(chain, result)
                } catch (error: Exception) {
                    failure("$id.$suffix.after", error)
                } catch (error: LinkageError) {
                    failure("$id.$suffix.after-link", error)
                }
                result
            }
            handles += handle
        }

        override fun close() {
            val snapshot = handles.toList()
            handles.clear()
            for (handle in snapshot.asReversed()) {
                runCatching { handle.unhook() }
            }
        }
    }
}
