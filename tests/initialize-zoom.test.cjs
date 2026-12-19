const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

// initialize sends a token-free copy of the options built inside the vm sandbox, so
// compare its contents in this realm rather than its identity or prototype.
function bridge() {
  const calls = [];
  const context = {
    module: { exports: {} },
    require(name) {
      assert.equal(name, 'cordova/exec');
      return (resolve, reject, service, action, args) => {
        calls.push({ service, action, args });
        resolve({ status: 'initialized' });
      };
    }
  };
  vm.runInNewContext(fs.readFileSync('www/MapboxPlugin.js', 'utf8'), context);
  return { api: context.module.exports, calls };
}

test('online browsing forwards a fixed camera and skips the startup permission request', async () => {
  const { api, calls } = bridge();
  const options = { latitude: 12.9716, longitude: 77.5946, zoom: 16, requestLocationOnInit: false };
  const result = await api.initialize(options);
  assert.equal(result.status, 'initialized');
  assert.deepEqual({ ...calls[0].args[0] }, options);
});

test('initialize preserves absent, null, and undefined bounds without inserting defaults', async () => {
  const { api, calls } = bridge();
  for (const options of [undefined, {}, { minZoom: null }, { maxZoom: null },
    { minZoom: null, maxZoom: null }, { minZoom: undefined, maxZoom: undefined }]) {
    await api.initialize(options);
    if (options) assert.deepEqual({ ...calls.at(-1).args[0] }, options);
    else assert.deepEqual(Object.keys(calls.at(-1).args[0]), []);
  }
});

test('initialize forwards one-sided, fractional, equal, and endpoint bounds unchanged', async () => {
  const { api, calls } = bridge();
  for (const options of [{ minZoom: 18 }, { maxZoom: 19.5 },
    { minZoom: 0, maxZoom: 25.5 }, { minZoom: 18, maxZoom: 18 },
    { minZoom: null, maxZoom: 0 }, { minZoom: 18.25, maxZoom: undefined }]) {
    await api.initialize(options);
    assert.equal(calls.at(-1).action, 'initialize');
    assert.deepEqual({ ...calls.at(-1).args[0] }, options);
  }
});

test('invalid bounds reject before reaching Cordova, including non-finite values before JSON serialization', async () => {
  const { api, calls } = bridge();
  for (const key of ['minZoom', 'maxZoom']) {
    for (const value of [NaN, Infinity, -Infinity, -0.01, 25.5001, '18', '', true, false, [], {}, new Number(18)]) {
      await assert.rejects(api.initialize({ [key]: value }), (e) => e === 'MAPBOX_INVALID_ZOOM');
    }
  }
  await assert.rejects(api.initialize({ minZoom: 19, maxZoom: 18 }), (e) => e === 'MAPBOX_INVALID_ZOOM_RANGE');
  assert.equal(calls.length, 0);
});

test('reinitializing without bounds does not retain previous options', async () => {
  const { api, calls } = bridge();
  await api.initialize({ minZoom: 18, maxZoom: 20 });
  await api.initialize({ zoom: 12 });
  assert.deepEqual({ ...calls[1].args[0] }, { zoom: 12 });
});

test('offline limits and defaults are unchanged', async () => {
  const { api, calls } = bridge();
  for (const name of ['downloadOfflineRegion', 'downloadOfflineRegionForRect']) {
    await api[name]({});
    await api[name]({ minZoom: 18, maxZoom: 18 });
    await assert.rejects(api[name]({ minZoom: 0, maxZoom: 25.5 }), (e) => e === 'MAPBOX_INVALID_OFFLINE_ZOOM');
  }
  assert.equal(calls.length, 4);
});

