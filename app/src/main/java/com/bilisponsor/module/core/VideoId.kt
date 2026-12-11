package com.bilisponsor.module.core

/**
 * Resolves `bvid + cid` for the player that owns a seek widget.
 *
 * Two host objects lead to the same [PlayerDataSource]; whichever is populated
 * wins:
 *   PlayerContainer#getPlayerParams()
 *     -> PlayerParamsV2#getPlayerDataSource()
 *   PlayerContainer#getVideoPlayDirectorService()
 *     -> IVideosPlayDirectorService#getPlayerDataSource()
 *
 * From the data source (the host's own getters, never protobuf):
 *   PlayerDataSource#getVideoCount()/getVideo(i)
 *     -> Video#getCurrentIndex()
 *     -> PlayerDataSource#getVideoItem(Video, index)
 *        -> Video$PlayableParams#getDisplayParams()
 *           -> Video$DisplayParams#getAvid()/getCid()
 *
 * `DisplayParams` carries the numeric avid only, so the bvid is derived with
 * the well known av->bv conversion. Some builds put a bvid straight into
 * `Video#getId()`, which is preferred when it looks like one.
 *
 * A data source may hold several videos (preloaded next part, float player,
 * ...). [mediaId] — the id of the item the player core is actually playing —
 * is used to pick the matching one; without it the first resolved video wins.
 */
object VideoId {

    class Identity(val bvid: String, val cid: Long, val avid: Long = 0L) {
        val key: String get() = "$bvid:$cid"
    }

    private class Candidate(val bvid: String, val cid: Long, val avid: Long)

    /** Numeric identity the 9.22 player exposes through `MediaItem#getId()`. */
    class MediaRef(val avid: Long, val cid: Long)

    /**
     * `MediaItem#getId()` is `"<avid>+<cid>"` in this build (and a bare id in
     * others). Only the combined form is useful: the cid must match.
     */
    fun parseMediaId(mediaId: String?): MediaRef? {
        val id = mediaId?.trim().orEmpty()
        if (id.isEmpty()) return null
        val plus = id.indexOf('+')
        if (plus <= 0 || plus >= id.length - 1) return null
        val avid = id.substring(0, plus).trim().toLongOrNull() ?: return null
        val cid = id.substring(plus + 1).trim().toLongOrNull() ?: return null
        if (avid <= 0L || cid <= 0L) return null
        return MediaRef(avid, cid)
    }

    /** The classic BV encoding only covers ids below 58^6. */
    fun smallAvidBvid(avid: Long): String? =
        if (avid in 1 until 38_068_692_544L) Prefs.av2bv(avid) else null

    fun fromContainer(container: Any?, mediaId: String? = null): Identity? {
        if (container == null) {
            note { "identity: container is null" }
            return null
        }

        val sources = sourcesOf(container)
        if (sources.isEmpty()) {
            note { "identity: no data source on ${container.javaClass.name}" }
            return null
        }

        val candidates = ArrayList<Candidate>(4)
        for (source in sources) candidates += collect(source)
        if (candidates.isEmpty()) {
            note {
                "identity: no candidate; " +
                    sources.joinToString(" | ") { "source=${it.javaClass.name} ${traceOf(it)}" }
            }
            return null
        }

        val wanted = wantedId(mediaId)
        if (wanted != null) {
            candidates.firstOrNull { it.bvid.equals(wanted, ignoreCase = true) }
                ?.let { return Identity(it.bvid, it.cid, it.avid) }
            val wantedAid = aidOf(mediaId)
            if (wantedAid > 0L) {
                candidates.firstOrNull { it.avid == wantedAid }
                    ?.let { return Identity(it.bvid, it.cid, it.avid) }
            }
            candidates.firstOrNull { it.cid.toString() == wanted }
                ?.let { return Identity(it.bvid, it.cid, it.avid) }
        }

        val first = candidates.first()
        return Identity(first.bvid, first.cid, first.avid)
    }

    /** Every place in this build that hands out the player's data source. */
    private fun sourcesOf(container: Any): List<Any> {
        val out = ArrayList<Any>(2)
        val params = Reflect.noArg(container, "getPlayerParams")
        Reflect.noArg(params, "getPlayerDataSource")?.let { out += it }
        val director = Reflect.noArg(container, "getVideoPlayDirectorService")
        val fromDirector = Reflect.noArg(director, "getPlayerDataSource")
        if (fromDirector != null && out.none { it === fromDirector }) out += fromDirector
        return out
    }

