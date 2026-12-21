# Changelog

## Unreleased

- **New:** `addMarker` accepts `badge: { text, backgroundColor, textColor, borderColor }` and draws a round, centred label (36 x 36 dp/pt) instead of a pin, for track START and END markers. Text is 1 to 12 characters with at most one line break and shrinks to fit. Badges never take taps; the tap reaches the map. Invalid badges reject with `MAPBOX_INVALID_BADGE`.

- **New:** `loadPath` accepts `gradientColors`, 2 to 8 colours spread along the track by distance walked, like AllTrails' recorded tracks. Pause gaps stay gaps and the colour continues after them. Invalid lists reject with `MAPBOX_INVALID_GRADIENT`. Without `gradientColors` paths draw exactly as before.
- **Changed:** path lines now have round ends and round joins on Android and iOS, so sharp turns no longer show spikes or notches.

- **Changed:** the user dot starts moving sooner when the user starts walking. Two consecutive Doppler-confirmed moving fixes now release a held dot (three were needed before); the walking profile counts 0.5 m/s as moving (was 0.6), and Doppler speeds the device rates within 2 m/s are trusted (was 1.5). A single Doppler spike while standing still still leaves the dot in place. Android and iOS are tested against the same new scenarios.

- Added shared offline coverage, three-style downloads and status checks, projected selection polygons, offline marker thumbnails, group visibility and progress coordination. See docs/offline-maps-actions.md for startup and persistence hooks.

- **Changed (breaking):** errors now reach the app as error codes only, never as message text. Every rejected Promise and error callback receives one code string such as `'MAPBOX_TOKEN_MISSING'` or `'MAPBOX_MAP_NOT_INITIALIZED'`; see README, Error codes, for all of them. Cancellations are no longer `Error` objects with `code`, `name` and `action`: they reject with `'MAPBOX_OPERATION_CANCELLED'`, `'MAPBOX_LOCATION_REQUEST_CANCELLED'`, `'MAPBOX_LOCATION_REQUEST_SUPERSEDED'` or `'MAPBOX_DOWNLOAD_CANCELLED'`, and `isCancellationError` recognizes those codes. Failed offline-download progress events carry the code in `message`. Underlying causes are still logged to logcat and the Xcode console.

- **Fixed:** the user dot could drift and report speeds of 50 km/h or more while the phone lay still, especially indoors. Android and iOS now pass every GPS fix through the same jitter filter (`LocationJitterFilter`) before it reaches the dot, the camera, the recorded path or JavaScript: inaccurate, stale, out-of-order and impossible fixes are ignored, the dot stays still until movement is confirmed, and steps inside the fix's own accuracy circle are not recorded. Both platforms are tested against the same scenarios. See README, GPS jitter filtering.
- **Fixed (iOS):** the user dot showed raw Core Location fixes, and recorded paths were only smoothed, not filtered. The dot is now fed from the filter, keeping the compass heading.
- **Changed:** after 15 s without a usable fix, or when the user really is somewhere else, the recorded path starts a new segment instead of drawing a straight line. Pausing or stopping adds the user's last real position; starting records the current position at once if a recent good fix exists.
- **New:** `trackingProfile` (`"walking"`, `"cycling"`, `"driving"`) on `setUserTrackingEnabled` and `startPathTracking` sets the filter thresholds. Unknown values reject the call.
- **New:** `onLocationAccuracyChanged` events add `speed` (Doppler, 0 while still), `speedAccuracy`, `moving`, `filtered`, `rawLatitude`/`rawLongitude`, `gpsStatus` (`waiting`, `good`, `poor`, `lost`, sent at once when it changes), `approximate` and `trackingProfile`.
- **Changed:** `onLocationAccuracyChanged` `latitude`/`longitude` are now the filtered position the dot shows; the raw fix is in `rawLatitude`/`rawLongitude`. `moveToCurrentLocation` moves the camera to the dot and returns that position.
- **Changed (Android):** location requests use fine granularity when precise location is granted, wait for an accurate first fix, and arrive at most once per second.
- **Changed (iOS):** tracking no longer pauses location updates automatically and sets the Core Location activity type from the profile.

