package com.markfoundry.gallery.ui.people

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Search
import com.markfoundry.gallery.domain.SearchIndex
import com.markfoundry.gallery.domain.SearchOrder
import com.markfoundry.gallery.domain.Term
import com.markfoundry.gallery.ml.ForgetGuard
import com.markfoundry.gallery.ml.HoldReason
import com.markfoundry.gallery.ml.ModelStatus
import com.markfoundry.gallery.ml.PersonSummary
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs

// Pure rules behind the People screens (no Compose, no Android), so they are unit tested.

/** Design 5.24: most photographed first; named before unnamed on ties; then by name and id, so the order is stable. */
object PeopleOrder {
    fun sort(people: List<PersonSummary>): List<PersonSummary> = people.sortedWith(
        compareByDescending<PersonSummary> { it.photoCount }
            .thenBy { it.name == null }
            .thenBy { it.name?.lowercase(Locale.ROOT) }
            .thenBy { it.id },
    )

    /** The grid's name filter: named people whose name contains [query] (case-insensitive); everyone for a blank query. */
    fun filter(people: List<PersonSummary>, query: String): List<PersonSummary> {
        val q = query.trim()
        if (q.isEmpty()) return people
        return people.filter { it.name?.contains(q, ignoreCase = true) == true }
    }

    /**
     * Which of the [chosen] people the others merge into: the named one with the most photos, else the one with the
     * most photos, so a name is never lost by merging.
     */
    fun mergeTarget(chosen: List<PersonSummary>): PersonSummary? =
        chosen.filter { it.name != null }.maxByOrNull { it.photoCount } ?: chosen.maxByOrNull { it.photoCount }
}

/** The People copy that depends on numbers or names (design 5.23 to 5.27). */
object PeopleText {
    fun number(n: Int, locale: Locale = Locale.getDefault()): String = NumberFormat.getIntegerInstance(locale).format(n)

    fun photos(n: Int, locale: Locale = Locale.getDefault()): String = if (n == 1) "1 photo" else "${number(n, locale)} photos"

    fun people(n: Int, locale: Locale = Locale.getDefault()): String = if (n == 1) "1 person" else "${number(n, locale)} people"

    /** TalkBack for a grid cell: "Asha, 1,204 photos" or "Unnamed person, 122 photos, add name". */
    fun cell(p: PersonSummary, locale: Locale = Locale.getDefault()): String =
        if (p.name != null) "${p.name}, ${photos(p.photoCount, locale)}" else "Unnamed person, ${photos(p.photoCount, locale)}, add name"

    fun displayName(name: String?): String = name ?: "Unnamed person"

    /**
     * A person's page closes once it has asked for the person and nobody is there (before the first answer it only waits). Only
     * once ([left]): the page is still drawn while it animates out, and a later answer must not close the screen under it.
     */
    fun pageLeaves(answered: Boolean, found: Boolean, left: Boolean): Boolean = answered && !found && !left

    /** Why it closed: true when their last photo was removed and when they were merged into someone else since. */
    const val GONE = "This person is no longer in People"

    /** What a double tap on a person chip in Details does (TalkBack reads the name first); says nothing about how the group was made. */
    const val OPEN_PHOTOS = "Open photos"

    /** "2019 to 2026", "2026", or null when no photo has a date. */
    fun years(takenMs: List<Long>, zone: ZoneId = ZoneId.systemDefault()): String? {
        val years = takenMs.filter { it > 0 }.map { Instant.ofEpochMilli(it).atZone(zone).year }
        if (years.isEmpty()) return null
        val a = years.min()
        val b = years.max()
        return if (a == b) "$a" else "$a to $b"
    }

    fun review(n: Int): String = if (n == 1) "Review 1 suggestion" else "Review $n suggestions"

    fun mergeTitle(n: Int): String = "Merge these $n people?"

    fun notThis(name: String?): String = if (name != null) "Not $name" else "Not this person"

    fun reviewTitle(name: String?): String = if (name != null) "Is this $name?" else "Is this the same person?"

