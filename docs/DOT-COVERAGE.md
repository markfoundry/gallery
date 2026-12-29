# Dot coverage

Which screens and components follow the Dot look (DESIGN-DOT), and how that was checked. "Emulator" means seen on
the stax_test emulator in Dot (light, and dark where noted) on 25 Dec 2026. "Code" means read and compiled only.
The emulator build predates the last review fixes (one vault snackbar call site, the manage-media sheet handle and
heading, memory card placeholders, seek bar value reads, two Standard heading guards, the folder row role); those are
code only.

Every Dot change sits behind `LocalUiStyle.current.isDot` or a kit wrapper, so the other looks render as before.
`DotKitGuardTest` fails when a screen imports a guarded Material component (sheets, dialogs, menus, pickers, sliders,
switches, checkboxes, radios, chips, progress, tonal buttons, snackbar host) instead of the kit wrapper in
`ui/components/dot/`. Its allow-list names the few files that keep Material on purpose.

## Screens

| Screen | Dot | Verified |
|---|---|---|
| Photos grid, date headers | Yes | Emulator |
| Selection top bar ("1 SELECTED", "SELECT ALL") and selection toolbar | Yes | Emulator |
| Selection overflow menu | Yes (kit `DropdownMenu`) | Emulator |
| Viewer info sheet (dot date, mono time, outlined row group, icon wells, three-dot handle) | Yes | Emulator |
| Viewer video controls (`DotSeekBar`, speed, play button) | Yes | Emulator |
| Viewer error and loading pills, folder picker, chips | Yes | Code |
| Edit date: date picker | Yes (mono digits, inverted selection, outline) | Emulator |
| Edit date: time picker (flat surface, mono dial, inverted selector) | Yes | Emulator |
| Edit date: option rows and their dialog | Material (allow-listed), owned by the save-options work | Code |
| Editor: Adjust, Filters, Markup panels | Yes (white actions, capsule chips, outlined tabs, dotted ruler) | Emulator |
| Editor: Crop panel | Yes | Code |
| Library tab, before layout A (LIBRARY, ALBUMS, SORT, captions, tools group, scrolled bar hairline) | Yes | Emulator, light and dark |
| Utilities tab and All albums (layout A) | Yes | Code |
| Photos end block: end marker, Albums row, Collections, Utilities rows (layout A) | Yes (`DotHeading`, `dotCase`) | Code |
| Album detail, hidden albums, collections, album sheets | Yes | Code |
| Search tab (outlined field, chips, headings) | Yes | Emulator, dark |
| Search filter sheet | Yes (kit `ModalBottomSheet`, chips) | Emulator, dark |
| Search results, suggestions | Yes | Code |
| Smart search: "Photos that look like" row, Best match results, start hint | Yes | Emulator, dark (hint: light only) |
| Memories, memory detail, hidden memories | Yes | Code |
| Cleanup overview | Yes (summary card: the legend names share a column as wide as the longest and stack above their dot rows at large text, a "Plus ... more to review" line says how much more could go beyond the number, each item counted once, so it is not the sum of the bar's lists, which overlap; the Free up space and HEIC cards are outlined like the rows, with the row title and status type and a chevron) | Emulator, Dot light, font 1.0 and 2.0, 28 Dec 2026 (Free up space card with no drive; the HEIC card needs candidates: code) |
| Cleanup review list (KEEP pill, inverted "MOVE TO TRASH" capsule) | Yes | Emulator |
| Cleanup set review, compare pager | Yes | Code |
| Trash, empty | Yes | Emulator |
| Trash with items (dot tiles, days-left badge, toolbar) | Yes | Code |
| People consent | Yes | Emulator |
| People grid, person page, review, people settings, outside entries | Yes | Code (People off on the emulator; turning it on would scan) |
| Vault: setup, PIN pad, unlock and lockout counter, home, import, export, viewer, recovery | Yes | Code (the Vault is FLAG_SECURE, screenshots come out black) |
| Cut out subject (viewer > More): always-dark tool, kit slider, chip, tonal buttons, loader, snackbar; empty states | Yes | Code (kit guard test); not yet seen in Dot on the emulator, see CUTOUT.md |
| Settings main, Grid (switches, direction cards), Theme and colour | Yes | Emulator |
| Settings: App look, Privacy, Backup, other rows | Yes | Code |
| Stats (dot-font title and card headings, hero dot counter, mono labels, outlined cards, dot bars, dot calendar and hour chart) | Yes | Emulator, light; dark at font scale 1.5 |
| Stats photos (a day, year, folder, format or hour) | Yes (the album grid and bar) | Emulator, Standard |
| Utilities: Stats row in the tools group, "folders are blurred" row | Yes | Emulator, light and dark |
| Album options: "Blur thumbnails" entry; Settings > Privacy: Blurred folders card and the two switches | Yes | Emulator, Standard (Privacy card); Dot code only |
| Drives and folders (list, folder rows, tiles, selection ring and check, copy card), Back up photos (status card, rows, folders sheet) | Yes (kit `AlertDialog`, `ModalBottomSheet`, `Checkbox`, `Switch`, `LinearProgressIndicator`, `SnackbarHost`; outlined containers) | Emulator: Back up page in Dot light, and dark at font 1.5; folders sheet, Drives list, browser and selection in Dot light. Copy progress card, the progress bar and the dialogs: code |
| Cloud library (route `cloud-library`: dot heading and mono chips, the outlined banner, empty, offline, mobile-data, refused and loader states, the selection bar and the date-grouped `MediaGrid` of a `TileSource`; placeholder tiles drawn with the theme's paper and ink, and the tile marks drawn into the picture: on this phone, missing, "+N older", and "!" for a thumbnail that does not open) | Yes (kit `FilterChip`, `LinearProgressIndicator`, `AlertDialog`, `DropdownMenu`; shared `Banner` and `EmptyState`) | Emulator on the debug demo library, 28 Dec 2026: every state in Classic light, the main ones in Dot light and dark and Classic dark, font 2.0 for the list, the partial-list banner, mobile data and the menu; the marks in Classic light and Dot dark (blurred private tiles included). The Restore sheet and card have their own row |
| Cloud viewer (route `cloud-viewer`: black pager, the opening pill with size and percent, notices with their one button, the dotted seek bar and spinner with "Loading this part", the Info sheet with older copies; the notice cards, pill and buttons use the dark scheme on the always-black page, as the Vault viewer does) | Yes (kit `ModalBottomSheet`, `FilledTonalButton`, `Slider`, `DotSeekBar`, `CircularProgressIndicator`, `DotHeading`, `DotDivider`) | Emulator on the debug demo library, 28 Dec 2026: photo opening, blurred private poster until opened, mobile data, damaged, missing, no room, offline with Try again, refused, zoom, swipe, drag to dismiss and Info in Classic light; the opening pill, mobile data, damaged, buffering video, Info and the dotted seek bar in Dot dark; mobile data, damaged and buffering video at font 2.0. A real H.264 clip played, sought back and forth, buffered and failed at 60% through the cloud video source. Not seen: TalkBack |
| Cloud restore sheet and card (the sheet over the library, its selection bar and the viewer; the card pinned at the top of the library: going with the kit progress, paused, no room, stopped, refused, done and partial failure with Show them, Try again and Clear; counts in mono, outlined container, `dotCase` buttons) | Yes (kit `ModalBottomSheet`, `Switch`, `LinearProgressIndicator`, `CircularProgressIndicator`, `DotHeading`; the card is the Banner's outline and tones) | Emulator on the debug demo queue, 28 Dec 2026: the sheet (facts, mobile data switch on and off, all-here, a running backup with Stop) in Classic light and Dot dark and at font 2.0 (facts scroll, Restore and Cancel pinned); the card going, paused, no room, refused, done, partial failure and in Trash in Classic light, going, stopped and partial in Dot dark, going and partial at font 2.0 (the buttons wrap). Select all then Restore then Stop in Dot dark. Not seen: TalkBack, the dark Classic card |
| Back up photos with a bucket (cloudlib integration): the Cloud library row under the bucket's Destination (shown only with the key on this phone), the restore card under the status card (the same card as the library's, without Open Back up), and Back up now off with "Restoring from the bucket. Back up when it ends." (both buttons, polite live line) | Yes (shared `NavRow` and segment shapes; the card's own Dot look; kit `Button` via `dotCase`) | Emulator over the integration harness, 28 Dec 2026: Classic light (the row, the card going, stopped, paused and done with failures, Back up now off with its line), Dot dark (the card, the row) and Dot dark at font 2.0 (the card's words and buttons wrap). Not seen: Classic dark, Dot light |
| Settings: Smart search page (paragraph, model files, index, indexing switches), Privacy row | Yes | Emulator, dark |
| Model download consent sheet (kit `ModalBottomSheet`, three-dot handle, icon well, file lines, Download / Not now) | Yes | Emulator, Dot dark and light, Standard light and dark, and at font scale 1.5 in Dot dark and Standard light (the facts scroll, Download and Not now stay in reach) |
| Settings: Privacy, model downloads (statement card, Allow model downloads with its confirm dialog, Download on mobile data, Downloaded models row, On this phone only row) | Yes | Emulator, same combinations. The delete dialogs and the "Delete all models" row need a downloaded model: Code |
| Settings: Smart search, Model files with Download (about 150 MB) next to Choose folder and Choose files | Yes | Emulator, same combinations. Progress bar, Cancel, Download now on mobile data and the failure texts need a running download: Code, and the words are unit tested (`ModelsTextTest`) |
| Onboarding: welcome, manage-media sheet, library loading | Yes | Code (needs a fresh install) |
| Partial-access banner (shared `Banner`) | Yes, already Dot | Code |
| Utilities "Map" row (`SegmentedListItem`, mini dot world in the ink colour) | Yes | Emulator (Standard look, light); Dot and dark are code |
| Map screen (land dots, photo dots in the theme colours, zoom and recenter buttons, "no location" chip) | Yes (kit chip and buttons, canvas reads the look's colours) | Emulator (Standard look, light); Dot and dark are code |
| Map cluster sheet and the "Open all" photo list | Yes (kit `ModalBottomSheet`, `MediaGrid`) | Emulator (Standard look, light); Dot and dark are code |
| Map empty states (reading, no permission, no GPS) | Yes (shared `EmptyState`) | Code |
| Convert to HEIC... and Compress... sheets (viewer > More, selection menu): kit sheet, chips, checkbox, switch, loader, progress, outlined choice rows, dot heading | Yes | Code (kit guard test); emulator in Dot noted in HEIC-CONVERT.md |
| Tags: Utilities card, Tags list, a tag's grid, tag options sheet | Yes (dot heading, mono counts, outlined groups) | Code |
| Tags: tag sheet from the selection menu, Info sheet tags row (chips, stars, colour dots) | Yes (kit sheet, chips, dot heading) | Code |
| Tags: "Tags could not be read" notice (Info row, Tag sheet, Tags list) with Try again | Yes (text and a kit text button, scheme colours) | Code |
| Search: tag chips on the start page, Rating and Tags groups in the filter sheet | Yes (kit chips) | Code |
| Viewer: Live Text chip, line overlay (dark halo under a white outline, dotted in Dot; picked lines tinted, red in Dot) and the Copy, Copy all, Share text, Done toolbar | Yes (the overlay is drawn on a canvas in the look's colours, no Material component; `DotPalette.SIGNAL_DARK` for the picked fill) | Emulator, release build, Standard and Dot; the chip and toolbar at font scale 1.5. Dark is the viewer's own always-dark ground |
| Settings: Live Text page (honest copy, three switches, index progress, Scan now, Pause, Delete text index) and its Privacy row | Yes | Emulator, release build, Standard light, Dot light and Dot dark; font scale 1.5 for the page is code |
| Search: "Text in photos" list under the results (photo, excerpt with the matched words marked, date) | Yes (outlined rows, bold underlined match, mono header in Dot) | Emulator, release build, Standard and Dot light; dark and font scale 1.5 are code |
| Viewer: "Get Live Text" chip (cloud icon, black 50%; dotted in Dot) while the model files are not on the phone, and the consent sheet it opens | Yes (`OverlayChip`, the kit `ModalBottomSheet` of the model downloads) | Emulator, release build, Standard; Dot and the sheet's own looks are code and the model-download rows above |
| Settings: Live Text > Model files (state line, Download (about 16 MB), progress, Cancel, Try again) | Yes (`ModelActions`, `ModelProgress`, the shared `RowSurface`) | Emulator, release build, Standard, model missing; the running download needs a real host: Code |

## Components

| Component | Dot | Verified |
|---|---|---|
| `ModalBottomSheet` (surface, outline from the handle, scrim) | Kit wrapper | Emulator |
| `AlertDialog` (surface, outline, no tonal fill) | Kit wrapper | Code |
| `DropdownMenu` (surface, outline, mono items) | Kit wrapper | Emulator |
| Date and time pickers | Kit wrappers | Emulator |
| `Slider` (visible inactive track) | Kit wrapper | Emulator (Markup) |
| `Switch` (transparent unchecked track) | Kit wrapper | Emulator |
| `Checkbox` (round check, dotted ring) | Kit wrapper | Code |
| `RadioButton` | Kit wrapper (pass-through) | Code |
| Filter, assist, input chips (capsule, outline) | Kit wrappers | Emulator |
| Progress (dot row, dot loader, dot ring) | Kit wrappers | Code |
| Tonal buttons (outlined under Dot) | Kit wrappers | Code |
| `SnackbarHost` (capsule snackbar; Dot dark scheme over the black viewers) | Kit wrapper | Code |
| Top bars once scrolled (plain background, 1 dp hairline) | `scrolledBarColor`, `dotBarHairline` | Emulator (Library) |
| Empty states | Yes | Emulator (Trash) |
| Segmented control at large text (Folder layout, Free up age, Headers): labels that do not fit side by side stack in one column or make a grid of equal cells, in a rounded-rectangle outline with the inverted thumb sliding to the chosen row; a row that fits is the capsule as before | Yes (`SegmentedChoice`) | Emulator, Dot light and Classic, font 2.0 (Folder layout, two rows); the Free up age 2 x 2 grid and a one-column wrapped label are code |
| List group outlines (joined rows with dotted dividers) | Yes (`dotSegmentOutline`: the sides of a row run to the row below, no hairline notch) | Emulator, Dot light, Cleanup rows |
| Tool card (`ToolCard`) | Yes (only shown in Dot under Cleanup: outline, no fill, row title and status type, chevron; the Utilities tab draws `ToolGroup`) | Emulator, Dot light |

## Not Dot yet

| Item | Why |
|---|---|
| Main-screen snackbars in `ui/AppRoot.kt` | AppRoot is integrator-owned: swap its `SnackbarHost` import to the kit one and drop its allow-list entry |
| Editor top bar, Save flow and its dialog; Edit date option rows | Owned by the save-options work; allow-listed until it lands |
| Date picker mode toggle (filled pencil) | Drawn inside Material's picker, no slot |
| Editor canvas rounded corners (`EditorCanvas.kt`) | Outside the tool panels this pass could touch |
| Dialog titles and button labels | Titles stay sans; button case is mixed (some call sites use `dotCase`, others not) and long capitals stack the two buttons. Not a change the `AlertDialog` wrapper can make: Compose has no text transform, so each of the 48 call sites (30 files, 4 call sites in files that Free up space and backup own) has to wrap its button labels in `dotCase`. Looked at 28 Dec 2026 (settings-31) and left for a pass that owns all of them |
| People: review overflow menu, name field shape, page transitions under the shutter | Material internals or out of this pass |
| Vault headlines, About card | Long sentences stay sans |
| Fast scroller bubble | `FastScroller.kt` is perf-tuned and was left alone |
