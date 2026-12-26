import SwiftUI
import ShopYooShared

@main
struct ShopYooApp: App {
    private let rustStatus: String

    init() {
        let status: String
        do {
            status = try reportFfiProbe(zoneId: "Asia/Makassar")
        } catch {
            status = "Rust report-engine gagal: \(error.localizedDescription)"
        }
        rustStatus = status
        print("SHOPYOO_PHASE0_RUST \(status)")
    }

    var body: some Scene {
        WindowGroup {
            ComposeView(rustStatus: rustStatus)
                .ignoresSafeArea()
        }
    }
}

struct ComposeView: UIViewControllerRepresentable {
    let rustStatus: String

    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController(rustStatus: rustStatus)
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
