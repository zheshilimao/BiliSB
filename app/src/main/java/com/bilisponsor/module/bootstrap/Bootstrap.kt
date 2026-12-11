package com.bilisponsor.module.bootstrap

import android.app.Application
import com.bilisponsor.module.core.Env
import com.bilisponsor.module.hooks.PlayerHooks
import com.bilisponsor.module.hooks.SettingsHooks

/**
 * Front door of the feature code.
 *
 * Loaded through a [dalvik.system.DexClassLoader] whose parent prefers the host
 * application class loader, so `androidx.*` and the bilibili player classes
 * resolve to the very same classes the host uses.
 */
object Bootstrap {

    @JvmStatic
    fun start(
        hostLoader: ClassLoader,
        app: Application,
        apkPath: String,
    ) {
        Env.init(hostLoader, app)
        Env.log("bootstrap: package=${app.packageName} process=${currentProcess()} apk=$apkPath")
        try {
            SettingsHooks.install()
        } catch (t: Throwable) {
            Env.error("settings hooks failed", t)
        }
        try {
            PlayerHooks.install()
        } catch (t: Throwable) {
            Env.error("player hooks failed", t)
        }
        Env.log("bootstrap done")
    }

    private fun currentProcess(): String = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        val method = activityThread.getDeclaredMethod("currentProcessName")
        method.isAccessible = true
        method.invoke(null) as? String
    }.getOrNull() ?: "unknown"
}
