//! Kotlin `CloudSetup`: what the setup form does against a bucket (docs/CLOUD_BACKUP.md section 6). Look first, write only
//! after the recovery code was confirmed, make a repository only where the folder holds nothing at all, and never over a
//! `repo.json` or key object that is there. A host calls these through `SetupAttempt`.

use crate::backup::journal::read_index;
use crate::bucket::client::S3Client;
use crate::entry::repo;
use crate::error::{CloudError, CloudWhy};
use crate::setup::code::CloudCode;
use zeroize::Zeroizing;

/// What the folder holds of ours (Kotlin `CloudSetup.Probe`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Probe {
    /// Nothing: a new repository can be made here.
    New,
    /// `repo.json` is there: that backup's code is needed (`check` is what it must match).
    Existing { check: String },
    /// A key object and no usable `repo.json`: its own code finishes it (`open`, then `write_marker`).
    Partial,
    /// Files and no `repo.json`, or something not ours: nothing is made here.
    NotEmpty,
    Failed(Option<CloudWhy>),
}

/// What a write step made (Kotlin `CloudSetup.Created`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Created {
    Done,
    Failed(Option<CloudWhy>),
    /// `repo.json`, a key object the code does not open, or other files are there: nothing was written.
    Occupied,
    /// The setup was left while it ran: nothing is written after that.
    Cancelled,
    /// The key given is 32 zero bytes: nothing is read or written with it.
    EmptyKey,
}

/// What a typed code made of the key object (Kotlin `CloudSetup.Opened`).
pub enum Opened {
    Ok(Zeroizing<[u8; 32]>),
    WrongCode,
    Failed(Option<CloudWhy>),
}

impl core::fmt::Debug for Opened {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            Opened::Ok(_) => f.write_str("Ok(hidden)"),
            Opened::WrongCode => f.write_str("WrongCode"),
            Opened::Failed(why) => write!(f, "Failed({why:?})"),
        }
    }
}

/// The page's reason for a failed call (Kotlin `CloudErrors.classify(e) as? CloudFailure`): only a run-ending one has a why.
pub fn why_of(e: &CloudError) -> Option<CloudWhy> {
    match e {
        CloudError::Unavailable(why) => Some(*why),
        _ => None,
    }
}

/// The bucket can be reached with this key (a listing of the folder, then `repo.json`); what it holds of ours. Writes nothing.
pub fn probe(s3: &S3Client) -> Probe {
    let look = || -> Result<Probe, CloudError> {
        let first = names(s3)?;
        let marker = marker(s3)?;
        if let Some(m) = &marker {
            // A version above ours is a newer format whatever else the file holds.
            if repo::is_newer(m) {
                return Ok(Probe::Failed(Some(CloudWhy::NewerFormat)));
            }
            if let Some(check) = repo::parse_repo(m).and_then(|r| r.check) {
                return Ok(Probe::Existing { check });
            }
        }
        if marker.is_none() && first.is_empty() {
            return Ok(Probe::New);
        }
        // No usable marker next to a key object: a repository whose marker is to be written again once its code opens `k`.
        Ok(if key_object(s3)?.is_some() { Probe::Partial } else { Probe::NotEmpty })
    };
    look().unwrap_or_else(|e| Probe::Failed(why_of(&e)))
}

/// Looks again, writes the key object, reads it back and checks it opens to `master`, and only then writes `repo.json`.
/// A key object already there is ours only when `code` opens it; a repository that is this one already is `Done`.
pub fn create(s3: &S3Client, code: &CloudCode, master: &[u8; 32], live: &dyn Fn() -> bool) -> Created {
    // A key of zeros is what a wiped one looks like; wrapping it would make a repository anyone can open.
    if !repo::usable(master) {
        return Created::EmptyKey;
    }
    let run = || -> Result<Created, CloudError> {
        if let Some(m) = marker(s3)? {
            if repo::is_newer(&m) {
                return Ok(Created::Failed(Some(CloudWhy::NewerFormat)));
            }
            // This very repository, made a moment ago by a setup whose keep on the phone failed: nothing to make or refuse.
            let mine = repo::parse_repo(&m).is_some_and(|r| r.is_for(code.secret())) && opens_to(s3, code, master)?;
            return Ok(if mine { Created::Done } else { Created::Occupied });
        }
        let names = names(s3)?;
        if names.iter().any(|n| n != "k") {
            return Ok(Created::Occupied);
        }
        // Before each write the setup is asked whether it is still wanted.
        if names.is_empty() {
            if !live() {
                return Ok(Created::Cancelled);
            }
            s3.put("k", repo::wrap_master(code.secret(), master)?, &[])?;
        }
        if !opens_to(s3, code, master)? {
            return Ok(if names.is_empty() { Created::Failed(Some(CloudWhy::WrongCode)) } else { Created::Occupied });
        }
        put_marker(s3, code, live, 1)
    };
    run().unwrap_or_else(|e| Created::Failed(why_of(&e)))
}

