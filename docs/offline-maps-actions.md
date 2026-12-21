# Offline maps in OutSystems

## Startup

For a single OutSystems call, pass `waitForReady: true` to `configureOfflineStyles`. Its promise returns the final report once every style has been checked and any required downloads have finished. Check `allStylesReady` before proceeding. The default background behavior below applies when the option is omitted.

After Cordova is ready, configure the plugin once per WebView. Supply three different Mapbox Studio URLs. Replace the example IDs with your own stable names. Configuration lasts for the session. Pass the URLs from application settings each time the app starts. The legacy single-style workflow remains available without configuration.

```js
await window.MapboxPlugin.configureOfflineStyles({
  styles: [
    { id: "base", url: $parameters.Style1Url },
    { id: "terrain", url: $parameters.Style2Url },
    { id: "satellite", url: $parameters.Style3Url }
  ],
  defaultStyleUrl: $parameters.Style1Url
});
```

Configure the plugin token and allowed marker image hosts using the existing Cordova preferences. Supply public HTTPS image URLs. For private pins the plugin skips image requests. The app owns any embedded ImageBinary values and inline data URLs.

Configuration returns immediately after starting the native style check. It does not wait for downloads. New map sessions share this work. Missing or incomplete packs download in sequence and expired packs are refreshed. Requests can use cellular data. Concurrent identical configurations share the same check. Region downloads wait for preparation and recheck native storage. Opening an offline map does not wait for network access.

For an optional final status, call this after configuration resolves.

```js
window.MapboxPlugin.whenOfflineStylesReady().then(function (report) {
    alert(JSON.stringify(report));
});
```

The report lists each style as available, downloaded, stale or failed. A stale pack was complete before a refresh could not finish. It counts toward alreadyDownloaded and refreshPending. Check failedStyles and allStylesReady separately from configuration success. Call configureOfflineStyles again to retry after connectivity returns. The region completion listener only reports region operations.

## Capture a selection

Use native pixels relative to the initialized map. Container coordinates are valid when the map container matches the native viewport. For a full-screen native map use the actual map origin. Capture the polygon once and keep it while the confirmation sheet is open.

```js
const box = document.getElementById($parameters.SelectionId).getBoundingClientRect();
const map = document.getElementById($parameters.MapContainerId).getBoundingClientRect();
const scale = window.devicePixelRatio || 1;
const area = await window.MapboxPlugin.getSelectedAreaBounds({
  x: (box.left - map.left) * scale, y: (box.top - map.top) * scale,
  width: box.width * scale, height: box.height * scale
});
$parameters.AreaJson = JSON.stringify(area);
```

Pass a JSON array of candidate markers from your Entity. The plugin filters a supplied list to the polygon, handles holes and deduplicates IDs. It cannot fetch Entity rows directly. If the app already queries by bounding box, pass all matching pages and include hidden categories.

```js
const preview = await window.MapboxPlugin.getMarkersInArea({
  polygon: JSON.parse($parameters.AreaJson).polygon,
  markers: $parameters.MarkersJson
});
$parameters.MarkerCount = preview.totalMarkers;
$parameters.FilteredMarkersJson = JSON.stringify(preview.markers);
```

## Download styles and tiles only

Configure styles first, then initialize the online selection map. Register progress after initialization. Use the captured polygon as the input to the download. Omit the markers option for this phase.

