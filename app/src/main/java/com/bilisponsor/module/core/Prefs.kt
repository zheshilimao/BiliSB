package com.bilisponsor.module.core

import android.content.SharedPreferences
import java.security.MessageDigest
import java.util.UUID

/**
 * Settings of the sponsor-segment feature.
 *
 * Keys, defaults and wording are copied from BiliRoamingX so an existing BRX
 * configuration would read the same, and so the page looks identical.
 */
object Prefs {

    const val DEFAULT_SERVER = "https://bsb.prts.cc"

    const val MODE_AUTO = "auto"
    const val MODE_AUTO_ONCE = "auto_once"
    const val MODE_MANUAL = "manual"
    const val MODE_SEEKBAR = "seekbar"
    const val MODE_DISABLED = "disabled"

    const val KEY_ENABLED = "sb_enabled"
    const val KEY_SERVER = "sb_server"
    const val KEY_TRACK_VIEWS = "sb_track_views"
    const val KEY_SERVICE_TOAST = "sb_service_toast"
    const val KEY_SHOW_CREATE = "sb_show_create"
    const val KEY_SHOW_VOTE = "sb_show_vote"
    const val KEY_STEP_MS = "sb_step_ms"
    const val KEY_MIN_DURATION = "sb_min_duration"
    const val KEY_PRIVATE_ID = "sb_private_id"
    const val KEY_SKIP_COUNT = "sb_skip_count"
    const val KEY_SAVED_MS = "sb_saved_ms"
    const val KEY_AUTO_SKIP_NOTICE = "sb_auto_skip_notice"
    const val KEY_AUTO_LIKE = "sb_auto_like"
    const val KEY_CUSTOM_SERVER = "sb_custom_server"

    /** Category order follows the original settings page. */
    val CATEGORIES = listOf(
        "sponsor",
        "selfpromo",
        "intro",
        "outro",
        "preview",
        "interaction",
    )

    private val modeKeys = mapOf(
        "sponsor" to "sb_mode_sponsor",
        "selfpromo" to "sb_mode_selfpromo",
        "intro" to "sb_mode_intro",
        "outro" to "sb_mode_outro",
        "preview" to "sb_mode_preview",
        "interaction" to "sb_mode_interaction",
    )

    private val modeDefaults = mapOf(
        "sponsor" to MODE_AUTO,
        "selfpromo" to MODE_MANUAL,
        "intro" to MODE_MANUAL,
        "outro" to MODE_MANUAL,
        "preview" to MODE_MANUAL,
        "interaction" to MODE_MANUAL,
    )

    private val colorDefaults = mapOf(
        "sponsor" to "00D400",
        "selfpromo" to "FFFF00",
        "intro" to "00FFFF",
        "outro" to "0202ED",
        "preview" to "008FD6",
        "interaction" to "CC00FF",
    )

    // ---- read -------------------------------------------------------------

    private val sp: SharedPreferences get() = Env.prefs

    fun enabled(): Boolean = sp.getBoolean(KEY_ENABLED, true)

    fun server(): String = sp.getString(KEY_SERVER, "")?.trim().orEmpty()

    /**
     * The host the player talks to first.
     *
     * The node selection is authoritative; `sb_server` is only read as a
     * migration path for addresses saved by an earlier version of this module.
     */
    fun serverUrl(): String = normalize(Servers.selected().firstOrNull().orEmpty())

    /** Adds a scheme, drops the trailing slash; empty input means the default. */
    fun normalize(raw: String): String {
        var value = raw.trim()
        if (value.isEmpty()) value = DEFAULT_SERVER
        if (!value.startsWith("http://") && !value.startsWith("https://")) value = "https://$value"
        return value.trimEnd('/')
    }

    fun trackViews(): Boolean = sp.getBoolean(KEY_TRACK_VIEWS, false)

    fun serviceToast(): Boolean = sp.getBoolean(KEY_SERVICE_TOAST, false)

    fun showCreate(): Boolean = sp.getBoolean(KEY_SHOW_CREATE, false)

    fun showVote(): Boolean = sp.getBoolean(KEY_SHOW_VOTE, false)

    fun autoSkipNotice(): Boolean = sp.getBoolean(KEY_AUTO_SKIP_NOTICE, false)

    /** Like the video once a segment was actually skipped. On by default. */
    fun autoLike(): Boolean = sp.getBoolean(KEY_AUTO_LIKE, true)

    /** Manually entered host, used when the node catalogue is unreachable. */
    fun customServer(): String = sp.getString(KEY_CUSTOM_SERVER, "").orEmpty().trim()

    fun stepMs(): Int = sp.getInt(KEY_STEP_MS, 100).coerceIn(50, 60_000)

    fun minDurationSec(): Int = sp.getInt(KEY_MIN_DURATION, 0).coerceAtLeast(0)

    fun minDurationMs(): Long = minDurationSec() * 1000L

    fun privateId(): String = sp.getString(KEY_PRIVATE_ID, "").orEmpty().trim()

    /**
     * 服务端不返回「我投了什么」，本地记一份，切集或冷启动后高亮还在。
     * 只在回读确认票数真的变了之后才写，免得把被服务端静默丢弃的投票也记成已投。
     */
    fun myVote(uuid: String): Int = if (uuid.isEmpty()) 0 else sp.getInt("sb_vote_$uuid", 0)

    fun putMyVote(uuid: String, type: Int) {
        if (uuid.isEmpty()) return
        val edit = sp.edit()
        if (type == 0) edit.remove("sb_vote_$uuid") else edit.putInt("sb_vote_$uuid", type)
        edit.apply()
    }

