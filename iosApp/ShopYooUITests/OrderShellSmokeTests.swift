import XCTest

/// Launch smoke for the shared Compose order shell.
///
/// The unit tests (Kotlin and XCTest) cover logic; this is the only check that
/// the app boots into the order screen with a real window, that Compose exposes
/// its `testTag`s to the accessibility tree, and that tapping the create button
/// opens the form. Anything deeper belongs in the Kotlin screen tests, which
/// run in milliseconds.
final class OrderShellSmokeTests: XCTestCase {

    override func setUp() {
        continueAfterFailure = false
    }

    func testTheAppLandsOnTheOrderHomeAndOpensAForm() {
        let app = XCUIApplication()
        // Read by IosAppRoot through NSUserDefaults: the probe is a diagnostic
        // page, not the product.
        app.launchArguments = ["-shopYooStartScreen", "Orders"]
        app.launch()

        let home = app.descendants(matching: .any)["home-screen"]
        XCTAssertTrue(
            home.waitForExistence(timeout: 30),
            "Home did not appear. Tree:\n\(app.debugDescription)"
        )

        let create = app.descendants(matching: .any)["nav-create-order"]
        XCTAssertTrue(create.waitForExistence(timeout: 10), "No create button on Home")
        create.tap()

        // An empty new order offers "Tagih tanpa katalog" and a disabled send;
        // either one proves the form composed.
        let charge = app.descendants(matching: .any)["order-charge"]
        let send = app.descendants(matching: .any)["order-send"]
        XCTAssertTrue(
            charge.waitForExistence(timeout: 10) || send.waitForExistence(timeout: 5),
            "The order form did not open. Tree:\n\(app.debugDescription)"
        )

        let back = app.descendants(matching: .any)["order-back"]
        XCTAssertTrue(back.waitForExistence(timeout: 10), "No back arrow on the form")
        back.tap()
        XCTAssertTrue(
            app.descendants(matching: .any)["home-screen"].waitForExistence(timeout: 10),
            "Back did not return to Home"
        )
    }
}
