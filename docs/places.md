# Offline places (Memories and Trips)

The app never asks a geocoder where a photo was taken: its only network use is downloading model files the user chose (docs/models.md, section 10), and no photo data is ever sent. This is how Memories works
without one (code: `data/Places.kt`, `domain/Trips.kt`).

## Where a photo's location comes from

Since Android 10 the MediaStore `LATITUDE`/`LONGITUDE` columns are always null. `PlaceIndex` reads the GPS tags in
each photo's EXIF once, newest first, on one low-priority background thread, through
`MediaStore.setRequireOriginal` (needs `ACCESS_MEDIA_LOCATION`; without it Android removes GPS from the file and the
index stays empty and its file is deleted). Results are cached in `files/places/locations.bin` (24 bytes per photo:
id, modified time, latitude, longitude), so a photo is read again only when it changes. Backups exclude the whole
files domain. Videos are not read (their container parse costs about ten times a photo's); a trip still includes the
videos taken on its days.

Without located photos there are no trips; "On this day" and "Recent days" do not need locations.

## How a trip is named, first match wins

1. **The nearest city in an offline table**, when the app ships one (within 60 km of the trip's median position).
   Not bundled yet (no downloads in this build). To add it:
   - Source: GeoNames, `cities15000.zip` from <https://download.geonames.org/export/dump/cities15000.zip> (cities with
     a population over 15,000, about 33,000 rows, about 7 MB unzipped).
   - Licence: Creative Commons Attribution 4.0 (<https://creativecommons.org/licenses/by/4.0/>). Attribution is
     required: add "Place names: GeoNames (geonames.org), CC BY 4.0" to the About page and the open-source licences
     list (`settings/OpenSourceLicences.kt`).
   - Put the unzipped file at `app/src/main/assets/places/cities15000.txt`. `CityTable.parse` reads the GeoNames
     tab-separated layout as is (name in column 2, latitude 5, longitude 6, country 9, population 15).
   - Smaller option: a compact file with only `name<TAB>latitude<TAB>longitude<TAB>country<TAB>population` per line
     (same path), for example
     `cut -f2,5,6,9,15 cities15000.txt > cities15000.compact && mv cities15000.compact cities15000.txt`
     (about 1.2 MB). Both layouts are accepted.
2. **The trip's own folder**, when at least 60% of its items sit in one folder that a person named ("Coorg 2026"),
   not a camera or app folder ("Camera", "100ANDRO", "WhatsApp Images", "2026-12").
3. **No name**: the card says "Weekend away" (up to three days that include a Saturday or Sunday) or "{n} days
   away", and the memory's detail shows "About 210 km from home".

Coordinates are rounded only to group places (0.1-degree cells, below); they are never shown as a name: "12.4° N,
75.7° E" names no place a person knows.

## Trip rules (design 5.37)

- Home: the 0.1-degree cells (about 11 km) with the most distinct days that have a located photo; any cell with at
  least a quarter of the busiest cell's days is a home too (a second home, a work city).
- A day is away when at least half of its located photos are 75 km or more from every home.
- Away days chain across at most one day without located photos; a day at home ends the trip.
- A trip needs 2 or more days and 10 or more items. Only items with a camera or file-name date count (a folder copied
  in one afternoon is not a trip), and screenshots never do.
