package com.bilisponsor.module.core

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.SystemClock
import android.widget.ProgressBar
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Sponsor-segment skipping engine.
 *
 * Entry point is the host's own progress callback
 * `PlayerSeekWidget3$c#onPlayerProgressChange(int positionMs, int durationMs)`,
 * which runs on the UI thread roughly once per second while a video plays.
 */
object Engine {

    /** Manual pill appears this long before the segment starts. */
    private const val MANUAL_LEAD_MS = 3_000L
    private const val MANUAL_SHOW_MS = 7_000L
    private const val BAR_LIVE_WINDOW_MS = 3_000L
    private const val SEGMENT_CACHE_TTL_MS = 10 * 60_000L
    private const val MARKER_CACHE_MS = 1_000L
    private const val SERVICE_TOAST_COOLDOWN_MS = 30_000L
    private const val VIEW_REPORT_FLUSH_MS = 20_000L
    private const val VIEW_REPORT_BATCH = 4
    private const val FETCH_RETRY_MS = 30_000L

    /** How often the seek bar is checked for a play-next media swap. */
    private const val WATCH_INTERVAL_MS = 120L

    class Session(val bvid: String, val cid: Long) {
        /** Numeric aid, needed by the web API used for auto-like. */
        @Volatile var avid = 0L
        @Volatile var autoLiked = false
        @Volatile var segments: List<SbApi.Segment> = emptyList()
        @Volatile var loading = false
        @Volatile var loaded = false
        @Volatile var server = ""
        @Volatile var durationMs = 0L
        val skippedOnce: MutableSet<String> = Collections.synchronizedSet(HashSet())
        val manualDismissed: MutableSet<String> = Collections.synchronizedSet(HashSet())
        val myVotes: MutableMap<String, Int> = Collections.synchronizedMap(HashMap())
        val voteDeltas: MutableMap<String, Int> = Collections.synchronizedMap(HashMap())
        @Volatile var lastSkipUuid: String? = null
        @Volatile var lastSkipAt = 0L
    }

    private class CachedSegments(val segments: List<SbApi.Segment>, val at: Long)

    class Marker(val startMs: Long, val endMs: Long, val color: Int)

    @Volatile
    private var identity: VideoId.Identity? = null

    /** The seek widget the current [identity] was resolved from. */
    @Volatile
    private var identityWidget: WeakReference<ProgressBar>? = null

    @Volatile
    private var session: Session? = null

    /** Host container (PlayerContainer) each seek widget was bound to. */
    private val containerOf = WeakHashMap<Any, Any>()

    private val widgetCache = WeakHashMap<Any, ProgressBar>()

