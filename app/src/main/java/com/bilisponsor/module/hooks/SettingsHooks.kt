package com.bilisponsor.module.hooks

import android.content.Context
import android.view.ViewGroup
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import com.bilisponsor.module.core.Env
import com.bilisponsor.module.ui.PrefUi
import com.bilisponsor.module.ui.SbHomeFragment
import java.lang.ref.WeakReference

/**
 * Puts the 「空降助手」 row at the **top of bilibili's settings page** and opens
 * the module page inside the same activity, exactly like the original patch did
 * (BiliRoamingX inserts an untitled `PreferenceCategory` with one
 * `PreferenceScreen` row as the first child of `res/xml/main_preferences.xml`).
 *
 * LSPosed cannot add resources, so the same node tree is built at runtime:
 *
 * ```
 * <PreferenceScreen>                 <- the host page, already inflated
 *   <PreferenceCategory>             <- our untitled group, order = -1
 *     <PreferenceScreen title="空降助手" key="bilisponsor_entry" />
 *   </PreferenceCategory>
 *   ... host categories ...
 * </PreferenceScreen>
 * ```
 *
 * The row is a `PreferenceScreen` (not a plain `Preference`) because that is
 * what every sub page of the host settings uses, so it gets the same layout,
 * chevron and click padding without any resource.
 *
 * Three independent injection triggers are installed, all idempotent:
 *   1. `PreferenceFragmentCompat.setPreferenceScreen` (right after the host
 *      inflates its preferences);
 *   2. `PreferenceFragmentCompat.onViewCreated` (after the list exists);
 *   3. the concrete settings fragment's `onCreatePreferences` / `onCreate`.
 *
 * A page is recognised as the settings home either by class name or, as a
 * fallback for other builds, by its content (it must contain the
 * 帮助与反馈 / 播放设置 sub pages) — deep pages never match, so the row never
 * appears twice.
 */
object SettingsHooks {

    private const val MODULE_PKG = "com.bilisponsor.module"

    private const val ENTRY_KEY = "bilisponsor_entry"

    private const val CATEGORY_KEY = "bilisponsor_category"

    private const val ENTRY_TITLE = "空降助手"

    /**
     * Order of the injected nodes.
     *
     * `Preference#compareTo` computes `order - other.order`, so `Int.MIN_VALUE`
     * overflows against the host's `0..9` and makes the comparator inconsistent
     * (TimSort then throws and the row stays last). `-1` sorts first and is
     * still consistent, which keeps the position stable if the host re-sorts.
     */
    private const val FIRST_ORDER = -1

    private const val BASE_CLASS = "androidx.preference.PreferenceFragmentCompat"

    /** 帮助与反馈 page: the "加入我们" row is the last-resort anchor. */
    private val HELP_HOSTS = arrayOf(
        "com.bilibili.app.preferences.fragment.HelpFragment",
        "com.bilibili.app.preferences.fragment.WideHelpFragment",
    )

    private val JOIN_US_KEYS = arrayOf("JoinUs", "pref_key_joinus")

    /** Fragment that most recently hosted the settings screen. */
    @Volatile
    private var hostFragment: WeakReference<PreferenceFragmentCompat>? = null

    /** True once the row was placed on the settings home page. */
    @Volatile
    private var homeInstalled = false

    /** True once the settings home page was actually seen. */
    @Volatile
    private var homeSeen = false

    @Volatile
    private var baseHooked = false

    @Volatile
    private var factoryHooked = false

    /** Page classes whose layout was already logged. */
    private val loggedPages = HashSet<String>()

