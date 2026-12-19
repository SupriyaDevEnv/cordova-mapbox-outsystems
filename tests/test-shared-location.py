"""Exercise production recenter wait/cancellation methods using a deterministic Java host."""
from pathlib import Path
import subprocess
import tempfile

source = Path('src/android/MapboxPluginEntry.java').read_text(encoding='utf-8')
def method(signature):
    start = source.index(signature)
    end = source.index('{', start) + 1
    depth = 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[start:end]

ensure = method('    private void ensureLocationUpdates(')
assert '.getCurrentLocation(' not in source
assert ensure.count('.requestLocationUpdates(') == 1
assert '.addOnSuccessListener(' in ensure and '.addOnFailureListener(' in ensure
assert ensure.index('.addOnSuccessListener(') < ensure.index('locationSubscriptionReady = true;')
assert 'fusedLocationCallback != subscription' in ensure
assert '.removeLocationUpdates(subscription)' in ensure
assert 'stopSharedLocationUpdates("MAPBOX_OPERATION_CANCELLED")' in source
assert 'removeLocationUpdates' not in method('    private void stopUserTracking(')
# Recentering completes from any fresh fix and never waits for camera/path tracking.
loop = ensure[ensure.index('for (Location location : locationResult.getLocations())'):]
assert 'completeMoveToCurrentLocation(new Location(location))' in loop
assert 'isUserTrackingEnabled' not in loop
print('Shared subscription integration checks passed', flush=True)

