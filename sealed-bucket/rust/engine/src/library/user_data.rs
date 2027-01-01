//! Kotlin `UserDataSeal`, `UserDataHealth` and `UserDataLook`: kind 6, a batch of user data (docs/USER_DATA_SYNC.md section
//! 2). `u/<32 lower-case hex>`, the container of a segment (chunks of 64 KiB, a fresh salt every write), sealed with the
//! master key, its name in its key and its authentication as a segment's is. This is the format layer and the bounded read
//! of the folder only: what a batch's plaintext holds is not read here, and **nothing in the engine calls this yet**. No
//! reader of version 1 or of format 2 lists `u/` or opens a batch: the library, a run's check, a restore and the setup's
//! look name `o/`, `t/` and `x/` only (`tests/st3_user_data.rs` holds them to it).

use crate::bucket::listing::ListPage;
use crate::error::CloudError;
use gcb_core::format::{name_id, object_length, plain_length, KIND_USER_DATA};
use std::collections::HashSet;

/// Where the batches are, under the repository's folder. No reader of version 1 or of format 2 lists it.
pub const PREFIX: &str = "u/";
/// The most a batch's plaintext may be: 1 MiB, sixteen chunks. A writer starts another batch before it; a reader opens
/// nothing longer.
pub const MAX_PLAIN: usize = 1024 * 1024;
/// The most batches one read of `u/` takes; more are left, and the read says it was cut.
pub const MAX_LISTED: usize = 10_000;
/// The most names of any sort one read of `u/` takes from the listing, strays counted: twice `MAX_LISTED`. A folder filled
/// with names that are no batch's cannot make a reader list for ever; the read stops there and says it was cut.
pub const MAX_NAMES: usize = 2 * MAX_LISTED;
/// The names asked for in one listing request, and the most of a page that is read whatever came.
pub const LIST_PAGE: u32 = 1000;
/// The most listing requests of one read (a provider may answer with short pages; an honest one needs `MAX_NAMES` /
/// `LIST_PAGE`).
pub const MAX_LIST_PAGES: usize = 100;
/// A continuation token longer than this is not one, and ends the listing.
pub const MAX_TOKEN: usize = 1024;
const NAME_HEX: usize = 32;

/// The length of a batch of `MAX_PLAIN` bytes: an object listed as longer is never fetched.
pub fn max_object() -> u64 {
    object_length(KIND_USER_DATA, MAX_PLAIN as u64).unwrap_or(0)
}

/// Why a batch is not sealed or opened (Kotlin's `CloudCryptoException` and `IllegalArgumentException`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UserDataError {
    /// Not a batch's name.
    NotAName,
    /// Longer than a batch can be (refused before anything is opened).
    TooLong,
    /// Another kind or exponent, another name or key, a cut, reordered or changed chunk.
    Damaged,
}

/// Exactly 32 lower-case hex characters: what follows `u/` in a batch's key. Anything else under `u/` is a stray.
pub fn is_name(name: &str) -> bool {
    name.len() == NAME_HEX && name.bytes().all(|c| matches!(c, b'0'..=b'9' | b'a'..=b'f'))
}

fn id32(name: &str) -> Result<[u8; 32], UserDataError> {
    if !is_name(name) {
        return Err(UserDataError::NotAName);
    }
    name_id(name).map_err(|_| UserDataError::NotAName)
}

/// `plain` sealed as the batch `name`.
pub fn seal(master: &[u8; 32], name: &str, plain: &[u8]) -> Result<Vec<u8>, UserDataError> {
    if plain.len() > MAX_PLAIN {
        return Err(UserDataError::TooLong);
    }
    gcb_core::container::seal(master, KIND_USER_DATA, &id32(name)?, plain, None).map_err(|_| UserDataError::Damaged)
}

/// The plaintext of the batch `name`. An error for anything else: a name that is not one, an object longer than the biggest
/// batch (refused before anything is opened), another kind or exponent, another name or key, a cut, reordered or changed
/// chunk.
pub fn open(master: &[u8; 32], name: &str, bytes: &[u8]) -> Result<Vec<u8>, UserDataError> {
    let id = id32(name)?;
    if bytes.len() as u64 > max_object() {
        return Err(UserDataError::TooLong);
    }
    gcb_core::container::open_small(master, KIND_USER_DATA, &id, bytes).map_err(|_| UserDataError::Damaged)
}

/// What a read of `u/` could not take, counts only. **It is a value of its own and never part of `LibraryHealth`**: damage
/// under `u/` says nothing about the list of photos, so it must not call that list incomplete, and it never pauses a purge
/// or Free up space.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct UserDataHealth {
    /// Batches that do not open (another key, a changed byte), or whose length is not one the format makes.
    pub unreadable: u32,
    /// Objects listed as longer than `max_object` (never fetched), and, for a reader, a batch whose body went past that
    /// limit though it was listed shorter.
    pub too_long: u32,
    /// Objects under `u/` whose name is not 32 lower-case hex characters: left alone, never fetched.
    pub strays: u32,
    /// The listing held more than `MAX_LISTED` batches or `MAX_NAMES` names, or did not end as a listing does: the rest
    /// was not looked at.
    pub cut: bool,
}

