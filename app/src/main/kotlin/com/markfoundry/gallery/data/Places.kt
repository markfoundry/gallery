package com.markfoundry.gallery.data

import android.content.Context
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.domain.GeoPoint
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.domain.Trip
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.ScanJob
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.floor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/*
 * Places for Memories (design 5.37): worked out on the phone from the photos' own GPS tags, never by asking a geocoder over
 * the network (so there is none).
 *
 * Where a location comes from: Android stopped indexing photo locations in MediaStore in API 29 (its LATITUDE and
 * LONGITUDE columns are always null), so [PlaceIndex] reads the GPS tags of each photo's EXIF once, with
 * ACCESS_MEDIA_LOCATION (without it Android hands out the file with GPS removed, and the index stays empty), and keeps
 * them in one small file in app storage (24 bytes a photo; backups exclude the whole files domain). Videos are not
 * read: their metadata parse costs ten times a photo's, and a trip takes in a day's videos by date anyway.
 *
 * How a trip gets its name, first match wins ([PlaceNames.name]):
 * 1. The nearest city in the offline table [CityTable], when the app ships it (`assets/places/cities15000.txt`, see
 *    docs/places.md: GeoNames, CC BY 4.0). Not bundled yet: no downloads in this build.
 * 2. The trip's own folder, when most of its photos sit in one folder that a person named ("Coorg 2026") rather than
 *    a camera or an app ("Camera", "100ANDRO", "WhatsApp Images").
 * 3. No name: the screen says "Weekend away" or "4 days away", and the detail shows the distance from home.
 * Coordinates are only rounded to group places (0.1 degree cells in `Trips`); they are never shown as a name:
 * "12.4° N, 75.7° E" names no place a person knows.
 */

/** One row of the offline city table. */
data class City(val name: String, val country: String, val point: GeoPoint, val population: Int)

/** Nearest city, over a one-degree grid of buckets. */
class CityTable(cities: List<City>) {
    private val buckets = HashMap<Long, MutableList<City>>()
    val size: Int = cities.size

    init {
        for (c in cities) buckets.getOrPut(bucket(c.point.lat, c.point.lon)) { ArrayList() }.add(c)
    }

    /** The closest city within [maxKm], or null. Ties go to the bigger city. */
    fun nearest(p: GeoPoint, maxKm: Double = NEAR_KM): City? {
        var best: City? = null
        var bestKm = maxKm
        val row = floor(p.lat).toInt()
        val col = floor(p.lon).toInt()
        for (dr in -1..1) for (dc in -1..1) {
            val c = Math.floorMod(col + dc + 180, 360) - 180
            val list = buckets[key(row + dr, c)] ?: continue
            for (city in list) {
                val km = GeoPoint.distanceKm(p, city.point)
                if (km < bestKm || (km == bestKm && best != null && city.population > best.population)) {
                    best = city
                    bestKm = km
                }
            }
        }
        return best
    }

    private fun bucket(lat: Double, lon: Double) = key(floor(lat).toInt(), floor(lon).toInt())

    private fun key(row: Int, col: Int): Long = (row.toLong() shl 32) or (col.toLong() and 0xffffffffL)

    companion object {
        /** A photo this far from every city in the table gets no city name. */
        const val NEAR_KM = 60.0
        const val ASSET = "places/cities15000.txt"

        /**
         * GeoNames `cities15000.txt` rows (tab separated: id, name, ascii name, alternate names, latitude, longitude,
         * feature class and code, country, ..., population at column 15), or a compact "name, latitude, longitude,
         * country, population" with tabs. Bad rows are skipped.
         */
        fun parse(lines: Sequence<String>): CityTable {
            val out = ArrayList<City>()
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#")) continue
                val f = line.split('\t')
                val city = when {
                    f.size >= 15 -> row(f[1], f[4], f[5], f[8], f[14])
                    f.size >= 3 -> row(f[0], f[1], f[2], f.getOrElse(3) { "" }, f.getOrElse(4) { "0" })
                    else -> null
                }
                if (city != null) out += city
            }
            return CityTable(out)
        }

