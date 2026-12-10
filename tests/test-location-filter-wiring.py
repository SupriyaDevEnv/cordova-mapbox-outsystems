"""Run the production Android GPS-filter wiring (dot, path, segments, profile) with a minimal host.

The filter's own decisions are covered by LocationJitterFilterTest against the shared
fixture; this checks what the plugin does with them.
"""
from pathlib import Path
import subprocess
import tempfile

source = Path('src/android/MapboxPluginEntry.java').read_text(encoding='utf-8')


def method(signature):
    start = source.index(signature)
    opening = source.index('{', start)
    depth, end = 1, opening + 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[start:end]


# Source integration guards.
stream = source[source.index('private void ensureLocationUpdates('):source.index('private void stopSharedLocationUpdates(')]
loop = stream[stream.index('for (Location location : locationResult.getLocations())'):]
assert loop.index('handleFilteredLocation(location);') < loop.index('sendLocationAccuracyUpdate(location);')
assert 'pathPoints.add' not in loop, 'the path is only fed through the filter'
assert 'smoothedLocationProvider.updateLocation(location)' not in source, 'raw fixes never reach the dot'
assert '.setGranularity(' in stream and '.setWaitForAccurateLocation(true)' in stream
assert 'setMinUpdateIntervalMillis(500L)' not in stream
assert 'resetLocationFilter();' in method('    private void stopSharedLocationUpdates(')
stop_tracking = method('    private void stopUserTracking(')
assert 'locationFilter.reset' not in stop_tracking and 'smoothedTrackingPoint = null' not in stop_tracking
assert 'applyTrackingProfile(options, callback)' in method('    private void setUserTrackingEnabled(')
start_path = method('    private void startPathTracking(')
assert start_path.index('applyTrackingProfile(options, callback)') < start_path.index('pathPoints.clear();')
assert 'seedPathSegment();' in start_path
assert 'appendPathFinishPoint();' in method('    private void stopPathTracking(')
assert 'appendPathFinishPoint();' in method('    private void pausePathTracking(')
assert 'seedPathSegment();' in method('    private void continuePathTracking(')
assert 'stopGpsStatusChecks();' in method('    private void stopLocationAccuracyMonitoring(')
payload = method('    private JSONObject locationPayload(')
for key in ['"speed"', '"speedAccuracy"', '"filtered"', '"gpsStatus"', '"approximate"', '"rawLatitude"', '"moving"']:
    assert key in payload, key
plugin_xml = Path('plugin.xml').read_text(encoding='utf-8')
assert 'src="src/android/LocationJitterFilter.java"' in plugin_xml
print('Android location filter source integration checks passed', flush=True)

wiring = '\n'.join(method(signature) for signature in (
    '    private boolean applyTrackingProfile(',
    '    private static long elapsedNowMs(',
    '    private static LocationJitterFilter.Fix toFilterFix(',
    '    private void handleFilteredLocation(',
    '    private void showFilteredUserLocation(',
    '    private void recordPathPoint(',
    '    private void appendPathPoint(',
    '    private void startNewPathSegment(',
    '    private void seedPathSegment(',
    '    private void appendPathFinishPoint(',
    '    private void resetLocationFilter(',
))