impl UserDataHealth {
    /// Every batch that was listed could be taken. Strays are someone else's and do not count against it.
    pub fn complete(&self) -> bool {
        self.unreadable == 0 && self.too_long == 0 && !self.cut
    }
}

/// One listed object under `u/`: its name after the prefix, and its length.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UserDataListed {
    pub name: String,
    pub size: u64,
}

/// The listing of `u/` sorted into what a reader may fetch and what it leaves, before any object is asked for.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Plan {
    pub fetch: Vec<UserDataListed>,
    pub health: UserDataHealth,
}

/// Sorts names as they come, in the provider's order (ascending by key), and stops taking them at `MAX_NAMES` of any sort.
#[derive(Default)]
struct Sorter {
    fetch: Vec<UserDataListed>,
    health: UserDataHealth,
    names: usize,
}

impl Sorter {
    /// False when the limit on names is reached: `o` was not taken and nothing more should be offered.
    fn take(&mut self, o: UserDataListed) -> bool {
        if self.names >= MAX_NAMES {
            self.health.cut = true;
            return false;
        }
        self.names += 1;
        let h = &mut self.health;
        if !is_name(&o.name) {
            h.strays += 1;
        } else if self.fetch.len() + h.unreadable as usize + h.too_long as usize >= MAX_LISTED {
            h.cut = true;
        } else if o.size > max_object() {
            h.too_long += 1;
        } else if plain_length(KIND_USER_DATA, o.size).is_err() {
            h.unreadable += 1;
        } else {
            self.fetch.push(o);
        }
        true
    }

    fn plan(self) -> Plan {
        Plan { fetch: self.fetch, health: self.health }
    }
}

/// `listed` in the order the provider gave it. A stray counts toward `MAX_NAMES` as a batch does.
pub fn plan(listed: &[UserDataListed]) -> Plan {
    let mut sorter = Sorter::default();
    for o in listed {
        if !sorter.take(o.clone()) {
            break;
        }
    }
    sorter.plan()
}

/// The listing of `u/` read a page at a time through `list` (`S3Client::list_page` of `PREFIX`, given the page size and
/// the token), bounded whatever the bucket sends: at most `LIST_PAGE` names of a page are read, and the listing ends, cut,
/// at `MAX_NAMES` names, at `MAX_LIST_PAGES` requests, at a token too long to be one or at a token it gave before, or when
/// a page says more follow and gives no token. A reader never uses the whole-listing call here. It fails towards `cut`: a
/// bucket holding exactly `MAX_NAMES` names whose provider still hands a token for an empty last page is called cut though
/// nothing was left out.
pub fn look(list: &mut dyn FnMut(u32, Option<&str>) -> Result<ListPage, CloudError>) -> Result<Plan, CloudError> {
    let mut sorter = Sorter::default();
    let mut tokens = HashSet::new();
    let mut pages = 0usize;
    let mut token: Option<String> = None;
    'listing: loop {
        let page = list(LIST_PAGE, token.as_deref())?;
        pages += 1;
        if page.keys.len() > LIST_PAGE as usize {
            sorter.health.cut = true;
        }
        for o in page.keys.iter().take(LIST_PAGE as usize) {
            // A key that is not under `u/` (a provider that ignores the prefix) is a stray like any other.
            let name = o.key.strip_prefix(PREFIX).unwrap_or("");
            if !sorter.take(UserDataListed { name: name.to_owned(), size: o.size }) {
                break 'listing;
            }
        }
        token = page.next;
        // More names follow and there is no token to ask for them with: not a whole read, whatever came so far.
        if page.unfinished {
            sorter.health.cut = true;
        }
        if let Some(t) = &token
            && (t.len() > MAX_TOKEN || pages >= MAX_LIST_PAGES || sorter.names >= MAX_NAMES || !tokens.insert(t.clone()))
        {
            sorter.health.cut = true;
            token = None;
        }
        if token.is_none() {
            break;
        }
    }
    Ok(sorter.plan())
}

/// The bytes of the batch `name` through `get` (`S3Client::get_capped`, given the key and the most bytes to read): never
/// more than `max_object` of them, whatever the listing said its length was. `Ok(None)` when it is not there.
pub fn fetch(name: &str, get: &dyn Fn(&str, u64) -> Result<Option<Vec<u8>>, CloudError>) -> Result<Option<Vec<u8>>, CloudError> {
    if !is_name(name) {
        return Err(CloudError::BadAnswer("not a batch's name"));
    }
    get(&format!("{PREFIX}{name}"), max_object())
}
