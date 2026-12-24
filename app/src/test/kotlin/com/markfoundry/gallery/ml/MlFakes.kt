package com.markfoundry.gallery.ml

import java.security.SecureRandom
import java.util.Random
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Synthetic embeddings: identities are random unit vectors in 128-d; a face is identity + noise, normalised. */
class Synth(seed: Long) {
    val rnd = Random(seed)

    fun gaussian(dim: Int = 128) = FloatArray(dim) { rnd.nextGaussian().toFloat() }

    fun unit(dim: Int = 128) = Vec.normalized(gaussian(dim))

    /**
     * Per-dimension noise [sigma]; 0.072 gives noise of length ~0.82, so two faces of one person score
     * about 0.6 and two strangers about 0 +- 0.09, roughly what SFace does on good photos.
     */
    fun face(identity: FloatArray, sigma: Float = 0.072f, extra: FloatArray? = null, extraWeight: Float = 0f): FloatArray {
        val v = FloatArray(identity.size) { identity[it] + sigma * rnd.nextGaussian().toFloat() }
        if (extra != null) for (i in v.indices) v[i] += extraWeight * extra[i]
        return Vec.normalized(v)
    }

    /** An identity that looks like [base]: cosine about [similarity] to it. */
    fun lookalike(base: FloatArray, similarity: Float): FloatArray {
        val r = unit(base.size)
        val d = Vec.dot(r, base)
        val ortho = Vec.normalized(FloatArray(base.size) { r[it] - d * base[it] })
        val s = kotlin.math.sqrt(1f - similarity * similarity)
        return Vec.normalized(FloatArray(base.size) { similarity * base[it] + s * ortho[it] })
    }
}

fun result(embedding: FloatArray, box: Box = Box(0.3f, 0.3f, 0.2f, 0.2f), score: Float = 0.95f) = FaceResult(box, score, 0f, embedding)

/** Box [i] of a photo, so several faces in one photo do not overlap. */
fun slot(i: Int) = Box(0.05f + 0.18f * i, 0.4f, 0.15f, 0.15f)

/** Keystore stand-in: a software AES-GCM key that, like the Keystore, picks its own IV. */
class FakeKeyWrapper : KeyWrapper {
    private var key: SecretKey? = null
    var destroyed = false
    var wraps = 0

    private fun key(): SecretKey = key ?: KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey().also { key = it }

    override fun wrap(plain: ByteArray): ByteArray {
        wraps++
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return c.iv + c.doFinal(plain)
    }

    override fun unwrap(wrapped: ByteArray): ByteArray {
        val k = key ?: throw IllegalStateException("key destroyed")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, wrapped, 0, 12))
        return c.doFinal(wrapped, 12, wrapped.size - 12)
    }

    override fun destroy() {
        key = null
        destroyed = true
    }
}

/** A random data key generated at run time (literal keys would trip the secret scanner). */
fun testCipher() = FaceCipher(ByteArray(32).also(SecureRandom()::nextBytes))

/** Rows in maps; a failing transaction rolls back by restoring a copy. */
class InMemoryFaceTables : FaceTables {
    val meta = HashMap<String, String>()
    val photos = LinkedHashMap<Long, PhotoMarker>()
    val faces = LinkedHashMap<Long, FaceRow>()
    val persons = LinkedHashMap<Long, PersonRow>()
    var links = listOf<CannotLink>()
    var pairs = listOf<PersonPair>()
    var transactions = 0
    var closed = false
    /** Throw inside the next transaction, after its writes, to test rollback. */
    var failNextTransaction = false

    override fun <T> transaction(block: () -> T): T {
        check(!closed) { "closed" }
        transactions++
        val snapshot = listOf(HashMap(meta), LinkedHashMap(photos), LinkedHashMap(faces), LinkedHashMap(persons), links, pairs)
        try {
            val r = block()
            if (failNextTransaction) {
                failNextTransaction = false
                throw IllegalStateException("disk full")
            }
            return r
        } catch (e: Exception) {
            @Suppress("UNCHECKED_CAST")
            run {
                meta.clear(); meta.putAll(snapshot[0] as Map<String, String>)
                photos.clear(); photos.putAll(snapshot[1] as Map<Long, PhotoMarker>)
                faces.clear(); faces.putAll(snapshot[2] as Map<Long, FaceRow>)
                persons.clear(); persons.putAll(snapshot[3] as Map<Long, PersonRow>)
                links = snapshot[4] as List<CannotLink>
                pairs = snapshot[5] as List<PersonPair>
            }
            throw e
        }
    }

