//! The rig wires a Host to the bucket, and every facade object stays Send + Sync (the ffi crate exports them as they are).

use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::ports::{Call, Method, Places, PortError, SecretWrap};
use gcb_engine::testkit::{MemBucket, Rig};
use std::sync::atomic::Ordering;

#[test]
fn a_door_from_the_host_reaches_the_bucket_and_can_be_refused() {
    let b = MemBucket::new("s3.example.test", "photos-test");
    b.put("repo.json", b"{}");
    let rig = Rig::new(&b);
    let to = rig.spot.destination().unwrap();
    let access = AccessKeys { key_id: "id".to_owned(), sk: String::from("not-a-real-one").into() };
    let door = rig.host.doors.open(to.clone(), access.clone()).unwrap();
    assert_eq!(door.send(Call::new(Method::Get, Some("repo.json"))).unwrap().body, b"{}");
    rig.doors.refuse.store(true, Ordering::SeqCst);
    assert!(rig.host.doors.open(to, access).is_none());
}

#[test]
fn the_wrap_binds_its_data_and_can_lose_its_key() {
    let rig = Rig::new(&MemBucket::new("h.test", "b-test"));
    let sealed = rig.wrap.seal(b"abc".to_vec(), b"file".to_vec()).unwrap();
    assert_eq!(rig.wrap.open(sealed.clone(), b"file".to_vec()).unwrap(), b"abc");
    assert!(matches!(rig.wrap.open(sealed.clone(), b"other".to_vec()), Err(PortError::Failed { .. })));
    rig.wrap.lost.store(true, Ordering::SeqCst);
    assert_eq!(rig.wrap.open(sealed, b"file".to_vec()), Err(PortError::Gone));
}

fn send_sync<T: Send + Sync + ?Sized>() {}

#[test]
fn the_facade_objects_are_send_and_sync() {
    send_sync::<gcb_engine::repository::Repository>();
    send_sync::<gcb_engine::repository::Host>();
    send_sync::<gcb_engine::setup::bucket_setup::BucketSetup>();
    send_sync::<gcb_engine::setup::bucket_setup::SetupAttempt>();
    send_sync::<gcb_engine::setup::bucket_setup::SetupKeys>();
    send_sync::<gcb_engine::library::visit::LibraryVisit>();
    send_sync::<gcb_engine::restore::job::RestoreJob>();
    send_sync::<gcb_engine::share::links::ShareLinks>();
    send_sync::<gcb_engine::cancel::Cancel>();
    send_sync::<gcb_engine::backup::target::BucketBackupTarget>();
}