    fun install() {
        hookBase()

        var explicit = 0
        for (name in HELP_HOSTS + HOME_CANDIDATES) {
            val type = HookUtil.findClass(name) ?: continue
            type.declaredMethods
                .firstOrNull { it.name == "onCreatePreferences" && it.parameterCount == 2 }
                ?.let { method ->
                    method.isAccessible = true
                    HookUtil.after(method) { ctx ->
                        val fragment = ctx.thisObject() as? PreferenceFragmentCompat
                            ?: return@after
                        handle(fragment, "onCreatePreferences")
                    }
                    explicit++
                }
            type.declaredMethods
                .firstOrNull { it.name == "onCreate" && it.parameterCount == 1 }
                ?.let { method ->
                    method.isAccessible = true
                    HookUtil.after(method) { ctx ->
                        val fragment = ctx.thisObject() as? PreferenceFragmentCompat
                            ?: return@after
                        handle(fragment, "onCreate")
                    }
                    explicit++
                }
        }

        if (!installFactoryFallback()) Env.warn("FragmentFactory fallback unavailable")

        Env.log("settings hooks: base=$baseHooked explicit=$explicit")
    }

    private val HOME_CANDIDATES = arrayOf(
        "com.bilibili.app.preferences.BiliPreferencesActivity\$BiliPreferencesFragment",
    )

    // ---- lifecycle hooks -----------------------------------------------------

    /**
     * `PreferenceFragmentCompat` is the host's own androidx copy. Hooking its
     * `setPreferenceScreen` and `onViewCreated` reaches every settings page
     * without depending on the name of the page class.
     */
    private fun hookBase() {
        if (baseHooked) return
        val base = runCatching { Class.forName(BASE_CLASS, false, Env.hostLoader) }.getOrNull()
        if (base == null) {
            Env.warn("$BASE_CLASS not visible from the host loader")
            return
        }
        var count = 0

        base.declaredMethods
            .firstOrNull { it.name == "setPreferenceScreen" && it.parameterCount == 1 }
            ?.let { method ->
                method.isAccessible = true
                HookUtil.after(method) { ctx ->
                    val fragment = ctx.thisObject() as? PreferenceFragmentCompat
                        ?: return@after
                    handle(fragment, "setPreferenceScreen")
                }
                count++
            }

        base.declaredMethods
            .firstOrNull { it.name == "onViewCreated" && it.parameterCount == 2 }
            ?.let { method ->
                method.isAccessible = true
                HookUtil.after(method) { ctx ->
                    val fragment = ctx.thisObject() as? PreferenceFragmentCompat
                        ?: return@after
                    handle(fragment, "onViewCreated")
                }
                count++
            }

        baseHooked = count > 0
        Env.log("base hooks on $BASE_CLASS: $count")
    }

    // ---- installation --------------------------------------------------------

    private fun handle(fragment: PreferenceFragmentCompat, from: String) {
        val screen = runCatching { fragment.preferenceScreen }.getOrNull() ?: return
        report(fragment, screen, from)

        // The host's preference list draws a scrollbar on the right while it
        // scrolls. Only the pages that belong to this module drop it (the entry
        // on the settings home and the sponsor page itself); every other host
        // page keeps its original look.
        if (fragment is SbHomeFragment ||
            runCatching { screen.findPreference<Preference>(ENTRY_KEY) != null }.getOrDefault(false)
        ) {
            PrefUi.hideListScrollbar(fragment.view)
        }

        if (screen.findPreference<Preference>(ENTRY_KEY) != null) {
            hostFragment = WeakReference(fragment)
            homeInstalled = true
            return
        }

        if (isHomePage(fragment, screen)) {
            homeSeen = true
            if (injectAtTop(fragment, screen)) {
                homeInstalled = true
                Env.log("entry installed at the top of ${fragment.javaClass.simpleName} ($from)")
            } else {
                Env.warn("entry injection failed on ${fragment.javaClass.name} ($from)")
            }
            // Some builds rebuild the screen right after onCreate; verify once more.
            Env.main.postDelayed({ recheck(fragment) }, 400L)
            return
        }

        // Emergency anchor only: the home page was seen but the injection there
        // failed, so borrow the 加入我们 row of the help page instead.
        if (homeSeen && !homeInstalled) fallbackJoinUs(fragment, screen)
    }

