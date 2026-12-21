import Foundation

// Runs src/ios/TrackGradient.swift through the same checks as TrackGradientTest.java:
//   swiftc src/ios/LocationJitterFilter.swift src/ios/TrackGradient.swift tests/track-gradient-main.swift -o track-gradient-tests

@main
struct TrackGradientTests {
    static var failures = 0
    static var checks = 0

    static func check(_ ok: Bool, _ message: String) {
        checks += 1
        if !ok {
            failures += 1
            FileHandle.standardError.write("FAIL \(message)\n".data(using: .utf8)!)
        }
    }

    /// A straight line north from (0,0) with `count` points `spacing` metres apart.
    static func line(_ startNorth: Double, _ count: Int, _ spacing: Double) -> [(Double, Double)] {
        (0..<count).map { ((startNorth + Double($0) * spacing) / 111_195.0, 0) }
    }

    static func continuous(_ pieces: [TrackGradient.Piece]) -> Bool {
        for i in pieces.indices.dropFirst() where pieces[i - 1].segment == pieces[i].segment {
            if pieces[i - 1].end != pieces[i].start { return false }
        }
        return true
    }

    static func red(_ color: UInt32) -> Int { Int((color >> 16) & 0xFF) }

    static func main() {
        let green: UInt32 = 0xFF2E7D32
        let grey: UInt32 = 0xFF9E9E9E
        let blue: UInt32 = 0xFF1E88E5
        let three = [green, grey, blue]

        check(TrackGradient.colorAt(three, 0) == green, "start colour")
        check(TrackGradient.colorAt(three, 1) == blue, "end colour")
        check(TrackGradient.colorAt(three, 0.5) == grey, "middle stop")
        check(TrackGradient.colorAt(three, -3) == green && TrackGradient.colorAt(three, 7) == blue, "clamped")
        check(TrackGradient.colorAt([0xFF000000, 0xFFFFFFFF], 0.5) == 0xFF808080, "half mix")
        check(TrackGradient.colorAt([0x00FF0000, 0xFFFF0000], 0.5) == 0x80FF0000, "alpha mixes too")

        let few = TrackGradient.pieces([line(0, 19, 5)], colors: three)
        check(few.count == 18, "19 points give 18 pieces, got \(few.count)")
        check(continuous(few), "short track pieces share end points")
        check(red(few[0].color) < red(few[9].color), "colour moves toward grey")

        let many = TrackGradient.pieces([line(0, 20_000, 1)], colors: three)
        check(many.count >= TrackGradient.targetPieces - 1 && many.count <= TrackGradient.targetPieces + 1,
              "20 000 points give about \(TrackGradient.targetPieces) pieces, got \(many.count)")
        check(continuous(many), "long track pieces share end points")
        check(many.last?.end == 19_999, "last piece reaches the last point")

        let paused = TrackGradient.pieces([line(0, 11, 10), line(500, 11, 10)], colors: three)
        check(paused.allSatisfy { $0.segment == 0 || $0.segment == 1 }, "pieces in real segments")
        let lastBefore = paused.last { $0.segment == 0 }
        let firstAfter = paused.first { $0.segment == 1 }
        check(lastBefore != nil && firstAfter != nil && abs(red(lastBefore!.color) - red(firstAfter!.color)) <= 12,
              "colours carry on across the pause gap instead of jumping")
        check(firstAfter?.start == 0, "second segment starts at its own first point")

        let withDot = TrackGradient.pieces([line(0, 5, 5), line(100, 1, 5), line(200, 5, 5)], colors: three)
        check(!withDot.isEmpty && !withDot.contains { $0.segment == 1 }, "one-point segment skipped")

        let still = TrackGradient.pieces([[(1, 1), (1, 1), (1, 1)]], colors: three)
        check(!still.isEmpty && still[0].color == green, "zero-length track uses the start colour")

        check(TrackGradient.pieces([], colors: three).isEmpty, "no segments")
        check(TrackGradient.pieces([line(0, 5, 5)], colors: []).isEmpty, "no colours")

        if failures > 0 {
            FileHandle.standardError.write("Track gradient: \(failures) of \(checks) checks failed\n".data(using: .utf8)!)
            exit(1)
        }
        print("Track gradient: \(checks) checks passed")
    }
}
