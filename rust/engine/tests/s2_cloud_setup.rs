//! Kotlin CloudSetupTest on MemBucket: look first, make a repository only in an empty folder, never write over what is
//! there, and only the key object decides whether a typed code is the right one.

mod common;

use common::s2::SetupRig;
use gcb_engine::entry::repo;
use gcb_engine::error::CloudWhy;
use gcb_engine::ports::Method;
use gcb_engine::setup::cloud_setup::{self, Created, Opened, Probe};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::testkit::Fault;

fn yes() -> bool {
    true
}

fn create(r: &SetupRig, code: &CloudCode, master: &[u8; 32]) -> Created {
    cloud_setup::create(&r.s3(), code, master, &yes)
}

fn other_code(r: &SetupRig) -> CloudCode {
    CloudCode::of_secret(&r.other_raw())
}

#[test]
fn an_empty_folder_is_new_and_probing_writes_nothing() {
    let r = SetupRig::new("");
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::New);
    assert!(r.writes().is_empty());
}

#[test]
fn a_phone_clock_an_hour_off_does_not_stop_the_look_at_the_bucket() {
    let r = SetupRig::new("");
    r.bucket.quirks(|q| q.max_skew_ms = Some(15 * 60_000));
    r.bucket.set_phone_skew_ms(-3_600_000);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::New);
    assert!(r.writes().is_empty());
}

#[test]
fn a_missing_bucket_is_told_from_the_first_request_not_from_a_head() {
    let r = SetupRig::new("");
    r.bucket.inject(5, Fault::status(404, "NoSuchBucket"), |s| s.method == Method::Get);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::Failed(Some(CloudWhy::NoBucket)));
    assert!(r.bucket.requests().iter().all(|s| !(s.method == Method::Head && s.key.is_empty())));
}

#[test]
fn a_folder_with_other_files_but_no_marker_is_not_empty_and_nothing_is_made_there() {
    let r = SetupRig::new("");
    r.put(&format!("o/{}", "a".repeat(64)), &[0; 10]);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::NotEmpty);
    assert_eq!(create(&r, &r.code, &r.master), Created::Occupied);
    assert!(r.writes().is_empty());
    r.remove(&format!("o/{}", "a".repeat(64)));
    r.put("holiday.jpg", &[0; 10]);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::NotEmpty, "the user's own photos are just as much not empty");
}

#[test]
fn a_folder_made_in_the_providers_web_page_is_empty_and_a_bz_empty_that_holds_bytes_is_a_file() {
    for placeholder in [".bzEmpty", ""] {
        let r = SetupRig::new("phone/");
        r.put(placeholder, &[]);
        assert_eq!(cloud_setup::probe(&r.s3()), Probe::New, "{placeholder:?}");
        assert_eq!(create(&r, &r.code, &r.master), Created::Done, "{placeholder:?}");
        assert!(r.has("k") && r.has("repo.json"));
        assert!(r.has(placeholder), "the placeholder is left as it was");
        assert!(matches!(cloud_setup::probe(&r.s3()), Probe::Existing { .. }), "and it does not hide the repository now");
    }
    let r = SetupRig::new("phone/");
    r.put(".bzEmpty", &[0; 5]);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::NotEmpty, "a file that happens to be called that");
    assert_eq!(create(&r, &r.code, &r.master), Created::Occupied);
    r.put(".bzEmpty", &[]);
    r.put("holiday.jpg", &[0; 5]);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::NotEmpty, "a placeholder next to a real file does not make the folder empty");
    // A placeholder does not use up the names that are looked at: a key object and files behind it are still seen.
    r.remove("holiday.jpg");
    r.put("k", &repo::wrap_master(&r.raw, &r.master).unwrap());
    r.put(&format!("o/{}", "a".repeat(64)), &[0; 5]);
    assert_eq!(create(&r, &r.code, &r.master), Created::Occupied);
}

#[test]
fn a_key_object_without_a_usable_marker_is_partial_and_a_marker_without_a_key_object_is_not_empty() {
    let r = SetupRig::new("");
    r.write_repo();
    r.remove("repo.json");
    r.put(&format!("o/{}", "a".repeat(64)), &[0; 10]);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::Partial);
    for text in ["not json", "{\"gcb\":1}", "{\"gcb\":\"1\",\"check\":\"x\"}"] {
        r.put("repo.json", text.as_bytes());
        assert_eq!(cloud_setup::probe(&r.s3()), Probe::Partial, "{text}");
    }
    assert!(r.writes().is_empty());
    r.remove("k");
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::NotEmpty, "a damaged marker and no key object: not ours");
    r.put("repo.json", b"{\"gcb\":2}");
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::Failed(Some(CloudWhy::NewerFormat)));
}

