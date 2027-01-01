//! Kotlin `CloudErrors` and `S3Error`: what a bucket or the door said, turned into the `CloudError` the caller acts on. Pure,
//! so every mapping is tested. The bucket's message never leaves this file: only the words that decide a class are read.

use crate::bucket::clock::http_date;
use crate::error::{CloudError, CloudWhy};
use crate::ports::{NetError, Response};

/// A write whose every try came back with an ETag that is not the MD5 of what was sent (`CloudError::BadAnswer`).
pub const CHECKSUM_MISMATCH: &str = "ChecksumMismatch";

/// The S3 code a read past its limit is known by inside the client (`CloudError::TooLarge` outside it).
pub(crate) const TOO_LARGE: &str = "TooLarge";

const KEY_CODES: [&str; 9] = ["InvalidAccessKeyId", "SignatureDoesNotMatch", "AccessDenied", "InvalidToken", "ExpiredToken", "InvalidSecurity", "Unauthorized", "unauthorized", "bad_auth_token"];
const ENDPOINT_CODES: [&str; 5] = ["AuthorizationHeaderMalformed", "PermanentRedirect", "InvalidRegionName", "IllegalLocationConstraintException", "AuthorizationQueryParametersError"];
const FULL_CODES: [&str; 6] = ["QuotaExceeded", "StorageLimitExceeded", "UsageCapExceeded", "cap_exceeded", "InsufficientStorage", "MaxStorageExceeded"];

/// The codes a bucket gives for a request signed with a time too far from its own.
pub(crate) const SKEW_CODES: [&str; 2] = ["RequestTimeTooSkewed", "RequestExpired"];

/// What a bucket said when it did not say 2xx (Kotlin `S3Error`): the status, the S3 code and message, its `Date`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct S3Error {
    pub status: u16,
    pub code: Option<String>,
    /// The `<Message>`: read for the words of a full bucket only, never logged.
    pub detail: String,
    pub server_ms: Option<i64>,
}

impl S3Error {
    pub fn new(status: u16, code: &str) -> S3Error {
        S3Error { status, code: Some(code.to_owned()), detail: String::new(), server_ms: None }
    }

    /// The answer as the bucket gave it: its code and message from the error text, its time from `Date` (an HTTP-date as
    /// Kotlin `BucketClock.httpDate` reads one; `wall_ms`, the phone's time, only places a year of two digits).
    pub fn of(r: &Response, wall_ms: i64) -> S3Error {
        let text = String::from_utf8_lossy(&r.error_body);
        let code = tag(&text, "Code").or_else(|| tag(&text, "code")).map(str::to_owned);
        S3Error { status: r.status, code, detail: tag(&text, "Message").unwrap_or("").to_owned(), server_ms: r.header("Date").and_then(|d| http_date(d, wall_ms)) }
    }

    /// Trying the same request again later can help.
    pub fn retryable(&self) -> bool {
        self.status == 408 || self.status == 429 || ((500..=599).contains(&self.status) && self.status != 501 && self.status != 505)
    }

    fn code_is(&self, c: &str) -> bool {
        self.code.as_deref() == Some(c)
    }
}

/// The text of the first `<name>...</name>` in `xml` (Kotlin `S3Client.tag`), as written (entities not decoded).
pub(crate) fn tag<'a>(xml: &'a str, name: &str) -> Option<&'a str> {
    let open = format!("<{name}>");
    let close = format!("</{name}>");
    let start = xml.find(&open)? + open.len();
    let len = xml[start..].find(&close)?;
    Some(&xml[start..start + len])
}

/// The S3 error code in an error body (`<Code>...</Code>`), if any.
pub fn error_code(error_body: &[u8]) -> Option<String> {
    let text = String::from_utf8_lossy(error_body);
    tag(&text, "Code").or_else(|| tag(&text, "code")).map(str::to_owned)
}

/// What a non-2xx answer means for a call to `key` (None for a bucket-level call).
pub fn of_response(response: &Response, key: Option<&str>, wall_ms: i64) -> CloudError {
    of_s3(&S3Error::of(response, wall_ms), key.is_some())
}