        private fun row(name: String, lat: String, lon: String, country: String, population: String): City? {
            val la = lat.toDoubleOrNull() ?: return null
            val lo = lon.toDoubleOrNull() ?: return null
            if (name.isBlank() || !MediaFormat.validLocation(la, lo)) return null
            return City(name.trim(), country.trim(), GeoPoint(la, lo), population.trim().toIntOrNull() ?: 0)
        }

        /** The table from the app's assets, or null when this build does not ship it. Call off the main thread. */
        fun load(context: Context): CityTable? = runCatching {
            context.assets.open(ASSET).bufferedReader().useLines { parse(it) }
        }.getOrNull()?.takeIf { it.size > 0 }
    }
}

/** Trip names from what the phone already knows (see the file comment for the order). */
object PlaceNames {
    /** Most of a trip's photos must share the folder for it to name the trip. */
    const val FOLDER_SHARE = 0.6

    private val generic = setOf(
        "camera", "dcim", "pictures", "photos", "images", "image", "screenshots", "screenshot", "download", "downloads",
        "whatsapp images", "whatsapp video", "whatsapp", "telegram", "telegram images", "instagram", "snapchat", "facebook",
        "messenger", "signal", "restored", "edited", "edits", "export", "exports", "videos", "movies", "video", "media",
        "sent", "received", "bluetooth", "shared", "other", "photo", "gallery", "raw", "portrait", "panorama", "burst",
        "snapseed", "lightroom", "picsart", "vsco", "camera roll", "recent", "all", "new folder", "untitled",
    )

    /** "100ANDRO", "101MSDCF", "IMG_", "DSC0012", "2026", "2026-12": names a device or a date, not a place. */
    private val machine = Regex("""^(\d{3}[A-Z_]{0,5}|[A-Z]{2,5}(_\d*|\d+)|\d{4}([-_ .]\d{1,2}){0,2})$""")

    fun isGenericFolder(name: String): Boolean {
        val n = name.trim()
        return n.length < 2 || n.lowercase(Locale.ROOT) in generic || machine.matches(n)
    }

    /** The folder most of [items] sit in, when a person named it. */
    fun folderName(items: List<MediaItem>): String? {
        if (items.isEmpty()) return null
        val (bucket, count) = items.groupingBy { it.bucket.trim() }.eachCount().maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            ?.toPair() ?: return null
        return bucket.takeIf { count >= items.size * FOLDER_SHARE && !isGenericFolder(it) }
    }

    fun name(trip: Trip, cities: CityTable?): String? = cities?.nearest(trip.center)?.name ?: folderName(trip.items)
}

/**
 * Where each photo was taken, sorted by id for a binary search: no boxing, 24 bytes a photo. A photo that was read
 * and has no location keeps NaN, so it is not read again until it changes ([modifiedSec]).
 */