#[test]
fn writing_the_marker_writes_only_repo_json_and_leaves_a_good_one_alone() {
    let r = SetupRig::new("");
    r.write_repo();
    r.remove("repo.json");
    r.put(&format!("o/{}", "a".repeat(64)), &[0; 10]);
    assert_eq!(cloud_setup::write_marker(&r.s3(), &r.code, &r.master, &yes), Created::Done);
    assert_eq!(r.writes(), vec!["repo.json"]);
    assert_eq!(repo::parse_repo(&r.get("repo.json").unwrap()).unwrap().check, Some(repo::check(&r.raw)));
    assert_eq!(cloud_setup::write_marker(&r.s3(), &r.code, &r.master, &yes), Created::Done);
    assert_eq!(r.writes().len(), 1, "a marker that is good is not written over");
    assert_eq!(cloud_setup::write_marker(&r.s3(), &r.code, &[0; 32], &yes), Created::EmptyKey);
    r.remove("repo.json");
    assert_eq!(cloud_setup::write_marker(&r.s3(), &r.code, &r.master, &|| false), Created::Cancelled);
    assert_eq!(r.writes().len(), 1);
}

#[test]
fn a_key_object_or_marker_far_over_the_size_of_one_is_not_a_could_not_reach_and_is_not_asked_for_again() {
    let r = SetupRig::new("");
    r.put("k", &[0; 10_000]);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::Failed(Some(CloudWhy::BadRepository)));
    assert_eq!(r.seen(Method::Get, "k"), 1, "read once, not tried five times");
    assert!(matches!(cloud_setup::open(&r.s3(), &r.code), Opened::Failed(Some(CloudWhy::BadRepository))));
    assert!(r.writes().is_empty());
    r.remove("k");
    r.put("k", &repo::wrap_master(&r.raw, &r.master).unwrap());
    r.put("repo.json", &[b'{'; 10_000]);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::Partial, "a marker that large is a damaged marker");
}

#[test]
fn a_repository_with_its_marker_is_existing_and_a_key_object_alone_is_partial() {
    let r = SetupRig::new("");
    r.write_repo();
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::Existing { check: repo::check(&r.raw) });
    r.remove("repo.json");
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::Partial);
    r.remove("k");
    r.put(&format!("x/{}", "0".repeat(32)), &[0; 10]);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::NotEmpty, "data without a marker or a key");
}

#[test]
fn a_repo_json_of_a_newer_format_is_refused_and_one_that_is_not_ours_is_not_empty() {
    let r = SetupRig::new("");
    r.put("repo.json", b"{\"gcb\":2,\"check\":\"x\"}");
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::Failed(Some(CloudWhy::NewerFormat)));
    r.put("repo.json", b"hello");
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::NotEmpty);
}

#[test]
fn creating_writes_the_key_object_reads_it_back_and_then_the_marker_last() {
    let r = SetupRig::new("");
    assert_eq!(create(&r, &r.code, &r.master), Created::Done);
    assert_eq!(*repo::unwrap_master(&r.raw, &r.get("k").unwrap()).unwrap(), r.master);
    assert_eq!(repo::parse_repo(&r.get("repo.json").unwrap()).unwrap().check, Some(repo::check(&r.raw)));
    assert_eq!(r.writes(), vec!["k", "repo.json"]);
    let seen = r.bucket.requests();
    let get_k = seen.iter().position(|s| s.method == Method::Get && s.key == "k").unwrap();
    let put_marker = seen.iter().position(|s| s.method == Method::Put && s.key == "repo.json").unwrap();
    assert!(get_k < put_marker, "k was read back before repo.json was written");
}

#[test]
fn a_key_object_that_cannot_be_read_back_stops_setup_before_the_marker() {
    let r = SetupRig::new("");
    r.bucket.inject(1, Fault::status(404, "NoSuchKey"), |s| s.method == Method::Get && s.key == "k");
    assert!(matches!(create(&r, &r.code, &r.master), Created::Failed(_)));
    assert!(!r.has("repo.json"));
}

#[test]
fn a_key_object_that_is_not_ours_is_never_written_over_and_no_marker_is_made() {
    let r = SetupRig::new("");
    r.put("k", &repo::wrap_master(&r.raw, &r.other_master()).unwrap());
    let before = r.get("k").unwrap();
    assert_eq!(create(&r, &r.code, &r.master), Created::Occupied);
    assert_eq!(r.get("k").unwrap(), before);
    assert!(!r.has("repo.json"));
}

#[test]
fn a_half_made_setup_is_finished_only_with_its_own_code_and_another_code_is_occupied() {
    let r = SetupRig::new("");
    r.put("k", &repo::wrap_master(&r.raw, &r.master).unwrap());
    assert_eq!(create(&r, &other_code(&r), &r.master), Created::Occupied);
    assert!(!r.has("repo.json"));
    assert_eq!(create(&r, &r.code, &r.master), Created::Done);
    assert!(r.has("repo.json"));
}

#[test]
fn a_marker_that_appeared_between_the_probe_and_the_write_is_never_written_over() {
    let r = SetupRig::new("");
    r.write_repo();
    let before = r.get("repo.json").unwrap();
    assert_eq!(create(&r, &other_code(&r), &r.other_master()), Created::Occupied);
    assert_eq!(r.get("repo.json").unwrap(), before);
    assert!(r.writes().is_empty());
}

