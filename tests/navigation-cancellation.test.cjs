const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

function host(platform) {
  const calls = [];
  const context = { module: { exports: {} }, window: { cordova: { platformId: platform } },
    require(name) {
      if (name === './AndroidTouchRegions') return () => ({ ready: Promise.resolve(), stop() {} });
      assert.equal(name, 'cordova/exec');
      return (ok, fail, service, action, args) => calls.push({ ok, fail, action, args });
    } };
  vm.runInNewContext(fs.readFileSync('www/MapboxPlugin.js', 'utf8'), context);
  return { api: context.module.exports, calls };
}

function expectOverview(calls) {
  const camera = calls.pop();
  assert.equal(camera.action, 'setCamera');
  assert.deepEqual({ ...camera.args[0] }, { zoom: 5 });
  camera.ok();
}

for (const blockFirst of [true, false]) {
  test('README GPS block updates OutSystems across Settings, early mount=' + blockFirst, async () => {
    const { api, calls } = host('android');
    const window = Object.assign(new EventTarget(), {
      MapboxPlugin: api, innerWidth: 400, innerHeight: 800, devicePixelRatio: 2
    });
    const progress = [];
    const readme = fs.readFileSync('README.md', 'utf8');
    const run = (heading, extra = {}) => vm.runInNewContext(
      readme.split('### ' + heading)[1].split('```javascript')[1].split('```')[0],
      { window, Event, $parameters: { Latitude: 12, Longitude: 77, Zoom: 18,
        UseMinZoom: true, MinZoom: 3, UseMaxZoom: true, MaxZoom: 19 },
        $actions: { UpdateGPSAccuracy: (...values) => progress.push(values) }, ...extra });
    if (blockFirst) run('GPS block OnReady');
    const initialized = new Promise(($resolve, $reject) =>
      run('Screen OnReady', { $resolve, $reject }));
    await new Promise(resolve => setImmediate(resolve));
    const initial = calls.shift();
    assert.equal(initial.action, 'initialize');
    assert.equal(initial.args[0].minZoom, 3);
    assert.equal(initial.args[0].maxZoom, 19);
    initial.ok({ status: 'initialized' });
    await initialized;
    run('Screen action after InitializeMap');
    if (!blockFirst) run('GPS block OnReady');
    const availability = calls.find(c => c.action === 'registerLocationAvailabilityCallback');
    availability.ok({ available: false });
    assert.deepEqual(progress.at(-1), [-1, 0]);
    availability.ok({ available: true });
    const accuracy = calls.find(c => c.action === 'registerLocationAccuracyCallback');
    accuracy.ok({ accuracy: 7, gpsStatus: 'good' });
    assert.deepEqual(progress.at(-1), [7, 90]);
    accuracy.ok({ accuracy: 7, gpsStatus: 'lost' });
    assert.deepEqual(progress.at(-1), [-1, 0]);
    run('GPS block OnDestroy');
    accuracy.ok({ accuracy: 3, gpsStatus: 'good' });
    assert.deepEqual(progress.at(-1), [-1, 0]);
  });
}

