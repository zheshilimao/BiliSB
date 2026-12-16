package com.bilisponsor.module.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.bilisponsor.module.core.Env
import com.bilisponsor.module.core.Prefs
import com.bilisponsor.module.core.Servers

/**
 * The 「服务器地址」 page.
 *
 * Modelled on BiliRoamingX's CDN page: the node list comes from the published
 * catalogue, every node is timed at once, and the fastest mirrors are
 * pre-ticked behind the default primary. The first ticked node is the primary
 * host; the others are standbys tried in order when it stops answering.
 */
class ServerPage(
    private val activity: Activity,
    private val onSaved: () -> Unit,
) {

    private val density = activity.resources.displayMetrics.density

    private fun dp(value: Int) = (value * density + 0.5f).toInt()

    private val nodes = ArrayList<Servers.Node>()

    /** Ticked hosts in tick order; the first one is the primary. */
    private val chosen = LinkedHashSet<String>()

    private lateinit var status: TextView

    private lateinit var listBox: LinearLayout

    private var dialog: AlertDialog? = null

    fun show() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(activity).apply {
            text = "正在获取服务器列表…"
            textSize = 12f
            setTextColor(dim())
            setPadding(dp(20), dp(2), dp(20), dp(10))
        }
        listBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        val scroll = ScrollView(activity).apply {
            addView(listBox)
            isFillViewport = false
            overScrollMode = ScrollView.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        root.addView(status)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(hint())
        root.addView(buttons())

        dialog = AlertDialog.Builder(activity)
            .setTitle("服务器地址")
            .setView(root)
            .create()
        decorate()
        loadCatalogue()
    }

    // ---- chrome -------------------------------------------------------------

    private fun hint(): TextView = TextView(activity).apply {
        text = "默认只用第一个勾选的节点；再勾选一个作为备用，主节点失败时才会用到。"
        textSize = 11f
        setTextColor(dim())
        setPadding(dp(20), dp(6), dp(20), 0)
    }

    private fun buttons(): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(dp(8), dp(2), dp(8), dp(8))
        addView(action("重新测速", dim()) { loadCatalogue() })
        addView(action("保存", ACCENT) { save() }, LinearLayout.LayoutParams(dp(72), dp(40)))
    }

    private fun action(label: String, color: Int, onClick: () -> Unit): TextView =
        TextView(activity).apply {
            text = label
            textSize = 15f
            setTextColor(color)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isClickable = true
            setOnClickListener { onClick() }
        }

    /** Same rounded, slightly narrower card as the other dialogs of this page. */
    private fun decorate() {
        val panel = dialog ?: return
        val window = panel.window ?: return
        val shape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(panelColor(panel.context, window))
        }
        val inset = dp(6)
        window.setBackgroundDrawable(InsetDrawable(shape, inset, inset, inset, inset))
        // The node list is built and measured in the same frame the dialog
        // appears, which makes the scale/fade transition stutter. The page is
        // opened deliberately, so it can simply pop in.
        //
        // `setWindowAnimations(0)` does not work: PhoneWindow.generateLayout()
        // treats 0 as "unset" and fills it back in from the theme
        // (R.styleable.Window_windowAnimationStyle). Point it at a framework
        // style that defines no windowEnter/windowExitAnimation instead, which
        // yields a null animation.
        window.setWindowAnimations(android.R.style.TextAppearance)
        panel.setOnShowListener {
            val metrics = activity.resources.displayMetrics
            window.setLayout(
                minOf(dp(320), (metrics.widthPixels * 0.90f).toInt()),
                minOf(dp(460), (metrics.heightPixels * 0.72f).toInt()),
            )
        }
        panel.show()
    }

    private fun panelColor(context: android.content.Context, window: android.view.Window): Int {
        val night = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        // 与设置页、排行榜弹窗统一：夜间固定同一种面板色。
        if (night) return 0xFF1E1E24.toInt()
        val background = window.decorView.background
        if (background is android.graphics.drawable.ColorDrawable) return background.color
        val attr = TypedValue()
        val resolved = context.theme.resolveAttribute(android.R.attr.colorBackground, attr, true)
        if (resolved && attr.type >= TypedValue.TYPE_FIRST_COLOR_INT &&
            attr.type <= TypedValue.TYPE_LAST_COLOR_INT
        ) {
            return attr.data
        }
        return 0xFFF6F7F8.toInt()
    }

    private fun onLightSurface(): Boolean {
        val attr = TypedValue()
        val resolved = activity.theme.resolveAttribute(android.R.attr.textColorPrimary, attr, true)
        val color = if (resolved) attr.data else 0xFF222222.toInt()
        val luma = (((color shr 16) and 0xFF) * 299 +
            ((color shr 8) and 0xFF) * 587 +
            (color and 0xFF) * 114) / 1000
        // Light text means a dark surface.
        return luma <= 140
    }

    private fun text(): Int = if (onLightSurface()) 0xFFF1F1F1.toInt() else 0xFF222222.toInt()

    private fun dim(): Int = if (onLightSurface()) 0xFF9AA0A6.toInt() else 0xFF8A8A8A.toInt()

    // ---- catalogue + probing ------------------------------------------------

    private fun loadCatalogue() {
        status.text = "正在获取服务器列表…"
        listBox.removeAllViews()
        io {
            val list = runCatching { Servers.catalog(force = true) }.getOrDefault(emptyList())
            ui {
                if (dialog?.isShowing != true) return@ui
                nodes.clear()
                nodes += list
                if (nodes.isEmpty()) {
                    status.text = "获取服务器列表失败，请检查网络"
                    return@ui
                }
                seed()
                renderRows()
                probeAll()
            }
        }
    }

    /** Keeps the saved selection, else the fastest node as primary. */
    private fun seed() {
        val known = nodes.map { it.url }.toSet()
        chosen.clear()
        chosen += Servers.selected().filter { it in known }
        if (chosen.isEmpty()) chosen += Prefs.DEFAULT_SERVER
    }

    /**
     * Probes the catalogue and settles the selection.
     *
     * Only nodes the user previously ticked are kept; nothing is added
     * automatically. Auto-ticking two standbys looked helpful but made every
     * video wait for the extra mirrors, and the mirrors are not synchronised,
     * so a slow one delayed the vote icon by seconds for no benefit.
     */
    private fun probeAll() {
        status.text = "正在测速…"
        io {
            Servers.probe(nodes)
            ui {
                if (dialog?.isShowing != true) return@ui
                settle()
                renderRows()
                val alive = nodes.count { it.alive }
                status.text = if (alive == 0) {
                    "所有节点均不可用，请检查网络"
                } else {
                    "已测速 $alive/${nodes.size} 个节点"
                }
            }
        }
    }

    /** Keeps the saved selection, else the default primary alone. */
    private fun settle() {
        val ranked = Servers.ranked(nodes)
        if (ranked.isEmpty()) return
        val known = ranked.map { it.url }.toSet()
        val kept = chosen.filter { it in known }
        chosen.clear()
        chosen += when {
            kept.isNotEmpty() -> kept
            Prefs.DEFAULT_SERVER in known -> listOf(Prefs.DEFAULT_SERVER)
            else -> listOf(ranked.first().url)
        }
    }

    // ---- rows ---------------------------------------------------------------

    private fun renderRows() {
        listBox.removeAllViews()
        for (node in Servers.ordered(nodes)) listBox.addView(createRow(node))
    }

    private fun createRow(node: Servers.Node): LinearLayout {
        val ticked = node.url in chosen
        val position = chosen.indexOf(node.url)
        val title = TextView(activity).apply {
            text = Servers.label(node)
            textSize = 14f
            setTextColor(text())
            typeface = Typeface.DEFAULT_BOLD
        }
        val detail = TextView(activity).apply {
            text = buildString {
                append(node.url)
                append("    ")
                append(node.latencyText)
                append(" · ")
                append(Servers.stateText(node))
                if (ticked) append(if (position == 0) "    · 主" else "    · 备用 $position")
            }
            textSize = 11f
            setTextColor(
                when {
                    !node.alive -> dim()
                    node.latency in 0..199 -> FAST
                    node.latency in 200..499 -> WARN
                    else -> dim()
                },
            )
        }
        val tick = TextView(activity).apply {
            text = if (ticked) "✓" else "○"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(if (ticked) ACCENT else dim())
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(10), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (ticked) (ACCENT and 0x00FFFFFF) or 0x22000000 else 0x00000000)
            }
            isClickable = true
            addView(
                LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(title)
                    addView(detail)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(tick, LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnClickListener { toggle(node) }
        }
    }

    private fun toggle(node: Servers.Node) {
        if (!node.alive) {
            Env.toast("该节点当前不可用")
            return
        }
        if (node.url in chosen) {
            chosen -= node.url
        } else {
            if (chosen.size >= Servers.MAX_SELECTED) {
                Env.toast("最多选择 ${Servers.MAX_SELECTED} 个节点")
                return
            }
            chosen += node.url
        }
        renderRows()
    }

    private fun save() {
        val selection = chosen.toList()
        if (selection.isEmpty()) {
            Env.toast("请至少选择一个节点")
            return
        }
        Servers.saveSelected(selection)
        Env.toast("已保存 ${selection.size} 个节点")
        dialog?.dismiss()
        onSaved()
    }

    private fun io(block: () -> Unit) {
        Thread(block).also { it.isDaemon = true }.start()
    }

    private fun ui(block: () -> Unit) = Env.main.post(block)

    private companion object {
        const val ACCENT = 0xFFFB7299.toInt()
        const val FAST = 0xFF2E9E4F.toInt()
        const val WARN = 0xFFE0A030.toInt()
    }
}
