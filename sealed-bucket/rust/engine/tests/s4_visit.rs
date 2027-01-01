//! Kotlin `LibraryVisitTest`: one visit of the library screen over a test's parts (Kotlin `VisitParts`): the state it shows,
//! mobile data, the session's life with the screens, Clear saved copies and names on demand.

use gcb_engine::entry::CloudEntry;
use gcb_engine::error::{CloudWhy, OpenWhy};
use gcb_engine::library::index::LibraryIndex;
use gcb_engine::library::originals::OpenResult;
use gcb_engine::library::reader::CloudReader;
use gcb_engine::library::rows::{LibraryRows, LibraryState, Marks, PhonePlace};
use gcb_engine::library::segments::SegmentCache;
use gcb_engine::library::thumbs::ThumbResult;
use gcb_engine::library::visit::{LibraryOpen, LibraryParts, LibraryVisit, OriginalOpener, PhoneMarks, SizeOf, TakenOf, ThumbSource, RECHECK_MS, WARM_ID};
use gcb_engine::ports::{Link, Method, NoLog};
use gcb_engine::testkit::s4::{entry, id, name, plain, LibRig};
use gcb_engine::testkit::{Fault, ManualClock, MemStore};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Default)]
struct Seen {
    readers: Mutex<Vec<Arc<CloudReader>>>,
    asked: Mutex<Vec<String>>,
    dates: Mutex<Vec<TakenOf>>,
    cleared: AtomicUsize,
    forgot: AtomicUsize,
    /// How many times the phone was looked at.
    looks: AtomicUsize,
    /// The phone's look panics (a host callback that threw through the bindings).
    panics: std::sync::atomic::AtomicBool,
    /// How long opening a session takes (it reads saved files and unwraps the keys).
    open_ms: std::sync::atomic::AtomicU64,
    /// The ids whose saved thumbnail and whose saved copy the visit dropped.
    thumbs_forgotten: Mutex<Vec<String>>,
    copies_forgotten: Mutex<Vec<String>>,
}

struct Parts {
    rig: Arc<LibRig>,
    keep: Arc<MemStore>,
    clock: Arc<ManualClock>,
    refuse: Mutex<Option<CloudWhy>>,
    /// The files the cheap tiers find on this phone; `None`: the phone cannot be asked. A test changes it as the phone changes.
    here: Mutex<Option<HashSet<String>>>,
    /// The phone's own files by object id.
    copies: HashMap<String, String>,
    seen: Arc<Seen>,
}

struct Thumbs {
    reader: Arc<CloudReader>,
    copies: HashMap<String, String>,
    seen: Arc<Seen>,
}

impl ThumbSource for Thumbs {
    fn jpeg(&self, _id: &str, allow_metered: bool) -> ThumbResult {
        match self.reader.gate(allow_metered) {
            Some(why) => ThumbResult::Unavailable { why, refused: None },
            None => ThumbResult::Jpeg(vec![0xff, 0xd8]),
        }
    }

    fn on_phone(&self, id: &str) -> Option<String> {
        // The first look (the warm-up) reads the phone's library: that is what panics.
        assert!(!(self.seen.panics.load(Ordering::SeqCst) && id == WARM_ID), "the phone's library could not be read");
        self.seen.asked.lock().unwrap().push(id.to_owned());
        self.copies.get(id).cloned()
    }

    fn forget(&self, id: &str) {
        self.seen.thumbs_forgotten.lock().unwrap().push(id.to_owned());
    }
}

struct Originals {
    reader: Arc<CloudReader>,
    size_of: SizeOf,
    copies: HashMap<String, String>,
    seen: Arc<Seen>,
}

impl OriginalOpener for Originals {
    fn photo(&self, id: &str, allow_metered: bool, _progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        let failed = |why| OpenResult::Failed { why, refused: None, need_bytes: 0 };
        if (self.size_of)(id).is_none() {
            return failed(OpenWhy::Missing);
        }
        match self.reader.gate(allow_metered) {
            Some(why) => failed(why),
            None => OpenResult::InMemory(vec![1, 2, 3]),
        }
    }

    fn on_phone(&self, id: &str) -> Option<String> {
        self.copies.get(id).cloned()
    }

    fn forget(&self, id: &str) {
        self.seen.copies_forgotten.lock().unwrap().push(id.to_owned());
    }
}

struct Here(HashSet<String>);

impl PhoneMarks for Here {
    fn is_here_cheaply(&self, id: &str) -> bool {
        self.0.contains(id)
    }

    fn place(&self, entry: &CloudEntry) -> PhonePlace {
        if self.0.contains(&entry.id) { PhonePlace::Here { folder: entry.folder.clone() } } else { PhonePlace::NotFound }
    }
}

impl LibraryParts for Parts {
    fn open(&self) -> LibraryOpen {
        std::thread::sleep(Duration::from_millis(self.seen.open_ms.load(Ordering::SeqCst)));
        if let Some(why) = *self.refuse.lock().unwrap() {
            return LibraryOpen::Cannot(why);
        }
        let r = self.rig.reader();
        self.seen.readers.lock().unwrap().push(r.clone());
        LibraryOpen::Ready(r)
    }

