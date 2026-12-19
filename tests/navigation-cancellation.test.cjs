const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

function host(platform) {
  const calls = [];
  const context = { module: { exports: {} }, window: { cordova: { platformId: platform } },
    require(name) {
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

for (const platform of ['android', 'ios']) {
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