    private val segmentCache = object : LinkedHashMap<String, CachedSegments>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CachedSegments>?,
        ): Boolean = size > 16
    }

    @Volatile
    private var lastServiceToastAt = 0L

    private val pendingViews = Collections.synchronizedSet(LinkedHashSet<String>())

    @Volatile
    private var viewFlushScheduled = false

    @Volatile
    private var identityRetryAt = 0L

    @Volatile
    private var markerSource: List<SbApi.Segment>? = null

    @Volatile
    private var markerDuration = -1L

    @Volatile
    private var markerAt = 0L

    @Volatile
    private var markerResult: Pair<Long, List<Marker>>? = null

    private val barTrack = WeakHashMap<ProgressBar, LongArray>()

    @Volatile
    private var lastActiveWidget: WeakReference<ProgressBar>? = null

    @Volatile
    var lastDurationMs = 0L
        private set

    @Volatile
    private var overlayWidget: WeakReference<ProgressBar>? = null

    /** Set by [release]; `onProgress` calls `release()` on every tick while off. */
    @Volatile
    private var released = false

    /** A [watchTask] tick is already queued on the main looper. */
    @Volatile
    private var watchScheduled = false

    // ---- hook entry points -------------------------------------------------

    /** `PlayerSeekWidget3#bindPlayerContainer(PlayerContainer)` ran. */
    fun onWidgetBound(widget: Any?, container: Any?) {
        if (container == null) return
        if (widget != null) containerOf[widget] = container
        diag("bound:${container.javaClass.name}", 60_000L) {
            "widget bound to ${container.javaClass.name} (widget=${widget?.javaClass?.name})"
        }
        if (!Prefs.enabled()) return
        val bar = widget as? ProgressBar ?: return
        // The container is bound while the control bar is being inflated, which
        // is well before the first progress callback (~1s later). Starting the
        // segment request and the icon injection here removes that delay.
        ensureSession(bar)
        // The bar may be brand new (play next, rotation): let the row re-read
        // the new video's state instead of waiting for the next tick.
        BarInjector.refresh()
        startWatch()
        Overlay.onWidgetBound(bar)
    }

    /**
     * Watches the seek bar for a media-item change.
     *
     * bilibili only reports progress about once per second, and play-next swaps
     * the item on the same bar without telling us. Without this check the
     * previous video's vote icon stayed on the new video until the next
     * callback, then vanished, then came back when the new list arrived. A
     * light poll notices the swap within ~120 ms and starts the new request
     * right away.
     */
    private fun startWatch() {
        if (watchScheduled) return
        watchScheduled = true
        Env.main.postDelayed(watchTask, WATCH_INTERVAL_MS)
    }

    private val watchTask = object : Runnable {
        override fun run() {
            watchScheduled = false
            if (!Prefs.enabled()) return
            val widget = identityWidget?.get() ?: lastActiveWidget?.get()
            // No attached bar: the player is gone, nothing left to watch.
            if (widget == null || !widget.isAttachedToWindow) return
            val current = session
            if (current != null) {
                val ref = VideoId.parseMediaId(mediaIdOf(widget))
                if (ref != null && ref.cid != current.cid && maySwitch(widget)) {
                    Env.log("identity: cid ${current.cid} -> ${ref.cid} (watch)")
                    dropSession()
                }
            }
            ensureSession(widget)
            startWatch()
        }
    }

    /** `PlayerSeekWidget3$c#onPlayerProgressChange(II)V` returned. */
    fun onProgress(listener: Any, positionMs: Int, durationMs: Int) {
        if (!Prefs.enabled()) {
            release()
            return
        }
        released = false
        lastDurationMs = durationMs.toLong()
        val widget = widgetOf(listener) ?: return
        // `ensureSession` may legitimately return null while the bvid request is
        // still in flight. The bar icons must not wait for it: the create icon
        // belongs to every video, and the vote icon simply stays hidden until the
        // segment list arrives.
        val current = ensureSession(widget)
        if (current != null) {
            if (durationMs > 0) current.durationMs = durationMs.toLong()
            attachMarkers(widget)
        }
        startWatch()

        val active = isActiveWidget(widget)
        if (active) lastActiveWidget = WeakReference(widget)
        val driver = isUiDriver(widget, active)
        val playhead = playheadOf(widget, positionMs)

        if (driver) {
            overlayWidget = WeakReference(widget)
            Overlay.update(widget)
            Overlay.updateManualButton(
                widget,
                current?.let { findManualSegment(it, playhead) },
            )
        } else if (overlayWidget?.get() === widget) {
            Overlay.hideAll()
        }

        if (!driver || current == null) return
        val segment = findSegment(current, playhead) ?: return
        when (Prefs.modeOf(segment.category)) {
            Prefs.MODE_AUTO -> skip(widget, current, segment)
            Prefs.MODE_AUTO_ONCE -> if (current.skippedOnce.add(segment.uuid)) {
                skip(widget, current, segment)
            }
            else -> Unit
        }
    }

    /** Master switch turned off: drop every injected view and cached session. */
    fun release() {
        if (released) return
        released = true
        Env.main.removeCallbacks(watchTask)
        watchScheduled = false
        Overlay.hideAll()
        // `hideAll` keeps the bar row on purpose (it belongs to the player, not
        // to the current video), so a master-switch-off has to detach it here or
        // the icons would stay in the control bar until the process dies.
        BarInjector.release()
        session = null
        identity = null
        identityWidget = null
        markerSource = null
        markerResult = null
        synchronized(pendingViews) { pendingViews.clear() }
    }

    // ---- identity / session ------------------------------------------------

    private fun setIdentity(next: VideoId.Identity, widget: ProgressBar? = null) {
        val previous = identity
        identity = next
        widget?.let { identityWidget = WeakReference(it) }
        if (previous?.key == next.key) return
        Env.log("identity: ${next.bvid} cid=${next.cid}")
        session = null
        markerSource = null
        markerResult = null
        Overlay.hideAll()
        // `hideAll` keeps the bar row on purpose, so the vote icon has to be
        // re-evaluated explicitly or it would keep showing the old video's data.
        BarInjector.refresh()
    }

    private fun ensureSession(widget: ProgressBar): Session? {
        // Play-next / auto-advance swaps the media item on the *same* seek
        // widget, while the cached identity stays untouched, so the previous
        // video's session (and its segment list) was reused for the next one.
        //
        // The check is per widget on purpose: the detail page can hold a second
        // player (mini window), and letting any widget rewrite the identity made
        // it flip between two videos on every tick.
        val mediaId = mediaIdOf(widget)
        val previous = identity
        val ref = VideoId.parseMediaId(mediaId)
        if (ref != null && previous != null && previous.cid != ref.cid && maySwitch(widget)) {
            Env.log(
                "identity: cid ${previous.cid} -> ${ref.cid} " +
                    "(bvid ${previous.bvid} -> media ${ref.avid})",
            )
            dropSession()
        }

        val id = identity ?: resolveIdentity(widget) ?: return null
        // Adopt a replacement bar (rotation, fullscreen switch) so the vote icon
        // keeps its readiness: it is only shown for the bar that owns the
        // session, and the host rebuilt that bar with a new seek widget.
        if (identityWidget?.get() !== widget) {
            val same = ref?.cid == id.cid
            if (same) identityWidget = WeakReference(widget)
        }
        val current = session
        if (current != null && current.bvid == id.bvid && current.cid == id.cid) return current
        val created = Session(id.bvid, id.cid)
        created.avid = id.avid
        session = created
        Env.log("session: ${id.bvid} cid=${id.cid} duration=${lastDurationMs}ms")
        Overlay.hideAll()
        fetchAsync(created)
        return created
    }

    /**
     * Forgets the current video. Called when the player swapped to another
     * video: the segment list, markers and manual-dismiss state all belong to
     * the old cid, and the vote icon has to disappear with them.
     */
    private fun dropSession() {
        identity = null
        identityWidget = null
        session = null
        markerSource = null
        markerResult = null
        BarInjector.refresh()
    }

    /**
     * Only the widget that owns the current identity may switch it, and only
     * after the previous owner stopped being on screen (its player was closed).
     * A second, unrelated player must not steal the identity.
     */
    private fun maySwitch(widget: ProgressBar): Boolean {
        val owner = identityWidget?.get() ?: return true
        if (owner === widget) return true
        if (!owner.isAttachedToWindow || !owner.isShown) return true
        return false
    }

    /** The identity may not be available when the container is first bound. */
    private fun resolveIdentity(widget: ProgressBar): VideoId.Identity? {
        val mediaId = mediaIdOf(widget)

        // 9.22: the player exposes "<avid>+<cid>" as its media item id, while the
        // container's data source stays null.
        VideoId.parseMediaId(mediaId)?.let { ref ->
            val bvid = Prefs.bvidForAid(ref.avid) ?: VideoId.smallAvidBvid(ref.avid)
            if (bvid != null) {
                val resolved = VideoId.Identity(bvid, ref.cid, ref.avid)
                setIdentity(resolved, widget)
                return resolved
            }
            requestBvid(ref)
            return null
        }

        val now = SystemClock.elapsedRealtime()
        if (now - identityRetryAt < 1_500L) return null
        identityRetryAt = now
        val container = containerOf[widget] ?: containerOf.entries
            .firstOrNull { it.key === widget }?.value
        val resolved = VideoId.fromContainer(container, mediaId)
        if (resolved == null) {
            diag("identity") {
                "no video identity yet (container=${container?.javaClass?.name ?: "none"})"
            }
            return null
        }
        setIdentity(resolved, widget)
        return resolved
    }

    private val bvidRequests = Collections.synchronizedMap(HashMap<Long, Long>())

    /** Resolve `aid -> bvid` once per video, then retry slowly on failure. */
    private fun requestBvid(ref: VideoId.MediaRef) {
        val now = SystemClock.elapsedRealtime()
        synchronized(bvidRequests) {
            val last = bvidRequests[ref.avid]
            if (last != null && now - last < FETCH_RETRY_MS) return
            if (bvidRequests.size > 64) bvidRequests.clear()
            bvidRequests[ref.avid] = now
        }
        io {
            val bvid = runCatching { SbApi.resolveBvid(ref.avid) }.getOrNull()
            if (bvid == null) {
                Env.warn("bvid: aid=${ref.avid} unresolved")
                return@io
            }
            Prefs.cacheBvid(ref.avid, bvid)
            Env.log("bvid: aid=${ref.avid} cid=${ref.cid} -> $bvid")
            Env.main.post {
                if (Prefs.enabled()) setIdentity(VideoId.Identity(bvid, ref.cid, ref.avid))
            }
        }
    }

    /**
     * Id of the item the player core is actually playing. Used to pick the right
     * entry when the data source holds a preloaded next part as well.
     */
    private fun mediaIdOf(widget: Any?): String? = runCatching {
        val core = Reflect.noArg(widget, "getPlayerCoreService")
        val item = Reflect.noArg(core, "getCurrentMediaItem")
        Reflect.asString(Reflect.noArg(item, "getId"))
    }.getOrNull()

    private val diagAt = HashMap<String, Long>()

    /** At most one diagnostic line per [intervalMs] for each [key]. */
    private fun diag(key: String, intervalMs: Long = 5_000L, message: () -> String) {
        // Release builds are silent; checking first also skips building the
        // message, which walks the view tree in some callers.
        if (!Env.verbose) return
        val now = SystemClock.elapsedRealtime()
        synchronized(diagAt) {
            if (diagAt.size > 32) diagAt.clear()
            val last = diagAt[key] ?: 0L
            if (now - last < intervalMs) return
            diagAt[key] = now
        }
        Env.log(message())
    }

    /**
     * Cache identity is the video only, not the host list: promoting a node
     * must not invalidate a video that was already fetched, otherwise switching
     * videos kept re-downloading and the vote icon arrived late.
     */
    private fun cacheKey(session: Session) = "${session.bvid}:${session.cid}"

    /** True while a session is available for the vote/create overlays. */
    fun currentSession(): Session? = session

    fun segments(): List<SbApi.Segment> = session?.segments.orEmpty()

    /**
     * Segment list of the video [widget] is actually playing.
     *
     * A session outlives the page it was built for: bilibili reuses the player
     * activity and the control bar, while the new page's player reports no media
     * item for a moment. Showing the previous list there made the vote icon
     * linger on the next video ("残留"), so the list is only handed out when the
     * bar still reports the same media item and is the bar the session belongs
     * to. [ensureSession] adopts a replacement bar as soon as it reports the
     * same item, so a rotation does not lose the icon.
     */
    fun segmentsFor(widget: ProgressBar?): List<SbApi.Segment> {
        val current = session ?: return emptyList()
        // A detached bar is the previous video's bar: it must not answer for the
        // new page. Only the bar that owns the session and is on screen may.
        if (widget == null || !widget.isAttachedToWindow) return emptyList()
        if (identityWidget?.get() !== widget) return emptyList()
        val ref = VideoId.parseMediaId(mediaIdOf(widget))
        if (ref != null && ref.cid != current.cid) return emptyList()
        return current.segments
    }

    /** The seek bar this engine knows for [activity], if any. */
    fun widgetOfActivity(activity: android.app.Activity?): ProgressBar? {
        if (activity == null) return null
        val candidates = ArrayList<ProgressBar>(3)
        identityWidget?.get()?.let { candidates.add(it) }
        lastActiveWidget?.get()?.let { candidates.add(it) }
        overlayWidget?.get()?.let { candidates.add(it) }
        for (widget in candidates) {
            if (!widget.isAttachedToWindow) continue
            if (Reflect.findActivity(widget.context) === activity) return widget
        }
        return null
    }

    /**
     * Re-reads the player's media item and starts the new video's session right
     * away when it changed.
     *
     * The progress callback (the only signal the 9.22 player gives us) runs
     * about once per second, so a play-next left the previous video's vote icon
     * on the bar until the next tick, then hid it, then showed it again when
     * the new list arrived. Called from the bar's layout pass and by the
     * watchdog, so the switch is noticed within a frame instead.
     */
    fun revalidate(activity: android.app.Activity?) {
        if (!Prefs.enabled()) return
        val widget = widgetOfActivity(activity) ?: return
        val current = session ?: return
        val ref = VideoId.parseMediaId(mediaIdOf(widget)) ?: return
        if (ref.cid == current.cid || !maySwitch(widget)) return
        Env.log("identity: cid ${current.cid} -> ${ref.cid} (early)")
        dropSession()
        ensureSession(widget)
    }

    fun durationMs(): Long = session?.durationMs?.takeIf { it > 0L } ?: lastDurationMs

    fun myVote(uuid: String): Int = session?.myVotes?.get(uuid) ?: 0

    fun myVotes(): Map<String, Int> = session?.myVotes.orEmpty()

    fun setMyVote(uuid: String, type: Int) {
        session?.myVotes?.put(uuid, type)
        // 服务端查不到「我投了什么」，本地记一份，冷启动后高亮还在。
        Prefs.putMyVote(uuid, type)
    }

    /** Local +1/-1 that has not been reflected by the server payload yet. */
    fun addVoteDelta(uuid: String, delta: Int) {
        val votes = session?.voteDeltas ?: return
        votes[uuid] = (votes[uuid] ?: 0) + delta
    }

    fun scoreOf(segment: SbApi.Segment): Int =
        segment.votes + (session?.voteDeltas?.get(segment.uuid) ?: 0)

    /**
     * 投票后回读服务端票数。
     *
     * 返回该片段的最新 `votes`；网络失败、片段已被删除或会话已经切换时返回
     * `null`。同时把服务端真值写回会话里的片段、清掉本地临时偏移 —— 从此界面
     * 显示的是服务端的数字，而不是我们猜的。
     */
    fun refreshVotes(uuid: String): Int? {
        val current = session ?: return null
        val fresh = runCatching { SbApi.fetchSegments(current.bvid, current.cid) }.getOrNull()
            ?: return null
        if (session !== current) return null
        val found = fresh.firstOrNull { it.uuid == uuid } ?: return null
        current.segments.firstOrNull { it.uuid == uuid }?.votes = found.votes
        current.voteDeltas.remove(uuid)
        return found.votes
    }

    /** Re-fetches the segment list (used right after a successful submit). */
    fun reloadSegments() {
        val current = session ?: return
        fetchAsync(current, force = true)
    }

    fun bvid(): String = session?.bvid.orEmpty()

    fun cid(): Long = session?.cid ?: 0L

    // ---- fetch -------------------------------------------------------------

    private fun fetchAsync(target: Session, force: Boolean = false) {
        if (!Prefs.enabled()) {
            target.loading = false
            return
        }
        if (target.loading) return
        target.loading = true
        val server = Servers.selectionKey()
        target.server = server
        val key = cacheKey(target)
        val cached = if (force) null else synchronized(segmentCache) { segmentCache[key] }
        if (cached != null && SystemClock.elapsedRealtime() - cached.at < SEGMENT_CACHE_TTL_MS) {
            target.segments = cached.segments
            restoreVotes(target)
            target.loaded = true
            target.loading = false
            target.skippedOnce.clear()
            target.manualDismissed.clear()
            Env.main.post {
                Overlay.refresh()
                BarInjector.refresh()
            }
            return
        }
        io {
            val result = runCatching { SbApi.fetchSegments(target.bvid, target.cid) }
            val segments = result.getOrDefault(emptyList())
            val summary = "segments: ${segments.size} for ${target.bvid} cid=${target.cid}"
            if (result.isSuccess) Env.log("$summary ok")
            else Env.warn("$summary failed: ${result.exceptionOrNull()}")
            // A stale answer must not be installed into a session that was
            // replaced while the request was in flight (play next).
            if (session !== target) {
                Env.log("segments: dropped stale answer for cid=${target.cid}")
                return@io
            }
            if (result.isSuccess) {
                synchronized(segmentCache) {
                    segmentCache[key] = CachedSegments(segments, SystemClock.elapsedRealtime())
                }
            }
            target.segments = segments
            // 冷启动后恢复自己的投票高亮（服务端不提供「我投了什么」）。
            restoreVotes(target)
            target.loaded = true
            target.loading = false
            target.skippedOnce.clear()
            target.manualDismissed.clear()
            if (result.isFailure && Prefs.serviceToast()) notifyServiceUnavailable()
            if (result.isFailure) {
                // A transient failure must not stick for the whole video.
                Env.main.postDelayed({ fetchAsync(target, force = true) }, FETCH_RETRY_MS)
            }
            Env.main.post {
                Overlay.refresh()
                // Segments arrived (or failed): the vote icon appears only for a
                // video that actually has some.
                BarInjector.refresh()
            }
        }
    }

    /** 把本地记住的自己的投票灌进新会话（缓存分支和网络分支都要走）。 */
    private fun restoreVotes(target: Session) {
        for (segment in target.segments) {
            val saved = Prefs.myVote(segment.uuid)
            if (saved != 0 && target.myVotes[segment.uuid] == null) {
                target.myVotes[segment.uuid] = saved
            }
        }
    }

    private fun notifyServiceUnavailable() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastServiceToastAt < SERVICE_TOAST_COOLDOWN_MS) return
        lastServiceToastAt = now
        Env.toast("空降助手服务器不可用")
    }

    private fun io(block: () -> Unit) {
        val thread = Thread {
            runCatching(block).onFailure { Env.log("io task failed", it) }
        }
        thread.isDaemon = true
        thread.name = "BiliSB-io"
        thread.start()
    }

    // ---- skip --------------------------------------------------------------

    private fun findSegment(target: Session, positionMs: Long): SbApi.Segment? {
        for (segment in target.segments) {
            if (segment.startMs > positionMs) break
            if (positionMs < segment.endMs && !isTooShort(segment)) return segment
        }
        return null
    }

    private fun findManualSegment(target: Session, positionMs: Long): SbApi.Segment? {
        val leadAt = positionMs + MANUAL_LEAD_MS
        for (segment in target.segments) {
            if (segment.startMs > leadAt) break
            val shownFrom = segment.startMs - MANUAL_LEAD_MS
            if (positionMs >= shownFrom && positionMs < shownFrom + MANUAL_SHOW_MS &&
                positionMs < segment.endMs &&
                Prefs.modeOf(segment.category) == Prefs.MODE_MANUAL &&
                !target.manualDismissed.contains(segment.uuid) &&
                !isTooShort(segment)
            ) {
                return segment
            }
        }
        return null
    }

    private fun isTooShort(segment: SbApi.Segment): Boolean {
        val min = Prefs.minDurationMs()
        return min > 0L && segment.endMs - segment.startMs < min
    }

    private fun skip(widget: ProgressBar, target: Session, segment: SbApi.Segment) {
        val now = SystemClock.elapsedRealtime()
        if (segment.uuid == target.lastSkipUuid && now - target.lastSkipAt < 2_000L) return
        target.lastSkipUuid = segment.uuid
        target.lastSkipAt = now
        val duration = target.durationMs
        var end = segment.endMs + 120L
        if (duration > 0L && end > duration) end = duration
        if (!seek(widget, end)) {
            diag("seek") { "seek failed for ${segment.category} ${segment.startMs}..${segment.endMs}" }
            return
        }
        Env.log(
            "skip ${segment.category} ${segment.startMs}..${segment.endMs}ms -> $end " +
                "(duration=${duration}ms, mode=${Prefs.modeOf(segment.category)})"
        )
        if (Prefs.autoSkipNotice()) {
            Env.toast("已跳过：${Prefs.categoryLabel(segment.category)}")
        }
        recordSkip(segment)
    }

    fun seek(widget: ProgressBar?, positionMs: Long): Boolean {
        val core = coreOf(widget) ?: return false
        val asInt = positionMs.coerceAtLeast(0L).toInt()
        if (invokeSeek(core, "seekTo", arrayOf<Any>(asInt))) return true
        if (invokeSeek(core, "seekTo", arrayOf<Any>(asInt, true))) return true
        // Some builds expose `seek`/`seekToTime` instead.
        for (name in arrayOf("seek", "seekToTime", "seekToMs")) {
            if (invokeSeek(core, name, arrayOf<Any>(asInt))) return true
        }
        return false
    }

    private fun invokeSeek(target: Any, name: String, args: Array<Any>): Boolean {
        val method = target.javaClass.methods.firstOrNull {
            it.name == name &&
                it.parameterCount == args.size &&
                (it.parameterTypes[0] == Int::class.javaPrimitiveType ||
                    it.parameterTypes[0] == Int::class.javaObjectType)
        } ?: return false
        return try {
            method.isAccessible = true
            method.invoke(target, *args)
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun seekTo(ms: Long): Boolean = seek(overlayWidget?.get() ?: lastActiveWidget?.get(), ms)

    fun currentPositionMs(): Long = overlayWidget?.get()?.progress?.toLong()?.coerceAtLeast(0L) ?: 0L

    fun skipManually(segment: SbApi.Segment) {
        val widget = overlayWidget?.get() ?: lastActiveWidget?.get() ?: return
        val duration = durationMs()
        var end = segment.endMs + 120L
        if (duration > 0L && end > duration) end = duration
        seek(widget, end)
        recordSkip(segment)
    }

    fun dismissManual(segment: SbApi.Segment) {
        session?.manualDismissed?.add(segment.uuid)
    }

    private fun recordSkip(segment: SbApi.Segment) {
        if (!Prefs.enabled()) return
        val savedMs = (segment.endMs - segment.startMs).coerceAtLeast(0L)
        Prefs.recordSkip(savedMs)
        autoLikeOnce()
        if (!Prefs.trackViews()) return
        queueViewReport(segment.uuid)
    }

    /**
     * Likes the current video the first time a segment is skipped.
     *
     * The like is pressed through the host's own button (see [Account]), so the
     * heart turns red and the counter updates exactly as if the user tapped it.
     * Once per session: a video with several segments must not fire several
     * likes.
     */
    private fun autoLikeOnce() {
        if (!Prefs.autoLike()) return
        val current = session ?: return
        if (current.autoLiked) return
        current.autoLiked = true
        val aid = current.avid
        if (aid <= 0L) {
            Env.log("like: skipped, no avid for ${current.bvid} cid=${current.cid}")
            return
        }
        io { Account.like(aid) }
    }

    private fun queueViewReport(uuid: String) {
        if (uuid.isBlank()) return
        val size = synchronized(pendingViews) {
            pendingViews.add(uuid)
            pendingViews.size
        }
        if (size >= VIEW_REPORT_BATCH) {
            flushViewReports()
            return
        }
        if (viewFlushScheduled) return
        viewFlushScheduled = true
        Env.main.postDelayed({ flushViewReports() }, VIEW_REPORT_FLUSH_MS)
    }

    private fun flushViewReports() {
        viewFlushScheduled = false
        if (!Prefs.enabled() || !Prefs.trackViews()) {
            synchronized(pendingViews) { pendingViews.clear() }
            return
        }
        val batch: List<String>
        synchronized(pendingViews) {
            batch = pendingViews.toList()
            pendingViews.clear()
        }
        if (batch.isEmpty()) return
        io { batch.forEach { runCatching { SbApi.reportView(it) } } }
    }

    // ---- widget helpers ----------------------------------------------------

    /** The listener (`PlayerSeekWidget3$c`) holds its seek widget in a field. */
    private fun widgetOf(listener: Any): ProgressBar? {
        synchronized(widgetCache) {
            widgetCache[listener]?.let { return it }
            val field = listener.javaClass.declaredFields.firstOrNull {
                ProgressBar::class.java.isAssignableFrom(it.type)
            } ?: return null
            field.isAccessible = true
            val widget = field.get(listener) as? ProgressBar ?: return null
            widgetCache[listener] = widget
            return widget
        }
    }

    private fun coreOf(widget: ProgressBar?): Any? {
        widget ?: return null
        return Reflect.noArg(widget, "getPlayerCoreService")
    }

    private fun isActiveWidget(widget: ProgressBar): Boolean {
        val activity = Reflect.findActivity(widget.context) ?: return false
        val top = Env.topActivity()
        if (top != null && activity !== top) return false
        if (!widget.isShown) return false
        return effectiveAlpha(widget) > 0.01f
    }

    private fun isUiDriver(widget: ProgressBar, active: Boolean): Boolean {
        if (active) return true
        if (lastActiveWidget?.get() !== widget) return false
        if (!widget.isAttachedToWindow) return false
        val activity = Reflect.findActivity(widget.context) ?: return false
        val top = Env.topActivity()
        return top == null || activity === top
    }

    private fun effectiveAlpha(view: android.view.View): Float {
        var alpha = 1f
        var current: android.view.View? = view
        var guard = 0
        while (current != null && guard < 12) {
            alpha *= current.alpha
            current = current.parent as? android.view.View
            guard++
        }
        return alpha
    }

    /**
     * The playhead used for segment decisions: the seek bar the user sees, but
     * never later than what the callback reports. A bar that stopped moving is
     * not tracking playback and must not cap the value.
     */
    private fun playheadOf(widget: ProgressBar, positionMs: Int): Long {
        val bar = widget.progress.toLong().coerceAtLeast(0L)
        val callback = positionMs.toLong().coerceAtLeast(0L)
        val now = SystemClock.elapsedRealtime()
        val track = barTrack.getOrPut(widget) { longArrayOf(-1L, 0L) }
        if (bar > 0L && bar != track[0]) {
            track[0] = bar
            track[1] = now
        }
        val barLive = bar > 0L && now - track[1] < BAR_LIVE_WINDOW_MS
        return when {
            !barLive -> callback
            callback <= 0L -> bar
            else -> minOf(bar, callback)
        }
    }

    // ---- seek bar markers --------------------------------------------------

    private fun attachMarkers(widget: ProgressBar) {
        val drawable = widget.progressDrawable ?: return
        val minWidth = widget.resources.displayMetrics.density * 3f
        if (drawable is MarkerDrawable) return
        if (drawable is LayerDrawable) {
            if (hasMarkerLayer(drawable)) return
            diag("marker-layers", 60_000L) {
                "progressDrawable=${drawable.javaClass.name} layers=" +
                    (0 until drawable.numberOfLayers).joinToString(",") { i ->
                        val d = drawable.getDrawable(i)
                        val id = drawable.getId(i)
                        val name = runCatching {
                            widget.resources.getResourceEntryName(id)
                        }.getOrDefault(id.toString())
                        "$i:$name=${d?.javaClass?.simpleName}"
                    }
            }
            val index = (0 until drawable.numberOfLayers).firstOrNull {
                drawable.getId(it) == android.R.id.background
            } ?: 0
            val layer = drawable.getDrawable(index) ?: return
            if (layer is MarkerDrawable) return
            drawable.setDrawable(index, MarkerDrawable(layer, minWidth) { markerState() })
            widget.invalidate()
            return
        }
        widget.progressDrawable = MarkerDrawable(drawable, minWidth) { markerState() }
        widget.invalidate()
    }

    private fun hasMarkerLayer(layer: LayerDrawable): Boolean =
        (0 until layer.numberOfLayers).any { layer.getDrawable(it) is MarkerDrawable }

    private fun markerState(): Pair<Long, List<Marker>>? {
        val current = session ?: return null
        val duration = current.durationMs
        if (duration <= 0L) return null
        val source = current.segments
        val now = SystemClock.elapsedRealtime()
        if (duration == markerDuration && source === markerSource && now - markerAt < MARKER_CACHE_MS) {
            return markerResult
        }
        val markers = ArrayList<Marker>(source.size)
        for (segment in source) {
            if (Prefs.modeOf(segment.category) == Prefs.MODE_DISABLED || isTooShort(segment)) continue
            markers += Marker(segment.startMs, segment.endMs, Prefs.colorOf(segment.category))
        }
        markerDuration = duration
        markerSource = source
        markerAt = now
        markerResult = if (markers.isEmpty()) null else duration to markers
        return markerResult
    }

    /** Paints the coloured segment ranges into the host progress drawable. */
    class MarkerDrawable(
        private val base: Drawable,
        private val minWidth: Float,
        private val provider: () -> Pair<Long, List<Marker>>?,
    ) : Drawable(), Drawable.Callback {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = android.graphics.RectF()

        init {
            base.callback = this
        }

        override fun draw(canvas: Canvas) {
            base.draw(canvas)
            val (duration, markers) = provider() ?: return
            if (duration <= 0L || markers.isEmpty()) return
            val bounds = bounds
            if (bounds.width() <= 0 || bounds.height() <= 0) return
            val save = canvas.save()
            canvas.clipRect(bounds)
            val radius = bounds.height() / 2f
            val width = bounds.width().toFloat()
            for (marker in markers) {
                val startRatio = (marker.startMs.toFloat() / duration).coerceIn(0f, 1f)
                val endRatio = (marker.endMs.toFloat() / duration).coerceIn(0f, 1f)
                if (endRatio <= 0f || startRatio >= 1f) continue
                val rawStart = bounds.left + startRatio * width
                val rawEnd = bounds.left + endRatio * width
                var left = rawStart.coerceIn(bounds.left.toFloat(), bounds.right.toFloat())
                var right = rawEnd.coerceIn(bounds.left.toFloat(), bounds.right.toFloat())
                if (right - left < minWidth) {
                    left = (right - minWidth).coerceAtLeast(bounds.left.toFloat())
                    right = (left + minWidth).coerceAtMost(bounds.right.toFloat())
                }
                if (right <= left) continue
                rect.set(left, bounds.top.toFloat(), right, bounds.bottom.toFloat())
                paint.color = marker.color
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
            canvas.restoreToCount(save)
        }

        override fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
            super.setBounds(left, top, right, bottom)
            base.setBounds(left, top, right, bottom)
        }

        override fun setBounds(bounds: android.graphics.Rect) {
            super.setBounds(bounds)
            base.bounds = bounds
        }

        override fun setAlpha(alpha: Int) {
            base.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            base.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = base.opacity

        override fun getIntrinsicWidth(): Int = base.intrinsicWidth

        override fun getIntrinsicHeight(): Int = base.intrinsicHeight

        override fun isStateful(): Boolean = base.isStateful

        override fun onStateChange(state: IntArray): Boolean = base.setState(state)

        override fun onLevelChange(level: Int): Boolean = base.setLevel(level)

        override fun onLayoutDirectionChanged(layoutDirection: Int): Boolean =
            base.setLayoutDirection(layoutDirection)

        override fun invalidateDrawable(who: Drawable) {
            invalidateSelf()
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
            scheduleSelf(what, `when`)
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            unscheduleSelf(what)
        }
    }

    @Suppress("unused")
    private fun unused() = PixelFormat.TRANSLUCENT
}
