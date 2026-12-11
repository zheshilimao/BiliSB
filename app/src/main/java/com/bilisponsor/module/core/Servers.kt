package com.bilisponsor.module.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Server list, latency probing and failover, modelled on BiliRoamingX's
 * 「CDN 节点」 page.
 *
 * The catalogue is downloaded from the published list, every node is timed, and
 * the resulting order is saved. The first entry is the primary host; the others
 * are standbys tried in order when the primary stops answering, so one dead
 * community node never leaves the feature dead.
 */
object Servers {

    /** Published catalogue of community servers (schema v4), upstream repo. */
    const val CATALOG_URL =
        "https://raw.githubusercontent.com/BilibiliSponsorBlock/server_list/main/data/servers.json"

    /** Former host of the same catalogue, kept as a fallback. */
    private const val LEGACY_CATALOG_URL = "https://nkbe.top/bilisponsorblock/servers.v4.json"

    /** Primary plus two standbys. */
    const val MAX_SELECTED = 3

    const val KEY_SELECTED = "sb_servers"
    const val KEY_SELECTED_AT = "sb_servers_at"

    /** A host that just failed is skipped for this long before being retried. */
    private const val DEAD_COOLDOWN_MS = 120_000L

    class Node(
        val url: String,
        val owner: String,
        val region: String,
        val role: String,
        val mode: String,
    ) {
        /** Round-trip in milliseconds; `-1` means the probe never answered. */
        @Volatile
        var latency = -1

        /** HTTP status of the probe, `0` when the connection failed. */
        @Volatile
        var code = 0

        val alive: Boolean get() = code in 200..399

        val latencyText: String
            get() = when {
                latency < 0 -> "超时"
                code in 200..399 -> "$latency ms"
                code == 0 -> "无法连接"
                else -> "HTTP $code"
            }
    }

    // ---- catalogue ----------------------------------------------------------

    @Volatile
    private var cached: List<Node>? = null

    /** Downloads the catalogue. Blocking: call from a worker thread. */
    fun catalog(force: Boolean = false): List<Node> {
        if (!force) cached?.let { return it }
        val urls = listOf(CATALOG_URL, LEGACY_CATALOG_URL)
        for (url in urls) {
            val body = Http.get(url, timeoutMs = 12_000) ?: continue
            val parsed = parse(body)
            if (parsed.isEmpty()) continue
            cached = parsed
            return parsed
        }
        return cached.orEmpty()
    }

