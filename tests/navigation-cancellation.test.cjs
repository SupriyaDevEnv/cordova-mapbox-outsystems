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

for (const platform of ['android', 'ios']) {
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
