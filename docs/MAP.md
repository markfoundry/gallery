# Map

A dot-matrix world map of where the photos were taken: land as dim dots, every group of photos as a bright dot sized by
how many it holds. No map tiles, no map library, no network. Opened from Utilities > Map (route `map`).

Code: `ui/map/*`, `domain/MapClusters.kt`, `ui/theme/MapSizes.kt`, `tools/land_mask.py`, `assets/map/land_0p25.bin`.

## Where everything comes from

| What | Source | Stored |
|---|---|---|
| Land | `assets/map/land_0p25.bin`, made by `tools/land_mask.py` from Natural Earth 110m land (`ne_110m_land.geojson`) | In the APK, 129,608 bytes |
| Places of photos | `PlaceIndex` (`data/Places.kt`, docs/places.md): the GPS tags in each photo's own file, read once with `ACCESS_MEDIA_LOCATION` | `files/places/locations.bin`, already there for Memories |
| Photos | The library (`LibraryViewModel.items`), hidden albums left out | Nothing new |
| Clusters | Built from the above in memory, per zoom, when a zoom is first needed | Nothing: no cache file |

The map adds no second EXIF pass and no file of its own, so `settings/PrivacyReport` and PRIVACY.md need no new entry.
The only thing the map starts is the existing place index (when the Map screen opens, not when the Utilities card shows).

Hidden albums are left out of the map, the counts and the "No location" page, as everywhere. Photos in the Vault or the
Trash are not in the library list the map reads.

## The land mask

`python3 tools/land_mask.py ne_110m_land.geojson app/src/main/assets/map/land_0p25.bin` (standard library only, runs in
well under a second). `--check FILE` rebuilds and compares, `--probe LAT LON` names a point land or ocean, `--cell 0.5`
makes a coarser one.

- Format: `LND1`, columns and rows (u16, big endian), then one bit per cell, row-major from the north-west, no padding.
  1440 x 720 cells of 0.25 degree; a set bit means the cell's centre is on land (33% of cells; equirectangular cells
  over-count the polar land).
- Rasterised by scanline with the even-odd rule over every polygon edge, so holes work without special cases. Natural
  Earth cuts its polygons at the antimeridian and closes Antarctica along latitude -90, so nothing wraps.
- `LandMask.decode` refuses anything that is not a whole mask. Coarser grids (levels 1 to 5, cells 0.5 to 8 degrees) are
  made once at load: a cell is land when at least half of the four cells under it are (a vote of votes at levels 2 to 5).
- Source accuracy: 110m is a 1:110,000,000 dataset. Coastlines are good to roughly 10 to 50 km, small islands are
  missing, and **only the Caspian Sea is cut out: the Great Lakes, Lake Victoria and the rest read as land.** A photo on a
  lake shore sits on a land dot, which is the wanted behaviour. `LandMaskTest` pins these cases (Delhi, Sydney,
  Reykjavik, Paris, Antarctica land; mid Atlantic, Gulf of Guinea, Ionian Sea, open Pacific, Caspian ocean).
