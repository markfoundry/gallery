package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CameraStats
import com.markfoundry.gallery.domain.DayStat
import com.markfoundry.gallery.domain.FolderStat
import com.markfoundry.gallery.domain.FormatStat
import com.markfoundry.gallery.domain.LibraryStats
import com.markfoundry.gallery.domain.NamedCount
import com.markfoundry.gallery.domain.StatsCompute
import com.markfoundry.gallery.domain.StatsTotals
import com.markfoundry.gallery.domain.Streak
import com.markfoundry.gallery.domain.YearStat
import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * What a made Stats result was made from (docs/STATS.md): a fingerprint of everything the numbers depend on. The same
 * library gives the same key in any order; an added, removed, resized, redated, moved or retyped item, another time
 * zone, another day, another version of the numbers or more camera details read gives another. Favourites and names are left out:
 * they show nowhere in the numbers, so toggling a heart does not make them again.
 */
data class StatsKey(val version: Int, val zone: String, val today: Long, val count: Int, val idSum: Long, val dataSum: Long, val details: Long) {
    /** Made from the same library, whatever camera details were read since: only the cameras part of the numbers differs. */
    fun sameLibrary(other: StatsKey): Boolean =
        version == other.version && zone == other.zone && today == other.today && count == other.count && idSum == other.idSum && dataSum == other.dataSum

    companion object {
        /**
         * One pass over [items]; [details] is the [CameraFingerprint] of the camera details read. The number of rows is not
         * enough: a photo edited and read again keeps its one row but has other details. [today] is the epoch day the numbers
         * are made on: what lies after it is counted nowhere by date, so another day is another result.
         */
        fun of(items: List<MediaItem>, zone: ZoneId, details: Long, today: Long): StatsKey {
            var ids = 0L
            var data = 0L
            for (item in items) {
                ids += IndexCheck.mix(item.id)
                var h = item.takenMs
                h = h * 31 + item.dateSource.ordinal
                h = h * 31 + item.sizeBytes
                h = h * 31 + item.modifiedSec
                h = h * 31 + (if (item.isVideo) 1 else 0)
                h = h * 31 + item.mime.hashCode()
                h = h * 31 + item.bucket.hashCode()
                h = h * 31 + item.relativePath.hashCode()
                data += IndexCheck.mix(h xor (item.id shl 32))
            }
            return StatsKey(StatsCompute.VERSION, zone.id, today, items.size, ids, data, details)
        }
    }
}

/** A saved result with the key it was made for. */
data class CachedStats(val key: StatsKey, val stats: LibraryStats) {
    /** Made for exactly this library: nothing to do. Otherwise it is only a first picture while the new one is made. */
    fun matches(now: StatsKey): Boolean = key == now
}

/**
 * The last Stats result on disk (`stats-cache.json`, a cache like the library index: deleting it only costs a moment
 * the next time Stats opens). Written through a temp file and a rename. A missing, damaged or other-version file is no
 * cache, never an error.
 */
class StatsCacheFile(private val file: File) {
    fun load(): CachedStats? = try {
        if (file.isFile) StatsCodec.decode(file.readText()) else null
    } catch (_: Exception) {
        null
    }

    fun save(key: StatsKey, stats: LibraryStats) {
        DurableJson.write(file, StatsCodec.encode(key, stats))
    }

    companion object {
        const val FILE_NAME = "stats-cache.json"
    }
}

/** [LibraryStats] and its key as JSON. Arrays of numbers where there are many (days), so 7,000 days stay about 100 KB. */
internal object StatsCodec {
    fun encode(key: StatsKey, s: LibraryStats): String = JSONObject()
        .put("version", key.version)
        .put(
            "key",
            JSONObject().put("zone", key.zone).put("today", key.today).put("count", key.count).put("idSum", key.idSum).put("dataSum", key.dataSum).put("details", key.details),
        )
        .put("totals", JSONArray(listOf(s.totals.photos, s.totals.videos, s.totals.photoBytes, s.totals.videoBytes)))
        .put("years", JSONArray(s.years.map { JSONArray(listOf(it.year, it.photos, it.videos, it.bytes)) }))
        .put("undated", s.undated)
        .put("days", JSONArray(s.days.flatMap { listOf(it.epochDay, it.count) }))
        .put("busiest", s.busiestDay?.let { JSONArray(listOf(it.epochDay, it.count)) } ?: JSONObject.NULL)
        .put("streak", s.longestStreak?.let { JSONArray(listOf(it.startDay, it.days)) } ?: JSONObject.NULL)
        .put("current", s.currentStreak)
        .put("hours", JSONArray(s.hours))
        .put("folders", JSONArray(s.folders.map { JSONArray(listOf(it.key, it.name, it.count, it.bytes)) }))
        .put("formats", JSONArray(s.formats.map { JSONArray(listOf(it.label, it.count, it.bytes)) }))
        .put(
            "cameras",
            JSONObject()
                .put("read", s.cameras.read).put("eligible", s.cameras.eligible)
                .put("devices", JSONArray(s.cameras.devices.map { JSONArray(listOf(it.name, it.count)) }))
                .put("lenses", JSONArray(s.cameras.lenses.map { JSONArray(listOf(it.name, it.count)) })),
        )
        .toString()

    fun decode(text: String): CachedStats? = try {
        val o = JSONObject(text)
        if (o.getInt("version") != StatsCompute.VERSION) {
            null
        } else {
            val k = o.getJSONObject("key")
            val key = StatsKey(StatsCompute.VERSION, k.getString("zone"), k.getLong("today"), k.getInt("count"), k.getLong("idSum"), k.getLong("dataSum"), k.getLong("details"))
            val t = o.getJSONArray("totals")
            val days = o.getJSONArray("days")
            val cam = o.getJSONObject("cameras")
            CachedStats(
                key,
                LibraryStats(
                    totals = StatsTotals(t.getInt(0), t.getInt(1), t.getLong(2), t.getLong(3)),
                    years = rows(o.getJSONArray("years")) { YearStat(it.getInt(0), it.getInt(1), it.getInt(2), it.getLong(3)) },
                    undated = o.getInt("undated"),
                    days = (0 until days.length() step 2).map { DayStat(days.getLong(it), days.getInt(it + 1)) },
                    busiestDay = o.optJSONArray("busiest")?.let { DayStat(it.getLong(0), it.getInt(1)) },
                    longestStreak = o.optJSONArray("streak")?.let { Streak(it.getLong(0), it.getInt(1)) },
                    currentStreak = o.getInt("current"),
                    hours = o.getJSONArray("hours").let { h -> (0 until h.length()).map(h::getInt) }.also { require(it.size == 24) },
                    folders = rows(o.getJSONArray("folders")) { FolderStat(it.getString(0), it.getString(1), it.getInt(2), it.getLong(3)) },
                    formats = rows(o.getJSONArray("formats")) { FormatStat(it.getString(0), it.getInt(1), it.getLong(2)) },
                    cameras = CameraStats(
                        cam.getInt("read"), cam.getInt("eligible"),
                        rows(cam.getJSONArray("devices")) { NamedCount(it.getString(0), it.getInt(1)) },
                        rows(cam.getJSONArray("lenses")) { NamedCount(it.getString(0), it.getInt(1)) },
                    ),
                ),
            )
        }
    } catch (_: Exception) {
        null
    }

    private fun <T> rows(a: JSONArray, make: (JSONArray) -> T): List<T> = (0 until a.length()).map { make(a.getJSONArray(it)) }
}