class LocationTable private constructor(
    private val ids: LongArray,
    private val mods: LongArray,
    private val lats: FloatArray,
    private val lons: FloatArray,
    /** Bumped on every change; cheap equality for caches. */
    val version: Long,
) {
    val size: Int get() = ids.size
    val located: Int get() = lats.count { !it.isNaN() }

    operator fun get(id: Long): GeoPoint? {
        val i = ids.binarySearch(id)
        if (i < 0 || lats[i].isNaN()) return null
        return GeoPoint(lats[i].toDouble(), lons[i].toDouble())
    }

    /** True when [item] was read in its current version. */
    fun knows(item: MediaItem): Boolean {
        val i = ids.binarySearch(item.id)
        return i >= 0 && mods[i] == item.modifiedSec
    }

    /** True when the table holds an id that is not in [keep] any more (a photo deleted or moved to the Vault). */
    fun hasOthers(keep: Set<Long>): Boolean = ids.any { it !in keep }

    /** This table with [read] added or replaced, keeping only ids in [keep] (null keeps all). */
    fun merge(read: Map<Long, Entry>, keep: Set<Long>?, version: Long = this.version + 1): LocationTable {
        val all = HashMap<Long, Entry>(ids.size + read.size)
        for (i in ids.indices) if (keep == null || ids[i] in keep) all[ids[i]] = Entry(mods[i], lats[i], lons[i])
        all.putAll(read)
        return of(all, version)
    }

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream(HEADER + ids.size * ROW)
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(ids.size)
            for (i in ids.indices) {
                out.writeLong(ids[i])
                out.writeLong(mods[i])
                out.writeFloat(lats[i])
                out.writeFloat(lons[i])
            }
        }
        return bytes.toByteArray()
    }

    /** [lat] and [lon] are NaN for a photo without a location. */
    data class Entry(val modifiedSec: Long, val lat: Float, val lon: Float) {
        companion object {
            fun none(modifiedSec: Long) = Entry(modifiedSec, Float.NaN, Float.NaN)
        }
    }

    companion object {
        private const val MAGIC = 0x4c4f4331 // "LOC1"
        private const val HEADER = 8
        private const val ROW = 24

        val EMPTY = LocationTable(LongArray(0), LongArray(0), FloatArray(0), FloatArray(0), 0)

        fun of(entries: Map<Long, Entry>, version: Long = 1): LocationTable {
            val ids = entries.keys.toLongArray().also { it.sort() }
            val mods = LongArray(ids.size)
            val lats = FloatArray(ids.size)
            val lons = FloatArray(ids.size)
            for (i in ids.indices) {
                val e = entries.getValue(ids[i])
                mods[i] = e.modifiedSec
                lats[i] = e.lat
                lons[i] = e.lon
            }
            return LocationTable(ids, mods, lats, lons, version)
        }

        /** Null for anything that is not a whole table written by [encode]. */
        fun decode(bytes: ByteArray): LocationTable? = runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                if (input.readInt() != MAGIC) return null
                val n = input.readInt()
                if (n < 0 || bytes.size != HEADER + n * ROW) return null
                val ids = LongArray(n)
                val mods = LongArray(n)
                val lats = FloatArray(n)
                val lons = FloatArray(n)
                for (i in 0 until n) {
                    ids[i] = input.readLong()
                    mods[i] = input.readLong()
                    lats[i] = input.readFloat()
                    lons[i] = input.readFloat()
                }
                // Written sorted; a file that is not is damaged.
                for (i in 1 until n) if (ids[i] <= ids[i - 1]) return null
                LocationTable(ids, mods, lats, lons, 1)
            }
        }.getOrNull()
    }
}

/**
 * One pass of the location index, pure (the file, EXIF and the pacer come in as functions): reads the photos [start] does
 * not know, newest first, [batch] at a time with a save after each, and stops when the pacer says so (the phone said pause,
 * or a newer list arrived). What was read is always saved.
 */
internal object PlacePass {
    /** Photos read between saves (and between rebuilds of the trips). */
    const val BATCH = 1_000

    fun hasWork(items: List<MediaItem>, table: LocationTable): Boolean = items.any { !it.isVideo && !table.knows(it) }

    fun run(
        items: List<MediaItem>,
        start: LocationTable,
        read: (MediaItem) -> LocationTable.Entry,
        pacing: Pacing,
        newerArrived: () -> Boolean,
        save: (LocationTable) -> Unit,
        batch: Int = BATCH,
    ): LocationTable {
        val keep = items.mapTo(HashSet(items.size)) { it.id }
        var table = start
        val got = HashMap<Long, LocationTable.Entry>()
        // Asked before anything is read: a phone that is to be left alone costs nothing.
        if (pacing.mayStart()) {
            for (item in items) {
                // A newer list arrived: stop here; the next pass starts from what was read.
                if (newerArrived()) break
                if (item.isVideo || table.knows(item)) continue
                got[item.id] = read(item)
                if (got.size >= batch) {
                    table = table.merge(got, keep)
                    got.clear()
                    save(table)
                }
                if (!pacing.between()) break
            }
        }
        if (got.isNotEmpty() || table.hasOthers(keep)) {
            table = table.merge(got, keep)
            save(table)
        }
        return table
    }
}

/**
 * The location index on this phone: loads its file, then reads the EXIF GPS of photos it has not seen, newest first,
 * one at a time on a background thread, saving as it goes. Never throws. Without ACCESS_MEDIA_LOCATION it deletes its
 * file and stays empty (it would only hold redacted, empty locations). One instance per process.
 */