- **Fixed:** the first tap on a popup, dialog or sheet that had just appeared could reach the map instead of the page; the second tap worked. Touch regions are now scanned again 150 ms and 500 ms after any page change, and every frame while a finite animation runs anywhere on the page, so UI that fades or slides in without an event the tracker can see is registered before it is tapped. Endless animations (spinners) only keep the scan running when they move a tracked element.
- **Fixed (Android):** offline downloads failed with "Failed to prepare isolated offline storage". Mapbox Maps 11.30 allows one tile store location per app and throws on `TileStore.create(path)`, so every region is now stored in the shared tile store, keyed by `regionId`. Regions are reported `isolated: true` once their download completes. Regions downloaded into the old per-region folders must be downloaded again.
- **Changed (Android):** `initializeOffline` no longer limits zoom to the downloaded range; the user can pan and zoom anywhere, and areas without stored tiles show the style background. Tiles already in the shared store (other regions, areas viewed online) can also appear. An explicit `minZoom`/`maxZoom` still applies.
- **Changed (Android):** plugin errors now log the underlying exception to logcat; the message returned to JavaScript is unchanged.
- **New:** `inspectStyleStructure()` reports root layers, imported styles and the complete loaded style JSON on Android and iOS.
- **New:** `ToggleOverlays({ groupId, visible })` updates matching root-level style JSON layers, reloads the style, and queues concurrent toggles in order on Android and iOS.
- **New:** `initializeOffline({ regionId, ... })` opens only a downloaded region on Android and iOS: no online starting style, nothing shown when the region is missing, and Mapbox network access switched off until the map closes.
- **Changed:** `showOfflineRegion({ regionId })` constrains the camera center to the saved region bounds and zoom range on Android and iOS.
- **Changed:** removed `diagnoseLayerGroup` and `getLayerIds` from the Android and iOS APIs.
- **Removed:** style-layer visibility controls, group lookup/toggles, and layer diagnostics (`setLayerVisibility`, `getLayersByGroup`, `setLayerGroupVisibility`, `setRuntimeGroupVisibility`, `diagnoseRuntimeLayers`, `debugStyleLayers`) from Android and iOS.
- **New:** `downloadOfflineRegion` accepts `bounds` (`{ south, west, north, east }`) or a GeoJSON `polygon` to download a known area, such as a recommended trail, instead of a centre and radius.
- **New:** `downloadOfflineRegion` and `downloadOfflineRegionForRect` resolve with `sizeBytes`, `bounds`, `polygon` (the exact area downloaded), `minZoom`, `maxZoom`, `styleUrl` and `downloadedAt`, alongside the existing `regionId`, `latitude`, `longitude` and `radiusKm`.
- **New:** `estimateOfflineRegionSize` and `estimateOfflineRegionSizeForRect` return an approximate tile count and download size, and whether the download would be within the limits.
- **New:** `getAvailableStorage` returns free and total device storage.
- **New:** `cancelOfflineDownload` stops the current download without closing the map; the download rejects with a cancellation error.
- **New:** `getOfflineRegionIds` lists the regions stored on the device, with size and whether each finished.
- **New:** `detail: 'low' | 'medium' | 'high'` sets the download zoom (13, 15 or 16) for downloads and estimates.
- **New:** offline progress events include `completedBytes` and `completedMB`.
- **New:** `showOfflineRegion({ regionId })` opens a downloaded region by id: it centres on the region, fits it on screen within the downloaded zooms and loads the style it was downloaded with. Downloads now save their style URL and zoom range for this. Calls without `regionId` are unchanged.

## 1.0.10

