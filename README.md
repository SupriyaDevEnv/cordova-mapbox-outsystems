# OutSystems Mapbox Native Plugin

Cordova-style native Mapbox plugin for OutSystems mobile apps.

The plugin renders a native Mapbox map and exposes JavaScript actions through:

```javascript
window.MapboxPlugin
```

It supports inline maps, behind-WebView maps, markers, current-location movement, user tracking, offline downloads, waypoint selection, and boundary overlays.

## Style readiness and sequential OutSystems actions

`initialize()` starts loading the style and automatically requests foreground location permission through the native system dialog when needed. Android accepts approximate or precise access. iOS prompts only while authorization is undetermined. The OS decides whether a dialog can appear after denial. Map loading continues independently of the permission result. This request does not turn on device location services, start tracking, or change the camera. `initializeOffline()` does not automatically prompt. Explicit location actions retain their existing permission flow.

For browsing without a startup permission dialog, set `requestLocationOnInit: false` in the online initialization options. Supply a map center independent of GPS, such as a selected site. Wait for initialization before adding markers and defer location actions until the user requests them. The option defaults to true.

Online maps start at `minZoom` when permission or location services are unavailable and a minimum is configured. Otherwise the requested zoom applies, defaulting to 5 without location and 12 with location. Both bounds stay active when availability changes. For example, with zoom 18 and bounds 3–19, the map starts at 3 without location and recenters at 18 after a fix. Turning location off later preserves the current camera. Downloaded regions keep their own limits.

`initialize()`, `setMapStyle()` and `showOfflineRegion()` resolve only when the requested native style has loaded on Android and iOS. A fatal style-load error or a 30-second timeout rejects the operation. The timeout never signals readiness. Close cancels the pending action; late callbacks cannot complete a newer map session. Concurrent style requests are rejected: await the current request before replacing the style.

In an OutSystems JavaScript element, enable asynchronous execution and call `$resolve()` only after the plugin Promise succeeds. Call `$reject(error)` on failure so the flow does not proceed to layer operations. Keep initialization, marker registration and layer changes as separate sequential actions; do not launch layer toggles from a parallel aggregate/event while initialization is pending.

After initialization resolves, apply layers and saved visibility settings. After each subsequent `setMapStyle()` resolves, recreate any custom sources/layers and reapply their visibility. A loaded style does not imply a GPS fix is available; location acquisition remains a separate asynchronous operation.

Native changes require rebuilding and installing the mobile application. Updating/publishing JavaScript alone does not replace the installed Android/iOS plugin binaries.

## Closing the map

`MapboxPlugin.close()` stops the owned DOM observer/animation/retry bridge, releases native Cordova callback registrations, cancels pending operations and downloads, stops GPS/tracking/heading/compass work, and removes native touch routing. Android uses a removable routing container without replacing the WebView's touch listener. iOS removes only the plugin-owned overlay recognizers and gesture targets. Previous WebView appearance is restored when still owned by this plugin.

Await `MapboxPlugin.close()` before initializing the next map. Pending Promise operations reject with a cancellation error when the map closes; handle these rejections in your screen actions. Re-register event callbacks after a successful new `initialize()`. Repeated close calls are supported. Native Close buttons also notify JavaScript to stop its bridge. Completed offline regions remain stored; close cancels active transfers and clears the in-memory map session, not downloaded offline data. Retrieve a recorded path before close if it must be saved.

### OutSystems screen OnDestroy

In the map screen's **OnDestroy** client action, add a JavaScript node with this exact code (no input/output parameters needed):

```javascript
delete window.__mapboxInitPromise;
window.mainMapReady = false;
var plugin = window.MapboxPlugin;
if (plugin && typeof plugin.close === "function") {
    window.__mapboxScreenClose = plugin.close().catch(function (error) {
        console.error("Mapbox screen cleanup failed", error);
        throw error;
    });
    // Handle the rejection even when navigation does not wait for OnDestroy.
    window.__mapboxScreenClose.catch(function () {});
}
```

`close()` immediately stops JavaScript listeners/observers and invalidates pending callbacks. Its Promise resolves after the native map and native touch routing are removed. OutSystems navigation need not wait for a Promise started by a JavaScript node. Before initializing a map on the next screen, wait for that close:

```javascript
Promise.resolve(window.__mapboxScreenClose).then(function () {
    return window.MapboxPlugin.initialize(/* your existing options */);
}).catch(function (error) {
    console.error("Mapbox initialization failed", error);
});
```

Keep the existing initialization options in that call. Ensure OnDestroy of the old screen has run before starting the next map; this plugin owns one map at a time. Cancel any application-owned timers or pending screen actions that could call `initialize()` again after exit. Register marker, waypoint, compass, and tracking callbacks only after the new initialization succeeds.

The close path explicitly unregisters Android marker clicks and map/gesture listeners, cancels camera animation, and destroys the map. iOS disables/detaches the map, removes its annotation managers and tap handlers, cancels subscriptions, and removes its touch overlay. Session guards discard delayed taps even after a new map opens. Android SDK cleanup steps are isolated so a runtime exception does not skip later cleanup or retain the visible map.

Legacy scripts using `__mapboxTouchBridge`, `__mapboxTouchHandlers`, `__mapboxTouchObserver`, and `__mapboxResizeObserver` are cleaned even if `stop()` is absent or throws: known frame/retry handles, observer references, and registered DOM handlers are removed. Unrelated DOM listeners are preserved. Remove the obsolete custom bridge from the screen; anonymous listeners, timers, or closure-only state not exposed through those globals cannot be discovered or cancelled by the plugin.

**Location and data caveats:** close stops this plugin's map-owned location, accuracy, heading, and path tracking. It does not stop another plugin's independent background-location service or clear its storage. This plugin does not implement a separate persistent background-location service. Save the path with `stopPathTracking()` before leaving if needed. Active offline downloads are cancelled; completed offline regions remain stored. Repeated close calls are safe. Screen exit does not mean application pause: do not use close for temporary backgrounding if the map session should resume.

## Build requirements

The CI smoke builds use Cordova CLI 12.0.0, cordova-android 14.0.1 (Java 17 / Android SDK 35), and cordova-ios 8.0.0. The iOS job uses an Xcode 26 toolchain: Mapbox 11.30.0 binary dependencies failed with the Xcode 16.4 compiler. Confirm your OutSystems MABS build stack supports these native dependencies. These clean-app builds do not certify every MABS version or other plugin combination.

Set the consuming iOS application's minimum deployment target explicitly to **14.0 or later**. A plain Cordova app needs `<preference name="deployment-target" value="14.0" />` in its app `config.xml`; the plugin's `default="14.0"` declaration alone did not raise the generated CocoaPods target in the smoke app. This setting is required before installing/resolving the Mapbox pod.

## Security

- Closing the map (including the native Close button) or resetting the WebView stops location/heading services, cancels downloads and pending permission actions, and clears map-session data and callbacks. Re-register callbacks after initializing a new map session.
- `MAPBOX_ACCESS_TOKEN` must be a public `pk.*` token. Both platform builds reject configured secret tokens. Initialization always reads the current configuration and removes legacy cached values, so token rotation works after app upgrades. Unconfigured build templates may still be prepared, but cannot initialize the map.
- Style URLs must be `mapbox://styles/<owner>/<style>` or HTTPS on an explicitly approved host. `MAPBOX_ALLOWED_STYLE_HOSTS` is a comma-separated build preference, defaulting to `api.mapbox.com`. Configure additional trusted style hosts through OutSystems Extensibility Configuration. Credentials in URLs, non-443 ports, fragments, HTTP and local-file URLs are rejected. Only allow hosts serving trusted styles: this entry-point policy does not inspect redirects or every resource referenced by a style.
- Marker `imageUrl` values must be HTTPS URLs or base64 `data:image/(png|jpeg|webp|gif)` URIs, up to 256 KiB of image data. Serve thumbnails of about 256 px; larger files show a plain pin. `MAPBOX_ALLOWED_MARKER_IMAGE_HOSTS` is an optional comma-separated build preference; when set, only those hosts (including redirect targets) are allowed. When empty (the default), any HTTPS host is allowed; set it for production builds. Android follows at most three redirects and checks each target before connecting to it. Images wider or taller than 4096 px, or larger than 4 megapixels, are rejected before decoding.
- Numeric options that are not finite numbers, such as the strings `"NaN"` or `"Infinity"`, fall back to their defaults on both platforms. `flyTo` durations are limited to 0-10,000 ms, line widths to 0-50 and opacities to 0-1.
- Native inputs are limited to approximately 4 MiB; at most 10,000 markers may exist at once, with marker IDs limited to 256 characters/bytes. Boundary batches allow 1,000 boundaries and 20,000 total vertices. Imported paths allow 2–20,000 points. Tracking stops location updates at the recording limit; call `stopPathTracking()` to retrieve the retained points. Stopping an empty recording returns an empty path with zero distance.
### Shared offline maps

Follow the [OutSystems integration guide](docs/offline-maps-actions.md) to enable three styles, local marker thumbnails, marker groups and overall progress. Call `configureOfflineStyles` at each startup before registering the listener. It starts a background check of the three native packs. Only missing, incomplete or expired packs need network work, which may use cellular data. Await `whenOfflineStylesReady()` for the optional per-style report. Region downloads coordinate with this check automatically. Existing callers retain single-style downloads. Configured estimates multiply the default per-style estimate by three unless you supply a measured combined `bytesPerTile`.

- Offline zooms must be between 2 and 18, with `minZoom <= maxZoom`; invalid values are rejected. Both circle and rectangle downloads are checked against a conservative bounding-box diagonal of 100 km and an estimated 50,000-tile budget (including lower zooms). This can reject large/high-zoom requests that older releases accepted. Polar and antimeridian-crossing bounds are rejected. The budget is an estimate, not a byte quota; Mapbox's tile-store constraints still apply. At most 20 offline regions can be stored: downloading a new region beyond that fails with `Offline region limit reached`; delete a region first. Re-downloading an existing `regionId` always works. Pass `wifiOnly: true` to `downloadOfflineRegion` or `downloadOfflineRegionForRect` so tiles are never downloaded over mobile data (the small style download is not restricted).
- New shared downloads retain shared style packs when deleted. The `deleteStylePack` option only applies to legacy storage.
- `downloadOfflineRegion` can download a known area instead of a centre and radius. Pass either `bounds` (`{ south, west, north, east }`) or `polygon` (a GeoJSON Polygon, positions as `[longitude, latitude]`, up to 1,000 positions in total; open rings are closed for you). Passing both is rejected, and `latitude`, `longitude` and `radiusKm` are then ignored. The same zoom, 100 km and tile-budget limits apply. Without `regionId`, the id defaults to `offline-area-<timestamp>`; pass your own id so you can re-download the same area later ("Update now").
- `downloadOfflineRegion` and `downloadOfflineRegionForRect` resolve with the details to store in your app database:

  ```javascript
  {
    regionId: 'trail-42',
    latitude: -34.92, longitude: 138.6, radiusKm: 0,  // centre; radius is 0 for rect/area downloads
    sizeBytes: 356515840,                             // tile data only; the region's style pack is not counted
    bounds: { south: -34.95, west: 138.55, north: -34.89, east: 138.65 },
    polygon: { type: 'Polygon', coordinates: [[[138.55, -34.95], /* ... */]] }, // exact area downloaded
    minZoom: 10, maxZoom: 16,                         // zooms actually used
    styleUrl: 'mapbox://styles/mapbox/outdoors-v12',
    downloadedAt: '2026-11-18T09:30:00.000Z'          // UTC
  }
  ```

  To update a map, call `downloadOfflineRegion` again with the stored `regionId`, `polygon`, zooms and `styleUrl`; Mapbox only fetches what changed.
