//! The XML answers S3 gives (ListObjectsV2, ListObjectVersions, ListMultipartUploads, ListParts, InitiateMultipartUpload): the few elements the
//! engine uses, read the way Kotlin's `S3Client` reads them (the first `<Tag>...</Tag>`, entities decoded, a missing number 0).
//! Keys come back as the bucket wrote them, folder prefix included: the client takes it off.

use crate::bucket::client::{Listed, OpenUpload};
use crate::bucket::erase::ObjectVersion;
use crate::bucket::clock::days_in;
use crate::bucket::errors::{days_from_civil, tag};
use crate::error::CloudError;

/// One page of a listing (Kotlin `S3Client.Page`). `next` is opaque: sent back as it came, `None` when there is no page to
/// ask for. `unfinished`: the bucket said more names follow and gave no token for them, so the listing ended before its
/// end; a reader that must know it saw everything checks it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ListPage {
    pub keys: Vec<Listed>,
    pub truncated: bool,
    pub next: Option<String>,
    pub unfinished: bool,
}

/// One page of ListMultipartUploads and where the next one starts.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UploadsPage {
    pub uploads: Vec<OpenUpload>,
    pub next_key: Option<String>,
    pub next_id: Option<String>,
}

/// One page of ListParts: (number, ETag as listed, size), and the marker of the next page.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PartsPage {
    pub parts: Vec<(u32, String, u64)>,
    pub next_marker: Option<u32>,
}

/// Kotlin `S3Client.unescape`: the five XML entities, `&amp;` last.
pub fn unescape(s: &str) -> String {
    s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
}

/// Every `<name>...</name>` block in order.
fn blocks<'a>(xml: &'a str, name: &str) -> Vec<&'a str> {
    let open = format!("<{name}>");
    let close = format!("</{name}>");
    let mut out = Vec::new();
    let mut rest = xml;
    while let Some(at) = rest.find(&open) {
        let body = &rest[at + open.len()..];
        let Some(end) = body.find(&close) else { break };
        out.push(&body[..end]);
        rest = &body[end + close.len()..];
    }
    out
}

fn text(xml: &[u8]) -> String {
    String::from_utf8_lossy(xml).into_owned()
}

fn truncated(xml: &str) -> bool {
    tag(xml, "IsTruncated") == Some("true")
}

pub fn parse_list(xml: &[u8]) -> Result<ListPage, CloudError> {
    let xml = text(xml);
    let keys = blocks(&xml, "Contents")
        .into_iter()
        .filter_map(|b| tag(b, "Key").map(|k| Listed { key: unescape(k), size: tag(b, "Size").and_then(|s| s.parse().ok()).unwrap_or(0), modified_ms: tag(b, "LastModified").and_then(iso_ms) }))
        .collect();
    let truncated = truncated(&xml);
    // An empty token is no token: it could not be asked with, and the page is then unfinished.
    let next = if truncated { tag(&xml, "NextContinuationToken").map(unescape).filter(|t| !t.is_empty()) } else { None };
    let unfinished = truncated && next.is_none();
    Ok(ListPage { keys, truncated, next, unfinished })
}

/// The time an upload began is read as it came, with no whitespace taken off (Kotlin's `Instant.parse` on the tag's text);
/// one that cannot be read is 0, and such an upload is never old enough to be ended as someone else's.
pub fn parse_uploads(xml: &[u8]) -> Result<UploadsPage, CloudError> {
    let xml = text(xml);
    let uploads = blocks(&xml, "Upload")
        .into_iter()
        .filter_map(|b| {
            let key = tag(b, "Key")?;
            // An upload with an empty id cannot be named: it is passed over like one with none.
            let id = tag(b, "UploadId").filter(|id| !id.is_empty())?;
            Some(OpenUpload { key: unescape(key), upload_id: id.to_owned(), initiated_ms: tag(b, "Initiated").and_then(instant_ms).unwrap_or(0) })
        })
        .collect();
    let more = truncated(&xml);
    let next_key = if more { tag(&xml, "NextKeyMarker").map(unescape) } else { None };
    let next_id = if next_key.is_some() { tag(&xml, "NextUploadIdMarker").map(str::to_owned) } else { None };
    Ok(UploadsPage { uploads, next_key, next_id })
}