/// Kotlin `CloudErrors.classify` of an `S3Error`, then what the callers weighed it as: a run-ender, a missing object, a call
/// to try later, or a refusal of this one call.
pub fn of_s3(e: &S3Error, keyed: bool) -> CloudError {
    if e.code_is(TOO_LARGE) {
        return CloudError::TooLarge;
    }
    if e.code_is(CHECKSUM_MISMATCH) {
        return CloudError::BadAnswer(CHECKSUM_MISMATCH);
    }
    let code = e.code.as_deref();
    let known = |set: &[&str]| code.is_some_and(|c| set.contains(&c));
    if e.status == 507 || known(&FULL_CODES) || (e.status == 403 && looks_full(&e.detail)) {
        return CloudError::Unavailable(CloudWhy::Full);
    }
    if e.status == 404 && e.code_is("NoSuchBucket") {
        return CloudError::Unavailable(CloudWhy::NoBucket);
    }
    if known(&SKEW_CODES) {
        return CloudError::Unavailable(CloudWhy::Clock);
    }
    if known(&ENDPOINT_CODES) || (300..=399).contains(&e.status) {
        return CloudError::Unavailable(CloudWhy::WrongEndpoint);
    }
    if e.status == 401 || (e.status == 403 && (code.is_none() || known(&KEY_CODES))) {
        return CloudError::Unavailable(CloudWhy::WrongKey);
    }
    if e.retryable() {
        return CloudError::Transient(NetError::HttpStatus { code: e.status });
    }
    if e.status == 404 && !e.code_is("NoSuchUpload") {
        // A HEAD of the bucket has no error text: its 404 is the bucket's.
        return if keyed { CloudError::Missing } else { CloudError::Unavailable(CloudWhy::NoBucket) };
    }
    CloudError::Refused { status: e.status, code: e.code.clone() }
}

fn looks_full(detail: &str) -> bool {
    let d = detail.to_lowercase();
    ["cap exceeded", "usage cap", "quota", "storage limit", "not enough space"].iter().any(|w| d.contains(w))
}

/// What a door's error means (consent, a redirect to another region, a stop, a broken connection).
pub fn of_net(e: &NetError) -> CloudError {
    match e {
        NetError::Stopped => CloudError::Stopped,
        NetError::ConsentRequired => CloudError::Unavailable(CloudWhy::NotAllowed),
        // The secure connection fails on a certificate's dates, which a clock that is days out does: not one to try again.
        NetError::CertificateDates => CloudError::Unavailable(CloudWhy::Clock),
        NetError::HttpStatus { code } if (300..=399).contains(code) => CloudError::Unavailable(CloudWhy::WrongEndpoint),
        NetError::HostNotAllowed | NetError::InsecureUrl | NetError::BadUrl | NetError::BadRequestHeader { .. } | NetError::TooManyRedirects => {
            CloudError::Unavailable(CloudWhy::WrongEndpoint)
        }
        e if e.retryable() => CloudError::Transient(e.clone()),
        NetError::HttpStatus { code } => CloudError::Refused { status: *code, code: None },
        _ => CloudError::BadAnswer("an answer the door could not use"),
    }
}

/// Kotlin `CloudErrors.isTransient`: a failure a server or the network could clear up by itself; it counts toward "this
/// bucket cannot be reached" (with `S3Client::failed_in_a_row`).
pub fn is_transient(e: &CloudError) -> bool {
    matches!(e, CloudError::Transient(_))
}

/// A fixed word for what broke (Kotlin `S3Client.kindOf`), for a log line: never the class or text of a cause.
pub(crate) fn kind_of(e: &NetError) -> &'static str {
    match e {
        NetError::ConsentRequired => "ConsentRequired",
        NetError::BadUrl => "BadUrl",
        NetError::InsecureUrl => "InsecureUrl",
        NetError::HostNotAllowed => "HostNotAllowed",
        NetError::TooManyRedirects => "TooManyRedirects",
        NetError::HttpStatus { .. } => "HttpStatus",
        NetError::BadRequestHeader { .. } => "BadRequestHeader",
        NetError::BadAnswer { .. } => "BadAnswer",
        NetError::Unreachable => "Unreachable",
        NetError::CertificateDates => "CertificateDates",
        NetError::Stopped => "Stopped",
    }
}

