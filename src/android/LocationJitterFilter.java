package com.outsystems.mapbox;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Decides, for every GPS fix, whether it may move the user dot, the camera and the
 * recorded path. Indoors a phone that is lying still reports positions that wander by
 * 10 to 50 m; read naively, those wobbles look like movement at walking or even driving
 * speed. This filter keeps the dot still until there is real evidence of movement.
 *
 * Plain Java with no Android types, so it runs in CI without a device
 * (tests/LocationJitterFilterTest.java). The iOS twin is src/ios/LocationJitterFilter.swift.
 * Both are checked against the same cases in tests/fixtures/location-scenarios.txt, so
 * keep any change to one mirrored in the other.
 *
 * Not thread-safe: call it from one thread (the main looper delivers every fix).
 */
final class LocationJitterFilter {

    /** What happened to one fix. The codes are shared with iOS and the scenario fixtures. */
    enum Decision {
        ACCEPTED_FIRST("accepted-first"),
        ACCEPTED("accepted"),
        ACCEPTED_NEW_SEGMENT("accepted-new-segment"),
        ACCEPTED_RELOCATED("accepted-relocated"),
        HELD_STATIONARY("held-stationary"),
        HELD_WITHIN_ACCURACY("held-within-accuracy"),
        REJECTED_INVALID("rejected-invalid"),
        REJECTED_STALE("rejected-stale"),
        REJECTED_OUT_OF_ORDER("rejected-out-of-order"),
        REJECTED_ACCURACY("rejected-accuracy"),
        REJECTED_JUMP("rejected-jump");

        final String code;

        Decision(String code) {
            this.code = code;
        }
    }

    /** Thresholds for one kind of movement. Values are mirrored in LocationJitterFilter.swift. */
    static final class Profile {
        final String name;
        /** Fixes less accurate than this never move the dot or the path. */
        final double maxAccuracyMeters;
        /** Faster than this between two fixes is treated as a GPS jump. */
        final double maxSpeedMps;
        /** The smallest step ever recorded, even with a very accurate fix. */
        final double minDisplacementMeters;
        /** Doppler speed at or above this counts as moving. */
        final double movingSpeedMps;
        /** Doppler speed at or below this counts as standing still. */
        final double stationarySpeedMps;
        /** Consecutive fixes showing movement needed to release a held dot. */
        final int exitStationaryFixes;
        /** Consecutive fixes without movement needed to hold the dot again. */
        final int enterStationaryFixes;
        /** Fixes older than this are ignored. */
        final long maxFixAgeMs;
        /** No usable fix for this long starts a new path segment. */
        final long segmentGapMs;
        /** How far the dot moves toward each accepted fix (1 = no smoothing). */
        final double displaySmoothing;
        /** Consecutive agreeing "jump" fixes needed to accept that the user really is there. */
        final int relocationFixes;

        Profile(String name, double maxAccuracyMeters, double maxSpeedMps, double minDisplacementMeters,
                double movingSpeedMps, double stationarySpeedMps, int exitStationaryFixes,
                int enterStationaryFixes, long maxFixAgeMs, long segmentGapMs, double displaySmoothing,
                int relocationFixes) {
            this.name = name;
            this.maxAccuracyMeters = maxAccuracyMeters;
            this.maxSpeedMps = maxSpeedMps;
            this.minDisplacementMeters = minDisplacementMeters;
            this.movingSpeedMps = movingSpeedMps;
            this.stationarySpeedMps = stationarySpeedMps;
            this.exitStationaryFixes = exitStationaryFixes;
            this.enterStationaryFixes = enterStationaryFixes;
            this.maxFixAgeMs = maxFixAgeMs;
            this.segmentGapMs = segmentGapMs;
            this.displaySmoothing = displaySmoothing;
            this.relocationFixes = relocationFixes;
        }
    }

    static final Profile WALKING = new Profile("walking", 25, 8, 2, 0.5, 0.3, 3, 4, 10_000L, 15_000L, 0.7, 3);
    static final Profile CYCLING = new Profile("cycling", 25, 20, 3, 1.5, 0.5, 2, 4, 10_000L, 15_000L, 0.8, 3);
    static final Profile DRIVING = new Profile("driving", 30, 60, 5, 2.5, 0.8, 2, 4, 10_000L, 20_000L, 0.9, 3);

    /** A Doppler speed is trusted only when the device rates it at least this precise. */
    static final double SPEED_ACCURACY_LIMIT_MPS = 2.0;
    /**
     * Consecutive Doppler-confirmed moving fixes that release a held dot. Doppler speed is
     * measured, not inferred from wandering positions, so it needs less evidence than the
     * profile's exitStationaryFixes (which also counts fixes that merely moved away).
     */
    static final int DOPPLER_EXIT_FIXES = 2;
    /** Reported speeds below this are shown as 0. */
    static final double DISPLAY_SPEED_FLOOR_MPS = 0.5;
    /** Fixes up to this much in the future are tolerated (clock rounding). */
    static final long FUTURE_TOLERANCE_MS = 1_000L;
    /** A fix at least this accurate rates the signal "good"; otherwise "poor". */
    static final double GOOD_ACCURACY_METERS = 15;

