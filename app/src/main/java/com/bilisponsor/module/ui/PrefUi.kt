package com.bilisponsor.module.ui

import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import java.lang.reflect.Proxy

/**
 * bilibili ships a minified androidx.preference: `Preference`'s click listener
 * interface is renamed (`Preference$c`), so the listener is created through a
 * runtime proxy instead of a compile-time lambda.
 */
object PrefUi {

    /**
     * The fragment's `PreferenceManager`.
     *
     * The host ships a minified androidx.preference (`PreferenceManager` ->
     * `androidx.preference.c`), so the getter cannot be called from Kotlin: the
     * generated call would name a class that does not exist at runtime.
     */
    fun managerOf(fragment: PreferenceFragmentCompat): Any? = runCatching {
        PreferenceFragmentCompat::class.java.getDeclaredMethod("getPreferenceManager")
            .apply { isAccessible = true }
            .invoke(fragment)
    }.getOrNull()

    /**
     * Attaches a detached group to the hierarchy.
     *
     * `PreferenceGroup#addPreference` calls `preference.onAttachedToHierarchy(manager)`;
     * with a null manager the host's minified build dereferences it and the whole
     * process dies with `NullPointerException: Null reference used for
     * synchronization`. Preferences inflated from XML survive this only because
     * they carry an `android:id`; preferences built in code do not. The fragment
     * does the very same attach later in `bindPreferences`, so doing it early is
     * both safe and idempotent.
     */
    fun attach(preference: Preference, manager: Any?) {
        manager ?: return
        runCatching {
            var type: Class<*>? = preference.javaClass
            while (type != null) {
                val method = type.declaredMethods.firstOrNull {
                    it.name == "onAttachedToHierarchy" && it.parameterCount == 1 &&
                        it.parameterTypes[0].name.startsWith("androidx.preference.")
                }
                if (method != null) {
                    method.isAccessible = true
                    method.invoke(preference, manager)
                    return
                }
                type = type.superclass
            }
        }
    }

    fun onClick(preference: Preference, action: () -> Unit) {
        val setter = preference.javaClass.methods.firstOrNull {
            it.name == "setOnPreferenceClickListener" && it.parameterCount == 1
        } ?: return
        val type = setter.parameterTypes[0]
        val listener = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "onPreferenceClick" -> {
                    runCatching(action)
                    true
                }
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "BiliSbOnPreferenceClick"
                else -> defaultValue(method.returnType)
            }
        }
        runCatching { setter.invoke(preference, listener) }
    }

    /** Returns true to let the preference store/refresh itself. */
    fun onChange(preference: Preference, action: (Any?) -> Boolean) {
        val setter = preference.javaClass.methods.firstOrNull {
            it.name == "setOnPreferenceChangeListener" && it.parameterCount == 1
        } ?: return
        val type = setter.parameterTypes[0]
        val listener = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "onPreferenceChange" -> {
                    val value = args?.getOrNull(1)
                    runCatching { action(value) }.getOrDefault(true)
                }
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "BiliSbOnPreferenceChange"
                else -> defaultValue(method.returnType)
            }
        }
        runCatching { setter.invoke(preference, listener) }
    }

    /**
     * Turns off the vertical scrollbar of the preference list.
     *
     * `setVerticalScrollBarEnabled` is declared on `android.view.View`, a boot
     * class shared by the host and the module, so the list does not have to be
     * cast to the host's (possibly renamed) RecyclerView type. The tree is
     * walked because the list is a child of the fragment's root view.
     */
    fun hideListScrollbar(root: android.view.View?) {
        if (root == null) return
        val pending = ArrayList<android.view.View>(16)
        pending.add(root)
        var guard = 0
        while (pending.isNotEmpty() && guard < 256) {
            guard++
            val view = pending.removeAt(pending.size - 1)
            if (view.javaClass.name.endsWith("RecyclerView")) {
                view.isVerticalScrollBarEnabled = false
            }
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) pending.add(view.getChildAt(i))
            }
        }
    }

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Character.TYPE -> ' '
        else -> null
    }
}
