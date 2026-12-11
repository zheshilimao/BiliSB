package com.bilisponsor.module.hooks

import com.bilisponsor.module.bridge.Bridge
import com.bilisponsor.module.bridge.HookAround
import com.bilisponsor.module.bridge.HookContext
import com.bilisponsor.module.core.Env
import java.lang.reflect.Method

/**
 * Small wrapper so every hook reports failures instead of taking the host down.
 *
 * Hooks are installed through [Bridge], which lives in the module class loader
 * and is the only code allowed to reference the libxposed API.
 */
object HookUtil {

    fun findMethod(className: String, methodName: String, vararg params: Class<*>): Method? {
        return try {
            val type = Class.forName(className, false, Env.hostLoader)
            type.getDeclaredMethod(methodName, *params).apply { isAccessible = true }
        } catch (t: Throwable) {
            // A probe that misses is normal on a build the module has not been
            // updated for; it only matters when a hook the feature depends on is
            // missing, so the line is a warning, not an error.
            Env.warn("method not found: $className#$methodName (${t.javaClass.simpleName})")
            null
        }
    }

    fun findClass(className: String): Class<*>? = try {
        Class.forName(className, false, Env.hostLoader)
    } catch (t: Throwable) {
        Env.warn("class not found: $className")
        null
    }

    /** Runs [block] before the original and returns the original result. */
    fun before(method: Method, block: (HookContext) -> Unit) {
        Bridge.hook(method, HookAround { context ->
            runCatching { block(context) }
                .onFailure { Env.warn("before hook failed: $method") }
            context.proceed()
        })
    }

    /** Runs [block] after the original completed successfully. */
    fun after(method: Method, block: (HookContext) -> Unit) {
        Bridge.hook(method, HookAround { context ->
            val result = context.proceed()
            runCatching { block(context) }
                .onFailure { Env.warn("after hook failed: $method") }
            result
        })
    }

    /** Intercepts without calling through unless [block] does. */
    fun intercept(method: Method, block: (HookContext) -> Any?) {
        Bridge.hook(method, HookAround { context ->
            try {
                block(context)
            } catch (t: Throwable) {
                Env.warn("intercept hook failed: $method: $t")
                context.proceed()
            }
        })
    }
}
