package com.bilisponsor.module.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import com.bilisponsor.module.BuildConfig
import com.bilisponsor.module.core.Env

/**
 * 「模块信息」, the page behind 关于 → 模块信息.
 *
 * It is a real settings page pushed on top of [SbHomeFragment], not a dialog,
 * so the host toolbar keeps its title and the system back button pops it like
 * every other settings page.
 */
class AboutFragment : PreferenceFragmentCompat() {

    private var previousTitle: CharSequence? = null

    /** Row titles whose trailing chevron is dropped. */
    private val factTitles = setOf("模块版本", "目标应用", "适配版本")

    private val layoutListener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        view?.let { hideFactIndicators(it) }
    }

    /**
     * Filled in when the project is published; an empty value keeps the row
     * visible but only shows a hint instead of opening a dead address.
     */
    private companion object {
        private const val TITLE = "模块信息"

        /**
         * TODO: 项目主页。仓库公开后填，例如
         * https://github.com/Xposed-Modules-Repo/io.github.zheshilimao.biliSB.lsposed
         */
        private const val PROJECT_URL = ""

        /**
         * TODO: 捐赠。跳转到 README 的打赏区即可，二维码图片随仓库发布：
         * https://github.com/Xposed-Modules-Repo/io.github.zheshilimao.biliSB.lsposed#打赏
         */
        private const val DONATE_URL = ""

        /** The host version this build was made and tested against. */
        private const val ADAPTED_VERSION = "9.22.0"

        private const val HOST_APP = "哔哩哔哩（tv.danmaku.bili）"

        private const val SPONSOR_BLOCK = "https://github.com/hanydd/BilibiliSponsorBlock"
        private const val SERVER_LIST = "https://github.com/BilibiliSponsorBlock/server_list"
        private const val BILI_ROAMING_X = "https://github.com/BiliRoamingX/BiliRoamingX"
    }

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
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        PrefUi.hideListScrollbar(view)
        hideFactIndicators(view)
        view.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
    }

    override fun onDestroyView() {
        view?.viewTreeObserver?.removeOnGlobalLayoutListener(layoutListener)
        super.onDestroyView()
    }

    override fun onDestroy() {
        restoreTitle()
        super.onDestroy()
    }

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

    private fun buildScreen(context: Context, screen: PreferenceScreen) {
        category(context, screen, "版本", 10)
        screen.addPreference(info(context, "sb_about_version", "模块版本", moduleVersion(), 11))
        screen.addPreference(info(context, "sb_about_host", "目标应用", HOST_APP, 12))
        screen.addPreference(info(context, "sb_about_adapted", "适配版本",
            "$ADAPTED_VERSION（其他版本自测）", 13))
        screen.addPreference(link(context, "sb_about_project", "项目主页",
            "开发者仓库主页", PROJECT_URL, 14))
        screen.addPreference(link(context, "sb_about_donate", "捐赠",
            "打赏支持开发者更新动力", DONATE_URL, 15))

        category(context, screen, "鸣谢", 20)
        screen.addPreference(link(context, "sb_credit_sb", "BilibiliSponsorBlock",
            "小电视空降助手", SPONSOR_BLOCK, 21))
        screen.addPreference(link(context, "sb_credit_server_list", "server_list",
            "Re: Bilibili Sponsor Block 服务器列表", SERVER_LIST, 22))
        screen.addPreference(link(context, "sb_credit_brx", "BiliRoamingX",
            "哔哩漫游X", BILI_ROAMING_X, 23))
    }

    private fun category(context: Context, screen: PreferenceGroup, title: String, order: Int) {
        val category = PreferenceCategory(context).apply {
            key = "sb_about_cat_$order"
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

    /** A read-only fact: no click, no chevron. */
    private fun info(
        context: Context,
        key: String,
        title: String,
        summary: String,
        order: Int,
    ): Preference = Preference(context).apply {
        this.key = key
        this.title = title
        this.summary = summary
        this.order = order
        isPersistent = false
        isSelectable = false
    }

    /**
     * The host row layout always draws its trailing chevron (`id/indicator`),
     * and it is applied outside [Preference.onBindViewHolder]. A fact row has no
     * destination, so the arrow is removed whenever the list lays out.
     */
    private fun hideFactIndicators(root: View) {
        val indicatorId = runCatching {
            root.resources.getIdentifier("indicator", "id", "tv.danmaku.bili")
        }.getOrDefault(0)
        if (indicatorId == 0) return
        walk(root) { view ->
            if (view is TextView && view.text?.toString() in factTitles) {
                var parent: android.view.ViewParent? = view.parent
                var depth = 0
                while (parent is View && depth < 6) {
                    val row = parent as View
                    val indicator = row.findViewById<View>(indicatorId)
                    if (indicator != null) {
                        indicator.visibility = View.GONE
                        return@walk
                    }
                    parent = row.parent
                    depth++
                }
            }
        }
    }

    private fun walk(view: View, visit: (View) -> Unit) {
        visit(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) walk(view.getChildAt(i), visit)
        }
    }

    private fun link(
        context: Context,
        key: String,
        title: String,
        description: String,
        url: String,
        order: Int,
    ): Preference {
        val pref = Preference(context).apply {
            this.key = key
            this.title = title
            summary = description
            this.order = order
            isPersistent = false
            isSelectable = true
        }
        PrefUi.onClick(pref) { openLink(url) }
        return pref
    }

    private fun openLink(url: String) {
        if (url.isEmpty()) {
            Env.toast("链接待补充")
            return
        }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Env.warn("cannot open $url: $it") }
    }

    private fun moduleVersion(): String =
        "${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）"
}
