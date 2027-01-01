//! The folder checks (docs/CLOUD_BACKUP.md sections 3 and 4): what a folder holds before a setup or a run trusts it.
//! Kotlin: `CloudFormat.TOP_NAMES` and `prefixClashes`, and the reads of `CloudSetup.probe`. The marker itself is read and
//! written by `entry::repo` (Kotlin `CloudRepo`, S2), the key object opened by `gcb_core::container`; `S3Client::key_object`
//! refuses one far larger than a key object (`CloudWhy::BadRepository`).

use crate::bucket::client::S3Client;
use crate::entry::repo::{is_newer, parse_repo};
use crate::error::{CloudError, CloudWhy};

/// What the repository puts first in its folder. A folder of the same name at the top of a bucket would be read as part of
/// the backup that has no folder.
pub const TOP_NAMES: [&str; 6] = ["o", "t", "x", "k", "s", "repo.json"];

/// Kotlin `CloudFormat.prefixClashes`: a folder (as `destination::folder_prefix` makes it) that has one of the repository's
/// own names as any of its parts: a repository in `phone/o/` would put its objects where the repository of `phone/` lists
/// them as its own (`CloudWhy::BadFolder`).
pub fn prefix_clashes(prefix: &str) -> bool {
    prefix.split('/').any(|p| TOP_NAMES.contains(&p))
}

/// Whether `repo.json` is of a version this build reads (`CloudWhy::NewerFormat` otherwise).
pub fn check_repo_json(bytes: &[u8]) -> Result<(), CloudError> {
    if is_newer(bytes) { Err(CloudError::Unavailable(CloudWhy::NewerFormat)) } else { Ok(()) }
}

/// What a folder holds (the reads of Kotlin `CloudSetup.probe`, its answers but `Failed`, which is the `Err`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Folder {
    /// No file at all: a new repository can be made here.
    Empty,
    /// `repo.json` with a check: that backup's recovery code is needed, and must match `check`.
    Existing { check: String },
    /// A key object and no usable `repo.json`: a setup cut short, or a marker deleted, hidden or damaged.
    Partial,
    /// Files but no `repo.json`, or something that is not ours: nothing is made here.
    NotEmpty,
}

/// Looks at the folder and writes nothing: a listing of three names, `repo.json`, and the key object when the marker says
/// nothing usable. A marker of a newer format is `Unavailable(NewerFormat)` whatever else the file holds.
pub fn read_folder(client: &S3Client) -> Result<Folder, CloudError> {
    let names = client.list_page("", 3, None)?.keys.into_iter().filter(|l| !(l.key.is_empty() || (l.key == ".bzEmpty" && l.size == 0))).count();
    let marker = client.marker()?;
    if let Some(m) = &marker {
        check_repo_json(m)?;
        if let Some(check) = parse_repo(m).and_then(|r| r.check) {
            return Ok(Folder::Existing { check });
        }
    }
    if marker.is_none() && names == 0 {
        return Ok(Folder::Empty);
    }
    Ok(if client.key_object()?.is_some() { Folder::Partial } else { Folder::NotEmpty })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_marker_that_says_it_is_newer_is_refused_however_it_is_spelled() {
        for newer in ["{\"gcb\":3}", "\u{feff}{\"gcb\":3}", "{\"gcb\":3,\"gcb\":3}", "{\"gcb\":\"3\"}", "{'gcb': 3}", "{\"gcb\"=>+3}", "{\"gcb\" :\n 99999999999999999999999999999}"] {
            assert_eq!(check_repo_json(newer.as_bytes()), Err(CloudError::Unavailable(CloudWhy::NewerFormat)), "{newer}");
        }
        for ours in ["{\"gcb\":1,\"check\":\"x\"}", "{\"gcb\":2,\"check\":\"x\",\"r\":5}", "{\"gcb\":\"2\"}", "", "garbage", "{\"gcb\":\"one\"}", "{\"check\":\"x\"}", "{\"gcb\":0}", "{\"gcb\":1.5}"] {
            assert_eq!(check_repo_json(ours.as_bytes()), Ok(()), "{ours}");
        }
    }

    #[test]
    fn a_folder_with_one_of_the_repositorys_own_names_as_a_part_clashes() {
        for clash in ["o/", "phone/o/", "k/", "a/repo.json/", "x/y/", "s/", "t/"] {
            assert!(prefix_clashes(clash), "{clash}");
        }
        for fine in ["", "phone/", "photos/2026/", "oo/", "repo/"] {
            assert!(!prefix_clashes(fine), "{fine}");
        }
    }
}
