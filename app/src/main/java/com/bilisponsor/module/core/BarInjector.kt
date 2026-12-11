package com.bilisponsor.module.core

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.LinearLayout
import java.lang.ref.WeakReference

/**
 * Places the create/vote icons inside the player's own control bar, the way
 * BiliRoamingX 1.26.4 does.
 *
 * Floating the buttons over the window root put them in the middle of the video
 * on the 9.22 portrait page, because that page's player is only a small surface
 * in the upper part of the activity. Inserting them into a host container hands
 * positioning, fading and hiding to the player: they slide in and out with the
 * official icons and are laid out on the official baseline.
 *
 * Containers, in the order BRX tries them:
 *  - `actions_container_right`: the right action column of the landscape player,
 *  - `top_end_widget_group`: the top-right group (landscape / portrait full), and
 *  - the portrait fullscreen title row (`vertical_fullscreen_title`).
 *
 * The row is a [ControlWidgetRow], i.e. it implements the host's
 * `IControlWidget`, so the cast the player performs when it rebuilds the
 * container succeeds instead of killing the process.
 *
 * Visibility:
 *  - create: on every video, as soon as a player exists,
 *  - vote: only once the current video actually has segments.
 *
 * Order is always `[vote][create]`, the order BiliRoamingX uses. The row is
 * sized to the visible cells, so a video without segments shows the create icon
 * alone in the first slot instead of leaving a hole next to it.
 */
object BarInjector {

    private const val ID_ACTIONS_RIGHT = "actions_container_right"
    private const val ID_TOP_END_GROUP = "top_end_widget_group"
    private const val ID_TITLE = "vertical_fullscreen_title"
    private const val ID_SHARE = "player_widget_share"

    private const val TAG_ROW = "bilisponsor_bar_row"

    /** At most one re-apply per layout pass, and not more often than this. */
    private const val APPLY_THROTTLE_MS = 40L

    private var lastRow: WeakReference<ControlWidgetRow>? = null

    private val watched = HashSet<ViewGroup>()

    private var activityRef: WeakReference<Activity>? = null

    private var voteEnabled = false
    private var createEnabled = false

    private var onVote: (() -> Unit)? = null
    private var onCreate: (() -> Unit)? = null

    private var decorRef: WeakReference<View>? = null

    /** The seek bar the current icons belong to. */
    private var widgetRef: WeakReference<android.widget.ProgressBar>? = null

    @Volatile
    private var lastApplyAt = 0L

    private val layoutWatcher = ViewTreeObserver.OnGlobalLayoutListener { applyCached() }

    fun bind(onVote: () -> Unit, onCreate: () -> Unit) {
        this.onVote = onVote
        this.onCreate = onCreate
    }

    /**
     * Snapshot of the current state. Called from the progress callback *and*
     * from the container bind, so the icons are already there when the control
     * bar fades in instead of one progress tick later.
     */
    fun update(activity: Activity, widget: android.widget.ProgressBar?, vote: Boolean, create: Boolean) {
        activityRef = WeakReference(activity)
        if (widget != null) widgetRef = WeakReference(widget)
        voteEnabled = vote
        createEnabled = create
        if (!vote && !create) {
            remove(activity)
            return
        }
        applyCached()
        watchLayout(activity)
    }

    /** Re-attaches the row without waiting for the next progress tick. */
    fun refresh() {
        voteEnabled = Prefs.showVote()
        createEnabled = Prefs.showCreate()
        applyCached()
    }

    /** Master switch off: detach the row and stop watching the window. */
    fun release() {
        val activity = activityRef?.get()
        if (activity != null) remove(activity)
        removeLayoutWatcher()
        lastRow = null
        watched.clear()
    }

    fun hide() {
        lastRow?.get()?.visibility = View.GONE
    }

    fun remove(activity: Activity) {
        for (host in hostsOf(activity)) {
            host.findViewWithTag<View>(TAG_ROW)?.let { host.removeView(it) }
        }
        lastRow = null
        shareRowOf(activity)?.findViewById<View>(resId(activity, ID_SHARE))?.visibility =
            View.VISIBLE
    }