    static final String STATUS_WAITING = "waiting";
    static final String STATUS_GOOD = "good";
    static final String STATUS_POOR = "poor";
    static final String STATUS_LOST = "lost";

    private static final double EARTH_RADIUS_METERS = 6_371_008.8;

    /** Returns the profile with this name, or walking for anything unknown. */
    static Profile profileNamed(String name) {
        if (name != null) {
            String key = name.trim().toLowerCase(Locale.ROOT);
            if (CYCLING.name.equals(key)) return CYCLING;
            if (DRIVING.name.equals(key)) return DRIVING;
        }
        return WALKING;
    }

    static boolean isKnownProfile(String name) {
        if (name == null) return false;
        String key = name.trim().toLowerCase(Locale.ROOT);
        return WALKING.name.equals(key) || CYCLING.name.equals(key) || DRIVING.name.equals(key);
    }

    /** One GPS fix. Unknown values are NaN. Times share one clock, in milliseconds. */
    static final class Fix {
        final double latitude;
        final double longitude;
        final double accuracy;
        final double speed;
        final double speedAccuracy;
        final long timeMs;

        Fix(double latitude, double longitude, double accuracy, double speed, double speedAccuracy, long timeMs) {
            this.latitude = latitude;
            this.longitude = longitude;
            this.accuracy = accuracy;
            this.speed = speed;
            this.speedAccuracy = speedAccuracy;
            this.timeMs = timeMs;
        }
    }

    /** The outcome for one fix. Display and record coordinates are valid only when their flag is set. */
    static final class Result {
        Decision decision;
        /** Move the dot and the camera to displayLatitude/displayLongitude. */
        boolean moveDisplay;
        double displayLatitude;
        double displayLongitude;
        /** Add recordLatitude/recordLongitude to the path (always the raw fix, never smoothed). */
        boolean record;
        double recordLatitude;
        double recordLongitude;
        /** Start a new path segment before recording this point. */
        boolean startSegment;
        /** Speed to show, in m/s: 0 while held still. */
        double speedMps;
        boolean moving;
    }

    private Profile profile = WALKING;

    private Fix anchor;          // last point given to the path
    private Fix lastGood;        // last fix that passed every check
    private boolean hasLastSeen;
    private long lastSeenTimeMs;
    private boolean lastSeenWasPoor;
    private double lastSeenAccuracy = Double.NaN;
    private boolean moving;
    private int movingStreak;
    private int dopplerMovingStreak;
    private int stillStreak;
    private final List<Fix> jumpCandidates = new ArrayList<>();
    private boolean hasDisplay;
    private double displayLatitude;
    private double displayLongitude;
    private double bestCoarseAccuracy = Double.POSITIVE_INFINITY;
    private double lastSpeed;

    Profile profile() {
        return profile;
    }

    /** Changes thresholds without forgetting the current position. */
    void setProfile(Profile profile) {
        this.profile = profile == null ? WALKING : profile;
        jumpCandidates.clear();
    }

    /** Forgets everything, for example when the map closes. */
    void reset() {
        anchor = null;
        lastGood = null;
        hasLastSeen = false;
        lastSeenTimeMs = 0L;
        lastSeenWasPoor = false;
        lastSeenAccuracy = Double.NaN;
        moving = false;
        movingStreak = 0;
        dopplerMovingStreak = 0;
        stillStreak = 0;
        jumpCandidates.clear();
        hasDisplay = false;
        bestCoarseAccuracy = Double.POSITIVE_INFINITY;
        lastSpeed = 0;
    }

    /** True once a fix has passed every check, so the displayed position can be trusted. */
    boolean hasGoodFix() {
        return anchor != null;
    }

    boolean isMoving() {
        return moving;
    }

    boolean hasDisplay() {
        return hasDisplay;
    }

    double displayLatitude() {
        return displayLatitude;
    }

    double displayLongitude() {
        return displayLongitude;
    }

    /**
     * The point to start a new path segment from: the last recorded position, if a good
     * fix arrived recently enough to trust it. Null otherwise.
     */
    double[] seedPoint(long nowMs) {
        if (anchor == null || lastGood == null || nowMs - lastGood.timeMs > profile.segmentGapMs) {
            return null;
        }
        return new double[]{anchor.latitude, anchor.longitude};
    }