/// One page of ListObjectVersions: (name as the bucket wrote it, version) in the order given, and where the next page starts.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VersionsPage {
    pub versions: Vec<(String, ObjectVersion)>,
    pub truncated: bool,
    pub next_key: Option<String>,
    pub next_id: Option<String>,
}

/// Every `<Version>...</Version>` and `<DeleteMarker>...</DeleteMarker>` block in the order of the text, each with whether it
/// is a marker (Kotlin's `<(Version|DeleteMarker)>(.*?)</\1>`: an opening with no closing of its own kind is passed over).
fn version_blocks(xml: &str) -> Vec<(bool, &str)> {
    const KINDS: [(&str, &str, bool); 2] = [("<Version>", "</Version>", false), ("<DeleteMarker>", "</DeleteMarker>", true)];
    let mut out = Vec::new();
    let mut from = 0;
    while from < xml.len() {
        let rest = &xml[from..];
        let Some((at, open, close, marker)) = KINDS.iter().filter_map(|(o, c, m)| rest.find(o).map(|at| (at, *o, *c, *m))).min_by_key(|(at, ..)| *at) else { break };
        let body = &rest[at + open.len()..];
        match body.find(close) {
            Some(end) => {
                out.push((marker, &body[..end]));
                from += at + open.len() + end + close.len();
            }
            // Not a block: the search goes on one character later, as the pattern does.
            None => from += at + 1,
        }
    }
    out
}

/// Kotlin `S3Client.versions`, one page: a version without a `<Key>` is passed over; one whose time cannot be read is taken
/// as written now (`i64::MAX`), so nothing of its id is erased; the id is kept as listed, `null` included.
pub fn parse_versions(xml: &[u8]) -> VersionsPage {
    let xml = text(xml);
    let versions = version_blocks(&xml)
        .into_iter()
        .filter_map(|(marker, b)| {
            let key = tag(b, "Key")?;
            let version = ObjectVersion { id: tag(b, "VersionId").map(unescape), modified_ms: tag(b, "LastModified").and_then(iso_ms).unwrap_or(i64::MAX), marker, latest: tag(b, "IsLatest") == Some("true") };
            Some((unescape(key), version))
        })
        .collect();
    let truncated = truncated(&xml);
    let next_key = if truncated { tag(&xml, "NextKeyMarker").map(unescape) } else { None };
    let next_id = if truncated { tag(&xml, "NextVersionIdMarker").map(unescape) } else { None };
    VersionsPage { versions, truncated, next_key, next_id }
}

pub fn parse_parts(xml: &[u8]) -> Result<PartsPage, CloudError> {
    let xml = text(xml);
    let parts = blocks(&xml, "Part")
        .into_iter()
        .filter_map(|b| {
            let n = tag(b, "PartNumber")?.parse().ok()?;
            Some((n, unescape(tag(b, "ETag").unwrap_or("")), tag(b, "Size").and_then(|s| s.parse().ok()).unwrap_or(0)))
        })
        .collect();
    let next_marker = if truncated(&xml) { tag(&xml, "NextPartNumberMarker").and_then(|m| m.parse().ok()) } else { None };
    Ok(PartsPage { parts, next_marker })
}

/// What an upload with no id to name it by is answered with: an empty id is none (nothing is sent with `uploadId=`).
pub const NO_UPLOAD_ID: CloudError = CloudError::BadAnswer("no upload id");

pub fn parse_upload_id(xml: &[u8]) -> Result<String, CloudError> {
    tag(&text(xml), "UploadId").filter(|id| !id.is_empty()).map(str::to_owned).ok_or(NO_UPLOAD_ID)
}

/// Kotlin `S3Client.instantMs`: the text without the whitespace around it (what Kotlin's `trim` takes off), read as
/// `instant_ms` reads it.
pub fn iso_ms(s: &str) -> Option<i64> {
    instant_ms(s.trim_matches(|c: char| (c.is_whitespace() && c != '\u{85}') || ('\u{1c}'..='\u{1f}').contains(&c)))
}

