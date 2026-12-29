//! Kotlin `net/ShareAddress`: the web addresses of a share link (docs/WEB_SHARING.md section 3), made and checked here and
//! nowhere else, without opening anything: the viewer's origin (https, a DNS name with a dot, no port, path or user: the rules of
//! a bucket's endpoint), the link itself (`<origin>/#<fragment>`), and a presigned object address.

const SCHEME: &str = "https://";

/// Kotlin `BucketEndpoint.host`, the rule a viewer's host shares with a bucket's endpoint. S1 owns `destination::endpoint_host`;
/// this copy stays until it lands, and a test holds the two rules to the same cases.
pub(crate) fn dns_host(text: &str) -> Option<String> {
    let mut t = text.trim().to_lowercase();
    if t.is_empty() {
        return None;
    }
    if let Some(rest) = t.strip_prefix(SCHEME) {
        t = rest.to_owned();
    } else if t.contains("://") {
        return None;
    }
    let t = t.strip_suffix('/').unwrap_or(&t);
    if t.is_empty() || t.chars().any(|c| matches!(c, ':' | '/' | '@' | '?' | '#' | '[' | ']' | '\\')) {
        return None;
    }
    if t.len() > 253 || !t.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-' || c == '.') {
        return None;
    }
    let labels: Vec<&str> = t.split('.').collect();
    if labels.len() < 2 || labels.iter().any(|l| l.is_empty() || l.len() > 63 || l.starts_with('-') || l.ends_with('-')) {
        return None;
    }
    // An address has a last label of digits only (1.2.3.4); no top-level domain is all digits.
    if labels.last().is_some_and(|l| l.chars().all(|c| c.is_ascii_digit())) || t == "localhost" || t.ends_with(".localhost") {
        return None;
    }
    Some(t.to_owned())
}

/// The viewer's origin, `https://<host>`, from what the owner typed (`https://` optional, one `/` at the end allowed).
pub fn viewer(typed: &str) -> Option<String> {
    dns_host(typed).map(|h| format!("{SCHEME}{h}"))
}

/// The host of a viewer `origin` as `viewer` makes it (the share service answers on the same host).
pub fn host(origin: &str) -> Option<String> {
    if viewer(origin).as_deref() == Some(origin) { origin.strip_prefix(SCHEME).map(str::to_owned) } else { None }
}

/// The link: `origin` (as `viewer` makes it), `/#`, then `fragment`; `None` for an origin that is not one.
pub fn link(origin: &str, fragment: &str) -> Option<String> {
    (viewer(origin).as_deref() == Some(origin)).then(|| format!("{origin}/#{fragment}"))
}

/// A character `java.net.URI` takes in a fragment as it is (unreserved, sub-delims, `:` `@` `/` `?`, or a `%` escape's).
fn fragment_char(c: char) -> bool {
    c.is_ascii_alphanumeric() || "-._~!$&'()*+,;=:@/?%".contains(c)
}

/// The origin and the fragment of a link that is exactly `https://<host>/#<fragment>` (no port, user, other path or query, a
/// fragment that is not empty).
pub fn split_link(text: &str) -> Option<(String, String)> {
    let rest = text.strip_prefix(SCHEME)?;
    let end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let origin = format!("{SCHEME}{}", rest.get(..end)?);
    let fragment = rest.get(end..)?.strip_prefix("/#")?;
    if viewer(&origin).as_deref() != Some(origin.as_str()) || fragment.is_empty() || !fragment.chars().all(fragment_char) {
        return None;
    }
    Some((origin, fragment.to_owned()))
}

/// Whether `url` is an https address with a host, no user and no fragment, whose path ends with `/` + `name`.
pub fn is_object_url(url: &str, name: &str) -> bool {
    gcb_core::share::is_object_url(url, name)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_viewer_is_an_https_dns_name_and_nothing_else() {
        assert_eq!(viewer("share.example.org").as_deref(), Some("https://share.example.org"));
        assert_eq!(viewer(" HTTPS://Share.Example.org/ ").as_deref(), Some("https://share.example.org"));
        for bad in ["http://share.example.org", "https://share.example.org:8443", "https://share.example.org/path", "https://u@share.example.org", "10.0.0.1", "localhost", "a.localhost", "example", "", "https://", "-a.example"] {
            assert_eq!(viewer(bad), None, "{bad}");
        }
        assert_eq!(host("https://share.example.org").as_deref(), Some("share.example.org"));
        assert_eq!(host("https://share.example.org/"), None, "only the origin as viewer makes it");
    }

    #[test]
    fn a_link_is_the_origin_then_the_fragment_and_splits_back() {
        let l = link("https://v.example", "2.abc.def").unwrap();
        assert_eq!(l, "https://v.example/#2.abc.def");
        assert_eq!(split_link(&l), Some(("https://v.example".to_owned(), "2.abc.def".to_owned())));
        for bad in ["https://v.example/#", "https://v.example#2.a", "https://v.example/x#2.a", "https://v.example/?q#2.a", "https://v.example:443/#2.a", "http://v.example/#2.a", "https://v.example/#2 a", "https://v.example/#2#a"] {
            assert_eq!(split_link(bad), None, "{bad}");
        }
        assert_eq!(link("https://v.example/", "x"), None);
    }

    #[test]
    fn an_object_url_ends_with_the_objects_own_name() {
        assert!(is_object_url("https://b.example/bucket/folder/s/abc?X-Amz-Signature=1", "s/abc"));
        assert!(!is_object_url("https://b.example/bucket/folder/xs/abc", "s/abc"));
        assert!(!is_object_url("http://b.example/s/abc", "s/abc"));
        assert!(!is_object_url("https://u@b.example/s/abc", "s/abc"));
    }
}