    fun skipCount(): Int = sp.getInt(KEY_SKIP_COUNT, 0)

    fun savedMs(): Long = sp.getLong(KEY_SAVED_MS, 0L)

    fun modeKey(category: String): String = modeKeys[category] ?: "sb_mode_$category"

    fun modeOf(category: String): String {
        val key = modeKeys[category] ?: return MODE_DISABLED
        return sp.getString(key, modeDefaults[category] ?: MODE_MANUAL) ?: MODE_MANUAL
    }

    /**
     * Segment colour is fixed per category, matching the original module: the
     * settings page no longer exposes a colour picker, so the stored
     * `sb_color_*` values are ignored and the palette is the only source.
     */
    fun colorOf(category: String): Int = parseColor(
        colorDefaults[category] ?: "B0BEC5",
    )

    fun defaultMode(category: String): String = modeDefaults[category] ?: MODE_MANUAL

    // ---- write ------------------------------------------------------------

    fun putBoolean(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()

    fun putString(key: String, value: String) = sp.edit().putString(key, value).apply()

    fun putInt(key: String, value: Int) = sp.edit().putInt(key, value).apply()

    fun putLong(key: String, value: Long) = sp.edit().putLong(key, value).apply()

    fun register(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        sp.registerOnSharedPreferenceChangeListener(listener)
    }

    // ---- generic accessors used by the settings page ----------------------

    fun bool(key: String, def: Boolean): Boolean = sp.getBoolean(key, def)

    fun int(key: String, def: Int): Int = sp.getInt(key, def)

    fun long(key: String, def: Long): Long = sp.getLong(key, def)

    fun string(key: String, def: String): String = sp.getString(key, def) ?: def

    fun recordSkip(savedMs: Long) {
        if (savedMs <= 0L) return
        sp.edit()
            .putInt(KEY_SKIP_COUNT, skipCount() + 1)
            .putLong(KEY_SAVED_MS, savedMs() + savedMs)
            .apply()
    }

    // ---- identity ---------------------------------------------------------

    @Volatile
    private var cachedPrivateId = ""

    @Volatile
    private var cachedPublicId = ""

    /** Private user id, generated and persisted on first use. */
    @Synchronized
    fun privateUserId(): String {
        val stored = privateId()
        if (stored.isNotEmpty()) {
            cachedPrivateId = stored
            return stored
        }
        if (cachedPrivateId.isEmpty()) {
            cachedPrivateId = UUID.randomUUID().toString().replace("-", "")
            sp.edit().putString(KEY_PRIVATE_ID, cachedPrivateId).apply()
        }
        return cachedPrivateId
    }

    /** Public user id = 5000 rounds of SHA-256 over the private id. */
    @Synchronized
    fun publicUserId(): String {
        val private = privateUserId()
        if (cachedPublicId.isNotEmpty() && cachedPrivateId == private) return cachedPublicId
        var value = private
        repeat(5000) { value = sha256(value) }
        cachedPublicId = value
        return value
    }

    // ---- helpers ----------------------------------------------------------

    /** bvid learned from `aid`; the player only reports numeric ids on 9.22. */
    fun bvidForAid(avid: Long): String? =
        sp.getString("sb_aid_$avid", null)?.takeIf { it.startsWith("BV") }

    fun cacheBvid(avid: Long, bvid: String) {
        if (avid <= 0L || !bvid.startsWith("BV")) return
        sp.edit().putString("sb_aid_$avid", bvid).apply()
    }

    fun parseColor(hex: String): Int {
        val value = hex.trim().removePrefix("#")
        return runCatching {
            val color = when (value.length) {
                6 -> 0xFF000000.toInt() or value.toLong(16).toInt()
                8 -> value.toLong(16).toInt()
                else -> 0xFFB0BEC5.toInt()
            }
            (color and 0x00FFFFFF) or 0xFF000000.toInt()
        }.getOrDefault(0xFFB0BEC5.toInt())
    }

    fun toHex(color: Int): String = String.format("%06X", color and 0xFFFFFF)

    fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun categoryLabel(category: String): String = when (category) {
        "sponsor" -> "赞助广告"
        "selfpromo" -> "无偿/自我推广"
        "intro" -> "过场/开场动画"
        "outro" -> "鸣谢/结束画面"
        "preview" -> "回顾/概要"
        "interaction" -> "三连/互动提醒"
        else -> "片段"
    }

    fun modeLabel(mode: String): String = when (mode) {
        MODE_AUTO -> "自动跳过"
        MODE_AUTO_ONCE -> "自动跳过一次"
        MODE_MANUAL -> "手动跳过"
        MODE_SEEKBAR -> "仅在进度条显示"
        else -> "禁用"
    }

    /** `AV`/`BV` conversion, so an avid from the player can be turned into a bvid. */
    fun av2bv(av: Long): String? {
        if (av <= 0L) return null
        val x = (av xor XOR) + ADD
        val result = "BV1  4 1 7  ".toCharArray()
        for (i in 0 until 6) {
            result[LAYOUT[i]] = TABLE[((x / pow58(i)) % 58).toInt()]
        }
        return String(result)
    }

    private fun pow58(times: Int): Long {
        var value = 1L
        repeat(times) { value *= 58L }
        return value
    }

    private const val TABLE = "fZodR9XQDSUm21yCkr6zBqiveYah8bt4xsWpHnJE7jL5VG3guMTKNPAwcF"
    private const val XOR = 177451812L
    private const val ADD = 8728348608L
    private val LAYOUT = intArrayOf(11, 10, 3, 8, 4, 6)
}