    fun removedPhotos(n: Int, name: String?): String {
        val what = if (n == 1) "1 photo" else "$n photos"
        return if (name != null) "Removed $what from $name" else "Removed $what"
    }

    fun merged(name: String?): String = if (name != null) "Merged with $name" else "Merged"

    fun hidden(n: Int): String = if (n == 1) "Person hidden" else "$n people hidden"

    fun answered(yes: Boolean, name: String?): String = when {
        yes && name != null -> "Added to $name"
        yes -> "Added"
        name != null -> "Removed from $name"
        else -> "Removed"
    }

    fun allDone(name: String?): String = "Thanks. Grouping for ${name ?: "this person"} is up to date."

    // What is encrypted, said exactly (review 25 Dec, P1 11): FaceStore seals each face vector and each name; which
    // photos have faces, the face boxes, the grouping and the "Not X" links are plain SQLite so they can be queried.

    /** Consent (design 5.23), "Stays on this phone". */
    const val CONSENT_STAYS_BODY = "Face data is stored only here and is never backed up or shared. The numbers made from each face, and the names, are encrypted. " +
        "Where faces are in your photos and how they are grouped are not."

    /** Consent, "Works while charging": the background pass also waits for an idle phone (ScanPolicy.background). */
    const val CONSENT_SCAN_BODY = "Scanning runs in the background while the phone is charging and not in use."

    /** People settings, the note under the "Face data on this phone" group. */
    const val SETTINGS_AT_REST = "The numbers made from each face, and the names, are encrypted. Where faces are in your photos and how they are grouped are not."

    /** Settings > Privacy, "People face data" while People is on. */
    const val PRIVACY_AT_REST = "Face numbers and names encrypted; face positions and groups are not"

    /** The grid's banner while [ForgetGuard] holds missing photos (review 25 Dec, P0 3; review 1225b, P1 1). */
    fun missingBanner(m: MissingPhotos, locale: Locale = Locale.getDefault()): String = when {
        m.reason == HoldReason.EMPTY_LIBRARY -> "No photos could be read just now, so People kept the faces from ${photos(m.count, locale)}."
        m.reason == HoldReason.VOLUME_MISSING -> "${photos(m.count, locale)} with faces have been missing for ${ForgetGuard.PARTIAL_GRACE_MS / DAY_MS} days " +
            "while a memory card or drive is out. People kept their faces in case they are on it."
        m.partial -> "${photos(m.count, locale)} with faces have been out of sight for ${ForgetGuard.PARTIAL_GRACE_MS / DAY_MS} days. " +
            "People kept their faces in case they are only unselected."
        else -> "${photos(m.count, locale)} with faces have been missing for ${ForgetGuard.PARTIAL_GRACE_MS / DAY_MS} days. " +
            "People kept their faces in case they did not load."
    }

    fun forgetMissingTitle(n: Int, locale: Locale = Locale.getDefault()): String = "Forget ${photos(n, locale)}?"

    /** The confirm's body; when nothing could be read it says to wait, because that is usually a read that failed. */
    fun forgetMissingBody(reason: HoldReason): String {
        val what = "Their faces leave People. Anyone found only in them goes too, with their name. Your photos are not touched."
        return when (reason) {
            HoldReason.EMPTY_LIBRARY -> "$what If your photos are only not loading, cancel and try again later."
            HoldReason.VOLUME_MISSING -> "$what If they are on a memory card or drive that is only out for now, cancel and put it back."
            HoldReason.TOO_MANY -> what
        }
    }

    fun forgotMissing(n: Int, locale: Locale = Locale.getDefault()): String = "Forgot ${photos(n, locale)}"

    /** A People action that failed (the database could not be written, for example); it is logged too. */
    const val ACTION_FAILED = "That did not work. Try again."

    const val DELETE_FAILED = "Face data could not be deleted. Try again."

    private const val DAY_MS = 86_400_000L
}

/** Stored photos that vanished and that People kept rather than forgot ([com.markfoundry.gallery.ml.ScanPlan.held]). */
data class MissingPhotos(val count: Int, val reason: HoldReason, val partial: Boolean)

