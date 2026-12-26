import XCTest
@testable import ShopYoo

final class ReportFfiHardTests: XCTestCase {
    func testReportFfiProbeSurvivesABurstOfFiftyThousandCalls() throws {
        let iterations = 50_000
        let started = Date()
        for index in 0..<iterations {
            let zone = index % 2 == 0 ? "Asia/Makassar" : "Asia/Jakarta"
            let result = try reportFfiProbe(zoneId: zone)
            XCTAssertEqual(result, "Rust report-engine OK: \(zone)")
        }
        let elapsed = Date().timeIntervalSince(started)
        print(
            "SHOPYOO_HARD_IOS rust_ffi iterations=\(iterations) " +
                "elapsed_ms=\(Int(elapsed * 1000))"
        )
        XCTAssertLessThan(elapsed, 60.0, "FFI stress run took \(elapsed) seconds")
    }

    func testReportFfiProbeRejectsAnUnknownZone() {
        XCTAssertThrowsError(try reportFfiProbe(zoneId: "Mars/Olympus"))
    }
}