- **New:** mark the element the map shows through with `data-mapbox-map`, and behind-WebView touch routing gives the page every touch on anything drawn over the map: clickable containers, cards, chips, scrollable rows, labels and custom bottom sheets, not only buttons, links and known OutSystems classes. Transparent wrappers still let touches through to the map. Without the attribute, tracking is unchanged.
- **Changed:** Android and iOS accept up to 256 overlay regions, up from 50 on Android and 20 on iOS. Beyond the limit, neighbouring regions are merged instead of routing the whole screen to the WebView, so map gestures no longer stop working on busy screens.
- **New:** `docs/touch-routing-demo.html`, a browser simulation that compares the two tracking modes on a map screen.

## 1.0.9

- **New (iOS):** `getLayerIds`, `getLayersByGroup`, `setLayerGroupVisibility` and `diagnoseLayerGroup`, matching Android. Previously these calls never returned on iOS.
- **Security:** marker images are limited to 4096 px per side and 4 megapixels, the image cache is sized in bytes, and Android checks every redirect hop against the allowed hosts.
- **Security:** numeric options such as `"NaN"` or `"Infinity"` fall back to defaults instead of crashing iOS; camera, line width and opacity values are range-checked.
- **Build:** the plugin no longer forces R8 minification and resource shrinking on the whole Android app. `MAPBOX_ANDROID_VERSION` and `MAPBOX_ANDROID_ABIS` set in Extensibility Configuration now take effect.
- **New:** `LOCATION_USAGE_DESCRIPTION` sets the iOS location permission text.
- **Changed:** `deleteOfflineRegion` keeps the shared style pack unless `deleteStylePack: true` is passed.
- **Performance:** Android creates and deletes markers and boundaries in batches.
- **Changed:** `loadMarkers`, `loadBoundaries` and `loadPath` no longer modify the options object you pass in.
- **Changed:** `diagnoseLayerGroup` no longer writes style metadata to the Android log.
- **Performance:** `loadMarkers` with many Waypoint photos draws every marker at once, converts photos one at a time and fills them in as they finish, instead of waiting for all photos and decoding four at once.
- **Memory (Android):** marker pins are drawn at the size they are shown, using a quarter of the memory per pin. Pins look the same.
- **Changed:** marker images (URLs and data URIs) are limited to 256 KiB, down from 1 MiB. Serve thumbnails of about 256 px; larger files show a plain pin.
- **New:** `wifiOnly` option for offline downloads, and a limit of 20 stored offline regions.
- **Performance:** a long path recording redraws only its newest 500 points on each GPS fix.

## Marker changes in earlier versions

- **Breaking:** `loadMarkers` item keys are capitalized: `Id`, `Latitude`, `Longitude`, `IsFind`. Items using `id`, `latitude`, `longitude`, or `isFind` are no longer read. Every such item falls back to an index ID and coordinates `0, 0`. `addMarker` still uses lowercase keys.
- **New:** `pinColor` / `PinColor` and `imageUrl` / `ImageUrl`.
- **New:** `isFind` pins show a magnifying-glass icon on both platforms.
- **Changed (1.0.6):** Find markers are white rounded-square cards and Waypoint markers are white circles, each with a black outline and tip, replacing the red/blue teardrop pin. Size, anchor and position are unchanged; `pinColor` colours the outline and tip; `pinStyle: "photo"` is accepted but renders the same design.
- **New:** the `MAPBOX_ALLOWED_MARKER_IMAGE_HOSTS` preference.
- **New (1.0.8):** markers without an image that send no `isFind` (plain location / search pins) or are offline (`isOnline: false`) use the classic red teardrop pin with a white dot.
- **New (1.0.7):** `isPublic` / `IsPublic`. `false` draws a lock tile for private Finds and Waypoints, so the app no longer sends a lock image.
- **New (1.0.5):** `imageBinary` / `ImageBinary` and `imageMimeType` / `ImageMimeType` for Waypoint markers. Find markers are unchanged.
