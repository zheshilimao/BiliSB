package com.bilisponsor.module.bridge

import android.app.Application
import android.util.Log
import com.bilisponsor.module.BuildConfig
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/**
 * API-free view of one intercepted call.
 *
 * Implemented by this class loader; the feature code (loaded separately, see
 * [com.bilisponsor.module.ParentLoader]) only knows this interface.
 */
interface HookContext {

    fun thisObject(): Any?

    fun arg(index: Int): Any?

    fun proceed(): Any?
}

/** Hook body, implemented by the feature code and invoked from here. */
fun interface HookAround {
    fun intercept(context: HookContext): Any?
}

/**
 * The only place that touches the libxposed API.
 *
 * The feature code is loaded a second time from the module APK with a
 * host-first class loader, so it can see `androidx.preference` and the player
 * classes. That second copy is **not** rewritten by the framework, and some
 * frameworks ship the API under an obfuscated package
 * (`io.github.libxposed.api` -> `sHXKyVs.HGSq.IDRS.SAAtC`), which makes every
 * API reference in it unresolvable. This class stays in the *module* loader,
 * which the framework does rewrite, and the feature code talks to it through
 * plain interfaces.
 */
object Bridge {

    private const val TAG = "BiliSB"

    private var module: XposedModule? = null

    private var application: Application? = null

    @JvmStatic
    fun attach(module: XposedModule, app: Application) {
        this.module = module
        this.application = app
        // Start-up chatter is a debug concern only: a release build stays silent
        // on logcat unless something actually fails.
        if (BuildConfig.DEBUG) log(Log.INFO, "bridge attached (module=${module.javaClass.name})")
    }

    @JvmStatic
    fun app(): Application? = application

    @JvmStatic
    fun hook(target: Method, around: HookAround) {
        val module = module ?: run {
            log(Log.ERROR, "no module instance, cannot hook $target")
            return
        }
        try {
            target.isAccessible = true
            module.hook(target)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? =
                        around.intercept(ChainContext(chain))
                })
        } catch (t: Throwable) {
            log(Log.ERROR, "failed to hook $target: $t")
        }
    }

    /**
     * Logcat always, the LSPosed log page only when [forward] is set.
     *
     * The feature code passes `BuildConfig.DEBUG` here, so a release build keeps
     * the lines reachable over adb while leaving the in-app LSPosed log clean.
     */
    @JvmStatic
    @JvmOverloads
    fun log(priority: Int, message: String, forward: Boolean = true) {
        Log.println(priority, TAG, message)
        if (forward) runCatching { module?.log(priority, TAG, message) }
    }

    private class ChainContext(private val chain: XposedInterface.Chain) : HookContext {

        override fun thisObject(): Any? = chain.thisObject

        override fun arg(index: Int): Any? = runCatching { chain.getArg(index) }.getOrNull()

        override fun proceed(): Any? = chain.proceed()
    }
}
