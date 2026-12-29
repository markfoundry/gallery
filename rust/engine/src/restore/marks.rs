//! The library's half of "already on this phone" (Kotlin `LibraryCaches.Parts.session` and `match`): one `SessionPhone`
//! a session, over the host's phone and the destination's ledger rows, with every file's id under the session's key, and
//! the `PhoneMarks` the visit asks for the marks (the cheap tiers) and for Info (the content tier too). S4's visit keeps one
//! `SessionPhone` per session and hands its marks to the rows, so the restore sheet's `Chosen::on_phone` is true for what
//! is here.

use crate::entry::CloudEntry;
use crate::library::reader::CloudReader;
use crate::library::rows::PhonePlace;
use crate::library::visit::{LibraryHost, PhoneMarks};
use crate::ports::{BackupRecord, Clock, Log};
use crate::restore::local_match::{on_low_thread, IdOf, LocalMatch, SessionPhone};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, PoisonError};

/// The session's one look at the phone: the host's phone and ledger, the ids of the session's key (none once it is closed:
/// no file matches then), and a read again on a low thread.
pub fn session_phone(host: &LibraryHost, clock: Arc<dyn Clock>, log: Arc<dyn Log>, reader: &Arc<CloudReader>) -> Arc<SessionPhone> {
    let (ledger, target) = (host.ledger.clone(), reader.target_id.clone());
    let records = Arc::new(move || -> HashMap<String, BackupRecord> { ledger.records(target.clone()).into_iter().map(|r| (r.key.clone(), r)).collect() });
    let r = reader.clone();
    let id_of: IdOf = Arc::new(move |s| {
        r.with_keys(|k| k.id(&s.key, s.size_bytes, s.modified_ms).map(|id| gcb_core::to_hex(&id))).ok().and_then(Result::ok).unwrap_or_default()
    });
    SessionPhone::new(host.phone.clone(), records, id_of, Arc::new(move || clock.now_ms()), on_low_thread(), log)
}

/// The marks of the session's look (Kotlin `match(reader)`); `None` when the phone cannot be read now.
pub fn phone_marks(phone: &Arc<SessionPhone>) -> Option<Arc<dyn PhoneMarks>> {
    phone.matcher().map(|matcher| Arc::new(LookMarks { matcher }) as Arc<dyn PhoneMarks>)
}

struct LookMarks {
    matcher: Arc<Mutex<LocalMatch>>,
}

impl PhoneMarks for LookMarks {
    fn is_here_cheaply(&self, id: &str) -> bool {
        self.matcher.lock().unwrap_or_else(PoisonError::into_inner).is_here_cheaply(id)
    }

    fn place(&self, entry: &CloudEntry) -> PhonePlace {
        self.matcher.lock().unwrap_or_else(PoisonError::into_inner).place(entry, true)
    }
}
