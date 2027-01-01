//! S4 against a bucket the Kotlin tests wrote (`vectors/repo`, made by `WebFixturesTest`): the segments open with the key
//! `k` gives, and the merge finds the same stats, rows, order and older copies the Kotlin merge wrote down.

mod common;

use common::s4::{format2_bad_lines, int, kotlin_master, kotlin_repo, list, text};
use gcb_engine::library::merge::build;
use gcb_engine::library::rows::Marks;
use std::collections::HashSet;

#[test]
fn the_kotlin_buckets_segments_merge_to_the_rows_and_stats_kotlin_found() {
    let (bucket, expected) = kotlin_repo();
    let master = kotlin_master(&bucket, &expected);
    let mut names: Vec<String> = bucket.keys().into_iter().filter_map(|k| k.strip_prefix("x/").map(str::to_owned)).collect();
    names.sort();
    let plain = |n: &str| {
        let id = gcb_core::format::name_id(n).ok()?;
        gcb_core::container::open_small(&master, gcb_core::format::KIND_INDEX, &id, &bucket.get(&format!("x/{n}"))?).ok()
    };
    for s in list(&expected, "segments") {
        let seg = gcb_core::index::parse_segment(&plain(&text(s, "name")).unwrap()).unwrap();
        assert_eq!(int(s, "seq"), i64::from(seg.seq));
        assert_eq!(int(s, "entries"), seg.entries.len() as i64);
        assert_eq!(int(s, "badLines"), seg.damaged as i64);
    }
    let built = build(&names, &plain, 0, &HashSet::new(), Marks::None, &|| true).unwrap();
    let stats = expected.get("stats").unwrap();
    assert_eq!(int(stats, "segments"), i64::from(built.stats.segments));
    assert_eq!(int(stats, "unreadable"), i64::from(built.stats.unreadable));
    assert_eq!(int(stats, "gaps"), i64::from(built.stats.gaps));
    assert_eq!(int(stats, "maxSeq"), i64::from(built.stats.max_seq));
    assert_eq!(int(stats, "duplicateSeqs"), i64::from(built.stats.duplicate_seqs));
    assert_eq!(int(stats, "strays"), i64::from(built.stats.strays));
    // By the format 2 rules (`vectors/lines2/repo-format2.json`): the `v` 2 line with no kind is damage, where version 1 skipped it.
    assert_eq!(int(stats, "badLines") + 1, format2_bad_lines());
    assert_eq!(format2_bad_lines(), i64::from(built.stats.bad_lines));
    assert_eq!((built.stats.newer, built.stats.damaged_tombstones, built.deleted.len()), (0, 0, 0));
    let rows = built.rows;
    // The vectors pin version 1's rows; the library's own fold only the same bytes (`app_rows`).
    let v1 = list(&expected, "entries");
    let want = common::s4::app_rows(&expected);
    assert_eq!(v1.len() + 1, want.len(), "the two IMG_0005.jpg have other bytes: two rows here, one file in version 1");
    assert_eq!(want.len() as u32, rows.size());
    for (i, (w, older)) in want.iter().enumerate() {
        let i = i as u32;
        assert_eq!(text(w, "id"), rows.id(i), "row {i} in Kotlin's order");
        assert_eq!(int(w, "takenMs"), rows.taken_ms(i));
        assert_eq!(int(w, "size") as u64, rows.size_bytes(i));
        assert_eq!(text(w, "mime"), rows.mime(i));
        assert_eq!(older.len() as u32, rows.older_count(i));
    }
    let all: u32 = v1.iter().map(|w| 1 + list(w, "older").len() as u32).sum();
    assert_eq!(all, rows.entry_count());
}
