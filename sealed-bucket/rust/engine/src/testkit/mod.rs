//! The shared fixtures (feature `testkit`, and every test of this crate): the in-memory bucket and in-memory host ports.
//! Every stream's tests build on these, the way the Kotlin tests build on FakeS3Server, CloudRig and CoreKit. Owned by S1;
//! a stream that needs a new switch adds it here in its own commit.

mod fakes;
mod mem_bucket;
mod rig;
mod signed_bucket;

/// Each stream's own fakes (S1 owns the rest of this folder).
pub mod s2;
pub mod s3;
pub mod s4;
pub mod s5;

pub use fakes::{Allow, ELAPSED_START_MS, ManualClock, MemStore, SeqRng, VecLog};
pub use rig::{MemDoors, MemWrap, Rig, Spot};
pub use mem_bucket::{Fault, MemBucket, MemDoor, Quirks, Seen, MIN_PART, http_date, watched};
pub use signed_bucket::{SignedBucket, Wire, signature_of};
