package com.bilisponsor.module.core

import android.os.Looper
import android.view.View
import android.view.ViewGroup

/**
 * Likes the current video through the host's own like button.
 *
 * Calling the web endpoint directly worked on the server side (`code=0`) but the
 * player's heart stayed grey: the host keeps its own like state, its counter and
 * its login bookkeeping, and an out-of-band request updates none of them, so the
 * feature looked broken even though it had succeeded.
 *
 * So the module presses the real button instead. One tap goes through exactly the
 * same path as a manual like: the icon turns red, the count updates, and the
 * request is sent by the host with the host's own credentials.
 *
 * The web API is kept only as a fallback for when the button cannot be found
 * (portrait page not yet inflated, mini player, ...).
 */
object Account {

    private const val LIKE_URL = "https://api.bilibili.com/x/web-interface/archive/like"

    /** How long the host gets to turn the heart red before the fallback runs. */
    private const val VERIFY_DELAY_MS = 2_500L

    private enum class Press { Missing, Pressed, AlreadyLiked }

    /** `SESSDATA=...; bili_jct=...`, or empty when the host is not logged in. */
    fun cookieHeader(): String = runCatching {
        val context = Env.app
        val accountsClass = Env.hostLoader.loadClass("com.bilibili.lib.accounts.BiliAccounts")
        val accounts = accountsClass.getMethod("get", android.content.Context::class.java)
            .invoke(null, context)
        val info = accountsClass.getMethod("getAccountCookie").invoke(accounts) ?: return@runCatching ""
        val cookies = field(info, "cookies") as? List<*> ?: return@runCatching ""
        cookies.mapNotNull { bean ->
            bean ?: return@mapNotNull null
            val name = field(bean, "name")?.toString()?.trim().orEmpty()
            val value = field(bean, "value")?.toString()?.trim().orEmpty()
            if (name.isEmpty() || value.isEmpty()) null else "$name=$value"
        }.joinToString("; ")
    }.getOrDefault("")

    fun loggedIn(): Boolean = cookieHeader().isNotEmpty()

    /**
     * Likes one video. Safe to call from any thread; the button press is moved to
     * the UI thread.
     */
    fun like(aid: Long) {
        if (aid <= 0L) {
            Env.log("like: skipped, no avid")
            return
        }
        if (Looper.myLooper() == Looper.getMainLooper()) attempt(aid) else Env.main.post { attempt(aid) }
    }

    private fun attempt(aid: Long) {
        when (pressHostLike()) {
            Press.AlreadyLiked -> {
                Env.log("like: already liked, nothing to do (aid=$aid)")
            }
            Press.Pressed -> {
                Env.log("like: pressed the host like button (aid=$aid)")
                // The host may still refuse (logged out, likes disabled on the
                // video). If the heart did not turn red, force it server-side so
                // the feature does not silently do nothing.
                Env.main.postDelayed({
                    if (!hostShowsLiked()) {
                        Env.warn("like: host did not apply the like, falling back to the web API")
                        apiLike(aid)
                    }
                }, VERIFY_DELAY_MS)
            }
            Press.Missing -> {
                Env.warn("like: no host like button found, falling back to the web API")
                apiLike(aid)
            }
        }
    }

    // ---- host button --------------------------------------------------------

    /**
     * Every like control in the window, hidden ones included.
     *
     * The plain `View` is not enough: the player's control bar fades out on its
     * own, and on the detail page the like button sits in a row that is scrolled
     * away. Both still have their click listener installed, so pressing a hidden
     * control works and keeps the host's own state — the heart is red when the
     * bar fades back in. That is why visibility is not part of the search.
     *
     * Two ways to recognise one:
     *  - content description: 点赞… before, 取消点赞… after,
     *  - resource id: `frame_like` (detail page), `like_icon` (player bar).
     */
    private fun likeViews(): List<View> {
        val activity = Env.topActivity() ?: return emptyList()
        val root = activity.window?.decorView ?: return emptyList()
        val out = ArrayList<View>(6)
        fun walk(view: View, depth: Int) {
            if (depth > 40) return
            val desc = view.contentDescription?.toString().orEmpty()
            val id = runCatching {
                if (view.id == View.NO_ID) "" else view.resources.getResourceEntryName(view.id)
            }.getOrDefault("")
            val isLike = desc.startsWith("点赞") || desc.startsWith("取消点赞") ||
                desc.contains("个点赞") || id == "frame_like" || id == "like_icon"
            if (isLike) {
                val target = clickableSelf(view)
                if (target != null && out.none { it === target }) out += target
            }
            (view as? ViewGroup)?.let { group ->
                for (i in 0 until group.childCount) walk(group.getChildAt(i), depth + 1)
            }
        }
        walk(root, 0)
        return out
    }

