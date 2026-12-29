//! Where a backup lives and what the user may type for it (Kotlin `Destination` and `net.BucketEndpoint`), checked before
//! anything is saved or any connection is made. Pure, so every rule is tested. Stream S1.

/// A bucket folder. `target_id` is the ledger's id and the input of the stamp: its string must never change.
#[derive(Clone, PartialEq, Eq)]
pub struct Destination {
    pub host: String,
    pub bucket: String,
    pub prefix: String,
    pub region: String,
}

impl Destination {
    /// Kotlin `BackupTargetIds.cloud(host, bucket, prefix)`: the same for the same destination, on every run.
    pub fn target_id(&self) -> String {
        format!("cloud:{}/{}/{}", self.host, self.bucket, self.prefix)
    }
}

/// No part of the place, so a log line that prints a destination names no endpoint, bucket or folder.
impl core::fmt::Debug for Destination {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("Destination")
    }
}

/// What `endpoint_host` makes of a typed host.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HostCheck {
    Ok(String),
    Empty,
    NotHttps,
    HasPortPathOrUser,
    NotAName,
    AnAddress,
}

/// Kotlin's `String.length`: UTF-16 code units, so a limit counts as the Kotlin check does.
fn kotlin_len(s: &str) -> usize {
    s.encode_utf16().count()
}

/// Kotlin `BucketEndpoint.host`: a bare name (`s3.us-west-004.backblazeb2.com`) or one with `https://` before it and a slash
/// after. Refused: another scheme, a port, a path, a user name, spaces, an IP address (dotted or bracketed), `localhost`, a
/// name with no dot, and anything that is not a DNS name. The connection goes to exactly this host.
pub fn endpoint_host(text: &str) -> HostCheck {
    let lower = text.trim().to_lowercase();
    if lower.is_empty() {
        return HostCheck::Empty;
    }
    let t = match lower.strip_prefix("https://") {
        Some(rest) => rest,
        None if lower.contains("://") => return HostCheck::NotHttps,
        None => &lower,
    };
    let t = t.strip_suffix('/').unwrap_or(t);
    if t.is_empty() {
        return HostCheck::Empty;
    }
    if t.chars().any(|c| matches!(c, ':' | '/' | '@' | '?' | '#' | '[' | ']' | '\\')) {
        return HostCheck::HasPortPathOrUser;
    }
    if kotlin_len(t) > 253 || !t.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-' || c == '.') {
        return HostCheck::NotAName;
    }
    let labels: Vec<&str> = t.split('.').collect();
    if labels.len() < 2 || labels.iter().any(|l| l.is_empty() || l.len() > 63 || l.starts_with('-') || l.ends_with('-')) {
        return HostCheck::NotAName;
    }
    // An address has a last label of digits only (1.2.3.4, 10.0.0.1); no top-level domain is all digits.
    if labels.last().is_some_and(|l| l.bytes().all(|c| c.is_ascii_digit())) {
        return HostCheck::AnAddress;
    }
    if t == "localhost" || t.ends_with(".localhost") {
        return HostCheck::NotAName;
    }
    HostCheck::Ok(t.to_owned())
}

/// Kotlin `BucketEndpoint.bucket`: as S3, R2 and B2 accept it, 3 to 63 of `a-z 0-9 . -`, starting and ending with a letter or
/// digit, no `..`, not an address.
pub fn bucket_name(text: &str) -> Option<String> {
    let t = text.trim();
    if !(3..=63).contains(&kotlin_len(t)) || !t.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-' || c == '.') {
        return None;
    }
    let edge = |c: Option<char>| c.is_some_and(|c| c.is_ascii_alphanumeric());
    if !edge(t.chars().next()) || !edge(t.chars().last()) || t.contains("..") {
        return None;
    }
    let parts: Vec<&str> = t.split('.').collect();
    if parts.len() == 4 && parts.iter().all(|p| !p.is_empty() && p.bytes().all(|c| c.is_ascii_digit())) {
        return None;
    }
    Some(t.to_owned())
}

/// Kotlin `BucketEndpoint.prefix`: the folder as it is put before every key, empty or `name/` or `a/b/` (no leading slash, no
/// `..`, no control character, 100 characters at most). `None` when it cannot be one.
pub fn folder_prefix(text: &str) -> Option<String> {
    let t = text.trim().trim_matches('/');
    if t.is_empty() {
        return Some(String::new());
    }
    if kotlin_len(t) > 100 || t.chars().any(|c| (c as u32) < 32 || c as u32 == 127 || c == '\\') || t.split('/').any(|p| p.is_empty() || p == "." || p == "..") {
        return None;
    }
    Some(format!("{t}/"))
}

