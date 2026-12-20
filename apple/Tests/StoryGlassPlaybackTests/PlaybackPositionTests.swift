import XCTest
@testable import StoryGlassPlayback

final class PlaybackPositionTests: XCTestCase {
    func testOverlapUsesTheActualLocationAcrossManyDepartures() {
        let words = (0...160).map { "marker\($0)," }
        let body = words.joined(separator: "  \n")
        let text = ReadingText(body)
        let start = words.map { (body as NSString).range(of: $0).location }
        for n in 25...160 {
            let back = text.target(from: start[n] + 1, step: .backward)
            XCTAssertEqual(back, start[n - 25])
            XCTAssertEqual(text.target(from: back, step: .forward), start[n - 5])
        }
        XCTAssertEqual(text.target(from: start[3], step: .backward), 0)
        XCTAssertEqual(text.target(from: start[145], step: .forward), body.utf16.count)
    }

    func testUnicodeAndPunctuationUseCanonicalOffsets() {
        let line = "we’re\twell-known  — ‘ 𝒜bc, cafe\u{301}!! 42.\n"
        let text = ReadingText(String(repeating: line, count: 8))
        let n = line.utf16.count
        XCTAssertEqual(text.target(from: 7 * n, step: .backward), 2 * n)
        XCTAssertEqual(text.target(from: 2 * n, step: .forward), 6 * n)
    }

    func testSlowRecordingAndMissingTimingCannotTurnBackThenNextIntoAnAdvance() {
        let book = ReadingText(String(repeating: "word ", count: 100))
        func offset(_ time: Int64) -> Int? { Int(time / 800) * 5 }
        func skip(_ time: Int64, _ step: NarrationStep) -> Int64 {
            book.audioTarget(from: time, duration: 80_000, step: step,
                             targetOffset: book.target(from: offset(time), step: step),
                             offsetAt: offset, timeAt: { Int64($0 / 5) * 800 })
        }
        for origin in stride(from: Int64(20_001), to: Int64(80_000), by: 117) {
            let back = skip(origin, .backward)
            let returned = skip(back, .forward)
            XCTAssertLessThan(back, returned)
            XCTAssertLessThan(returned, origin)
            XCTAssertLessThan(offset(returned)!, offset(origin)!)
        }
        let coarse = book.audioTarget(from: 40_150, duration: 80_000, step: .backward,
            targetOffset: 30 * 5, offsetAt: offset, timeAt: { Int64($0 / 5) * 800 })
        XCTAssertLessThanOrEqual(skip(coarse, .forward), 38_150)
        XCTAssertEqual(skip(40_000, .forward), 56_000)
        XCTAssertEqual(skip(400, .backward), 0)
        XCTAssertEqual(book.audioTarget(from: 39_000, duration: 80_000, step: .backward,
                        targetOffset: nil, offsetAt: { _ in nil }, timeAt: { _ in nil }), 29_000)
    }

    func testMissingOrDisplacedTimingUsesTheShorterReturn() {
        XCTAssertNil(ReadingText("test").target(from: nil, step: .forward))
        XCTAssertNil(ReadingText(String(repeating: "X", count: 16000)).target(from: 8100, step: .backward))
        XCTAssertEqual(NarrationStep.backward.audioDelta(mappedMilliseconds: -8300), -8300)
        XCTAssertEqual(NarrationStep.forward.audioDelta(mappedMilliseconds: 7050), 7050)
        for bad in [nil, Int64(0), 150_000, -140_000, Int64.min] {
            let backward = NarrationStep.backward.audioDelta(mappedMilliseconds: bad)
            let forward = NarrationStep.forward.audioDelta(mappedMilliseconds: bad)
            XCTAssertEqual(backward, -10_000)
            XCTAssertEqual(forward, 8_000)
            XCTAssertEqual(backward + forward, -2_000)
        }
        XCTAssertEqual(NarrationStep.forward.audioDelta(mappedMilliseconds: -100), 8_000)
    }

    func testReopeningBeforeAPausedCheckpointArrives() {
        var restore = ReadingReturn()
        let old = ReadingPosition(reading: 150, confirmed: 100)
        restore.leave(old)
        XCTAssertNil(restore.observe(old, foreground: true))
        let heard = ReadingPosition(reading: 630, confirmed: 100)
        XCTAssertEqual(restore.observe(heard, foreground: true), 630)
        XCTAssertNil(restore.observe(heard, foreground: true))
        restore.leave(heard)
        XCTAssertNil(restore.observe(old, foreground: false))
        XCTAssertEqual(restore.observe(old, foreground: true), 150)
    }

    func testManualReadingIsNotDisplaced() {
        var restore = ReadingReturn()
        let old = ReadingPosition(reading: 462, confirmed: 100, manual: true)
        restore.leave(old)
        XCTAssertNil(restore.observe(.init(reading: 462, confirmed: 240, manual: true), foreground: true))
        restore.leave(old)
        restore.cancel()
        XCTAssertNil(restore.observe(.init(reading: 800, confirmed: 800), foreground: true))
    }
}
