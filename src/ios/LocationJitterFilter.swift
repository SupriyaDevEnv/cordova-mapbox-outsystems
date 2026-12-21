import Foundation

/// Decides, for every GPS fix, whether it may move the user dot, the camera and the
/// recorded path. Indoors a phone that is lying still reports positions that wander by
/// 10 to 50 m; read naively, those wobbles look like movement at walking or even driving
/// speed. This filter keeps the dot still until there is real evidence of movement.
///
/// Foundation only, so it runs in CI without a device (tests/location-filter-main.swift).
/// The Android twin is src/android/LocationJitterFilter.java. Both are checked against the
/// same cases in tests/fixtures/location-scenarios.txt, so keep any change to one mirrored
/// in the other.
///
/// Not thread-safe: call it from the main thread (CLLocationManager delivers there).
final class LocationJitterFilter {

    /// What happened to one fix. The codes are shared with Android and the scenario fixtures.
    enum Decision: String {
        case acceptedFirst = "accepted-first"
        case accepted = "accepted"
        case acceptedNewSegment = "accepted-new-segment"
        case acceptedRelocated = "accepted-relocated"
        case heldStationary = "held-stationary"
        case heldWithinAccuracy = "held-within-accuracy"
        case rejectedInvalid = "rejected-invalid"
        case rejectedStale = "rejected-stale"
        case rejectedOutOfOrder = "rejected-out-of-order"
        case rejectedAccuracy = "rejected-accuracy"
        case rejectedJump = "rejected-jump"
    }

    /// Thresholds for one kind of movement. Values are mirrored in LocationJitterFilter.java.
    struct Profile: Equatable {
        let name: String
        /// Fixes less accurate than this never move the dot or the path.
        let maxAccuracyMeters: Double
        /// Faster than this between two fixes is treated as a GPS jump.
        let maxSpeedMps: Double
        /// The smallest step ever recorded, even with a very accurate fix.
        let minDisplacementMeters: Double
        /// Doppler speed at or above this counts as moving.
        let movingSpeedMps: Double
        /// Doppler speed at or below this counts as standing still.
        let stationarySpeedMps: Double
        /// Consecutive fixes showing movement needed to release a held dot.
        let exitStationaryFixes: Int
        /// Consecutive fixes without movement needed to hold the dot again.
        let enterStationaryFixes: Int
        /// Fixes older than this are ignored.
        let maxFixAgeMs: Int64
        /// No usable fix for this long starts a new path segment.
        let segmentGapMs: Int64
        /// How far the dot moves toward each accepted fix (1 = no smoothing).
        let displaySmoothing: Double
        /// Consecutive agreeing "jump" fixes needed to accept that the user really is there.
        let relocationFixes: Int
    }

    static let walking = Profile(name: "walking", maxAccuracyMeters: 25, maxSpeedMps: 8, minDisplacementMeters: 2,
                                 movingSpeedMps: 0.5, stationarySpeedMps: 0.3, exitStationaryFixes: 3,
                                 enterStationaryFixes: 4, maxFixAgeMs: 10_000, segmentGapMs: 15_000,
                                 displaySmoothing: 0.7, relocationFixes: 3)
    static let cycling = Profile(name: "cycling", maxAccuracyMeters: 25, maxSpeedMps: 20, minDisplacementMeters: 3,
                                 movingSpeedMps: 1.5, stationarySpeedMps: 0.5, exitStationaryFixes: 2,
                                 enterStationaryFixes: 4, maxFixAgeMs: 10_000, segmentGapMs: 15_000,
                                 displaySmoothing: 0.8, relocationFixes: 3)
    static let driving = Profile(name: "driving", maxAccuracyMeters: 30, maxSpeedMps: 60, minDisplacementMeters: 5,
                                 movingSpeedMps: 2.5, stationarySpeedMps: 0.8, exitStationaryFixes: 2,
                                 enterStationaryFixes: 4, maxFixAgeMs: 10_000, segmentGapMs: 20_000,
                                 displaySmoothing: 0.9, relocationFixes: 3)

    /// A Doppler speed is trusted only when the device rates it at least this precise.
    static let speedAccuracyLimitMps = 2.0
    /// Consecutive Doppler-confirmed moving fixes that release a held dot. Doppler speed is
    /// measured, not inferred from wandering positions, so it needs less evidence than the
    /// profile's exitStationaryFixes (which also counts fixes that merely moved away).
    static let dopplerExitFixes = 2
    /// Reported speeds below this are shown as 0.
    static let displaySpeedFloorMps = 0.5
    /// Fixes up to this much in the future are tolerated (clock rounding).
    static let futureToleranceMs: Int64 = 1_000
    /// A fix at least this accurate rates the signal "good"; otherwise "poor".
    static let goodAccuracyMeters = 15.0