host = '''
package com.outsystems.mapbox;
import android.location.Location;
import android.os.Build;
import android.util.Log;
import com.mapbox.geojson.Point;
import org.apache.cordova.CallbackContext;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

class Main {
    static final String LOCATION_LOG_TAG = "MapboxLocation";
    final LocationJitterFilter locationFilter = new LocationJitterFilter();
    Point smoothedTrackingPoint;
    Location lastRawLocation;
    double lastFilteredSpeedMps;
    boolean lastFixMoving;
    String lastReportedGpsStatus;
    boolean isUserLocationEnabled = true;
    boolean isUserTrackingEnabled = true;
    boolean isPathTrackingActive = true;
    boolean isPathTrackingPaused = false;
    Object mapView = new Object();
    final List<Point> pathPoints = new ArrayList<>();
    List<Point> currentSegment = new ArrayList<>();
    final List<List<Point>> pathSegments = new ArrayList<>();
    final List<Object> pathAnnotations = new ArrayList<>();
    Object currentSegmentAnnotation;
    int annotationUpdates, trackingStops;
    static class SmoothedLocationProvider {
        final List<Point> shown = new ArrayList<>();
        void updateLocation(Point p) { shown.add(p); }
    }
    SmoothedLocationProvider smoothedLocationProvider = new SmoothedLocationProvider();
    void runForSession(Runnable r) { r.run(); }
    void updatePathAnnotation() { annotationUpdates++; currentSegmentAnnotation = new Object(); }
    void stopUserTracking() { trackingStops++; isUserTrackingEnabled = false; }
    /*WIRING*/

    static final double LAT = 17.68, LON = 83.25;
    static double north(double m) { return LAT + m / 111320.0; }
    static double east(double m) { return LON + m / (111320.0 * Math.cos(Math.toRadians(LAT))); }
    static Location fix(double t, double n, double e, float acc, float speed) {
        Location l = new Location();
        l.latitude = north(n); l.longitude = east(e); l.accuracy = acc;
        l.hasSpeed = speed >= 0; l.speed = Math.max(0, speed);
        l.hasSpeedAccuracy = speed >= 0; l.speedAccuracy = 0.4f;
        l.nanos = (long) (1_000_000_000_000L + t * 1e9);
        android.os.SystemClock.now = l.nanos;
        return l;
    }
    static void check(boolean v, String what) { if (!v) throw new AssertionError(what); }
    static int totalSegments(Main p) { return p.pathSegments.size() + (p.currentSegment != null && !p.currentSegment.isEmpty() ? 1 : 0); }

    public static void main(String[] args) {
        // 1. Sitting in a room: the dot moves once and the path keeps a single point.
        Main p = new Main();
        p.handleFilteredLocation(fix(0, 0, 0, 12, 0));
        java.util.Random rng = new java.util.Random(7);
        for (int i = 1; i <= 120; i++) {
            double r = rng.nextDouble() * 14, a = rng.nextDouble() * 2 * Math.PI;
            p.handleFilteredLocation(fix(i, r * Math.cos(a), r * Math.sin(a), 18, i % 3 == 0 ? 0.1f : -1));
        }
        check(p.smoothedLocationProvider.shown.size() == 1, "dot moved while still: " + p.smoothedLocationProvider.shown.size());
        check(p.pathPoints.size() == 1, "path grew while still: " + p.pathPoints.size());
        check(p.lastFilteredSpeedMps == 0 && !p.lastFixMoving, "still reports speed 0");

        // 2. Walking, a 25 s GPS gap, then walking again 35 m on: two segments, no line across the gap.
        p = new Main();
        for (int t = 0; t <= 12; t++) p.handleFilteredLocation(fix(t, 0, 1.4 * t, 5, t == 0 ? 0 : 1.4f));
        int before = p.pathPoints.size();
        check(before >= 4, "walking records points: " + before);
        check(p.lastFixMoving && p.lastFilteredSpeedMps > 1.3, "walking speed is reported");
        for (int t = 37; t <= 47; t++) p.handleFilteredLocation(fix(t, 0, 51.8 + 1.4 * (t - 37), 5, 1.4f));
        check(totalSegments(p) == 2, "gap starts a new segment: " + totalSegments(p));
        check(p.pathSegments.get(0).size() == before, "first segment closed at the gap");

        // 3. Stopping after a short final step records the true end point once.
        p = new Main();
        for (int t = 0; t <= 8; t++) p.handleFilteredLocation(fix(t, 0, 1.4 * t, 4, t == 0 ? 0 : 1.4f));
        p.handleFilteredLocation(fix(9, 0, 12.2, 4, 0));
        int recorded = p.pathPoints.size();
        p.appendPathFinishPoint();
        check(p.pathPoints.size() == recorded + 1, "finish point added");
        p.appendPathFinishPoint();
        check(p.pathPoints.size() == recorded + 1, "finish point added only once");

        // 4. A new path starts at the user's current position even while standing still.
        p.pathPoints.clear(); p.pathSegments.clear(); p.currentSegment = new ArrayList<>();
        p.seedPathSegment();
        check(p.pathPoints.size() == 1, "new path seeded at the current position");
        p.handleFilteredLocation(fix(10, 0.5, 12.0, 4, 0));
        check(p.pathPoints.size() == 1, "standing still adds nothing after the seed");

        // 5. Paused recording and the point limit.
        p = new Main();
        p.isPathTrackingPaused = true;
        p.handleFilteredLocation(fix(0, 0, 0, 5, 0));
        check(p.pathPoints.isEmpty(), "nothing recorded while paused");
        check(p.smoothedLocationProvider.shown.size() == 1, "the dot still updates while paused");
        p = new Main();
        for (int i = 0; i < MapboxSecurity.MAX_POINTS; i++) p.pathPoints.add(Point.fromLngLat(LON, LAT));
        p.handleFilteredLocation(fix(0, 0, 0, 5, 0));
        check(p.trackingStops == 1 && p.pathPoints.size() == MapboxSecurity.MAX_POINTS, "point limit stops tracking");

        // 6. Before the first good fix the dot shows rough fixes only as they improve; never the path.
        p = new Main();
        p.handleFilteredLocation(fix(0, 300, 0, 900, -1));
        p.handleFilteredLocation(fix(1, -200, 0, 1200, -1));
        p.handleFilteredLocation(fix(2, 40, 0, 150, -1));
        check(p.smoothedLocationProvider.shown.size() == 2, "coarse fixes shown only when better");
        check(p.pathPoints.isEmpty(), "coarse fixes never recorded");
        p.isUserLocationEnabled = false;
        p.handleFilteredLocation(fix(3, 0, 0, 5, 0));
        check(p.smoothedLocationProvider.shown.size() == 2, "dot hidden when user location is off");
        check(p.pathPoints.size() == 1, "path still records with the dot hidden");

        // 7. trackingProfile option.
        CallbackContext cb = new CallbackContext();
        check(p.applyTrackingProfile(new JSONObject(), cb) && p.locationFilter.profile() == LocationJitterFilter.WALKING, "absent keeps walking");
        check(p.applyTrackingProfile(new JSONObject().put("trackingProfile", " Driving "), cb)
            && p.locationFilter.profile() == LocationJitterFilter.DRIVING, "driving applied");
        check(!p.applyTrackingProfile(new JSONObject().put("trackingProfile", "flying"), cb) && cb.error != null
            && p.locationFilter.profile() == LocationJitterFilter.DRIVING, "unknown profile rejected");
        check(p.applyTrackingProfile(new JSONObject().put("trackingProfile", null), cb), "null keeps the profile");

        // 8. Reset forgets the position.
        p.resetLocationFilter();
        check(p.smoothedTrackingPoint == null && !p.locationFilter.hasGoodFix(), "reset clears the dot");
        System.out.println("Android location filter wiring checks passed");
    }
}
'''.replace('/*WIRING*/', wiring)