    fn index(&self, reader: &Arc<CloudReader>) -> LibraryIndex {
        let cache = Arc::new(SegmentCache::new(self.keep.clone(), &reader.stamp, Arc::new(NoLog)));
        LibraryIndex::new(reader.clone(), cache, Marks::Each(Arc::new(|f: &str| f == "Private/")), self.clock.clone(), Arc::new(NoLog))
    }

    fn thumbs(&self, reader: &Arc<CloudReader>, taken_of: TakenOf) -> Arc<dyn ThumbSource> {
        self.seen.dates.lock().unwrap().push(taken_of);
        Arc::new(Thumbs { reader: reader.clone(), copies: self.copies.clone(), seen: self.seen.clone() })
    }

    fn originals(&self, reader: &Arc<CloudReader>, size_of: SizeOf) -> Arc<dyn OriginalOpener> {
        Arc::new(Originals { reader: reader.clone(), size_of, copies: self.copies.clone(), seen: self.seen.clone() })
    }

    fn phone_marks(&self, _reader: &Arc<CloudReader>) -> Option<Arc<dyn PhoneMarks>> {
        self.seen.looks.fetch_add(1, Ordering::SeqCst);
        assert!(!self.seen.panics.load(Ordering::SeqCst), "the phone's library could not be read");
        self.here.lock().unwrap().clone().map(|h| Arc::new(Here(h)) as Arc<dyn PhoneMarks>)
    }

    fn forget_saved(&self) {
        self.seen.forgot.fetch_add(1, Ordering::SeqCst);
        SegmentCache::forget(&*self.keep);
    }

    fn clear_saved_copies(&self) {
        self.seen.cleared.fetch_add(1, Ordering::SeqCst);
    }
}

struct T {
    rig: Arc<LibRig>,
    keep: Arc<MemStore>,
    clock: Arc<ManualClock>,
}

impl T {
    fn new() -> T {
        T { rig: Arc::new(LibRig::new()), keep: Arc::new(MemStore::new()), clock: Arc::new(ManualClock::new(1_000_000)) }
    }

    fn parts(&self, here: Option<HashSet<String>>, copies: HashMap<String, String>) -> Arc<Parts> {
        Arc::new(Parts { rig: self.rig.clone(), keep: self.keep.clone(), clock: self.clock.clone(), refuse: Mutex::new(None), here: Mutex::new(here), copies, seen: Arc::default() })
    }

    fn plain_parts(&self) -> Arc<Parts> {
        self.parts(Some(HashSet::new()), HashMap::new())
    }

    fn visit(&self, parts: &Arc<Parts>) -> Arc<LibraryVisit> {
        let v = LibraryVisit::with_parts(parts.clone(), self.clock.clone(), Arc::new(NoLog));
        v.screen_started();
        v
    }

    /// Segments of 3 files each; files 4 and 5 sit in a private folder.
    fn fill(&self, segments: u32) {
        for k in 1..=segments {
            let es: Vec<_> = (0..3)
                .map(|j| {
                    let n = (k - 1) * 3 + j + 1;
                    let mut e = entry(n);
                    if (4..=5).contains(&n) {
                        e.folder = "Private/".into();
                    }
                    e
                })
                .collect();
            self.rig.put_segment(&name(k), &plain(k, &es, &[], &[]));
        }
    }

    fn requests(&self) -> usize {
        self.rig.bucket.requests().len()
    }
}

/// The state a read ends in.
fn settled(v: &LibraryVisit) -> LibraryState {
    v.settle();
    let s = v.state();
    assert!(!matches!(s, LibraryState::Idle | LibraryState::Reading { .. }), "the visit did not settle: {s:?}");
    s
}

fn ready(s: LibraryState) -> (gcb_engine::library::rows::LibraryRows, gcb_engine::library::rows::LibraryHealth, i64) {
    match s {
        LibraryState::Ready { rows, health, saved_at_ms, fresh } => {
            assert!(fresh);
            (rows, health, saved_at_ms)
        }
        other => panic!("not ready: {other:?}"),
    }
}

#[test]
fn a_first_visit_reads_the_bucket_and_is_ready_with_the_files_on_this_phone_marked() {
    let t = T::new();
    t.fill(3);
    let library = t.visit(&t.parts(Some(HashSet::from([id(2)])), HashMap::new()));
    library.refresh(false);
    let (rows, health, _) = ready(settled(&library));
    assert_eq!(9, rows.size());
    assert!(!health.damaged());
    let marked: Vec<String> = (0..rows.size()).filter(|i| rows.on_phone(*i)).map(|i| rows.id(i)).collect();
    assert_eq!(vec![id(2)], marked, "the cheap tiers mark the one file the phone has");
    assert!(rows.is_private(rows.index_of(&id(4)) as u32), "a private folder now blurs its tiles");
    assert_eq!(0, t.rig.writes(), "browse writes nothing, ever");
}