for (const platform of ['android', 'ios']) {
  for (const blockFirst of [true, false]) {
    test(platform + ': GPS block and recenter share one stream across Settings, block first=' + blockFirst, async () => {
      const { api, calls } = host(platform);
      const readings = [], centered = [];
      const init = api.initialize({ zoom: 18, minZoom: 3, maxZoom: 19 });
      calls.shift().ok({ status: 'initialized' });
      await init;
      calls.length = 0;
      const block = () => api.onLocationAccuracyChanged(data => readings.push(data.accuracy));
      const center = () => api.autoCenterWhenAvailable({
        zoom: 18, onAccuracyChanged: data => centered.push(data && data.accuracy)
      });
      let stop = blockFirst ? block() : center();
      const availability = calls[0];
      availability.ok({ available: false });
      if (blockFirst) center(); else stop = block();
      assert.deepEqual(calls.map(c => c.action), ['registerLocationAvailabilityCallback']);
      assert.deepEqual(readings, [-1]);
      for (const meters of [8, 4]) {
        availability.ok({ available: true });
        availability.ok({ available: true });
        const [accuracy, enable] = calls.slice(-2);
        assert.equal(accuracy.action, 'registerLocationAccuracyCallback');
        assert.equal(enable.action, 'enableUserLocation');
        enable.ok();
        await Promise.resolve();
        const move = calls.at(-1);
        assert.equal(move.action, 'moveToCurrentLocation');
        assert.equal(move.args[0].zoom, 18);
        accuracy.ok({ accuracy: meters });
        move.ok({ accuracy: 99 });
        await new Promise(resolve => setImmediate(resolve));
        if (meters === 8) {
          availability.ok({ available: false });
          accuracy.ok({ accuracy: 100 });
        } else {
          stop();
          accuracy.ok({ accuracy: 2 });
        }
      }
      assert.deepEqual(readings, [-1, 8, -1, 4]);
      assert.deepEqual(centered, [null, 8, null, 4, 2]);
      assert.equal(calls.length, 7);
    });
  }

  test(platform + ': separate GPS block gets the recenter fix when the stream starts late', async () => {
    const { api, calls } = host(platform);
    const readings = [];
    api.autoCenterWhenAvailable({ zoom: 18, preserveCameraWhenUnavailable: true });
    api.onLocationAccuracyChanged(data => readings.push(data.accuracy));
    calls[0].ok({ available: true });
    calls.find(c => c.action === 'enableUserLocation').ok();
    await Promise.resolve();
    calls.at(-1).ok({ accuracy: 12 });
    await new Promise(resolve => setImmediate(resolve));
    calls.find(c => c.action === 'registerLocationAccuracyCallback').ok({ accuracy: 6 });
    assert.deepEqual(readings, [12, 6]);
  });
  test(platform + ': denial preserves camera, grant starts accuracy and recenters once', async () => {
    const { api, calls } = host(platform);
    const updates = [];
    api.autoCenterWhenAvailable({ zoom: 15, preserveCameraWhenUnavailable: true,
      onAccuracyChanged: data => updates.push(data) });
    const listener = calls[0];
    listener.ok({ available: false });
    assert.deepEqual(updates, [null]);
    assert.equal(calls.length, 1);
    listener.ok({ available: true });
    listener.ok({ available: true });
    assert.equal(calls[1].action, 'registerLocationAccuracyCallback');
    assert.equal(calls[2].action, 'enableUserLocation');
    calls[2].ok();
    await Promise.resolve();
    assert.equal(calls[3].action, 'moveToCurrentLocation');
    assert.deepEqual({ ...calls[3].args[0] }, { zoom: 15, automatic: true });
    calls[3].ok({ accuracy: 7 });
    await new Promise(resolve => setImmediate(resolve));
    listener.ok({ available: false });
    calls[1].ok({ accuracy: 12 });
    assert.deepEqual(updates, [null, { accuracy: 7 }, null]);
    assert.equal(calls.length, 4);
  });
  test(platform + ': no fix falls back to zoom 5 even with an explicit initial zoom', async () => {
    const { api, calls } = host(platform);
    const init = api.initialize({ zoom: 14 });
    calls.at(-1).ok({ status: 'initialized' });
    await init;
    api.autoCenterWhenAvailable({ zoom: 15 });
    calls.at(-1).ok({ available: true });
    calls.at(-1).ok();
    await Promise.resolve();
    assert.equal(calls.at(-1).action, 'moveToCurrentLocation');
    calls.at(-1).fail('MAPBOX_LOCATION_TIMEOUT');
    await new Promise(resolve => setImmediate(resolve));
    expectOverview(calls);
  });

  test(platform + ': restore progress from recenter fix and recover failed accuracy stream', async () => {
    const { api, calls } = host(platform);
    const updates = [];
    api.autoCenterWhenAvailable({ zoom: 15 }, data => assert.fail(data));
    // Use a fresh session with a progress listener.
    const init = api.initialize({});
    calls.at(-1).ok({ status: 'initialized' });
    await init;
    api.autoCenterWhenAvailable({ zoom: 15, onAccuracyChanged: data => updates.push(data && data.accuracy) });
    const listener = calls.at(-1);
    listener.ok({ available: true });
    calls.at(-2).ok({ accuracy: 6 });
    calls.at(-1).ok();
    await Promise.resolve();
    calls.at(-1).ok({ accuracy: 25 });
    await new Promise(resolve => setImmediate(resolve));
    assert.deepEqual(updates, [6]);
    listener.ok({ available: false });
    expectOverview(calls);
    listener.ok({ available: true });
    calls.at(-2).fail('MAPBOX_LOCATION_DISABLED');
    calls.at(-1).ok();
    await Promise.resolve();
    calls.at(-1).ok({ accuracy: 12 });
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(calls.at(-1).action, 'registerLocationAccuracyCallback');
    calls.at(-1).ok({ accuracy: 7 });
    assert.deepEqual(updates, [6, null, 12, 7]);
  });

  test(platform + ': automatic accuracy listener resumes after GPS is restored', async () => {
    const { api, calls } = host(platform);
    const updates = [];
    api.autoCenterWhenAvailable({ zoom: 15, onAccuracyChanged: data => updates.push(data) });
    const listener = calls[0];
    listener.ok({ available: false });
    expectOverview(calls);
    assert.equal(calls.length, 1);
    listener.ok({ available: true });
    listener.ok({ available: true });
    assert.equal(calls[1].action, 'registerLocationAccuracyCallback');
    calls[1].ok({ accuracy: 8 });
    calls[2].ok();
    await Promise.resolve();
    assert.equal(calls[3].action, 'moveToCurrentLocation');
    assert.deepEqual({ ...calls[3].args[0] }, { zoom: 15, automatic: true });
    listener.ok({ available: false });
    expectOverview(calls);
    calls[1].ok({ accuracy: 99 });
    listener.ok({ available: true });
    assert.equal(calls[4].action, 'registerLocationAccuracyCallback');
    calls[1].ok({ accuracy: 98 });
    calls[4].ok({ accuracy: 4 });
    const closing = api.close();
    calls.at(-1).ok();
    await closing;
    calls[4].ok({ accuracy: 5 });
    assert.deepEqual(updates, [null, { accuracy: 8 }, null, { accuracy: 4 }]);
  });

  test(platform + ': auto center once per availability transition, without camera tracking', async () => {
    const { api, calls } = host(platform);
    const errors = [];
    api.autoCenterWhenAvailable({ zoom: 15 }, e => errors.push(e));
    api.autoCenterWhenAvailable({ zoom: 15 });
    const listener = calls[0];
    assert.equal(listener.action, 'registerLocationAvailabilityCallback');
    listener.ok({ available: false });
    expectOverview(calls);
    listener.ok({ available: false });
    assert.equal(calls.length, 1);
    listener.ok({ available: true });
    listener.ok({ available: true });
    assert.equal(calls.length, 2);
    assert.equal(calls[1].action, 'enableUserLocation');
    calls[1].ok();
    await Promise.resolve();
    assert.equal(calls[2].action, 'moveToCurrentLocation');
    assert.equal(calls[2].args[0].zoom, 15);
    calls[2].fail('MAPBOX_LOCATION_DISABLED');
    listener.ok({ available: false });
    expectOverview(calls);
    listener.ok({ available: true });
    assert.equal(calls[3].action, 'enableUserLocation');
    listener.ok({ available: false });
    expectOverview(calls);
    calls[3].ok();
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(calls.length, 4);
    assert.deepEqual(errors, []);
    const closing = api.close();
    calls.at(-1).ok();
    await closing;
    listener.ok({ available: true });
    assert.equal(calls.length, 5);
  });

  test(`${platform}: navigate away with location pending, then reopen without stale delivery`, async () => {
    const { api, calls } = host(platform);
    const first = api.initialize({});
    calls.at(-1).ok({ status: 'initialized' });
    await first;
    const oldClosed = calls.at(-1);
    const location = api.moveToCurrentLocation({});
    const oldLocation = calls.at(-1);
    const cancelled = assert.rejects(location, error => {
      assert.equal(error, 'MAPBOX_OPERATION_CANCELLED');
      return api.isCancellationError(error);
    });
    const close = api.close();
    calls.at(-1).ok();
    await close;
    await cancelled;
    const reopened = api.initialize({});
    calls.at(-1).ok({ status: 'initialized' });
    await reopened;
    const nextLocation = api.moveToCurrentLocation({});
    const current = calls.at(-1);
    oldClosed.ok();
    oldLocation.fail('MAPBOX_LOCATION_FAILED');
    oldLocation.ok({ latitude: 0, longitude: 0 });
    current.ok({ latitude: 12, longitude: 77 });
    assert.deepEqual(await nextLocation, { latitude: 12, longitude: 77 });
  });

  test(`${platform}: reinitialization cancels the old request with its action`, async () => {
    const { api, calls } = host(platform);
    const first = api.initialize({});
    const cancelled = assert.rejects(first, error =>
      api.isCancellationError(error) && error === 'MAPBOX_OPERATION_CANCELLED');
    const next = api.initialize({});
    calls.at(-1).ok({ status: 'initialized' });
    await next;
    await cancelled;
  });
}

