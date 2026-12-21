const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const root = path.join(__dirname, '..');
const android = fs.readFileSync(path.join(root, 'src/android/MapboxPluginEntry.java'), 'utf8');
const ios = fs.readFileSync(path.join(root, 'src/ios/MapboxPlugin.swift'), 'utf8');

function bridge() {
  const calls = [];
  const context = { module: { exports: {} }, require() {
    return (ok, fail, service, action, args) => { calls.push({ action, args }); ok({}); };
  }};
  vm.runInNewContext(fs.readFileSync(path.join(root, 'www/MapboxPlugin.js'), 'utf8'), context);
  return { api: context.module.exports, calls };
}

const points = [{ lat: 1, lon: 1 }, { lat: 2, lon: 2 }, { lat: 3, lon: 3 }];

test('loadPath forwards style and segments given on the path object', async () => {
  const { api, calls } = bridge();
  const segments = [{ startIndex: 0, endIndex: 1 }];
  await api.loadPath({ points, lineColor: '#327bf0', lineWidth: 5, lineOpacity: 0.5, segments });
  const sent = calls[0].args[0];
  assert.equal(sent.lineColor, '#327bf0');
  assert.equal(sent.lineWidth, 5);
  assert.equal(sent.lineOpacity, 0.5);
  assert.deepEqual(sent.segments, segments);
  assert.equal(sent.points.length, 3);
});

test('loadPath second argument wins over the path object', async () => {
  const { api, calls } = bridge();
  await api.loadPath({ points, lineColor: '#111111' }, { lineColor: '#222222' });
  assert.equal(calls[0].args[0].lineColor, '#222222');
});

test('loadPath without style or segments sends only the points', async () => {
  const { api, calls } = bridge();
  await api.loadPath({ points });
  const sent = calls[0].args[0];
  assert.deepEqual(Object.keys(sent), ['points']);
});

