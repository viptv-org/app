import AVFoundation
import CoreMedia
import UIKit

private func colour(_ value: String) -> [Double]? {
    let hex = value.hasPrefix("#") ? String(value.dropFirst()) : value
    guard hex.count == 6 || hex.count == 8, let number = UInt64(hex, radix: 16) else { return nil }
    let argb = hex.count == 6 ? number | 0xFF000000 : number
    return [
        Double((argb >> 24) & 0xFF) / 255.0,
        Double((argb >> 16) & 0xFF) / 255.0,
        Double((argb >> 8) & 0xFF) / 255.0,
        Double(argb & 0xFF) / 255.0,
    ]
}

private func styleRules(_ env: [String: String]) -> [AVTextStyleRule]? {
    let mode = env["CAPTION_FIXTURE_MODE"] ?? "outline"
    if mode == "none" { return nil }
    let rawScale = Double(env["CAPTION_FIXTURE_SCALE"] ?? "1") ?? 1
    let scale = rawScale.isFinite ? max(0.5, min(2.0, rawScale)) : 1
    let text = colour(env["CAPTION_FIXTURE_TEXT"] ?? "#FFFFFF") ?? [1, 1, 1, 1]
    let box = mode == "box"
    let background = box ? (colour(env["CAPTION_FIXTURE_BACKGROUND"] ?? "#B3000000") ?? [0.7, 0, 0, 0]) : [0, 0, 0, 0]
    let edge: String = box ? kCMTextMarkupCharacterEdgeStyle_None as String : kCMTextMarkupCharacterEdgeStyle_Uniform as String
    let attributes: [String: Any] = [
        kCMTextMarkupAttribute_RelativeFontSize as String: scale * 100.0,
        kCMTextMarkupAttribute_ForegroundColorARGB as String: text,
        kCMTextMarkupAttribute_BackgroundColorARGB as String: background,
        kCMTextMarkupAttribute_CharacterEdgeStyle as String: edge,
    ]
    return [AVTextStyleRule(textMarkupAttributes: attributes)].compactMap { $0 }
}

final class FixtureController: UIViewController {
    private let player = AVPlayer()
    private let playerController = AVPlayerViewController()

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .white
        playerController.showsPlaybackControls = false
        playerController.videoGravity = .resizeAspect
        playerController.view.backgroundColor = .white
        addChild(playerController)
        playerController.view.frame = view.bounds
        playerController.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(playerController.view)
        playerController.didMove(toParent: self)
        playerController.player = player
        start()
    }

    private func start() {
        let env = ProcessInfo.processInfo.environment
        guard let raw = env["CAPTION_FIXTURE_URL"], let url = URL(string: raw) else { return }
        let asset = AVURLAsset(url: url)
        let item = AVPlayerItem(asset: asset)
        if let rules = styleRules(env) { item.textStyleRules = rules }
        player.replaceCurrentItem(with: item)
        player.isMuted = true
        Task { @MainActor in
            do {
                let groups = try await asset.load(.mediaSelectionGroups)
                if let group = groups.first(where: { $0.mediaCharacteristics.contains(.legible) }),
                   let option = group.options.first {
                    item.select(option, in: group)
                }
            } catch {}
            player.play()
        }
    }
}

final class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.backgroundColor = .white
        window.rootViewController = FixtureController()
        window.makeKeyAndVisible()
        self.window = window
        return true
    }
}

UIApplicationMain(CommandLine.argc, CommandLine.unsafeArgv, nil, NSStringFromClass(AppDelegate.self))