/** How the People state holder runs its work: a failure is reported, never thrown at the app. */
object PeopleTasks {
    /** [block]'s result, or null after handing its exception to [onError]. A cancellation is not an error and propagates. */
    suspend fun <T> guarded(onError: (Throwable) -> Unit, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onError(e)
        null
    }
}

/** "Add name" (design 5.25): offer a merge instead of making a second person with a name that exists. */
object NameMatch {
    /** Trimmed, inner spaces collapsed; null when nothing is left. */
    fun normalized(typed: String): String? = typed.trim().replace(Regex("\\s+"), " ").takeIf { it.isNotEmpty() }

    /** Up to [max] other named people whose name contains what was typed: names that start with it first. */
    fun suggestions(typed: String, named: List<PersonSummary>, excluding: Long, max: Int = 3): List<PersonSummary> {
        val q = normalized(typed) ?: return emptyList()
        return named.asSequence()
            .filter { it.id != excluding && it.name?.contains(q, ignoreCase = true) == true }
            .sortedWith(compareBy<PersonSummary> { !it.name!!.startsWith(q, ignoreCase = true) }.thenByDescending { it.photoCount })
            .take(max)
            .toList()
    }

    /** Another person already called exactly this (case-insensitive), or null. */
    fun clash(typed: String, named: List<PersonSummary>, excluding: Long): PersonSummary? {
        val q = normalized(typed) ?: return null
        return named.firstOrNull { it.id != excluding && it.name.equals(q, ignoreCase = true) }
    }
}

/** Swiping the review card (design 5.26): right is Yes, left is No; a short or slow drag springs back. */
object ReviewSwipe {
    /** Past this share of the card's width the answer counts. */
    const val DISTANCE_FRACTION = 0.35f

    /** A fling faster than this (px per second, scaled by the caller from 1,000 dp/s) counts at any distance. */
    fun decide(offsetPx: Float, velocityPx: Float, widthPx: Float, flingPx: Float): Boolean? = when {
        abs(velocityPx) >= flingPx && abs(offsetPx) > 0f && (velocityPx > 0) == (offsetPx > 0) -> velocityPx > 0
        abs(offsetPx) >= widthPx * DISTANCE_FRACTION -> offsetPx > 0
        else -> null
    }

    /** The card tilts a little with the drag, at most [maxDegrees]. */
    fun tilt(offsetPx: Float, widthPx: Float, maxDegrees: Float = 8f): Float =
        if (widthPx <= 0f) 0f else (offsetPx / widthPx * maxDegrees * 2f).coerceIn(-maxDegrees, maxDegrees)
}

/** The back stack inside [PeopleEntry], as saveable strings. */
object PeopleStack {
    const val GRID = "grid"
    const val SETTINGS = "settings"
    const val HIDDEN = "hidden"
    private const val PERSON = "person:"
    private const val REVIEW = "review:"

    sealed interface Screen {
        data object Grid : Screen
        data object Settings : Screen
        data object Hidden : Screen
        data class Person(val id: Long, val focusName: Boolean) : Screen
        data class Review(val personId: Long) : Screen
    }

    fun person(id: Long, focusName: Boolean = false) = "$PERSON$id:${if (focusName) 1 else 0}"

    fun review(personId: Long) = "$REVIEW$personId"

    /** Where People starts: its grid, or (from Search) straight on a person, or on their review. */
    fun initial(personId: Long?, review: Boolean): List<String> = when {
        personId == null -> listOf(GRID)
        review -> listOf(person(personId), review(personId))
        else -> listOf(person(personId))
    }

    fun parse(route: String): Screen = when {
        route == SETTINGS -> Screen.Settings
        route == HIDDEN -> Screen.Hidden
        route.startsWith(PERSON) -> route.removePrefix(PERSON).split(':').let { parts ->
            parts[0].toLongOrNull()?.let { Screen.Person(it, parts.getOrNull(1) == "1") } ?: Screen.Grid
        }
        route.startsWith(REVIEW) -> route.removePrefix(REVIEW).toLongOrNull()?.let { Screen.Review(it) } ?: Screen.Grid
        else -> Screen.Grid
    }

