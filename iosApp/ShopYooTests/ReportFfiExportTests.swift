import SQLite3
import XCTest
@testable import ShopYoo

/// Export and import across two Room 19 databases on the simulator.
///
/// This is the iOS half of the `report-ffi` export path: it proves the Swift
/// binding marshals `ChangeExportOptions`, that Rust writes a verifiable
/// backup, and that the empty phone previews it as inserts. The conflict rules
/// themselves are covered by `report-engine` and `report-ffi` tests on the
/// host.
final class ReportFfiExportTests: XCTestCase {

    func testExportWritesABackupTheEmptyPhoneCanPreview() throws {
        let source = try Room19Fixture(name: "export-source")
        let receiver = try Room19Fixture(name: "export-receiver")
        let out = FileManager.default.temporaryDirectory
            .appendingPathComponent("export-\(UUID().uuidString).jsonl")
        defer {
            source.remove()
            receiver.remove()
            try? FileManager.default.removeItem(at: out)
        }
        try source.insertOrder(uid: "order-1", createdAt: 1_797_600_000_000, total: 15_000)

        let summary = try exportChanges(
            options: ChangeExportOptions(
                dbPath: source.path,
                deviceId: "phone-ios",
                sinceMillis: 0,
                appVersion: "0.2.71",
                nowMillis: 1_797_600_000_000,
                includeLogo: false,
                includeCameraConfig: false
            ),
            outPath: out.path
        )

        XCTAssertGreaterThan(summary.bytes, 0)
        XCTAssertEqual(summary.orders, 1)
        XCTAssertFalse(summary.sha256.isEmpty, "the footer checksum must be filled")

        let bytes = try Data(contentsOf: out)
        let session = try openImportBytes(bytes: bytes)
        let preview = try session.preview(dbPath: receiver.path, policy: .updateIfNewer)

        XCTAssertTrue(preview.errors.isEmpty, "errors: \(preview.errors)")
        XCTAssertEqual(preview.orders, 1)
        XCTAssertEqual(preview.counts.insert, 1, "the empty phone has no such uid")
    }

    func testExportingBackIntoTheSamePhoneMergesInsteadOfDuplicating() throws {
        let source = try Room19Fixture(name: "export-self")
        let out = FileManager.default.temporaryDirectory
            .appendingPathComponent("export-self-\(UUID().uuidString).jsonl")
        defer {
            source.remove()
            try? FileManager.default.removeItem(at: out)
        }
        try source.insertOrder(uid: "order-1", createdAt: 1_797_600_000_000, total: 15_000)

        _ = try exportChanges(
            options: ChangeExportOptions(
                dbPath: source.path,
                deviceId: "phone-ios",
                sinceMillis: 0,
                appVersion: "0.2.71",
                nowMillis: 1_797_600_000_000,
                includeLogo: false,
                includeCameraConfig: false
            ),
            outPath: out.path
        )
        let session = try openImportBytes(bytes: try Data(contentsOf: out))
        let preview = try session.preview(dbPath: source.path, policy: .updateIfNewer)

        XCTAssertEqual(preview.orders, 1)
        XCTAssertEqual(preview.counts.insert, 0, "the uid is already there")
        XCTAssertEqual(
            preview.counts.update, 0,
            "same updated_at and device_id means nothing to replace"
        )
    }

    func testIncrementalExportLeavesOlderRowsOut() throws {
        let source = try Room19Fixture(name: "export-incremental")
        let out = FileManager.default.temporaryDirectory
            .appendingPathComponent("export-since-\(UUID().uuidString).jsonl")
        defer {
            source.remove()
            try? FileManager.default.removeItem(at: out)
        }
        try source.insertOrder(uid: "order-1", createdAt: 1_797_600_000_000, total: 15_000)

        let summary = try exportChanges(
            options: ChangeExportOptions(
                dbPath: source.path,
                deviceId: "phone-ios",
                sinceMillis: 1_797_600_000_001,
                appVersion: "0.2.71",
                nowMillis: 1_797_600_000_001,
                includeLogo: false,
                includeCameraConfig: false
            ),
            outPath: out.path
        )

        XCTAssertEqual(summary.orders, 0, "a later checkpoint must not carry older rows")
    }

    func testExportToAnUnwritablePathThrows() throws {
        let source = try Room19Fixture(name: "export-unwritable")
        defer { source.remove() }

        XCTAssertThrowsError(
            try exportChanges(
                options: ChangeExportOptions(
                    dbPath: source.path,
                    deviceId: "phone-ios",
                    sinceMillis: 0,
                    appVersion: "0.2.71",
                    nowMillis: 1_797_600_000_000,
                    includeLogo: false,
                    includeCameraConfig: false
                ),
                outPath: "/dev/null/impossible.jsonl"
            )
        )
    }

    func testExportOfAMissingDatabaseThrows() {
        XCTAssertThrowsError(
            try exportChanges(
                options: ChangeExportOptions(
                    dbPath: "/nonexistent/monitor.db",
                    deviceId: "phone-ios",
                    sinceMillis: 0,
                    appVersion: "0.2.71",
                    nowMillis: 1_797_600_000_000,
                    includeLogo: false,
                    includeCameraConfig: false
                ),
                outPath: FileManager.default.temporaryDirectory
                    .appendingPathComponent("missing-\(UUID().uuidString).jsonl").path
            )
        )
    }
}

/// A Room 19 database written the way the app's Room writes it.
final class Room19Fixture {
    let path: String
    private var connection: OpaquePointer?

    init(name: String) throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("shop-yoo-\(name)-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        path = directory.appendingPathComponent("monitor.db").path

        var database: OpaquePointer?
        let flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE
        guard sqlite3_open_v2(path, &database, flags, nil) == SQLITE_OK, let database else {
            sqlite3_close(database)
            throw NSError(
                domain: "Room19Fixture",
                code: 1,
                userInfo: [NSLocalizedDescriptionKey: "cannot open fixture database"]
            )
        }
        connection = database
        try exec("PRAGMA journal_mode = WAL;")
        try exec(Room19Schema.ddl)
        try exec("PRAGMA user_version = 19;")
    }

    func insertOrder(uid: String, createdAt: Int64, total: Int64) throws {
        try exec(
            """
            INSERT INTO orders (uid, customer_name, customer_phone, date_text, mode,
                payment_method, instructions, discount_percent, shipping_idr, tax_percent,
                custom_charge_amount, custom_charge_desc, grand_total, created_at, updated_at,
                updated_by)
            VALUES ('\(uid)', 'Pelanggan \(uid)', '', '', 'CatalogOrder', 'Tunai', '', '', '',
                '', '', '', \(total), \(createdAt), \(createdAt), 'phone-ios');
            INSERT INTO order_items (order_id, product_id, name, subtitle, price, qty,
                badge_label, position)
            VALUES (last_insert_rowid(), 'p1', 'Pempek bulat', NULL, 15000, 1, 'PB', 0);
            """
        )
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
                domain: "Room19Fixture",
                code: Int(result),
                userInfo: [NSLocalizedDescriptionKey: detail]
            )
        }
    }
}