    /**
     * The last good position if it has not been recorded yet and lies a real step away
     * from the last recorded point; used to finish a path at the user's actual end point.
     */
    double[] finishPoint() {
        if (anchor == null || lastGood == null || lastGood == anchor) return null;
        // The same step size the path uses while moving with Doppler confirmation.
        if (distanceMeters(anchor, lastGood) <= errorCircle(lastGood, true)) {
            return null;
        }
        return new double[]{lastGood.latitude, lastGood.longitude};
    }

    /** Marks the finish point as recorded so it is not added twice. */
    void markFinishRecorded() {
        if (lastGood != null) anchor = lastGood;
    }

    /** "waiting" before the first good fix, "lost" after a long silence, else "good" or "poor". */
    String gpsStatus(long nowMs) {
        if (!hasLastSeen) return STATUS_WAITING;
        if (nowMs - lastSeenTimeMs > profile.segmentGapMs) return STATUS_LOST;
        if (lastGood == null) return lastSeenWasPoor ? STATUS_POOR : STATUS_WAITING;
        if (lastSeenWasPoor || !(lastSeenAccuracy <= GOOD_ACCURACY_METERS)) return STATUS_POOR;
        return STATUS_GOOD;
    }

    Result process(Fix fix, long nowMs) {
        Result result = new Result();
        result.moving = moving;

        if (!isValid(fix)) {
            return finish(result, Decision.REJECTED_INVALID);
        }
        long age = nowMs - fix.timeMs;
        if (age > profile.maxFixAgeMs || age < -FUTURE_TOLERANCE_MS) {
            return finish(result, Decision.REJECTED_STALE);
        }
        if (hasLastSeen && fix.timeMs <= lastSeenTimeMs) {
            return finish(result, Decision.REJECTED_OUT_OF_ORDER);
        }
        hasLastSeen = true;
        lastSeenTimeMs = fix.timeMs;
        lastSeenAccuracy = fix.accuracy;

        if (fix.accuracy > profile.maxAccuracyMeters) {
            lastSeenWasPoor = true;
            // Until the first good fix, show a rough position, but only ever a better one,
            // so the dot settles instead of bouncing between network fixes.
            if (anchor == null && fix.accuracy < bestCoarseAccuracy) {
                bestCoarseAccuracy = fix.accuracy;
                setDisplay(result, fix.latitude, fix.longitude);
            }
            return finish(result, Decision.REJECTED_ACCURACY);
        }
        lastSeenWasPoor = false;

        if (anchor == null) {
            startFrom(fix, result);
            moving = false;
            return finish(result, Decision.ACCEPTED_FIRST);
        }

        // After a long silence (tunnel, basement) start a new segment rather than draw a
        // straight line through buildings, unless the user is still where they were.
        if (fix.timeMs - lastGood.timeMs > profile.segmentGapMs) {
            if (distanceMeters(anchor, fix) > errorCircle(fix, false)) {
                startFrom(fix, result);
                moving = dopplerMoving(fix);
                return finish(result, Decision.ACCEPTED_NEW_SEGMENT);
            }
        } else {
            // Both fixes may be off by their own accuracy, so only distance beyond both
            // error circles can be a jump. Two noisy indoor fixes 20 m apart are not one.
            double seconds = (fix.timeMs - lastGood.timeMs) / 1000.0;
            double beyondError = Math.max(0, distanceMeters(lastGood, fix) - fix.accuracy - lastGood.accuracy);
            if (beyondError / seconds > profile.maxSpeedMps) {
                if (!jumpCandidates.isEmpty()
                        && !agrees(jumpCandidates.get(jumpCandidates.size() - 1), fix)) {
                    jumpCandidates.clear();
                }
                jumpCandidates.add(fix);
                if (jumpCandidates.size() >= profile.relocationFixes) {
                    // Several good fixes agree with each other: the user really is here.
                    startFrom(fix, result);
                    moving = dopplerMoving(fix);
                    return finish(result, Decision.ACCEPTED_RELOCATED);
                }
                return finish(result, Decision.REJECTED_JUMP);
            }
        }
        jumpCandidates.clear();
        lastGood = fix;

        boolean dopplerUsable = dopplerUsable(fix);
        boolean dopplerMoving = dopplerMoving(fix);
        boolean dopplerStill = dopplerUsable && fix.speed <= profile.stationarySpeedMps;
        double displacement = distanceMeters(anchor, fix);
        boolean outside = displacement > errorCircle(fix, dopplerMoving);

        if (!moving) {
            movingStreak = (dopplerMoving || (outside && !dopplerStill)) ? movingStreak + 1 : 0;
            dopplerMovingStreak = dopplerMoving ? dopplerMovingStreak + 1 : 0;
            if (movingStreak < profile.exitStationaryFixes && dopplerMovingStreak < DOPPLER_EXIT_FIXES) {
                lastSpeed = 0;
                return finish(result, Decision.HELD_STATIONARY);
            }
            moving = true;
            movingStreak = 0;
            dopplerMovingStreak = 0;
            stillStreak = 0;
        }

        if (outside) {
            double seconds = Math.max(0.001, (fix.timeMs - anchor.timeMs) / 1000.0);
            lastSpeed = dopplerUsable ? fix.speed : Math.min(profile.maxSpeedMps, displacement / seconds);
            stillStreak = 0;
            anchor = fix;
            result.record = true;
            result.recordLatitude = fix.latitude;
            result.recordLongitude = fix.longitude;
            double alpha = profile.displaySmoothing;
            setDisplay(result,
                displayLatitude + (fix.latitude - displayLatitude) * alpha,
                displayLongitude + (fix.longitude - displayLongitude) * alpha);
            return finish(result, Decision.ACCEPTED);
        }

        stillStreak = dopplerMoving ? 0 : stillStreak + 1;
        if (dopplerUsable) lastSpeed = fix.speed;
        if (stillStreak >= profile.enterStationaryFixes) {
            moving = false;
            stillStreak = 0;
            movingStreak = 0;
            dopplerMovingStreak = 0;
            lastSpeed = 0;
        }
        return finish(result, Decision.HELD_WITHIN_ACCURACY);
    }

