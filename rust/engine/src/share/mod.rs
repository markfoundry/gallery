//! Stream S5 (share half): share links over presigned addresses (docs/WEB_SHARING.md), the saved list of links, and the
//! owner's share service. Kotlin: ShareLinks, share/ShareCreator, ShareList, ShareRecord, ShareExpiry, ShareHeaders,
//! ShareId, ShareLink, ShareManifest, ShareSeal, ShareSite, ShareText, ShareTier, ShareRegistrar, ServiceRegistrar.

pub mod creator;
pub mod links;
pub mod list;
pub mod registrar;
