const test = require('node:test');
const assert = require('node:assert');
const path = require('node:path');
const Module = require('node:module');

// Load www/MapboxPlugin.js with a fake cordova/exec that records calls.
function loadPlugin(respond) {
  const calls = [];
  const fakeExec = (success, error, service, action, args) => {
    calls.push({ action, args });
    if (respond) respond(action, args, success, error);
  };
  const file = path.join(__dirname, '..', 'www', 'MapboxPlugin.js');
  const originalLoad = Module._load;
  Module._load = function (request, parent, isMain) {
    if (request === 'cordova/exec') return fakeExec;
    return originalLoad.call(this, request, parent, isMain);
  };
  global.window = {};
  try {
    delete require.cache[file];
    return { api: require(file), calls };
  } finally {
    Module._load = originalLoad;
  }
}

test('initialize does not change the caller options and never sends a token', async () => {
  const { api, calls } = loadPlugin((action, args, ok) => ok({}));
  const options = { latitude: 1, longitude: 2, token: 'pk.should.not.send' };
  await api.initialize(options);
  assert.strictEqual(options.token, 'pk.should.not.send');
  const init = calls.find((c) => c.action === 'initialize');
  assert.ok(init);
  assert.strictEqual(init.args[0].token, undefined);
  assert.strictEqual(init.args[0].latitude, 1);
});

test('initialize rejects invalid zoom bounds before calling native code', async () => {
  const { api, calls } = loadPlugin();
  await assert.rejects(api.initialize({ minZoom: 'NaN' }), (e) => e === 'MAPBOX_INVALID_ZOOM');
  await assert.rejects(api.initialize({ minZoom: 10, maxZoom: 5 }), (e) => e === 'MAPBOX_INVALID_ZOOM_RANGE');
  await assert.rejects(api.initialize({ maxZoom: 30 }), (e) => e === 'MAPBOX_INVALID_ZOOM');
  assert.strictEqual(calls.filter((c) => c.action === 'initialize').length, 0);
});

test('ToggleOverlays forwards options to its native action', async () => {
  const { api, calls } = loadPlugin((action, args, ok) => ok({ groupId: args[0].groupId }));
  const options = { groupId: 'roads', visible: false };
  const result = await api.ToggleOverlays(options);

  assert.strictEqual(calls[0].action, 'ToggleOverlays');
  assert.strictEqual(calls[0].args[0], options);
  assert.strictEqual(result.groupId, 'roads');
});

test('ToggleMultipleOverlays sends a single batch and returns native results', async () => {
  const { api, calls } = loadPlugin((action, args, ok) => ok({ groups: args[0].overlays, reloaded: true }));
  const options = { overlays: [{ groupId: 'roads', visible: true }, { groupId: 'parks', visible: false }] };
  const result = await api.ToggleMultipleOverlays(options);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].action, 'ToggleMultipleOverlays');
  assert.deepEqual(result.groups, options.overlays);
  assert.equal(result.reloaded, true);
});

test('ToggleMultipleOverlays propagates native failures and cancellation', async () => {
  const { api } = loadPlugin((action, args, ok, fail) => fail('MAPBOX_OPERATION_CANCELLED'));
  await assert.rejects(api.ToggleMultipleOverlays({ overlays: [{ groupId: 'roads', visible: false }] }),
    error => error === 'MAPBOX_OPERATION_CANCELLED');
});

test('isCancellationError recognises the cancellation codes only', () => {
  const { api } = loadPlugin();
  assert.ok(api.isCancellationError('MAPBOX_OPERATION_CANCELLED'));
  assert.ok(api.isCancellationError('MAPBOX_LOCATION_REQUEST_CANCELLED'));
  assert.ok(api.isCancellationError('MAPBOX_LOCATION_REQUEST_SUPERSEDED'));
  assert.ok(api.isCancellationError('MAPBOX_DOWNLOAD_CANCELLED'));
  assert.ok(!api.isCancellationError('MAPBOX_LOCATION_PERMISSION_DENIED'));
  assert.ok(!api.isCancellationError(null));
});

test('native error codes reach the caller unchanged; anything else becomes a code', async () => {
  let reply = 'MAPBOX_LOCATION_REQUEST_SUPERSEDED';
  const { api } = loadPlugin((action, args, ok, fail) => fail(reply));
  await assert.rejects(api.moveToCurrentLocation({}), (error) => error === 'MAPBOX_LOCATION_REQUEST_SUPERSEDED');
  reply = 'Invalid action';
  await assert.rejects(api.getCamera(), (error) => error === 'MAPBOX_INVALID_ACTION');
  reply = 'Some text from an exception';
  await assert.rejects(api.getCamera(), (error) => error === 'MAPBOX_INTERNAL_ERROR');
});

test('close cancels pending operations', async () => {
  let pendingDone = false;
  const { api } = loadPlugin((action, args, ok) => {
    if (action === 'close') ok();
    // every other action stays pending
  });
  const pending = api.getCamera().catch((error) => { pendingDone = true; return error; });
  await api.close();
  const error = await pending;
  assert.ok(pendingDone);
  assert.ok(api.isCancellationError(error));
});

test('offline detail levels match the documented zooms', () => {
  const { api } = loadPlugin();
  assert.deepStrictEqual({ ...api.offlineDetailMaxZoom }, { low: 13, medium: 15, high: 16 });
});

test('initializeOffline requires a regionId and calls the native action', async () => {
  const { api, calls } = loadPlugin((action, args, ok) => ok({ status: 'ok' }));
  await assert.rejects(api.initializeOffline({}), (e) => e === 'MAPBOX_REGION_ID_REQUIRED');
  await assert.rejects(api.initializeOffline({ regionId: '   ' }), (e) => e === 'MAPBOX_REGION_ID_REQUIRED');
  assert.strictEqual(calls.length, 0);

  const options = { regionId: 'trail-42', inline: true, token: 'pk.x.y' };
  await api.initializeOffline(options);
  const call = calls.find((c) => c.action === 'initializeOffline');
  assert.ok(call);
  assert.strictEqual(call.args[0].regionId, 'trail-42');
  assert.strictEqual(call.args[0].behindWebView, true);
  assert.strictEqual(call.args[0].token, undefined);
  assert.strictEqual(options.behindWebView, undefined);
  assert.strictEqual(options.token, 'pk.x.y');
  assert.ok(!calls.some((c) => c.action === 'initialize'));
});

test('initializeOffline rejects invalid zoom bounds like initialize', async () => {
  const { api, calls } = loadPlugin();
  await assert.rejects(api.initializeOffline({ regionId: 'a', minZoom: 12, maxZoom: 3 }), (e) => e === 'MAPBOX_INVALID_ZOOM_RANGE');
  assert.strictEqual(calls.length, 0);
});