#[test]
fn a_repository_that_is_this_one_already_is_done_and_never_a_folder_that_is_not_empty_any_more() {
    let r = SetupRig::new("");
    assert_eq!(create(&r, &r.code, &r.master), Created::Done);
    let written = r.writes().len();
    assert_eq!(create(&r, &r.code, &r.master), Created::Done, "the same code and key: nothing is written again");
    assert_eq!(r.writes().len(), written);
    assert_eq!(create(&r, &other_code(&r), &r.master), Created::Occupied);
    assert_eq!(create(&r, &r.code, &r.other_master()), Created::Occupied);
    r.put("k", &repo::wrap_master(&r.raw, &r.other_master()).unwrap());
    assert_eq!(create(&r, &r.code, &r.master), Created::Occupied, "a marker for this code in front of another key");
    r.put("k", &repo::wrap_master(&r.raw, &r.master).unwrap());
    r.put("repo.json", &repo::repo_json(&r.other_raw()));
    assert_eq!(create(&r, &r.code, &r.master), Created::Occupied, "another code's marker in front of this key");
    r.put("repo.json", &repo::repo_json(&r.raw));
    r.remove("k");
    assert_eq!(create(&r, &r.code, &r.master), Created::Occupied, "a marker for this code and no key object");
}

#[test]
fn a_marker_that_says_it_is_newer_is_refused_by_every_step_whatever_its_spelling() {
    let r = SetupRig::new("");
    r.write_repo();
    let spellings: [(&str, &[u8]); 5] = [
        ("a byte-order mark", "\u{feff}{\"gcb\":2}".as_bytes()),
        ("a key twice", b"{\"gcb\":2,\"gcb\":2}"),
        ("past Int", b"{\"gcb\":3000000000}"),
        ("past Long", b"{\"gcb\":99999999999999999999}"),
        ("a text", b"{\"gcb\":\"2\"}"),
    ];
    for (what, text) in spellings {
        r.put("repo.json", text);
        assert_eq!(cloud_setup::probe(&r.s3()), Probe::Failed(Some(CloudWhy::NewerFormat)), "{what}");
        assert_eq!(cloud_setup::write_marker(&r.s3(), &r.code, &r.master, &yes), Created::Failed(Some(CloudWhy::NewerFormat)), "{what}");
        assert_eq!(create(&r, &r.code, &r.master), Created::Failed(Some(CloudWhy::NewerFormat)), "{what}");
        assert_eq!(r.get("repo.json").unwrap(), text, "{what}");
    }
    assert!(r.writes().is_empty());
}

#[test]
fn the_recovery_code_opens_the_repository_and_only_the_key_object_decides() {
    let r = SetupRig::new("");
    r.write_repo();
    match cloud_setup::open(&r.s3(), &r.code) {
        Opened::Ok(m) => assert_eq!(*m, r.master),
        other => panic!("{other:?}"),
    }
    assert!(matches!(cloud_setup::open(&r.s3(), &other_code(&r)), Opened::WrongCode));
    // A repo.json whose check was changed does not lock the owner out of a backup their code opens.
    r.put("repo.json", b"{\"gcb\":1,\"check\":\"changed\"}");
    assert!(matches!(cloud_setup::open(&r.s3(), &r.code), Opened::Ok(_)));
    // And a marker that is right for another code does not let it in: only k decides.
    r.put("repo.json", &repo::repo_json(&r.other_raw()));
    assert!(matches!(cloud_setup::open(&r.s3(), &r.code), Opened::Ok(_)));
    r.put("k", &repo::wrap_master(&r.other_raw(), &r.master).unwrap());
    assert!(matches!(cloud_setup::open(&r.s3(), &r.code), Opened::WrongCode));
    r.remove("repo.json");
    r.put("k", &repo::wrap_master(&r.raw, &r.master).unwrap());
    assert!(matches!(cloud_setup::open(&r.s3(), &r.code), Opened::Ok(_)), "a half-made repository: its key object alone is tried");
    // No key object at all is not a wrong code: the backup's key is gone.
    r.remove("k");
    assert!(matches!(cloud_setup::open(&r.s3(), &r.code), Opened::Failed(Some(CloudWhy::WrongCode))));
    assert!(r.writes().iter().all(|w| w != "k"), "opening writes nothing");
}

#[test]
fn a_key_that_may_not_list_or_an_unknown_bucket_comes_back_as_what_is_wrong() {
    let r = SetupRig::new("");
    r.bucket.inject(10, Fault::status(403, "InvalidAccessKeyId"), |_| true);
    assert_eq!(cloud_setup::probe(&r.s3()), Probe::Failed(Some(CloudWhy::WrongKey)));
    assert!(r.writes().is_empty());
}

#[test]
fn a_key_of_zeros_is_never_written_and_nothing_is_read_with_it() {
    let r = SetupRig::new("");
    assert_eq!(create(&r, &r.code, &[0; 32]), Created::EmptyKey);
    assert!(r.bucket.requests().is_empty());
    assert_eq!(cloud_setup::create(&r.s3(), &r.code, &r.master, &|| false), Created::Cancelled);
    assert!(r.writes().is_empty(), "a setup that was left writes nothing");
}