    private fun recheck(fragment: PreferenceFragmentCompat) {
        val screen = runCatching { fragment.preferenceScreen }.getOrNull() ?: return
        if (screen.findPreference<Preference>(ENTRY_KEY) != null) {
            Env.log("recheck: entry still present (${screen.preferenceCount} rows)")
            return
        }
        if (!isHomePage(fragment, screen)) return
        if (injectAtTop(fragment, screen)) Env.log("entry re-installed after rebuild")
    }

    /**
     * Builds the node tree the resource patch used to add, and pushes it to the
     * first position of the page.
     */
    private fun injectAtTop(fragment: PreferenceFragmentCompat, screen: PreferenceScreen): Boolean =
        runCatching {
            val context = fragment.context ?: fragment.activity ?: Env.app
            val category = PreferenceCategory(context).apply {
                key = CATEGORY_KEY
                order = FIRST_ORDER
            }
            val row = PreferenceScreen(context, null as android.util.AttributeSet?).apply {
                key = ENTRY_KEY
                title = ENTRY_TITLE
                isPersistent = false
                isSelectable = true
                isVisible = true
                isEnabled = true
                order = FIRST_ORDER
            }
            PrefUi.onClick(row) { open(fragment) }
            // The page screen is not attached yet while `setPreferenceScreen`
            // runs, and the host's `addPreference` dies on a null manager.
            PrefUi.attach(screen, PrefUi.managerOf(fragment))
            screen.addPreference(category)
            category.addPreference(row)
            // `sortPreferences()` cannot be trusted here: `Preference#compareTo`
            // subtracts `order` values, and `Int.MIN_VALUE - 0` overflows into a
            // negative number in both directions, which trips TimSort's contract
            // check and leaves the row appended at the very bottom. Put it at
            // index 0 in the group's own list instead.
            moveToFront(screen, category)
            hostFragment = WeakReference(fragment)
            row
        }.onFailure { Env.warn("injectAtTop failed: $it") }.getOrNull() != null

    /**
     * Moves [child] to the first position of [group]'s internal child list.
     *
     * `PreferenceGroup#addPreference(int, Preference)` does not exist in the
     * host, and calling `sortPreferences()` is unsafe (see `injectAtTop`), so the
     * list is adjusted directly. This runs before the adapter is created, so no
     * change notification is needed.
     */
    private fun moveToFront(group: PreferenceGroup, child: Preference) {
        var type: Class<*>? = group.javaClass
        while (type != null) {
            for (field in type.declaredFields) {
                if (!List::class.java.isAssignableFrom(field.type)) continue
                field.isAccessible = true
                val list = runCatching { field.get(group) }.getOrNull() as? MutableList<*> ?: continue
                if (!list.contains(child)) continue
                @Suppress("UNCHECKED_CAST")
                val mutable = list as MutableList<Any?>
                mutable.remove(child)
                mutable.add(0, child)
                return
            }
            type = type.superclass
        }
        Env.warn("could not move the entry to the first position")
    }

    private fun isHomePage(fragment: PreferenceFragmentCompat, screen: PreferenceScreen): Boolean {
        val name = fragment.javaClass.name
        if (name.contains("BiliPreferences") && name.contains("Fragment")) return true
        val subPages = subFragments(screen)
        return subPages.any { it.contains("HelpFragment") || it.contains("PlaySettingPrefFragment") }
    }

    private fun subFragments(group: Preference): List<String> {
        val out = ArrayList<String>(8)
        fun walk(node: Preference) {
            if (out.size > 128) return
            runCatching { node.fragment }.getOrNull()?.let { if (it.isNotEmpty()) out.add(it) }
            val container = node as? PreferenceGroup ?: return
            for (i in 0 until container.preferenceCount) {
                val child = container.getPreference(i) ?: continue
                walk(child)
            }
        }
        walk(group)
        return out
    }