    static let statusWaiting = "waiting"
    static let statusGood = "good"
    static let statusPoor = "poor"
    static let statusLost = "lost"

    private static let earthRadiusMeters = 6_371_008.8

    /// Returns the profile with this name, or walking for anything unknown.
    static func profile(named name: String?) -> Profile {
        let key = name?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if key == cycling.name { return cycling }
        if key == driving.name { return driving }
        return walking
    }

    static func isKnownProfile(_ name: String?) -> Bool {
        guard let key = name?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() else { return false }
        return key == walking.name || key == cycling.name || key == driving.name
    }

    /// One GPS fix. Unknown values are NaN. Times share one clock, in milliseconds.
    struct Fix {
        let latitude: Double
        let longitude: Double
        let accuracy: Double
        let speed: Double
        let speedAccuracy: Double
        let timeMs: Int64
    }

    /// The outcome for one fix. Display and record coordinates are valid only when their flag is set.
    struct Result {
        var decision: Decision = .rejectedInvalid
        /// Move the dot and the camera to displayLatitude/displayLongitude.
        var moveDisplay = false
        var displayLatitude = 0.0
        var displayLongitude = 0.0
        /// Add recordLatitude/recordLongitude to the path (always the raw fix, never smoothed).
        var record = false
        var recordLatitude = 0.0
        var recordLongitude = 0.0
        /// Start a new path segment before recording this point.
        var startSegment = false
        /// Speed to show, in m/s: 0 while held still.
        var speedMps = 0.0
        var moving = false
    }

    private(set) var profile: Profile = LocationJitterFilter.walking

    private var anchor: Fix?          // last point given to the path
    private var lastGood: Fix?        // last fix that passed every check
    private var hasLastSeen = false
    private var lastSeenTimeMs: Int64 = 0
    private var lastSeenWasPoor = false
    private var lastSeenAccuracy = Double.nan
    private(set) var isMoving = false
    private var movingStreak = 0
    private var dopplerMovingStreak = 0
    private var stillStreak = 0
    private var jumpCandidates: [Fix] = []
    private(set) var hasDisplay = false
    private(set) var displayLatitude = 0.0
    private(set) var displayLongitude = 0.0
    private var bestCoarseAccuracy = Double.infinity
    private var lastSpeed = 0.0

    /// Changes thresholds without forgetting the current position.
    func setProfile(_ profile: Profile) {
        self.profile = profile
        jumpCandidates.removeAll()
    }

    /// Forgets everything, for example when the map closes.
    func reset() {
        anchor = nil
        lastGood = nil
        hasLastSeen = false
        lastSeenTimeMs = 0
        lastSeenWasPoor = false
        lastSeenAccuracy = .nan
        isMoving = false
        movingStreak = 0
        dopplerMovingStreak = 0
        stillStreak = 0
        jumpCandidates.removeAll()
        hasDisplay = false
        bestCoarseAccuracy = .infinity
        lastSpeed = 0
    }

    /// True once a fix has passed every check, so the displayed position can be trusted.
    var hasGoodFix: Bool {
        anchor != nil
    }

    /// The point to start a new path segment from: the last recorded position, if a good
    /// fix arrived recently enough to trust it. Nil otherwise.
    func seedPoint(nowMs: Int64) -> (latitude: Double, longitude: Double)? {
        guard let anchor = anchor, let lastGood = lastGood,
              nowMs - lastGood.timeMs <= profile.segmentGapMs else { return nil }
        return (anchor.latitude, anchor.longitude)
    }

    /// The last good position if it has not been recorded yet and lies a real step away
    /// from the last recorded point; used to finish a path at the user's actual end point.
    func finishPoint() -> (latitude: Double, longitude: Double)? {
        guard let anchor = anchor, let lastGood = lastGood, !Self.sameFix(anchor, lastGood) else { return nil }
        // The same step size the path uses while moving with Doppler confirmation.
        guard Self.distanceMeters(anchor, lastGood) > errorCircle(lastGood, dopplerMoving: true) else { return nil }
        return (lastGood.latitude, lastGood.longitude)
    }

    /// Marks the finish point as recorded so it is not added twice.
    func markFinishRecorded() {
        if let lastGood = lastGood { anchor = lastGood }
    }