#[test]
fn a_phone_that_cannot_be_asked_marks_nothing() {
    let t = T::new();
    t.fill(3);
    let parts = t.parts(None, HashMap::new());
    let library = t.visit(&parts);
    library.refresh(false);
    let (rows, ..) = ready(settled(&library));
    assert_eq!(0, (0..rows.size()).filter(|i| rows.on_phone(*i)).count());
    assert_eq!(1, parts.seen.looks.load(Ordering::SeqCst), "a phone that cannot be asked is asked once a read, not once a row");
    assert_eq!(PhonePlace::NotChecked, library.phone_place(&id(2)));
}

#[test]
fn a_phone_that_could_not_be_asked_for_the_list_is_asked_again_when_info_opens() {
    let t = T::new();
    t.fill(3);
    let parts = t.parts(None, HashMap::new());
    let library = t.visit(&parts);
    library.refresh(false);
    ready(settled(&library));
    // Access to photos was given back since the list was read.
    *parts.here.lock().unwrap() = Some(HashSet::from([id(2)]));
    assert_eq!(PhonePlace::Here { folder: "DCIM/Camera/".into() }, library.phone_place(&id(2)));
}

/// Info asks the phone as it is now: a file restored after the list was read is on this phone in Info at once.
#[test]
fn info_finds_a_file_restored_after_the_list_was_read() {
    let t = T::new();
    t.fill(3);
    let parts = t.plain_parts();
    let library = t.visit(&parts);
    library.refresh(false);
    let (rows, ..) = ready(settled(&library));
    assert!(!rows.on_phone(rows.index_of(&id(2)) as u32));
    assert_eq!(PhonePlace::NotFound, library.phone_place(&id(2)));
    parts.here.lock().unwrap().as_mut().unwrap().insert(id(2));
    assert_eq!(PhonePlace::Here { folder: "DCIM/Camera/".into() }, library.phone_place(&id(2)));
}

#[test]
fn a_second_visit_shows_the_saved_list_at_once_then_checks_the_bucket() {
    let t = T::new();
    t.fill(3);
    let parts = t.plain_parts();
    let first = t.visit(&parts);
    first.refresh(false);
    ready(settled(&first));
    first.end();
    t.rig.put_segment(&name(4), &plain(4, &[entry(10), entry(11), entry(12)], &[], &[]));
    let second = t.visit(&parts);
    let seen: Arc<Mutex<Vec<LibraryState>>> = Arc::default();
    let (s2, v2) = (seen.clone(), Arc::downgrade(&second));
    t.rig.bucket.inject(1, Fault::Slow { ms: 1 }, move |r| {
        if r.method == Method::Get && r.key.is_empty() && r.has("list-type")
            && let Some(v) = v2.upgrade()
        {
            s2.lock().unwrap().push(v.state());
        }
        false
    });
    second.refresh(false);
    let (rows, ..) = ready(settled(&second));
    let seen = seen.lock().unwrap();
    let Some(LibraryState::Reading { rows: Some(shown), saved_at_ms, .. }) = seen.first() else { panic!("not reading at the listing: {seen:?}") };
    assert_eq!(9, shown.size(), "the saved list shows while the bucket is asked");
    assert!(*saved_at_ms > 0, "and says when it was saved");
    assert_eq!(12, rows.size(), "the new part merged in");
}

#[test]
fn offline_shows_the_saved_list_and_asks_nothing() {
    let t = T::new();
    t.fill(3);
    let parts = t.plain_parts();
    let first = t.visit(&parts);
    first.refresh(false);
    let (_, _, saved_at) = ready(settled(&first));
    first.end();
    t.rig.link.set(Link::Offline);
    let before = t.requests();
    let second = t.visit(&parts);
    second.refresh(false);
    let LibraryState::Offline { rows: Some(rows), saved_at_ms } = settled(&second) else { panic!("not offline with rows") };
    assert_eq!(9, rows.size());
    assert_eq!(saved_at, saved_at_ms);
    assert_eq!(before, t.requests(), "no request offline");
    SegmentCache::forget(&*t.keep);
    let third = t.visit(&parts);
    third.refresh(false);
    assert!(matches!(settled(&third), LibraryState::Offline { rows: None, .. }), "no saved list at all: nothing to show");
}

#[test]
fn a_bucket_that_does_not_answer_is_try_again_with_the_saved_list_and_a_refusal_shows_nothing() {
    let t = T::new();
    t.fill(3);
    let parts = t.plain_parts();
    let first = t.visit(&parts);
    first.refresh(false);
    ready(settled(&first));
    first.end();
    t.rig.bucket.inject(10, Fault::status(503, "SlowDown"), |s| s.method == Method::Get && s.key.is_empty() && s.has("list-type"));
    let second = t.visit(&parts);
    second.refresh(false);
    let LibraryState::Refused { why, rows: Some(rows), .. } = settled(&second) else { panic!("not refused with the saved list") };
    assert_eq!(CloudWhy::NoConnection, why);
    assert_eq!(9, rows.size(), "what is saved shows meanwhile");
    second.end();
    let other: [u8; 32] = core::array::from_fn(|i| i as u8 + 200);
    t.rig.put("k", &gcb_core::container::seal_key_object(&t.rig.code, &other).unwrap());
    let third = t.visit(&parts);
    third.refresh(false);
    assert!(matches!(settled(&third), LibraryState::Refused { why: CloudWhy::WrongCode, rows: None, .. }));
}

