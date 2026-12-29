//! Kotlin `ShareLinks`: the links this device made for one destination and its share site (docs/WEB_SHARING.md section 7), in
//! `Host.keep` and stamped for the destination, so they go with it: the sealed list (`cloud-shares.json`) and the sealed site
//! (`share-site.bin`, sealed by `Host.wrap`). It **holds no key**: the list's keys are made from the saved master key for one
//! call and wiped after. The bucket's consent is not asked (the list is on this device, and cancelling a link needs only the
//! share service). The destination is read at each call.
//!
//! `LinkFiles` holds the work with the destination's id and master key passed in, so it is tested before S1's `target_id` and
//! S2's `CloudSecrets` land; `ShareLinks` only finds those two and delegates.

use crate::ports::{Log, Method, NetError, PortError, Rng, ShareAnswer, ShareDoor, ShareDoors, Store};
use crate::repository::Repository;
use crate::share::gateway::allowed;
use crate::share::list::{self, ListSeal, ShareList};
use crate::share::registrar::ServiceRegistrar;
use crate::share::site::{ShareSite, ShareSiteStore};
use std::sync::Arc;
use zeroize::Zeroizing;

/// The share files of one device, by destination.
pub struct LinkFiles {
    pub keep: Arc<dyn Store>,
    pub sites: Arc<ShareSiteStore>,
    pub rng: Arc<dyn Rng>,
    pub log: Arc<dyn Log>,
    /// The list's AES-GCM (`list::Gcm`).
    pub seal: Arc<dyn ListSeal>,
}

/// The host's door with the site's rules in front of it: one of the four owner calls, and the site's consent for this very host
/// read again before every request, so withdrawing it stops the next one.
struct SiteDoor {
    inner: Arc<dyn ShareDoor>,
    sites: Arc<ShareSiteStore>,
    target_id: String,
}

impl ShareDoor for SiteDoor {
    fn host(&self) -> String {
        self.inner.host()
    }

    fn send(&self, method: Method, path: String, body: Option<Vec<u8>>) -> Result<ShareAnswer, NetError> {
        if !allowed(method, &path, body.as_deref()) {
            return Err(NetError::BadUrl);
        }
        let site = self.sites.load(&self.target_id);
        if !site.as_ref().is_some_and(|s| s.consents(&self.inner.host())) {
            return Err(NetError::ConsentRequired);
        }
        if !site.is_some_and(|s| s.has_claim()) {
            return Err(NetError::BadRequestHeader { header: crate::share::gateway::OWNER_HEADER.to_owned() });
        }
        self.inner.send(method, path, body)
    }

    fn cancel(&self) {
        self.inner.cancel();
    }
}

/// A master key of zeros is no key (Kotlin `CloudRepo.usable`).
fn usable(master: &[u8; 32]) -> bool {
    master.iter().any(|b| *b != 0)
}

impl LinkFiles {
    /// The site saved for `target_id`, or `None`: none, another destination's, or the device key cannot open it.
    pub fn site(&self, target_id: &str) -> Option<ShareSite> {
        self.sites.load(target_id)
    }

    pub fn save_site(&self, site: &ShareSite) -> Result<(), PortError> {
        self.sites.save(site)
    }

    /// `f` over the list of links of `target_id`, its keys made from `master` and wiped after. `None` for a master key of zeros.
    pub fn with_list<T>(&self, target_id: &str, master: &[u8; 32], f: impl FnOnce(&ShareList) -> T) -> Option<T> {
        if !usable(master) {
            return None;
        }
        let keys = gcb_core::keys::CloudKeys::new(master);
        let list = ShareList::new(self.keep.clone(), &keys, &keys.stamp(target_id), self.seal.clone(), self.rng.clone());
        Some(f(&list))
    }

    /// The links made here that still work at `now_ms`: 0 without a list, `None` when it is there and cannot be read.
    pub fn live_count(&self, target_id: &str, master: Option<&[u8; 32]>, now_ms: i64) -> Option<u32> {
        if self.keep.read(list::FILE.to_owned()).ok()?.is_none() {
            return Some(0);
        }
        self.with_list(target_id, master?, |l| l.live_count(now_ms)).flatten()
    }

    /// A new registrar for one operation on the share service of the site saved now (its stop ends it for good), over a door of
    /// its own. `None` when there is no site, it has no claim, or the host may not use its address.
    pub fn service(&self, target_id: &str, doors: &dyn ShareDoors) -> Option<ServiceRegistrar> {
        let saved = self.sites.load(target_id)?;
        if !saved.has_claim() {
            return None;
        }
        let inner = doors.open(saved.host())?;
        let door = SiteDoor { inner, sites: self.sites.clone(), target_id: target_id.to_owned() };
        Some(ServiceRegistrar::new(Arc::new(door), self.log.clone()))
    }

    /// Stop using, a new destination: the site and the list go with the destination and need no key to go. The links keep
    /// working until they end.
    pub fn forget(&self) {
        let _ = self.sites.clear();
        // The `.tmp` names are what a Kotlin write beside left (a phone that updated mid write).
        for name in [list::FILE.to_owned(), format!("{}.tmp", list::FILE), format!("{}.tmp", crate::share::site::FILE)] {
            let _ = self.keep.delete(name);
        }
    }
}

/// The share screen's object. Plain, `Send + Sync`.
pub struct ShareLinks {
    pub repo: Arc<Repository>,
    pub doors: Arc<dyn ShareDoors>,
}

impl ShareLinks {
    fn files(&self) -> LinkFiles {
        let h = &self.repo.host;
        let sites = Arc::new(ShareSiteStore { keep: h.keep.clone(), wrap: h.wrap.clone() });
        LinkFiles { keep: h.keep.clone(), sites, rng: h.rng.clone(), log: h.log.clone(), seal: Arc::new(list::Gcm) }
    }

    fn target_id(&self) -> Option<String> {
        self.repo.destination().map(|d| d.target_id())
    }

    /// The master key saved for the destination now, or `None`: none saved, one kept for another place.
    fn master(&self, target_id: &str) -> Option<Zeroizing<[u8; 32]>> {
        let secrets = crate::setup::secrets::CloudSecrets { keep: self.repo.host.keep.clone(), wrap: self.repo.host.wrap.clone() };
        let saved = secrets.load().ok()??;
        (saved.to.target_id() == target_id).then(|| saved.master.clone())
    }

    pub fn site(&self) -> Option<ShareSite> {
        self.files().site(&self.target_id()?)
    }

    pub fn save_site(&self, site: &ShareSite) -> Result<(), PortError> {
        self.files().save_site(site)
    }

    pub fn with_list<T>(&self, f: impl FnOnce(&ShareList) -> T) -> Option<T> {
        let target = self.target_id()?;
        let master = self.master(&target)?;
        self.files().with_list(&target, &master, f)
    }

    pub fn live_count(&self, now_ms: i64) -> Option<u32> {
        let target = self.target_id()?;
        let master = self.master(&target);
        self.files().live_count(&target, master.as_deref(), now_ms)
    }

    pub fn service(&self) -> Option<ServiceRegistrar> {
        let target = self.target_id()?;
        self.files().service(&target, &*self.doors)
    }

    pub fn forget(&self) {
        self.files().forget();
    }
}