class PlaceIndex private constructor(private val app: Context) {
    private val file = File(app.filesDir, "places/locations.bin")
    private val scope = CoroutineScope(SupervisorJob() + worker)
    private val _table = MutableStateFlow(LocationTable.EMPTY)
    private val _loaded = MutableStateFlow(false)

    /** Every photo location known so far. */
    val table: StateFlow<LocationTable> = _table.asStateFlow()

    /** False until the saved file was read (or found missing), so a first build does not run without it. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val lock = Any()
    @Volatile private var pending: List<MediaItem>? = null
    private var running = false

    init {
        scope.launch {
            if (Exif.canReadLocation(app)) {
                _table.value = runCatching { file.takeIf { it.isFile }?.readBytes()?.let(LocationTable::decode) }.getOrNull() ?: LocationTable.EMPTY
            } else {
                file.delete()
            }
            _loaded.value = true
        }
    }

    /**
     * Reads what [items] has that the index does not know yet. Calls made while a pass runs are folded into one more
     * pass with the newest list.
     */
    fun sync(items: List<MediaItem>) {
        synchronized(lock) {
            pending = items
            if (running) return
            running = true
        }
        scope.launch { drain() }
    }

    private fun drain() {
        while (true) {
            val items = synchronized(lock) {
                val next = pending
                if (next == null) {
                    running = false
                    return
                }
                pending = null
                next
            }
            runCatching { pass(items) }
        }
    }

    private fun pass(items: List<MediaItem>) {
        if (!Exif.canReadLocation(app)) {
            if (_table.value.size > 0 || file.exists()) {
                file.delete()
                _table.value = LocationTable.EMPTY
            }
            return
        }
        val start = _table.value
        // Places is input and output bound and runs on its own thread, so it is paced but never takes the gate (it would
        // otherwise queue behind, or push out, a scan that needs the CPU). It still obeys the battery, heat and memory
        // rules of an unattended pass; when the phone says pause it stops and the next sync (the next time the app opens
        // a screen that needs places) goes on from what was saved. A pass with nothing new to read costs nothing.
        val newer = { pending != null }
        if (PlacePass.hasWork(items, start)) {
            Perf.paced(JOB, newer) { pacing -> PlacePass.run(items, start, ::readEntry, pacing, newer, ::publish) }
        } else {
            PlacePass.run(items, start, ::readEntry, Pacing.NONE, newer, ::publish)
        }
    }

    private fun publish(table: LocationTable) {
        _table.value = table
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(table.encode())
            tmp.renameTo(file)
        }
    }

    private fun readEntry(item: MediaItem): LocationTable.Entry {
        val latLong = runCatching {
            val uri = MediaStore.setRequireOriginal(item.uri)
            app.contentResolver.openFileDescriptor(uri, "r")?.use { ExifInterface(it.fileDescriptor).latLong }
        }.getOrNull()
        val lat = latLong?.getOrNull(0)
        val lon = latLong?.getOrNull(1)
        return if (lat != null && lon != null && MediaFormat.validLocation(lat, lon)) {
            LocationTable.Entry(item.modifiedSec, lat.toFloat(), lon.toFloat())
        } else {
            LocationTable.Entry.none(item.modifiedSec)
        }
    }

    companion object {
        /** Not a user's scan: it runs by itself whenever a screen needs places, so it obeys an unattended pass's rules. */
        const val JOB_NAME = "Places"
        private val JOB = ScanJob(JOB_NAME, JobPriority.AUTOMATIC)

        /** One low-priority thread: the scan never competes with the grid's thumbnail loads. */
        private val worker = Executors.newSingleThreadExecutor { r ->
            Thread(r, "place-index").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }.asCoroutineDispatcher()

        @Suppress("StaticFieldLeak") // holds the application context only, never an Activity
        @Volatile private var instance: PlaceIndex? = null

        fun get(context: Context): PlaceIndex = instance ?: synchronized(this) {
            instance ?: PlaceIndex(context.applicationContext).also { instance = it }
        }
    }
}
