package com.markfoundry.gallery.ui.tour

import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.ui.Route

/** The four tips of the app tour, in the order they are shown. */
enum class TourStop { LIFT, ZOOM, SEARCH, VAULT }

/**
 * Which tips the tour has. A tip is shown only if its feature can work (the lift) or is on its way (the search tip): the lift
 * needs the Cutout model on the phone, not merely allowed, since it teaches a gesture that does nothing without the file; the
 * search tip needs Smart search on with its model here or allowed. A person who said "Not now"
 * to the download gets the two plain tips (zoom and the Vault), the dots show two; asking again later or deleting a model
 * changes the plan the next time the tour starts (the replay in Settings), because it is worked out from what is true now.
 */
object TourPlan {
    /**
     * A model is on its way or here: its consent exists (the download is queued or running under it) or its files are on the
     * phone. Asked in that order and lazily, so the files of a model that is allowed are never opened (checking them hashes
     * them) and nothing is read for a tip the settings already rule out.
     */
    fun available(model: CatalogModel, consented: (CatalogModel) -> Boolean, onDisk: (CatalogModel) -> Boolean): Boolean =
        consented(model) || onDisk(model)

    fun stops(liftAvailable: Boolean, searchAvailable: Boolean): List<TourStop> = buildList {
        if (liftAvailable) add(TourStop.LIFT)
        add(TourStop.ZOOM)
        if (searchAvailable) add(TourStop.SEARCH)
        add(TourStop.VAULT)
    }

    /**
     * The stops for what is true now: the lift tip needs the Cutout model on the phone, the search tip the Smart search model
     * (here or allowed) and the Smart search switch on (with it off, searching by what is in a photo does not work).
     */
    fun stopsNow(settings: AppSettings, consented: (CatalogModel) -> Boolean, onDisk: (CatalogModel) -> Boolean): List<TourStop> = stops(
        liftAvailable = onDisk(ModelCatalog.CUTOUT),
        searchAvailable = settings.smartSearchEnabled && available(ModelCatalog.CLIP, consented, onDisk),
    )
}

/** Where the tour is: [index] is the stop on screen. */
data class TourState(val stops: List<TourStop>, val index: Int = 0) {
    init {
        require(stops.isNotEmpty()) { "a tour has at least one stop" }
        require(index in stops.indices) { "stop $index of ${stops.size}" }
    }

    val stop: TourStop get() = stops[index]
    val count: Int get() = stops.size
    val isLast: Boolean get() = index == stops.lastIndex

    /** The next stop, or null after the last one (Done). */
    fun next(): TourState? = if (isLast) null else copy(index = index + 1)
}

/** The tour is off, or on at some stop. */
sealed interface TourPhase {
    data object Off : TourPhase
    data class On(val state: TourState) : TourPhase
}

/**
 * What the buttons do. Next goes on, and Done (Next on the last stop), Skip and Back end the tour: a person who leaves
 * is not asked again, so each of them marks the tour seen and the card closed ([ended]). Nothing here starts a tour by
 * itself: the card and the About row do.
 */
object TourFlow {
    fun start(stops: List<TourStop>): TourPhase = TourPhase.On(TourState(stops))

    fun next(phase: TourPhase): TourPhase = when (phase) {
        TourPhase.Off -> TourPhase.Off
        is TourPhase.On -> phase.state.next()?.let(TourPhase::On) ?: TourPhase.Off
    }

    /** Skip, and the system Back, at any stop. */
    fun skip(phase: TourPhase): TourPhase = TourPhase.Off

    /** The last tip has Done, which ends the tour exactly as Skip does, so only the tips before it offer Skip. */
    fun offersSkip(state: TourState): Boolean = !state.isLast

    /**
     * Where a tour started on [route] goes back to when it ends: null when it was not started in Settings (the Photos card), else
     * the Settings page it was started from ([settingsPage], a page key; Settings keeps its pages inside one route, so the route
     * alone cannot say), the home screen when none is given. The route is the destination's pattern, as the nav controller names it.
     */
    fun returnTo(route: String?, settingsPage: String?): String? = when {
        route != Route.SETTINGS && route != Route.SETTINGS_PAGE -> null
        settingsPage == null || settingsPage == Page.HOME.key -> Route.SETTINGS
        else -> Route.SETTINGS_PAGE.replace("{page}", settingsPage)
    }

    /** The settings once the tour is over, however it ended. */
    fun ended(settings: AppSettings): AppSettings = settings.copy(tourSeen = true, tourOfferDismissed = true)

    /** The card's X: no more offers, the tour itself stays one tap away in Settings > About. */
    fun cardClosed(settings: AppSettings): AppSettings = settings.copy(tourOfferDismissed = true)

    /**
     * The tour as numbers, for a rotation or a process restart in the middle of it: the stop on screen first, then the stops
     * (by position in [TourStop]). Off is an empty list.
     */
    fun save(phase: TourPhase): List<Int> = when (phase) {
        TourPhase.Off -> emptyList()
        is TourPhase.On -> listOf(phase.state.index) + phase.state.stops.map(TourStop::ordinal)
    }

    /** The phase [save] wrote; anything that does not read back as a tour (a stale or damaged value) is Off, never a crash. */
    fun restore(saved: List<Int>): TourPhase {
        val index = saved.firstOrNull() ?: return TourPhase.Off
        val stops = saved.drop(1).map { TourStop.entries.getOrNull(it) ?: return TourPhase.Off }
        return if (stops.isEmpty() || index !in stops.indices) TourPhase.Off else TourPhase.On(TourState(stops, index))
    }
}
