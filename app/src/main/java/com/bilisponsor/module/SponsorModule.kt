package com.bilisponsor.module

import android.app.Application
import android.content.Context
import android.util.Log
import com.bilisponsor.module.BuildConfig
import com.bilisponsor.module.bridge.Bridge
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "BiliSB"
private const val MODULE_PKG = BuildConfig.APPLICATION_ID
private const val HOST_PKG = "tv.danmaku.bili"
private const val BOOTSTRAP = "com.bilisponsor.module.bootstrap.Bootstrap"

/**
 * bilibili's auxiliary processes. Both the player and the settings page live in
 * the main process, so these never need a hook: installing one there would only
 * load the module dex and add log lines to a process that can do nothing with
 * them.
 */
private val HELPER_SUFFIXES = arrayOf(
    ":widgetProvider",
    ":push",
    ":pushcore",
    ":download",
    ":web",
    ":remote",
    ":daemon",
)

/**
 * LSPosed entry point.
 *
 * The framework loads this class with its own class loader, which can see the
 * libxposed API but not the host application classes (`androidx.*`, the player,
 * ...). The feature code therefore lives in the same APK but is loaded a second
 * time through a [dalvik.system.DexClassLoader] whose parent resolves the host
 * classes first and the libxposed API from the framework loader.
 *
 * Two start triggers are installed because either one can be unavailable on a
 * given framework version:
 *   - `onPackageReady` (libxposed 102) — the Application already exists;
 *   - a hook on `Application.attach` — fires even on older bridges.
 * `started` keeps it single-shot.
 */
class SponsorModule : XposedModule() {

    private val started = AtomicBoolean(false)

    private var hostLoader: ClassLoader? = null

    /** Process the framework loaded the module into, e.g. `tv.danmaku.bili:widgetProvider`. */
    private var processName: String = ""

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.getProcessName()
        note(Log.INFO, "module loaded in $processName")
        // bilibili spawns several helper processes (app widget, push, ...). They
        // run no player and no settings page, so installing hooks there only
        // costs a dex load and pollutes the log.
        if (isHelperProcess()) {
            note(Log.DEBUG, "skipping helper process $processName")
        }
    }

    /**
     * Framework-side log.
     *
     * Debug builds narrate the start-up on both logcat and the LSPosed log page.
     * Release builds stay quiet: the framework logs to logcat itself, so the
     * module only reports a start-up failure there and says nothing when the
     * start-up works.
     */
    private fun note(priority: Int, message: String) {
        val important = priority >= Log.WARN
        if (!BuildConfig.DEBUG && !important) return
        Log.println(priority, TAG, message)
        if (BuildConfig.DEBUG) runCatching { log(priority, TAG, message) }
    }

    private fun isHelperProcess(): Boolean =
        HELPER_SUFFIXES.any { processName.endsWith(it) }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (param.getPackageName() != HOST_PKG) return
        if (isHelperProcess()) return
        note(Log.INFO, "package loaded: ${param.getPackageName()} first=${param.isFirstPackage}")
        hostLoader = param.getDefaultClassLoader()
        val fallback = param.getDefaultClassLoader()

        // The Application object is the first point where the host classes are
        // fully usable and a Context exists.
        try {
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            attach.isAccessible = true
            hook(attach)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        val result = chain.proceed()
                        val app = chain.getThisObject() as? Application
                        if (app != null) startOnce(app, fallback)
                        return result
                    }
                })
            note(Log.INFO, "hooked Application.attach")
        } catch (t: Throwable) {
            note(Log.ERROR, "failed to hook Application.attach: $t")
        }

        // Late module load / hot reload: the Application may already exist.
        currentApplication()?.let { startOnce(it, fallback) }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.getPackageName() != HOST_PKG) return
        if (isHelperProcess()) return
        val loader = param.getClassLoader()
        hostLoader = loader
        val app = currentApplication()
        if (app == null) {
            // Normal: the framework announces the package before `Application`
            // exists. The `Application.attach` hook installed in
            // `onPackageLoaded` starts the module a moment later, so this is not
            // an error and needs no further action.
            note(Log.DEBUG, "onPackageReady: no Application yet, waiting for attach")
            return
        }
        note(Log.INFO, "package ready: ${param.getPackageName()}")
        startOnce(app, loader)
    }

    private fun startOnce(app: Application, fallback: ClassLoader) {
        if (!started.compareAndSet(false, true)) return
        try {
            val loader = hostLoader ?: app.javaClass.classLoader ?: fallback
            val apk = moduleApkPath(app)
            if (apk == null) {
                note(Log.ERROR, "cannot locate the module apk")
                return
            }
            val parent = ParentLoader(loader, javaClass.classLoader ?: fallback)
            val dexLoader = ClassLoaderHolder.create(apk, parent)
            Bridge.attach(this, app)
            val bootstrap = Class.forName(BOOTSTRAP, true, dexLoader)
            bootstrap.getMethod(
                "start",
                ClassLoader::class.java,
                Application::class.java,
                String::class.java,
            ).invoke(null, loader, app, apk)
            note(Log.INFO, "bootstrap started from $apk")
        } catch (t: Throwable) {
            note(Log.ERROR, "bootstrap failed: $t")
            Log.e(TAG, "bootstrap failed", t)
        }
    }

    private fun moduleApkPath(context: Context): String? {
        // The framework knows exactly which file it loaded the module from.
        runCatching { getModuleApplicationInfo()?.sourceDir }.getOrNull()?.let { dir ->
            if (dir.isNotEmpty() && File(dir).exists()) return dir
        }
        runCatching {
            val info = context.packageManager.getApplicationInfo(MODULE_PKG, 0)
            val dir = info.sourceDir
            if (dir != null && File(dir).exists()) return dir
        }
        // Fall back to /proc/self/maps: the module dex is mmapped from its apk.
        return runCatching {
            File("/proc/self/maps").useLines { lines ->
                lines.map { it.substringAfterLast(' ') }
                    .firstOrNull { it.contains(MODULE_PKG) && it.endsWith(".apk") }
            }
        }.getOrNull()
    }

    private fun currentApplication(): Application? = runCatching {
        val cls = Class.forName("android.app.ActivityThread")
        val method = cls.getDeclaredMethod("currentApplication")
        method.isAccessible = true
        method.invoke(null) as? Application
    }.getOrNull()
}

