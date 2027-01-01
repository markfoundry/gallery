//! Kotlin CloudSecretsTest, plus the file's plaintext pinned to what the Kotlin app writes, so a phone that updates keeps
//! its key: `{"k":..,"s":..,"c":..,"m":<standard base64>,"t":..}` sealed with the authenticated data `gcb1/secrets`.

mod common;

use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::ports::{PortError, SecretWrap, Store};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::{CloudSecrets, FILE};
use gcb_engine::testkit::{MemStore, MemWrap};
use std::sync::Arc;
use std::sync::atomic::Ordering;

struct Kit {
    keep: Arc<MemStore>,
    wrap: Arc<MemWrap>,
}

impl Kit {
    fn new() -> Kit {
        Kit { keep: Arc::new(MemStore::new()), wrap: Arc::new(MemWrap::default()) }
    }

    fn secrets(&self) -> CloudSecrets {
        CloudSecrets::new(self.keep.clone(), self.wrap.clone())
    }
}

fn access(id: &str, sk: &str) -> AccessKeys {
    AccessKeys { key_id: id.to_owned(), sk: sk.to_owned().into() }
}

fn code() -> CloudCode {
    CloudCode::of_secret(&std::array::from_fn(|i| (i * 17 + 5) as u8))
}

fn master() -> [u8; 32] {
    std::array::from_fn(|i| (i * 9 + 200) as u8)
}

#[test]
fn the_secrets_come_back_and_nothing_in_the_file_is_readable() {
    let kit = Kit::new();
    kit.secrets().save(&access("KEYID-1234", "application-key-value"), &code(), &master(), "cloud:s3.example.com/b/").unwrap();
    let bytes = kit.keep.get(FILE).unwrap();
    let text = String::from_utf8_lossy(&bytes);
    for word in ["KEYID-1234", "application-key-value", &code().groups()[0], "\"k\"", "cloud:s3.example.com"] {
        assert!(!text.contains(word), "{word} is readable in the file");
    }
    let back = kit.secrets().load().unwrap();
    assert_eq!(back.access.key_id, "KEYID-1234");
    assert_eq!(&*back.access.sk, "application-key-value");
    assert_eq!(back.code.text(), code().text());
    assert_eq!(*back.master, master());
    assert_eq!(back.target_id, "cloud:s3.example.com/b/");
}

#[test]
fn the_plaintext_is_the_json_the_kotlin_app_writes() {
    let kit = Kit::new();
    kit.secrets().save(&access("K1", "a/b+c"), &code(), &master(), "cloud:h.test/b/p/").unwrap();
    let plain = kit.wrap.open(kit.keep.get(FILE).unwrap(), b"gcb1/secrets".to_vec()).unwrap();
    // The master key in java.util.Base64's standard form, padded, its `/` escaped as Android's org.json writes it.
    let m = "yNHa4+z1\\/gcQGSIrND1GT1hhanN8hY6XoKmyu8TN1t8=";
    let want = format!("{{\"k\":\"K1\",\"s\":\"a\\/b+c\",\"c\":\"{}\",\"m\":\"{m}\",\"t\":\"cloud:h.test\\/b\\/p\\/\"}}", code().text());
    assert_eq!(String::from_utf8(plain).unwrap(), want);
    // Sealed under another authenticated data, it does not open.
    assert!(kit.wrap.open(kit.keep.get(FILE).unwrap(), b"other".to_vec()).is_err());
}

#[test]
fn a_file_the_kotlin_app_wrote_loads() {
    let kit = Kit::new();
    // A JVM build's spelling (bare `/`, its own key order, no `t` from an earlier build) opens too.
    let plain = format!("{{\"m\":\"yNHa4+z1/gcQGSIrND1GT1hhanN8hY6XoKmyu8TN1t8=\",\"c\":\"{}\",\"s\":\"a/b\",\"k\":\"K2\"}}", code().text());
    kit.keep.replace(FILE.to_owned(), kit.wrap.seal(plain.into_bytes(), b"gcb1/secrets".to_vec()).unwrap()).unwrap();
    let back = kit.secrets().load().unwrap();
    assert_eq!((back.access.key_id.as_str(), back.access.sk.as_str(), back.target_id.as_str()), ("K2", "a/b", ""));
    assert_eq!(*back.master, master());
    // A code that does not parse is no secrets.
    let bad = "{\"k\":\"a\",\"s\":\"b\",\"c\":\"NOT-A-CODE\",\"m\":\"AA==\",\"t\":\"t\"}";
    kit.keep.replace(FILE.to_owned(), kit.wrap.seal(bad.as_bytes().to_vec(), b"gcb1/secrets".to_vec()).unwrap()).unwrap();
    assert!(kit.secrets().load().is_none());
}

