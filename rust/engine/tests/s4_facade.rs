//! The package's own visit (`Repository::library`, Kotlin `LibraryCaches.Parts`) over a test bucket, a fake phone and an
//! empty ledger: the private-folder rule, video through the visit, the phone's marks and Info, and Clear with no session.

use gcb_core::index::Entry;
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::library::chunks::{ChunkError, ChunkSource, CHUNK};
use gcb_engine::library::rows::{LibraryRows, LibraryState, Marks, PhonePlace};
use gcb_engine::library::visit::{LibraryHost, LibraryVisit};
use gcb_engine::ports::{Clock, Method, Store};
use gcb_engine::repository::Repository;
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::s4::{entry, id, name, noise, orig_entry, plain, LibRig};
use gcb_engine::testkit::s5::{Add, FakePhone, MemLedger};
use gcb_engine::testkit::Rig;
use std::collections::HashSet;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

struct W {
    lib: LibRig,
    rig: Rig,
    repo: Arc<Repository>,
    phone: Arc<FakePhone>,
    private: Arc<Mutex<HashSet<String>>>,
}

impl W {
    fn new() -> W {
        let lib = LibRig::new();
        let rig = Rig::new(&lib.bucket);
        let to = rig.spot.0.lock().unwrap().clone().unwrap();
        let access = AccessKeys { key_id: "KEYID-0001".to_owned(), sk: String::from("application-key").into() };
        CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access, &CloudCode::of_secret(&lib.code), &lib.master, &to.target_id()).unwrap();
        let repo = Repository::new(rig.host.clone(), rig.spot.clone());
        W { lib, rig, repo, phone: Arc::new(FakePhone::new()), private: Arc::default() }
    }

    /// The package's visit, its screen on unless `screen` is false.
    fn visit(&self, screen: bool) -> Arc<LibraryVisit> {
        let private = self.private.clone();
        let v = self.repo.library(LibraryHost {
            link: self.lib.link.clone(),
            phone: self.phone.clone(),
            ledger: Arc::new(MemLedger::default()),
            saved_cap: 0,
            private_folder: Marks::Each(Arc::new(move |f: &str| private.lock().unwrap().contains(f))),
        });
        if screen {
            v.screen_started();
        }
        v
    }

    fn segment(&self, n: u32, es: &[Entry]) {
        self.lib.put_segment(&name(n), &plain(n, es, &[], &[]));
    }
}

fn ready(v: &LibraryVisit) -> LibraryRows {
    v.refresh(false);
    v.settle();
    match v.state() {
        LibraryState::Ready { rows, .. } => rows,
        other => panic!("not ready: {other:?}"),
    }
}

fn wait_until(what: &str, ok: impl Fn() -> bool) {
    let end = Instant::now() + Duration::from_secs(10);
    while !ok() {
        assert!(Instant::now() < end, "never happened: {what}");
        std::thread::sleep(Duration::from_millis(5));
    }
}

/// Review L1 (Kotlin `LibraryHost.privateFolder`, asked by `PackedRows.isPrivate`): a folder marked private after its
/// backup is blurred at the next look, with no new read; the backup's own `p` flag still counts.
#[test]
fn a_folder_marked_private_after_its_backup_is_blurred_at_the_next_look() {
    let w = W::new();
    let hidden: Vec<Entry> = (1..=3).map(|n| {
        let mut e = entry(n);
        e.folder = "DCIM/Hidden/".to_owned();
        e
    }).collect();
    let mut flagged = entry(5);
    flagged.private_folder = true;
    w.segment(1, &hidden);
    w.segment(2, &[entry(4), flagged]);
    let v = w.visit(true);
    let rows = ready(&v);
    let private = |n: u32| rows.is_private(rows.index_of(&id(n)) as u32);
    assert_eq!(vec![false, false, false, false, true], (1..=5).map(private).collect::<Vec<_>>());
    w.private.lock().unwrap().insert("DCIM/Hidden/".to_owned());
    assert_eq!(vec![true, true, true, false, true], (1..=5).map(private).collect::<Vec<_>>(), "the rule as it is now");
}

/// Review L2 (Kotlin `LazyVideo`): a video plays through the visit by ranged reads with one window ahead; nothing is
/// asked until the player reads; a session that closed under it is replaced at the next read; a closed video reads nothing.
#[test]
fn a_video_plays_through_the_visit_by_ranges_one_window_ahead_and_outlives_its_session() {
    let w = W::new();
    let c = CHUNK as usize;
    let p = noise(9 * c + 100, 7);
    let vid = w.lib.put_original(1, &p);
    w.segment(1, &[orig_entry(&vid, p.len() as u64)]);
    let v = w.visit(true);
    ready(&v);
    let ranged = || w.lib.bucket.requests().iter().filter(|s| s.method == Method::Get && s.key == format!("o/{vid}") && s.header("Range").is_some()).count();
    let video = v.video(&vid, false);
    assert!(video.uri.starts_with("cloudvid://") && !video.uri.contains(&vid[..16]), "an address of its own: {}", video.uri);
    assert_eq!(0, ranged(), "nothing asked before the player reads");
    assert_eq!(p.len() as u64, video.open().unwrap());
    let first = video.read(0, 4000).unwrap().unwrap();
    assert!(p[..first.len()] == first[..]);
    // The head, the first window and the one ahead of it.
    wait_until("the next window is asked ahead", || ranged() >= 3);
    let far = (8 * c + 50) as u64;
    let b = video.read(far, 10).unwrap().unwrap();
    assert!(p[far as usize..far as usize + b.len()] == b[..], "a seek reads its own range");
    v.screen_stopped();
    v.screen_started();
    let again = video.read(10, 10).unwrap().unwrap();
    assert!(p[10..10 + again.len()] == again[..], "through a new session");
    video.close();
    assert_eq!(Err(ChunkError::Closed), video.read(0, 10));
}

