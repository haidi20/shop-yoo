import CryptoKit
import SQLite3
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

    func testReportDbSummaryReadsRoomSchemaDatabaseInWalMode() throws {
        let start = Int64(1_797_600_000_000)
        let fixture = try ReportDbFixture(startMillis: start)
        defer { fixture.remove() }

        try fixture.insertOrder(id: 1, createdAt: start + 1_000, total: 15_000, qty: 1)
        try fixture.insertOrder(id: 2, createdAt: start + 2_000, total: 30_000, qty: 2)
        try fixture.insertOrder(id: 3, createdAt: start - 86_400_000, total: 99_000, qty: 1)

        let summary = try reportDbSummary(
            dbPath: fixture.path,
            startMillis: start,
            endMillis: start + 86_400_000,
            zoneId: "Asia/Makassar"
        )

        XCTAssertEqual(summary.orderCount, 2)
        XCTAssertEqual(summary.revenue, 45_000)
        XCTAssertEqual(summary.scannedOrders, 2)
        XCTAssertEqual(try fixture.journalMode(), "wal")
        XCTAssertTrue(FileManager.default.fileExists(atPath: fixture.path + "-wal"))
    }

    func testReportDbSummaryReadsFutureDatedOrderWithoutCapping() throws {
        let start = Int64(1_893_456_000_000)
        let fixture = try ReportDbFixture(startMillis: start)
        defer { fixture.remove() }

        try fixture.insertOrder(id: 1, createdAt: start + 3_600_000, total: 72_000, qty: 3)

        let summary = try reportDbSummary(
            dbPath: fixture.path,
            startMillis: start,
            endMillis: start + 86_400_000,
            zoneId: "Asia/Makassar"
        )

        XCTAssertEqual(summary.orderCount, 1)
        XCTAssertEqual(summary.revenue, 72_000)
        XCTAssertEqual(summary.scannedOrders, 1)
    }

    func testReportDbSummaryMapsDatabaseErrors() throws {
        let missing = FileManager.default.temporaryDirectory
            .appendingPathComponent("shop-yoo-missing-\(UUID().uuidString).db")
            .path
        XCTAssertThrowsError(
            try reportDbSummary(
                dbPath: missing,
                startMillis: 0,
                endMillis: 86_400_000,
                zoneId: "Asia/Makassar"
            )
        ) { error in
            XCTAssertEqual(error as? ReportFfiError, .DatabaseUnavailable)
        }

        let fixture = try ReportDbFixture(startMillis: 1_797_600_000_000)
        defer { fixture.remove() }
        XCTAssertThrowsError(
            try reportDbSummary(
                dbPath: fixture.path,
                startMillis: 0,
                endMillis: 86_400_000,
                zoneId: "Mars/Olympus"
            )
        ) { error in
            XCTAssertEqual(error as? ReportFfiError, .InvalidZone(zone: "Mars/Olympus"))
        }
    }

    // MARK: - Import transfer (iOS receiver)

    func testImportSessionPreviewsWithoutWritingAndEmitsOneBatch() throws {
        let fixture = try ReportDbFixture(startMillis: 1_797_600_000_000)
        defer { fixture.remove() }

        let session = try openImportBytes(bytes: Data(DummyTransferFile.backup))
        let preview = try session.preview(
            dbPath: fixture.path,
            policy: .updateIfNewer
        )
        XCTAssertEqual(preview.orders, 1)
        XCTAssertEqual(preview.items, 1)
        XCTAssertEqual(preview.counts.insert, 1)
        XCTAssertEqual(try fixture.orderCount(), 0, "preview must not write")

        let batch = try XCTUnwrap(session.nextBatch(maxRows: 10))
        XCTAssertTrue(batch.finished)
        XCTAssertEqual(batch.entries.count, 1)
        guard case .insert(row: .order(let row)) = batch.entries[0] else {
            XCTFail("expected an inserted order, got \(batch.entries[0])")
            return
        }
        XCTAssertEqual(row.customerName, "Ibu Sari")
        XCTAssertEqual(row.items.count, 1)

        try session.acknowledge(rows: UInt32(batch.entries.count))
        XCTAssertEqual(session.summary().insert, 1)
        XCTAssertNil(try session.nextBatch(maxRows: 10))
        XCTAssertEqual(try fixture.orderCount(), 0, "Rust never writes; Room does")
    }

    func testImportSessionRejectsATamperedFileBeforeTheDatabase() throws {
        var tampered = DummyTransferFile.backup
        let name = Array("Ibu Sari".utf8)
        let index = try XCTUnwrap(DummyTransferFile.firstIndex(of: name, in: tampered))
        tampered[index + name.count - 1] = UInt8(ascii: "X")

        XCTAssertThrowsError(try openImportBytes(bytes: Data(tampered))) { error in
            XCTAssertEqual(error as? TransferError, TransferError.ChecksumMismatch)
        }
    }
}