/// `2023-11-14T22:13:20.000Z` as Unix ms, accepted and refused as Kotlin's `Instant.parse(..).toEpochMilli()` does: a date
/// that exists (no 30th of February), `24:00:00` with nothing after it is the next day's start, `23:59:60` is read as
/// `23:59:59`, up to 9 digits of a fraction, `t` and `z` in either case, a year of 4 digits or a signed longer one. Two
/// things are kept narrower, both on the side of "cannot be read": an offset (`+01:00`) is refused, as the Android runtimes
/// before the JDK 12 reader refuse it, and a time outside what 64 bits of ms hold is refused where Kotlin throws.
pub fn instant_ms(s: &str) -> Option<i64> {
    if !s.is_ascii() {
        return None;
    }
    let s = s.strip_suffix(['Z', 'z'])?;
    let (date, time) = s.split_at(s.find(['T', 't'])?);
    let (year, md) = date.split_at(date.len().checked_sub(6)?);
    let (hms, frac) = time[1..].split_once('.').unwrap_or((&time[1..], ""));
    let (md, hms) = (md.as_bytes(), hms.as_bytes());
    if md[0] != b'-' || md[3] != b'-' || hms.len() != 8 || hms[2] != b':' || hms[5] != b':' || frac.len() > 9 || !frac.bytes().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let two = |v: &[u8]| v.iter().all(u8::is_ascii_digit).then(|| i64::from(v[0] - b'0') * 10 + i64::from(v[1] - b'0'));
    let (y, mo, da, mut h, mi, mut sec) = (year_of(year)?, two(&md[1..3])?, two(&md[4..6])?, two(&hms[0..2])?, two(&hms[3..5])?, two(&hms[6..8])?);
    if !(1..=12).contains(&mo) || da < 1 || da > days_in(y, mo as u32) {
        return None;
    }
    let mut days = days_from_civil(y, mo as u32, da as u32);
    if h == 24 && mi == 0 && sec == 0 && frac.bytes().all(|c| c == b'0') {
        (h, days) = (0, days + 1);
    } else if h == 23 && mi == 59 && sec == 60 {
        sec = 59;
    }
    if h > 23 || mi > 59 || sec > 59 {
        return None;
    }
    let ms = if frac.is_empty() { 0 } else { format!("{frac:0<3}")[..3].parse::<i128>().ok()? };
    i64::try_from((i128::from(days) * 86_400 + i128::from(h * 3600 + mi * 60 + sec)) * 1000 + ms).ok()
}

