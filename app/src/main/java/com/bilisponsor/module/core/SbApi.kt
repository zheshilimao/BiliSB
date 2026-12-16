package com.bilisponsor.module.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * hanydd/BilibiliSponsorBlock protocol, as used by BiliRoamingX.
 *
 * The precise endpoint (`/api/skipSegments?videoID=&cid=`) is tried first, then
 * the older hash-prefix endpoint as a fallback.
 */
object SbApi {

    private val headers = mapOf(
        "accept" to "application/json",
        "origin" to "BiliSB",
    )

    /** One skippable segment. */
    class Segment(
        val startMs: Long,
        val endMs: Long,
        val category: String,
        val uuid: String,
        var votes: Int,
    )

    class NetworkException(message: String) : Exception(message)

    /**
     * `aid -> bvid`. The 9.22 player only exposes `MediaItem#getId()`, which is
     * `"<avid>+<cid>"`; bilibili's BV encoding no longer covers these ids, so the
     * official view endpoint is asked once per video (the result is cached).
     */
    fun resolveBvid(avid: Long): String? {
        if (avid <= 0L) return null
        val body = Http.get(
            url = "https://api.bilibili.com/x/web-interface/view?aid=$avid",
            headers = mapOf(
                "user-agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36",
                "referer" to "https://www.bilibili.com",
            ),
        ) ?: return null
        return runCatching {
            val data = JSONObject(body).optJSONObject("data") ?: return null
            data.optString("bvid").takeIf { it.startsWith("BV") }
        }.getOrNull()
    }

    /**
     * Fetches the segments for one video, trying every configured host.
     *
     * A host that answers with an empty list stops the search in BRX, but the
     * community mirrors are not fully synchronised: one node returned `200 []`
     * for a video that two others knew. So an empty answer is only accepted
     * after every node has been asked.
     */
    fun fetchSegments(bvid: String, cid: Long): List<Segment> {
        val result = Servers.firstNonEmpty { server ->
            val base = if (server.contains("/api/skipSegments")) server else "$server/api/skipSegments"
            val precise = Http.get(
                url = "$base?videoID=${Http.encode(bvid)}&cid=$cid&actionTypes=%5B%22skip%22%5D",
                headers = headers,
            )
            val body = precise ?: run {
                val prefix = Prefs.sha256(bvid).take(4)
                Http.get(url = "$base/$prefix", headers = headers)
            }
            body?.let { parse(it, bvid, cid) }
        }
        return result ?: throw NetworkException("request failed")
    }

    private fun parse(body: String, bvid: String, cid: Long): List<Segment> {
        val payload = try {
            JSONArray(body)
        } catch (t: Throwable) {
            throw NetworkException("bad payload")
        }
        val result = ArrayList<Segment>()

        fun add(item: JSONObject?) {
            item ?: return
            if (!item.optString("actionType").equals("skip", ignoreCase = true)) return
            val range = item.optJSONArray("segment") ?: return
            if (range.length() < 2) return
            val startValue = range.optDouble(0, Double.NaN)
            val endValue = range.optDouble(1, Double.NaN)
            if (startValue.isNaN() || endValue.isNaN()) return
            val start = (startValue * 1000).toLong()
            val end = (endValue * 1000).toLong()
            if (end <= start || start < 0) return
            val segmentCid = item.optString("cid")
            if (segmentCid.isNotEmpty() && segmentCid != cid.toString()) return
            result += Segment(
                startMs = start,
                endMs = end,
                category = item.optString("category"),
                uuid = item.optString("UUID"),
                votes = item.optInt("votes"),
            )
        }

        for (i in 0 until payload.length()) {
            val entry = payload.optJSONObject(i) ?: continue
            val grouped = entry.optJSONArray("segments")
            if (grouped != null) {
                if (entry.optString("videoID") != bvid) continue
                for (j in 0 until grouped.length()) add(grouped.optJSONObject(j))
            } else {
                add(entry)
            }
        }
        result.sortBy { it.startMs }
        return result
    }

    // ---- reporting --------------------------------------------------------