/// A device key that fails on both sides (Kotlin's `ProviderException` from a broken Keystore).
struct Broken;

impl SecretWrap for Broken {
    fn seal(&self, _plain: Vec<u8>, _ad: Vec<u8>) -> Result<Vec<u8>, PortError> {
        Err(PortError::Failed { what: "keystore".to_owned() })
    }

    fn open(&self, _sealed: Vec<u8>, _ad: Vec<u8>) -> Result<Vec<u8>, PortError> {
        Err(PortError::Failed { what: "keystore".to_owned() })
    }
}

#[test]
fn a_device_key_that_fails_is_an_error_and_leaves_the_old_file_alone() {
    let kit = Kit::new();
    kit.secrets().save(&access("old", "old-sk"), &code(), &master(), "t1").unwrap();
    let before = kit.keep.get(FILE).unwrap();
    let broken = CloudSecrets::new(kit.keep.clone(), Arc::new(Broken));
    assert!(broken.save(&access("new", "new-sk"), &code(), &master(), "t2").is_err());
    assert_eq!(kit.keep.get(FILE).unwrap(), before, "nothing was replaced");
    assert!(broken.load().is_none(), "a device key that fails on opening is no secrets, not a crash");
    assert_eq!(kit.secrets().load().unwrap().access.key_id, "old");
    // A full disk is an error too, and the old file stays.
    kit.keep.broken.store(true, Ordering::SeqCst);
    assert!(kit.secrets().save(&access("new", "x"), &code(), &master(), "t2").is_err());
    kit.keep.broken.store(false, Ordering::SeqCst);
    assert_eq!(kit.keep.get(FILE).unwrap(), before);
}

#[test]
fn a_phone_whose_key_is_gone_or_whose_file_changed_has_no_secrets_and_never_crashes() {
    let kit = Kit::new();
    kit.secrets().save(&access("a", "b"), &code(), &master(), "t").unwrap();
    let mut changed = kit.keep.get(FILE).unwrap();
    let last = changed.len() - 1;
    changed[0] ^= 1;
    changed[last] ^= 1;
    kit.keep.replace(FILE.to_owned(), changed).unwrap();
    assert!(kit.secrets().load().is_none());
    kit.secrets().save(&access("a", "b"), &code(), &master(), "t").unwrap();
    assert!(kit.secrets().load().is_some());
    kit.wrap.lost.store(true, Ordering::SeqCst);
    assert!(kit.secrets().load().is_none(), "a reset keystore cannot open the file");
    kit.wrap.lost.store(false, Ordering::SeqCst);
    kit.keep.replace(FILE.to_owned(), Vec::new()).unwrap();
    assert!(kit.secrets().load().is_none());
}

#[test]
fn no_file_means_no_secrets_and_clear_removes_the_file_and_never_prints_anything() {
    let kit = Kit::new();
    let s = kit.secrets();
    assert!(!s.exists());
    assert!(s.load().is_none());
    s.save(&access("a", "b"), &code(), &master(), "t").unwrap();
    assert!(s.exists());
    assert_eq!(format!("{:?}", s.load().unwrap()), "CloudSecrets.Saved(hidden)");
    kit.keep.replace(format!("{FILE}.tmp"), b"left by a Kotlin build".to_vec()).unwrap();
    s.clear();
    assert!(!s.exists());
    assert!(s.load().is_none());
    assert!(kit.keep.names().is_empty(), "the Kotlin build's temporary file goes too");
}

#[test]
fn a_saved_master_of_another_length_loads_as_no_key_and_never_panics() {
    let kit = Kit::new();
    for m in ["AAECAwQFBgcICQoLDA0ODw==", "", "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMA=="] {
        let plain = format!("{{\"k\":\"KEYID-1\",\"s\":\"{}\",\"c\":\"{}\",\"m\":\"{m}\",\"t\":\"cloud:h\\/b\\/\"}}", "v".repeat(8), code().text());
        kit.keep.replace(FILE.to_owned(), kit.wrap.seal(plain.into_bytes(), b"gcb1/secrets".to_vec()).unwrap()).unwrap();
        let saved = kit.secrets().load().expect("the file opens");
        assert_eq!(*saved.master, [0u8; 32], "a key of {} base64 characters is no key", m.len());
        assert!(!gcb_engine::entry::repo::usable(&saved.master[..]));
    }
}
