package com.bilisponsor.module.core

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.bilisponsor.module.BuildConfig
import com.bilisponsor.module.bridge.Bridge
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Everything the feature code needs from the running host process.
 *
 * The module dex is loaded a second time through a [dalvik.system.DexClassLoader]
 * so that it can see both the LSPosed API (from the framework loader) and the
 * host application classes (bilibili, androidx.*). All state lives in this one
 * copy, which is the copy every hook installed from [com.bilisponsor.module.bootstrap.Bootstrap]
 * refers to.
 */
object Env {

    const val TAG = "BiliSB"

    /**
     * Whether the module narrates its normal operation.
     *
     * Debug builds do, on logcat and in the LSPosed log page. Release builds do
     * not: they only report warnings and errors (see [warn] / [error]), which is
     * what someone reading a user's log actually needs. `BuildConfig.DEBUG` is a
     * compile-time constant, so R8 folds every `if (verbose)` branch away in
     * release and the strings never reach the apk.
     */
    val verbose: Boolean = BuildConfig.DEBUG

    /** Name of the preference file, stored inside bilibili's own data dir. */
    const val PREFS_NAME = "bilisponsor_sb"

    lateinit var hostLoader: ClassLoader
        private set

    lateinit var app: Application
        private set

    lateinit var prefs: SharedPreferences
        private set

    val main: Handler by lazy { Handler(Looper.getMainLooper()) }

    private var topRef: WeakReference<Activity>? = null

    private val activityTracking = AtomicBoolean(false)

    fun init(loader: ClassLoader, application: Application) {
        hostLoader = loader
        app = application
        prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        trackActivities(application)
    }

    /**
     * Logcat, plus the LSPosed log page in debug builds.
     *
     * In a release build nothing goes to the LSPosed page at all, and logcat
     * keeps only warnings and errors: bilibili already writes a lot to logcat,
     * and a module that narrates every video it opens is noise for anyone
     * reading `adb logcat`. Failures still have to be visible, which is why the
     * calls that report them use [warn] / [error] instead of [log].
     */
    fun log(message: String) {
        if (verbose) Bridge.log(Log.INFO, message, true)
    }

    fun log(message: String, t: Throwable) {
        error(message, t)
    }

    fun warn(message: String) {
        Bridge.log(Log.WARN, message, verbose)
    }

    fun error(message: String): Unit = Bridge.log(Log.ERROR, message, verbose)

    fun error(message: String, t: Throwable) {
        Log.e(TAG, message, t)
        if (verbose) Bridge.log(Log.ERROR, message + ": " + t, true)
    }

    fun toast(message: String) {
        val text = message
        main.post {
            runCatching { Toast.makeText(app, text, Toast.LENGTH_SHORT).show() }
        }
    }

    fun topActivity(): Activity? = topRef?.get()

    private fun trackActivities(application: Application) {
        if (!activityTracking.compareAndSet(false, true)) return
        try {
            application.registerActivityLifecycleCallbacks(
                object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) = Unit

                    override fun onActivityStarted(activity: Activity) = Unit

                    override fun onActivityResumed(activity: Activity) {
                        topRef = WeakReference(activity)
                    }

                    override fun onActivityPaused(activity: Activity) = Unit

                    override fun onActivityStopped(activity: Activity) = Unit

                    override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) = Unit

                    override fun onActivityDestroyed(activity: Activity) {
                        if (topRef?.get() === activity) topRef = null
                    }
                },
            )
        } catch (t: Throwable) {
            log("registerActivityLifecycleCallbacks failed", t)
        }
    }
}

object Reflect {

    private val methodCache = HashMap<String, Method?>()

    fun method(type: Class<*>, name: String, vararg params: Class<*>): Method? {
        val key = type.name + "#" + name + "#" + params.joinToString(",") { it.name }
        synchronized(methodCache) {
            if (methodCache.containsKey(key)) return methodCache[key]
        }
        val found = try {
            type.getMethod(name, *params)
        } catch (_: Throwable) {
            try {
                type.getDeclaredMethod(name, *params).apply { isAccessible = true }
            } catch (_: Throwable) {
                null
            }
        }
        synchronized(methodCache) { methodCache[key] = found }
        return found
    }

    /** Looks a zero-argument getter up on the object's class hierarchy. */
    fun noArg(target: Any?, name: String): Any? {
        if (target == null) return null
        invoke0(method(target.javaClass, name), target)?.let { return it.value }
        // The implementation class is often package-private while the getter is
        // declared on a public interface; invoke it through that interface.
        for (type in publicSupertypes(target.javaClass)) {
            invoke0(method(type, name), target)?.let { return it.value }
        }
        return null
    }

    /** Invocation result; [value] may legitimately be null. */
    private class Invoked(val value: Any?)

    private fun invoke0(method: Method?, target: Any): Invoked? {
        method ?: return null
        return try {
            method.isAccessible = true
            Invoked(method.invoke(target))
        } catch (_: Throwable) {
            null
        }
    }

    private fun publicSupertypes(type: Class<*>): List<Class<*>> {
        val out = ArrayList<Class<*>>()
        val queue = ArrayDeque<Class<*>>()
        var current: Class<*>? = type
        while (current != null) {
            current.interfaces.forEach { queue.add(it) }
            current = current.superclass
        }
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (out.contains(next)) continue
            out.add(next)
            next.interfaces.forEach { queue.add(it) }
        }
        return out
    }

    fun call(target: Any?, name: String, vararg args: Any?): Any? {
        if (target == null) return null
        val types = args.map { it?.javaClass ?: Any::class.java }.toTypedArray()
        var m: Method? = null
        try {
            m = target.javaClass.getMethod(name, *types)
        } catch (_: Throwable) {
            m = target.javaClass.methods.firstOrNull {
                it.name == name && it.parameterCount == args.size
            }
        }
        invokeArgs(m, target, args)?.let { return it.value }
        for (type in publicSupertypes(target.javaClass)) {
            val candidate = type.methods.firstOrNull {
                it.name == name && it.parameterCount == args.size
            } ?: continue
            invokeArgs(candidate, target, args)?.let { return it.value }
        }
        return null
    }

    private fun invokeArgs(method: Method?, target: Any, args: Array<out Any?>): Invoked? {
        method ?: return null
        return try {
            method.isAccessible = true
            Invoked(method.invoke(target, *args))
        } catch (_: Throwable) {
            null
        }
    }

    fun asLong(value: Any?): Long? = when (value) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull()
        else -> null
    }

    fun asInt(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull()
        else -> null
    }

    fun asString(value: Any?): String? = when (value) {
        is String -> value
        is CharSequence -> value.toString()
        else -> null
    }

    /** Finds the Activity a View/Context belongs to, unwrapping ContextWrapper. */
    fun findActivity(start: Context?): Activity? {
        var context = start
        var guard = 0
        while (context != null && guard < 12) {
            if (context is Activity) return context
            context = (context as? android.content.ContextWrapper)?.baseContext
            guard++
        }
        return Env.topActivity()
    }
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
