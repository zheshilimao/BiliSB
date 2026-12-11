package com.bilisponsor.module.hooks

import com.bilisponsor.module.core.Engine
import com.bilisponsor.module.core.Env
import com.bilisponsor.module.core.Prefs

/**
 * Player hooks.
 *
 * The seek widget's progress listener is the only reliable per-second signal
 * the 9.22 unified player exposes, and `bindPlayerContainer` hands us the
 * PlayerContainer needed to resolve bvid/cid.
 */
object PlayerHooks {

    private const val LISTENER_CLASS =
        "com.bilibili.playerbizcommonv2.widget.seek.v3.PlayerSeekWidget3\$c"

    private const val WIDGET_CLASS =
        "com.bilibili.playerbizcommonv2.widget.seek.v3.PlayerSeekWidget3"

    fun install() {
        // Hooks are always installed; the enabled flag is checked on every
        // progress tick so the switch takes effect without restarting.
        var installed = 0

        HookUtil.findMethod(LISTENER_CLASS, "onPlayerProgressChange", Integer.TYPE, Integer.TYPE)
            ?.let { method ->
                HookUtil.after(method) { ctx ->
                    val position = ctx.arg(0) as? Int ?: return@after
                    val duration = ctx.arg(1) as? Int ?: return@after
                    Engine.onProgress(ctx.thisObject() ?: return@after, position, duration)
                }
                installed++
            }

        val widget = HookUtil.findClass(WIDGET_CLASS)
        if (widget != null) {
            val bind = widget.declaredMethods.firstOrNull {
                it.name == "bindPlayerContainer" && it.parameterCount == 1
            }
            if (bind != null) {
                bind.isAccessible = true
                HookUtil.after(bind) { ctx ->
                    Engine.onWidgetBound(ctx.thisObject(), ctx.arg(0))
                }
                installed++
            }
        }

        Env.log("player hooks installed: $installed")
    }
}
