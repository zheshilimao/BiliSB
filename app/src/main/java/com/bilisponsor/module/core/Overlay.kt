package com.bilisponsor.module.core

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * Everything this module draws on top of the player: the manual "跳过本段"
 * pill, the vote/create bar buttons, and the two cards they open.
 *
 * Colours, sizes, wording and text style are copied from BiliRoamingX
 * (`SponsorBlockPatch`), so the result is indistinguishable from the original.
 *
 * Positioning: the host player is not always a full-screen surface (the 9.22
 * portrait page puts it in the upper part of the detail activity), so every
 * injected view is anchored to the *seek bar's own window coordinates* inside
 * one full-window container, instead of being pinned to the window bottom.
 */
@SuppressLint("ViewConstructor")
object Overlay {

    private const val ACCENT = 0xFFFB7299.toInt()
    private const val DIM = 0xFFAAAAAA.toInt()
    private const val CHIP_IDLE = 0x33FFFFFF
    private const val CHIP_LOCKED = 0x4DFB7299
    private const val CARD_BG = 0xF0121212.toInt()
    private const val MAX_SCROLL_FRACTION = 0.46f

    /** 同一片段正在投票时忽略重复点击，免得两次请求互相回滚／刷掉状态。 */
    private val voting: MutableSet<String> =
        java.util.Collections.synchronizedSet(HashSet())

    /** Extra lift for the cards while the player is in fullscreen (landscape). */
    private const val FULLSCREEN_LIFT_DP = 28

    /** Extra push to the right in fullscreen, clear of the left edge/gesture area. */
    private const val FULLSCREEN_SHIFT_DP = 20

    private var hostRef: WeakReference<FrameLayout>? = null
    private var hostActivity: WeakReference<Activity>? = null

    private var pillRef: WeakReference<TextView>? = null
    private var pillSegment: SbApi.Segment? = null
    private var pillWidget: WeakReference<ProgressBar>? = null

    /**
     * Last rectangle the seek bar was actually laid out at.
     *
     * The seek bar lives *inside* the player's control bar, so `isShown` turns
     * false the moment that bar fades out — which is most of the time. The pill
     * was positioned only while the bar was visible, so it disappeared again as
     * soon as the bar faded, which read as "跳过本段 only appears when the menu
     * is open". Remembering the rectangle keeps it in place.
     */
    private var lastAnchor: Anchor? = null


    private var panelRef: WeakReference<View>? = null

    @Volatile
    private var lastWidget: WeakReference<ProgressBar>? = null

    // ---- lifecycle ---------------------------------------------------------

    /** Called on every progress tick for the seek bar that owns the screen. */
    fun update(widget: ProgressBar) {
        lastWidget = WeakReference(widget)
        BarInjector.bind(::showVotePanel, ::showCreateCard)
        updateTools(widget)
    }

    /** Segment list changed; re-evaluate the tools on the next frame. */
    fun refresh() {
        val widget: ProgressBar? = lastWidget?.get()
        if (widget == null) {
            BarInjector.refresh()
            return
        }
        Env.main.post {
            if (widget.isAttachedToWindow) updateTools(widget) else BarInjector.refresh()
        }
    }

    /**
     * `bindPlayerContainer` runs while the control bar is still being inflated,
     * i.e. before the first progress tick. Injecting here makes the icons part
     * of the bar's first fade-in instead of appearing a second later.
     */
    fun onWidgetBound(widget: ProgressBar) {
        lastWidget = WeakReference(widget)
        updateTools(widget)
    }

    fun hideAll() {
        pillRef?.get()?.visibility = View.GONE
        // The bar row is not hidden here: the create icon belongs to the player
        // for as long as a player exists, and the host already fades the whole
        // control bar out on its own. Hiding it here made both icons vanish and
        // come back one tick later.
        closePanel()
    }

    // ---- full-window host --------------------------------------------------