    fun vote(uuid: String, type: Int): Boolean {
        if (uuid.isBlank()) return false
        var host = ""
        val result = Servers.withFailover { server ->
            host = server
            val url = "$server/api/voteOnSponsorTime" +
                "?UUID=${Http.encode(uuid)}" +
                "&userID=${Http.encode(Prefs.privateUserId())}" +
                "&type=$type"
            Http.post(url, "", headers)
        }
        // 服务端对**不计数**的投票也回 `200` + 空体（非 VIP 且没提交过同类片段时
        // `ableToVote` 为 false，静默丢弃），所以这里只能记日志，成功与否要看回读的票数。
        Env.log("vote: uuid=$uuid type=$type host=$host body=${result?.take(120)}")
        return result != null
    }

    fun reportView(uuid: String): Boolean {
        if (uuid.isBlank()) return false
        val result = Servers.withFailover { server ->
            val url = "$server/api/viewedVideoSponsorTime?UUID=${Http.encode(uuid)}"
            Http.post(url, "", headers)
        }
        return result != null
    }

    fun submit(
        bvid: String,
        cid: Long,
        startMs: Long,
        endMs: Long,
        category: String,
        videoDurationMs: Long,
    ): Boolean {
        val payload = JSONObject().apply {
            put("videoID", bvid)
            put("cid", cid.toString())
            put("userID", Prefs.privateUserId())
            put("userAgent", "BiliSB/1.0")
            put("videoDuration", (videoDurationMs / 1000.0))
            put(
                "segments",
                JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("segment", JSONArray().apply {
                                put(startMs / 1000.0)
                                put(endMs / 1000.0)
                            })
                            put("category", category)
                            put("actionType", "skip")
                        },
                    )
                },
            )
        }
        val result = Servers.withFailover { server ->
            Http.post("$server/api/skipSegments", payload.toString(), headers)
        }
        return result != null
    }

    // ---- stats ------------------------------------------------------------

    class UserInfo(
        val userName: String,
        val viewCount: Int,
        val minutesSaved: Double,
        val segmentCount: Int,
    )

    fun userInfo(): UserInfo? {
        val values = "[\"userName\",\"viewCount\",\"minutesSaved\",\"segmentCount\"]"
        val body = Servers.withFailover { server ->
            Http.get(
                "$server/api/userInfo" +
                    "?publicUserID=${Http.encode(Prefs.publicUserId())}" +
                    "&values=${Http.encode(values)}",
                headers,
            )
        } ?: return null
        if (body.isBlank()) return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (json.has("error")) return null
        return UserInfo(
            userName = json.optString("userName"),
            viewCount = json.optInt("viewCount"),
            minutesSaved = json.optDouble("minutesSaved", 0.0),
            segmentCount = json.optInt("segmentCount"),
        )
    }

    fun communityStats(): String? {
        val body = Servers.withFailover { server ->
            Http.get("$server/api/communityStats", headers)
        } ?: return null
        if (body.isBlank()) return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (json.has("error")) return null

        val builder = StringBuilder()
        json.optJSONObject("totals")?.let { totals ->
            builder.append(
                "今日全站：跳过 ${totals.optInt("skips")} 次，节省 " +
                    formatDuration(totals.optLong("savedMs")),
            )
        }
        appendBoard(builder, json, "topSaved", "今日节省榜") { item ->
            formatDuration(item.optLong("savedMs"))
        }
        appendBoard(builder, json, "topSubmissions", "今日贡献榜") { item ->
            "${item.optInt("submissions")} 个"
        }
        return builder.toString().trim().ifEmpty { null }
    }

    private fun appendBoard(
        builder: StringBuilder,
        json: JSONObject,
        key: String,
        title: String,
        value: (JSONObject) -> String,
    ) {
        val array = json.optJSONArray(key) ?: return
        if (array.length() == 0) return
        if (builder.isNotEmpty()) builder.append("\n\n")
        builder.append(title)
        for (i in 0 until minOf(array.length(), 10)) {
            val item = array.optJSONObject(i) ?: continue
            val name = item.optString("userName").ifBlank { item.optString("publicUserID").take(8) }
            builder.append('\n').append(i + 1).append(". ").append(name)
            builder.append("  ").append(value(item))
        }
    }

    fun formatDuration(ms: Long): String {
        val totalSeconds = (ms / 1000).coerceAtLeast(0L)
        val hours = totalSeconds / 3600
        val minutes = totalSeconds % 3600 / 60
        val seconds = totalSeconds % 60
        return when {
            hours > 0L -> "$hours 小时 $minutes 分 $seconds 秒"
            minutes > 0L -> "$minutes 分 $seconds 秒"
            else -> "$seconds 秒"
        }
    }
}
