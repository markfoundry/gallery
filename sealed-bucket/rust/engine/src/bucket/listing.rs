//! The XML answers S3 gives (ListObjectsV2, ListObjectVersions, ListMultipartUploads, ListParts, InitiateMultipartUpload): the few elements the
//! engine uses, read the way Kotlin's `S3Client` reads them (the first `<Tag>...</Tag>`, entities decoded, a missing number 0).
//! Keys come back as the bucket wrote them, folder prefix included: the client takes it off.

use crate::bucket::client::{Listed, OpenUpload};
use crate::bucket::erase::ObjectVersion;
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
    let next = if truncated { tag(&xml, "NextContinuationToken").map(unescape) } else { None };
    let unfinished = truncated && next.is_none();
    Ok(ListPage { keys, truncated, next, unfinished })
}

pub fn parse_uploads(xml: &[u8]) -> Result<UploadsPage, CloudError> {
    let xml = text(xml);
    let uploads = blocks(&xml, "Upload")
        .into_iter()
        .filter_map(|b| {
            let key = tag(b, "Key")?;
            let id = tag(b, "UploadId")?;
            Some(OpenUpload { key: unescape(key), upload_id: id.to_owned(), initiated_ms: tag(b, "Initiated").and_then(iso_ms).unwrap_or(0) })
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

pub fn parse_upload_id(xml: &[u8]) -> Result<String, CloudError> {
    tag(&text(xml), "UploadId").map(str::to_owned).ok_or(CloudError::BadAnswer("no upload id"))
}

/// `2023-11-14T22:13:20.000Z` (Kotlin `Instant.parse`, UTC only) as Unix ms.
pub fn iso_ms(s: &str) -> Option<i64> {
    let s = s.trim().strip_suffix('Z')?;
    let (date, time) = s.split_once('T')?;
    let d: Vec<&str> = date.split('-').collect();
    let [y, m, d] = d.as_slice() else { return None };
    let (hms, frac) = time.split_once('.').unwrap_or((time, ""));
    let t: Vec<&str> = hms.split(':').collect();
    let [h, mi, sec] = t.as_slice() else { return None };
    let num = |v: &str, n: usize| (v.len() == n && v.bytes().all(|c| c.is_ascii_digit())).then(|| v.parse::<i64>().ok()).flatten();
    let (y, mo, da, h, mi, sec) = (num(y, 4)?, num(m, 2)?, num(d, 2)?, num(h, 2)?, num(mi, 2)?, num(sec, 2)?);
    if !(1..=12).contains(&mo) || !(1..=31).contains(&da) || h > 23 || mi > 59 || sec > 59 || frac.len() > 9 || !frac.bytes().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let ms = if frac.is_empty() { 0 } else { format!("{frac:0<3}")[..3].parse::<i64>().ok()? };
    Some((days_from_civil(y, mo as u32, da as u32) * 86_400 + h * 3600 + mi * 60 + sec) * 1000 + ms)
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
}