    /**
     * One transparent, non-touchable container per activity. Child views keep
     * their own clickable flags, so touches outside them fall through to the
     * player exactly as before.
     */
    private fun hostFor(activity: Activity): FrameLayout? {
        hostRef?.get()?.let { if (hostActivity?.get() === activity) return it }
        hostRef?.get()?.let { old -> (old.parent as? ViewGroup)?.removeView(old) }
        val decor = activity.window?.decorView as? ViewGroup ?: return null
        val host = FrameLayout(activity).apply {
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        decor.addView(host)
        hostRef = WeakReference(host)
        hostActivity = WeakReference(activity)
        return host
    }

    /** Puts a view at exact window coordinates inside the host container. */
    private fun place(view: View, x: Int, y: Int, width: Int, height: Int) {
        val host = hostRef?.get() ?: return
        if (view.parent !== host) {
            (view.parent as? ViewGroup)?.removeView(view)
            host.addView(view)
        }
        val params = FrameLayout.LayoutParams(width, height)
        params.leftMargin = x
        params.topMargin = y
        view.layoutParams = params
    }

    /** Position and size of the seek bar, expressed inside the host. */
    private class Anchor(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val orientation: Int,
    )

    /**
     * Where the seek bar currently is, or — while the control bar is faded out —
     * where it was the last time it was visible.
     *
     * A faded-out bar is still attached and laid out, but bilibili may also slide
     * it away, so its live coordinates are only trusted while it is actually on
     * screen. When the bar was never seen on screen at all (jumping straight
     * into fullscreen from a collapsed player, switching to the mini window, the
     * first second after the page opens) the remembered rectangle is empty too,
     * and [fallbackAnchor] is used instead so the pill still has a sane place.
     */
    private fun anchorOf(widget: ProgressBar): Anchor? {
        val host = hostRef?.get() ?: return null
        if (!widget.isAttachedToWindow) return null
        val orientation = widget.resources.configuration.orientation
        if (widget.width <= 0 || widget.height <= 0) return fallbackAnchor(widget, orientation)

        if (widget.isShown) {
            val location = IntArray(2)
            widget.getLocationInWindow(location)
            val hostLocation = IntArray(2)
            host.getLocationInWindow(hostLocation)
            val anchor = Anchor(
                x = location[0] - hostLocation[0],
                y = location[1] - hostLocation[1],
                width = widget.width,
                height = widget.height,
                orientation = orientation,
            )
            lastAnchor = anchor
            return anchor
        }

        val cached = lastAnchor
        if (cached != null && cached.orientation == orientation) return cached
        lastAnchor = null
        return fallbackAnchor(widget, orientation)
    }

    /**
     * Where the bar would be if it were visible: a full-width strip inside the
     * player surface, a little above its bottom edge.
     *
     * Only the *horizontal* geometry is taken from the player surface, because
     * the pill is centred on the bar and the bar always spans the player width.
     * The height is the one the seek bar reports, which stays valid while the bar
     * is only faded. If even the player surface is unknown, the whole window is
     * used, which puts the pill near the bottom of the screen.
     */
    private fun fallbackAnchor(widget: ProgressBar, orientation: Int): Anchor? {
        val host = hostRef?.get() ?: return null
        val context = widget.context
        val window = host.resources.displayMetrics
        val barHeight = widget.height.takeIf { it > 0 } ?: context.dp(4)
        val surface = playerSurface(widget, host)
        val left = surface?.left ?: context.dp(16)
        val right = surface?.right ?: (window.widthPixels - context.dp(16))
        val bottom = surface?.bottom ?: window.heightPixels
        // The pill is drawn `gap` above the bar (see [updateManualButton]); this
        // describes the bar itself, so the usual lift still applies.
        val y = (bottom - context.dp(40)).coerceIn(
            0,
            (window.heightPixels - barHeight).coerceAtLeast(0),
        )
        return Anchor(
            x = left,
            y = y,
            width = (right - left).coerceAtLeast(context.dp(80)),
            height = barHeight,
            orientation = orientation,
        )
    }

    /** A rectangle in host coordinates. */
    private class Surface(val left: Int, val right: Int, val bottom: Int)

    /**
     * The player surface the widget belongs to, in host space.
     *
     * Walked by hand rather than read from a known id: the portrait page wraps
     * its player in a scrolling card, so the first ancestor that spans most of
     * the window is the surface, while the ones above it are page containers.
     */
    private fun playerSurface(widget: ProgressBar, host: FrameLayout): Surface? {
        var node: View? = widget
        var guard = 0
        while (node != null && guard < 8) {
            if (node !== widget && node.width > 0 && node.height > 0 &&
                node.width >= host.width * 0.6f && node.height >= host.height * 0.2f
            ) {
                val location = IntArray(2)
                node.getLocationInWindow(location)
                val hostLocation = IntArray(2)
                host.getLocationInWindow(hostLocation)
                val left = location[0] - hostLocation[0]
                return Surface(left, left + node.width, location[1] - hostLocation[1] + node.height)
            }
            node = node.parent as? View
            guard++
        }
        return null
    }

    // ---- manual skip pill ---------------------------------------------------

    /** Shows/hides the pill; only the bar of the on-screen player may drive it. */
    fun updateManualButton(widget: ProgressBar, segment: SbApi.Segment?) {
        val activity = Reflect.findActivity(widget.context) ?: return
        if (segment == null) {
            pillRef?.get()?.visibility = View.GONE
            return
        }
        hostFor(activity) ?: return
        var pill = pillRef?.get()
        if (pill == null || (pill.parent as? ViewGroup) !== hostRef?.get()) {
            (pill?.parent as? ViewGroup)?.removeView(pill)
            pill = createPill(activity)
            pillRef = WeakReference(pill)
        }
        pillWidget = WeakReference(widget)
        pillSegment = segment
        val anchor = anchorOf(widget) ?: run {
            pill.visibility = View.GONE
            return
        }
        pill.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val width = pill.measuredWidth
        val height = pill.measuredHeight
        val gap = activity.dp(10)
        place(
            view = pill,
            x = anchor.x + (anchor.width - width) / 2,
            y = (anchor.y - height - gap).coerceAtLeast(0),
            width = width,
            height = height,
        )
        pill.visibility = View.VISIBLE
    }

    private fun createPill(context: Context): TextView = TextView(context).apply {
        text = "跳过本段"
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
        includeFontPadding = false
        background = GradientDrawable().apply {
            cornerRadius = context.dp(14).toFloat()
            setColor(0x99000000.toInt())
        }
        setCompoundDrawablesRelativeWithIntrinsicBounds(
            Icons.SkipIconDrawable(context.dp(13)),
            null,
            null,
            null,
        )
        compoundDrawablePadding = context.dp(4)
        isClickable = true
        setOnClickListener { view ->
            val target = pillSegment ?: return@setOnClickListener
            Engine.dismissManual(target)
            Engine.skipManually(target)
            view.visibility = View.GONE
        }
    }

    // ---- vote / create bar buttons -----------------------------------------

    private fun updateTools(widget: ProgressBar) {
        // The decor view's context is a ContextThemeWrapper, so unwrapping may
        // fail before the activity is attached; fall back to the top activity.
        val activity = Reflect.findActivity(widget.context) ?: Env.topActivity() ?: return
        val voteEnabled = Prefs.showVote()
        val createEnabled = Prefs.showCreate()
        if (!voteEnabled && !createEnabled) {
            BarInjector.remove(activity)
            return
        }
        // The icons live inside the host's own control bar (see BarInjector);
        // floating them over the window put them in the middle of the video on
        // the 9.22 portrait page.
        BarInjector.update(
            activity = activity,
            widget = widget,
            vote = voteEnabled,
            create = createEnabled,
        )
    }


    // ---- vote panel ---------------------------------------------------------

    private fun showVotePanel() {
        val widget = lastWidget?.get() ?: return
        val activity = Reflect.findActivity(widget.context) ?: return
        val segments = Engine.segments()
        if (segments.isEmpty()) {
            Env.toast("没有可投票的片段")
            return
        }
        closePanel()
        hostFor(activity) ?: return
        val metrics = activity.resources.displayMetrics
        val position = widget.progress.toLong().coerceAtLeast(0L)

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(12), activity.dp(12), activity.dp(16), activity.dp(10))
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = activity.dp(14).toFloat()
                setColor(CARD_BG)
            }
        }
        panel.addView(TextView(activity).apply {
            text = "为片段投票"
            textSize = 14f
            setTextColor(Color.WHITE)
            includeFontPadding = false
            setPadding(0, 0, 0, activity.dp(2))
        })

        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for (segment in segments) {
            val playing = position >= segment.startMs && position < segment.endMs
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, activity.dp(6), 0, activity.dp(6))
            }
            val top = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Prefs.colorOf(segment.category))
                }
            }, LinearLayout.LayoutParams(activity.dp(8), activity.dp(8)).apply {
                rightMargin = activity.dp(7)
            })
            top.addView(TextView(activity).apply {
                text = Prefs.categoryLabel(segment.category)
                textSize = 14f
                maxLines = 1
                maxWidth = activity.dp(112)
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(if (playing) ACCENT else Color.WHITE)
                includeFontPadding = false
            })
            val up = voteIcon(activity, Icons.PATH_THUMB_UP, "赞成票")
            val down = voteIcon(activity, Icons.PATH_THUMB_DOWN, "反对票")
            top.addView(up, LinearLayout.LayoutParams(activity.dp(28), activity.dp(28)).apply {
                marginStart = activity.dp(4)
            })
            top.addView(down, LinearLayout.LayoutParams(activity.dp(28), activity.dp(28)).apply {
                marginStart = activity.dp(2)
            })
            val score = TextView(activity).apply {
                textSize = 11f
                setTextColor(DIM)
                includeFontPadding = false
                setPadding(activity.dp(8), 0, 0, 0)
                // 票数永远是一行：卡片宽度是量出来的，窄了也不许把「12 票」折成两行。
                maxLines = 1
            }
            top.addView(score)
            row.addView(top)
            row.addView(TextView(activity).apply {
                text = "${clock(segment.startMs)} 至 ${clock(segment.endMs)}"
                textSize = 12f
                setTextColor(DIM)
                includeFontPadding = false
                setPadding(activity.dp(15), 0, 0, 0)
            })

            fun render() {
                val state = Engine.myVote(segment.uuid)
                (up.background as? GradientDrawable)?.setColor(
                    if (state == 1) ACCENT else CHIP_IDLE,
                )
                (down.background as? GradientDrawable)?.setColor(
                    if (state == -1) ACCENT else CHIP_IDLE,
                )
                score.text = "${Engine.scoreOf(segment)} 票"
            }
            up.setOnClickListener { castVote(segment) { render() } }
            down.setOnClickListener { downVote(segment) { render() } }
            render()
            list.addView(row)
        }

        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                val max = (metrics.heightPixels * MAX_SCROLL_FRACTION).toInt()
                if (measuredHeight > max) setMeasuredDimension(measuredWidth, max)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            addView(
                list,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        panel.addView(scroll)
        panel.addView(TextView(activity).apply {
            text = "关闭"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(DIM)
            setPadding(0, activity.dp(9), 0, activity.dp(3))
            includeFontPadding = false
            isClickable = true
            setOnClickListener { closePanel() }
        })

        // 卡片宽度按内容量：以前固定 272dp，行里的内容只占左边一小段，右侧
        // 留出一大块空白。先按最大可用宽度量一遍，再取实际宽度。
        val maxWidth = minOf(activity.dp(272), metrics.widthPixels - activity.dp(24))
        addCard(widget, panel, contentWidth(panel, maxWidth), liftDp = 26)
    }

    /** 按内容量一次卡片宽度，上限 [maxWidth]。 */
    private fun contentWidth(card: View, maxWidth: Int): Int {
        card.measure(
            View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        return card.measuredWidth.coerceIn(1, maxWidth)
    }

    private fun voteIcon(context: Context, path: String, label: String): ImageView =
        ImageView(context).apply {
            setImageDrawable(Icons.PathIconDrawable(context.dp(16), listOf(path to true)))
            scaleType = ImageView.ScaleType.CENTER
            setPadding(context.dp(6), context.dp(6), context.dp(6), context.dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(CHIP_IDLE)
            }
            contentDescription = label
            isClickable = true
        }

    private fun castVote(segment: SbApi.Segment, onChanged: () -> Unit) =
        vote(segment, 1, onChanged)

    private fun downVote(segment: SbApi.Segment, onChanged: () -> Unit) =
        vote(segment, 0, onChanged)

    /**
     * Sends one vote; choosing the same direction again removes it, matching
     * the server's type 20.
     *
     * ## 为什么投完还要回读票数
     *
     * SponsorBlock 的 `voteOnSponsorTime` 对**不计数**的投票也回 `200` + 空体：
     * 非 VIP 且没提交过同类片段时服务端把票静默丢掉（`ableToVote` 为 false）。
     * 只看 HTTP 成功就会骗自己「已投票」。所以投完再拉一次片段列表，票数没动就
     * 撤销本地状态并如实提示，动了才留下高亮。
     */
    private fun vote(segment: SbApi.Segment, type: Int, onChanged: () -> Unit) {
        if (!voting.add(segment.uuid)) return
        val previous = Engine.myVote(segment.uuid)
        // 本地状态是 1 / -1 / 0，接口的 type 是 1（赞成）/ 0（反对）/ 20（取消）：
        // 两者对「反对」的写法不同，不能直接比较。以前用 `previous == type` 判断，
        // 没投过票时 previous 是 0，点反对就永远被当成「取消投票」。
        val target = if (type == 1) 1 else -1
        val cancel = previous == target
        val next = if (cancel) 20 else type
        val state = if (cancel) 0 else target
        val delta = state - previous
        val baseline = segment.votes
        Engine.setMyVote(segment.uuid, state)
        Engine.addVoteDelta(segment.uuid, delta)
        onChanged()
        Thread {
            val ok = runCatching { SbApi.vote(segment.uuid, next) }.getOrDefault(false)
            val serverVotes = if (ok) Engine.refreshVotes(segment.uuid) else null
            Env.main.post {
                when {
                    !ok -> {
                        Engine.setMyVote(segment.uuid, previous)
                        Engine.addVoteDelta(segment.uuid, -delta)
                        Env.toast("投票失败，请检查网络")
                    }
                    // 服务端收下了但没有改动票数：非 VIP 且没在同分类提交过片段时
                    // 服务端把票静默丢弃，这里如实说，而不是报「已投票」。
                    serverVotes != null && next != 20 && serverVotes == baseline -> {
                        Engine.setMyVote(segment.uuid, previous)
                        Env.toast("服务端未记录投票（需先提交过片段）")
                    }
                    else -> Env.toast(if (next == 20) "已取消投票" else "已投票")
                }
                voting.remove(segment.uuid)
                onChanged()
            }
        }.also { it.isDaemon = true }.start()
    }

    // ---- create card --------------------------------------------------------

    private fun showCreateCard() {
        val widget = lastWidget?.get() ?: return
        val activity = Reflect.findActivity(widget.context) ?: return
        val duration = Engine.durationMs()
        if (duration <= 0L) {
            Env.toast("请等待视频加载完成")
            return
        }
        closePanel()
        hostFor(activity) ?: return
        val metrics = activity.resources.displayMetrics
        val step = Prefs.stepMs().toLong()

        // Both ends open at 00:00.000 and only change when the user pins them,
        // exactly like the original card.
        var start = 0L
        var end = 0L
        var category = "sponsor"
        var startFollow = false
        var endFollow = false

        fun clamp(value: Long): Long = when {
            value < 0L -> 0L
            duration > 0L && value > duration -> duration
            else -> value
        }

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(12), activity.dp(12), activity.dp(12), activity.dp(11))
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = activity.dp(12).toFloat()
                setColor(CARD_BG)
            }
        }
        panel.addView(TextView(activity).apply {
            text = "创建新片段"
            textSize = 14f
            setTextColor(Color.WHITE)
            includeFontPadding = false
            setPadding(0, 0, 0, activity.dp(6))
        })

        fun pill(text: String, color: Int, background: Int): TextView = TextView(activity).apply {
            this.text = text
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(color)
            setPadding(activity.dp(8), activity.dp(3), activity.dp(8), activity.dp(3))
            includeFontPadding = false
            this.background = GradientDrawable().apply {
                cornerRadius = activity.dp(11).toFloat()
                setColor(background)
            }
            isClickable = true
        }

        fun stepper(symbol: String, onClick: () -> Unit): TextView = TextView(activity).apply {
            text = symbol
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            includeFontPadding = false
            isClickable = true
            setOnClickListener { onClick() }
        }

        val startValue = TextView(activity).apply {
            textSize = 13.5f
            setTextColor(Color.WHITE)
            includeFontPadding = false
        }
        val endValue = TextView(activity).apply {
            textSize = 13.5f
            setTextColor(Color.WHITE)
            includeFontPadding = false
        }

        lateinit var startMark: TextView
        lateinit var endMark: TextView

        fun renderTime() {
            startValue.text = clock(start)
            endValue.text = clock(end)
            startValue.setTextColor(if (startFollow) ACCENT else Color.WHITE)
            endValue.setTextColor(if (endFollow) ACCENT else Color.WHITE)
            (startMark.background as? GradientDrawable)?.setColor(
                if (startFollow) CHIP_IDLE else CHIP_LOCKED,
            )
            (endMark.background as? GradientDrawable)?.setColor(
                if (endFollow) CHIP_IDLE else CHIP_LOCKED,
            )
        }

        startMark = pill("设为当前进度", Color.WHITE, CHIP_LOCKED).apply {
            textSize = 9.5f
            setPadding(activity.dp(6), activity.dp(2), activity.dp(6), activity.dp(2))
            setOnClickListener {
                startFollow = false
                start = clamp(Engine.currentPositionMs())
                if (end <= start) end = clamp(start + step)
                renderTime()
            }
        }
        endMark = pill("设为当前进度", Color.WHITE, CHIP_LOCKED).apply {
            textSize = 9.5f
            setPadding(activity.dp(6), activity.dp(2), activity.dp(6), activity.dp(2))
            setOnClickListener {
                endFollow = false
                end = clamp(maxOf(Engine.currentPositionMs(), start + step))
                renderTime()
            }
        }

        fun edit(startSide: Boolean, delta: Long) {
            if (startSide) {
                startFollow = false
                start = clamp(start + delta)
                if (end <= start) end = clamp(start + step)
            } else {
                endFollow = false
                end = clamp(end + delta)
                if (end <= start) end = clamp(start + step)
            }
            renderTime()
        }

        fun timeRow(label: String, valueView: TextView, mark: TextView, minus: () -> Unit, plus: () -> Unit): LinearLayout =
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, activity.dp(4), 0, activity.dp(4))
                addView(TextView(activity).apply {
                    text = label
                    textSize = 11f
                    setTextColor(DIM)
                    includeFontPadding = false
                    width = activity.dp(26)
                })
                addView(
                    valueView,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(
                    mark,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { rightMargin = activity.dp(2) },
                )
                addView(stepper("−", minus), LinearLayout.LayoutParams(activity.dp(24), activity.dp(24)))
                addView(stepper("+", plus), LinearLayout.LayoutParams(activity.dp(24), activity.dp(24)))
            }

        panel.addView(
            timeRow("开始", startValue, startMark, { edit(true, -step) }, { edit(true, step) }),
        )
        panel.addView(
            timeRow("结束", endValue, endMark, { edit(false, -step) }, { edit(false, step) }),
        )

        val chipViews = ArrayList<TextView>()
        fun renderChips() {
            chipViews.forEachIndexed { index, chip ->
                val active = Prefs.CATEGORIES[index] == category
                chip.setTextColor(if (active) Color.WHITE else DIM)
                (chip.background as? GradientDrawable)?.setColor(if (active) ACCENT else CHIP_IDLE)
            }
        }
        val chipsRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        for (key in Prefs.CATEGORIES) {
            val chip = pill(Prefs.categoryLabel(key), DIM, CHIP_IDLE).apply {
                textSize = 10.5f
                setPadding(activity.dp(7), activity.dp(2), activity.dp(7), activity.dp(2))
                setOnClickListener {
                    category = key
                    renderChips()
                }
            }
            chipViews += chip
            chipsRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { rightMargin = activity.dp(5) })
        }
        renderChips()
        panel.addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = activity.dp(9) })

        fun actionButton(text: String, color: Int, background: Int): TextView =
            TextView(activity).apply {
                this.text = text
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(color)
                setPadding(activity.dp(13), activity.dp(6), activity.dp(13), activity.dp(6))
                includeFontPadding = false
                this.background = GradientDrawable().apply {
                    cornerRadius = activity.dp(13).toFloat()
                    setColor(background)
                }
                isClickable = true
            }

        val cancel = actionButton("取消", DIM, 0x22FFFFFF)
        cancel.setOnClickListener { closePanel() }
        val submit = actionButton("提交", Color.WHITE, ACCENT)
        submit.setOnClickListener {
            val overlap = Engine.segments().firstOrNull { it.startMs < end && it.endMs > start }
            when {
                end <= start -> Env.toast("结束时间必须晚于开始时间")
                overlap != null -> Env.toast(
                    "该时间段与已有片段重叠（${clock(overlap.startMs)}-${clock(overlap.endMs)}）",
                )
                else -> submit(category, start, end) { ok ->
                    if (ok) {
                        Env.toast("片段已提交")
                        closePanel()
                        Engine.reloadSegments()
                    } else {
                        Env.toast("提交失败，请稍后重试")
                    }
                }
            }
        }
        panel.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, activity.dp(10), 0, 0)
            addView(cancel, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { rightMargin = activity.dp(6) })
            addView(submit)
        })

        renderTime()

        val width = minOf(activity.dp(262), metrics.widthPixels - activity.dp(20))
        addCard(widget, panel, width, liftDp = 26)
    }

    private fun submit(category: String, startMs: Long, endMs: Long, callback: (Boolean) -> Unit) {
        val bvid = Engine.bvid()
        val cid = Engine.cid()
        if (bvid.isEmpty() || cid <= 0L) {
            callback(false)
            return
        }
        val duration = Engine.durationMs()
        Thread {
            val ok = runCatching {
                SbApi.submit(bvid, cid, startMs, endMs, category, duration)
            }.getOrDefault(false)
            Env.main.post { callback(ok) }
        }.also { it.isDaemon = true }.start()
    }

    // ---- card plumbing -----------------------------------------------------

    /**
     * Adds a card just above the seek bar of the player that opened it, so it
     * can never cover the progress bar or the bottom controls.
     */
    private fun addCard(widget: ProgressBar, card: View, widthPx: Int, liftDp: Int = 0) {
        val host = hostRef?.get() ?: return
        if (host.indexOfChild(card) >= 0) host.removeView(card)
        host.addView(card)
        panelRef = WeakReference(card)
        measureAndPlace(widget, card, widthPx, liftDp)
    }

    /**
     * Re-measures the panel and pins it above the seek bar. Called once now and
     * again whenever the bar moves (rotation, expanding the player).
     */
    private fun measureAndPlace(widget: ProgressBar, card: View, widthPx: Int, liftDp: Int) {
        if (card.parent == null) return
        card.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val height = card.measuredHeight
        val anchor = anchorOf(widget) ?: return
        val context = card.context
        // Fullscreen (landscape player) has far less room above the bar, so the
        // card is lifted a bit more there to stay clear of the video edge and
        // the officially drawn controls.
        val fullscreen = context.resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        val extra = if (fullscreen) context.dp(FULLSCREEN_LIFT_DP) else 0
        val shift = if (fullscreen) context.dp(FULLSCREEN_SHIFT_DP) else 0
        val y = (anchor.y - height - context.dp(8 + liftDp) - extra).coerceAtLeast(0)
        place(card, context.dp(16) + shift, y, widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun closePanel() {
        val view = panelRef?.get() ?: return
        (view.parent as? ViewGroup)?.removeView(view)
        panelRef = null
    }

    // ---- helpers ------------------------------------------------------------

    /** `mm:ss.mmm`, the clock format the original cards use. */
    private fun clock(ms: Long): String {
        val value = ms.coerceAtLeast(0L)
        val total = value / 1000
        return "%02d:%02d.%03d".format(total / 60, total % 60, (value % 1000).toInt())
    }
}