/// Days from 1970-01-01 to a civil date (H. Hinnant's algorithm).
pub(crate) fn days_from_civil(y: i64, m: u32, d: u32) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let mp = i64::from((m + 9) % 12);
    let doy = (153 * mp + 2) / 5 + i64::from(d) - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ports::Header;
    use crate::testkit::http_date as written;

    fn s3(status: u16, code: Option<&str>, detail: &str) -> S3Error {
        S3Error { status, code: code.map(str::to_owned), detail: detail.to_owned(), server_ms: None }
    }

    fn why(e: &S3Error) -> Option<CloudWhy> {
        match of_s3(e, true) {
            CloudError::Unavailable(w) => Some(w),
            _ => None,
        }
    }

    #[test]
    fn a_wrong_key_is_a_401_or_a_403_with_a_key_code() {
        assert_eq!(why(&s3(401, None, "")), Some(CloudWhy::WrongKey));
        for c in ["InvalidAccessKeyId", "SignatureDoesNotMatch", "AccessDenied"] {
            assert_eq!(why(&s3(403, Some(c), "")), Some(CloudWhy::WrongKey), "{c}");
        }
        assert_eq!(why(&s3(403, None, "")), Some(CloudWhy::WrongKey));
    }

    #[test]
    fn a_403_of_a_code_that_is_no_key_code_refuses_this_call_only() {
        // The 403 split: a refusal whose code says nothing of the key is the call's, not the run's.
        assert_eq!(of_s3(&s3(403, Some("Forbidden"), "Access Denied"), true), CloudError::Refused { status: 403, code: Some("Forbidden".to_owned()) });
        assert_eq!(of_s3(&s3(403, Some("RequestTimeTooSkewed"), ""), true), CloudError::Unavailable(CloudWhy::Clock));
    }

    #[test]
    fn a_cap_or_quota_is_a_full_bucket_whatever_the_status() {
        assert_eq!(why(&s3(507, Some("InsufficientStorage"), "")), Some(CloudWhy::Full));
        assert_eq!(why(&s3(403, Some("AccessDenied"), "Cannot upload files, storage cap exceeded")), Some(CloudWhy::Full));
        assert_eq!(why(&s3(403, Some("AccessDenied"), "You have exceeded your quota")), Some(CloudWhy::Full));
        assert_eq!(why(&s3(403, Some("cap_exceeded"), "")), Some(CloudWhy::Full));
        assert_eq!(why(&s3(400, Some("QuotaExceeded"), "")), Some(CloudWhy::Full));
        assert_eq!(why(&s3(403, Some("AccessDenied"), "Access Denied")), Some(CloudWhy::WrongKey));
    }

    #[test]
    fn a_missing_bucket_is_not_a_missing_object() {
        assert_eq!(why(&s3(404, Some("NoSuchBucket"), "")), Some(CloudWhy::NoBucket));
        assert_eq!(of_s3(&s3(404, Some("NoSuchKey"), ""), true), CloudError::Missing);
        assert_eq!(of_s3(&s3(404, None, ""), true), CloudError::Missing);
        assert_eq!(of_s3(&s3(404, None, ""), false), CloudError::Unavailable(CloudWhy::NoBucket), "a HEAD of the bucket");
        assert_eq!(of_s3(&s3(404, Some("NoSuchUpload"), ""), true), CloudError::Refused { status: 404, code: Some("NoSuchUpload".to_owned()) });
    }

    #[test]
    fn a_redirect_or_a_region_problem_is_a_wrong_endpoint() {
        assert_eq!(of_net(&NetError::HttpStatus { code: 307 }), CloudError::Unavailable(CloudWhy::WrongEndpoint));
        assert_eq!(of_net(&NetError::HttpStatus { code: 301 }), CloudError::Unavailable(CloudWhy::WrongEndpoint));
        assert_eq!(why(&s3(400, Some("AuthorizationHeaderMalformed"), "")), Some(CloudWhy::WrongEndpoint));
        assert_eq!(why(&s3(301, Some("PermanentRedirect"), "")), Some(CloudWhy::WrongEndpoint));
        for e in [NetError::HostNotAllowed, NetError::InsecureUrl, NetError::BadUrl] {
            assert_eq!(of_net(&e), CloudError::Unavailable(CloudWhy::WrongEndpoint), "{e:?}");
        }
    }

    #[test]
    fn no_consent_is_not_allowed_and_a_stop_is_a_stop() {
        assert_eq!(of_net(&NetError::ConsentRequired), CloudError::Unavailable(CloudWhy::NotAllowed));
        assert_eq!(of_net(&NetError::Stopped), CloudError::Stopped);
    }

    #[test]
    fn a_failure_of_one_call_stays_the_calls() {
        assert_eq!(of_s3(&s3(400, Some("InvalidArgument"), ""), true), CloudError::Refused { status: 400, code: Some("InvalidArgument".to_owned()) });
        assert_eq!(of_s3(&s3(500, Some("InternalError"), ""), true), CloudError::Transient(NetError::HttpStatus { code: 500 }));
        assert_eq!(of_s3(&s3(503, Some("SlowDown"), ""), true), CloudError::Transient(NetError::HttpStatus { code: 503 }));
        assert_eq!(of_net(&NetError::HttpStatus { code: 404 }), CloudError::Refused { status: 404, code: None });
    }

    #[test]
    fn only_what_can_clear_up_counts_toward_unreachable() {
        let t = |e: S3Error| is_transient(&of_s3(&e, true));
        assert!(is_transient(&of_net(&NetError::Unreachable)));
        assert!(t(s3(503, Some("SlowDown"), "")));
        assert!(t(s3(500, None, "")));
        assert!(t(s3(429, None, "")));
        assert!(!t(s3(403, Some("AccessDenied"), "")));
        assert!(!t(s3(404, None, "")));
        assert!(!t(s3(501, None, "")));
        assert!(!t(s3(505, None, "")));
    }

    #[test]
    fn a_certificate_that_fails_on_its_dates_is_the_clock_and_is_not_tried_again() {
        assert!(!NetError::CertificateDates.retryable());
        assert_eq!(of_net(&NetError::CertificateDates), CloudError::Unavailable(CloudWhy::Clock));
        assert!(!is_transient(&of_net(&NetError::CertificateDates)));
    }

    #[test]
    fn the_code_is_read_from_the_error_text_and_the_message_never_leaves() {
        let r = Response { status: 403, error_body: b"<Error><Code>AccessDenied</Code><Message>the secret is hunter2</Message></Error>".to_vec(), ..Response::default() };
        assert_eq!(error_code(&r.error_body).as_deref(), Some("AccessDenied"));
        let e = of_response(&r, Some("o/x"), 0);
        assert_eq!(e, CloudError::Unavailable(CloudWhy::WrongKey));
        assert!(!format!("{e:?}").contains("hunter2"));
        assert_eq!(error_code(b"<error><code>bad_auth_token</code></error>").as_deref(), Some("bad_auth_token"));
    }

    #[test]
    fn an_errors_date_is_read_as_kotlin_reads_an_http_date() {
        let dated = |date: &str| S3Error::of(&Response { status: 403, headers: vec![Header::new("Date", date)], ..Response::default() }, 1_798_761_600_000).server_ms;
        for ms in [0, 1_700_000_000_000, 951_782_400_000, 4_102_444_799_000] {
            assert_eq!(dated(&written(ms)), Some(ms), "{}", written(ms));
        }
        assert_eq!(dated("Tue, 3 Jun 2008 11:05:30 GMT"), Some(1_212_491_130_000));
        assert_eq!(dated("Tuesday, 03-Jun-08 11:05:30 GMT"), Some(1_212_491_130_000));
        assert_eq!(dated("Tue Jun  3 11:05:30 2008"), Some(1_212_491_130_000));
        // What `DateTimeFormatter.RFC_1123_DATE_TIME` took and an HTTP-date is not: no day name, an offset, no seconds.
        for bad in ["", "yesterday", "3 Jun 2008 11:05:30 +0100", "Tue, 3 Jun 2008 11:05:30 +0000", "Tue, 3 Jun 2008 11:05 GMT", "Tue, 3 Foo 2008 11:05:30 GMT", "Tue, 32 Jun 2008 11:05:30 GMT"] {
            assert_eq!(dated(bad), None, "{bad}");
        }
        assert_eq!(S3Error::of(&Response { status: 403, ..Response::default() }, 0).server_ms, None);
    }
}