    private fun parse(body: String): List<Node> = runCatching {
        val array: JSONArray = JSONObject(body).optJSONArray("servers") ?: return emptyList()
        val nodes = ArrayList<Node>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val url = Prefs.normalize(item.optString("url"))
            if (url.isEmpty()) continue
            nodes += Node(
                url = url,
                owner = item.optString("owner"),
                region = item.optString("region"),
                role = item.optString("role"),
                mode = item.optString("mode"),
            )
        }
        // Community primaries first, then the mirrors, keeping catalogue order.
        nodes.sortedBy { if (it.role == "primary") 0 else 1 }
    }.getOrDefault(emptyList())

    // ---- probing ------------------------------------------------------------

    /**
     * Probes [nodes] concurrently, recording the status and latency on each
     * node. Returns once every probe finished or after [timeoutMs].
     */
    fun probe(nodes: List<Node>, timeoutMs: Int = 6_000) {
        if (nodes.isEmpty()) return
        val latch = CountDownLatch(nodes.size)
        for (node in nodes) {
            val thread = Thread {
                val result = Http.probe("${node.url}/api/status", timeoutMs)
                node.code = result.code
                node.latency = when {
                    result.code == 0 -> -1
                    result.ok -> result.elapsedMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    else -> -1
                }
                latch.countDown()
            }
            thread.isDaemon = true
            thread.name = "BiliSB-probe"
            thread.start()
        }
        runCatching { latch.await(timeoutMs.toLong() + 1_500L, TimeUnit.MILLISECONDS) }
    }

    /** Reachable nodes, fastest first. */
    fun ranked(nodes: List<Node>): List<Node> =
        nodes.filter { it.alive }.sortedBy { it.latency }

    /** Reachable nodes first (fastest first), then the dead ones. */
    fun ordered(nodes: List<Node>): List<Node> =
        nodes.sortedWith(
            compareBy({ if (it.alive) 0 else 1 }, { if (it.latency >= 0) it.latency else Int.MAX_VALUE }),
        )

    // ---- selection ----------------------------------------------------------

    /**
     * The ordered host list.
     *
     * A manually typed host comes first: it exists precisely for when the
     * catalogue is unreachable, so a stale node selection must not shadow it.
     * The selected nodes follow as standbys.
     */
    fun selected(): List<String> {
        val out = ArrayList<String>(2)
        val custom = Prefs.customServer()
        if (custom.isNotEmpty()) out += Prefs.normalize(custom)
        val raw = Prefs.string(KEY_SELECTED, "")
        val list = raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (list.isNotEmpty()) {
            for (host in list) {
                val normalized = Prefs.normalize(host)
                if (normalized !in out) out += normalized
            }
            return out
        }
        // Configurations written before the node page existed stored one host.
        val legacy = Prefs.normalize(Prefs.server())
        if (legacy !in out) out += legacy
        return out
    }

    fun saveSelected(urls: List<String>) {
        val cleaned = urls.map { Prefs.normalize(it) }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_SELECTED)
        Prefs.putString(KEY_SELECTED, cleaned.joinToString("\n"))
        Prefs.putLong(KEY_SELECTED_AT, System.currentTimeMillis())
        synchronized(deadUntil) { deadUntil.clear() }
    }

    fun selectedAt(): Long = Prefs.long(KEY_SELECTED_AT, 0L)

    /** Stable identity of the whole host list, used as the segment cache key. */
    fun selectionKey(): String = selected().joinToString("|")

    // ---- failover -----------------------------------------------------------

    private val deadUntil = Collections.synchronizedMap(HashMap<String, Long>())

    /** Hosts ready to be tried now, i.e. those not in their failure cooldown. */
    private fun candidates(hosts: List<String>): List<String> {
        val now = android.os.SystemClock.elapsedRealtime()
        val ready = hosts.filter { (deadUntil[it] ?: 0L) <= now }
        // Everything is cooling down: try them all rather than giving up.
        return ready.ifEmpty { hosts }
    }

    /**
     * Runs [block] against each configured host until one answers. A host that
     * fails is put in a short cooldown so the next call does not pay its
     * timeout again, and a standby that wins is promoted to primary.
     *
     * Returns null only when every host failed.
     */
    fun <T> withFailover(block: (String) -> T?): T? {
        val hosts = selected()
        for (host in candidates(hosts)) {
            val result = runCatching { block(host) }.getOrNull()
            if (result != null) {
                synchronized(deadUntil) { deadUntil.remove(host) }
                promote(host, hosts)
                return result
            }
            synchronized(deadUntil) {
                deadUntil[host] = android.os.SystemClock.elapsedRealtime() + DEAD_COOLDOWN_MS
            }
            Env.warn("server: $host failed")
        }
        return null
    }

    /** How long a non-empty answer is waited for before accepting "no data". */
    private const val FETCH_WAIT_MS = 6_000L

    /**
     * Asks every configured host at once and returns the **first non-empty**
     * answer, not the last one.
     *
     * The mirrors are not synchronised: one node answers `200 []` for a video
     * two others know, and a slow node took five seconds to say so. Waiting for
     * all of them made the vote icon appear seconds after the video started, so
     * the fastest node with data now wins the race and the rest are ignored.
     *
     * An empty answer is only accepted when every node failed to find anything,
     * because "no segments at all" is also a valid answer.
     */
    fun <T> firstNonEmpty(block: (String) -> List<T>?): List<T>? {
        val hosts = candidates(selected())
        if (hosts.isEmpty()) return null
        if (hosts.size == 1) {
            val only = hosts[0]
            val value = runCatching { block(only) }.getOrNull()
            if (value == null) markDead(only) else markAlive(only)
            return value
        }

        val lock = Object()
        var winner: List<T>? = null
        var winnerHost: String? = null
        var fallback: List<T>? = null
        var remaining = hosts.size
        val failures = BooleanArray(hosts.size)

        for ((index, host) in hosts.withIndex()) {
            val thread = Thread {
                val value = runCatching { block(host) }.getOrNull()
                synchronized(lock) {
                    when {
                        value == null -> failures[index] = true
                        value.isNotEmpty() -> {
                            if (winner == null) {
                                winner = value
                                winnerHost = host
                            }
                        }
                        fallback == null -> fallback = value
                    }
                    remaining--
                    lock.notifyAll()
                }
            }
            thread.isDaemon = true
            thread.name = "BiliSB-fetch"
            thread.start()
        }

        synchronized(lock) {
            val deadline = android.os.SystemClock.elapsedRealtime() + FETCH_WAIT_MS
            while (winner == null && remaining > 0) {
                val left = deadline - android.os.SystemClock.elapsedRealtime()
                if (left <= 0L) break
                runCatching { lock.wait(left) }
            }
        }

        for ((index, host) in hosts.withIndex()) {
            when {
                host == winnerHost -> markAlive(host)
                failures[index] -> markDead(host)
                else -> markAlive(host)
            }
        }
        winnerHost?.let { promote(it, selected()) }
        val answer = winner ?: fallback
        if (answer == null) Env.warn("server: no node answered (${hosts.size} asked)")
        else if (answer.isEmpty()) Env.log("server: no node has data (${hosts.size} asked)")
        return answer
    }

    private fun markDead(host: String) {
        synchronized(deadUntil) {
            deadUntil[host] = android.os.SystemClock.elapsedRealtime() + DEAD_COOLDOWN_MS
        }
    }

    private fun markAlive(host: String) {
        synchronized(deadUntil) { deadUntil.remove(host) }
    }

    /** Moves the host that answered to the front of the saved node list. */
    private fun promote(host: String, hosts: List<String>) {
        // Only the saved node selection is reordered: the custom host from the
        // settings page must not be baked into the node list.
        val nodes = savedNodes()
        val index = nodes.indexOf(host)
        if (index <= 0) return
        val promoted = nodes.toMutableList()
        promoted.removeAt(index)
        promoted.add(0, host)
        saveSelected(promoted)
        Env.log("server: promoted $host")
    }

    /** The node list the user selected on the server page, without the custom host. */
    private fun savedNodes(): List<String> {
        val raw = Prefs.string(KEY_SELECTED, "")
        val list = raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (list.isNotEmpty()) return list.map { Prefs.normalize(it) }
        return listOf(Prefs.normalize(Prefs.server()))
    }

    fun label(node: Node): String = buildString {
        append(node.owner.ifEmpty { "未知提供者" })
        if (node.region.isNotEmpty()) append(" · ").append(node.region)
    }

    /** Human description of how a node looks right now. */
    fun stateText(node: Node): String = when {
        !node.alive -> "不可用"
        node.latency in 0..199 -> "快速"
        node.latency in 200..499 -> "一般"
        else -> "较慢"
    }
}
