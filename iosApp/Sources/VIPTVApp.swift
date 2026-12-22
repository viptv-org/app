import SwiftUI
import VIPTVShared

@main
struct VIPTVApp: App {
    var body: some Scene {
        WindowGroup {
            VIPTVControllerView()
                .ignoresSafeArea()
        }
    }
}

struct VIPTVControllerView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
