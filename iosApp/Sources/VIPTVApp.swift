import SwiftUI
import VIPTVShared

@main
struct VIPTVApp: App {
    @StateObject private var window = PlayerWindowModel()

    var body: some Scene {
        WindowGroup {
            VIPTVControllerView()
                .ignoresSafeArea()
                .statusBarHidden(window.fullScreen)
                .persistentSystemOverlays(window.fullScreen ? .hidden : .automatic)
        }
    }
}

final class PlayerWindowModel: ObservableObject {
    @Published private(set) var fullScreen = false

    init() {
        PlayerWindow.shared.follow { [weak self] fullScreen in self?.fullScreen = fullScreen.boolValue }
    }
}

struct VIPTVControllerView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