    /** The stack after Back, or null when Back leaves People. */
    fun pop(stack: List<String>): List<String>? = if (stack.size > 1) stack.dropLast(1) else null

    /** Pages that need the face models; Settings works without them (it is how People is turned off). */
    fun needsModels(route: String): Boolean = parse(route) != Screen.Settings
}

/** The Library tool card's status line for People (design 5.16), once People is on ("Off" is the Library's own). */
object PeopleToolStatus {
    fun line(models: ModelStatus?, scanning: Boolean, done: Int, total: Int, people: Int?, locale: Locale = Locale.getDefault()): String? = when {
        models == null -> null
        models == ModelStatus.MISSING -> "Models not installed"
        models == ModelStatus.BROKEN -> "Not working"
        scanning && total > 0 -> "Scanning ${(done * 100L / total).coerceIn(0, 100)}%"
        people == null -> null
        people == 0 -> "No people yet"
        else -> PeopleText.people(people, locale)
    }
}

/** Search (design 5.21, 5.22): people whose name matches what is typed, word starts first; unnamed people have no name to match. */
object PeopleSearch {
    fun matches(query: String, people: List<PersonSummary>, max: Int = 2): List<PersonSummary> {
        val q = NameMatch.normalized(query) ?: return emptyList()
        return people.asSequence()
            .filter { it.name?.contains(q, ignoreCase = true) == true }
            .sortedWith(compareBy<PersonSummary> { p -> p.name!!.split(' ').none { it.startsWith(q, ignoreCase = true) } }.thenByDescending { it.photoCount })
            .take(max)
            .toList()
    }

    /** The Search start row: named people first (most photos first), then unnamed ones as "Add name", at most [max]. */
    fun row(people: List<PersonSummary>, max: Int = 12): List<PersonSummary> = PeopleOrder.sort(people).sortedBy { it.name == null }.take(max)
}

/**
 * Search results with people's names (design 5.22: text matches file names, folders, places, dates "and people's
 * names"): what [Search.run] finds, plus the photos of the people whose name was typed ([personPhotos]) that pass
 * every other filter (type, date, folder, size). Ordered the way [Search.run] orders.
 */
object PeopleInSearch {
    fun run(index: SearchIndex, terms: List<Term>, order: SearchOrder, personPhotos: Set<Long>): List<MediaItem> {
        val base = Search.run(index, terms, order)
        if (personPhotos.isEmpty()) return base
        val others = terms.filterNot { it is Term.Word }
        val pool = if (others.isEmpty()) index.items else Search.run(index, others, SearchOrder.NEWEST)
        val have = base.mapTo(HashSet()) { it.id }
        val extra = pool.filter { it.id in personPhotos && it.id !in have }
        if (extra.isEmpty()) return base
        // The index is newest first; put the union back in that order, then order it as Search.run does.
        val position = HashMap<Long, Int>(index.size * 2)
        index.items.forEachIndexed { i, item -> position[item.id] = i }
        val newest = (base + extra).sortedBy { position[it.id] ?: Int.MAX_VALUE }
        return when (order) {
            SearchOrder.NEWEST -> newest
            SearchOrder.OLDEST -> newest.filter { it.takenMs > 0 }.asReversed() + newest.filter { it.takenMs <= 0 }
            SearchOrder.LARGEST -> newest.sortedByDescending { it.sizeBytes }
        }
    }
}

/** The shell's route for one person's page (design 4.3), as Search opens it. */
fun personRoute(personId: Long): String = "person/$personId"

/** First load staggers cells in 30 ms apart (at most 8 steps); later arrivals animate on their own, at once. */
object Arrivals {
    const val STEP_MS = 30L
    const val MAX_STEPS = 8

    fun delayMs(index: Int, firstLoad: Boolean): Long = if (firstLoad) index.coerceIn(0, MAX_STEPS) * STEP_MS else 0L
}

/** Turning People off asks first only when there is face data to lose (design 5.27); otherwise it just turns off. */
fun turnOffNeedsConfirm(storageBytes: Long): Boolean = storageBytes > 0