stubs = {
    'android/location/Location.java': '''package android.location;
public class Location {
    public double latitude, longitude; public float accuracy = 10, speed, speedAccuracy;
    public boolean hasSpeed, hasSpeedAccuracy; public long nanos;
    public Location() {}
    public Location(Location o) { latitude = o.latitude; longitude = o.longitude; accuracy = o.accuracy; speed = o.speed;
        speedAccuracy = o.speedAccuracy; hasSpeed = o.hasSpeed; hasSpeedAccuracy = o.hasSpeedAccuracy; nanos = o.nanos; }
    public double getLatitude() { return latitude; } public double getLongitude() { return longitude; }
    public boolean hasAccuracy() { return true; } public float getAccuracy() { return accuracy; }
    public boolean hasSpeed() { return hasSpeed; } public float getSpeed() { return speed; }
    public boolean hasSpeedAccuracy() { return hasSpeedAccuracy; } public float getSpeedAccuracyMetersPerSecond() { return speedAccuracy; }
    public long getElapsedRealtimeNanos() { return nanos; }
}''',
    'android/os/Build.java': 'package android.os; public class Build { public static class VERSION { public static final int SDK_INT = 34; } public static class VERSION_CODES { public static final int O = 26; } }',
    'android/os/SystemClock.java': 'package android.os; public class SystemClock { public static long now; public static long elapsedRealtimeNanos() { return now; } }',
    'android/util/Log.java': 'package android.util; public class Log { public static final int DEBUG = 3; public static boolean isLoggable(String t, int l) { return true; } public static int d(String t, String m) { return 0; } }',
    'com/mapbox/geojson/Point.java': '''package com.mapbox.geojson;
public class Point { final double lng, lat; Point(double lng, double lat) { this.lng = lng; this.lat = lat; }
    public static Point fromLngLat(double lng, double lat) { return new Point(lng, lat); }
    public double longitude() { return lng; } public double latitude() { return lat; } }''',
    'org/apache/cordova/CallbackContext.java': 'package org.apache.cordova; public class CallbackContext { public String error; public void error(String m) { error = m; } }',
    'org/json/JSONObject.java': '''package org.json;
import java.util.HashMap;
public class JSONObject { final HashMap<String, Object> m = new HashMap<>();
    public JSONObject put(String k, Object v) { m.put(k, v == null ? NULL : v); return this; }
    public boolean has(String k) { return m.containsKey(k); }
    public boolean isNull(String k) { return !m.containsKey(k) || m.get(k) == NULL; }
    public String optString(String k, String d) { Object v = m.get(k); return v == null || v == NULL ? d : v.toString(); }
    public static final Object NULL = new Object(); }''',
}

with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    files = []
    for name, text in stubs.items():
        path = root / 'src' / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        files.append(str(path))
    main = root / 'src/com/outsystems/mapbox/Main.java'
    main.parent.mkdir(parents=True, exist_ok=True)
    main.write_text(host)
    files += [str(main), 'src/android/LocationJitterFilter.java', 'src/android/MapboxSecurity.java']
    subprocess.run(['javac', '-d', str(root / 'out')] + files, check=True)
    subprocess.run(['java', '-cp', str(root / 'out'), 'com.outsystems.mapbox.Main'], check=True)