#[test]
fn no_session_is_refused_with_its_reason() {
    let t = T::new();
    let parts = t.plain_parts();
    *parts.refuse.lock().unwrap() = Some(CloudWhy::NotAllowed);
    let library = t.visit(&parts);
    library.refresh(false);
    assert!(matches!(settled(&library), LibraryState::Refused { why: CloudWhy::NotAllowed, rows: None, .. }));
    assert_eq!(0, t.requests(), "nothing is asked of a bucket the consent does not allow");
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::Refused, refused: Some(CloudWhy::NotAllowed) }, library.thumbnail(&id(1), true));
    assert_eq!(None, library.details(&id(1)));
}

#[test]
fn on_mobile_data_nothing_is_fetched_until_the_tap_which_holds_for_the_list_and_thumbnails_but_never_for_an_original() {
    let t = T::new();
    t.fill(3);
    t.rig.link.set(Link::Metered);
    let parts = t.plain_parts();
    let library = t.visit(&parts);
    library.refresh(false);
    assert!(matches!(settled(&library), LibraryState::NeedsMeteredOk { .. }));
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::NeedsMetered, refused: None }, library.thumbnail(&id(1), false));
    assert_eq!(0, t.requests(), "nothing at all is asked of the bucket before the tap");
    library.refresh(true);
    ready(settled(&library));
    library.refresh(false);
    assert!(matches!(settled(&library), LibraryState::Ready { .. }));
    assert!(matches!(library.thumbnail(&id(2), false), ThumbResult::Jpeg(_)), "the tap holds for the thumbnails");
    assert_eq!(OpenResult::Failed { why: OpenWhy::NeedsMetered, refused: None, need_bytes: 0 }, library.photo(&id(3), false, &mut |_, _| {}), "an original asks for its own tap");
    library.end();
    let next = t.visit(&parts);
    next.refresh(false);
    assert!(matches!(settled(&next), LibraryState::NeedsMeteredOk { .. }), "a new visit asks again");
}

#[test]
fn the_session_closes_when_no_screen_of_the_visit_is_on_and_a_new_one_reads_names_from_the_saved_list() {
    let t = T::new();
    t.fill(3);
    let parts = t.plain_parts();
    let library = t.visit(&parts);
    library.refresh(false);
    ready(settled(&library));
    library.screen_started();
    library.screen_stopped();
    let readers = || parts.seen.readers.lock().unwrap().clone();
    assert!(!readers()[0].closed(), "the viewer keeps the session");
    library.screen_stopped();
    assert!(readers()[0].closed(), "no screen on: every request ends, the key is wiped");
    library.screen_started();
    let e = library.details(&id(5)).unwrap();
    assert_eq!(2, readers().len());
    assert_eq!(("IMG_5.jpg", "Private/"), (e.name.as_str(), e.folder.as_str()));
    library.end();
    assert!(readers().iter().all(|r| r.closed()));
    assert_eq!(None, library.details(&id(5)), "nothing of an ended visit runs on");
}

#[test]
fn no_new_session_opens_while_no_screen_of_the_visit_is_on() {
    let t = T::new();
    t.fill(3);
    let parts = t.plain_parts();
    let library = t.visit(&parts);
    library.refresh(false);
    ready(settled(&library));
    library.screen_stopped();
    assert!(parts.seen.readers.lock().unwrap()[0].closed());
    let asked = t.requests();
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::Closed, refused: None }, library.thumbnail(&id(1), false));
    assert_eq!(OpenResult::Failed { why: OpenWhy::Closed, refused: None, need_bytes: 0 }, library.photo(&id(2), false, &mut |_, _| {}));
    assert_eq!(None, library.details(&id(2)));
    assert_eq!(1, parts.seen.readers.lock().unwrap().len(), "no session was opened and no key loaded");
    assert_eq!(asked, t.requests(), "nothing was asked of the bucket");
    assert!(matches!(library.state(), LibraryState::Ready { .. }), "what was shown stays");
    library.screen_started();
    assert!(matches!(library.thumbnail(&id(1), false), ThumbResult::Jpeg(_)), "the screen is back: a new session at the next need");
    assert_eq!(2, parts.seen.readers.lock().unwrap().len());
}