/// Hex SHA-256 of the payload, matching the footer `report-engine` verifies.
private enum Sha256 {
    static func hex(_ bytes: [UInt8]) -> String {
        SHA256.hash(data: Data(bytes)).map { String(format: "%02x", $0) }.joined()
    }
}

/// Smallest valid v3 JSONL backup, built by hand so the test owns every byte.
private enum DummyTransferFile {
    static let backup: [UInt8] = {
        let meta = """
        {"type":"meta","format":"shop-yoo-data","version":3,"db_schema":17,\
        "app_version":"0.2.71","exported_at":"2026-12-31T00:00:00Z","scope":[]}
        """
        let order = """
        {"type":"order","row":{"id":1,"uid":"order-1","customer_name":"Ibu Sari",\
        "customer_phone":"62812","date_text":"31 Des 2026","mode":"CatalogOrder",\
        "payment_method":"Tunai","instructions":"","discount_idr":"","shipping_idr":"",\
        "tax_percent":"","custom_charge_amount":"","custom_charge_desc":"",\
        "grand_total":15000,"created_at":1798761600000,"updated_at":1798761600000,\
        "device_id":"phone-a"},"items":[{"id":1,"product_id":"p1","name":"Pempek bulat",\
        "subtitle":null,"price":15000,"qty":1,"badge_label":"PB","position":0}]}
        """
        let payload = meta + "\n" + order + "\n"
        let sha = Sha256.hex(Array(payload.utf8))
        let footer = "{\"type\":\"footer\",\"lines\":2,\"sha256\":\"\(sha)\"}\n"
        return Array((payload + footer).utf8)
    }()

    static func firstIndex(of needle: [UInt8], in haystack: [UInt8]) -> Int? {
        guard !needle.isEmpty, haystack.count >= needle.count else { return nil }
        for start in 0...(haystack.count - needle.count) {
            if Array(haystack[start..<(start + needle.count)]) == needle { return start }
        }
        return nil
    }
}

private final class ReportDbFixture {
    let path: String
    private var connection: OpaquePointer?

    init(startMillis: Int64) throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("shop-yoo-report-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        path = directory.appendingPathComponent("monitor.db").path

        var database: OpaquePointer?
        let flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE
        guard sqlite3_open_v2(path, &database, flags, nil) == SQLITE_OK, let database else {
            sqlite3_close(database)
            throw NSError(
                domain: "ReportDbFixture",
                code: 1,
                userInfo: [NSLocalizedDescriptionKey: "cannot open fixture database"]
            )
        }
        connection = database
        try exec("PRAGMA journal_mode = WAL;")
        try exec(ReportDbFixture.roomTablesDdl)
        try exec("PRAGMA user_version = 17;")
    }