/// The year of an ISO date as java.time reads it: 4 digits, or `-` and 4 to 10 digits (never minus zero), or `+` and 5 to
/// 10 digits (a `+` before 4 digits is refused).
fn year_of(text: &str) -> Option<i64> {
    let (sign, digits) = match text.as_bytes().first()? {
        b'-' => (-1, &text[1..]),
        b'+' => (1, &text[1..]),
        _ => (0, text),
    };
    let wide = match sign {
        0 => 4..=4,
        1 => 5..=10,
        _ => 4..=10,
    };
    if !wide.contains(&digits.len()) || !digits.bytes().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let year: i64 = digits.parse().ok()?;
    match sign {
        -1 if year == 0 => None,
        -1 => Some(-year),
        _ => Some(year),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_page_gives_its_keys_decoded_and_its_token_only_when_truncated() {
        let xml = b"<ListBucketResult><IsTruncated>true</IsTruncated><NextContinuationToken>a&amp;b</NextContinuationToken><Contents><Key>o/a&amp;b&lt;c&gt;</Key><Size>3</Size></Contents><Contents><Key>o/z</Key><Size>x</Size></Contents><Contents><Size>9</Size></Contents></ListBucketResult>";
        let page = parse_list(xml).unwrap();
        assert_eq!(page.keys, vec![Listed { key: "o/a&b<c>".to_owned(), size: 3, modified_ms: None }, Listed { key: "o/z".to_owned(), size: 0, modified_ms: None }]);
        assert_eq!((page.next.as_deref(), page.unfinished), (Some("a&b"), false));
        let done = parse_list(b"<ListBucketResult><IsTruncated>false</IsTruncated><NextContinuationToken>t</NextContinuationToken></ListBucketResult>").unwrap();
        assert_eq!((done.truncated, done.next, done.unfinished), (false, None, false));
        let cut = parse_list(b"<ListBucketResult><IsTruncated>true</IsTruncated><Contents><Key>o/a</Key><LastModified> 2023-11-14T22:13:20.456Z </LastModified></Contents><Contents><Key>o/b</Key><LastModified>lately</LastModified></Contents></ListBucketResult>").unwrap();
        assert_eq!((cut.keys.len(), cut.next, cut.unfinished), (2, None, true), "more follow and nothing to ask for them with");
        let empty = parse_list(b"<ListBucketResult><IsTruncated>true</IsTruncated><NextContinuationToken></NextContinuationToken><Contents><Key>a</Key><Size>1</Size></Contents></ListBucketResult>").unwrap();
        assert_eq!((empty.next, empty.unfinished), (None, true), "an empty token is none");
        assert_eq!((cut.keys[0].modified_ms, cut.keys[1].modified_ms), (Some(1_700_000_000_456), None));
        assert_eq!(parse_list(b"<ListBucketResult></ListBucketResult>").unwrap().keys, vec![]);
    }

    #[test]
    fn uploads_parts_and_an_upload_id_are_read() {
        let u = parse_uploads(b"<R><IsTruncated>true</IsTruncated><NextKeyMarker>o/b</NextKeyMarker><NextUploadIdMarker>9</NextUploadIdMarker><Upload><Key>o/a</Key><UploadId>u1</UploadId><Initiated>2023-11-14T22:13:20.000Z</Initiated></Upload><Upload><Key>o/b</Key><UploadId>u2</UploadId><Initiated>soon</Initiated></Upload><Upload><Key>o/c</Key></Upload></R>").unwrap();
        assert_eq!(u.uploads.len(), 2);
        assert_eq!((u.uploads[0].initiated_ms, u.uploads[1].initiated_ms), (1_700_000_000_000, 0));
        assert_eq!((u.next_key.as_deref(), u.next_id.as_deref()), (Some("o/b"), Some("9")));
        let p = parse_parts(b"<R><Part><PartNumber>2</PartNumber><ETag>&quot;ab&quot;</ETag><Size>80</Size></Part><Part><ETag>x</ETag></Part></R>").unwrap();
        assert_eq!(p.parts, vec![(2, "\"ab\"".to_owned(), 80)]);
        assert_eq!(p.next_marker, None);
        assert_eq!(parse_upload_id(b"<InitiateMultipartUploadResult><UploadId>u-1</UploadId></InitiateMultipartUploadResult>").unwrap(), "u-1");
        assert_eq!(parse_upload_id(b"<InitiateMultipartUploadResult/>"), Err(CloudError::BadAnswer("no upload id")));
        assert_eq!(parse_upload_id(b"<InitiateMultipartUploadResult><UploadId></UploadId></InitiateMultipartUploadResult>"), Err(CloudError::BadAnswer("no upload id")), "an empty id is none");
        let unnamed = parse_uploads(b"<R><Upload><Key>o/a</Key><UploadId></UploadId><Initiated>2023-11-14T22:13:20.000Z</Initiated></Upload><Upload><Key>o/b</Key><UploadId>u2</UploadId></Upload></R>").unwrap();
        assert_eq!(unnamed.uploads.iter().map(|u| (u.key.as_str(), u.upload_id.as_str())).collect::<Vec<_>>(), vec![("o/b", "u2")], "an upload with an empty id is passed over");
    }

    #[test]
    fn a_page_of_versions_gives_versions_and_markers_in_the_order_of_the_text() {
        let xml = b"<ListVersionsResult><IsTruncated>true</IsTruncated><NextKeyMarker>o/b&amp;c</NextKeyMarker><NextVersionIdMarker>v&lt;9</NextVersionIdMarker>\
            <DeleteMarker><Key>o/a</Key><VersionId>m1</VersionId><IsLatest>true</IsLatest><LastModified>2023-11-14T22:13:20.000Z</LastModified></DeleteMarker>\
            <Version><Key>o/a</Key><VersionId>null</VersionId><IsLatest>false</IsLatest><LastModified>2023-11-14T22:13:19Z</LastModified></Version>\
            <Version><Key>o/b&amp;c</Key><VersionId>v&amp;1</VersionId><LastModified>lately</LastModified></Version>\
            <Version><VersionId>no key</VersionId></Version><Version><Key>o/d</Key></Version></ListVersionsResult>";
        let p = parse_versions(xml);
        let v = |id: Option<&str>, modified_ms: i64, marker: bool, latest: bool| ObjectVersion { id: id.map(str::to_owned), modified_ms, marker, latest };
        assert_eq!(
            p.versions,
            vec![
                ("o/a".to_owned(), v(Some("m1"), 1_700_000_000_000, true, true)),
                ("o/a".to_owned(), v(Some("null"), 1_699_999_999_000, false, false)),
                ("o/b&c".to_owned(), v(Some("v&1"), i64::MAX, false, false)),
                ("o/d".to_owned(), v(None, i64::MAX, false, false)),
            ],
            "a time that cannot be read is taken as written now; the id is kept as listed"
        );
        assert_eq!((p.truncated, p.next_key.as_deref(), p.next_id.as_deref()), (true, Some("o/b&c"), Some("v<9")));
        let done = parse_versions(b"<ListVersionsResult><IsTruncated>false</IsTruncated><NextKeyMarker>k</NextKeyMarker></ListVersionsResult>");
        assert_eq!((done.versions.len(), done.truncated, done.next_key, done.next_id), (0, false, None, None));
        // An opening with no closing of its own kind is no block, and what follows it is still read.
        let torn = parse_versions(b"<Version><Key>o/x</Key></DeleteMarker><DeleteMarker><Key>o/y</Key></DeleteMarker><Version><Key>o/z</Key>");
        assert_eq!(torn.versions.iter().map(|(k, v)| (k.as_str(), v.marker)).collect::<Vec<_>>(), vec![("o/y", true)]);
    }

    #[test]
    fn an_iso_time_reads_with_or_without_its_fraction() {
        assert_eq!(iso_ms("2023-11-14T22:13:20Z"), Some(1_700_000_000_000));
        assert_eq!(iso_ms("2023-11-14T22:13:20.5Z"), Some(1_700_000_000_500));
        assert_eq!(iso_ms("1970-01-01T00:00:00.000Z"), Some(0));
        for bad in ["", "2023-11-14", "2023-11-14T22:13:20", "2023-13-14T22:13:20Z", "2023-11-14T22:13:20.x Z"] {
            assert_eq!(iso_ms(bad), None, "{bad}");
        }
    }

    /// Every pair below is what `Instant.parse(text).toEpochMilli()` answered on the JVM the Kotlin tests run on (`None`: it
    /// threw `DateTimeParseException`).
    fn same_as_kotlin(pairs: &[(&str, Option<i64>)]) {
        for (text, ms) in pairs {
            assert_eq!(instant_ms(text), *ms, "{text}");
            assert_eq!(iso_ms(&format!(" {text}\n")), *ms, "{text}, trimmed");
        }
    }

    #[test]
    fn a_day_the_month_does_not_have_is_not_read() {
        same_as_kotlin(&[
            ("2023-02-30T00:00:00Z", None),
            ("2023-02-29T00:00:00Z", None),
            ("2024-02-29T00:00:00Z", Some(1_709_164_800_000)),
            ("2000-02-29T00:00:00Z", Some(951_782_400_000)),
            ("2100-02-29T00:00:00Z", None),
            ("2023-04-31T00:00:00Z", None),
            ("2023-06-31T00:00:00Z", None),
            ("2023-09-31T00:00:00Z", None),
            ("2023-11-31T00:00:00Z", None),
            ("2023-01-32T00:00:00Z", None),
            ("2023-01-00T00:00:00Z", None),
            ("2023-00-10T00:00:00Z", None),
            ("2023-13-10T00:00:00Z", None),
            ("2023-01-31T00:00:00Z", Some(1_675_123_200_000)),
            ("2023-04-30T00:00:00Z", Some(1_682_812_800_000)),
            ("1900-03-01T00:00:00Z", Some(-2_203_891_200_000)),
        ]);
    }

    #[test]
    fn the_end_of_a_day_and_a_leap_second_are_read_and_no_other_hour_24_or_second_60() {
        same_as_kotlin(&[
            ("2023-11-14T24:00:00Z", Some(1_700_006_400_000)),
            ("2023-11-14T24:00:00.000Z", Some(1_700_006_400_000)),
            ("2023-12-31T24:00:00Z", Some(1_704_067_200_000)),
            ("2023-02-28T24:00:00Z", Some(1_677_628_800_000)),
            ("2023-02-29T24:00:00Z", None),
            ("2023-11-14T24:00:00.001Z", None),
            ("2023-11-14T24:00:01Z", None),
            ("2023-11-14T24:01:00Z", None),
            ("2023-11-14T25:00:00Z", None),
            ("2023-11-14T22:60:00Z", None),
            ("2023-11-14T22:13:60Z", None),
            ("2023-11-14T23:59:60Z", Some(1_700_006_399_000)),
            ("2023-11-14T23:59:60.5Z", Some(1_700_006_399_500)),
            ("2016-12-31T23:59:60Z", Some(1_483_228_799_000)),
            ("2023-11-14T23:59:61Z", None),
        ]);
    }

    #[test]
    fn a_fraction_has_up_to_nine_digits_and_the_letters_either_case() {
        same_as_kotlin(&[
            ("2023-11-14T22:13:20.Z", Some(1_700_000_000_000)),
            ("2023-11-14T22:13:20.1Z", Some(1_700_000_000_100)),
            ("2023-11-14T22:13:20.9999Z", Some(1_700_000_000_999)),
            ("2023-11-14T22:13:20.123456789Z", Some(1_700_000_000_123)),
            ("2023-11-14T22:13:20.1234567891Z", None),
            ("2023-11-14T22:13:20,5Z", None),
            ("2023-11-14T22:13:20.-5Z", None),
            ("2023-11-14T22:13:20.+5Z", None),
            ("2023-11-14T22:13:20.\u{665}Z", None),
            ("1969-12-31T23:59:59.5Z", Some(-500)),
            ("1969-12-31T23:59:59.9999Z", Some(-1)),
            ("2023-11-14t22:13:20z", Some(1_700_000_000_000)),
            ("2023-11-14T22:13Z", None),
            ("2023-11-14 22:13:20Z", None),
            ("20231114T221320Z", None),
            ("2023-11-14T22:13:20ZZ", None),
            ("2023-11-14T22:13:20 Z", None),
            ("2023-11-14T22:13:2xZ", None),
            ("2023-1-01T00:00:00Z", None),
            ("2023-01-01T0:00:00Z", None),
            ("2023-01-01T00:0:00Z", None),
            ("2023-01-01T00:00:0Z", None),
            ("2023-11-14T+2:13:20Z", None),
            ("2023-11-14T-2:13:20Z", None),
            ("2023-11-14T22:13:+0Z", None),
            ("2023-+1-14T22:13:20Z", None),
            ("2023--1-14T22:13:20Z", None),
            ("\u{ff12}\u{ff10}\u{ff12}\u{ff13}-11-14T22:13:20Z", None),
            ("Z", None),
        ]);
    }

    #[test]
    fn a_year_has_four_digits_or_a_sign_and_more() {
        same_as_kotlin(&[
            ("0000-01-01T00:00:00Z", Some(-62_167_219_200_000)),
            ("-0001-01-01T00:00:00Z", Some(-62_198_755_200_000)),
            ("-2023-11-14T22:13:20Z", Some(-125_979_414_400_000)),
            ("-10000-01-01T00:00:00Z", Some(-377_736_739_200_000)),
            ("+10000-01-01T00:00:00Z", Some(253_402_300_800_000)),
            ("+12345-01-01T00:00:00Z", Some(327_403_382_400_000)),
            ("+012345-01-01T00:00:00Z", Some(327_403_382_400_000)),
            ("-0000-01-01T00:00:00Z", None),
            ("+2023-11-14T22:13:20Z", None),
            ("+9999-01-01T00:00:00Z", None),
            ("12345-01-01T00:00:00Z", None),
            ("999-01-01T00:00:00Z", None),
            ("+99999999999-01-01T00:00:00Z", None),
            ("+1000000001-01-01T00:00:00Z", None),
            ("-1000000001-12-31T23:59:59Z", None),
            ("+292278994-08-17T07:12:55.807Z", Some(i64::MAX)),
            ("-292275055-05-16T16:47:04.192Z", Some(i64::MIN)),
        ]);
        // Kotlin reads these and then throws on the way to ms (an `ArithmeticException` nothing catches): here they cannot be read.
        for past_64_bits in ["+292278994-08-17T07:12:55.808Z", "-292275055-05-16T16:47:04.191Z", "+999999999-12-31T23:59:59Z", "+1000000000-01-01T00:00:00Z", "-1000000000-01-01T00:00:00Z"] {
            assert_eq!(instant_ms(past_64_bits), None, "{past_64_bits}");
        }
    }

    #[test]
    fn an_offset_is_not_read() {
        // The JVM of the Kotlin tests reads these; the Android runtimes whose reader takes `Z` alone do not. Not read is the
        // answer that erases nothing (a version is taken as written now).
        for offset in ["2023-11-14T22:13:20+00:00", "2023-11-14T22:13:20+01:00", "2023-11-14T22:13:20-05:30", "2023-11-14T22:13:20+01:00:30", "2023-11-14T24:00:00+01:00"] {
            assert_eq!(instant_ms(offset), None, "{offset}");
        }
        // What no runtime reads.
        for bad in ["2023-11-14T22:13:20+0100", "2023-11-14T22:13:20+01", "2023-11-14T22:13:20+19:00", "2023-11-14T22:13:20Z+01:00", "2023-11-14T22:13:20+", "2023-11-14T22:13:20"] {
            assert_eq!(instant_ms(bad), None, "{bad}");
        }
    }

    #[test]
    fn the_whitespace_around_a_time_is_what_kotlins_trim_takes_off() {
        let at = "2023-11-14T22:13:20Z";
        // Every character Kotlin's `Char.isWhitespace` says yes to, below U+10000.
        let kotlin: Vec<u32> = [0x9..=0xd, 0x1c..=0x20, 0xa0..=0xa0, 0x1680..=0x1680, 0x2000..=0x200a, 0x2028..=0x2029, 0x202f..=0x202f, 0x205f..=0x205f, 0x3000..=0x3000].into_iter().flatten().collect();
        assert_eq!(kotlin.len(), 28);
        for c in (0..0x1_0000u32).filter_map(char::from_u32) {
            let read = if kotlin.contains(&(c as u32)) { Some(1_700_000_000_000) } else { None };
            // A `-` before it is a year before year 1, a time like any other.
            assert_eq!(iso_ms(&format!("{c}{at}")), if c == '-' { Some(-125_979_414_400_000) } else { read }, "U+{:04x} before", c as u32);
            assert_eq!(iso_ms(&format!("{at}{c}")), read, "U+{:04x} after", c as u32);
        }
        assert_eq!(instant_ms(&format!(" {at}")), None, "the reader itself takes nothing off");
        assert_eq!(iso_ms("2023-11-14T 22:13:20Z"), None, "only around");
    }

    #[test]
    fn a_time_that_cannot_be_read_is_now_for_a_version_none_for_an_object_and_zero_for_an_upload() {
        for bad in ["2023-02-30T00:00:00Z", "2023-02-29T12:00:00.000Z", "2023-04-31T00:00:00Z", "2100-02-29T00:00:00Z", "2023-11-14T24:00:01Z", "2023-11-14T22:13:60Z", "2023-11-14T22:13:20+01:00"] {
            let versions = parse_versions(format!("<R><Version><Key>o/a</Key><VersionId>v1</VersionId><LastModified>{bad}</LastModified></Version><DeleteMarker><Key>o/a</Key><VersionId>v2</VersionId><LastModified> {bad} </LastModified></DeleteMarker></R>").as_bytes());
            assert_eq!(versions.versions.iter().map(|(_, v)| v.modified_ms).collect::<Vec<_>>(), vec![i64::MAX, i64::MAX], "{bad}: a version is taken as written now");
            let listed = parse_list(format!("<R><Contents><Key>i/s</Key><Size>1</Size><LastModified>{bad}</LastModified></Contents></R>").as_bytes()).unwrap();
            assert_eq!(listed.keys[0].modified_ms, None, "{bad}: an object has no time");
            let uploads = parse_uploads(format!("<R><Upload><Key>o/a</Key><UploadId>u1</UploadId><Initiated>{bad}</Initiated></Upload></R>").as_bytes()).unwrap();
            assert_eq!(uploads.uploads[0].initiated_ms, 0, "{bad}: an upload is never old enough");
        }
        let day = parse_versions(b"<R><Version><Key>o/a</Key><LastModified>2024-02-29T00:00:00Z</LastModified></Version></R>");
        assert_eq!(day.versions[0].1.modified_ms, 1_709_164_800_000);
        // Kotlin reads an upload's time as it came: with a space around it, it cannot be read.
        let spaced = parse_uploads(b"<R><Upload><Key>o/a</Key><UploadId>u1</UploadId><Initiated> 2023-11-14T22:13:20.000Z </Initiated></Upload></R>").unwrap();
        assert_eq!(spaced.uploads[0].initiated_ms, 0);
    }
}