#[test]
fn a_viewer_before_any_list_of_this_process_knows_the_sizes_from_the_saved_list() {
    let t = T::new();
    t.fill(3);
    let parts = t.parts(None, HashMap::new());
    let first = t.visit(&parts);
    first.refresh(false);
    ready(settled(&first));
    first.end();
    t.rig.link.set(Link::Metered);
    let library = t.visit(&parts);
    assert!(matches!(library.state(), LibraryState::Idle));
    let photo = library.photo(&id(7), false, &mut |_, _| {});
    assert_eq!(OpenResult::Failed { why: OpenWhy::NeedsMetered, refused: None, need_bytes: 0 }, photo, "known from the saved list, so it asks for mobile data");
    assert_eq!(PhonePlace::NotChecked, library.phone_place(&id(7)));
}

#[test]
fn a_list_checked_a_moment_ago_is_not_listed_again_when_a_screen_comes_back() {
    let t = T::new();
    t.fill(3);
    let library = t.visit(&t.plain_parts());
    library.refresh(false);
    ready(settled(&library));
    // A visit lists the segments once and the objects once (to compare them with the list).
    let lists = || (t.rig.lists_of("x/"), t.rig.lists_of("o/"));
    assert_eq!((1, 1), lists());
    library.refresh(false);
    library.settle();
    assert_eq!((1, 1), lists());
    t.clock.advance(RECHECK_MS + 1);
    library.refresh(false);
    library.settle();
    assert_eq!((2, 2), lists());
}

#[test]
fn clear_saved_copies_forgets_the_list_and_the_next_read_fetches_everything() {
    let t = T::new();
    t.fill(3);
    let parts = t.plain_parts();
    let library = t.visit(&parts);
    library.refresh(false);
    ready(settled(&library));
    let gets = t.rig.segment_gets();
    library.clear_saved();
    assert!(matches!(library.state(), LibraryState::Idle));
    assert_eq!(1, parts.seen.cleared.load(Ordering::SeqCst), "the copies of what was opened go too");
    assert!(t.keep.names().iter().all(|n| !n.starts_with("cloud-library/x/")));
    library.refresh(false);
    ready(settled(&library));
    assert_eq!(gets + 3, t.rig.segment_gets());
}

#[test]
fn clear_saved_copies_with_no_session_clears_the_copies_of_what_was_opened() {
    let t = T::new();
    let parts = t.plain_parts();
    *parts.refuse.lock().unwrap() = Some(CloudWhy::NoSecrets);
    let library = t.visit(&parts);
    library.clear_saved();
    assert_eq!(1, parts.seen.cleared.load(Ordering::SeqCst));
    assert_eq!(1, parts.seen.forgot.load(Ordering::SeqCst), "the saved list goes all the same");
}

#[test]
fn the_visit_asks_the_phones_own_file_warms_the_first_question_and_passes_the_dates() {
    let t = T::new();
    t.fill(3);
    let parts = t.parts(Some(HashSet::new()), HashMap::from([(id(2), "content://media/2".to_owned())]));
    let library = t.visit(&parts);
    library.refresh(false);
    let (rows, ..) = ready(settled(&library));
    let end = Instant::now() + Duration::from_secs(5);
    while parts.seen.asked.lock().unwrap().is_empty() && Instant::now() < end {
        std::thread::sleep(Duration::from_millis(5));
    }
    assert_eq!(vec![WARM_ID.to_owned()], *parts.seen.asked.lock().unwrap(), "warmed when the session opened, with no tile asked");
    assert_eq!(Some("content://media/2".to_owned()), library.thumbnail_on_phone(&id(2)));
    assert_eq!(Some("content://media/2".to_owned()), library.original_on_phone(&id(2)));
    assert_eq!(None, library.thumbnail_on_phone(&id(3)));
    let taken_of = parts.seen.dates.lock().unwrap()[0].clone();
    assert_eq!(Some(rows.taken_ms(rows.index_of(&id(3)) as u32)), taken_of(&id(3)));
    assert_eq!(None, taken_of(&id(99)), "an id the list does not name");
    library.screen_stopped();
    assert_eq!(None, library.thumbnail_on_phone(&id(2)), "no screen on: no session is opened to ask");
}

#[test]
fn names_are_read_when_asked_and_info_says_where_a_file_is() {
    let t = T::new();
    t.fill(3);
    let library = t.visit(&t.parts(Some(HashSet::from([id(6)])), HashMap::new()));
    library.refresh(false);
    ready(settled(&library));
    for n in 1..=9 {
        assert_eq!(format!("IMG_{n}.jpg"), library.details(&id(n)).unwrap().name);
    }
    assert_eq!(None, library.details(&id(99)));
    assert!(library.older_copies(&id(1)).is_empty());
    assert_eq!(PhonePlace::Here { folder: "DCIM/Camera/".into() }, library.phone_place(&id(6)));
    assert_eq!(PhonePlace::NotFound, library.phone_place(&id(7)));
    assert_eq!(PhonePlace::NotChecked, library.phone_place(&id(99)));
}