host = '''
import java.util.*;
class Location { Location() {} Location(Location value) {} }
class CallbackContext {
    int successes, errors; String message;
    void success() { successes++; }
    void error(String value) { errors++; message = value; }
}
class Handler {
    List<Runnable> work = new ArrayList<>();
    void postDelayed(Runnable r, long delay) { work.add(r); }
    void removeCallbacks(Runnable r) { work.remove(r); }
    void fire() { for (Runnable r : new ArrayList<>(work)) { work.remove(r); r.run(); } }
}
class Base {
    public void onResume(boolean multitasking) {}
    public void onPause(boolean multitasking) {}
}
class JSONException extends Exception {}
class JSONObject {
    boolean available;
    void put(String name, boolean value) throws JSONException { available = value; }
}
class View {
    boolean running = true;
    void onStart() { running = true; }
    void onStop() { running = false; }
}
class Main extends Base {
    View mapView = new View();
    Boolean lastAvailability;
    Object availabilityCallback = new Object(), fusedLocationCallback;
    boolean mapPaused, isUserTrackingEnabled, recenterTimedOut, locationSubscriptionReady;
    int stops;
    List<Boolean> events = new ArrayList<>();
    void startCameraFollow() {}
    void stopCameraFollow() {}
    void sendKeepCallback(Object callback, JSONObject state) {
        if (state.available) check(mapView.running);
        events.add(state.available);
    }
    void stopSharedLocationUpdates(String reason) {
        stops++;
        fusedLocationCallback = null;
        recenterTimedOut = locationSubscriptionReady = false;
        latestRecenterLocation = null;
    }
    long sessionGeneration;
    static final long LOCATION_WAIT_MS = 15000;
    Handler locationWaitHandler = new Handler();
    Runnable recenterTimeout;
    CallbackContext moveToCurrentLocationCallback;
    Location latestRecenterLocation;
    boolean moveToCurrentLocationZoomSet;
    double moveToCurrentLocationZoom;
    String serviceProblem;
    LocationStartCallback subscriber;
    interface LocationStartCallback { void ready(); void failed(String message); }
    String locationServiceProblem() { return serviceProblem; }
    boolean isUsableRecenterLocation(Location l) { return l != null; }
    void ensureLocationUpdates(LocationStartCallback c) { subscriber = c; }
    void completeMoveToCurrentLocation(Location l) {
        CallbackContext pending = moveToCurrentLocationCallback;
        cancelMoveToCurrentLocation(); pending.success();
    }
    void fix() {
        latestRecenterLocation = new Location();
        if (moveToCurrentLocationCallback != null) completeMoveToCurrentLocation(latestRecenterLocation);
    }
    /*METHODS*/
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        Main settings = new Main();
        View original = settings.mapView;
        settings.publishLocationAvailability();
        settings.fusedLocationCallback = new Object();
        settings.onPause(false);
        settings.serviceProblem = "MAPBOX_LOCATION_DISABLED";
        settings.publishLocationAvailability();
        check(settings.stops == 1);
        settings.serviceProblem = null;
        settings.publishLocationAvailability();
        check(settings.events.equals(Arrays.asList(true, false)));
        settings.onResume(false);
        settings.publishLocationAvailability();
        check(settings.events.equals(Arrays.asList(true, false, true)));
        settings.serviceProblem = "MAPBOX_LOCATION_PERMISSION_DENIED";
        settings.publishLocationAvailability();
        settings.onPause(false);
        settings.onResume(false);
        settings.serviceProblem = null;
        settings.locationWaitHandler.fire();
        check(settings.events.equals(Arrays.asList(true, false, true, false, true)));
        check(settings.mapView == original);
        settings.locationSubscriptionReady = true;
        CallbackContext stalled = new CallbackContext();
        settings.startMoveToCurrentLocation(stalled);
        settings.locationWaitHandler.fire();
        check(settings.recenterTimedOut && stalled.errors == 1);
        CallbackContext retry = new CallbackContext();
        settings.startMoveToCurrentLocation(retry);
        check(settings.stops == 2 && !settings.recenterTimedOut);
        settings.fix();
        check(retry.successes == 1);
        System.out.println("Settings resume, delayed availability and stalled subscription retry passed");
        Main p = new Main(); CallbackContext a = new CallbackContext();
        p.startMoveToCurrentLocation(a); p.subscriber.ready();
        check(a.successes == 0 && a.errors == 0);
        p.fix(); p.locationWaitHandler.fire();
        check(a.successes == 1 && a.errors == 0);

        CallbackContext cached = new CallbackContext();
        p.startMoveToCurrentLocation(cached); p.subscriber.ready();
        check(cached.successes == 1 && p.locationWaitHandler.work.isEmpty());

        p.latestRecenterLocation = null;
        CallbackContext timeout = new CallbackContext();
        p.startMoveToCurrentLocation(timeout); p.subscriber.ready(); p.locationWaitHandler.fire();
        check(timeout.errors == 1 && timeout.message.equals("MAPBOX_LOCATION_TIMEOUT"));
        p.fix(); check(timeout.successes == 0);

        p.latestRecenterLocation = null;
        CallbackContext failed = new CallbackContext();
        p.startMoveToCurrentLocation(failed); p.subscriber.failed("MAPBOX_LOCATION_SUBSCRIPTION_FAILED");
        p.locationWaitHandler.fire();
        check(failed.errors == 1 && failed.message.equals("MAPBOX_LOCATION_SUBSCRIPTION_FAILED"));

        CallbackContext old = new CallbackContext(), next = new CallbackContext();
        p.startMoveToCurrentLocation(old); LocationStartCallback stale = p.subscriber;
        p.startMoveToCurrentLocation(next); stale.failed("old failure");
        check(old.errors == 1 && old.message.equals("MAPBOX_LOCATION_REQUEST_SUPERSEDED"));
        check(next.errors == 0); p.subscriber.ready(); p.fix();
        check(next.successes == 1 && old.successes == 0);

        p.latestRecenterLocation = null;
        CallbackContext closed = new CallbackContext();
        p.startMoveToCurrentLocation(closed); stale = p.subscriber;
        p.sessionGeneration++; closed.error("MAPBOX_OPERATION_CANCELLED");
        p.cancelMoveToCurrentLocation(); stale.ready(); stale.failed("late"); p.locationWaitHandler.fire();
        check(closed.errors == 1 && closed.successes == 0);

        CallbackContext permission = new CallbackContext();
        p.serviceProblem = "MAPBOX_LOCATION_PERMISSION_DENIED";
        p.startMoveToCurrentLocation(permission);
        check(permission.errors == 1 && p.locationWaitHandler.work.isEmpty());
        System.out.println("Shared recenter wait and cancellation checks passed");
    }
}
'''.replace('/*METHODS*/', '\n'.join(method(s) for s in (
    '    public void onResume(',
    '    public void onPause(',
    '    protected void publishLocationAvailability(',
    '    private void startMoveToCurrentLocation(',
    '    private void unregisterMoveToCurrentLocation(',
    '    private void cancelMoveToCurrentLocation(')))
with tempfile.TemporaryDirectory() as temp:
    root = Path(temp)
    file = root / 'Main.java'
    file.write_text(host)
    subprocess.run(['javac', '-d', temp, str(file)], check=True)
    subprocess.run(['java', '-cp', temp, 'Main'], check=True)