test('native source guards preserve optional bounds and enforce constraints before success', () => {
  const android = fs.readFileSync('src/android/MapboxPluginEntry.java', 'utf8');
  const ios = fs.readFileSync('src/ios/MapboxPlugin.swift', 'utf8');
  const a = android.split('private void initialize(')[1].split('private String getAccessToken')[0];
  const i = ios.split('func initialize(command:')[1].split('@objc(setCamera:')[0];
  assert.match(android, /if \(options\.isNull\(key\)\) return null/);
  assert.match(android, /value instanceof Number/);
  assert.match(android, /Double\.isNaN\(zoom\).*Double\.isInfinite\(zoom\).*zoom < 0.*zoom > 25\.5/);
  assert.match(ios, /value is NSNull/);
  assert.match(ios, /CFGetTypeID\(number\) != CFBooleanGetTypeID\(\)/);
  assert.match(ios, /number\.doubleValue\.isFinite/);
  assert.match(ios, /\(0\.\.\.25\.5\)\.contains\(number\.doubleValue\)/);
  for (const body of [a, i]) {
    assert.ok(body.indexOf('optionalCameraZoom') < body.indexOf('closeInternal()'));
    assert.match(body, /minZoom > maxZoom/);
    assert.match(body, /Ignoring conflicting zoom bounds/);
  }
  assert.match(a, /if \(!locationAvailable && \(minZoom != null \|\| maxZoom != null\)\)/);
  assert.match(a, /if \(minZoom != null\) bounds\.minZoom\(minZoom\)/);
  assert.match(a, /if \(maxZoom != null\) bounds\.maxZoom\(maxZoom\)/);
  assert.ok(a.indexOf('setBounds(') < a.indexOf('setCamera('));
  assert.match(a, /setBounds\(bounds\.build\(\)\)\.isError\(\)/);
  assert.ok(a.includes('double zoom = finiteOption(options, "zoom", locationAvailable ? 12.0 : 5.0);'));
  assert.match(i, /if !locationAvailable && \(minZoom != nil \|\| maxZoom != nil\)/);
  assert.match(i, /try mapView\.mapboxMap\.setCameraBounds/);
  assert.match(i, /maxZoom: maxZoom, minZoom: minZoom/);
  assert.ok(i.includes('let zoom = self.doubleOption(options["zoom"], defaultValue: locationAvailable ? 12 : 5)'));
  const availability = ios.split('private func locationServicesAvailable()')[1].split('\n    }')[0];
  assert.match(availability, /CLLocationManager\.locationServicesEnabled\(\)/);
  assert.match(availability, /authorizedWhenInUse.*authorizedAlways/);
  assert.ok(i.indexOf('setCameraBounds') < i.indexOf('setCamera(to: camera)'));
  assert.ok(i.indexOf('setCameraBounds') < i.indexOf('self.mapView = mapView'));
});

test('availability changes update online limits before notifying auto-center', () => {
  const android = fs.readFileSync('src/android/MapboxPluginEntry.java', 'utf8')
    .split('protected void publishLocationAvailability()')[1].split('protected String locationServiceProblem')[0];
  assert.match(android, /activeOfflineRegionStore == null && !offlineRegionCameraBoundsActive/);
  assert.match(android, /available \|\| initialCameraMinZoom == null \? 0\.0 : initialCameraMinZoom/);
  assert.match(android, /available \|\| initialCameraMaxZoom == null \? 25\.5 : initialCameraMaxZoom/);
  assert.match(android, /setBounds\(bounds\)[\s\S]*sendKeepCallback/);
  const ios = fs.readFileSync('src/ios/MapboxPlugin.swift', 'utf8').split('func updateLocationZoomBounds')[1];
  assert.match(ios, /activeOfflineRegionStore == nil,\s*!offlineRegionCameraBoundsActive/);
  assert.match(ios, /maxZoom: available \? 25\.5 : \(initialCameraMaxZoom/);
  assert.match(ios, /minZoom: available \? 0 : \(initialCameraMinZoom/);
  const listener = fs.readFileSync('src/ios/MapboxPluginPermissionParity.swift', 'utf8');
  assert.match(listener, /updateLocationZoomBounds\(available: available\)[\s\S]*sendKeepCallback/);
});