    // ---- state ---------------------------------------------------------------

    private fun applyCached() {
        val activity = activityRef?.get() ?: return
        if (!createEnabled && !voteEnabled) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastApplyAt < APPLY_THROTTLE_MS) return
        lastApplyAt = now
        applyTo(activity)
    }

    private fun applyTo(activity: Activity) {
        // A play-next swap is only visible in the player's media item, and the
        // 1 Hz progress callback is too slow: re-read it here so a re-inflated
        // bar cannot inherit the previous video's vote icon.
        Engine.revalidate(activity)
        val createVisible = createEnabled
        // The vote cell follows the bar it sits above, not a snapshot: the same
        // row is reused across videos, and a stale answer kept the previous
        // video's icon on the new one.
        val widget = Engine.widgetOfActivity(activity) ?: widgetRef?.get()
        val voteVisible = voteEnabled && Engine.segmentsFor(widget).isNotEmpty()

        val actions = container(activity, ID_ACTIONS_RIGHT)
        if (actions != null) apply(actions, 0, createVisible, voteVisible)

        val topEnd = container(activity, ID_TOP_END_GROUP)
        if (topEnd != null) apply(topEnd, 0, createVisible, voteVisible)

        val titleRow = titleRow(activity)
        if (titleRow != null) {
            apply(titleRow, 1, createVisible, voteVisible)
            // The share icon steps aside while our icons are up, exactly like
            // the original module, so the title still has room.
            titleRow.findViewById<View>(resId(activity, ID_SHARE))?.visibility =
                if (createVisible || voteVisible) View.GONE else View.VISIBLE
        }
    }

    // ---- containers ---------------------------------------------------------

    private fun resId(context: Context, name: String): Int = runCatching {
        context.resources.getIdentifier(name, "id", context.packageName)
    }.getOrDefault(0)

    private fun container(activity: Activity, name: String): LinearLayout? {
        val id = resId(activity, name)
        if (id == 0) return null
        return activity.findViewById<View>(id) as? LinearLayout
    }

    private fun titleRow(activity: Activity): LinearLayout? {
        val id = resId(activity, ID_TITLE)
        if (id == 0) return null
        return activity.findViewById<View>(id)?.parent as? LinearLayout
    }

    private fun shareRowOf(activity: Activity): LinearLayout? = titleRow(activity)

    private fun hostsOf(activity: Activity): List<LinearLayout> = listOfNotNull(
        container(activity, ID_ACTIONS_RIGHT),
        container(activity, ID_TOP_END_GROUP),
        titleRow(activity),
    )

    // ---- row ----------------------------------------------------------------

    private fun apply(
        host: LinearLayout,
        index: Int,
        createVisible: Boolean,
        voteVisible: Boolean,
    ) {
        val row = ensureRow(host, index)
        val shown = createVisible || voteVisible
        row.visibility = if (shown) View.VISIBLE else View.GONE
        // `[vote][create]`, the order BiliRoamingX uses: the create icon is
        // always to the right of the vote icon.
        //
        // The row is sized to the visible cells instead of a fixed 80dp. A fixed
        // width with a GONE vote left the create icon alone in the vote slot
        // plus an empty cell on the right, which looked like the two icons had
        // swapped places.
        row.getChildAt(0)?.visibility = if (voteVisible) View.VISIBLE else View.GONE
        row.getChildAt(1)?.visibility = if (createVisible) View.VISIBLE else View.GONE
        val cells = (if (voteVisible) 1 else 0) + (if (createVisible) 1 else 0)
        val width = host.context.dp(40) * cells
        val params = row.layoutParams as? LinearLayout.LayoutParams
        if (params != null && params.width != width) {
            params.width = width
            row.layoutParams = params
        }
        watch(host)
    }

    /**
     * The host hides the whole bar (and sometimes the row) on its own schedule.
     * A GONE row is never laid out, so watching the row itself misses the moment
     * the bar comes back; watch the host container and restore the row as soon
     * as it is shown again.
     */
    private fun watch(host: LinearLayout) {
        if (!watched.add(host)) return
        host.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (!view.isShown) return@addOnLayoutChangeListener
            val row = view.findViewWithTag<View>(TAG_ROW) ?: return@addOnLayoutChangeListener
            if (row.visibility != View.VISIBLE) {
                row.visibility = View.VISIBLE
                view.post { lastRow?.get()?.visibility = View.VISIBLE }
            }
        }
    }

    /**
     * The bar is inflated once per player start; the container may not exist
     * yet when the first icon request arrives, so keep looking on every layout
     * pass until it does.
     */
    private fun watchLayout(activity: Activity) {
        val decor = runCatching { activity.window?.decorView }.getOrNull() ?: return
        if (decorRef?.get() === decor) return
        removeLayoutWatcher()
        decorRef = WeakReference(decor)
        runCatching { decor.viewTreeObserver.addOnGlobalLayoutListener(layoutWatcher) }
    }

    private fun removeLayoutWatcher() {
        val decor = decorRef?.get() ?: return
        val observer = decor.viewTreeObserver
        if (observer.isAlive) observer.removeOnGlobalLayoutListener(layoutWatcher)
        decorRef = null
    }

    private fun ensureRow(host: LinearLayout, index: Int): ControlWidgetRow {
        lastRow?.get()?.let { row ->
            if (row.parent === host) {
                val wanted = index.coerceAtMost(host.childCount - 1).coerceAtLeast(0)
                if (host.indexOfChild(row) != wanted) host.removeView(row)
            }
        }
        host.findViewWithTag<ControlWidgetRow>(TAG_ROW)?.let {
            if (it.parent === host) {
                lastRow = WeakReference(it)
                return it
            }
        }
        val row = createRow(host.context)
        host.addView(row, index.coerceAtMost(host.childCount), layoutParams(host))
        lastRow = WeakReference(row)
        return row
    }

    /**
     * The action column lays its official widgets out as 40dp cells (the
     * "listen" and cast icons are 120px on a 3x device); the row therefore uses
     * two 40dp cells so the injected icons line up with the official ones
     * instead of being a size bigger.
     */
    private fun layoutParams(host: LinearLayout): LinearLayout.LayoutParams {
        val size = host.context.dp(80)
        return LinearLayout.LayoutParams(size, host.context.dp(40))
    }

    private fun createRow(context: Context): ControlWidgetRow {
        val icon = context.dp(22)
        val cell = context.dp(40)
        val row = ControlWidgetRow(context).apply {
            tag = TAG_ROW
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // The bar fades its icons in and out; a row that is part of the bar has
        // to follow that same alpha, so it is reset whenever the host changes it.
        row.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            view.alpha = 1f
        }
        val create = button(
            context,
            Icons.PathIconDrawable(
                icon,
                listOf(
                    Icons.PATH_SHIELD to false,
                    Icons.PATH_PLAY to true,
                ),
            ),
        ) { onCreate?.invoke() }.apply {
            contentDescription = "空降助手创建"
        }
        val vote = button(
            context,
            Icons.PathIconDrawable(icon, listOf(Icons.PATH_THUMB_UP to true)),
        ) { onVote?.invoke() }.apply {
            contentDescription = "空降助手投票"
        }
        // Vote first, create second: the order BiliRoamingX uses, so the icons
        // match the official module when both are visible.
        row.addView(vote, LinearLayout.LayoutParams(cell, cell))
        row.addView(create, LinearLayout.LayoutParams(cell, cell))
        return row
    }

    private fun button(
        context: Context,
        drawable: android.graphics.drawable.Drawable,
        onClick: () -> Unit,
    ): ImageView = ImageView(context).apply {
        setImageDrawable(drawable)
        scaleType = ImageView.ScaleType.CENTER
        isClickable = true
        val attr = android.util.TypedValue()
        context.theme.resolveAttribute(
            android.R.attr.selectableItemBackgroundBorderless,
            attr,
            true,
        )
        if (attr.resourceId != 0) setBackgroundResource(attr.resourceId)
        setOnClickListener { onClick() }
    }
}
