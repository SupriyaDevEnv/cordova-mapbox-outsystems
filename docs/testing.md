# Testing

These checks complement the automated tests. Run them on physical Android and iOS devices with a fresh native build: publishing screen JavaScript alone does not update native code.

## Automated tests

From a development Git checkout, run `npm test` for the bridge and build-hook regressions. The `Native security regression tests` workflow also compiles/runs the Java and Swift input policy, executes the actual iOS empty-path method with a minimal host, and parses the iOS plugin sources. These checks do not replace device testing or a build of your consuming OutSystems application with its exact Cordova and Mapbox dependencies.

## Style loading

Verify slow/failed style loads, immediate layer toggles, close during loading, reopen and later style changes on both devices before UAT acceptance.

## Closing and reopening the map

On both platforms test: exit during initialization, permission prompts, marker downloads and pinch/pan; tap where the map used to be; reopen repeatedly with the same marker IDs; confirm no old events; confirm independent background tracking continues; and verify the rest of the WebView remains interactive.

## Touch routing

Keep existing OutSystems initialization JS, including `autoTouchRouting: false`, unchanged when map controls use `.map-control-btn`.

1. Tap each map control and verify its OutSystems action fires once. Pan, pinch and rotate in the map area between controls.
2. Start a drag on a control or an automatically discovered sheet and move outside its original bounds; verify the gesture stays with its starting target. Broad sheet discovery requires the default automatic mode.
3. Navigate away and back repeatedly, then close/reinitialize. Verify replacement buttons work, removed buttons leave no stale touch exclusions, and map/marker callbacks fire only for the current session.
4. Open/close overlays, scroll, and rotate the device. Verify control bounds update. For manual routing, call `setTouchableRects` and verify automatic updates stop until reinitialization.

The JavaScript regression suite exercises both platform configurations and lifecycle races with a simulated DOM/bridge. Native CI checks and device checks are separate; passing the JavaScript suite does not establish end-to-end device behavior.

## Removing markers

Add two markers (including an image marker), click both, remove one while its image is loading, and confirm only the remaining marker still produces clicks. Repeat removal, try an unknown ID and invalid IDs, then re-add the removed ID.

## Many marker photos

Load about 100 Waypoint markers with camera photos in one `loadMarkers` call. All pins should appear at once and photos fill in over the next seconds while the map stays usable. Remove one marker and clear the map while photos are still filling in: removed markers must not come back.

## GPS jitter and path quality

Automated: `LocationJitterFilterTest.java` and `location-filter-main.swift` run both platforms' filters against the same cases in `tests/fixtures/location-scenarios.txt`, `test-location-filter-wiring.py` runs the Android dot/path wiring, and `location-filter.test.cjs` (in `npm test`) keeps the two platforms' thresholds and payload fields identical. To add a case, write `=> ?` in the fixture and run the Java test with `--print`.

On at least one low-end Android phone and one iPhone, with `onLocationAccuracyChanged` showing `speed` and `gpsStatus`, and the decision log on (see README, GPS jitter filtering):

1. **Sitting still indoors, 5 minutes**, tracking and path recording on: the dot stays put, `speed` stays 0, and `stopPathTracking` returns one point.
2. **Slow walk** along a corridor or around a room: the path follows with points every few metres and no zig-zag.
3. **Walk with sharp 90° turns**: corners are kept to within one step.
4. **Basement, underpass or lift** for more than 15 s mid-walk: the path breaks into a new segment instead of a straight line, and `gpsStatus` goes `"lost"`, then back to `"good"`.
5. **Cold start**: switch location off and on, open the map and start recording at once. The dot settles without bouncing, and recording starts from the first good fix.
6. **Approximate location** (Android "Approximate", iOS Precise Location off): events report `approximate: true`.
7. **Driving** with `trackingProfile: "driving"`: one continuous segment. With `"walking"`, expect short segments.

## Long path recordings

Record for 30 minutes or more (or simulate over 1,000 GPS fixes). The line must stay continuous across the 500-point pieces, the map must not get slower, and hide/show, pause/continue and stop must show the whole line.

## Offline limits

Download with `wifiOnly: true` on mobile data and confirm no tiles download until Wi-Fi is available. Download 20 regions, then confirm a 21st fails with the limit message and re-downloading an existing region still works.