/// Kotlin `MarksPending`: until the look at the phone came back, and when the phone could not be asked, the rows say the
/// marks are not known, so "Not on this phone" lists none rather than everything.
#[test]
fn rows_say_the_marks_are_not_known_when_the_phone_could_not_be_asked() {
    let t = T::new();
    t.fill(3);
    let library = t.visit(&t.parts(None, HashMap::new()));
    library.refresh(false);
    let (rows, ..) = ready(settled(&library));
    assert!(!rows.marks_known(), "a phone that could not be asked: not known");
    let asked = t.visit(&t.parts(Some(HashSet::from([id(2)])), HashMap::new()));
    asked.refresh(false);
    let (rows, ..) = ready(settled(&asked));
    assert!(rows.marks_known());
    assert!(rows.on_phone(rows.index_of(&id(2)) as u32));
    assert!(!LibraryRows::empty().marks_pending().marks_known());
}

/// Kotlin `aFirstLookThatThrowsAnythingDoesNotEndTheSession`: a look at the phone that panics (a host callback that threw)
/// leaves no one waiting: the list is ready, the marks are not known, and a tile's "on this phone" answers.
#[test]
fn a_first_look_that_panics_does_not_end_the_session_or_leave_anyone_waiting() {
    let t = T::new();
    t.fill(3);
    let parts = t.plain_parts();
    parts.seen.panics.store(true, Ordering::SeqCst);
    let library = t.visit(&parts);
    let (tx, rx) = std::sync::mpsc::channel();
    let l = library.clone();
    std::thread::spawn(move || {
        l.refresh(false);
        l.settle();
        let on_phone = l.thumbnail_on_phone(&id(1));
        let original = l.original_on_phone(&id(1));
        tx.send((l.state(), on_phone, original)).unwrap();
    });
    let (state, on_phone, original) = rx.recv_timeout(Duration::from_secs(10)).expect("a panicked look left a waiter blocked");
    let (rows, ..) = ready(state);
    assert_eq!(9, rows.size());
    assert!(!rows.marks_known());
    assert_eq!((None, None), (on_phone, original));
    assert_eq!(1, parts.seen.readers.lock().unwrap().len(), "one session");
    assert!(!parts.seen.readers.lock().unwrap()[0].closed(), "still open");
    assert!(library.details(&id(1)).is_some());
}

/// Review L7: Clear saved copies during a long first read stops it rather than waiting it out.
#[test]
fn clear_saved_copies_during_a_long_read_does_not_wait_for_it() {
    let t = T::new();
    t.rig.fill(40, 3, 1);
    t.rig.bucket.inject(40, Fault::Slow { ms: 600 }, |s| s.method == Method::Get && s.key.starts_with("x/"));
    let library = t.visit(&t.plain_parts());
    library.refresh(false);
    let end = Instant::now() + Duration::from_secs(10);
    while t.rig.segment_gets() == 0 {
        assert!(Instant::now() < end, "no segment was asked for");
        std::thread::sleep(Duration::from_millis(5));
    }
    let at = Instant::now();
    library.clear_saved();
    assert!(at.elapsed() < Duration::from_millis(3000), "Clear waited {:?}", at.elapsed());
}

/// Review L9: the screen's `state()` never waits while a session opens (Kotlin's `StateFlow` read never blocks).
#[test]
fn the_state_is_read_at_once_while_a_session_opens() {
    let t = T::new();
    t.fill(3);
    let parts = t.plain_parts();
    parts.seen.open_ms.store(3000, Ordering::SeqCst);
    let library = t.visit(&parts);
    library.refresh(false);
    std::thread::sleep(Duration::from_millis(100));
    let at = Instant::now();
    let _ = library.state();
    assert!(at.elapsed() < Duration::from_millis(1500), "state() waited {:?}", at.elapsed());
    parts.seen.open_ms.store(0, Ordering::SeqCst);
    ready(settled(&library));
    assert_eq!(1, parts.seen.readers.lock().unwrap().len(), "one session");
}

#[test]
fn the_saved_thumbnail_and_copy_of_a_deleted_item_go_once_its_hold_is_over_and_stay_while_it_is_held() {
    let t = T::new();
    t.fill(1);
    let parts = t.plain_parts();
    let first = t.visit(&parts);
    first.refresh(false);
    ready(settled(&first));
    assert!(parts.seen.thumbs_forgotten.lock().unwrap().is_empty(), "nothing is deleted: nothing goes");
    first.end();
    // Item 1 is deleted and its purge time has come; item 2 is deleted and held; item 3 is live.
    let now = gcb_engine::ports::Clock::now_ms(&*t.clock);
    let del = |n: u32, at: i64, pa: i64| format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{}\",\"at\":{at},\"pa\":{pa}}}", id(n));
    let (due, held) = (del(1, 1000, now), del(2, 1000, i64::MAX));
    t.rig.put_segment(&name(2), &plain(2, &[], &[], &[&due, &held]));
    let next = t.visit(&parts);
    next.refresh(false);
    let (rows, _, _) = ready(settled(&next));
    assert_eq!((0..rows.size()).map(|i| rows.id(i)).collect::<Vec<_>>(), vec![id(3)], "neither deleted item is a tile");
    assert_eq!(*parts.seen.thumbs_forgotten.lock().unwrap(), vec![id(1)], "due: gone from this phone; held: kept for the list of deleted items; live: kept");
    assert_eq!(*parts.seen.copies_forgotten.lock().unwrap(), vec![id(1)]);
    // The hold of item 2 is cut short by a later line (erase now): the next read of the list drops it too.
    let held_out = del(2, 2000, now);
    t.rig.put_segment(&name(3), &plain(3, &[], &[], &[&held_out]));
    t.clock.advance(RECHECK_MS + 1);
    next.refresh(false);
    ready(settled(&next));
    let mut gone = parts.seen.thumbs_forgotten.lock().unwrap().clone();
    gone.sort();
    gone.dedup();
    let mut both = vec![id(1), id(2)];
    both.sort();
    assert_eq!(gone, both);
}