    private Result finish(Result result, Decision decision) {
        result.decision = decision;
        result.moving = moving;
        double speed = moving ? lastSpeed : 0;
        result.speedMps = speed < DISPLAY_SPEED_FLOOR_MPS ? 0 : speed;
        return result;
    }

    private void startFrom(Fix fix, Result result) {
        anchor = fix;
        lastGood = fix;
        jumpCandidates.clear();
        movingStreak = 0;
        dopplerMovingStreak = 0;
        stillStreak = 0;
        lastSpeed = dopplerUsable(fix) ? fix.speed : 0;
        result.record = true;
        result.startSegment = true;
        result.recordLatitude = fix.latitude;
        result.recordLongitude = fix.longitude;
        setDisplay(result, fix.latitude, fix.longitude);
    }

    private void setDisplay(Result result, double latitude, double longitude) {
        hasDisplay = true;
        displayLatitude = latitude;
        displayLongitude = longitude;
        result.moveDisplay = true;
        result.displayLatitude = latitude;
        result.displayLongitude = longitude;
    }

    /** A Doppler speed the device itself rates as precise enough to trust. */
    private static boolean dopplerUsable(Fix fix) {
        return !Double.isNaN(fix.speed) && fix.speed >= 0
            && (Double.isNaN(fix.speedAccuracy) || fix.speedAccuracy <= SPEED_ACCURACY_LIMIT_MPS);
    }

    private boolean dopplerMoving(Fix fix) {
        return dopplerUsable(fix) && fix.speed >= profile.movingSpeedMps;
    }

    /** Movement inside this radius is indistinguishable from GPS noise. */
    private double errorCircle(Fix fix, boolean dopplerMoving) {
        // Doppler confirms real movement, so a step half the error radius is enough.
        double radius = dopplerMoving ? fix.accuracy * 0.5 : fix.accuracy;
        return Math.max(profile.minDisplacementMeters, radius);
    }

    /** Whether two jump candidates are consistent with travel at the profile's top speed. */
    private boolean agrees(Fix previous, Fix next) {
        double seconds = (next.timeMs - previous.timeMs) / 1000.0;
        double beyondError = Math.max(0, distanceMeters(previous, next) - next.accuracy - previous.accuracy);
        return beyondError <= profile.maxSpeedMps * seconds;
    }

    private static boolean isValid(Fix fix) {
        return fix != null
            && Double.isFinite(fix.latitude) && fix.latitude >= -90 && fix.latitude <= 90
            && Double.isFinite(fix.longitude) && fix.longitude >= -180 && fix.longitude <= 180
            && Double.isFinite(fix.accuracy) && fix.accuracy >= 0
            && fix.timeMs > 0;
    }

    static double distanceMeters(Fix a, Fix b) {
        return distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude);
    }

    /** Haversine distance; the iOS twin uses the same formula so both decide alike. */
    static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double phi1 = Math.toRadians(lat1);
        double phi2 = Math.toRadians(lat2);
        double dPhi = Math.toRadians(lat2 - lat1);
        double dLambda = Math.toRadians(lon2 - lon1);
        double h = Math.sin(dPhi / 2) * Math.sin(dPhi / 2)
            + Math.cos(phi1) * Math.cos(phi2) * Math.sin(dLambda / 2) * Math.sin(dLambda / 2);
        return 2 * EARTH_RADIUS_METERS * Math.asin(Math.min(1, Math.sqrt(h)));
    }
}