    func insertOrder(id: Int64, createdAt: Int64, total: Int64, qty: Int64) throws {
        try exec(
            """
            INSERT INTO orders (
                id, customer_name, customer_phone, date_text, mode,
                payment_method, instructions, discount_percent, shipping_idr,
                tax_percent, custom_charge_amount, custom_charge_desc,
                grand_total, created_at, updated_at
            ) VALUES (
                \(id), 'Pelanggan \(id)', '628111', '', 'CatalogOrder',
                'Tunai', '', '', '', '', '', '', \(total), \(createdAt), \(createdAt)
            );
            INSERT INTO order_items (
                order_id, product_id, name, subtitle, price, qty,
                badge_label, position
            ) VALUES (\(id), 'p1', 'Pempek bulat', NULL, 15000, \(qty), 'PB', 0);
            """
        )
    }

    func journalMode() throws -> String {
        guard let connection else { return "" }
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        guard sqlite3_prepare_v2(connection, "PRAGMA journal_mode;", -1, &statement, nil) == SQLITE_OK,
              sqlite3_step(statement) == SQLITE_ROW,
              let text = sqlite3_column_text(statement, 0)
        else {
            throw NSError(
                domain: "ReportDbFixture",
                code: 2,
                userInfo: [NSLocalizedDescriptionKey: "cannot read journal mode"]
            )
        }
        return String(cString: text).lowercased()
    }

    func orderCount() throws -> Int64 {
        guard let connection else { return 0 }
        var statement: OpaquePointer?
        guard sqlite3_prepare_v2(connection, "SELECT COUNT(*) FROM orders", -1, &statement, nil) == SQLITE_OK,
              let statement else {
            return 0
        }
        defer { sqlite3_finalize(statement) }
        guard sqlite3_step(statement) == SQLITE_ROW else { return 0 }
        return sqlite3_column_int64(statement, 0)
    }

    func remove() {
        sqlite3_close(connection)
        connection = nil
        let directory = URL(fileURLWithPath: path).deletingLastPathComponent()
        try? FileManager.default.removeItem(at: directory)
    }

    private func exec(_ sql: String) throws {
        guard let connection else { return }
        var message: UnsafeMutablePointer<CChar>?
        let result = sqlite3_exec(connection, sql, nil, nil, &message)
        guard result == SQLITE_OK else {
            let detail = message.map { String(cString: $0) } ?? "sqlite error \(result)"
            sqlite3_free(message)
            throw NSError(
                domain: "ReportDbFixture",
                code: Int(result),
                userInfo: [NSLocalizedDescriptionKey: detail]
            )
        }
    }

    private static let roomTablesDdl = """
        CREATE TABLE IF NOT EXISTS `orders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `customer_name` TEXT NOT NULL, `customer_phone` TEXT NOT NULL, `date_text` TEXT NOT NULL, `mode` TEXT NOT NULL, `payment_method` TEXT NOT NULL, `instructions` TEXT NOT NULL, `discount_percent` TEXT NOT NULL, `shipping_idr` TEXT NOT NULL, `tax_percent` TEXT NOT NULL, `custom_charge_amount` TEXT NOT NULL, `custom_charge_desc` TEXT NOT NULL, `grand_total` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL);
        CREATE INDEX IF NOT EXISTS `index_orders_updated_at` ON `orders` (`updated_at`);
        CREATE INDEX IF NOT EXISTS `index_orders_created_at_id` ON `orders` (`created_at`, `id`);
        CREATE TABLE IF NOT EXISTS `order_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `order_id` INTEGER NOT NULL, `product_id` TEXT NOT NULL, `name` TEXT NOT NULL, `subtitle` TEXT, `price` INTEGER NOT NULL, `qty` INTEGER NOT NULL, `badge_label` TEXT NOT NULL, `position` INTEGER NOT NULL, FOREIGN KEY(`order_id`) REFERENCES `orders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE );
        CREATE INDEX IF NOT EXISTS `index_order_items_order_id` ON `order_items` (`order_id`);
        """
}
