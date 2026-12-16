package com.bilisponsor.module.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import com.bilisponsor.module.core.Engine
import com.bilisponsor.module.core.Env
import com.bilisponsor.module.core.Prefs
import com.bilisponsor.module.core.SbApi
import com.bilisponsor.module.core.Servers

/**
 * The "空降助手" settings page, rebuilt to look like BiliRoamingX's original:
 * native preference rows grouped under the host's own category headers.
 */
class SbHomeFragment : PreferenceFragmentCompat() {

    private val modes = ArrayList<Pair<Preference, String>>()

    private var previousTitle: CharSequence? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = context ?: return
        val screen = PreferenceScreen(context, null as android.util.AttributeSet?)
        setPreferenceScreen(screen)
        // The host's `addPreference` needs an attached manager; the framework
        // attaches the screen only later, in `bindPreferences`.
        PrefUi.attach(screen, PrefUi.managerOf(this))
        buildScreen(context, screen)
    }

    override fun onResume() {
        super.onResume()
        applyTitle()
        renderAll()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // bilibili's preference list draws a scrollbar while it scrolls; the
        // module page hides it, matching the borderless rows of the page.
        PrefUi.hideListScrollbar(view)
    }

    override fun onDestroyView() {
        modes.clear()
        super.onDestroyView()
    }

    override fun onDestroy() {
        restoreTitle()
        super.onDestroy()
    }

    /** The host keeps its own toolbar while our page is pushed on top. */
    private fun applyTitle() {
        val activity = activity ?: return
        if (previousTitle == null) previousTitle = activity.title
        runCatching { activity.title = TITLE }
        runCatching {
            val actionBar = (activity as? androidx.appcompat.app.AppCompatActivity)?.supportActionBar
            actionBar?.title = TITLE
        }
    }

    private fun restoreTitle() {
        val activity = activity ?: return
        val title = previousTitle ?: return
        previousTitle = null
        runCatching { activity.title = title }
        runCatching {
            val actionBar = (activity as? androidx.appcompat.app.AppCompatActivity)?.supportActionBar
            actionBar?.title = title
        }
    }

    private fun category(context: Context, screen: PreferenceGroup, title: String, order: Int) {
        val category = PreferenceCategory(context).apply {
            key = "sb_cat_$order"
            this.title = title
            this.order = order
            layoutId(context, "bili_app_layout_preference_category_title")?.let(::setLayoutResource)
        }
        screen.addPreference(category)
    }

    private fun layoutId(context: Context, name: String): Int? {
        val id = context.resources.getIdentifier(name, "layout", context.packageName)
        return if (id != 0) id else null
    }

    private companion object {
        private const val TITLE = "空降助手"

        /** Tag of the pushed 模块信息 page, so it is only added once. */
        private const val TAG_ABOUT = "sb_about_page"
    }

    private fun buildScreen(context: Context, screen: PreferenceScreen) {
        // 常规
        category(context, screen, "常规", 10)
        screen.addPreference(switchRow(context, screen, Prefs.KEY_ENABLED, "启用空降助手",
            "使用社区数据跳过视频中的赞助广告、片头片尾等片段", true, 11))
        screen.addPreference(row(context, screen, "sb_server", "服务器地址",
            hostSummary(), 12) { openServerPage() })
        screen.addPreference(row(context, screen, Prefs.KEY_CUSTOM_SERVER, "自定义服务器",
            customServerSummary(), 13) { showCustomServerDialog() })

        // 行为
        category(context, screen, "行为", 20)
        screen.addPreference(switchRow(context, screen, Prefs.KEY_AUTO_LIKE, "跳过片段时自动点赞",
            "自动跳过一个片段时，自动给该视频点赞", true, 21))
        screen.addPreference(switchRow(context, screen, Prefs.KEY_AUTO_SKIP_NOTICE, "自动跳过时提示",
            "自动跳过一个片段时在播放器内提示", false, 22))
        screen.addPreference(row(context, screen, "sb_min_duration", "最短片段时长", "", 23) {
            showNumberDialog(
                title = "最短片段时长",
                hint = "0",
                description = "单位：秒，留空或 0 表示不限制",
                current = Prefs.minDurationSec().toString(),
                numeric = true,
                reset = "0",
            ) { value ->
                val parsed = value.toIntOrNull()
                if (parsed == null || parsed < 0) {
                    Env.toast("请输入不小于 0 的整数（秒）")
                    false
                } else {
                    Prefs.putInt(Prefs.KEY_MIN_DURATION, parsed)
                    true
                }
            }
        })

        // 片段类别
        category(context, screen, "片段类别", 30)
        var order = 31
        for (key in Prefs.CATEGORIES) {
            val pref = row(context, screen, "sb_mode_$key", Prefs.categoryLabel(key), "", order++) {
                showModeDialog(key)
            }
            screen.addPreference(pref)
            modes += pref to key
        }

        // 创建新段
        category(context, screen, "创建新段", 40)
        screen.addPreference(switchRow(context, screen, Prefs.KEY_SHOW_CREATE, "显示创建按钮",
            "在播放器控制栏显示「创建片段」按钮", false, 41))
        screen.addPreference(switchRow(context, screen, Prefs.KEY_SHOW_VOTE, "显示投票按钮",
            "在播放器控制栏显示投票按钮（可逐段投票）", false, 42))
        screen.addPreference(row(context, screen, Prefs.KEY_PRIVATE_ID, "私人用户 ID",
            "", 43) { showPrivateIdDialog() })
        screen.addPreference(row(context, screen, "sb_step_ms", "调整步进长度", "", 44) {
            showNumberDialog(
                title = "调整步进长度",
                hint = "100",
                description = "请输入 50 到 60000 之间的整数（毫秒）",
                current = Prefs.stepMs().toString(),
                numeric = true,
                reset = "100",
            ) { value ->
                val parsed = value.toIntOrNull()
                if (parsed == null || parsed < 50 || parsed > 60_000) {
                    Env.toast("请输入 50 到 60000 之间的整数（毫秒）")
                    false
                } else {
                    Prefs.putInt(Prefs.KEY_STEP_MS, parsed)
                    true
                }
            }
        })

        // 统计
        category(context, screen, "统计", 50)
        screen.addPreference(switchRow(context, screen, Prefs.KEY_TRACK_VIEWS, "启用跳过次数统计跟踪",
            "每次跳过片段时向服务器发送一条统计，让片段提交者知道帮助了多少人", false, 51))
        screen.addPreference(switchRow(context, screen, Prefs.KEY_SERVICE_TOAST, "服务不可用时 Toast 提示",
            "获取片段失败时提示服务器不可用", false, 52))
        screen.addPreference(row(context, screen, "sb_stat_created", "我创建的片段",
            "点我查看贡献统计", 53) { showCreatedStats() })
        screen.addPreference(row(context, screen, "sb_stat_leaderboard", "空降助手排行榜",
            "点我查看统计数据和贡献排行榜", 54) { showLeaderboard() })
        screen.addPreference(row(context, screen, "sb_stat_skipped", "已跳过片段", "", 55) {
            showLocalStats()
        })

        // 关于
        category(context, screen, "关于", 60)
        screen.addPreference(row(context, screen, "sb_about_info", "模块信息",
            "版本与鸣谢", 61) { openAboutPage() })
    }

    // ---- row builders -------------------------------------------------------

    private fun switchRow(
        context: Context,
        screen: PreferenceGroup,
        key: String,
        title: String,
        summary: String,
        default: Boolean,
        order: Int,
    ): SwitchPreferenceCompat {
        val pref = SwitchPreferenceCompat(context).apply {
            this.key = key
            this.title = title
            this.summary = summary
            this.order = order
            isPersistent = false
        }
        pref.isChecked = Prefs.bool(key, default)
        PrefUi.onChange(pref) { value ->
            val checked = value as? Boolean ?: pref.isChecked
            Prefs.putBoolean(key, checked)
            if (key == Prefs.KEY_ENABLED) {
                applyEnabledState(checked)
                if (!checked) Engine.release()
            }
            true
        }
        return pref
    }

    private fun row(
        context: Context,
        screen: PreferenceGroup,
        key: String,
        title: String,
        summary: String,
        order: Int,
        onClick: () -> Unit,
    ): Preference {
        val pref = Preference(context).apply {
            this.key = key
            this.title = title
            if (summary.isNotEmpty()) this.summary = summary
            this.order = order
            isPersistent = false
            isSelectable = true
        }
        PrefUi.onClick(pref, onClick)
        return pref
    }

    // ---- rendering ----------------------------------------------------------

    private fun renderAll() {
        val screen = preferenceScreen ?: return
        screen.findPreference<Preference>("sb_server")?.summary = hostSummary()
        screen.findPreference<Preference>(Prefs.KEY_CUSTOM_SERVER)?.summary = customServerSummary()

        screen.findPreference<Preference>("sb_min_duration")?.summary = run {
            val seconds = Prefs.minDurationSec()
            if (seconds <= 0) "不限制片段时长" else "忽略短于 $seconds 秒的片段"
        }

        screen.findPreference<Preference>(Prefs.KEY_PRIVATE_ID)?.summary = run {
            val id = Prefs.privateId()
            when {
                id.isBlank() -> "未设置（查看统计时自动生成）"
                id.length > 18 -> "${id.take(12)}…${id.takeLast(6)}"
                else -> id
            }
        }

        screen.findPreference<Preference>("sb_step_ms")?.summary = "单位：${Prefs.stepMs()} 毫秒"

        for ((pref, key) in modes) {
            val mode = Prefs.string(Prefs.modeKey(key), Prefs.defaultMode(key))
            val label = Prefs.modeLabel(mode)
            pref.summary = SpannableString("■ $label").apply {
                setSpan(
                    ForegroundColorSpan(Prefs.colorOf(key)),
                    0,
                    1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }

        screen.findPreference<Preference>("sb_stat_skipped")?.apply {
            title = "已跳过片段"
            summary = "共计 ${SbApi.formatDuration(Prefs.savedMs())}（${Prefs.skipCount()} 个）"
        }

        applyEnabledState(Prefs.enabled())
    }

    /** Every row but the master switch and 关于 follows the master switch. */
    private fun applyEnabledState(enabled: Boolean) {
        val screen = preferenceScreen ?: return
        for (i in 0 until screen.preferenceCount) {
            applyEnabledState(screen.getPreference(i), enabled)
        }
    }

    private fun applyEnabledState(preference: Preference, enabled: Boolean) {
        when (preference.key) {
            Prefs.KEY_ENABLED, "sb_about_info", "sb_category_entry" -> return
        }
        if (preference is PreferenceGroup) {
            for (i in 0 until preference.preferenceCount) {
                applyEnabledState(preference.getPreference(i), enabled)
            }
        } else {
            preference.isEnabled = enabled
        }
    }

    // ---- dialogs ------------------------------------------------------------

    /** Opens the node list / latency page in the same rounded card as the rest. */
    private fun openServerPage() {
        val context = activity ?: return
        runCatching { ServerPage(context) { renderAll() }.show() }
            .onFailure { Env.warn("failed to open the server page: $it") }
    }

    /**
     * Pushes 「模块信息」 as a real settings page: this page is hidden and
     * [AboutFragment] takes its place in the very same container, with a
     * back-stack entry so the system back button returns here.
     */
    private fun openAboutPage() {
        try {
            val manager = parentFragmentManager
            if (manager.findFragmentByTag(TAG_ABOUT) != null) return
            val parent = view?.parent as? ViewGroup
            val containerId =
                if (parent != null && parent.id != View.NO_ID) parent.id else android.R.id.content
            manager.beginTransaction()
                .hide(this)
                .add(containerId, AboutFragment(), TAG_ABOUT)
                .addToBackStack(TAG_ABOUT)
                .commitAllowingStateLoss()
        } catch (t: Throwable) {
            Env.warn("failed to open the about page: $t")
            Env.toast("无法打开模块信息")
        }
    }

    /** Called by [ServerPage] after the node selection was saved. */
    fun refreshHosts() {
        renderAll()
    }

    /** Primary host plus the number of standbys, for the settings row. */
    private fun hostSummary(): String {
        val hosts = Servers.selected()
        val primary = hosts.firstOrNull() ?: Prefs.DEFAULT_SERVER
        val standbys = hosts.size - 1
        return if (standbys <= 0) primary else "$primary（+$standbys 备用）"
    }

    /** Shows the typed host, or the hint when the field is empty. */
    private fun customServerSummary(): String {
        val custom = Prefs.customServer()
        if (custom.isEmpty()) return "节点目录不可用时或自建服务器备用"
        return Prefs.normalize(custom)
    }

    /**
     * Free-form host, in the same shape the old 服务器地址 row had: a single
     * text field prefilled with the address currently in use.
     *
     * It takes priority over the node list (see [Servers.selected]) because it
     * exists for the case where the catalogue itself cannot be reached.
     */
    private fun showCustomServerDialog() {
        val context = activity ?: return
        val current = Prefs.customServer()
        val inUse = if (current.isNotEmpty()) {
            Prefs.normalize(current)
        } else {
            Servers.selected().firstOrNull() ?: Prefs.DEFAULT_SERVER
        }
        val input = EditText(context).apply {
            setText(if (current.isEmpty()) "" else current)
            hint = inUse
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        val container = wrap(
            context,
            input,
            "节点目录不可用时或自建服务器备用。留空则使用节点列表中的地址（当前：$inUse）",
        )
        AlertDialog.Builder(context)
            .setTitle("自定义服务器")
            .setView(container)
            .setPositiveButton("确定") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isNotEmpty() && !isHttpUrl(Prefs.normalize(value))) {
                    Env.toast("请输入 http:// 或 https:// 开头的地址")
                    return@setPositiveButton
                }
                Prefs.putString(Prefs.KEY_CUSTOM_SERVER, value)
                renderAll()
            }
            .setNeutralButton("恢复默认") { _, _ ->
                Prefs.putString(Prefs.KEY_CUSTOM_SERVER, "")
                renderAll()
            }
            .setNegativeButton("取消", null)
            .showCard()
    }

    private fun isHttpUrl(value: String): Boolean {
        if (!value.startsWith("http://") && !value.startsWith("https://")) return false
        val host = value.removePrefix("http://").removePrefix("https://").substringBefore('/')
        return host.isNotEmpty() && !host.contains(' ') && host.contains('.')
    }

    /**
     * Shows an `AlertDialog` with rounded corners and a slightly narrower
     * panel.
     *
     * The host's dialog background is a square-edged shape, so the window
     * background is replaced by an [InsetDrawable] wrapping a rounded
     * [GradientDrawable]. The inset is what produces the visible gap around the
     * panel *and* it pads the content, because `DecorView` lays its child out
     * against the background padding. The width is then capped so the card no
     * longer spans almost the full screen.
     */
    private fun AlertDialog.Builder.showCard(): AlertDialog {
        val dialog = show()
        val context = dialog.context
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        dialog.window?.let { window ->
            val panel = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(dialogPanelColor(context, window))
            }
            val inset = dp(6)
            window.setBackgroundDrawable(InsetDrawable(panel, inset, inset, inset, inset))
            val width = minOf(
                dp(320),
                (context.resources.displayMetrics.widthPixels * 0.88f).toInt(),
            )
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        return dialog
    }

    /** 深色模式下统一的面板底色，与 BiliRoamingX 的 UiKit.showCard 一致。 */
    private val nightPanel = 0xFF1E1E24.toInt()

    /** Whether the context is running in dark mode. */
    private fun isNightMode(context: Context): Boolean =
        (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /**
     * The host's dialog surface colour, so dark mode keeps working.
     *
     * 深色模式用一个固定卡片色：宿主那边解析出来的 decor 背景在夜间经常是纯黑
     * 或半透明，和圆角卡片叠在一起发灰；固定成 `#1E1E24` 后，设置页、节点页和
     * 排行榜的弹窗都是同一种面板色。
     */
    private fun dialogPanelColor(context: Context, window: android.view.Window): Int {
        if (isNightMode(context)) return nightPanel
        val background = window.decorView.background
        if (background is android.graphics.drawable.ColorDrawable) return background.color
        val attr = TypedValue()
        val resolved = context.theme.resolveAttribute(
            android.R.attr.colorBackground,
            attr,
            true,
        )
        if (resolved && attr.type >= TypedValue.TYPE_FIRST_COLOR_INT &&
            attr.type <= TypedValue.TYPE_LAST_COLOR_INT
        ) {
            return attr.data
        }
        return 0xFFF6F7F8.toInt()
    }

    private fun showNumberDialog(
        title: String,
        hint: String,
        description: String,
        current: String,
        numeric: Boolean,
        reset: String,
        save: (String) -> Boolean,
    ) {
        val context = activity ?: return
        val input = EditText(context).apply {
            setText(current)
            this.hint = hint
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        val container = wrap(context, input, description)
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("确定") { _, _ ->
                if (save(input.text.toString().trim())) renderAll()
            }
            .setNeutralButton("恢复默认") { _, _ ->
                if (save(reset)) renderAll()
            }
            .setNegativeButton("取消", null)
            .showCard()
    }

    private fun showPrivateIdDialog() {
        val context = activity ?: return
        val input = EditText(context).apply {
            setText(Prefs.privateId())
            hint = "留空则自动生成"
            setSingleLine()
        }
        val container = wrap(context, input, "用于统计、投票、创建片段时标识用户")
        AlertDialog.Builder(context)
            .setTitle("私人用户 ID")
            .setView(container)
            .setPositiveButton("确定") { _, _ ->
                Prefs.putString(Prefs.KEY_PRIVATE_ID, input.text.toString().trim())
                renderAll()
            }
            .setNegativeButton("取消", null)
            .showCard()
    }

    private fun showModeDialog(category: String) {
        val context = activity ?: return
        val modeKey = Prefs.modeKey(category)
        val current = Prefs.string(modeKey, Prefs.defaultMode(category))
        val values = arrayOf(
            Prefs.MODE_AUTO,
            Prefs.MODE_AUTO_ONCE,
            Prefs.MODE_MANUAL,
            Prefs.MODE_SEEKBAR,
            Prefs.MODE_DISABLED,
        )
        val labels = values.map { Prefs.modeLabel(it) }.toTypedArray()
        val checked = values.indexOfFirst { it == current }.coerceAtLeast(0)
        // No colour entry and no cancel button: the category colour is fixed,
        // and tapping outside the dialog already dismisses it.
        AlertDialog.Builder(context)
            .setTitle(Prefs.categoryLabel(category))
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                Prefs.putString(modeKey, values[which])
                renderAll()
                dialog.dismiss()
            }
            .showCard()
    }

    private fun showLocalStats() {
        val context = activity ?: return
        val text = buildString {
            append("已跳过片段：${Prefs.skipCount()} 个")
            append('\n')
            append("节省时间：${SbApi.formatDuration(Prefs.savedMs())}")
        }
        AlertDialog.Builder(context)
            .setTitle("已跳过片段")
            .setMessage(text)
            .setPositiveButton("关闭", null)
            .showCard()
    }

    private fun showCreatedStats() {
        val context = activity ?: return
        val dialog = AlertDialog.Builder(context)
            .setTitle("我创建的片段")
            .setMessage("正在加载…")
            .setPositiveButton("关闭", null)
            .showCard()
        dialog.setMessage("正在加载…")
        Thread {
            val info = runCatching { SbApi.userInfo() }.getOrNull()
            val text = if (info == null) {
                "获取统计失败，请检查网络或服务器地址"
            } else buildString {
                append("贡献片段：${info.segmentCount} 个")
                append('\n')
                append("节省时间：${SbApi.formatDuration((info.minutesSaved * 60_000).toLong())}")
                append('\n')
                append("被跳过次数：${info.viewCount} 次")
            }
            Env.main.post { runCatching { dialog.setMessage(text) } }
        }.also { it.isDaemon = true }.start()
    }

    private fun showLeaderboard() {
        val context = activity ?: return
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        // A plain `setMessage` grows to whatever the two boards need, which on a
        // 10-entry board is taller than the screen. The body is a scroll view
        // clamped to a readable height instead, so the card stays compact.
        val body = TextView(context).apply {
            textSize = 14f
            setTextColor(dialogTextColor(context))
            text = "正在加载…"
        }
        val scroll = android.widget.ScrollView(context).apply {
            addView(body)
            isFillViewport = false
            overScrollMode = android.widget.ScrollView.OVER_SCROLL_NEVER
            // 12dp side margins for the text inside the card.
            setPadding(0, dp(4), 0, dp(4))
            body.setPadding(dp(12), 0, dp(12), 0)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("空降助手排行榜")
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .showCard()
        Thread {
            val text = runCatching { SbApi.communityStats() }.getOrNull()
                ?: "服务器暂未开放该统计数据"
            Env.main.post {
                runCatching {
                    body.text = text
                    body.post {
                        val metrics = context.resources.displayMetrics
                        // Roughly two thirds of the screen: enough for both
                        // boards, without ever pushing the card past the edge.
                        val cap = minOf(dp(520), (metrics.heightPixels * 0.62f).toInt())
                        val floor = dp(200)
                        // Measure the wrapped text, then clamp instead of scaling.
                        val available = (scroll.width - scroll.paddingLeft - scroll.paddingRight)
                        val width = if (available > dp(120)) available else (metrics.widthPixels * 0.72f).toInt()
                        body.measure(
                            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                        )
                        val needed = body.measuredHeight + scroll.paddingTop + scroll.paddingBottom
                        scroll.layoutParams = scroll.layoutParams.apply {
                            height = needed.coerceIn(minOf(floor, cap), cap)
                        }
                        scroll.requestLayout()
                    }
                }
            }
        }.also { it.isDaemon = true }.start()
    }

    /** The dialog's body colour, so the leader board is readable in dark mode. */
    private fun dialogTextColor(context: Context): Int {
        val attr = TypedValue()
        val resolved = context.theme.resolveAttribute(android.R.attr.textColorPrimary, attr, true)
        return if (resolved) attr.data else 0xFF222222.toInt()
    }

    private fun wrap(context: Context, input: EditText, hint: String): LinearLayout {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            addView(TextView(context).apply {
                text = hint
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(0xFF888888.toInt())
                setPadding(0, dp(6), 0, 0)
            })
        }
    }
}