- **Detail levels:** pass `detail: 'low' | 'medium' | 'high'` to `downloadOfflineRegion`, `downloadOfflineRegionForRect` or either estimate call instead of `maxZoom`. They download up to zoom 13, 15 and 16 (`MapboxPlugin.offlineDetailMaxZoom`). Passing both `detail` and `maxZoom` is rejected. `minZoom` still defaults to 10.
- **Size estimates:** `estimateOfflineRegionSize(options)` takes the same area options as `downloadOfflineRegion` (centre and `radiusKm`, `bounds` or `polygon`), and `estimateOfflineRegionSizeForRect(options)` the same rectangle as `downloadOfflineRegionForRect`. Both resolve with `{ tileCount, bytesPerTile, estimatedBytes, estimatedMB, minZoom, maxZoom, bounds, withinLimits }`. `withinLimits` is false when the matching download would be rejected (too large or too many tiles). The estimate counts tiles over the area's bounding box, so circles and polygons come out a little high. It assumes 50 KiB per tile; real sizes depend on the style and area, so pass `bytesPerTile` from your own downloads (`sizeBytes` divided by that area's `tileCount`) for better numbers. Call it once per detail level to show Low, Medium and High.
- **Free storage:** `getAvailableStorage()` resolves with `{ availableBytes, totalBytes, availableGB }`. iOS reports the space available for important downloads, which includes space the system can free.
- **Cancel:** `cancelOfflineDownload()` stops the current download without closing the map and resolves with `{ cancelled }` (false when nothing was downloading). The download's own promise rejects with `'MAPBOX_DOWNLOAD_CANCELLED'`, which `isCancellationError` recognizes. Tiles already fetched stay in Mapbox's storage under that `regionId`; download it again to finish it, or delete it.
- **Stored regions** ? `getOfflineRegionIds()` returns region IDs and details including resource completeness, `markedComplete` and recorded `styleUrls`. The legacy `isolated` flag does not imply private storage. Use `getOfflineRegionStatus({regionId})` after configuring three styles.
- Use `initializeOffline({regionId})` to open the saved map and centre the camera.
- **Progress:** `onOfflineDownloadProgress` events also include `completedBytes` and `completedMB` during the `style` and `tiles` phases, alongside `completed`, `required` and `percent`.
- **Opening a downloaded map:** `initializeOffline({ regionId: 'trail-42' })` opens that region from the device. It reads the saved geometry and style, centres on the region and fills the viewport by default. It rejects if the region is missing or was downloaded into the legacy shared store. `latitude`, `longitude` and `zoom` are optional initial-camera overrides. Add boundaries, paths and layer settings after initialization, as with `initialize`.
- Style URLs and underlying SDK error details are no longer included in plugin diagnostic logs.

### Offline styles, download progress and layer controls

Configure three distinct Studio styles after Cordova is ready, before initializing the online selection map. Use an asynchronous element for each example.

```javascript
window.MapboxPlugin.configureOfflineStyles({
  styles: [
    { id: "base", url: $parameters.Style1Url },
    { id: "terrain", url: $parameters.Style2Url },
    { id: "satellite", url: $parameters.Style3Url }
  ],
  defaultStyleUrl: $parameters.Style1Url
}).then(function () { $resolve(); }).catch($reject);
```

After initialization, supply the captured GeoJSON polygon. Omit markers for a new styles-and-tiles download. Bind the progress indicator to `overallPercent`. During style downloads, `styleIndex`, `styleCount` and `styleUrl` identify the current pack. Without markers, tiles reach 98%, verification reaches 99% and completion reaches 100%.

```javascript
(async function () {
  try {
    var plugin = window.MapboxPlugin;
    plugin.onOfflineDownloadProgress(function (event) {
      $actions.OnDownloadProgress(JSON.stringify(event));
    });
    var result = await plugin.downloadOfflineRegion({
      regionId: $parameters.RegionId,
      polygon: JSON.parse($parameters.PolygonJson),
      detail: $parameters.Detail,
      wifiOnly: $parameters.WifiOnly
    });
    $parameters.ResultJson = JSON.stringify(result);
    $resolve();
  } catch (error) { $reject(new Error(String(error))); }
})();
```

Open the saved region and apply controls using IDs present in the selected style. Later style switches skip saved controls absent from the new style and restore them when available again.

```javascript
(async function () {
  try {
    var plugin = window.MapboxPlugin;
    await plugin.close();
    await plugin.initializeOffline({ regionId: $parameters.RegionId });
    await plugin.setMapStyle({ styleUrl: $parameters.Style });
    await plugin.setLayerVisibility({ layerId: $parameters.LayerId, visible: $parameters.LayerVisible });
    await plugin.setLayerGroupVisibility({ groupId: $parameters.GroupId, visible: $parameters.GroupVisible });
    $resolve();
  } catch (error) { $reject(new Error(String(error))); }
})();
```

## Error codes

Every failure reaches the app as one error code string, never as message text. The Promise rejects with the code (for example `'MAPBOX_TOKEN_MISSING'`), and callback-style methods pass the same string to their error callback. Show your own text to users based on the code. Developers still find the underlying cause in logcat (Android) or the Xcode console (iOS).

`MapboxPlugin.isCancellationError(error)` is `true` for `MAPBOX_OPERATION_CANCELLED`, `MAPBOX_LOCATION_REQUEST_CANCELLED`, `MAPBOX_LOCATION_REQUEST_SUPERSEDED` and `MAPBOX_DOWNLOAD_CANCELLED`.

### General

| Code | Meaning |
|---|---|
| `MAPBOX_MAP_NOT_INITIALIZED` | Map is not initialized. |
| `MAPBOX_OPERATION_CANCELLED` | The map was closed or reinitialized before the operation finished. |
| `MAPBOX_INPUT_TOO_LARGE` | Map input exceeds the 4 MiB limit. |
| `MAPBOX_OPTIONS_REQUIRED` | Options are required. |
| `MAPBOX_INTERNAL_ERROR` | An unexpected failure inside the plugin; the cause is in the device log. |
| `MAPBOX_TOO_MANY_TOUCH_REGIONS` | Too many touch regions were sent. |
| `MAPBOX_WEBVIEW_NOT_ATTACHED` | WebView must have a parent for Mapbox touch routing. |
| `MAPBOX_INVALID_ACTION` | The app called an action this plugin does not have. |

### Initialize & config

| Code | Meaning |
|---|---|
| `MAPBOX_TOKEN_MISSING` | A public pk.* Mapbox token is required. Configure MAPBOX_ACCESS_TOKEN in OutSystems Extensibility Configuration. |
| `MAPBOX_STYLE_URL_NOT_ALLOWED` | Style URL is not allowed. Use a Mapbox style or an approved HTTPS host. |
| `MAPBOX_STYLE_URL_INVALID` | Invalid styleUrl. |
| `MAPBOX_STYLE_URL_REQUIRED` | styleUrl is required |
| `MAPBOX_MAP_INIT_FAILED` | Failed to initialize Mapbox map. |
| `MAPBOX_OFFLINE_MAP_INIT_FAILED` | Failed to initialize the offline map. |

### Camera & viewport

| Code | Meaning |
|---|---|
| `MAPBOX_INVALID_COORDINATES` | Invalid coordinates: latitude must be in [-90, 90], longitude in [-180, 180]. |
| `MAPBOX_INVALID_ZOOM` | `minZoom` or `maxZoom` is not a finite number between 0 and 25.5. |
| `MAPBOX_INVALID_ZOOM_RANGE` | minZoom must be less than or equal to maxZoom. |
| `MAPBOX_ZOOM_BOUNDS_CONFLICT` | Camera zoom bounds conflict with the map's default bounds. |
| `MAPBOX_CAMERA_ANIMATION_UNAVAILABLE` | Camera animations plugin is not available. |
| `MAPBOX_CAMERA_BOUNDS_RESTORE_FAILED` | Failed to restore camera bounds. |
| `MAPBOX_CAMERA_BOUNDS_SET_FAILED` | Failed to set world camera bounds for offline map. |
| `MAPBOX_OFFLINE_ZOOM_CONFLICT` | Offline region zoom range conflicts with map camera limits. |

### Location

| Code | Meaning |
|---|---|
| `MAPBOX_LOCATION_PERMISSION_DENIED` | Location permission is not granted. |
| `MAPBOX_LOCATION_REQUEST_CANCELLED` | The location request was cancelled. Treat as a cancellation. |
| `MAPBOX_LOCATION_REQUEST_SUPERSEDED` | A newer location request replaced this one. Treat as a cancellation. |
| `MAPBOX_LOCATION_TIMEOUT` | No valid location update received within 15 seconds. |
| `MAPBOX_LOCATION_FAILED` | Failed to get current location. |
| `MAPBOX_LOCATION_COMPONENT_UNAVAILABLE` | Location component is not available. |
| `MAPBOX_LOCATION_SERVICE_UNAVAILABLE` | Device location manager is not available. |
| `MAPBOX_LOCATION_DISABLED` | Location provider is not enabled. |
| `MAPBOX_LOCATION_START_TIMEOUT` | Location subscription did not start within 15 seconds. |
| `MAPBOX_LOCATION_SUBSCRIPTION_FAILED` | Starting location updates failed (Android); details are in the device log. |
| `MAPBOX_LOCATION_FIX_INVALID` | The last location fix was missing, invalid or too old (Android). |
| `MAPBOX_SENSOR_MANAGER_UNAVAILABLE` | Device sensor manager is not available. |
| `MAPBOX_HEADING_SENSOR_UNAVAILABLE` | Device rotation sensor is not available. |
| `MAPBOX_INVALID_TRACKING_PROFILE` | Invalid trackingProfile: use "walking", "cycling" or "driving". |
| `MAPBOX_TOO_MANY_LOCATION_REQUESTS` | Too many pending location requests or input too large. |

### Markers

| Code | Meaning |
|---|---|
| `MAPBOX_MARKER_IMAGE_NOT_ALLOWED` | Marker imageUrl must be an HTTPS URL on an allowed host or a base64 image data URI up to 256 KiB. |
| `MAPBOX_MARKER_LIMIT_EXCEEDED` | Marker unavailable or marker/id limit exceeded. |
| `MAPBOX_TOO_MANY_MARKERS` | Too many markers: maximum total is MAX_MARKERS. |
| `MAPBOX_INVALID_MARKER_ID` | Invalid marker id. |
| `MAPBOX_INVALID_MARKER_ID_TYPE` | Invalid id: must be a string, number, or boolean. |
| `MAPBOX_EMPTY_MARKER_ID` | Invalid id: must not be empty. |
| `MAPBOX_MARKER_ID_REQUIRED` | markerId must be a non-empty string. |
| `MAPBOX_MARKER_REMOVE_FAILED` | Failed to remove marker. |
| `MAPBOX_INVALID_MARKER_IMAGE` | A marker `imageBinary`/`ImageBinary` value is not usable image data (not base64, empty, over 10 MiB, wrong type). |
| `MAPBOX_INVALID_BADGE` | `badge` needs `text` of 1 to 12 characters (at most one line break) and `#RRGGBB` / `#RRGGBBAA` colours. |
| `MAPBOX_BASE64_UNAVAILABLE` | Base64 encoding is not available. |

### Boundaries

| Code | Meaning |
|---|---|
| `MAPBOX_TOO_MANY_BOUNDARIES` | Too many boundaries: maximum allowed is MAX_BOUNDARIES. |
| `MAPBOX_TOO_MANY_BOUNDARY_VERTICES` | Too many boundary vertices. |
| `MAPBOX_BOUNDARY_INPUT_TOO_LARGE` | Boundary input is too large. |
| `MAPBOX_INVALID_BOUNDARY_JSON` | The boundaries string is not valid JSON. |
| `MAPBOX_INVALID_BOUNDARY_PAYLOAD` | Invalid payload. Expected a boundaries array. |
| `MAPBOX_DRAWING_INIT_FAILED` | Unable to initialize drawing managers. |
| `MAPBOX_DRAWING_NOT_ACTIVE` | Boundary drawing is not active. |
| `MAPBOX_NOTHING_TO_UNDO` | No points available to undo. |
| `MAPBOX_BOUNDARY_TOO_FEW_POINTS` | At least 3 points are required. |
| `MAPBOX_BOUNDARY_SAVE_FAILED` | Failed to save boundary coordinates. |

### Path tracking