fn is_object_list(s: &gcb_engine::testkit::Seen) -> bool {
    s.method == Method::Get && s.key.is_empty() && s.has("list-type") && s.param("prefix").is_some_and(|p| p.starts_with('o'))
}

fn health_of(s: &LibraryState) -> gcb_engine::library::rows::LibraryHealth {
    match s {
        LibraryState::Ready { health, .. } => *health,
        other => panic!("not ready: {other:?}"),
    }
}

#[test]
fn the_list_is_shown_at_once_as_being_checked_and_then_with_the_files_only_the_bucket_holds() {
    use gcb_engine::library::rows::ObjectsCheck;
    let t = T::new();
    t.fill(1);
    // A file whose object is stored and whose entry is in no segment (a run killed before it stored one).
    let unnamed = t.rig.put_object(&entry(40));
    t.rig.bucket.inject(1, Fault::Slow { ms: 400 }, is_object_list);
    let library = t.visit(&t.parts(Some(HashSet::from([unnamed.clone()])), HashMap::new()));
    library.refresh(false);
    // The rows of the list are out while the bucket's own objects are still being listed.
    let end = Instant::now() + Duration::from_secs(10);
    while !matches!(library.state(), LibraryState::Ready { .. }) {
        assert!(Instant::now() < end, "the list was not shown");
        std::thread::sleep(Duration::from_millis(5));
    }
    let first = library.state();
    assert_eq!(ObjectsCheck::Checking, health_of(&first).objects, "Checking your library");
    assert!(!health_of(&first).complete());
    assert_eq!(3, first.rows().unwrap().size());
    // Then the look ends: the file is a row, from its own record, and marked as the others are.
    let (rows, health, _) = ready(settled(&library));
    assert_eq!(4, rows.size());
    assert_eq!((ObjectsCheck::Checked, 1, 0), (health.objects, health.unlisted, health.hidden));
    assert!(health.complete());
    assert!(rows.on_phone(rows.index_of(&unnamed) as u32), "the rows of the look are marked by the same look at the phone");
    assert_eq!(Some("IMG_40.jpg".to_owned()), library.details(&unnamed).map(|e| e.name));
    assert_eq!(0, t.rig.writes());
}

#[test]
fn a_look_at_the_objects_that_cannot_be_finished_is_said_and_one_the_screen_left_changes_nothing() {
    use gcb_engine::library::rows::ObjectsCheck;
    let t = T::new();
    t.fill(1);
    t.rig.put_object(&entry(40));
    t.rig.bucket.inject(100, Fault::status(503, "SlowDown"), is_object_list);
    let library = t.visit(&t.plain_parts());
    library.refresh(false);
    let (rows, health, _) = ready(settled(&library));
    assert_eq!(3, rows.size());
    assert_eq!(ObjectsCheck::Partial, health.objects);
    assert!(!health.complete(), "files may be in the bucket and not here");
    library.end();
    // The screen is left while the objects are listed: what was shown stays, and nothing of the look is.
    let t = T::new();
    t.fill(1);
    t.rig.put_object(&entry(40));
    t.rig.bucket.inject(1, Fault::Slow { ms: 300 }, is_object_list);
    let library = t.visit(&t.plain_parts());
    library.refresh(false);
    let end = Instant::now() + Duration::from_secs(10);
    while !t.rig.bucket.requests().iter().any(is_object_list) {
        assert!(Instant::now() < end, "the objects were not listed");
        std::thread::sleep(Duration::from_millis(5));
    }
    library.end();
    library.settle();
    assert_eq!(ObjectsCheck::Checking, health_of(&library.state()).objects);
    assert_eq!(3, library.state().rows().unwrap().size());
}