    /** Only used when the home page was never seen (older / unusual builds). */
    private fun fallbackJoinUs(fragment: PreferenceFragmentCompat, screen: PreferenceScreen) {
        if (fragment.javaClass.name !in HELP_HOSTS) return
        val joinUs = runCatching { findJoinUs(screen) }.getOrNull() ?: return
        runCatching {
            joinUs.key = ENTRY_KEY
            joinUs.title = ENTRY_TITLE
            joinUs.summary = null
            joinUs.isPersistent = false
            joinUs.isSelectable = true
            PrefUi.onClick(joinUs) { open(fragment) }
            Env.log("entry installed on the 加入我们 row of ${fragment.javaClass.simpleName}")
        }.onFailure { Env.warn("failed to rewrite the 加入我们 row: $it") }
    }

    private fun findJoinUs(screen: PreferenceScreen): Preference? {
        for (key in JOIN_US_KEYS) {
            screen.findPreference<Preference>(key)?.let { return it }
        }
        val resId = runCatching {
            Env.app.resources.getIdentifier("pref_key_joinus", "string", Env.app.packageName)
        }.getOrDefault(0)
        if (resId != 0) {
            val key = runCatching { Env.app.getString(resId) }.getOrNull()
            if (!key.isNullOrEmpty()) screen.findPreference<Preference>(key)?.let { return it }
        }
        return null
    }

    /** One line per page class so a missing row can be diagnosed from the log. */
    private fun report(fragment: PreferenceFragmentCompat, screen: PreferenceScreen, from: String) {
        val name = fragment.javaClass.name
        synchronized(loggedPages) {
            if (loggedPages.size > 128) return
            if (!loggedPages.add("$name#$from")) return
        }
        val rows = runCatching { screen.preferenceCount }.getOrDefault(-1)
        val home = runCatching { isHomePage(fragment, screen) }.getOrDefault(false)
        Env.log("prefs page: $name rows=$rows home=$home trigger=$from")
    }

    // ---- page navigation -----------------------------------------------------

    /**
     * Shows the module page inside the host settings activity: the host page is
     * hidden and [SbHomeFragment] is added to the very same container, with a
     * back-stack entry so the system back button returns to the settings.
     */
    private fun open(fragment: PreferenceFragmentCompat) {
        try {
            val manager = fragment.parentFragmentManager
            if (manager.findFragmentByTag(TAG_FRAGMENT) != null) return
            val containerId = containerOf(fragment)
            manager.beginTransaction()
                .hide(fragment)
                .add(containerId, SbHomeFragment(), TAG_FRAGMENT)
                .addToBackStack(TAG_FRAGMENT)
                .commitAllowingStateLoss()
            Env.log("sponsor page opened in container $containerId")
        } catch (t: Throwable) {
            Env.warn("failed to open the sponsor page: $t")
            Env.toast("无法打开空降助手设置")
        }
    }

    private fun containerOf(fragment: PreferenceFragmentCompat): Int {
        val parent = fragment.view?.parent as? ViewGroup
        if (parent != null && parent.id != android.view.View.NO_ID) return parent.id
        return android.R.id.content
    }

    private const val TAG_FRAGMENT = "bilisponsor_home"

    /**
     * The host instantiates fragments with its own class loader, which cannot
     * see the module's classes. Fall back to the module loader so the page
     * survives rotation and process re-creation.
     */
    private fun installFactoryFallback(): Boolean {
        if (factoryHooked) return true
        val factory = runCatching {
            Class.forName("androidx.fragment.app.FragmentFactory", false, Env.hostLoader)
        }.getOrNull() ?: return false
        val method = factory.declaredMethods.firstOrNull {
            it.name == "loadFragmentClass" && it.parameterCount == 2 &&
                it.parameterTypes[1] == String::class.java
        } ?: return false
        method.isAccessible = true
        HookUtil.intercept(method) { ctx ->
            try {
                ctx.proceed()
            } catch (t: Throwable) {
                val name = ctx.arg(1) as? String
                if (name != null && name.startsWith(MODULE_PKG)) {
                    Class.forName(name, false, SettingsHooks::class.java.classLoader)
                } else {
                    throw t
                }
            }
        }
        factoryHooked = true
        return true
    }
}