/// Writes only `repo.json` for a repository whose key object `code` has just opened (to `master`): nothing else in the
/// folder is looked at or touched, and a marker that is good by now is left.
pub fn write_marker(s3: &S3Client, code: &CloudCode, master: &[u8; 32], live: &dyn Fn() -> bool) -> Created {
    if !repo::usable(master) {
        return Created::EmptyKey;
    }
    let run = || -> Result<Created, CloudError> {
        let m = marker(s3)?;
        if m.as_deref().is_some_and(repo::is_newer) {
            return Ok(Created::Failed(Some(CloudWhy::NewerFormat)));
        }
        if m.as_deref().and_then(repo::parse_repo).is_some_and(|r| r.is_for(code.secret())) {
            return Ok(Created::Done);
        }
        // Never a lower version than the bucket said: the index is read before the marker is written.
        let raises = read_index(s3, master)?.raises_marker;
        // The read took a while: a marker another device wrote meanwhile is looked at as it is now, and never written over.
        let now = marker(s3)?;
        if now != m {
            if now.as_deref().is_some_and(repo::is_newer) {
                return Ok(Created::Failed(Some(CloudWhy::NewerFormat)));
            }
            let ours = now.as_deref().and_then(repo::parse_repo).is_some_and(|r| r.is_for(code.secret()));
            return Ok(if ours { Created::Done } else { Created::Failed(None) });
        }
        put_marker(s3, code, live, repo::repair_version(m.as_deref(), raises, None))
    };
    run().unwrap_or_else(|e| Created::Failed(why_of(&e)))
}

/// A typed `code` for an existing repository: the key object is opened with it. **Opening `k` is the only test**: the
/// marker's check is not consulted, so a changed one cannot lock the owner out. Writes nothing.
pub fn open(s3: &S3Client, code: &CloudCode) -> Opened {
    match key_object(s3) {
        Ok(None) => Opened::Failed(Some(CloudWhy::WrongCode)),
        Ok(Some(k)) => match repo::unwrap_master(code.secret(), &k) {
            Ok(m) => Opened::Ok(m),
            Err(_) => Opened::WrongCode,
        },
        Err(e) => Opened::Failed(why_of(&e)),
    }
}

/// The first names in the folder that are the user's or ours: a folder made in a provider's web page is not a file
/// (Backblaze's zero-length `.bzEmpty`, the S3 and R2 consoles' object named as the folder). Three are asked for, so a
/// placeholder does not hide one.
fn names(s3: &S3Client) -> Result<Vec<String>, CloudError> {
    let page = s3.list_page("", 3, None)?;
    Ok(page.keys.into_iter().filter(|o| !(o.key.is_empty() || (o.key == ".bzEmpty" && o.size == 0))).map(|o| o.key).collect())
}

/// `repo.json` (one over the limit reads as no bytes) and `k` (one over the limit is `BadRepository`): S1's client.
fn marker(s3: &S3Client) -> Result<Option<Vec<u8>>, CloudError> {
    s3.marker()
}

fn key_object(s3: &S3Client) -> Result<Option<Vec<u8>>, CloudError> {
    s3.key_object()
}

/// `repo.json` of `version` (1 for a new repository, `repair_version`'s for a repair), written (asking `live` first) and
/// read back. A 2 carries its raise time `r` by the bucket's own clock (the calls before this one gave it), never the
/// phone's; none when the bucket gave no time ("just raised").
fn put_marker(s3: &S3Client, code: &CloudCode, live: &dyn Fn() -> bool, version: i32) -> Result<Created, CloudError> {
    if !live() {
        return Ok(Created::Cancelled);
    }
    let text = repo::repo_json_of(code.secret(), version, s3.bucket_clock.now_ms()).ok_or(CloudError::BadAnswer("a marker version"))?;
    s3.put("repo.json", text, &[])?;
    let back = marker(s3)?.as_deref().and_then(repo::parse_repo);
    Ok(if back.is_some_and(|r| r.is_for(code.secret())) { Created::Done } else { Created::Failed(Some(CloudWhy::WrongCode)) })
}

fn opens_to(s3: &S3Client, code: &CloudCode, master: &[u8; 32]) -> Result<bool, CloudError> {
    let Some(k) = key_object(s3)? else { return Ok(false) };
    Ok(repo::unwrap_master(code.secret(), &k).is_ok_and(|m| same(&m[..], &master[..])))
}

/// Compared in constant time (Kotlin `MessageDigest.isEqual`).
pub(crate) fn same(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}