/// The row 3 leftover of stage 2: Kotlin drops the saved thumbnail and copy of a due id after **any** read of the list that
/// ended, whole or not (`LibraryVisit.visit`: `s.index.deleted()` with no `readWhole`), and so does this visit. What goes is
/// a saved copy on this phone, never the bucket's; the list of deleted items, which offers a put back, is the part that
/// needs a whole read, and `deleted()` gives none without one.
#[test]
fn the_saved_copies_of_a_due_id_go_after_a_read_that_is_not_whole_too_and_the_deleted_list_needs_a_whole_one() {
    let t = T::new();
    t.fill(1);
    let now = gcb_engine::ports::Clock::now_ms(&*t.clock);
    let due = format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{}\",\"at\":1000,\"pa\":{now}}}", id(1));
    t.rig.put_segment(&name(2), &plain(2, &[], &[], &[&due]));
    // A part that does not open: it may hold a later line.
    t.rig.put(&format!("x/{}", name(3)), &[7; 64]);
    let parts = t.plain_parts();
    let library = t.visit(&parts);
    library.refresh(false);
    let (rows, health, _) = ready(settled(&library));
    assert_eq!(1, health.unreadable);
    assert_eq!(2, rows.size());
    assert_eq!(*parts.seen.thumbs_forgotten.lock().unwrap(), vec![id(1)], "as Kotlin: after any read that ended");
    assert_eq!(*parts.seen.copies_forgotten.lock().unwrap(), vec![id(1)]);
    assert!(library.deleted().is_none(), "no put back is offered from a list that was not read whole");
    // Read whole, the same line is listed for the screen.
    t.rig.remove(&format!("x/{}", name(3)));
    t.clock.advance(RECHECK_MS + 1);
    library.refresh(false);
    ready(settled(&library));
    let deleted = library.deleted().expect("a whole read");
    assert_eq!(vec![&id(1)], deleted.keys().collect::<Vec<_>>());
    // A read that did not end (the bucket did not answer) drops nothing.
    let t = T::new();
    t.fill(1);
    t.rig.put_segment(&name(2), &plain(2, &[], &[], &[&due]));
    let parts = t.plain_parts();
    let library = t.visit(&parts);
    t.rig.bucket.inject(100, Fault::status(503, "SlowDown"), |s| s.method == Method::Get && s.key.starts_with("x/"));
    library.refresh(false);
    library.settle();
    assert!(parts.seen.thumbs_forgotten.lock().unwrap().is_empty());
}

#[test]
fn a_comparison_the_screen_stop_cut_short_is_started_again_when_the_screen_comes_back_at_once() {
    use gcb_engine::library::rows::ObjectsCheck;
    let t = T::new();
    t.fill(3);
    t.rig.put_object(&gcb_core::index::Entry { sha256: None, ..entry(101) });
    let object_lists = || t.rig.bucket.requests().iter().filter(|s| is_object_list(s)).count();
    // The comparison is slow: the list is on the screen, "Checking your library", when the app is left.
    t.rig.bucket.inject(1, Fault::Slow { ms: 4_000 }, is_object_list);
    let library = t.visit(&t.plain_parts());
    library.refresh(false);
    let end = Instant::now() + Duration::from_secs(10);
    while object_lists() == 0 {
        assert!(Instant::now() < end, "the comparison did not start");
        std::thread::sleep(Duration::from_millis(10));
    }
    assert_eq!(ObjectsCheck::Checking, health_of(&library.state()).objects);
    library.screen_stopped();
    // Back within the minute: nothing compares any more, so "Checking" must not count as a list that was just checked.
    library.screen_started();
    let until = Instant::now() + Duration::from_secs(12);
    let mut s = library.state();
    while Instant::now() < until {
        library.refresh(false);
        std::thread::sleep(Duration::from_millis(200));
        s = library.state();
        if matches!(&s, LibraryState::Ready { health, .. } if health.objects != ObjectsCheck::Checking) {
            break;
        }
    }
    let (rows, health, _) = ready(s);
    assert_eq!((ObjectsCheck::Checked, 1), (health.objects, health.unlisted), "the comparison ran again and ended");
    assert_eq!(10, rows.size());
    assert!(object_lists() >= 2, "the bucket's objects were listed again");
}

#[test]
fn a_look_that_could_not_be_finished_is_not_complete_and_try_again_asks_again_at_once() {
    use gcb_engine::library::rows::ObjectsCheck;
    let t = T::new();
    t.fill(3);
    t.rig.put_object(&gcb_core::index::Entry { sha256: None, ..entry(101) });
    let broken = Arc::new(std::sync::atomic::AtomicBool::new(true));
    let b = broken.clone();
    t.rig.bucket.inject(100, Fault::status(503, "SlowDown"), move |s| b.load(Ordering::SeqCst) && is_object_list(s));
    let library = t.visit(&t.plain_parts());
    library.refresh(false);
    let (rows, health, _) = ready(settled(&library));
    assert_eq!((9, ObjectsCheck::Partial), (rows.size(), health.objects));
    assert!(!health.complete());
    // Try again, within the minute: a list whose look was not finished is read again at once.
    broken.store(false, Ordering::SeqCst);
    let lists = t.rig.lists_of("x/");
    library.refresh(false);
    let (rows, health, _) = ready(settled(&library));
    assert_eq!(lists + 1, t.rig.lists_of("x/"));
    assert_eq!((10, ObjectsCheck::Checked, true), (rows.size(), health.objects, health.complete()));
    // And that one, complete, is not read again inside the minute.
    library.refresh(false);
    library.settle();
    assert_eq!(lists + 1, t.rig.lists_of("x/"));
}
