import SwiftUI
import ComposeApp
import UIKit
import UniformTypeIdentifiers

@main
struct YeobaekApp: App {
    var body: some Scene {
        WindowGroup {
            MemoView().ignoresSafeArea(.keyboard)
        }
    }
}

struct MemoView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController(vault: KeychainVault(), pasteProvider: SystemPasteProvider())
    }
    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

final class SystemPasteProvider: NSObject, IosPasteProvider {
    func makePasteControl(callback: IosPasteCallback) -> UIView { TokenPasteReceiver(callback: callback) }
    func setPasteControlEnabled(view: UIView, enabled: Bool) {
        (view as? TokenPasteReceiver)?.control.isEnabled = enabled
    }
}

private final class TokenPasteReceiver: UIView {
    let control: UIPasteControl
    private let callback: IosPasteCallback

    init(callback: IosPasteCallback) {
        self.callback = callback
        let configuration = UIPasteControl.Configuration()
        configuration.displayMode = .iconAndLabel
        configuration.baseBackgroundColor = .clear
        configuration.baseForegroundColor = UIColor(red: 36/255, green: 89/255, blue: 196/255, alpha: 1)
        self.control = UIPasteControl(configuration: configuration)
        super.init(frame: .zero)
        pasteConfiguration = UIPasteConfiguration(forAccepting: NSString.self)
        control.target = self
        control.accessibilityIdentifier = "토큰 붙여넣기"
        control.accessibilityLabel = "토큰 붙여넣기"
        control.translatesAutoresizingMaskIntoConstraints = false
        addSubview(control)
        NSLayoutConstraint.activate([
            control.leadingAnchor.constraint(equalTo: leadingAnchor),
            control.trailingAnchor.constraint(equalTo: trailingAnchor),
            control.topAnchor.constraint(equalTo: topAnchor),
            control.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("Use init(callback:)") }

    override func paste(itemProviders: [NSItemProvider]) {
        if let item = itemProviders.first(where: { $0.hasItemConformingToTypeIdentifier(UTType.utf8PlainText.identifier) }) {
            item.loadDataRepresentation(forTypeIdentifier: UTType.utf8PlainText.identifier) { [weak self] data, _ in
                let text = data.flatMap { String(data: $0, encoding: .utf8) }
                DispatchQueue.main.async { self?.callback.onPaste(text: text) }
            }
            return
        }
        guard let item = itemProviders.first(where: { $0.canLoadObject(ofClass: NSString.self) }) else {
            callback.onPaste(text: nil); return
        }
        item.loadObject(ofClass: NSString.self) { [weak self] value, _ in
            DispatchQueue.main.async { self?.callback.onPaste(text: value as? String) }
        }
    }
}
