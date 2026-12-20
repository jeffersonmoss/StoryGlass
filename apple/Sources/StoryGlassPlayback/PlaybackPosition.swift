import Foundation

/// Canonical positions count UTF-16 code units in the same edition on both platforms.
public struct ReadingPosition: Equatable, Sendable {
    public let reading: Int
    public let confirmed: Int
    public let manual: Bool

    public init(reading: Int, confirmed: Int, manual: Bool = false) {
        self.reading = reading
        self.confirmed = confirmed
        self.manual = manual
    }
}

/// One per open book. A delayed persistence update can arrive after the first active frame.
public struct ReadingReturn {
    private var departure: ReadingPosition?

    public init() {}

    public mutating func leave(_ position: ReadingPosition) {
        if departure == nil { departure = position }
    }

    public mutating func cancel() { departure = nil }

    /// Returns the location to show without starting audio. Manual navigation keeps precedence.
    public mutating func observe(_ position: ReadingPosition, foreground: Bool) -> Int? {
        guard foreground else {
            leave(position)
            return nil
        }
        guard let prior = departure, prior != position else { return nil }
        cancel()
        return position.manual ? nil : position.reading
    }
}

public enum NarrationStep: Int, Sendable {
    case backward = -25
    case forward = 20

    public var fallbackMilliseconds: Int64 { Int64(rawValue) * 400 }
    fileprivate var maximumMilliseconds: Int64 { 2 * abs(fallbackMilliseconds) }

    /// Give up on a distant or wrong-direction cue instead of jumping across a hole.
    public func audioDelta(mappedMilliseconds: Int64?) -> Int64 {
        guard let delta = mappedMilliseconds, delta != 0,
              (delta > 0) == (rawValue > 0),
              delta.magnitude <= maximumMilliseconds.magnitude
        else { return fallbackMilliseconds }
        return delta
    }
}

/// Construct once per edition so a headset command only examines a short local window.
public final class ReadingText {
    private let text: NSString
    private static let word = try! NSRegularExpression(
        pattern: #"[\p{L}\p{Nd}][\p{L}\p{Nd}\p{M}'’‐‑-]*"#
    )

    public init(_ canonicalText: String) { text = canonicalText as NSString }

    /// Use a continuous recording clock across tracks. Lookups are pure and return nil in a gap.
    /// The player makes just one seek to the result, even when Back previews a possible Next.
    public func audioTarget(from milliseconds: Int64, duration: Int64,
                            step: NarrationStep, targetOffset: Int?,
                            offsetAt: (Int64) -> Int?, timeAt: (Int) -> Int64?) -> Int64 {
        guard duration > 0 else { return 0 }
        let origin = min(max(0, milliseconds), duration)
        func direct(_ from: Int64, _ direction: NarrationStep, _ offset: Int?) -> Int64 {
            let mapped = offset.flatMap(timeAt).flatMap { (0...duration).contains($0) ? $0 - from : nil }
            let delta = direction.audioDelta(mappedMilliseconds: mapped)
            return from + min(duration - from, max(-from, delta))
        }
        let proposed = direct(origin, step, targetOffset)
        let forward = NarrationStep.forward
        let oneWord = forward.fallbackMilliseconds / Int64(forward.rawValue)
        guard step == .backward, proposed > 0,
              origin - proposed < forward.maximumMilliseconds + oneWord else { return proposed }
        func preview(_ from: Int64) -> Int64 {
            direct(from, forward, target(from: offsetAt(from), step: forward))
        }
        let returned = preview(proposed)
        guard returned > origin - oneWord else { return proposed }
        let overlap = -step.fallbackMilliseconds - forward.fallbackMilliseconds
        let adjusted = max(0, origin - (returned - proposed) - overlap)
        if adjusted == 0 || preview(adjusted) <= origin - overlap { return adjusted }
        return max(0, origin - forward.maximumMilliseconds - overlap)
    }

    /// The active word is the origin. Between words, use the following word.
    /// Nil requests the time fallback, including when timing is missing at the origin.
    public func target(from current: Int?, step: NarrationStep) -> Int? {
        guard let current else { return nil }
        let at = min(max(current, 0), text.length)
        let lower = max(at - 4096, 0)
        let upper = min(text.length, at + 4096)
        let range = NSRange(location: lower, length: upper - lower)
        let piece = text.substring(with: range)
        let matches = Self.word.matches(in: piece, range: NSRange(location: 0, length: range.length))
        let first = matches.firstIndex { NSMaxRange($0.range) > at - lower } ?? matches.count
        let target = first + step.rawValue
        if target < 0 { return lower == 0 ? 0 : nil }
        if target >= matches.count { return upper == text.length ? text.length : nil }
        return lower + matches[target].range.location
    }
}