test('both platforms report moving time and measure distance per segment', () => {
  const androidStop = android.split('private void stopPathTracking(')[1].split('private void pausePathTracking(')[0];
  assert.match(androidStop, /pathPausedTotalMs/);
  assert.match(androidStop, /segmentDistance\(segment\)/);
  assert.doesNotMatch(androidStop, /pathPoints\.get\(i - 1\)/);

  const iosStop = ios.split('func stopPathTracking(command:')[1].split('@objc(pausePathTracking:', 1)[0];
  assert.match(iosStop, /pathPausedTotal/);
  assert.match(iosStop, /for segment in self\.pathSegments/);
  assert.doesNotMatch(iosStop, /zip\(self\.pathPoints/);
});

test('pause and continue track paused time on both platforms', () => {
  const androidPause = android.split('private void pausePathTracking(')[1].split('private void continuePathTracking(')[0];
  const androidContinue = android.split('private void continuePathTracking(')[1].split('private void loadPath(')[0];
  assert.match(androidPause, /pathPauseStartMs = System\.currentTimeMillis\(\)/);
  assert.match(androidContinue, /pathPausedTotalMs \+=/);

  const iosPause = ios.split('func pausePathTracking(command:')[1].split('@objc(continuePathTracking:', 1)[0];
  const iosContinue = ios.split('func continuePathTracking(command:')[1].split('@objc(loadPath:', 1)[0];
  assert.match(iosPause, /self\.pathPauseStart = /);
  assert.match(iosContinue, /self\.pathPausedTotal \+=/);
});

test('loadPath draws one line per segment and show restores finished segments', () => {
  const androidLoad = android.split('private void loadPath(')[1].split('private void clearPaths(')[0];
  assert.match(androidLoad, /optJSONArray\("segments"\)/);
  assert.match(androidLoad, /drawSegmentAnnotations\(\)/);
  const androidVisibility = android.split('private void setPathVisibility(')[1].split('private void sendKeepCallback(')[0];
  assert.match(androidVisibility, /if \(!wasVisible\)[\s\S]*drawSegmentAnnotations\(\)/);

  const iosLoad = ios.split('func loadPath(command:')[1].split('@objc(clearPaths:', 1)[0];
  assert.match(iosLoad, /options\["segments"\]/);
  assert.match(iosLoad, /self\.drawSegmentAnnotations\(\)/);
  const iosVisibility = ios.split('func setPathVisibility(command:')[1].split('@objc(downloadOfflineRegion:', 1)[0];
  assert.match(iosVisibility, /if !wasVisible[\s\S]*self\.drawSegmentAnnotations\(\)/);
});

test('iOS path visibility accepts the "true"/"false" text OutSystems sends', () => {
  const visibility = ios.split('func setPathVisibility(command:')[1].split('@objc(downloadOfflineRegion:', 1)[0];
  assert.match(visibility, /boolOption\(options\["visible"\], defaultValue: true\)/);
  assert.doesNotMatch(visibility, /options\["visible"\] as\? Bool/);
});

test('loadPath forwards gradientColors from the path object or the second argument', async () => {
  const { api, calls } = bridge();
  const gradientColors = ['#2E7D32', '#9E9E9E', '#1E88E5'];
  await api.loadPath({ points, gradientColors });
  assert.deepEqual(calls[0].args[0].gradientColors, gradientColors);
  await api.loadPath({ points, gradientColors }, { gradientColors: ['#000000', '#FFFFFF80'] });
  assert.deepEqual(calls[1].args[0].gradientColors, ['#000000', '#FFFFFF80']);
  await api.loadPath({ points, gradientColors: null });
  assert.equal(calls.length, 3);
});

test('loadPath rejects an invalid gradient before reaching native code', async () => {
  for (const bad of [
    ['#2E7D32'],                                   // one colour is not a gradient
    Array(9).fill('#2E7D32'),                      // more than 8
    ['#2E7D32', 'green'],                          // names are not accepted
    ['#2E7D32', '#12345'],                         // wrong length
    ['#2E7D32', 42],                               // not text
    '#2E7D32,#1E88E5',                             // not a list
  ]) {
    const { api, calls } = bridge();
    await assert.rejects(api.loadPath({ points, gradientColors: bad }), (code) => code === 'MAPBOX_INVALID_GRADIENT');
    assert.equal(calls.length, 0, JSON.stringify(bad));
  }
});

test('both platforms validate gradientColors and draw TrackGradient pieces with round joins', () => {
  const androidLoad = android.split('private void loadPath(')[1].split('private void clearPaths(')[0];
  assert.match(androidLoad, /readGradientColors\(options\)[\s\S]*MAPBOX_INVALID_GRADIENT/);
  assert.match(android, /TrackGradient\.pieces\(segments, pathGradientColors\)/);
  assert.match(android, /setLineCap\(LineCap\.ROUND\)/);
  assert.equal((android.match(/withLineJoin\(LineJoin\.ROUND\)/g) || []).length, 3);

  const iosLoad = ios.split('func loadPath(command:')[1].split('@objc(clearPaths:', 1)[0];
  assert.match(iosLoad, /options\["gradientColors"\][\s\S]*MAPBOX_INVALID_GRADIENT/);
  assert.match(ios, /TrackGradient\.pieces\(segments, colors: colors\)/);
  assert.match(ios, /lineCap = \.round/);
  assert.equal((ios.match(/lineJoin = \.round/g) || []).length, 3);

  // Live tracking and a closed map go back to one colour.
  for (const source of [android, ios]) {
    assert.equal((source.match(/^\s+(?:self\.)?pathGradientColors = (?:null|nil);?$/gm) || []).length, 2);
  }
});

test('failed loadPath calls do not commit style or path state', () => {
  const androidLoad = android.split('private void loadPath(')[1].split('private void clearPaths(')[0];
  const androidCommit = androidLoad.indexOf('pathGradientColors = gradientColors');
  const androidValidate = androidLoad.indexOf('MAPBOX_PATH_TOO_FEW_VALID_POINTS');
  const androidManager = androidLoad.indexOf('MAPBOX_PATH_LAYER_UNAVAILABLE');
  assert.ok(androidCommit > androidValidate);
  assert.ok(androidCommit > androidManager);

  const iosLoad = ios.split('func loadPath(command:')[1].split('@objc(clearPaths:', 1)[0];
  const iosCommit = iosLoad.indexOf('self.pathGradientColors = gradientColors');
  const iosValidate = iosLoad.indexOf('MAPBOX_PATH_TOO_FEW_VALID_POINTS');
  const iosManager = iosLoad.indexOf('MAPBOX_PATH_LAYER_UNAVAILABLE');
  assert.ok(iosCommit > iosValidate);
  assert.ok(iosCommit > iosManager);
});

test('the gradient helpers share their limits on both platforms', () => {
  const javaHelper = fs.readFileSync(path.join(root, 'src/android/TrackGradient.java'), 'utf8');
  const swiftHelper = fs.readFileSync(path.join(root, 'src/ios/TrackGradient.swift'), 'utf8');
  assert.equal(javaHelper.match(/MAX_COLORS = (\d+)/)[1], swiftHelper.match(/maxColors = (\d+)/)[1]);
  assert.equal(javaHelper.match(/TARGET_PIECES = (\d+)/)[1], swiftHelper.match(/targetPieces = (\d+)/)[1]);
  const plugin = fs.readFileSync(path.join(root, 'plugin.xml'), 'utf8');
  assert.match(plugin, /src\/android\/TrackGradient\.java/);
  assert.match(plugin, /src\/ios\/TrackGradient\.swift/);
});

test('a segment needs two points to be drawn', () => {
  assert.match(android, /private void drawSegmentAnnotations\(\)[\s\S]*segment\.size\(\) < 2/);
  assert.match(ios, /for segment in pathSegments where segment\.count >= 2/);
});