    /** The view itself, or the closest ancestor that accepts a click. */
    private fun clickableSelf(view: View): View? {
        var current: View? = view
        var guard = 0
        while (current != null && guard < 6) {
            if (current.isClickable && current.isEnabled) return current
            current = current.parent as? View
            guard++
        }
        return null
    }

    /** True when a like control already reports the liked state. */
    private fun hostShowsLiked(): Boolean = likeViews().any { liked(it) }

    private fun liked(view: View): Boolean {
        // The controls are plain Views in some builds and Checkables in others,
        // so the state is read through `View`'s own API, not a cast.
        val toggle = view as? android.widget.Checkable
        if (toggle != null && toggle.isChecked) return true
        val desc = view.contentDescription?.toString().orEmpty()
        if (desc.startsWith("取消点赞")) return true
        // The player bar puts the state on a child, not on the clickable parent.
        val group = view as? ViewGroup ?: return false
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i) as? ViewGroup ?: continue
            for (j in 0 until child.childCount) {
                val leaf = child.getChildAt(j)
                if (leaf.contentDescription?.toString()?.startsWith("取消点赞") == true) return true
                val check = leaf as? android.widget.Checkable
                if (check != null && check.isChecked) return true
            }
        }
        return false
    }

    private fun pressHostLike(): Press {
        // The detail page's button knows its state, so it is tried first; the
        // player's `like_icon` carries no state and is the fallback.
        val views = likeViews()
        if (views.isEmpty()) return Press.Missing
        if (views.any { liked(it) }) return Press.AlreadyLiked
        val target = views.firstOrNull { it is android.widget.Checkable } ?: views.first()
        Env.log(
            "like: ${views.size} control(s) ${views.joinToString { it.javaClass.simpleName }} " +
                "-> pressing ${target.javaClass.simpleName}"
        )
        return if (target.performClick()) Press.Pressed else Press.Missing
    }

    // ---- fallback -----------------------------------------------------------

    /** Web API like. Bilibili answers `65004` when the video was already liked. */
    private fun apiLike(aid: Long) {
        val cookie = cookieHeader()
        if (cookie.isEmpty()) {
            Env.warn("like: skipped, no host account cookie")
            return
        }
        val csrf = csrfOf(cookie)
        if (csrf.isEmpty()) {
            Env.warn("like: skipped, no bili_jct cookie")
            return
        }
        val body = Http.postForm(
            url = LIKE_URL,
            form = mapOf("aid" to aid.toString(), "like" to "1", "csrf" to csrf),
            headers = mapOf(
                "cookie" to cookie,
                "referer" to "https://www.bilibili.com/",
                "origin" to "https://www.bilibili.com",
                "user-agent" to
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/120.0.0.0 Mobile Safari/537.36",
            ),
        )
        if (body == null) {
            Env.error("like: aid=$aid request failed")
            return
        }
        val code = runCatching { org.json.JSONObject(body).optInt("code", -1) }.getOrDefault(-1)
        Env.log("like: aid=$aid code=$code")
    }

    private fun csrfOf(cookie: String): String {
        val part = cookie.split(';').firstOrNull { it.trim().startsWith("bili_jct=") } ?: return ""
        return part.substringAfter('=').trim()
    }

    /** Reads an instance field, public or declared, on the object's hierarchy. */
    private fun field(target: Any, name: String): Any? {
        var type: Class<*>? = target.javaClass
        var guard = 0
        while (type != null && guard < 8) {
            val found = runCatching { type!!.getDeclaredField(name) }.getOrNull()
                ?: runCatching { type!!.getField(name) }.getOrNull()
            if (found != null) {
                found.isAccessible = true
                return runCatching { found.get(target) }.getOrNull()
            }
            type = type!!.superclass
            guard++
        }
        return null
    }
}