test('native cancellation codes are passed on, genuine location failures are preserved', async () => {
  const { api, calls } = host('android');
  for (const message of ['MAPBOX_OPERATION_CANCELLED', 'MAPBOX_LOCATION_REQUEST_CANCELLED',
    'MAPBOX_LOCATION_REQUEST_SUPERSEDED']) {
    const request = api.moveToCurrentLocation({});
    const rejected = assert.rejects(request, error =>
      api.isCancellationError(error) && error === message);
    calls.at(-1).fail(message);
    await rejected;
    assert.equal(api.isCancellationError(message), true);
  }
  for (const message of ['MAPBOX_LOCATION_FAILED', 'MAPBOX_LOCATION_PERMISSION_DENIED',
    'MAPBOX_LOCATION_DISABLED', 'MAPBOX_MAP_NOT_INITIALIZED']) {
    const request = api.moveToCurrentLocation({});
    const rejected = assert.rejects(request, error => error === message && !api.isCancellationError(error));
    calls.at(-1).fail(message);
    await rejected;
  }
  assert.equal(api.isCancellationError(null), false);
  assert.equal(api.isCancellationError({}), false);
});

test('callback-based APIs receive the cancellation code without a success callback', () => {
  const { api, calls } = host('ios');
  let success = 0, failure;
  api.getMapboxVersion(() => success++, error => { failure = error; });
  calls.at(-1).fail('MAPBOX_OPERATION_CANCELLED');
  assert.equal(success, 0);
  assert.equal(failure, 'MAPBOX_OPERATION_CANCELLED');
  assert.equal(api.isCancellationError(failure), true);
});
