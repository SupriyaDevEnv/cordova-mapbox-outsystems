# Path Tracking API

Record a user's GPS movement as a live polyline on the map, pause and resume it, save the result, and replay it later. In the OutSystems app this powers **hunt tracking**: *start hunt*, *pause hunt*, *continue hunt*, *stop and save hunt*, *view past hunt*.

All functions live on `window.MapboxPlugin`, return a **Promise**, and behave identically on Android and iOS.

| Function | Purpose |
|---|---|
| [`startPathTracking(options)`](#startpathtrackingoptions) | Begin recording and drawing the trail |
| [`pausePathTracking()`](#pausepathtracking) | Stop collecting points; the session stays open |
| [`continuePathTracking()`](#continuepathtracking) | Resume after a pause in a new segment |
| [`stopPathTracking()`](#stoppathtracking) | End the session and return everything recorded |
| [`loadPath(options)`](#loadpathoptions) | Draw a previously saved path |
| [`clearPaths()`](#clearpaths) | Remove the drawn path from the map |
| [`setPathVisibility({ visible })`](#setpathvisibility-visible-) | Hide or show the path without deleting it |

---

## Lifecycle

```
            start
              │
              ▼
   ┌────► RECORDING ──pause──► PAUSED
   │          │                   │
   │          │                   │ continue
   │          │                   ▼
   │          │              (new segment)
   │          │                   │
   │          └───────────────────┘
   │          │
   │         stop (from RECORDING or PAUSED)
   │          ▼
   │        IDLE ──► result { points, distance, duration, segments }
   └────────────────── start again
```

Calls made in the wrong state **reject** with an error code (see [Errors](#errors)).

---

## Line styling

`startPathTracking` and `loadPath` accept the same three style options.

| Option | Type | Default | Rules |
|---|---|---|---|
| `lineColor` | string | `"#FF0000"` | `#RRGGBB` or `#RRGGBBAA` (the `#` is optional). Anything else falls back to red. |
| `lineWidth` | number | `3` | Pixels. Must be greater than 0; values above **30** are capped. Numeric strings such as `"5"` are accepted. |
| `lineOpacity` | number | `1` | `0` (invisible) to `1` (solid). Out-of-range values are clamped. |

```javascript
{ lineColor: "#1E88E5", lineWidth: 6, lineOpacity: 0.85 }   // blue, thick, slightly transparent
{ lineColor: "#FF000080" }                                  // red at 50% alpha baked into the colour
```

Notes:

- The style is fixed when tracking **starts**. Every segment of that session, before and after a pause, uses it.
- The colour accepts hex only. Names such as `"red"` and short hex such as `#F00` are not recognised and fall back to red.
- `#RRGGBBAA` puts alpha **last**, as in CSS. It multiplies with `lineOpacity`.

---

## `startPathTracking(options)`

Begins recording GPS fixes and drawing the trail. Any earlier path data (recorded or loaded) is discarded.

| Option | Type | Default | Description |
|---|---|---|---|
| `lineColor`, `lineWidth`, `lineOpacity` | | | See [Line styling](#line-styling). |
| `trackCamera` | `"true"` / `"false"` (or boolean) | `"true"` | Also turn on user tracking so the camera follows the user. **GPS only runs while this is on**, so `"false"` draws and records nothing on its own. Keep the default. |
| `trackingProfile` | `"walking"` / `"cycling"` / `"driving"` | current (`"walking"`) | Thresholds for the GPS jitter filter; see [Which points are recorded](#which-points-are-recorded). Anything else rejects the call before recording starts. |

```javascript
window.MapboxPlugin.startPathTracking({
  lineColor: "#E53935",
  lineWidth: 5,
  lineOpacity: 0.9
})
  .then(function (r) { /* r.status === "started" on trackCamera:"false" */ })
  .catch(function (e) { /* "Path tracking is already active..." */ });
```

Requires the map to be initialised and location permission to be granted (the plugin requests it for you).

Points come from GPS updates of roughly one per second, filtered the same way on Android and iOS (see below). If tracking already has a recent good fix, the path starts at the user's current position, even if they are standing still.

**Limit:** recording stops automatically at **20 000 points**. The data already recorded stays available to `stopPathTracking()`.

### Which points are recorded

Every fix passes through the same jitter filter as the user dot, so a phone lying still, even indoors with 10 to 50 m of GPS wobble, records nothing after its first point.

- **Ignored:** fixes less accurate than 25 m (30 m when driving), older than 10 s, out of order, or implying an impossible jump.
- **Held:** while the user is standing still, and for steps inside the fix's own accuracy circle (half of it when the device's Doppler speed confirms movement). Movement must be confirmed by about 3 consecutive fixes (2 when cycling or driving) before recording resumes.
- **Recorded:** the raw position of each real step. With good GPS that is a point every 3 to 4 m when walking; with 8 m accuracy and no Doppler speed, about one every 9 m. The line therefore cuts corners slightly, by at most about one step.
- **New segment:** after 15 s without a usable fix (20 s when driving), or when 3 agreeing fixes show the user really is somewhere else. A gap is drawn as a break, not a straight line, and adds nothing to `distance`.
- **End point:** `pausePathTracking` and `stopPathTracking` add the user's last real position if it was not recorded yet.

| Profile | Treated as a jump above | Ignored above | Smallest step |
|---|---|---|---|
| `walking` (default) | 8 m/s (29 km/h) | 25 m | 2 m |
| `cycling` | 20 m/s (72 km/h) | 25 m | 3 m |
| `driving` | 60 m/s (216 km/h) | 30 m | 5 m |

Use `"driving"` for vehicles: with `"walking"`, travel above 29 km/h is treated as GPS jumps and recorded in short segments.

---

## `pausePathTracking()`

Stops collecting points and drawing. The session stays active and the elapsed clock keeps running.

```javascript
window.MapboxPlugin.pausePathTracking().then(function (r) {
  // r.status       = "paused"
  // r.segmentCount = number of segments completed so far
});
```

---

## `continuePathTracking()`

Resumes collection in a **new segment**. The map shows a gap between the last point before the pause and the first point after the resume.

```javascript
window.MapboxPlugin.continuePathTracking().then(function (r) {
  // r.status       = "continued"
  // r.segmentCount = total segments including the new one
});
```

---

## `stopPathTracking()`

Ends the session and returns everything recorded. The line stays on the map until you call `clearPaths()`.

```javascript
window.MapboxPlugin.stopPathTracking().then(function (r) {
  // r.points       = [{ lat: 17.680, lon: 83.249 }, ...]
  // r.distance     = 1234.5   metres, rounded to 2 decimals
  // r.duration     = 45000    milliseconds of moving time (pauses excluded)
  // r.segments     = [{ startIndex: 0, endIndex: 50 }, { startIndex: 51, endIndex: 100 }]
  // r.segmentCount = 2
});
```

### Reading `segments`

`points` is one flat list. `segments` says which slice belongs to which stretch of the walk. Both indexes are inclusive.

```
points:   [ p0 p1 p2 p3 p4 | p5 p6 p7 | p8 p9 ]
segments:   0 → 4 (A)        5 → 7 (B)   8 → 9 (C)
```

### What the numbers mean

- `duration` is **moving time**: the time from `start` to `stop` minus every pause.
- `distance` is measured **inside each segment** and added up, so the jump across a pause adds nothing.
- A segment with no points is dropped, so `segmentCount` only counts segments that recorded something.
- A segment holding a single point has no length. It stays in `points` and `segments` but is never drawn.

---

## `loadPath(options)`

Draws a saved path, for example to show a past hunt.

| Option | Type | Description |
|---|---|---|
| `points` | array | 2 to 20 000 items shaped `{ lat, lon }`. `latitude`, `lng`, `longitude` are accepted as aliases. Invalid coordinates are skipped. |
| `segments` | array | Optional. The `segments` list that `stopPathTracking` returned, `{ startIndex, endIndex }` per segment, both inclusive. Each segment is drawn as its own line, so pauses show as gaps. At most 1000 are used. |
| `lineColor`, `lineWidth`, `lineOpacity` | | See [Line styling](#line-styling). |
| `gradientColors` | array | Optional. 2 to 8 colours (`#RRGGBB` or `#RRGGBBAA`) spread evenly along the track, first colour at the start. Replaces `lineColor`; `lineWidth` and `lineOpacity` still apply. Anything else rejects with `MAPBOX_INVALID_GRADIENT`. |

```javascript
window.MapboxPlugin.loadPath({
  points: hunt.points,
  segments: hunt.segments,     // keeps the pause gaps
  lineColor: "#43A047",
  lineWidth: 4
}).then(function (r) { /* r.status === "loaded", r.pointCount, r.segmentCount */ });
```

- Fails while tracking is active. Stop first.
- Replaces any path already drawn.
- **With `segments`**, each segment is a separate line and nothing is drawn across a pause. Indexes refer to the original `points` array, so they stay correct even if invalid points are skipped.
- **Without `segments`**, the path is one continuous line. Hunts saved before segments were stored replay this way, and their pause gaps cannot be recovered.
- A segment with a single point is not drawn.
- Style and `segments` may be given on the path object as above, or as a second argument. The second argument wins if both are present.
- `loadPath` also accepts a JSON string of the same shape (max 4 MiB).
- Every path line has round ends and round joins, so turns are smooth.

### Gradient tracks

```javascript
window.MapboxPlugin.loadPath({
  points: track.points,
  segments: track.segments,
  gradientColors: ["#2E7D32", "#9E9E9E", "#1E88E5"],   // start → middle → end
  lineWidth: 5,
  lineOpacity: 0.9
});
```

- The colour follows the distance walked: a point halfway along the track gets the middle of the gradient, however many points are on each side.
- Pause gaps stay gaps. The distance across a gap is not counted, so the colour carries on where it left off after the pause.
- The track is drawn as about 128 short pieces, each in one colour, which reads as a smooth gradient on screen. Points never change: pieces share their end points, so there are no breaks.
- `setPathVisibility` and `clearPaths` work as for a one-colour path. The gradient applies to `loadPath` only; `startPathTracking` draws one colour.
- With `lineOpacity` below 1, the joins between pieces are very slightly darker, because the round ends overlap. Use `lineOpacity: 1` if that matters.

---

## `clearPaths()`

Removes every drawn path and the recorded points.

```javascript
window.MapboxPlugin.clearPaths();
```

## `setPathVisibility({ visible })`

Hides or shows the path without deleting it. Works for a live hunt, a finished one and a loaded one, and is safe to call repeatedly.

```javascript
window.MapboxPlugin.setPathVisibility({ visible: false });
```

---

## Errors

Rejected promises carry an error code string; see the README's Error codes section for the full list.

| Code | Cause |
|---|---|
| `MAPBOX_MAP_NOT_INITIALIZED` | Call `initialize` first. |
| `MAPBOX_TRACKING_ALREADY_ACTIVE` | `start` while a session is open. |
| `MAPBOX_TRACKING_NOT_ACTIVE` | `pause`, `continue` or `stop` with no session. |
| `MAPBOX_TRACKING_ALREADY_PAUSED` | `pause` twice. |
| `MAPBOX_TRACKING_NOT_PAUSED` | `continue` while recording. |
| `MAPBOX_TRACKING_IN_PROGRESS` | `loadPath` mid-session. |
| `MAPBOX_INVALID_PATH_POINT_COUNT` | `loadPath` with too few or too many points. |
| `MAPBOX_PATH_TOO_FEW_VALID_POINTS` | Fewer than 2 points survived validation. |
| `MAPBOX_INVALID_GRADIENT` | `gradientColors` is not a list of 2 to 8 `#RRGGBB` / `#RRGGBBAA` colours. |
| `MAPBOX_LOCATION_DISABLED` | GPS and network location are both off (Android). |

---

## Complete example: a hunt

```javascript
// 1. Start hunt
await MapboxPlugin.startPathTracking({ lineColor: "#E53935", lineWidth: 5 });

// 2. Coffee break
await MapboxPlugin.pausePathTracking();
await MapboxPlugin.continuePathTracking();

// 3. Finish and save
const hunt = await MapboxPlugin.stopPathTracking();
//   → send hunt.points, hunt.distance, hunt.duration, hunt.segments to your server

// 4. Later: replay it
await MapboxPlugin.clearPaths();
await MapboxPlugin.loadPath({
  points: hunt.points,
  segments: hunt.segments,
  lineColor: "#1E88E5",
  lineWidth: 4
});
```

## Saving a hunt (OutSystems)

Store `points` as a JSON text (or one row per point with an index), plus `distance`, `duration` and `segments`. Save `segments` together with `points`: it is what lets a replay keep the pause gaps.