    /// "waiting" before the first good fix, "lost" after a long silence, else "good" or "poor".
    func gpsStatus(nowMs: Int64) -> String {
        if !hasLastSeen { return Self.statusWaiting }
        if nowMs - lastSeenTimeMs > profile.segmentGapMs { return Self.statusLost }
        if lastGood == nil { return lastSeenWasPoor ? Self.statusPoor : Self.statusWaiting }
        if lastSeenWasPoor || !(lastSeenAccuracy <= Self.goodAccuracyMeters) { return Self.statusPoor }
        return Self.statusGood
    }

    func process(_ fix: Fix, nowMs: Int64) -> Result {
        var result = Result()
        result.moving = isMoving

        guard Self.isValid(fix) else {
            return finish(&result, .rejectedInvalid)
        }
        let age = nowMs - fix.timeMs
        if age > profile.maxFixAgeMs || age < -Self.futureToleranceMs {
            return finish(&result, .rejectedStale)
        }
        if hasLastSeen && fix.timeMs <= lastSeenTimeMs {
            return finish(&result, .rejectedOutOfOrder)
        }
        hasLastSeen = true
        lastSeenTimeMs = fix.timeMs
        lastSeenAccuracy = fix.accuracy

        if fix.accuracy > profile.maxAccuracyMeters {
            lastSeenWasPoor = true
            // Until the first good fix, show a rough position, but only ever a better one,
            // so the dot settles instead of bouncing between network fixes.
            if anchor == nil && fix.accuracy < bestCoarseAccuracy {
                bestCoarseAccuracy = fix.accuracy
                setDisplay(&result, fix.latitude, fix.longitude)
            }
            return finish(&result, .rejectedAccuracy)
        }
        lastSeenWasPoor = false

        guard let anchor = anchor, let lastGood = lastGood else {
            startFrom(fix, &result)
            isMoving = false
            return finish(&result, .acceptedFirst)
        }

        // After a long silence (tunnel, basement) start a new segment rather than draw a
        // straight line through buildings, unless the user is still where they were.
        if fix.timeMs - lastGood.timeMs > profile.segmentGapMs {
            if Self.distanceMeters(anchor, fix) > errorCircle(fix, dopplerMoving: false) {
                startFrom(fix, &result)
                isMoving = dopplerMoving(fix)
                return finish(&result, .acceptedNewSegment)
            }
        } else {
            // Both fixes may be off by their own accuracy, so only distance beyond both
            // error circles can be a jump. Two noisy indoor fixes 20 m apart are not one.
            let seconds = Double(fix.timeMs - lastGood.timeMs) / 1000.0
            let beyondError = max(0, Self.distanceMeters(lastGood, fix) - fix.accuracy - lastGood.accuracy)
            if beyondError / seconds > profile.maxSpeedMps {
                if let previous = jumpCandidates.last, !agrees(previous, fix) {
                    jumpCandidates.removeAll()
                }
                jumpCandidates.append(fix)
                if jumpCandidates.count >= profile.relocationFixes {
                    // Several good fixes agree with each other: the user really is here.
                    startFrom(fix, &result)
                    isMoving = dopplerMoving(fix)
                    return finish(&result, .acceptedRelocated)
                }
                return finish(&result, .rejectedJump)
            }
        }
        jumpCandidates.removeAll()
        self.lastGood = fix

        let usable = Self.dopplerUsable(fix)
        let movingByDoppler = dopplerMoving(fix)
        let stillByDoppler = usable && fix.speed <= profile.stationarySpeedMps
        let displacement = Self.distanceMeters(anchor, fix)
        let outside = displacement > errorCircle(fix, dopplerMoving: movingByDoppler)

        if !isMoving {
            movingStreak = (movingByDoppler || (outside && !stillByDoppler)) ? movingStreak + 1 : 0
            dopplerMovingStreak = movingByDoppler ? dopplerMovingStreak + 1 : 0
            if movingStreak < profile.exitStationaryFixes && dopplerMovingStreak < Self.dopplerExitFixes {
                lastSpeed = 0
                return finish(&result, .heldStationary)
            }
            isMoving = true
            movingStreak = 0
            dopplerMovingStreak = 0
            stillStreak = 0
        }

        if outside {
            let seconds = max(0.001, Double(fix.timeMs - anchor.timeMs) / 1000.0)
            lastSpeed = usable ? fix.speed : min(profile.maxSpeedMps, displacement / seconds)
            stillStreak = 0
            self.anchor = fix
            result.record = true
            result.recordLatitude = fix.latitude
            result.recordLongitude = fix.longitude
            let alpha = profile.displaySmoothing
            setDisplay(&result,
                       displayLatitude + (fix.latitude - displayLatitude) * alpha,
                       displayLongitude + (fix.longitude - displayLongitude) * alpha)
            return finish(&result, .accepted)
        }

        stillStreak = movingByDoppler ? 0 : stillStreak + 1
        if usable { lastSpeed = fix.speed }
        if stillStreak >= profile.enterStationaryFixes {
            isMoving = false
            stillStreak = 0
            movingStreak = 0
            dopplerMovingStreak = 0
            lastSpeed = 0
        }
        return finish(&result, .heldWithinAccuracy)
    }