```js
(async function () {
  try {
    const p = window.MapboxPlugin;
    p.onOfflineDownloadProgress(event => {
      $actions.OnDownloadProgress(JSON.stringify(event));
    });
    const result = await p.downloadOfflineRegion({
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

Bind the progress bar to overallPercent. The styles phase reports styleIndex (one-based), styleCount (packs requiring work) and styleUrl. When all packs are current, the download can proceed directly to tiles. Tiles reach 98%, verification reaches 99% and completion reaches 100%. Save ResultJson on success.

Close the selection map, call initializeOffline({regionId}), then use setMapStyle({styleUrl}), setLayerVisibility({layerId, visible}) and setLayerGroupVisibility({groupId, visible}). Use the actual Studio layer ID or mapbox:group metadata ID. During style switching, saved controls missing from the target style are skipped and replayed when available again.

## Download and persist

The example calls OnDownloadProgress(ProgressJson) and SaveOfflineMap(ResultJson, MarkersJson) in the host app. Supply candidate JSON as MarkersJson. Omit persist if you only need plugin storage. If supplied, SaveOfflineMap must reject on failure. Register the listener after map initialization. Close and reinitialization clear Cordova listeners. The following asynchronous JavaScript node uses the polygon from AreaJson. It expects Success, ErrorMessage, ResultJson and EstimatedMB outputs.

```js
(async function () {
  const p = window.MapboxPlugin;
  try {
    const area = JSON.parse($parameters.AreaJson);
    const {markers} = await p.getMarkersInArea({
      polygon: area.polygon, markers: $parameters.MarkersJson || "[]"
    });
    const selection = { polygon: area.polygon, detail: $parameters.Detail };
    const estimate = await p.estimateOfflineRegionSize(selection);
    $parameters.EstimatedMB = estimate.estimatedMB;
    if (!estimate.withinLimits) throw "MAPBOX_REGION_TOO_LARGE";
    const disk = await p.getAvailableStorage();
    if (disk.availableBytes < estimate.estimatedBytes) throw "MAPBOX_INSUFFICIENT_STORAGE";
    p.onOfflineDownloadProgress(event => {
      $actions.OnDownloadProgress(JSON.stringify(event));
    });
    const result = await p.downloadOfflineRegion({
      ...selection, regionId: $parameters.RegionId, wifiOnly: $parameters.WifiOnly,
      estimatedTotalMB: estimate.estimatedMB, markers,
      persist: async result => {
        await $actions.SaveOfflineMap(JSON.stringify(result), JSON.stringify(markers));
      }
    });
    $parameters.ResultJson = JSON.stringify(result);
    $parameters.Success = true;
  } catch (error) {
    $parameters.Success = false;
    $parameters.ErrorMessage = String(error);
  } finally {
    $resolve();
  }
})();
```

For a delayed marker query, pass an async function as markers. It receives the map result and returns an array or JSON string. Use [] for a region with no markers. Omitting markers preserves prior associations on tile-only refreshes. To retry the image stage independently use downloadOfflineMarkerImages({regionId, markers, wifiOnly, persist}). The separate action has its own progress sequence. Use the combined call for one continuous sequence.

Progress includes regionId, phase, status, overallPercent, phasePercent, completedMB and optional estimatedTotalMB. Use overallPercent for the bar. Marker image events include totalMarkers, totalUniqueImages, downloadedImages, reusedImages and failedImages. completedMB describes resource sizes, including reused resources, rather than a network byte counter. A failed operation rejects and sends failed. cancelOfflineDownload cancels the active native job. It cannot interrupt an OutSystems action already executing. The final persistence stage is protected from cancellation. Without persist, 100% only confirms plugin work.

## Local data model and opening

* LocalDownloadedMap stores RegionId, bounds, polygon, zooms, styleUrl, sizeBytes, downloadedAt and application completion status.
* The plugin saves display fields, polygon geometry and thumbnail references in one IndexedDB transaction per region. No separate marker table is required. Store additional business details in the app if required. Delete user-specific regions at logout on shared devices.
* LocalMapVisibility stores marker group, layer and layer group preferences. Replay these after map initialization.

Use getOfflineRegionIds for reconciliation. Keep application rows on read errors. Check both the local database and getOfflineRegionStatus before opening a configured download. The status reads tile counts, the native manifest, available style packs and thumbnail references. If the polygon snapshot is missing, download the region again with markers. This also applies to older downloads created before snapshot support. Native completion and application persistence are separate.

```js
const p = window.MapboxPlugin;
const regionId = $parameters.RegionId;
const status = await p.getOfflineRegionStatus({regionId});
if (!status.nativeResourcesReady) throw "MAPBOX_OFFLINE_INCOMPLETE";
await p.initializeOffline({regionId});
// initializeOffline restores the saved pins for all matching regions automatically.
await p.setMarkerGroupVisibility({groupId:"parking", visible:false});
await p.setLayerVisibility({layerId:"trails", visible:true});
await p.setMapStyle({styleUrl:$parameters.Style2Url});
```

The latest saved record wins when marker IDs overlap. A new loadMarkers call with replace:true overwrites the restored set. The existing limit is 10,000 markers. CategoryId or GroupId must be stable. Layer IDs and group IDs must match across the three styles for replay. The plugin retains settings through setMapStyle within the map session. Save preferences separately across restarts. Use deleteOfflineRegion({regionId}) before removing database associations. Shared thumbnails are removed after the final owner is deleted. Thumbnail keys use the full image URL. Version image URLs when artwork changes and avoid credentials in URLs.

## Storage and test boundaries

Both platforms use shared tile coverage for new downloads. Android uses its default TileStore. iOS uses shared-tiles under Application Support. shared-data is separate from normal browsing data. A nonempty .complete file records the style URLs. Legacy per-region maps retain their read paths. Re-download those maps to join shared coverage. Old iOS copies may remain until region deletion. For updates where uninterrupted access is essential, download a new versioned ID before switching the application reference.

The native download checks existing style packs and skips complete packs with no expiry or a future expiry. All three descriptors are supplied for the region. Shared packs survive region deletion. Estimates use three times the default tile estimate unless a measured combined bytesPerTile is provided. They exclude style packs and thumbnails. The wifiOnly option restricts tile requests and image requests. Style pack requests have no equivalent restriction.

Test on both platforms with the actual three styles. Browse a distant location online, download two overlapping regions, restart in airplane mode, pan between both regions and the previously browsed location, switch all three styles, toggle initially hidden layers and marker groups, cancel during map and image stages, then delete one region. Confirm the shared image still renders in the other region. The renderer uses offline resources with networking disabled. A camera-tracked white mask covers the area outside the union of saved polygons. This is a visual overlay. Verify alignment during zooming, rotation, pitch, resizing and style changes. Close and reopen the view after changing downloaded coverage. Verify custom style sources and zoom coverage on device.
