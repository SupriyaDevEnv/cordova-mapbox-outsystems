// Badge markers: round, centred labels (START / END on a track) that never take taps.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

const android = fs.readFileSync('src/android/MapboxPluginEntry.java', 'utf8');
const androidIcons = fs.readFileSync('src/android/MarkerIcons.java', 'utf8');
const ios = fs.readFileSync('src/ios/MapboxPlugin.swift', 'utf8');
const iosIcons = fs.readFileSync('src/ios/MarkerIcons.swift', 'utf8');

function host() {
  const calls = [];
  const context = { module: { exports: {} }, require() {
    return (ok, fail, service, action, args) => { calls.push({ action, args }); ok({ id: args[0].id }); };
  } };
  vm.runInNewContext(fs.readFileSync('www/MapboxPlugin.js', 'utf8'), context);
  return { api: context.module.exports, calls };
}

test('addMarker forwards a valid badge unchanged', async () => {
  const { api, calls } = host();
  for (const badge of [
    { text: 'START', backgroundColor: '#2E7D32' },
    { text: 'END', backgroundColor: '#1E88E5', textColor: '#FFFFFF', borderColor: '#FFFFFFCC' },
    { text: '12 KM\nDONE' },
    { text: '  END  ', backgroundColor: null },
    { text: 'ABCDEFGHIJKL' },
  ]) {
    await api.addMarker({ id: 'track-end-1', latitude: 1, longitude: 2, badge });
    assert.deepEqual(calls.at(-1).args[0].badge, badge);
    assert.equal(calls.at(-1).action, 'addMarker');
  }
});

test('addMarker rejects an invalid badge before reaching native code', async () => {
  for (const badge of [
    {},                                     // no text
    { text: '' },
    { text: '   ' },
    { text: 'ABCDEFGHIJKLM' },              // 13 characters
    { text: 'A\nB\nC' },                    // more than two lines
    { text: 'A\r\nB' },
    { text: 42 },
    { text: 'END', backgroundColor: 'blue' },
    { text: 'END', textColor: '#FFF' },
    { text: 'END', borderColor: 7 },
    'START',
    ['START'],
  ]) {
    const { api, calls } = host();
    await assert.rejects(api.addMarker({ id: 'x', latitude: 1, longitude: 2, badge }),
      (code) => code === 'MAPBOX_INVALID_BADGE', JSON.stringify(badge));
    assert.equal(calls.length, 0);
  }
});

test('markers without a badge are unchanged', async () => {
  const { api, calls } = host();
  await api.addMarker({ id: 'pin', latitude: 1, longitude: 2, isFind: true });
  assert.deepEqual(Object.keys(calls[0].args[0]).sort(), ['id', 'isFind', 'latitude', 'longitude']);
  await api.addMarker({ id: 'pin', latitude: 1, longitude: 2, badge: null });
  assert.equal(calls.length, 2);
});

test('both platforms validate the badge with the same rules', () => {
  assert.match(android, /readBadge\(options\.optJSONObject\("badge"\)\)[\s\S]*MAPBOX_INVALID_BADGE/);
  assert.match(ios, /self\.badgeOption\(rawBadge\)[\s\S]*MAPBOX_INVALID_BADGE/);
  assert.equal(androidIcons.match(/BADGE_MAX_TEXT = (\d+)/)[1], '12');
  assert.equal(iosIcons.match(/badgeMaxText = (\d+)/)[1], '12');
  // Java counts UTF-16 units; iOS must count the same way.
  assert.match(ios, /text\.utf16\.count <= MarkerIcons\.badgeMaxText/);
  // At most one line break, no carriage return.
  assert.match(android, /text\.indexOf\('\\r'\) >= 0 \|\| text\.indexOf\('\\n'\) != text\.lastIndexOf\('\\n'\)/);
  assert.match(ios, /contains\("\\r"\)[\s\S]{0,80}\$0 == "\\n" \}\)\.count <= 1/);
  for (const key of ['backgroundColor', 'textColor', 'borderColor']) {
    assert.ok(android.includes(`"${key}"`) && ios.includes(`"${key}"`), key);
  }
});

test('badges are drawn centred at the pin scale on both platforms', () => {
  assert.match(android, /style\.badge != null[\s\S]{0,400}IconAnchor\.CENTER/);
  assert.match(ios, /if let badge = style\.badge[\s\S]{0,300}iconAnchor = \.center/);
  for (const source of [androidIcons, iosIcons]) {
    assert.match(source, /[Bb]adge_?[Ss]ize:?\s*(?:CGFloat\s*)?=\s*72/i);
  }
});

test('badges never take taps on either platform', () => {
  // Android: the annotation listener lets the tap through and the map hit-test skips badges.
  assert.match(android, /tapped\.badge != null\)\s*\{[\s\S]{0,120}return false;/);
  assert.match(android, /entryStyle\.badge != null\)\s*\{\s*continue;/);
  // iOS: the tap handler lets the tap through and the hit-test skips badges.
  assert.match(ios, /if isBadge \{ return false \}/);
  assert.match(ios, /for \(id, marker\) in markers where markerStyles\[id\]\?\.badge == nil/);
});
