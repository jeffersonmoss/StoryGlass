#if os(iOS)
import MediaPlayer
import UIKit

/// Hold one binding for the active edition. The audio engine owns time, play state and persistence.
@MainActor
public final class ReaderMediaControls {
    private let text: ReadingText
    private let show: (Int) -> Void
    private let origin: () -> Int?
    private let seek: (NarrationStep, Int?) -> Void
    private var registrations: [(MPRemoteCommand, Any)] = []
    private var observers: [NSObjectProtocol] = []
    private var position: ReadingPosition
    private var foreground: Bool
    private var returning = ReadingReturn()

    /// Supply the current engine offset for each press, nil inside a timing gap. Preserve the
    /// engine's paused/playing state when seeking. The optional target is an edition offset.
    public init(scene: UIWindowScene, text: ReadingText, initial: ReadingPosition,
                center: MPRemoteCommandCenter = .shared(), origin: @escaping () -> Int?,
                seek: @escaping (NarrationStep, Int?) -> Void, show: @escaping (Int) -> Void) {
        self.text = text
        self.position = initial
        self.origin = origin
        self.seek = seek
        self.show = show
        foreground = scene.activationState == .foregroundActive
        if !foreground { returning.leave(initial) }
        bind(center.previousTrackCommand, .backward)
        bind(center.skipBackwardCommand, .backward)
        bind(center.nextTrackCommand, .forward)
        bind(center.skipForwardCommand, .forward)
        let notifications = NotificationCenter.default
        observers.append(notifications.addObserver(forName: UIScene.willDeactivateNotification,
            object: scene, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.focus(false) }
            })
        observers.append(notifications.addObserver(forName: UIScene.didActivateNotification,
            object: scene, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.focus(true) }
            })
    }

    /// Feed every durable playback checkpoint, including pauses while the screen is off.
    public func observe(_ position: ReadingPosition) {
        self.position = position
        if let target = returning.observe(position, foreground: foreground) { show(target) }
    }

    public func userDidNavigate() { returning.cancel() }

    private func focus(_ active: Bool) {
        foreground = active
        observe(position)
    }

    private func bind(_ command: MPRemoteCommand, _ step: NarrationStep) {
        let token = command.addTarget { [weak self] _ in
            guard self != nil else { return .noSuchContent }
            Task { @MainActor [weak self] in
                guard let self else { return }
                let target = self.text.target(from: self.origin(), step: step)
                self.seek(step, target)
            }
            return .success
        }
        registrations.append((command, token))
    }

    deinit {
        for (command, token) in registrations { command.removeTarget(token) }
        for observer in observers { NotificationCenter.default.removeObserver(observer) }
    }
}
#endif