- Licence: Natural Earth is public domain (the owner's note on the file; terms at
  <https://www.naturalearthdata.com/about/terms-of-use/>). No licence text is bundled because none is required, and the
  upstream text was not fetched in this build (TODO if the owner wants the page quoted in `licenses/`).
  Source file: `ne_110m_land.geojson`, 138,160 bytes, sha256
  `9e0729ee253ca7d7a5c4ae9395fb1902264c5377c52e224d13dd85010e2835d9`. It is not in the repo; the asset is.

## How it draws

Plate carree projection: x grows with longitude, y falls with latitude, one scale in pixels per degree for both
(`MapView`). The least zoom is the whole world as wide as the canvas; the most is 2048 dp per degree (about 54 m a dp).
The view never leaves the world (no wrapping over the antimeridian: a trip across it is two groups, one at each edge).

One Canvas, drawn from `MapViewState.view`, which only the draw phase reads: a drag or a pinch redraws and never
recomposes the screen.

- **Land dots.** The finest mask level whose dots are at least 4 dp apart (`LandDots.levelFor`), so the dot spacing on
  screen stays between 4 and 8 dp from the whole world (about 90 across) to a country. `LandDots.collect` looks only at
  the cell rows and columns the canvas touches and writes x, y pairs into one buffer kept between frames, drawn with one
  `drawPoints` call (round caps). Past the finest level (0.25 degree) the same dots only drift apart, so they fade out
  between 28 and 64 dp of spacing instead of growing into discs.
- **Photo dots.** `MapClusters.levelFor(scale, 56 dp)` picks the grid level whose cell is nearest 56 dp wide; the level
  is built off the main thread and the old one stays up until it is ready. A dot sits at the mean of its photos and is
  `primary` with its count in `onPrimary` (nothing for one photo; "1.2k" past a thousand), ringed in the canvas colour.
  Radius is `7 + 17 * ln(count) / ln(max(biggest, 8))` dp, so one photo is always the smallest dot and the biggest cluster
  of a level the largest.
- **Look.** Colours are scheme roles only, so Dot gives white dots on black (black on white in light) and every other
  Look the same dots in its colours. The land is `onSurfaceVariant` at 55%. The empty and loading states are the shared
  `EmptyState` (Dot pictograms where the icon has one) over a dimmed land backdrop.

## Gestures

One detector (`detectMapGestures`): drag pans, two fingers pinch and pan together, a quick tap on a dot opens it (no wait
for a double tap to time out), a second tap near the first on empty map zooms by 2.5 at that point (at the deepest zoom it
goes back out to every photo), lifting after a drag flings with the finger's speed. Events are consumed only past the
touch slop. Zoom and pan are written straight to the state; recentre, a double tap and the sheet's focus are animations
(`MapController`): a snap under reduced motion, a 5-step ratchet in Dot, a 320 ms emphasized tween otherwise; the next
touch cancels them. Reduced motion also drops the fling and the pop-in of the dots. One `SegmentFrequentTick` when a pinch
crosses to another cluster level (Dot haptic rule, off with `settings.haptics`).

Buttons stand in for gestures (and for TalkBack and a mouse): zoom in, zoom out, show all photos.

## Clusters

`domain/MapClusters.kt`. Level z cuts the world into 2^z columns (z from 0 to 15: 360 degrees down to 0.011 degree, about
a kilometre), so every cell of level z is four cells of level z + 1 and **clusters only merge as the view zooms out**.
A level is one sort of `row * columns + column` packed with the photo's index (50k photos: a few ms), then runs of equal
cells become clusters with a count, a mean position, and the photos' indexes for `members` (no scan on a tap). Nothing is
lost: the counts of every level add up to the number of located photos (a test, at all 16 levels).

- `inBounds` (the cull) binary-searches the rows the viewport touches, then checks the dots in them.
- Cache: a level is kept once built, per `MapClusters` instance. A library change goes through `withPoints`: the same
  photos at the same places (an order-free fingerprint) keeps every level; anything else starts empty, so only the levels
  the view then visits are built again (the one on screen, first). That is the "incremental" part: a favourite toggled,
  a photo renamed or the list reloaded rebuilds nothing; a new located photo rebuilds the level you are looking at.
- A level is built outside any lock and published once (`AtomicReferenceArray`): a thread that wants another level never
  waits behind a build it did not ask for. Callers asking for the same level at the same moment may each build it (a few
  ms); they all get the one that was kept. The screens only ask from `Dispatchers.Default`.
- `MapHub` keeps the newest result while a screen that draws from it is on (the Utilities card, the Map screen count
  themselves in and out), so one opening while the other is open starts from it. The last screen to leave drops it: it
  holds the library's items and need not outlive them.

## No location

Every library item is counted once: **located** (a place in the index), **unlocated** (a photo whose file has no GPS, or a
video) and **unread** (a photo the index has not reached yet). The three add up to the total. The Map screen shows "N
with no location" as a chip that opens a photo grid of exactly those (one rule builds the count and the list, in
`MapPoints.of`: a video, or a photo the index has read with no place in it), and "Reading places, N left" while the index
works. Photos not read yet are on neither: they are in the "left" count and appear on the map or the page as they are read.
Nothing is lost or hidden by the map. **Videos are not read for places** (docs/places.md: a container parse costs about
ten times a photo's), so they are always "no location"; the page says so.

## Empty states

| State | Shown when | Action |
|---|---|---|
| Looking for places | The library or the saved places are not read yet | none |
| Allow photo locations | `ACCESS_MEDIA_LOCATION` is not granted (without it Android removes GPS from the file and the index stays empty by design) | "Allow" asks for it; if that was refused, "Open settings" |
| Reading places | Granted, nothing located yet, photos still unread | none; dots appear as found |
| No photo has a place | Granted, every photo read, none has GPS | "Privacy settings" (`settings/privacy` lists each permission, its state and why) |

## Tapping a dot

A bottom sheet (the app's `ModalBottomSheet`; Dot form under Dot): "128 photos", the place rounded to a tenth of a degree
("12.4° N, 75.7° E": **never a name**, the place names need an offline file this build does not ship, docs/places.md) and
the month range, a strip of the newest 30 (a tap opens the photo), "Open all 128" and "Zoom in" (pulls a big cluster
apart by fitting its own photos, and never zooms out: from a map already deeper than that fit it goes a step in; it is
hidden when the cluster's photos are less than a pixel apart at the deepest zoom, so no zoom could separate them). The map eases the dot into the part of the screen above the sheet. "Open all" is a page
inside the entry with the normal `MediaGrid` (selection, share, trash with Undo and the rest through `MediaActions`).
Pages keep their own back stack; the view, the page and the selected dot survive rotation.

## Show on map (from a photo's details)

A tap on the location row of the viewer's details sheet opens the Map on that photo's place (route `map/at/{lat}/{lon}`,
`MapEntry(focus = ...)`; the viewer stays under it, so Back returns to the photo, and a long press on the row still
copies). A photo opened from the Map takes the viewer's one session: Back from it returns to the Map, and Back from the
Map goes to the grid, not to the first photo, whichever way the photo is left (the arrow, a drag down or a system Back;
`ViewerOwner`). The first view is centred on the place at 100 dp per degree (`MapSizes.focusScalePerDegree`, a city and
what is round it, with the land dots still at full strength) and counts as the person's own move, so places read later
do not pull the map away. The dot of the cell that holds the photo's place is ringed at every zoom
(`ClusterLevel.indexAt`, the same cell rule as the grouping) with a dashed ring, so it reads apart from the solid ring
of the selected dot; a video, whose place the map does not read, rings whatever photos share its cell or none, and the
map is still centred on its place. The ring belongs to the screen, not to the view: a place stays on the map until the
screen is left. The route's numbers are written with `Float.toString` (never the phone's decimal comma) and read back
with `MediaFormat.validLocation` (a range check; 0,0 is no fix); anything that is not a place opens no focus. In Trash
the row only copies, and for a photo or video of a hidden album or of a blurred folder that is not shown it does not go
to the map (`MapFocus.offer`, deciding with `MapHub.hiddenFor`, the same rule that builds the map): a snackbar says so.
Which first view the map takes (the place, the fit to every photo, following the photos as places are read, or staying
where it is) is `MapController.opening`, called by `MapController.arrive`.

## Accessibility

The canvas has a content description; zoom in, zoom out and show-all are labelled 48 dp buttons; with TalkBack or another touch-exploration
service on, the biggest places in view are buttons too (see UNVERIFIED 5). Motion honours reduced motion everywhere above.
Text is the app's own type, so it follows the font scale; count labels sit inside dots drawn from `labelSmall`.

## Tests

`LandMaskTest` (decode, known points, lake and edge cases, wrap at the antimeridian and the poles on a synthetic mask and on
the shipped one, share of land), `MapViewTest` (projection both ways, pan, zoom around a point, clamping, bounds, fit),
`MapViewStateTest` (including a fling run on a fake frame clock), `MapControllerTest` (framing, never zooming out, the first view that `arrive` chooses),
`LandDotsTest` (every dot on land and on the canvas, culling equals a brute force over random views, frame budgets),
`MapClustersTest` (merge at zoom, no photo lost at any level, members, edges and the antimeridian, fingerprints,
`withPoints`, the builder's counts and the no-location list, concurrent builds, budgets), `MapDotsTest` (dot size,
labels, coordinates, dates), `MapHitTest` (a tap after a level change, slop, a 50k tap budget), `LabelCacheTest`,
`MapHubTest` (hidden albums, no permission, reuse, dropping the last build), `MapAccessTest` (the places TalkBack is
offered), `MapFocusTest` (the `map/at` route, what the row may open and that it agrees with the map's own build, the focus view),
`MapWiringTest` (the viewer asks `MapFocus.offer`, the shell hands the parsed place to the Map, the row's label). `tools/test_land_mask.py` (`python3 -B tools/test_land_mask.py`) checks the rasteriser: a vertex on a row
centre is counted once.

Budgets (`MapPerf.kt` explains how they are set). Measured on the development machine, JIT warm, then given about 10x:

| Work | Measured | Limit |
|---|---|---|
| Land cull, 21k dots (densest phone view) | 0.09 ms | 0.5 ms |
| Land cull, 120k dots (full buffer, tablet) | 0.7 ms | 4 ms |
| Clusters on screen (`inBounds`), 50k photos | 0.01 ms | 0.25 ms |
| A tap lookup (`MapHit.at`), 50k photos | 0.002 ms | 0.25 ms |
| Photos of the biggest cluster (3,800) | 0.02 ms | 1 ms |
| One level of 50k photos, built off the main thread | 3 to 7 ms | 100 ms |
| All 16 levels | 77 ms | 600 ms |

A phone core is several times slower than this machine, so the per-frame rows leave a 60 Hz frame (16.7 ms) mostly free.

## UNVERIFIED (nothing here was tuned on a real library or phone)

Check on the S24 with the 15,312-item library, release build compiled with `cmd package compile -m speed -f`:

1. Frame time of a pinch and a fling with all places read: the draw is two `drawPoints`/circle passes and a cull, so it
   should be far under 8 ms, but only a trace says so (`tools/perf/measure.py trace`).
2. The 56 dp cluster cell, the 4 dp land pitch, the 7 to 24 dp dot radii and the 10 dp tap slop are guesses.
3. Whether the Natural Earth 110m coastline looks right at 0.25 degree on the owner's own trips (small islands are
   absent; photos taken on one still draw their dot over empty sea, correctly).
4. How long the place index takes to read 15k photos (docs/places.md says low priority and newest first; the screen shows
   the count left).
5. TalkBack: with touch exploration on, the canvas is one labelled picture and the 12 biggest places in view are 48 dp
   buttons of their own ("128 photos near 12.4° N, 75.7° E"; `MapAccess`, `PlaceNodes`), recomputed when the view stops
   moving; the zoom buttons and the "No location" chip are ordinary nodes. Not yet heard on a real TalkBack.