    override fun meta(key: String) = meta[key]
    override fun setMeta(key: String, value: String?) {
        if (value == null) meta.remove(key) else meta[key] = value
    }
    override fun photos() = photos.values.toList()
    override fun putPhotos(rows: Collection<PhotoMarker>) = rows.forEach { photos[it.photoId] = it }
    override fun deletePhotos(ids: Collection<Long>) {
        ids.forEach(photos::remove)
    }
    override fun faces() = faces.values.toList()
    override fun insertFaces(rows: Collection<FaceRow>) = rows.forEach { faces[it.id] = it }
    override fun updateAssignments(rows: Collection<FaceAssignment>) = rows.forEach { a ->
        faces[a.id]?.let { faces[a.id] = FaceRow(it.id, it.photoId, it.box, it.score, it.yaw, a.personId, a.userAssigned, a.confidence, it.template) }
    }
    override fun deleteFaces(ids: Collection<Long>) {
        ids.forEach(faces::remove)
    }
    override fun persons() = persons.values.toList()
    override fun putPersons(rows: Collection<PersonRow>) = rows.forEach { persons[it.id] = it }
    override fun deletePersons(ids: Collection<Long>) {
        ids.forEach(persons::remove)
    }
    override fun cannotLinks() = links
    override fun replaceCannotLinks(rows: Collection<CannotLink>) {
        links = rows.toList()
    }
    override fun notSame() = pairs
    override fun replaceNotSame(rows: Collection<PersonPair>) {
        pairs = rows.toList()
    }
    override fun clear() {
        photos.clear(); faces.clear(); persons.clear(); links = emptyList(); pairs = emptyList()
    }
    override fun close() {
        closed = true
    }
}

/** A TensorRunner that records its inputs and answers with [answer]. */
class FakeRunner(
    override val inputShapes: Map<String, LongArray>,
    override val outputShapes: Map<String, LongArray>,
    private val answer: (Map<String, Tensor>) -> Map<String, Tensor>,
) : TensorRunner {
    val calls = ArrayList<Map<String, Tensor>>()
    var closed = false

    override fun run(inputs: Map<String, Tensor>): Map<String, Tensor> {
        calls += inputs
        return answer(inputs)
    }

    override fun close() {
        closed = true
    }
}

/**
 * A tiny world of photos for scanner tests. A "photo" decodes to an image whose first pixel is its id; the
 * fake detector finds one big frontal face per stored result, and the fake embedder hands out the stored
 * embeddings in the same order, so the real FacePipeline (gate, alignment) runs in between.
 */
class FakeWorld(val faces: MutableMap<Long, List<FaceResult>>) : ModelProvider, PhotoDecoder {
    var status = ModelStatus.READY
    var fingerprintValue = "sface-test"
    var opened = 0
    var detections = 0
    var decodes = 0
    val unreadable = HashSet<Long>()
    /** Called before each decode (to stop or wipe mid-batch). */
    var beforeDecode: (Long) -> Unit = {}
    /** The detector fails like a broken model on this photo. */
    var modelErrorOn: Long? = null

    override fun decode(photoId: Long): ArgbImage? {
        decodes++
        beforeDecode(photoId)
        if (photoId in unreadable) return null
        return ArgbImage(1000, 250, IntArray(250_000).also { it[0] = photoId.toInt() })
    }

    override fun status() = status
    override fun fingerprint() = fingerprintValue

    override fun open(): FacePipeline {
        if (status != ModelStatus.READY) throw ModelLoadException("fake: $status")
        opened++
        var pending: Iterator<FloatArray> = emptyList<FloatArray>().iterator()
        val world = this
        val detector = object : FaceDetector {
            override fun detect(image: ArgbImage): List<DetectedFace> {
                world.detections++
                if (image.pixels[0].toLong() == world.modelErrorOn) throw ModelLoadException("fake: bad output")
                val list = world.faces[image.pixels[0].toLong()].orEmpty()
                pending = list.map { it.embedding }.iterator()
                return list.indices.map { i ->
                    val b = Box(20f + i * 200f, 20f, 150f, 150f)
                    val l = Landmarks(Pt(b.x + 45, 70f), Pt(b.x + 105, 70f), Pt(b.x + 75, 100f), Pt(b.x + 50, 130f), Pt(b.x + 100, 130f))
                    DetectedFace(b, l, 0.99f)
                }
            }
            override fun close() {}
        }
        val embedder = object : FaceEmbedder {
            override val dimension = 128
            override fun embed(alignedCrop: ArgbImage) = pending.next()
            override fun close() {}
        }
        return FacePipeline(detector, embedder, fingerprint = fingerprintValue)
    }
}

/** A library of [ids] (newest first), all scannable, version 1 unless changed. */
class FakeLibrary(var ids: List<Long>) : ScanLibrary {
    var access = true
    var full = true
    /** The library read failed (MediaSource gave no cursor). */
    var unreadable = false
    /** Seen but not scannable (a hidden album, the Trash). */
    var excluded = emptySet<Long>()
    val versions = HashMap<Long, Long>()
    override fun hasAccess() = access
    override fun view() = if (unreadable) null else LibraryView(ids.map { ScanItem(it, versions[it] ?: 1L) }, ids.toSet() + excluded, full)
}

/** An engine over in-memory tables, enabled while [prefs] say so. [now] is its clock; [logs] what it logged. */
class EngineHarness(
    var enabled: Boolean = true,
    config: ClusterConfig = ClusterConfig(),
    var tables: InMemoryFaceTables = InMemoryFaceTables(),
    val cipher: FaceCipher = testCipher(),
    var now: Long = 0L,
) {
    var opens = 0
    val logs = ArrayList<String>()
    val engine = PeopleEngine(
        enabled = { enabled },
        openStore = {
            opens++
            FaceStore(tables, cipher)
        },
        config = config,
        clock = { now },
        log = { logs += it },
    )
}