    private func finish(_ result: inout Result, _ decision: Decision) -> Result {
        result.decision = decision
        result.moving = isMoving
        let speed = isMoving ? lastSpeed : 0
        result.speedMps = speed < Self.displaySpeedFloorMps ? 0 : speed
        return result
    }

    private func startFrom(_ fix: Fix, _ result: inout Result) {
        anchor = fix
        lastGood = fix
        jumpCandidates.removeAll()
        movingStreak = 0
        dopplerMovingStreak = 0
        stillStreak = 0
        lastSpeed = Self.dopplerUsable(fix) ? fix.speed : 0
        result.record = true
        result.startSegment = true
        result.recordLatitude = fix.latitude
        result.recordLongitude = fix.longitude
        setDisplay(&result, fix.latitude, fix.longitude)
    }

    private func setDisplay(_ result: inout Result, _ latitude: Double, _ longitude: Double) {
        hasDisplay = true
        displayLatitude = latitude
        displayLongitude = longitude
        result.moveDisplay = true
        result.displayLatitude = latitude
        result.displayLongitude = longitude
    }

    /// A Doppler speed the device itself rates as precise enough to trust.
    private static func dopplerUsable(_ fix: Fix) -> Bool {
        !fix.speed.isNaN && fix.speed >= 0
            && (fix.speedAccuracy.isNaN || fix.speedAccuracy <= speedAccuracyLimitMps)
    }

    private func dopplerMoving(_ fix: Fix) -> Bool {
        Self.dopplerUsable(fix) && fix.speed >= profile.movingSpeedMps
    }

    /// Movement inside this radius is indistinguishable from GPS noise.
    private func errorCircle(_ fix: Fix, dopplerMoving: Bool) -> Double {
        // Doppler confirms real movement, so a step half the error radius is enough.
        let radius = dopplerMoving ? fix.accuracy * 0.5 : fix.accuracy
        return max(profile.minDisplacementMeters, radius)
    }

    /// Whether two jump candidates are consistent with travel at the profile's top speed.
    private func agrees(_ previous: Fix, _ next: Fix) -> Bool {
        let seconds = Double(next.timeMs - previous.timeMs) / 1000.0
        let beyondError = max(0, Self.distanceMeters(previous, next) - next.accuracy - previous.accuracy)
        return beyondError <= profile.maxSpeedMps * seconds
    }

    private static func isValid(_ fix: Fix) -> Bool {
        fix.latitude.isFinite && fix.latitude >= -90 && fix.latitude <= 90
            && fix.longitude.isFinite && fix.longitude >= -180 && fix.longitude <= 180
            && fix.accuracy.isFinite && fix.accuracy >= 0
            && fix.timeMs > 0
    }

    /// The Java twin compares object identity; a fix is identified by its time here.
    private static func sameFix(_ a: Fix, _ b: Fix) -> Bool {
        a.timeMs == b.timeMs && a.latitude == b.latitude && a.longitude == b.longitude
    }

    static func distanceMeters(_ a: Fix, _ b: Fix) -> Double {
        distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
    }

    /// Haversine distance; the Android twin uses the same formula so both decide alike.
    static func distanceMeters(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let phi1 = lat1 * .pi / 180
        let phi2 = lat2 * .pi / 180
        let dPhi = (lat2 - lat1) * .pi / 180
        let dLambda = (lon2 - lon1) * .pi / 180
        let h = sin(dPhi / 2) * sin(dPhi / 2)
            + cos(phi1) * cos(phi2) * sin(dLambda / 2) * sin(dLambda / 2)
        return 2 * earthRadiusMeters * asin(min(1, h.squareRoot()))
    }
}