| Code | Meaning |
|---|---|
| `MAPBOX_TRACKING_ALREADY_ACTIVE` | Path tracking is already active. Call stopPathTracking first. |
| `MAPBOX_TRACKING_NOT_ACTIVE` | Path tracking is not active. |
| `MAPBOX_TRACKING_ALREADY_PAUSED` | Path tracking is already paused. |
| `MAPBOX_TRACKING_NOT_PAUSED` | Path tracking is not paused. Call pausePathTracking first. |
| `MAPBOX_TRACKING_IN_PROGRESS` | Cannot load a path while path tracking is active. Stop tracking first. |
| `MAPBOX_INVALID_PATH_POINT_COUNT` | A path requires between 2 and 20000 points. |
| `MAPBOX_PATH_TOO_FEW_VALID_POINTS` | A path requires at least 2 valid points. |
| `MAPBOX_PATH_LAYER_UNAVAILABLE` | Polyline annotation manager is not available. |
| `MAPBOX_PATH_INPUT_TOO_LARGE` | Path input is too large. |
| `MAPBOX_INVALID_PATH_JSON` | The path string is not valid JSON. |
| `MAPBOX_PATH_POINTS_MISSING` | Path data must have a "points" array. |
| `MAPBOX_INVALID_GRADIENT` | `gradientColors` must be 2 to 8 colours, each `#RRGGBB` or `#RRGGBBAA`. |

### Offline maps

