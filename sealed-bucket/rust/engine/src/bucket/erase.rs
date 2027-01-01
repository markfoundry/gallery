//! Kotlin `S3Client.versions`, `erase` and `copyBack` (spec/CLOUD_DELETE.md section 6.2): what the purge and a put back ask
//! of a bucket beyond a backup's calls. **`erase` is the only call that takes an object out of a bucket**, and it makes its
//! own name from a kind and an id (`o/<64 hex>` or `t/<64 hex>` under the folder), so the key object, `repo.json`, the index
//! and the share files cannot be named. Nothing of a backup or a restore run may name these three calls: only the purge (and
//! the writer of deletions that runs it) does, and `tests/st2_one_eraser.rs` reads the sources to hold that.

use crate::bucket::client::{Fail, How, S3Client, no_check, xml_capped};
use crate::bucket::listing;
use crate::error::CloudError;
use crate::ports::Method;
use gcb_core::sigv4;

/// One version of a name as the provider lists it (Kotlin `ObjectVersion`). `id`: as listed, `"null"` included (the version
/// written while the bucket kept none), `None` when the listing named none. `modified_ms`: `i64::MAX` when its time cannot
/// be read, so it is taken as written now and nothing of its id is erased.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ObjectVersion {
    pub id: Option<String>,
    pub modified_ms: i64,
    /// A delete marker: the name is hidden, the bytes under it are still stored.
    pub marker: bool,
    pub latest: bool,
}

impl ObjectVersion {
    /// No id of its own: written again, the object is listed exactly as before, so "the same id as before" proves nothing.
    pub fn unversioned(&self) -> bool {
        self.id.as_deref().is_none_or(|id| id == "null")
    }
}

/// Every version under a prefix, by name (without the folder prefix), names and versions in the order the provider gave them.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Versions(pub Vec<(String, Vec<ObjectVersion>)>);

impl Versions {
    pub fn get(&self, name: &str) -> Option<&[ObjectVersion]> {
        self.0.iter().find(|(n, _)| n == name).map(|(_, v)| v.as_slice())
    }

    pub fn names(&self) -> Vec<&str> {
        self.0.iter().map(|(n, _)| n.as_str()).collect()
    }

    fn add(&mut self, name: String, version: ObjectVersion) {
        match self.0.iter_mut().find(|(n, _)| *n == name) {
            Some((_, list)) => list.push(version),
            None => self.0.push((name, vec![version])),
        }
    }
}

/// The two kinds of object an erase can name (Kotlin `ErasableKind`). Nothing else in a bucket has a kind here.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ErasableKind {
    Original,
    Thumb,
}

impl ErasableKind {
    pub fn folder(self) -> &'static str {
        match self {
            ErasableKind::Original => "o/",
            ErasableKind::Thumb => "t/",
        }
    }
}

/// Kotlin `Purge.isId`: an id is 64 characters of `0-9a-f`; nothing else is ever made into a name.
pub fn is_id(id: &str) -> bool {
    id.len() == 64 && id.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}

/// Kotlin `Purge.name`: the one place a name to erase is made, `o/<id>` or `t/<id>`; `None` for anything that is not an id.
pub fn erasable_name(kind: ErasableKind, id: &str) -> Option<String> {
    is_id(id).then(|| format!("{}{id}", kind.folder()))
}

/// Pages of `ListObjectVersions` one listing may take (Kotlin `MAX_VERSION_PAGES`).
pub const MAX_VERSION_PAGES: usize = 100_000;

const NOT_AN_ID: CloudError = CloudError::BadAnswer("not an object id");