/// Kotlin `BucketEndpoint.region`: the region as the signature names it, letters, digits and dashes, 2 to 40 characters
/// (`us-west-004`, `auto`, `eu-central-1`).
pub fn region(text: &str) -> Option<String> {
    let t = text.trim();
    ((2..=40).contains(&kotlin_len(t)) && t.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-')).then(|| t.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_dns_name_is_taken_with_or_without_https_and_a_slash() {
        for t in ["s3.us-west-004.backblazeb2.com", " S3.US-WEST-004.BACKBLAZEB2.COM ", "https://s3.us-west-004.backblazeb2.com", "https://s3.us-west-004.backblazeb2.com/", "abc123.r2.cloudflarestorage.com"] {
            let want = t.trim().to_lowercase();
            let want = want.trim_start_matches("https://").trim_end_matches('/');
            assert_eq!(endpoint_host(t), HostCheck::Ok(want.to_owned()), "{t}");
        }
    }

    #[test]
    fn an_address_is_refused_in_every_writing_of_it() {
        for t in ["1.2.3.4", "10.0.0.1", "192.168.1.5", "127.0.0.1", "https://8.8.8.8", "0x7f.0.0.1", "[::1]", "::1", "[2001:db8::1]", "2130706433", "1.2.3"] {
            assert!(!matches!(endpoint_host(t), HostCheck::Ok(_)), "{t}");
        }
        assert_eq!(endpoint_host("1.2.3.4"), HostCheck::AnAddress);
    }

    #[test]
    fn localhost_and_names_without_a_dot_are_refused() {
        for t in ["localhost", "intranet", "my.localhost", "a.localhost"] {
            assert!(!matches!(endpoint_host(t), HostCheck::Ok(_)), "{t}");
        }
    }

    #[test]
    fn a_port_a_path_a_user_name_another_scheme_and_spaces_are_refused() {
        assert_eq!(endpoint_host("http://s3.example.com"), HostCheck::NotHttps);
        assert_eq!(endpoint_host("ftp://s3.example.com"), HostCheck::NotHttps);
        for t in ["s3.example.com:443", "s3.example.com:8443", "s3.example.com/bucket", "user@s3.example.com", "user:pw@s3.example.com", "s3.example.com?x=1", "s3.example.com#x", "s3.example.com\\x"] {
            assert_eq!(endpoint_host(t), HostCheck::HasPortPathOrUser, "{t}");
        }
        for t in ["s3 .example.com", "s3.exa mple.com", "s3.exämple.com", "s3..example.com", "-s3.example.com", "s3-.example.com", ".example.com", "example.com."] {
            assert!(!matches!(endpoint_host(t), HostCheck::Ok(_)), "{t}");
        }
        assert_eq!(endpoint_host("  "), HostCheck::Empty);
        assert_eq!(endpoint_host("https://"), HostCheck::Empty);
    }

    #[test]
    fn a_bucket_name_follows_the_rules_of_s3_r2_and_b2() {
        assert_eq!(bucket_name(" my-photos ").as_deref(), Some("my-photos"));
        assert_eq!(bucket_name("my.photos.2026").as_deref(), Some("my.photos.2026"));
        let long = "x".repeat(64);
        for t in ["ab", "My-Photos", "-photos", "photos-", ".photos", "pho..tos", "pho tos", "pho/tos", "1.2.3.4", long.as_str(), ""] {
            assert_eq!(bucket_name(t), None, "{t}");
        }
    }

    #[test]
    fn a_prefix_is_empty_or_a_folder_path_with_a_trailing_slash() {
        assert_eq!(folder_prefix("").as_deref(), Some(""));
        assert_eq!(folder_prefix(" / ").as_deref(), Some(""));
        assert_eq!(folder_prefix("phone").as_deref(), Some("phone/"));
        assert_eq!(folder_prefix("/a/b/").as_deref(), Some("a/b/"));
        let long = "x".repeat(101);
        for t in ["a/../b", "..", "a//b", "a\\b", "a\u{1}b", long.as_str()] {
            assert_eq!(folder_prefix(t), None, "{t}");
        }
        assert_eq!(folder_prefix(&"\u{1F600}".repeat(50)), Some(format!("{}/", "\u{1F600}".repeat(50))), "100 UTF-16 units");
        assert_eq!(folder_prefix(&"\u{1F600}".repeat(51)), None, "counted as Kotlin counts");
    }

    #[test]
    fn a_region_is_a_lower_case_word_of_dashes_and_digits() {
        assert_eq!(region("us-west-004").as_deref(), Some("us-west-004"));
        assert_eq!(region(" auto ").as_deref(), Some("auto"));
        for t in ["", "x", "US-WEST", "us west", "us_west"] {
            assert_eq!(region(t), None, "{t}");
        }
    }

    #[test]
    fn a_printed_destination_names_no_endpoint_bucket_folder_or_region_and_its_id_never_changes() {
        let to = Destination { host: "s3.example.com".to_owned(), bucket: "holiday-bucket".to_owned(), prefix: "phone/".to_owned(), region: "us-west-004".to_owned() };
        let printed = format!("{to:?}");
        for part in ["s3.example.com", "holiday-bucket", "phone", "us-west-004"] {
            assert!(!printed.contains(part), "{part} in {printed}");
        }
        assert_eq!(to.target_id(), "cloud:s3.example.com/holiday-bucket/phone/");
        assert_eq!(to.clone(), to, "still compared by its parts");
    }
}
