//! Stream S5 (share half): share links over presigned addresses (docs/WEB_SHARING.md), the saved list of links, and the
//! owner's share service. Kotlin: ShareLinks, share/ShareCreator, ShareList, ShareRecord, ShareExpiry, ShareHeaders,
//! ShareId, ShareLink, ShareManifest, ShareSeal, ShareSite, ShareText, ShareTier, ShareRegistrar, ServiceRegistrar,
//! net/ShareAddress, net/ShareDoor and the policy half of the JDK's ShareGateway and SharePolicy.

pub mod address;
pub mod creator;
pub mod expiry;
pub mod gateway;
pub mod link;
pub mod links;
pub mod list;
pub mod org_json;
pub mod registrar;
pub mod session;
pub mod site;

/// Test stand-ins of the share half (the list's seal, a share service door).
#[cfg(any(test, feature = "testkit"))]
pub mod fakes;
