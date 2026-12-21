import Foundation

/// Splits a loaded track into short pieces and gives each piece the colour of the gradient at
/// its place along the track, so a gradient line can be drawn with ordinary line annotations.
///
/// Progress runs by distance over the drawn segments only: a pause gap adds no distance, so
/// the colours continue across it instead of jumping. Pieces share their end points, so the
/// line stays continuous. The Android twin (TrackGradient.java) uses the same rules and limits.
enum TrackGradient {
    /// Most colours a gradient may have.
    static let maxColors = 8
    /// About this many pieces per track: enough for a smooth gradient on a phone screen.
    static let targetPieces = 128

    /// One piece: points start...end of segment `segment`, drawn in `color` (0xAARRGGBB).
    struct Piece: Equatable {
        let segment: Int
        let start: Int
        let end: Int
        let color: UInt32
    }

    /// - Parameters:
    ///   - segments: each segment as (latitude, longitude) pairs
    ///   - colors: 2...maxColors colours as 0xAARRGGBB, spread evenly from start to end
    static func pieces(_ segments: [[(Double, Double)]], colors: [UInt32]) -> [Piece] {
        guard !colors.isEmpty else { return [] }
        let total = segments.reduce(0.0) { $0 + length($1) }
        let step = total / Double(targetPieces)
        var done = 0.0
        var pieces: [Piece] = []

        for (s, segment) in segments.enumerated() where segment.count >= 2 {
            var start = 0
            var startDone = done
            for i in 1..<segment.count {
                done += distance(segment[i - 1], segment[i])
                if done - startDone >= step || i == segment.count - 1 {
                    let middle = total > 0 ? (startDone + done) / 2 / total : 0
                    pieces.append(Piece(segment: s, start: start, end: i, color: colorAt(colors, middle)))
                    start = i
                    startDone = done
                }
            }
        }
        return pieces
    }

    /// The gradient's colour at `t` (0 = start, 1 = end), mixed per channel.
    static func colorAt(_ colors: [UInt32], _ t: Double) -> UInt32 {
        if colors.count == 1 { return colors[0] }
        let clamped = max(0, min(1, t))
        let position = clamped * Double(colors.count - 1)
        let index = min(colors.count - 2, Int(position.rounded(.down)))
        let mix = position - Double(index)
        let a = colors[index]
        let b = colors[index + 1]
        return channel(a, b, 24, mix) | channel(a, b, 16, mix) | channel(a, b, 8, mix) | channel(a, b, 0, mix)
    }

    private static func channel(_ a: UInt32, _ b: UInt32, _ shift: UInt32, _ mix: Double) -> UInt32 {
        let from = Double((a >> shift) & 0xFF)
        let to = Double((b >> shift) & 0xFF)
        // Java's Math.round rounds halves up; match it so both platforms pick the same colour.
        let value = (from + (to - from) * mix + 0.5).rounded(.down)
        return (UInt32(max(0, min(255, value))) & 0xFF) << shift
    }

    private static func length(_ segment: [(Double, Double)]) -> Double {
        guard segment.count >= 2 else { return 0 }
        var total = 0.0
        for i in 1..<segment.count { total += distance(segment[i - 1], segment[i]) }
        return total
    }

    private static func distance(_ a: (Double, Double), _ b: (Double, Double)) -> Double {
        LocationJitterFilter.distanceMeters(a.0, a.1, b.0, b.1)
    }
}