    /** One log line with every identity source, for diagnosing a build. */
    fun describe(container: Any?, mediaId: String?): String {
        if (container == null) return "identity: container=null media=$mediaId"
        val params = Reflect.noArg(container, "getPlayerParams")
        val paramsSource = Reflect.noArg(params, "getPlayerDataSource")
        val director = Reflect.noArg(container, "getVideoPlayDirectorService")
        val directorSource = Reflect.noArg(director, "getPlayerDataSource")
        val video = Reflect.noArg(director, "getCurrentVideo")
        val extra = Reflect.noArg(video, "getExtra")
        return buildString {
            append("identity probe: container=").append(container.javaClass.simpleName)
            append(" params=").append(params?.javaClass?.simpleName)
            append(" paramsSource=").append(paramsSource?.javaClass?.name)
            append(" director=").append(director?.javaClass?.name)
            append(" directorSource=").append(directorSource?.javaClass?.name)
            append(" video=").append(video?.javaClass?.name)
            append(" videoId=").append(Reflect.asString(Reflect.noArg(video, "getId")))
            append(" extra=").append(extra?.javaClass?.name)
            append(" extraText=").append(extra?.toString()?.take(160))
            append(" media=").append(mediaId)
        }
    }

    private fun collect(dataSource: Any): List<Candidate> {
        val videoCount = Reflect.asInt(Reflect.noArg(dataSource, "getVideoCount")) ?: 0
        val out = ArrayList<Candidate>(videoCount.coerceIn(0, 8))
        for (i in 0 until videoCount.coerceIn(0, 32)) {
            val video = Reflect.call(dataSource, "getVideo", i) ?: continue
            val index = Reflect.asInt(Reflect.noArg(video, "getCurrentIndex")) ?: 0
            val playable = Reflect.call(dataSource, "getVideoItem", video, index) ?: continue
            val display = Reflect.noArg(playable, "getDisplayParams")
            out.add(fromDisplayParams(display, video) ?: continue)
        }
        return out
    }

    /** One line naming every step that produced nothing, for the log. */
    private fun traceOf(dataSource: Any): String {
        val count = Reflect.asInt(Reflect.noArg(dataSource, "getVideoCount")) ?: -1
        val parts = ArrayList<String>(4)
        parts += "videoCount=$count"
        for (i in 0 until count.coerceIn(0, 3)) {
            val video = Reflect.call(dataSource, "getVideo", i)
            if (video == null) {
                parts += "video[$i]=null"
                continue
            }
            val index = Reflect.asInt(Reflect.noArg(video, "getCurrentIndex")) ?: -1
            val id = Reflect.asString(Reflect.noArg(video, "getId"))
            val playable = Reflect.call(dataSource, "getVideoItem", video, index)
            val display = Reflect.noArg(playable, "getDisplayParams")
            val cid = Reflect.asLong(Reflect.noArg(display, "getCid"))
            val avid = Reflect.asLong(Reflect.noArg(display, "getAvid"))
            parts += "video[$i]{id=$id index=$index playable=${playable != null} " +
                "display=${display?.javaClass?.name ?: "null"} cid=$cid avid=$avid}"
        }
        return parts.joinToString(" ")
    }

    private var lastNoteAt = 0L

    /** Identity failures repeat every tick; keep them to one line every few seconds. */
    private fun note(message: () -> String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastNoteAt < 5_000L) return
        lastNoteAt = now
        Env.log(message())
    }

    private fun fromDisplayParams(display: Any?, video: Any?): Candidate? {
        if (display == null) return null
        val cid = Reflect.asLong(Reflect.noArg(display, "getCid")) ?: 0L
        if (cid <= 0L) return null
        val avid = Reflect.asLong(Reflect.noArg(display, "getAvid")) ?: 0L
        val bvid = bvidOf(video) ?: Prefs.av2bv(avid) ?: return null
        return Candidate(bvid, cid, avid)
    }

    /** `Video#getId()` may be a bvid or an aid encoded as text. */
    private fun bvidOf(video: Any?): String? {
        val id = Reflect.asString(Reflect.noArg(video, "getId"))?.trim().orEmpty()
        if (id.isEmpty()) return null
        return if (isBv(id)) id else null
    }

    private fun isBv(value: String): Boolean =
        value.length >= 12 && value.startsWith("BV", ignoreCase = true)

    /** The media id as a bvid when it already is one. */
    private fun wantedId(mediaId: String?): String? {
        val id = mediaId?.trim().orEmpty()
        return if (isBv(id)) id else null
    }

    private fun aidOf(mediaId: String?): Long {
        val id = mediaId?.trim().orEmpty()
        if (id.isEmpty()) return 0L
        if (isBv(id)) return 0L
        val digits = id.removePrefix("av").removePrefix("AV")
        return digits.toLongOrNull() ?: 0L
    }
}