/** Keeps the reflective DexClassLoader construction out of the hot path. */
private object ClassLoaderHolder {
    fun create(apk: String, parent: ClassLoader): ClassLoader =
        dalvik.system.DexClassLoader(apk, null, null, parent)
}

/**
 * Parent loader for the module's second dex copy.
 *
 * The host loader is asked **only** for the packages that actually come from
 * the host: `androidx.preference`, the player, bilibili's account classes, ...
 * Everything else is refused so that the [dalvik.system.DexClassLoader] below
 * resolves it from the module apk.
 *
 * The reverse rule (ask the host first and let it answer whatever it has) broke
 * every obfuscated build: R8 renames the module's own classes into the default
 * package (`Engine` -> `t`, a lambda -> `d`), the host dex also has classes by
 * those names, and the host's copy was returned instead — a `VerifyError` in
 * `Env.<clinit>` and no hooks at all.
 *
 * The whitelist also keeps the module's Kotlin runtime separate from the host's
 * possibly older copy, which is what the separate dex is for.
 */
class ParentLoader(
    private val host: ClassLoader,
    @Suppress("unused") private val framework: ClassLoader,
) : ClassLoader(host) {

    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        // The bridge must be the *module* loader copy: it is the only code that
        // the framework rewrites to use its (possibly obfuscated) API classes.
        if (name.startsWith(BRIDGE_PREFIX)) {
            return Class.forName(name, false, framework)
        }
        if (!isHostClass(name)) {
            // DexClassLoader loads it from the module apk, which is exactly
            // where an obfuscated module class lives.
            throw ClassNotFoundException(name)
        }
        return host.loadClass(name)
    }

    private fun isHostClass(name: String): Boolean =
        HOST_PREFIXES.any { name.startsWith(it) }

    private companion object {
        const val BRIDGE_PREFIX = "com.bilisponsor.module.bridge."

        /** Packages the host owns; the module only borrows their types. */
        val HOST_PREFIXES = arrayOf(
            "android.app.",
            "android.content.",
            "android.graphics.",
            "android.net.",
            "android.os.",
            "android.text.",
            "android.util.",
            "android.view.",
            "android.widget.",
            "androidx.",
            "tv.danmaku.",
            "com.bilibili",
            "com.android.",
            "org.",
            "java.",
            "javax.",
            "dalvik.",
            "libcore.",
        )
    }
}
