import SwiftUI
import UIKit

/// The app runs portrait everywhere except the screens that ask for more, such as the
/// presentation timer, which reads well held either way.
///
/// `Info.plist` lists portrait and both landscapes so the system allows the rotation at all;
/// this gate is what keeps every other screen upright.
@MainActor
final class OrientationGate {
    static let shared = OrientationGate()

    private(set) var allowed: UIInterfaceOrientationMask = .portrait

    /// Opens the gate for a screen that reads either way up.
    func allow(_ mask: UIInterfaceOrientationMask) { apply(mask) }

    func restorePortrait() { apply(.portrait) }

    /// Pins the app to the way the phone is being held right now.
    func lockToCurrent() {
        var mask: UIInterfaceOrientationMask = .portrait
        if let scene = Self.activeScene {
            switch scene.interfaceOrientation {
            case .landscapeLeft: mask = .landscapeLeft
            case .landscapeRight: mask = .landscapeRight
            case .portraitUpsideDown: mask = .portraitUpsideDown
            default: mask = .portrait
            }
        }
        apply(mask)
    }

    private func apply(_ mask: UIInterfaceOrientationMask) {
        allowed = mask
        guard let scene = Self.activeScene else { return }
        scene.keyWindow?.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
        scene.requestGeometryUpdate(.iOS(interfaceOrientations: mask)) { _ in
            // A refused request just means the phone is already held a way the mask allows.
        }
    }

    private static var activeScene: UIWindowScene? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
    }
}

/// UIKit asks the delegate which orientations a window may use, so the gate is read from here.
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication,
                     supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        // UIKit only asks on the main thread.
        var mask: UIInterfaceOrientationMask = .portrait
        MainActor.assumeIsolated { mask = OrientationGate.shared.allowed }
        return mask
    }
}

extension View {
    /// Lets this screen be held in portrait or landscape, and puts the app back to portrait on the
    /// way out.
    func allowsRotation(_ enabled: Bool = true) -> some View {
        onAppear { if enabled { OrientationGate.shared.allow(.allButUpsideDown) } }
            .onDisappear { if enabled { OrientationGate.shared.restorePortrait() } }
    }
}
