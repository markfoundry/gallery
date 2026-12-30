import XCTest
@testable import GalleryCore

/// The bucket clock (docs/CLOUD_DELETE.md section 2.1): the latest response's `Date` plus the time since on a clock that counts through sleep, never the phone's.
final class BucketClockTests: XCTestCase {
    private var elapsed: Int64 = 50_000

    func testItIsTheLatestDatePlusTheTimeSinceAndASleepStillCounts() {
        let c = BucketClock { [unowned self] in elapsed }
        XCTAssertNil(c.nowMs, "no valid Date seen: nothing may be written by it")
        c.saw(date: "Tue, 29 Dec 2026 10:30:00 GMT")
        XCTAssertEqual(c.nowMs, 1_798_540_200_000)
        elapsed += 3_600_000
        XCTAssertEqual(c.nowMs, 1_798_540_200_000 + 3_600_000, "an hour asleep between responses")
        c.saw(date: "Tue, 29 Dec 2026 12:00:00 GMT")
        XCTAssertEqual(c.nowMs, 1_798_545_600_000, "the latest response wins")
        c.saw(date: nil)
        c.saw(date: "Tue, 29 Dez 2026 13:00:00 GMT")
        elapsed += 1000
        XCTAssertEqual(c.nowMs, 1_798_545_601_000, "a response without a valid Date leaves it as it was")
    }

    func testAValidDateIsAnyOfTheThreeHttpDateForms() {
        let at: Int64 = 1_798_540_200_000
        XCTAssertEqual(HTTPDates.httpDate("Tue, 29 Dec 2026 10:30:00 GMT", nowYear: 2026), at)
        XCTAssertEqual(HTTPDates.httpDate("Tuesday, 29-Dec-26 10:30:00 GMT", nowYear: 2026), at)
        XCTAssertEqual(HTTPDates.httpDate("Tue Dec 29 10:30:00 2026", nowYear: 2026), at)
        XCTAssertEqual(HTTPDates.httpDate("Sun Nov  6 08:49:37 1994", nowYear: 2026), 784_111_777_000)
        XCTAssertEqual(HTTPDates.httpDate("Sunday, 06-Nov-94 08:49:37 GMT", nowYear: 2026), 784_111_777_000, "more than 50 years ahead: the century before")
        for bad in ["", "Tue, 29 Dec 2026 10:30:00 UTC", "Tuesday, 29-Dec-2026 10:30:00 GMT", "Tue Dec 29 10:30 2026", "29 Dec 2026", "Tue, 29 Dec 2026 25:30:00 GMT"] {
            XCTAssertNil(HTTPDates.httpDate(bad, nowYear: 2026), bad)
        }
        let c = BucketClock { [unowned self] in elapsed }
        c.saw(date: "Tue Dec 29 10:30:00 2026")
        XCTAssertEqual(c.nowMs, at)
    }

    /// A phone days ahead of the bucket: the client keeps the bucket's time, whatever the phone's clock says.
    func testTheClientKeepsTheBucketsDateFromEveryResponseNotThePhones() throws {
        let phone = FakeClock()
        phone.now = 1_900_000_000_000
        let c = BucketClock { [unowned self] in elapsed }
        let t = CannedTransport { _, n in
            n == 1 ? CannedTransport.error(404, "NoSuchKey", headers: [("Date", "Tue, 29 Dec 2026 10:30:00 GMT")]) : CannedTransport.ok("x", headers: [("Date", "Tue, 29 Dec 2026 10:30:05 GMT")])
        }
        let s3 = S3Client(address: BucketAddress(host: "s3.example.invalid", bucket: "b", prefix: "p/", region: "r"),
                          access: { BucketCredentials(keyId: "k", appKey: ["fake", "value"].joined(separator: "-")) }, transport: t, clock: phone,
                          consent: { true }, stop: StopSignal(), sleep: { _ in }, bucketClock: c)
        XCTAssertNil(try S3Bucket(client: s3).get("repo.json"))
        XCTAssertEqual(c.nowMs, 1_798_540_200_000, "an error answer carries the bucket's Date too")
        _ = try S3Bucket(client: s3).get("repo.json")
        XCTAssertEqual(s3.bucketClock.nowMs, 1_798_540_205_000)
    }

    func testTheRealSourceCountsForward() {
        let a = BucketClock.continuousMs()
        Thread.sleep(forTimeInterval: 0.02)
        XCTAssertGreaterThanOrEqual(BucketClock.continuousMs() - a, 15)
    }
}