| Code | Meaning |
|---|---|
| `MAPBOX_REGION_ID_REQUIRED` | regionId is required. |
| `MAPBOX_INVALID_REGION_ID` | Invalid region id. |
| `MAPBOX_REGION_NOT_DOWNLOADED` | Offline region 'regionId' is not downloaded on this device. |
| `MAPBOX_REGION_NOT_ISOLATED` | Offline region 'regionId' is not isolated on this device. Download it again. |
| `MAPBOX_REGION_REQUIRES_INITIALIZE_OFFLINE` | Open this isolated region with initializeOffline. |
| `MAPBOX_DOWNLOAD_IN_PROGRESS` | An offline region download is already in progress. |
| `MAPBOX_INVALID_OFFLINE_REQUEST` | Invalid offline radius, zoom range, or region id. |
| `MAPBOX_INVALID_OFFLINE_RADIUS` | Invalid offline radius. |
| `MAPBOX_INVALID_OFFLINE_RECT` | Invalid offline rectangle. |
| `MAPBOX_INVALID_OFFLINE_AREA` | Invalid offline area. |
| `MAPBOX_INVALID_OFFLINE_ZOOM` | Offline zoom must be between 2 and 18 with minZoom <= maxZoom. |
| `MAPBOX_INVALID_OFFLINE_DETAIL` | detail must be 'low', 'medium' or 'high'. |
| `MAPBOX_DETAIL_AND_MAXZOOM_CONFLICT` | Pass either detail or maxZoom, not both. |
| `MAPBOX_BOUNDS_AND_POLYGON_CONFLICT` | Pass either bounds or polygon, not both. |
| `MAPBOX_INVALID_BOUNDS` | bounds must be an object with south, west, north and east. |
| `MAPBOX_BOUNDS_OUT_OF_RANGE` | Invalid offline bounds: latitudes must be in [-90, 90], longitudes in [-180, 180]. |
| `MAPBOX_BOUNDS_INVERTED` | Invalid offline bounds: south must be less than north and west less than east. |
| `MAPBOX_INVALID_POLYGON` | polygon must be a GeoJSON Polygon with coordinates. |
| `MAPBOX_INVALID_POLYGON_RING` | Each polygon ring must be an array of [longitude, latitude] positions. |
| `MAPBOX_INVALID_POLYGON_POSITION` | Invalid polygon position: use [longitude, latitude] within valid ranges. |
| `MAPBOX_POLYGON_TOO_FEW_POSITIONS` | Each polygon ring needs at least 3 positions. |
| `MAPBOX_POLYGON_TOO_MANY_POSITIONS` | Polygon has too many positions (maximum n). |
| `MAPBOX_REGION_TOO_LARGE` | Offline region exceeds the geographic or 50000-tile budget. |
| `MAPBOX_REGION_LIMIT_REACHED` | Offline region limit reached: delete a region before downloading another (maximum n). |
| `MAPBOX_REGION_READ_FAILED` | Failed to read offline regions. |
| `MAPBOX_REGION_SCAN_TIMEOUT` | Timed out while checking existing offline regions. |
| `MAPBOX_OFFLINE_STORAGE_FAILED` | Failed to prepare isolated offline storage. |
| `MAPBOX_OFFLINE_STORAGE_UNAVAILABLE` | Offline storage is unavailable. |
| `MAPBOX_DOWNLOAD_START_FAILED` | Failed to start offline download. |
| `MAPBOX_STYLE_PACK_DOWNLOAD_FAILED` | Failed to create style pack options. |
| `MAPBOX_TILE_DOWNLOAD_FAILED` | Failed to create tile region options. |
| `MAPBOX_REGION_STATE_SAVE_FAILED` | Failed to save offline region state. |
| `MAPBOX_DOWNLOAD_CANCELLED` | `cancelOfflineDownload()` stopped the download. Treat as a cancellation. |
| `MAPBOX_SIZE_ESTIMATE_FAILED` | Failed to estimate offline region size. |
| `MAPBOX_INVALID_BYTES_PER_TILE` | bytesPerTile must be a positive number up to 10 MiB. |
| `MAPBOX_STORAGE_READ_FAILED` | Failed to read available storage. |
| `MAPBOX_REGION_DELETE_FAILED` | Failed to delete offline region. (iOS: Failed to update offline region state. |

### Style & layers

| Code | Meaning |
|---|---|
| `MAPBOX_STYLE_NOT_LOADED` | Style is not loaded. |
| `MAPBOX_STYLE_LOAD_IN_PROGRESS` | A style load is already in progress. Await its completion first. |
| `MAPBOX_STYLE_LOAD_TIMEOUT` | Style loading timed out after 30 seconds. |
| `MAPBOX_STYLE_LOAD_FAILED` | Map style failed to load. |
| `MAPBOX_STYLE_RESULT_FAILED` | Failed to create style completion result. |
| `MAPBOX_LAYER_ID_REQUIRED` | layerId is required |
| `MAPBOX_LAYER_NOT_FOUND` | Layer not found in current style: layerId |
| `MAPBOX_LAYER_VISIBILITY_FAILED` | Failed to change layer visibility. |
| `MAPBOX_GROUP_ID_REQUIRED` | groupId is required |
| `MAPBOX_STYLE_LAYERS_UNAVAILABLE` | Unable to retrieve style JSON. |
| `MAPBOX_GROUP_PARTIAL_FAILURE` | `setLayerGroupVisibility` matched layers but could not update any of them; details are in the device log. |
| `MAPBOX_GROUP_VISIBILITY_FAILED` | Updating the group visibility failed. |
| `MAPBOX_GROUP_LAYERS_READ_FAILED` | Failed to retrieve group layers. |
| `MAPBOX_STYLE_SERIALIZE_FAILED` | Failed to serialize updated style JSON. |
| `MAPBOX_STYLE_INSPECTION_FAILED` | Reading the loaded style failed. |
| `MAPBOX_OVERLAYS_REQUIRED` | overlays must be a non-empty array. |
| `MAPBOX_INVALID_OVERLAY` | Each overlay requires a non-empty groupId and boolean visible. |
| `MAPBOX_DUPLICATE_OVERLAY_GROUP` | Duplicate overlay groupId. |

### Build (cordova hook)

| Code | Meaning |
|---|---|
| `MAPBOX_SECRET_TOKEN_IN_BUILD` | Build only: `MAPBOX_ACCESS_TOKEN` is not a public `pk.*` token. The build fails. |
| `MAPBOX_INVALID_CONFIG_XML` | Build only: config.xml has an invalid character reference. The build fails. |


## Actions

- `initialize(options)`
- `initializeOffline(options)`
- `setMapStyle(options)`
- `inspectStyleStructure()`
- `getMapboxVersion(success, error)`
- `setViewport(options)`
- `setTouchableRects(rects)`
- `setCamera(options)`
- `flyTo(options)`
- `getCamera()`
- `resetMapBearing()`
- `getCurrentLocationAccuracy()`
- `enableUserLocation()`
- `moveToCurrentLocation(options)`
- `setUserTrackingEnabled(options)`
- `setDeviceHeadingEnabled(options)`
- `setHeadingFollowMode(options)`
- `onTrackingStatusChanged(callback, errorCallback)`
- `onLocationAccuracyChanged(callback, errorCallback)`
- `onCompassChanged(callback, errorCallback)`
- `addMarker(options)`
- `loadMarkers(markers, options)`
- `removeMarker(id)`
- `clearMarkers()`
- `loadBoundaries(boundaries, options)`
- `setBoundaryVisibility(options)`
- `clearBoundaries()`
- `startBoundaryDrawing()`
- `undoBoundaryPoint()`
- `saveBoundaryDrawing(options)`
- `cancelBoundaryDrawing()`
- `onBoundaryAreaChanged(callback, errorCallback)`
- `startPathTracking(options)`
- `stopPathTracking()`
- `pausePathTracking()`
- `continuePathTracking()`
- `loadPath(pathData, options)`
- `clearPaths()`
- `setPathVisibility(options)`
- `configureOfflineStyles({styles, defaultStyleUrl})`
- `whenOfflineStylesReady()`
- `getSelectedAreaBounds({x, y, width, height})`
- `getMarkersInArea({markers, polygon})`
- `downloadOfflineMarkerImages({regionId, markers, wifiOnly})`
- `setMarkerGroupVisibility({groupId, visible})`
- `getOfflineRegionStatus({regionId})`
- `downloadOfflineRegion(options)`
- `downloadOfflineRegionForRect(options)`
- `estimateOfflineRegionSize(options)`
- `estimateOfflineRegionSizeForRect(options)`
- `getAvailableStorage()`
- `cancelOfflineDownload()`
- `getOfflineRegionIds()`
- `showOfflineRegion(options)`
- `deleteOfflineRegion(options)`
- `onOfflineDownloadProgress(callback, errorCallback)`
- `setWaypointSelectionEnabled(options)`
- `onWaypointSelected(callback, errorCallback)`
- `onMarkerClick(callback, errorCallback)`
- `onMapTap(callback, errorCallback)`
- `setLayerVisibility(options)`
- `getLayersByGroup(options)`
- `setLayerGroupVisibility(options)`
- `ToggleOverlays(options)`
- `ToggleMultipleOverlays(options)`
- `close()`

## Initialize Map

Android marker pins use a logical 72x96 canvas rendered at the device density,
then the existing 0.5 icon scale, for a 36x48 dp image footprint (including transparent
padding). Plain pins and downloaded-image pins use the same dimensions. This
keeps markers consistent across Android display densities; it is not tied to an
Android OS version. Older builds used a fixed 72x96 physical-pixel bitmap, which
made pins smaller in logical screen units on high-density devices. This correction
enlarges those pins to the intended logical size. iOS marker sizing is unchanged.

### Screen OnReady — InitializeMap

Use an asynchronous JavaScript element. Supply a site or region center that is available without GPS. Map Latitude to Latitude and Longitude to Longitude. Use zoom 5 for a broad initial view or your preferred site zoom. TopOffset and BottomOffset are CSS pixels. This example sizes the viewport directly and ignores MapAreaClass.

```javascript
(function () {
  function number(value, min, max) {
    if (typeof value !== "number" && (typeof value !== "string" || !value.trim())) return undefined;
    var n = Number(value);
    return Number.isFinite(n) && n >= min && n <= max ? n : undefined;
  }
  function finish(task) {
    task.then(function () { $resolve(); }, function (e) {
      $reject(e instanceof Error ? e : new Error(String(e)));
    });
  }
  if (window.__mapboxInitPromise) return finish(window.__mapboxInitPromise);
  window.mainMapReady = false;
  var task = Promise.resolve(window.__mapboxScreenClose).then(function () {
    if (window.__mapboxInitPromise !== task) throw new Error("MAPBOX_OPERATION_CANCELLED");
    var p = $parameters;
    var plugin = window.MapboxPlugin;
    if (!plugin || !plugin.initialize) throw new Error("Mapbox plugin unavailable");
    var dpr = number(window.devicePixelRatio, 0, Infinity) || 1;
    var width = Math.round(window.innerWidth * dpr);
    var height = Math.round(window.innerHeight * dpr);
    if (!(width > 0 && height > 0)) throw new Error("Map viewport unavailable");
    var top = Math.round((number(p.TopOffset, 0, Infinity) || 0) * dpr);
    var bottom = Math.round((number(p.BottomOffset, 0, Infinity) || 0) * dpr);
    if (top + bottom >= height) top = bottom = 0;
    var lat = number(p.Latitude, -90, 90);
    var lon = number(p.Longitude, -180, 180);
    var center = lat !== undefined && lon !== undefined;
    var options = {
      behindWebView: true, inline: true,
      x: 0, y: top, width: width, height: height - top - bottom,
      latitude: center ? lat : 0, longitude: center ? lon : 0,
      zoom: center ? number(p.Zoom, 0, 25.5) : 1, bearing: 0, pitch: 0
    };
    if (typeof p.Style === "string" && p.Style.trim()) options.styleUrl = p.Style.trim();
    var min = p.UseMinZoom ? number(p.MinZoom, 0, 25.5) : undefined;
    var max = p.UseMaxZoom ? number(p.MaxZoom, 0, 25.5) : undefined;
    if (!(min > max)) {
      if (min !== undefined) options.minZoom = min;
      if (max !== undefined) options.maxZoom = max;
    }
    return plugin.initialize(options).catch(function (e) {
      var code = e && (e.code || e.message) || e;
      if (window.__mapboxInitPromise !== task || !options.styleUrl ||
          !["MAPBOX_STYLE_URL_NOT_ALLOWED", "MAPBOX_STYLE_LOAD_FAILED",
            "MAPBOX_STYLE_LOAD_TIMEOUT"].includes(code)) throw e;
      delete options.styleUrl;
      // A rejected URL fails before the first permission request.
      if (code !== "MAPBOX_STYLE_URL_NOT_ALLOWED") options.requestLocationOnInit = false;
      return plugin.initialize(options);
    });
  }).then(function () {
    if (window.__mapboxInitPromise !== task) throw new Error("MAPBOX_OPERATION_CANCELLED");
    delete window.__mapboxInitPromise;
    window.mainMapReady = true;
    window.dispatchEvent(new Event("MainMapLoaded"));
  }, function (e) {
    if (window.__mapboxInitPromise === task) {
      delete window.__mapboxInitPromise;
      window.dispatchEvent(new Event("MainMapLoadFailed"));
    }
    throw e;
  });
  window.__mapboxInitPromise = task;
  finish(task);
})();
```

Run the [automatic recenter action](#move-to-current-location-once) after success. Location permission is independent of map readiness. A custom style failure gets one retry with Mapbox Streets. Each attempt has its own 30-second style timeout. Missing credentials, an unavailable SDK or a failed default style can still reject the action.

`setCamera` and `flyTo` support partial camera updates: omitted latitude, longitude, zoom, bearing, or pitch values preserve the current camera value on both platforms. `initialize` applies its optional bearing and pitch on both platforms.

`initialize` also accepts optional `minZoom` and `maxZoom` camera limits on Android and iOS:

```javascript
window.MapboxPlugin.initialize({
  latitude: 12.97,
  longitude: 77.59,
  zoom: 18,
  minZoom: 3,
  maxZoom: 19,
  inline: true
});
```

Each bound must be a finite JavaScript number in `[0, 25.5]` (decimals are allowed).
Strings, booleans, `NaN`, infinities, and out-of-range values reject the returned Promise.
When both bounds are provided, `minZoom` must be less than or equal to `maxZoom`;
equal values lock the camera zoom. Native entry points enforce the same validation.
Either bound may be supplied alone. `null`, `undefined`, or an omitted bound leaves
that bound at the SDK's previous/default behavior; no replacement default is injected.
If the SDK rejects the supplied bounds during online initialization, the map keeps
its default limits and continues loading. Supply both bounds to request a range beyond
the defaults. Reinitializing without bounds restores the original SDK behavior.

These limits constrain the initial camera, zoom gestures, and later camera updates
(including `setCamera` and `flyTo`); the SDK clamps the requested camera zoom to its
bounds. They do not change offline downloads: download `minZoom`/`maxZoom` still use
the separate 2–18 range and existing defaults of 10/16.

Map viewport, resize, touch-region, and offline-selection rectangles use WebView-local native pixels on both platforms. Convert CSS viewport coordinates by multiplying them by `window.devicePixelRatio`; iOS converts those values to UIKit points internally without guessing from the rectangle size.

`trackCamera` accepts either a boolean or the strings `"true"`/`"false"` on both platforms. Marker IDs may be strings or JSON numbers and are returned as strings. `setPathVisibility` is idempotent when no path has been loaded. Showing paths again redraws earlier recorded segments and any loaded path, not only the live segment. `clearPaths()` also resets the segment boundaries that `stopPathTracking()` returns.

Register `onLocationAccuracyChanged` after map initialization. It waits for access and device location services, then starts or restores the accuracy stream. Initialization owns the permission prompt. The callback receives `{ accuracy: -1, gpsStatus: "unavailable" }` when access is missing. The function returns a JavaScript unsubscribe function. Closing the map stops the native stream.

Each `onLocationAccuracyChanged` event has these fields (at most two per second; a `gpsStatus` change is sent at once):

| Field | Meaning |
|---|---|
| `accuracy` | Accuracy of the latest fix, in metres. |
| `latitude`, `longitude` | The filtered position the dot shows; the raw fix until the first good one (`filtered: false`). |
| `rawLatitude`, `rawLongitude` | The fix exactly as the device reported it. |
| `filtered` | `true` once the position comes from the jitter filter. |
| `speed` | Metres per second from the device's Doppler reading; `0` while the user is held still or below 0.5 m/s. Show this instead of computing speed from positions, which turns GPS jitter into false speed. |
| `speedAccuracy` | Accuracy of the device's speed in m/s, or `-1` when unknown. |
| `moving` | Whether the filter currently considers the user moving. |
| `gpsStatus` | `"waiting"` (no fix yet), `"good"` (15 m or better), `"poor"` (worse or ignored fixes) or `"lost"` (no fix for 15 s). |
| `approximate` | `true` when the user granted only approximate location (Android) or turned off Precise Location (iOS): positions are blurred by design, so ask for precise location. |
| `trackingProfile` | The active profile. |
| `timestamp` | When the event was sent, in ms since 1970. |

For behind-WebView maps, keep the WebView/page background transparent. Android and iOS now discover overlay touch regions automatically. See Touch Routing below.

### Navigation cancellation and location requests

Closing or reinitializing the map cancels unfinished operations from the previous
screen. A pending `moveToCurrentLocation()` can therefore reject after navigating
away even though the map on the next screen opens successfully. Cancellation is
not a rendering failure, and cancelled operations must not report success or
continue their old initialization chain.

Lifecycle cancellations reject with the error code `'MAPBOX_OPERATION_CANCELLED'`;
cancelled and superseded location requests reject with
`'MAPBOX_LOCATION_REQUEST_CANCELLED'` and `'MAPBOX_LOCATION_REQUEST_SUPERSEDED'`.
`MapboxPlugin.isCancellationError(error)` is `true` for all of these and for
`'MAPBOX_DOWNLOAD_CANCELLED'`. It does not classify permission denial, disabled
location services or an unavailable location as cancellation. See
[Error codes](#error-codes).

In an OutSystems asynchronous JavaScript action, replace the terminal
`.catch($reject)` on the map startup/location chain with:

```javascript
.catch(function (error) {
  if (window.MapboxPlugin.isCancellationError(error)) {
    // The old screen's work is finished. Do not continue its startup chain here.
    $resolve();
    return;
  }
  $reject(error);
});
```

Keep this catch at the end of the chain, after all map setup operations. Resolving
the JavaScript action must not be followed by additional map actions for a screen
that has already been destroyed; guard the surrounding OutSystems flow with the
screen's active state. Call initialize once per screen entry and await it before
requesting location. Call close on screen destruction; avoid delayed cleanup
that can close a newer screen's map. This handler change is required in the
consuming app: the plugin cannot decide which user-facing error handlers to hide.

`MAPBOX_LOCATION_TIMEOUT` and `MAPBOX_LOCATION_FIX_INVALID` are separate failures:
the device produced no usable location in time. Do not suppress them as cancellation
or treat them as a map initialization failure. Keep the map usable when location is unavailable and
offer a retry; inspect permissions, enabled location services and device logs
if it persists. Do not repeatedly request location from both OnReady and render
callbacks, which can supersede an in-flight request.

## Initialize An Offline Map

Use `initializeOffline` to open the selected region with networking disabled. The camera starts on that region and may pan to other downloaded coverage.

```javascript
var dpr = window.devicePixelRatio || 1;

Promise.resolve(window.__mapboxScreenClose)
  .then(function () {
    return window.MapboxPlugin.initializeOffline({
      regionId: $parameters.RegionId,   // the id used with downloadOfflineRegion
      inline: true,
      behindWebView: true,
      x: Math.round(20 * dpr),
      y: Math.round(100 * dpr),
      width: Math.round(350 * dpr),
      height: Math.round(500 * dpr)
    });
  })
  .then($resolve)
  .catch(function (error) {
    if (window.MapboxPlugin.isCancellationError(error)) { $resolve(); return; }
    $reject(error);
  });
```

- Takes the same layout options as `initialize` (`inline`, `x`, `y`, `width`, `height`, `minZoom`, `maxZoom`, `autoTouchRouting`), plus `regionId` (required). It is always rendered behind the WebView. `latitude`, `longitude` and `zoom` are optional overrides, as for `showOfflineRegion`.
- On Android, call `resizeMap({ x, y, width, height })` to resize or reposition the offline map while it is open.
- Offline maps start north-up with zero pitch. Pan, rotate, zoom and tilt remain enabled. With no explicit zoom, the default fills the measured viewport, cropping the outer part of the selection. Use `fitMode: "contain"` for the previous whole-region view. Zoom limits and irregular coverage can still leave uncovered edges.
- For automatic positioning, call `initializeOffline({ regionId })` once the header is visible. Put `data-mapbox-header` on the OutSystems header for precise placement. The plugin also detects `.header` or `header`, falling back to the top of `[data-mapbox-map]` or `.map-area`. The map extends to the WebView bottom. Overlay controls and sheets above it. Explicit `inline` settings take precedence. Android reports `MAPBOX_OFFLINE_LAYOUT_TIMEOUT` if the native map never receives a nonzero layout.
- New downloads use shared offline storage and separate map data from online browsing. Networking is disabled when opening an offline map. Other downloaded regions can be visible. In configured three-style mode, a native mask hides map content outside saved polygons. Marker records passed to the download are filtered and restored automatically. Older maps without a polygon snapshot require a new download in this mode. Close the offline map before downloading.
- Rejects with `Offline region '<id>' is not downloaded on this device.` when the region is missing, without showing a map.
- Existing per-region downloads keep their original read path. Re-download them with three styles to join shared coverage. Unmarked legacy regions require downloading again.
- `MAPBOX_ACCESS_TOKEN` must still be configured.
- Do not call `initialize` or `showOfflineRegion` afterwards. Add boundaries, paths and markers after it resolves, as with `initialize`.

## Fly To

Use this when you want an animated camera transition that evokes flight, instead of the instant jump of `setCamera`. For long distances Mapbox builds the curved globe-style flight path automatically.

```javascript
window.MapboxPlugin.flyTo({
  latitude: $parameters.Latitude,
  longitude: $parameters.Longitude,
  zoom: 15,
  bearing: 0,
  pitch: 0,
  duration: 2000
})
  .then($resolve)
  .catch($reject);
```

`duration` is in milliseconds. When omitted, the SDK computes a suitable flight duration from the distance. The promise resolves when the animation starts, matching `setCamera`.

## Move To Current Location Once

### Screen action after InitializeMap

Run this synchronous JavaScript element once after InitializeMap succeeds. It keeps the camera in place while access is unavailable and recenters on the first usable fix when access returns. The GPS block registers independently. Keep the map open when navigating to device Settings.

```javascript
window.MapboxPlugin.autoCenterWhenAvailable({
  zoom: 18,
  preserveCameraWhenUnavailable: true
}, function (code) {
  console.warn("Automatic recenter failed", code);
});
```

### GPS block OnReady

Use a synchronous JavaScript element in the GPS block. The screen's InitializeMap example sets `window.mainMapReady` and dispatches `MainMapLoaded`. This lets the block mount before or after the map loads. Use one GPS indicator per screen. Bind the progress bar to the percentage and hide the accuracy label for -1.

```javascript
(function () {
  if (window.disposeMainMapGps) window.disposeMainMapGps();
  var stop;
  function clearProgress() {
    $actions.UpdateGPSAccuracy(-1, 0);
  }
  function register() {
    if (stop) stop();
    clearProgress();
    stop = window.MapboxPlugin.onLocationAccuracyChanged(function (data) {
      if (!data || !Number.isFinite(data.accuracy) || data.accuracy < 0 ||
          ["waiting", "lost", "unavailable"].includes(data.gpsStatus)) {
        clearProgress();
        return;
      }
      var meters = Math.round(data.accuracy);
      var percentage = meters <= 5 ? 100 : meters <= 10 ? 90 :
        meters <= 20 ? 75 : meters <= 30 ? 60 : meters <= 50 ? 40 :
        meters <= 100 ? 20 : 0;
      $actions.UpdateGPSAccuracy(meters, percentage);
    }, function (code) {
      clearProgress();
      console.warn("GPS accuracy unavailable", code);
    });
  }
  window.addEventListener("MainMapLoaded", register);
  window.disposeMainMapGps = function () {
    window.removeEventListener("MainMapLoaded", register);
    if (stop) stop();
    delete window.disposeMainMapGps;
  };
  if (window.mainMapReady) register();
  else clearProgress();
})();
```

### GPS block OnDestroy

```javascript
if (window.disposeMainMapGps) window.disposeMainMapGps();
```

The parent screen owns the map and closes it in [OnDestroy](#outsystems-screen-ondestroy). The block can remount without recreating the map.

### Automatic recenter behavior

`autoCenterWhenAvailable` and `onLocationAccuracyChanged` share native availability and accuracy callbacks. An optional `onAccuracyChanged` function in the automatic centering options can coexist with the block. It receives `null` while unavailable. A configured minimum zoom or `preserveCameraWhenUnavailable: true` prevents the fallback to zoom 5. If a location request times out, keep browsing and retry the My Location button. Rebuild the native application after updating the plugin.
After `initializeOffline`, a manual `moveToCurrentLocation()` returns to the opening region without requesting location. It resets bearing and pitch to zero and recalculates the opening zoom for the current map dimensions, preserving any explicit initialization zoom. A zoom passed to the button applies only online. Offline success acknowledges the start of the 800 ms animation and carries no GPS fix. Leave `automatic` unset for button taps.

For an online manual recenter button, call `moveToCurrentLocation({ zoom: 18 })` directly. Each tap with permission denied or device location switched off offers Settings. Dismiss the dialog before tapping again. Android opens app permissions or device location settings as appropriate. iOS opens app settings and provides directions for device-wide Location Services. An initial permission prompt may appear first. Automatic centering skips the Settings alert. Handle `MAPBOX_LOCATION_PERMISSION_DENIED`, `MAPBOX_LOCATION_DISABLED` and `MAPBOX_LOCATION_SERVICE_UNAVAILABLE` silently in the button action. Returning from Settings uses the registered automatic centering zoom. Tap again for the manual zoom.

### My Location button

Use an asynchronous JavaScript element. Let the native action handle Settings and propagate unexpected errors.

```javascript
window.MapboxPlugin.moveToCurrentLocation({ zoom: 18 }).then(function () {
  $resolve();
}, function (error) {
  var code = error && (error.code || error.message) || error;
  if (["MAPBOX_LOCATION_PERMISSION_DENIED", "MAPBOX_LOCATION_DISABLED",
       "MAPBOX_LOCATION_SERVICE_UNAVAILABLE"].includes(code)) {
    $resolve();
    return;
  }
  $reject(error instanceof Error ? error : new Error(String(error)));
});
```

This is different from tracking. The user can still drag the map away after this call.

The camera lands on the dot, which shows the filtered position; before the first good fix, or after GPS is lost, it lands on the fresh fix itself. The returned `latitude`/`longitude` are the same point the camera moved to.

## Current Location Accuracy

`getCurrentLocationAccuracy()` returns the latest valid location accuracy:

```javascript
window.MapboxPlugin.getCurrentLocationAccuracy()
  .then(function (result) {
    // result.accuracy is the estimated horizontal uncertainty in meters.
    // result.accuracyLabel is a human-readable accuracy bucket.
    console.log(result.accuracy, result.accuracyLabel);
  })
  .catch($reject);
```

**Returned value:** `{ accuracy: number, accuracyLabel: string }`

`accuracy` is an estimated radius of uncertainty in **meters**, not a percentage.
The Android implementation uses the best recent GPS or network location (up to 30
seconds old). If permission is missing, no recent location is available, or the
location has no accuracy, it returns `{ accuracy: -1, accuracyLabel: "Unknown" }`.

Labels are assigned as follows:

- `Very accurate`: up to 5 m
- `Accurate`: over 5 m and up to 15 m
- `Moderately`: over 15 m and up to 30 m
- `Low`: over 30 m and up to 100 m
- `Poor`: over 100 m

## User Tracking

Use tracking only when the map should continue following the user.

```javascript
window.MapboxPlugin.setUserTrackingEnabled({
  enabled: true
})
  .then($resolve)
  .catch($reject);
```

Disable tracking when the user should be free to move the map without it snapping back:

```javascript
window.MapboxPlugin.setUserTrackingEnabled({
  enabled: false
})
  .then($resolve)
  .catch($reject);
```

### GPS jitter filtering

A phone that is lying still, especially indoors, reports positions that wander by 10 to 50 m. Read naively, those wobbles look like movement at walking or even driving speed. On both platforms every fix now passes through one filter before it reaches the user dot, the camera, the recorded path or JavaScript:

- Fixes less accurate than 25 m, older than 10 s, out of order, or implying an impossible jump are ignored. Before the first good fix, the dot shows a rough position and moves only when a better one arrives.
- The dot stays still until movement is confirmed: 2 consecutive fixes with a trusted Doppler speed of walking pace or more (on `"walking"`, 0.5 m/s with the device rating the speed within 2 m/s), or about 3 consecutive fixes that show either that speed or a step beyond the fix's own accuracy circle. It is held again after 4 fixes without movement.
- After 15 s without a usable fix, or once 3 agreeing fixes show the user really is somewhere else, the path starts a new segment instead of drawing a straight line through buildings.

Choose the thresholds with `trackingProfile`: `"walking"` (default, up to about 29 km/h), `"cycling"` (up to 72 km/h) or `"driving"` (up to 216 km/h). Use `"driving"` for vehicles: with `"walking"`, fast travel is treated as GPS jumps and recorded in short segments. Anything else rejects the call.

```javascript
window.MapboxPlugin.setUserTrackingEnabled({ enabled: true, trackingProfile: "driving" });
```

The profile also applies to `startPathTracking`, stays until changed and resets to walking when the map closes. To see each decision: on Android run `adb shell setprop log.tag.MapboxLocation DEBUG` and filter logcat by `MapboxLocation`; on iOS, debug builds log lines starting with `MapboxLocation`.

## Boundary Overlays

Load boundaries after `initialize` succeeds. Do not initialize the map again just to show or hide boundaries.

Accepted boundary format:

```json
[
  {
    "Id": 90838863,
    "geometry": [
      { "lat": 17.6807217, "lon": 83.2492601 },
      { "lat": 17.6817917, "lon": 83.2522383 },
      { "lat": 17.6812552, "lon": 83.2549626 }
    ]
  }
]
```

Records without a valid `geometry` array are skipped.

### Load Boundaries

```javascript
var boundaryData = typeof $parameters.BoundaryJson === "string"
  ? JSON.parse($parameters.BoundaryJson)
  : $parameters.BoundaryJson;

window.MapboxPlugin.loadBoundaries(boundaryData, {
  visible: true,
  fillColor: "#2E7D32",
  fillOpacity: 0.18,
  lineColor: "#FF0000"
})
  .then($resolve)
  .catch($reject);
```

### Show Or Hide Boundaries

Call this from your enable/disable button.

```javascript
window.MapboxPlugin.setBoundaryVisibility({
  visible: $parameters.IsVisible
})
  .then($resolve)
  .catch($reject);
```

### Clear Boundaries

```javascript
window.MapboxPlugin.clearBoundaries()
  .then($resolve)
  .catch($reject);
```

## Path Tracking

Full reference: [docs/path-tracking-api.md](docs/path-tracking-api.md).

Path tracking lets you record the user's GPS movement as a visible polyline on the map. This is useful for hunt tracking, running routes, or any scenario where you need a trail of where the user has been.

### Start Path Tracking

Begins recording GPS points and drawing a live trail on the map. Optionally enables camera tracking at the same time.

```javascript
window.MapboxPlugin.startPathTracking({
  lineColor: "#FF0000",    // optional, default "#FF0000"
  lineWidth: 3.0,          // optional, default 3.0
  lineOpacity: 0.8,        // optional, default 1.0
  trackCamera: "true",     // optional, default "true" — also enable camera following
  trackingProfile: "walking" // optional: "walking" (default), "cycling" or "driving"
})
  .then($resolve)
  .catch($reject);
```

### Stop Path Tracking

Stops recording and returns all collected points so you can persist them.

```javascript
window.MapboxPlugin.stopPathTracking()
  .then(function (result) {
    // result.points = [{lat: 17.680, lon: 83.249}, ...]
    // result.distance = 1234.5  (meters)
    // result.duration = 45000   (milliseconds of moving time, pauses excluded)
    // result.segments = [{startIndex: 0, endIndex: 50}, {startIndex: 51, endIndex: 100}]
    // result.segmentCount = 2

    // Save to your OutSystems database here
  })
  .catch($reject);
```

### Pause Path Tracking

Temporarily pauses GPS collection and line drawing. The tracking session stays active but no points are collected or drawn while paused.

```javascript
window.MapboxPlugin.pausePathTracking()
  .then(function (result) {
    // result.status = "paused"
    // result.segmentCount = 1 (segments completed so far)
  })
  .catch($reject);
```

### Continue Path Tracking

Resumes GPS collection after a pause. Starts a new line segment from the current position (visual gap between paused sections).

```javascript
window.MapboxPlugin.continuePathTracking()
  .then(function (result) {
    // result.status = "continued"
    // result.segmentCount = 2 (total segments including the new one)
  })
  .catch($reject);
```

**Pause/Continue Flow:**
```
Start → line segment A drawn
  Pause → line stops, no GPS collected
  Continue → new line segment B starts from current position
  Pause → line stops again
  Continue → new line segment C starts
Stop → returns all points + segment boundaries
```

The `segments` array in the stop result tells you where each segment starts/ends in the flat points array:
```json
{
  "points": [{"lat": 1, "lon": 2}, ..., {"lat": 5, "lon": 6}],
  "segments": [
    {"startIndex": 0, "endIndex": 50},
    {"startIndex": 51, "endIndex": 100},
    {"startIndex": 101, "endIndex": 150}
  ],
  "segmentCount": 3
}
```

### Load a Pre-recorded Path

Draws a path from saved coordinates. Use this to display a past hunt track.

```javascript
window.MapboxPlugin.loadPath({
  points: [
    { lat: 17.680, lon: 83.249 },
    { lat: 17.681, lon: 83.250 },
    { lat: 17.682, lon: 83.251 }
  ],
  segments: [              // optional, from stopPathTracking: keeps the pause gaps
    { startIndex: 0, endIndex: 1 },
    { startIndex: 2, endIndex: 2 }
  ],
  lineColor: "#FF0000",    // optional, default "#FF0000"
  lineWidth: 3.0,          // optional, default 3.0
  lineOpacity: 0.8         // optional, default 1.0
})
  .then($resolve)
  .catch($reject);
```

### Clear Paths

Removes all drawn paths from the map.

```javascript
window.MapboxPlugin.clearPaths()
  .then($resolve)
  .catch($reject);
```

### Show Or Hide Paths

Toggle path visibility without removing it.

```javascript
window.MapboxPlugin.setPathVisibility({
  visible: true
})
  .then($resolve)
  .catch($reject);
```

### OutSystems Integration Example

**Start hunt:**
```javascript
window.MapboxPlugin.startPathTracking({ lineColor: "#FF0000" })
```

**Pause hunt (e.g., user takes a break):**
```javascript
window.MapboxPlugin.pausePathTracking()
```

**Continue hunt (resume after break):**
```javascript
window.MapboxPlugin.continuePathTracking()
```

**Stop hunt and save:**
```javascript
window.MapboxPlugin.stopPathTracking()
  .then(function (result) {
    // In a Client Action, call a Server Action to save:
    //   SaveHuntTrack(result.points, result.distance, result.duration, result.segments)
    // The Server Action stores to your Entity/Database
  })
```

**View past hunt:**
```javascript
// Fetch saved points from your database, then:
window.MapboxPlugin.loadPath({
  points: $parameters.SavedPoints,
  segments: $parameters.SavedSegments,  // optional; without it the hunt draws as one line
  gradientColors: ["#2E7D32", "#9E9E9E", "#1E88E5"]  // optional; start → end colours along the track
})
```

`gradientColors` (2 to 8 colours) colours the track by distance from start to end; pause gaps stay gaps and the colour continues after them. See docs/path-tracking-api.md, Gradient tracks.

## Style Layers

These actions work on the layers of the current map style, on both Android and iOS. A *group* is a Mapbox Studio layer folder, stored in each layer's `metadata["mapbox:group"]`. `ToggleOverlays` queues requests in FIFO order while a style reload is in progress; other layer actions require a loaded style.

| Action | Options | Result |
|---|---|---|
| `setLayerVisibility(options)` | `layerId` (required), `visible` (default `true`) | Nothing |
| `getLayersByGroup(options)` | `groupId` (required) | `{ groupId, totalLayers, layers: [{ id, name, type }] }` |
| `setLayerGroupVisibility(options)` | `groupId` (required), `visible` (default `true`) | Success: `{ groupId, visible, updatedCount, updatedLayers, failedCount, failedLayers }`. If no layers update, the error is JSON text with `matchedLayers`, `updatedCount`, and `failedLayers`. |
| `ToggleOverlays(options)` | `groupId` (required), `visible` (default `true`) | Updates matching root-level layers in the style JSON and reloads the style. Requests during a style reload queue and run in order. Returns matched and updated layer IDs; no matches resolve with `matchedCount: 0`. |
| `ToggleMultipleOverlays(options)` | `overlays`: non-empty array of `{ groupId, visible }` | Applies all groups in one style reload. Returns `groups` (each with `groupId`, `visible`, `matchedCount`, `matchedLayers`), total `matchedCount`, and `reloaded`. Unknown groups report zero matches; if none match, no reload occurs. Duplicate group IDs and non-boolean visibility values are rejected. |

```javascript
await MapboxPlugin.setLayerGroupVisibility({ groupId: $parameters.GroupId, visible: false });
await MapboxPlugin.ToggleOverlays({ groupId: $parameters.GroupId, visible: false });

await MapboxPlugin.ToggleMultipleOverlays({ overlays: [
  { groupId: 'ProtectedAreas&Heritage', visible: true },
  { groupId: 'FossickingContext', visible: false },
  { groupId: 'Land&Manager', visible: true }
] });
```

Single and multiple overlay requests share the same FIFO queue. A reload can remove runtime-added layers and annotations; verify and restore application overlays if necessary. A successful result confirms the reload completed, not that the features rendered.

## Markers

Reference for the marker functions on `window.MapboxPlugin`: adding, bulk loading, customizing, removing, and listening for taps. Every function except `onMarkerClick` returns a Promise.

| Function | Purpose |
|---|---|
| [`addMarker(options)`](#addmarkeroptions) | Add or replace one marker |
| [`loadMarkers(markers, options)`](#loadmarkersmarkers-options) | Add many markers in one call |
| [`removeMarker(id)`](#removemarkerid) | Remove one marker |
| [`clearMarkers()`](#clearmarkers) | Remove all markers |
| [`onMarkerClick(callback, errorCallback)`](#onmarkerclickcallback-errorcallback) | Receive marker tap events |

The map must be initialized before adding markers.

### Marker appearance

`isFind` / `IsFind` picks the marker shape. The image sits on a white card with a thin near-black outline that narrows below it to a rounded tip, anchored at the tip on the marker coordinate:

| Marker | Shape | Image |
|---|---|---|
| Find (`isFind: true`) | Rounded square with a flat chin and tip | `imageUrl` (for example an S3 URL), center-cropped to a rounded square |
| Waypoint (`isFind` false or omitted) | Circle with a teardrop tip | `imageBinary` (converted), or `imageUrl`, center-cropped to a circle |

- Until the image loads, or when there is none: a Find shows a light grey tile with a magnifying glass; a Waypoint shows a red compass crosshair on the white card.
- The classic red teardrop pin with a white dot is used for markers **without an image** that are either **plain location pins** (no `isFind` / `IsFind` sent at all, e.g. a searched place) or **offline** (`isOnline: false`). `pinColor` still overrides the red. Markers that send `isFind` (true or false) and are online keep the Find/Waypoint design; any marker with an image shows it in its card.
- Example search pin: `addMarker({ id: "selected-location", latitude, longitude })` — reuse the same `id` so each search moves the pin instead of adding another.
- Private markers (`isPublic: false` / `IsPublic: false`) show a lock tile (soft brown background with a white lock) in the same square or circle. Their image is ignored: a Waypoint binary is not converted and no URL is downloaded. Omitting the field, or `true`, keeps the image.
- `pinColor` overrides the outline and tip color (default `#1F1F1F`), for example `"#16A34A"` for a green outline.
- Both shapes use the same 72 × 96 canvas and tip position as the earlier teardrop pin, so markers stay at the same place on the map.
- `pinStyle` / `PinStyle` is still accepted for compatibility, but no longer changes the look: `"photo"` markers render as the Find or Waypoint design above. The earlier large teardrop photo pin has been retired.

### addMarker(options)

Adds one marker. If a marker with the same `id` already exists, it is replaced.

#### Parameters

| Field | Type | Required | Default | Description |
|---|---|---|---|---|
| `id` | string or number | No | Current time in milliseconds | Unique marker ID, up to 256 characters. Returned as a string. |
| `latitude` | number | Yes | `0` | Between -90 and 90. |
| `longitude` | number | Yes | `0` | Between -180 and 180. |
| `isFind` | boolean | No | `false` | `true`: square Find marker. `false`: circular Waypoint marker. |
| `pinColor` | string | No | Near-black (`#1F1F1F`) | `#RRGGBB` or `#RRGGBBAA` (alpha last). Invalid values fall back to the default. |
| `imageUrl` | string | No | None | Image shown inside the pin. See [Image sources](#marker-image-sources). |
| `imageBinary` | Binary (base64 string), data URI, `ArrayBuffer`, `Uint8Array` or byte array | No | None | **Waypoint markers only.** Image bytes, converted in the WebView. Takes priority over `imageUrl`. Ignored when `isFind` is `true`. See [Waypoint binary images](#waypoint-binary-images). |
| `imageMimeType` | string | No | Detected from the bytes | Optional hint such as `image/png`. The file signature wins when it is recognized. |
| `pinStyle` | string | No | — | Accepted for compatibility; no longer changes the look. See [Marker appearance](#marker-appearance). |
| `isPublic` | boolean | No | `true` | `false` shows the lock tile instead of the image (private Find or Waypoint). |
| `isOnline` | boolean | No | `true` | `true` when the marker is synced with the backend, `false` when it was created on the device and has not been saved yet (so it has no server-assigned ID). The pin looks the same either way; the flag is returned in [`onMarkerClick`](#onmarkerclickcallback-errorcallback) events. |
| `badge` | object | No | None | Draws a round label instead of a pin, such as START and END on a track. See [Badge markers](#badge-markers). |

`latitude` and `longitude` default to `0`, which is a valid coordinate in the Gulf of Guinea. Always pass them.

#### Returns

A Promise that resolves with `{ id: string }`.

#### Errors

The Promise rejects with one of these error codes:

| Code | Cause |
|---|---|
| `MAPBOX_MAP_NOT_INITIALIZED` | `initialize` has not completed, or the map was closed. |
| `MAPBOX_INVALID_COORDINATES` | Coordinates out of range. |
| `MAPBOX_MARKER_IMAGE_NOT_ALLOWED` | `imageUrl` is not an [allowed image source](#marker-image-sources). |
| `MAPBOX_MARKER_LIMIT_EXCEEDED` | 10,000 markers already exist, or the `id` is empty or longer than 256 characters. |
| `MAPBOX_INVALID_MARKER_ID_TYPE` / `MAPBOX_EMPTY_MARKER_ID` (iOS only) | Unusable `id`. |
| `MAPBOX_INVALID_MARKER_IMAGE` | `imageBinary` is not usable image data. |
| `MAPBOX_INVALID_BADGE` | `badge` is not valid; see [Badge markers](#badge-markers). |
| `MAPBOX_INPUT_TOO_LARGE` | The options, including any data URI, exceed 4 MiB. |

#### Example

```javascript
window.MapboxPlugin.addMarker({
  id: $parameters.Id,
  latitude: $parameters.Latitude,
  longitude: $parameters.Longitude,
  isFind: $parameters.IsFind,
  pinColor: "#16A34A",
  imageUrl: "https://cdn.example.com/avatars/42.png"
})
  .then(function (result) {
    $parameters.MarkerId = result.id;
    $resolve();
  })
  .catch($reject);
```

#### Badge markers

A badge is a round label centred on its point (36 x 36 dp/pt) instead of a pin, for example the start and end of a track.

| Field | Type | Required | Default | Description |
|---|---|---|---|---|
| `badge.text` | string | Yes | — | 1 to 12 characters after trimming. One `\n` splits it into two lines. Long text is drawn smaller to fit. |
| `badge.backgroundColor` | string | No | `#1F1F1F` | Circle colour, `#RRGGBB` or `#RRGGBBAA`. |
| `badge.textColor` | string | No | `#FFFFFF` | Text colour. |
| `badge.borderColor` | string | No | `#FFFFFF` | Ring around the circle. |

```javascript
window.MapboxPlugin.addMarker({
  id: "track-start-" + trackId,
  latitude: first.lat,
  longitude: first.lon,
  badge: { text: "START", backgroundColor: "#2E7D32" }
});
window.MapboxPlugin.addMarker({
  id: "track-end-" + trackId,
  latitude: last.lat,
  longitude: last.lon,
  badge: { text: "END", backgroundColor: "#1E88E5" }
});
```

- With `badge`, `isFind`, `pinColor`, `imageUrl`, `imageBinary`, `isPublic` and `pinStyle` are ignored.
- Badges do not take taps: a tap on a badge reaches the map, and `onMarkerClick` is not sent for it.
- Badges are markers: `removeMarker`, an `addMarker` with the same `id`, and `loadMarkers` with `replace` (the default) remove them like any other marker. `loadMarkers` does not draw badges.
- Anything invalid in `badge` rejects with `MAPBOX_INVALID_BADGE`; nothing is drawn.

### loadMarkers(markers, options)

Adds many markers in one native call. Use this instead of calling `addMarker` in a loop.

#### Parameters

`markers` is an array of marker objects. Their keys are capitalized to match the OutSystems structure, unlike `addMarker`:

| Key | Type | Required | Default | Description |
|---|---|---|---|---|
| `Id` | string or number | No | The item's array index | Unique marker ID, up to 256 characters. |
| `Latitude` | number | Yes | `0` | Between -90 and 90. |
| `Longitude` | number | Yes | `0` | Between -180 and 180. |
| `IsFind` | boolean | No | `false` | Same as `isFind` in `addMarker`. |
| `PinColor` | string | No | Near-black (`#1F1F1F`) | Same as `pinColor` in `addMarker`. |
| `ImageUrl` | string | No | None | Same as `imageUrl` in `addMarker`. |
| `ImageBinary` | Binary Data / base64 | No | None | Same as `imageBinary` in `addMarker` (Waypoints only). |
| `ImageMimeType` | string | No | Detected | Same as `imageMimeType` in `addMarker`. |
| `PinStyle` | string | No | — | Same as `pinStyle` in `addMarker`. |
| `IsPublic` | boolean | No | `true` | Same as `isPublic` in `addMarker`. |
| `IsOnline` | boolean | No | `true` | Same as `isOnline` in `addMarker`. `true` if the marker is synced, `false` if it is still offline. |

`options` is optional:

| Field | Type | Default | Description |
|---|---|---|---|
| `replace` | boolean | `true` | `true` removes all existing markers first. `false` keeps them and adds or replaces by `Id`. |

#### Returns

A Promise that resolves with no value.

#### Validation and errors

Every marker is validated before any marker is changed. The whole call is rejected, and existing markers are untouched, when:

| Code | Cause |
|---|---|
| `MAPBOX_TOO_MANY_MARKERS` | More than 10,000 items in the array, or existing plus new markers would exceed 10,000 when `replace` is `false`. |
| `MAPBOX_INVALID_MARKER_ID` | An `Id` is empty or longer than 256 characters. |
| `MAPBOX_MARKER_IMAGE_NOT_ALLOWED` | An `ImageUrl` is not an [allowed image source](#marker-image-sources). |
| `MAPBOX_INVALID_MARKER_IMAGE` | An `ImageBinary` is not usable image data. |
| `MAPBOX_MAP_NOT_INITIALIZED` | The map is not ready. |
| `MAPBOX_INPUT_TOO_LARGE` | The call's JSON exceeds 4 MiB. Many data URIs add up quickly; prefer HTTPS URLs for bulk loads. |

Items with invalid coordinates do not reject the call. They are skipped silently.

#### Example

```javascript
// $parameters.Markers: List of { Id, Latitude, Longitude, IsFind, PinColor, ImageUrl, IsOnline }
window.MapboxPlugin.loadMarkers($parameters.Markers, { replace: true })
  .then($resolve)
  .catch($reject);
```

### removeMarker(id)

Removes one marker. Resolves with no value, whether or not the marker existed.

| Parameter | Type | Description |
|---|---|---|
| `id` | string | The marker's ID. |

The ID must be a non-empty string; numeric IDs are rejected on both platforms. See [Remove one marker](#remove-one-marker-android-and-ios) for the optional callbacks and error behavior.

```javascript
window.MapboxPlugin.removeMarker(String($parameters.Id)).then($resolve).catch($reject);
```

To replace an offline marker with its synced version, remove it by its temporary ID and add it again with the server ID and `isOnline: true`.

### clearMarkers()

Removes every marker. Resolves with no value.

```javascript
window.MapboxPlugin.clearMarkers().then($resolve).catch($reject);
```

### onMarkerClick(callback, errorCallback)

Registers one listener for marker taps. Registering again replaces the previous listener. It does not return a Promise.

The callback receives:

| Field | Type | Description |
|---|---|---|
| `type` | string | Always `"markerClicked"`. |
| `id` | string | ID of the tapped marker. |
| `isOnline` | boolean | The `isOnline` / `IsOnline` value the marker was added with (`true` if it was not set). |
| `latitude` | number | The marker's latitude. |
| `longitude` | number | The marker's longitude. |

```javascript
window.MapboxPlugin.onMarkerClick(function (event) {
  $actions.OnMarkerSelected(event.id);
});
```

- Events are rate-limited to one every 100 ms.
- On Android, tapping the map within 150 m of a marker also reports the nearest marker. On iOS, only a tap on the pin itself counts.

### Marker image loading

1. The marker appears immediately as a plain pin in its color.
2. The image downloads in the background.
3. When the download finishes, the pin switches to show the image.

- **One download per URL.** Markers sharing an `imageUrl` share one download, even if they are added while it is still in progress.
- **Cached in memory.** Up to 64 recent images are kept, so re-adding markers with the same image is instant. The cache is not saved to disk and is cleared when the app restarts.
- **Failures keep the plain pin.** This covers network errors, timeouts (10 seconds), non-200 responses, files over 256 KiB, and data that is not an image. Nothing is reported to JavaScript. The download is retried the next time a marker uses that URL.
- **Images are scaled down** to at most 128 pixels on the long side before drawing. Animated GIFs show their first frame.
- **Replaced or removed markers are safe.** If a marker is removed or given a different image before its download finishes, the late download does not affect it. Downloads that finish after the map is closed are ignored.

### Marker image sources

`imageUrl` (`ImageUrl` in `loadMarkers`) accepts two forms:

| Form | Example | Rules |
|---|---|---|
| HTTPS URL | `https://cdn.example.com/a.png` | HTTPS only, no user name or password in the URL. Must pass the host allowlist, if one is configured, including every redirect. |
| Base64 data URI | `data:image/png;base64,iVBORw0...` | Type `png`, `jpeg`, `jpg`, `webp`, or `gif`. Base64 only, up to 256 KiB of image data. Useful for OutSystems binary data, for example `"data:image/png;base64," + BinaryToBase64(Image)`. |

### Waypoint binary images

Find and Waypoint markers use the same `addMarker` / `loadMarkers` functions and the same native pin renderer; `isFind` / `IsFind` is the only difference. Images are handled per type:

| Marker | Image input | What happens |
|---|---|---|
| Find (`isFind: true`) | `imageUrl` | Unchanged. The URL is passed to native and downloaded there. Binary fields are ignored (one console warning). |
| Waypoint (`isFind` false or omitted) | `imageBinary` | Converted in the WebView into a `data:image/...;base64,` source, then rendered through the existing `imageUrl` path. |
| Waypoint without binary | `imageUrl` | Unchanged, as before. |

Conversion of each Waypoint binary:

1. Accepts OutSystems Binary Data (a base64 string), a data URI, URL-safe or line-wrapped base64, `ArrayBuffer`, `Uint8Array` or an array of bytes.
2. Detects PNG, JPEG, GIF, WebP and BMP from the file signature, so a wrong or `application/octet-stream` type is fine.
3. Decodes the image with the WebView, takes the center square (what the round pin shows anyway) and redraws it at up to 192 x 192: JPEG stays JPEG, everything else becomes PNG (keeps transparency). EXIF rotation is applied, and photos up to 10 MiB are accepted because they are reduced before crossing the bridge.
4. If the WebView cannot decode it, a PNG/JPEG/GIF/WebP up to 256 KiB is sent as-is; otherwise the marker shows a plain pin (or its `imageUrl`, if also given) and a console warning is logged, like a failed image download.

Data that is not binary at all (for example invalid base64) rejects the call before any marker changes. Markers that carry identical bytes share one conversion and one native image. Each Waypoint keeps its own image, ID, coordinates, color and `pinStyle`.

#### Many photos in one call

A `loadMarkers` list may carry many Waypoint photos (for example 100). To keep the map responsive and memory low:

1. Every marker is drawn at once, as a plain pin, before any photo is converted.
2. Photos are converted one at a time, so only one full-size photo is ever decoded in the WebView.
3. Finished photos are sent to the map in small groups (up to 10, at least every 250 ms) using `replace: false` updates by `Id`. Markers without an `Id` get their list index.
4. A marker removed, re-added or cleared while its photo is still converting keeps the newer state; its photo is dropped.
5. The returned Promise resolves when every photo has been applied.

Photos from the camera can take 100–300 ms each to convert, so 100 photos fill in over roughly 10–30 seconds while the map stays usable. Sending smaller images (for example 256 px thumbnails resized on the server) makes this much faster.

OutSystems example (`Markers` is a List of `{ Id, Latitude, Longitude, IsFind, ImageUrl, ImageBinary, ... }`):

```javascript
// Find markers: ImageUrl. Waypoint markers: ImageBinary (Binary Data).
window.MapboxPlugin.loadMarkers($parameters.Markers, { replace: true })
  .then($resolve)
  .catch($reject);
```

```javascript
window.MapboxPlugin.addMarker({
  id: $parameters.WaypointId,
  latitude: $parameters.Latitude,
  longitude: $parameters.Longitude,
  isFind: false,
  imageBinary: $parameters.Photo   // OutSystems Binary Data input
}).then($resolve).catch($reject);
```

Notes:

- Calls with a binary image resolve after every photo is applied. You do not need to wait before `clearMarkers()`, `removeMarker()` or another load: photos for markers changed meanwhile are dropped. Calls without binary fields run exactly as before.
- If a list is larger than the 4 MiB bridge limit, `loadMarkers` sends it in several native calls: the first applies `replace`, the rest append. Missing `Id`s keep their list index. If a later call fails, markers already sent stay on the map.
- `close()` during conversion rejects the call with a cancellation error and nothing is drawn.

Rejected examples: `http://...`, `file:///...`, `https://user:pass@host/...`, `data:text/html;base64,...`, `data:image/png,<raw data>`.

#### Restricting image hosts

By default, any HTTPS host is allowed. To allow only specific hosts, set the `MAPBOX_ALLOWED_MARKER_IMAGE_HOSTS` plugin variable to a comma-separated list in OutSystems Extensibility Configuration, next to the access token, then rebuild the app:

```json
{
  "plugin": {
    "url": "https://github.com/SupriyaDevEnv/cordova-mapbox-outsystems.git",
    "variables": [
      { "name": "MAPBOX_ACCESS_TOKEN", "value": "pk.your_public_runtime_token_here" },
      { "name": "MAPBOX_ALLOWED_MARKER_IMAGE_HOSTS", "value": "cdn.example.com,images.example.com" }
    ]
  }
}
```

- Host names must match exactly (case-insensitive). Subdomains are not included automatically.
- Downloads that redirect to an unlisted host fail, and the marker keeps its plain pin.
- The allowlist does not affect data URIs.

### Marker limits

| Limit | Value |
|---|---|
| Markers on the map | 10,000 |
| Marker ID length | 256 characters |
| Items per `loadMarkers` call | 10,000 |
| Size of one call | 4 MiB of JSON |
| Image data | 256 KiB per image |
| Image download timeout | 10 seconds |
| Tap events | One per 100 ms |

### Marker platform differences

- **Pin size.** Both platforms show the pin at the same logical size: Android draws a 72 × 96 canvas at the device density with a 0.5 icon scale (36 × 48 dp), and iOS uses points. Builds before this correction drew Android pins in physical pixels, so they looked smaller on high-density phones.
- **Tap area.** Android also reports taps on the map within 150 m of a marker. iOS reports only taps on the pin.
- **Non-object items in `loadMarkers`.** Android skips `null` items. On iOS, one non-object item makes the whole array read as empty, so with `replace: true` all markers are cleared.

## Other Actions And Events

These actions are available on Android and iOS but were not described above.

### Map style, version and bearing

```javascript
// Replace the style. Resolves when the new style has loaded; add custom layers again afterwards.
window.MapboxPlugin.setMapStyle({ styleUrl: 'mapbox://styles/mapbox/satellite-streets-v12' });

// Inspect the loaded style's root layers, imports, and complete JSON.
window.MapboxPlugin.inspectStyleStructure().then(function (result) {
  console.log(result.rootLayers, result.imports, result.styleJSON);
});

// Mapbox SDK version as a string, e.g. "11.30.0". Callback style, not a Promise.
window.MapboxPlugin.getMapboxVersion(function (version) { console.log(version); });

// Animate the map back to north-up.
window.MapboxPlugin.resetMapBearing();
```

`styleUrl` follows the same rules as `initialize` (see Security).

### Event callbacks

Register these after `initialize` resolves. Each stays active until the map closes; registering again replaces the previous callback.

| Callback | Payload |
|---|---|
| `onMapTap` | `{ type: "mapTapped", latitude, longitude }` (taps near a marker go to `onMarkerClick` instead) |
| `onCompassChanged` | `{ bearing, visible }` — `visible` is false when the map is within 1° of north |
| `onTrackingStatusChanged` | `{ userLocation, userTracking, deviceHeading, headingFollowMode }` (all booleans); sent once on registration and after each change |
| `onBoundaryAreaChanged` | `{ areaAcres, pointCount }` while drawing a boundary |

```javascript
window.MapboxPlugin.onCompassChanged(function (e) {
  // Show a "reset north" button only when the map is rotated.
  $actions.SetCompassVisible(e.visible);
});
```

### Drawing a boundary

Lets the user tap points on the map to draw an area.

```javascript
window.MapboxPlugin.onBoundaryAreaChanged(function (e) {
  console.log(e.pointCount + ' points, ' + e.areaAcres.toFixed(2) + ' acres');
});
window.MapboxPlugin.startBoundaryDrawing();   // user taps the map to add points
window.MapboxPlugin.undoBoundaryPoint();      // removes the last point
window.MapboxPlugin.saveBoundaryDrawing({ name: 'North field' })
  .then(function (result) {
    // result = { name, geometry: [{ lat, lon }, ...], count, areaAcres }
  });
window.MapboxPlugin.cancelBoundaryDrawing();  // discards the drawing
```

`saveBoundaryDrawing` needs at least 3 points. `geometry` uses the same `{ lat, lon }` format as `loadBoundaries`.

## Touch Routing

On iOS, dragging or pinching either the native map or the behind-WebView overlay pauses camera following and cancels the current camera animation. Location updates and an already-running path recording continue. Ending the gesture does not resume following; call `moveToCurrentLocation` or enable user tracking explicitly to resume. A pending current-location result still resolves if a gesture pauses its camera movement before the fix arrives.

On Android and iOS, a gesture starting in an overlay exclusion rectangle stays with the WebView. Otherwise it goes to native Mapbox only when it starts inside the laid-out map rectangle. Touches outside the map stay with the WebView. The chosen target keeps the entire gesture, including movement outside its original rectangle.

### Automatic Android and iOS overlay regions

`initialize({ behindWebView: true, ... })` starts plugin-owned DOM tracking by default on Android and iOS. No separate OutSystems touch script is needed. It tracks standard interactive HTML controls and roles, OutSystems bottom sheets, popups, modals and sidebars, `.map-control-btn`, `.map-touchable`, `.map-touch-region`, `[data-map-touch-region]`, and inline `cursor: pointer` tag controls inside `.tags-container`.

- Keep your existing map initialization and `setViewport`/`resizeMap` calls. Without a marked map element, automatic tracking finds only the control types above.
- Mark custom clickable or draggable containers with the `map-touch-region` class. Do not put this class on the map container or the whole screen unless all touches there should go to the WebView.
- Rectangles are clipped to the viewport and scroll containers, converted from CSS coordinates to native pixels using device pixel ratio, and deduplicated. Hidden and `pointer-events: none` controls are excluded.
- The plugin updates regions after DOM changes, scrolling, resizing, loads, and relevant CSS animations/transitions. It disconnects observers and listeners on `close()`, reinitialization, or page exit. Call `close()` when leaving the map screen in an OutSystems single-page navigation flow.
- Updates are serialized and failed updates are retried. Android and iOS accept up to 256 regions. Beyond that, the plugin merges neighbouring regions and warns in the console; every control stays in the WebView and map gestures keep working, but some map area next to merged controls also goes to the WebView. Earlier versions allowed 50 regions on Android and 20 on iOS, and then routed the entire viewport to the WebView, which disabled map gestures.

#### Recommended: mark the map element

Add the `data-mapbox-map` attribute to the transparent element the map shows through (the container you size the map to):

```html
<div class="map-area" data-mapbox-map></div>
```

With this attribute, tracking no longer depends on element types. **Anything drawn over the map takes its touches**: clickable containers (OutSystems Containers with an OnClick render as plain `div`s), cards, chips, scrollable rows and lists, labels, images and custom bottom sheets. Touches reach the map only where nothing is drawn.

- The marked element and the layout containers around it belong to the map.
- An element counts as drawn when it has a visible background colour or image, its own text, is an image/SVG/video/canvas/iframe/form field, scrolls, has `cursor: pointer`, or matches the control list above.
- Transparent wrappers with no text of their own let touches through, so a full-height column holding the map buttons does not block the map between them. A border or shadow alone does not claim the area inside it.
- Set `pointer-events: none` on decorations (scale bar, attribution, crosshair) that should never take touches. Add `map-touch-region` to a transparent element that must keep its touches, such as a transparent backdrop that closes a menu.
- A tap on the map never reaches the page. Close menus or blur inputs from your `onMapTap` callback, or use a backdrop with `map-touch-region`.
- Each update visits every element once and reads styles only for elements over the map that are not already covered; in browser tests a map screen took well under a millisecond, so updates can run on every frame of a sheet drag or animation.
- `autoTouchRouting: false` ignores the attribute and keeps protecting only `.map-control-btn`.

[docs/touch-routing-demo.html](docs/touch-routing-demo.html) is a browser simulation of a map screen that compares this mode with the control-type list.
- Normal WebView events handle clicks. The plugin does not simulate `.click()` or intercept DOM touch events. Controls must be reachable through normal DOM hit testing; check overlapping elements and `pointer-events` if a custom control still fails.

After rebuilding the Android and iOS apps with this version, disable/remove the old standalone touch script. Its `window.__mapboxTouchBridge.stop()` is also called at automatic initialization if present, but the old script must not run again afterward. Remove the standalone touch script on both Android and iOS.

Test map pan/pinch, tags, bottom-sheet drags, popup backdrops, scrolling, rotation, and repeated open/close on physical Android and iOS devices. DOM/bridge tests do not replace device testing.

OutSystems feedback messages (`.feedback-message`, including error, warning, success and information variants) are also tracked automatically on Android and iOS. Their taps remain in the WebView so existing OutSystems click/dismiss handlers can run. The plugin does not add a dismissal action to messages that do not already have one.

If your page disables pointer events on map overlays, enable them for feedback messages in the app stylesheet:

```css
.feedback-message,
.feedback-message * {
  pointer-events: auto !important;
}
```

Rebuild both native apps after updating the plugin. Verify a message can receive taps while visible, and map gestures work in its former area after it disappears. No separate message touch script or additional class on generated feedback messages is required.

### Manual regions and compatibility

Set `autoTouchRouting: false` to disable broad automatic discovery. For compatibility with existing OutSystems initialization JS, behind-WebView maps still track `.map-control-btn` elements in this mode. Only their visible, clipped bounds are reserved for WebView input; the surrounding map remains available to native gestures. This deliberately changes the previous full opt-out behavior so existing map buttons work without editing initialization JS. Calling `setTouchableRects` explicitly (including `[]`) takes full manual ownership and stops all automatic tracking until the next initialization, so manual and automatic writers do not overwrite each other. The existing method and native-pixel coordinate convention remain supported. Both platforms accept WebView-local native-pixel rectangles (CSS viewport coordinates multiplied by device pixel ratio). iOS converts them to UIKit points and checks them relative to the WebView, so map resizing does not discard off-map exclusions.

```javascript
var dpr = window.devicePixelRatio || 1;
window.MapboxPlugin.setTouchableRects([
  {
    x: 0,
    y: 0,
    width: window.innerWidth * dpr,
    height: 90 * dpr
  },
  {
    x: 0,
    y: (window.innerHeight - 55) * dpr,
    width: window.innerWidth * dpr,
    height: 55 * dpr
  }
])
  .then($resolve)
  .catch($reject);
```

## Token Handling

The Mapbox access token is configured once through OutSystems extensibility configuration. It never crosses the JavaScript bridge: passing `token` in `initialize()` is ignored for security and never reaches native.

```json
{
  "plugin": {
    "url": "https://github.com/SupriyaDevEnv/cordova-mapbox-outsystems.git",
    "variables": [
      {
        "name": "MAPBOX_ACCESS_TOKEN",
        "value": "pk.your_public_runtime_token_here"
      }
    ]
  }
}
```

## OutSystems Setup

1. Add the plugin repository URL to the mobile app extensibility configuration, pinned to a release tag or commit (for example `#v1.0.9`).
2. Set `MAPBOX_ACCESS_TOKEN` and, for production, `MAPBOX_ALLOWED_MARKER_IMAGE_HOSTS` and `LOCATION_USAGE_DESCRIPTION`.
3. Create OutSystems Client Actions that call the JavaScript examples above.
4. Generate the Android/iOS mobile app.
5. Test on real Android and iOS devices; see [docs/testing.md](docs/testing.md).

## Production packaging

The production plugin contains `plugin.xml`, `package.json`, `README.md`, `CHANGELOG.md`, `www/`, `src/`, and `hooks/`. The token-check hook, the Android Gradle file, and all Android/iOS source files are build inputs and must remain included.

The npm `files` allowlist excludes development files from `npm pack` (npm also includes `package.json` and `README.md`). `.gitattributes` excludes `tests/`, `.github/`, and Git configuration files from `git archive` and GitHub source ZIPs. All regression tests, including the five native Python tests, remain in Git and CI; Python is not required to install or run the packaged plugin.

Create an OutSystems plugin ZIP from a committed revision:

```sh
git archive --format=zip --output=../cordova-mapbox-outsystems.zip HEAD
```

The ZIP has `plugin.xml` at its root. Do not ZIP the working directory manually: that would include development files and bypass the archive exclusions. A Git clone still contains tests and CI files; for a clean distributable use the ZIP or npm package. Pin the reviewed commit when configuring a production Git installation.

From a development checkout, run `python3 tests/check-package.py` to verify the actual ZIP and npm tarball, including every file referenced by `plugin.xml`. Native build and device validation must still be performed with the consuming OutSystems application.

## iOS Location Prompt

Set `LOCATION_USAGE_DESCRIPTION` to the text iOS shows when asking for location access. It defaults to a generic message ("This app uses your location…"); set your own app name:

```json
{
  "name": "LOCATION_USAGE_DESCRIPTION",
  "value": "Your App uses your location to show your position on the map."
}
```

## SDK Versions

- Android uses Mapbox Maps `11.30.0` by default.
- iOS pins Mapbox Maps to `11.30.0`.
- iOS reads the token natively and assigns it via `MapboxOptions.accessToken`.

## Android Size Reduction

The Android build filters native libraries to production device ABIs by default:

```text
arm64-v8a,armeabi-v7a
```

This filter applies to every native library in the app, not only Mapbox. Set the value to `all` to keep every ABI, for example to support x86_64 Chromebooks. The plugin reads `MAPBOX_ANDROID_ABIS` and `MAPBOX_ANDROID_VERSION` from the generated `config.xml`; a Gradle property or environment variable of the same name takes precedence. Unknown ABI names and non-exact versions such as `11.+` fail the build.

The plugin does not enable R8 minification or resource shrinking. Cordova loads plugin classes by name, so turning shrinking on is left to the app, together with keep rules for its plugins.

Override the ABIs in OutSystems only when needed:

```json
{
  "name": "MAPBOX_ANDROID_ABIS",
  "value": "arm64-v8a"
}
```

For emulator testing, include `x86_64`:

```json
{
  "name": "MAPBOX_ANDROID_ABIS",
  "value": "arm64-v8a,armeabi-v7a,x86_64"
}
```

## Notes

- Call `initialize` once per map screen load.
- Call `loadBoundaries` after `initialize`.
- Use `setBoundaryVisibility` for show/hide. Do not reinitialize the map for boundary toggles.
- Use `moveToCurrentLocation` for a one-time move to user location.
- Use `setUserTrackingEnabled` only when the map should keep following the user.
- Background location tracking is not part of the Mapbox map view. Add a background geolocation plugin or native background location feature for that use case.

### Remove one marker (Android and iOS)

`MapboxPlugin.removeMarker(markerId, success?, error?)` removes the marker created
by `addMarker` or `loadMarkers` with that exact string ID. It returns a Promise and
also accepts optional success/error callbacks:

```javascript
await MapboxPlugin.removeMarker('record-123');

// Callback form for Cordova/OutSystems integrations:
MapboxPlugin.removeMarker('record-123', function () {
  console.log('Marker removed');
}, function (error) {
  console.error(error);
});
```

- Success has no payload. Unknown/already removed IDs succeed without changing other markers.
- Missing, empty, or non-string IDs fail with `MAPBOX_MARKER_ID_REQUIRED`.
  Numeric record IDs must be converted to strings explicitly.
- Without an error callback, failures reject the Promise. With callbacks, the returned
  Promise follows the callback result, just like `promise.then(success, error)`.
- Removal clears marker metadata and pending image subscriptions, while keeping other
  markers and the registered marker-click callback active. Closing/reinitializing the
  map cancels pending operations through the existing cancellation mechanism.
- The native Cordova action remains `removeMarker` with arguments `[{ id: markerId }]`.
