// Keeps the Android and iOS GPS jitter filters in step. Their behaviour is checked by
// running each one against tests/fixtures/location-scenarios.txt (LocationJitterFilterTest.java
// and location-filter-main.swift in CI); this checks the source so that a threshold changed
// on one platform only, or a payload field added to one bridge only, fails fast in npm test.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');

const javaFilter = fs.readFileSync('src/android/LocationJitterFilter.java', 'utf8');
const swiftFilter = fs.readFileSync('src/ios/LocationJitterFilter.swift', 'utf8');
const android = fs.readFileSync('src/android/MapboxPluginEntry.java', 'utf8');
const iosBase = fs.readFileSync('src/ios/MapboxPlugin.swift', 'utf8');
const iosParity = fs.readFileSync('src/ios/MapboxPluginParity.swift', 'utf8');
const fixture = fs.readFileSync('tests/fixtures/location-scenarios.txt', 'utf8');

const number = (text) => Number(text.replace(/_/g, '').replace(/L$/, ''));

function javaProfiles() {
  const profiles = {};
  const pattern = /static final Profile \w+ = new Profile\("(\w+)", ([^)]*)\);/g;
  for (const match of javaFilter.matchAll(pattern)) {
    profiles[match[1]] = match[2].split(',').map((value) => number(value.trim()));
  }
  return profiles;
}

function swiftProfiles() {
  const profiles = {};
  const pattern = /static let \w+ = Profile\(name: "(\w+)", ([^)]*)\)/g;
  for (const match of swiftFilter.matchAll(pattern)) {
    profiles[match[1]] = match[2].split(',').map((field) => number(field.split(':')[1].trim()));
  }
  return profiles;
}

test('both platforms use the same three tracking profiles with identical thresholds', () => {
  const java = javaProfiles();
  const swift = swiftProfiles();
  assert.deepStrictEqual(Object.keys(java).sort(), ['cycling', 'driving', 'walking']);
  assert.deepStrictEqual(swift, java);
  // The walking profile is what stops "50 km/h while sitting in my room".
  const [maxAccuracy, maxSpeed, , , , exitFixes] = java.walking;
  assert.ok(maxAccuracy <= 25 && maxSpeed <= 10 && exitFixes >= 2);
});

test('both platforms share the filter constants and decision codes', () => {
  for (const [javaName, swiftName] of [
    ['SPEED_ACCURACY_LIMIT_MPS', 'speedAccuracyLimitMps'],
    ['DOPPLER_EXIT_FIXES', 'dopplerExitFixes'],
    ['DISPLAY_SPEED_FLOOR_MPS', 'displaySpeedFloorMps'],
    ['FUTURE_TOLERANCE_MS', 'futureToleranceMs'],
    ['GOOD_ACCURACY_METERS', 'goodAccuracyMeters'],
    ['EARTH_RADIUS_METERS', 'earthRadiusMeters'],
  ]) {
    const javaValue = javaFilter.match(new RegExp(`${javaName} = ([0-9_.]+)L?;`))[1];
    const swiftValue = swiftFilter.match(new RegExp(`${swiftName}(?:: \\w+)? = ([0-9_.]+)`))[1];
    assert.strictEqual(number(swiftValue), number(javaValue), javaName);
  }
  const javaCodes = [...javaFilter.matchAll(/^\s+[A-Z_]+\("([a-z-]+)"\)[,;]/gm)].map((m) => m[1]).sort();
  const swiftCodes = [...swiftFilter.matchAll(/^\s+case \w+ = "([a-z-]+)"/gm)].map((m) => m[1]).sort();
  assert.strictEqual(javaCodes.length, 11);
  assert.deepStrictEqual(swiftCodes, javaCodes);
  const used = new Set([...fixture.matchAll(/=> ([a-z-]+)/g)].map((m) => m[1]));
  for (const code of javaCodes) assert.ok(used.has(code), `fixture exercises ${code}`);
  assert.doesNotMatch(fixture, /^fix .*=> \?/m, 'every fixture expectation is resolved');
});

test('the location payload has the same fields on both platforms', () => {
  const javaPayload = android.split('private JSONObject locationPayload(')[1].split('return payload;')[0];
  const swiftPayload = iosParity.split('private func sendLocationPayload(')[1].split('let result:')[0];
  const javaKeys = [...javaPayload.matchAll(/payload\.put\("(\w+)"/g)].map((m) => m[1]).sort();
  const swiftKeys = [...swiftPayload.matchAll(/^\s+"(\w+)":/gm)].map((m) => m[1]).sort();
  assert.deepStrictEqual(swiftKeys, javaKeys);
  for (const key of ['speed', 'speedAccuracy', 'filtered', 'gpsStatus', 'approximate', 'rawLatitude', 'moving', 'trackingProfile']) {
    assert.ok(javaKeys.includes(key), key);
  }
});

test('raw fixes never reach the dot, camera or path on either platform', () => {
  // Android: the shared stream filters every fix before anything else sees it.
  const stream = android.split('private void ensureLocationUpdates(')[1].split('private void stopSharedLocationUpdates(')[0];
  assert.ok(stream.indexOf('handleFilteredLocation(location);') < stream.indexOf('sendLocationAccuracyUpdate(location);'));
  assert.doesNotMatch(stream, /pathPoints\.add|smoothedLocationProvider\.updateLocation/);
  // iOS: the dot is fed by the filter through a custom data model, not AppleLocationProvider fixes.
  assert.match(iosBase, /mapView\.location\.dataModel = model/);
  assert.match(iosBase, /location: filteredPuckLocations\.filter/);
  const callback = iosBase.split('func locationManager(_ manager: CLLocationManager, didUpdateLocations')[1].split('func locationNowMs()')[0];
  assert.match(callback, /handleFilteredLocation\(location\)/);
  assert.doesNotMatch(callback, /pathPoints\.append|setCamera/);
  assert.doesNotMatch(iosParity, /locationSmoothingFactor|smoothedTrackingCoordinate/);
});

test('trackingProfile is validated before tracking or recording starts', () => {
  assert.match(android, /if \(!applyTrackingProfile\(options, callback\)\) return;\s*startUserTracking\(callback\);/);
  const androidStart = android.split('private void startPathTracking(')[1].split('private void stopPathTracking(')[0];
  assert.ok(androidStart.indexOf('applyTrackingProfile(') < androidStart.indexOf('isPathTrackingActive = true'));
  assert.match(iosBase, /guard self\.applyTrackingProfile\(options, command\) else \{ return \}\s*self\.startUserTracking\(command\)/);
  const iosStart = iosBase.split('func startPathTracking(command:')[1].split('func stopPathTracking(command:')[0];
  assert.ok(iosStart.indexOf('applyTrackingProfile(') < iosStart.indexOf('self.isPathTrackingActive = true'));
});