impl S3Client {
    /// Every version (data versions and delete markers) of the objects whose name begins with `name`; **`None` when the
    /// provider keeps no versions** (it answers that the listing is not implemented). `ListObjectVersions`, page by page. A
    /// listing that says more follows and names no place to go on from was not read to its end: nothing can be decided from
    /// it (`BadAnswer`), and neither from one that does not end.
    pub fn versions(&self, name: &str) -> Result<Option<Versions>, CloudError> {
        let full = self.key(name);
        let mut out = Versions::default();
        let (mut key_marker, mut id_marker): (Option<String>, Option<String>) = (None, None);
        let mut pages = 0;
        loop {
            let mut query = vec![("versions", ""), ("prefix", full.as_str())];
            if let Some(k) = &key_marker {
                query.push(("key-marker", k));
            }
            if let Some(i) = &id_marker {
                query.push(("version-id-marker", i));
            }
            let r = match self.exec(self.call(Method::Get, None, &query, &[], None), How::default(), &mut xml_capped) {
                Ok(r) => r,
                Err(Fail::S3(e)) if e.status == 501 || e.code.as_deref() == Some("NotImplemented") => return Ok(None),
                Err(f) => return Err(Self::class(f, false)),
            };
            let page = listing::parse_versions(&r.body);
            for (key, version) in page.versions {
                out.add(key.strip_prefix(&self.prefix).map(str::to_owned).unwrap_or(key), version);
            }
            if page.truncated && page.next_key.is_none() {
                return Err(CloudError::BadAnswer("the version listing ended before its end"));
            }
            pages += 1;
            if pages > MAX_VERSION_PAGES {
                return Err(CloudError::BadAnswer("the version listing does not end"));
            }
            if page.next_key.is_none() {
                return Ok(Some(out));
            }
            (key_marker, id_marker) = (page.next_key, page.next_id);
        }
    }

    /// **The only call that takes an object out of a bucket**; its only caller is the purge. `version_id`: that version alone,
    /// `"null"` included (the version written while the bucket kept none, which only `versionId=null` takes out once it keeps
    /// them); `None`: the name (final on a bucket without versions, a hide on one that keeps them). A 404 is done. `false`:
    /// the key may not (403): nothing changed. An `id` that is not one is refused before any request.
    pub fn erase(&self, kind: ErasableKind, id: &str, version_id: Option<&str>) -> Result<bool, CloudError> {
        let name = erasable_name(kind, id).ok_or(NOT_AN_ID)?;
        let query: Vec<(&str, &str)> = version_id.map(|v| ("versionId", v)).into_iter().collect();
        match self.exec(self.call(Method::Delete, Some(&name), &query, &[], None), How { accept404: true, ..How::default() }, &mut no_check) {
            Ok(_) => Ok(true),
            Err(Fail::S3(e)) if e.status == 403 => Ok(false),
            Err(f) => Err(Self::class(f, true)),
        }
    }

    /// Copies the data version `version_id` of an original back to its name (a put back of an item a purge had only hidden):
    /// `CopyObject` inside the bucket. The gateway lets a copy through only from this very bucket.
    pub fn copy_back(&self, id: &str, version_id: &str) -> Result<(), CloudError> {
        let name = erasable_name(ErasableKind::Original, id).ok_or(NOT_AN_ID)?;
        let path = format!("/{}/{}", self.door.bucket(), self.key(&name));
        let source = format!("{}?versionId={}", sigv4::uri_encode(&path, true), sigv4::uri_encode(version_id, false));
        self.exec(self.call(Method::Put, Some(&name), &[], &[("x-amz-copy-source", &source)], None), How::default(), &mut no_check).map(drop).map_err(|f| Self::class(f, true))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_name_to_erase_is_an_original_or_a_thumbnail_of_an_id_and_nothing_else() {
        let id = "ab".repeat(32);
        assert_eq!(erasable_name(ErasableKind::Original, &id).as_deref(), Some(format!("o/{id}").as_str()));
        assert_eq!(erasable_name(ErasableKind::Thumb, &id).as_deref(), Some(format!("t/{id}").as_str()));
        for bad in [String::new(), "k".to_owned(), "../k".to_owned(), "AB".repeat(32), "ab".repeat(31), "ab".repeat(32) + "/x", "ab".repeat(31) + "g1", "repo.json".to_owned(), "\u{e9}".repeat(32)] {
            assert_eq!(erasable_name(ErasableKind::Original, &bad), None, "{bad}");
            assert_eq!(erasable_name(ErasableKind::Thumb, &bad), None, "{bad}");
        }
    }

    #[test]
    fn a_version_with_no_id_or_the_id_null_has_no_id_of_its_own() {
        let v = |id: Option<&str>| ObjectVersion { id: id.map(str::to_owned), modified_ms: 0, marker: false, latest: true };
        assert!(v(None).unversioned() && v(Some("null")).unversioned());
        assert!(!v(Some("v1")).unversioned() && !v(Some("NULL")).unversioned() && !v(Some("")).unversioned());
    }
}