/// The phone's marks, Info and a tile's own file come from S5's `SessionPhone` over the host's phone: a file this phone
/// backed up (tier B, the id a backup gives it under this key) is on this phone; another is not.
#[test]
fn a_file_of_this_phone_is_marked_and_info_and_its_tile_find_it() {
    let w = W::new();
    let bytes = noise(1234, 9);
    w.phone.add(Add::new("IMG_7.jpg", &bytes));
    let keys = gcb_core::keys::CloudKeys::new(&w.lib.master);
    let here = gcb_core::to_hex(&keys.id("DCIM/Camera/IMG_7.jpg", bytes.len() as u64, 1_700_000_000_000).unwrap());
    let mut mine = entry(7);
    (mine.id, mine.name, mine.size, mine.modified_ms) = (here.clone(), "IMG_7.jpg".to_owned(), bytes.len() as u64, 1_700_000_000_000);
    w.segment(1, &[mine, entry(8)]);
    let v = w.visit(true);
    let rows = ready(&v);
    assert!(rows.marks_known());
    assert!(rows.on_phone(rows.index_of(&here) as u32));
    assert!(!rows.on_phone(rows.index_of(&id(8)) as u32));
    assert_eq!(PhonePlace::Here { folder: "DCIM/Camera/".to_owned() }, v.phone_place(&here));
    assert!(v.thumbnail_on_phone(&here).is_some(), "the tile opens the phone's own file");
    assert!(v.original_on_phone(&here).is_some());
    assert_eq!(None, v.thumbnail_on_phone(&id(8)));
}

/// Review L8 (Kotlin `forgetSaved`): Clear saved copies with no session forgets the saved list and the saved thumbnails.
#[test]
fn clear_saved_copies_with_no_session_forgets_the_saved_list_and_thumbnails() {
    let w = W::new();
    w.rig.cache.replace("cloud-thumbs/stamp-1/aa".to_owned(), vec![1, 2, 3]).unwrap();
    w.rig.keep.replace("cloud-library/list.json".to_owned(), b"{}".to_vec()).unwrap();
    let v = w.visit(false);
    v.clear_saved();
    assert!(w.rig.cache.list("cloud-thumbs/".to_owned()).unwrap().is_empty(), "the saved thumbnails go");
    assert!(w.rig.keep.list("cloud-library/".to_owned()).unwrap().is_empty(), "the saved list goes");
}

/// Review L11 (Kotlin `SealedStore.load`): the saved copies count only what the index names with its data and map both
/// there; a file no line names goes, and the index is written again without the lines whose files went.
#[test]
fn saved_copies_count_only_what_is_kept_and_orphans_go() {
    let w = W::new();
    let now = w.rig.clock.now_ms();
    let dir = "cloud-media/stamp-9";
    let (a, b, c, d) = (id(1), id(2), id(3), id(4));
    let put = |n: &str| w.rig.cache.replace(format!("{dir}/{n}"), vec![7; 10]).unwrap();
    for n in [a.clone(), format!("{a}.map"), format!("{b}.map"), c.clone(), d.clone(), format!("{d}.map")] {
        put(&n);
    }
    let line = |x: &str| format!("{x} {now} {now} 10 10\n");
    w.rig.cache.replace(format!("{dir}/index"), format!("sealed-store 1\n{}{}{}", line(&a), line(&b), line(&c)).into_bytes()).unwrap();
    let saved = gcb_engine::setup::caches::LibraryCaches::new(w.rig.host.clone()).saved_of("stamp-9", 1 << 30);
    assert_eq!((1, 10), (saved.count, saved.bytes), "only the object whose data and map are both there");
    let mut left: Vec<String> = w.rig.cache.list(format!("{dir}/")).unwrap().into_iter().map(|e| e.name).collect();
    left.sort();
    let mut want = vec![format!("{dir}/{a}"), format!("{dir}/{a}.map"), format!("{dir}/index")];
    want.sort();
    assert_eq!(want, left, "files no kept line names go");
    let index = String::from_utf8(w.rig.cache.read(format!("{dir}/index")).unwrap().unwrap()).unwrap();
    assert_eq!(format!("sealed-store 1\n{}", line(&a)), index, "the index is written again");
}
