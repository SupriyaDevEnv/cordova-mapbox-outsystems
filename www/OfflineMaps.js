'use strict';

// IndexedDB keeps the shared thumbnail and region references in one transaction.
// The app owns marker records. Only public marker thumbnails are stored here.
function imageStore() {
  let database;
  function open() {
    if (!database) database = new Promise((resolve, reject) => {
      const request = indexedDB.open('MapboxOfflineImages', 2);
      request.onupgradeneeded = () => {
        for (const name of ['images','regions','snapshots']) {
          if (!request.result.objectStoreNames.contains(name)) request.result.createObjectStore(name);
        }
      };
      request.onsuccess = () => {
        request.result.onversionchange = () => { request.result.close(); database = null; };
        resolve(request.result);
      };
      request.onerror = () => reject('MAPBOX_OFFLINE_STORAGE_FAILED');
    });
    return database;
  }

  async function read(table, keys) {
    if (!keys.length) return [];
    const db = await open();
    const store = db.transaction(table).objectStore(table);
    return Promise.all(keys.map(key => new Promise((resolve, reject) => {
      const req = store.get(key);
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject('MAPBOX_OFFLINE_STORAGE_FAILED');
    })));
  }

  async function save(id, entries, snapshot) {
    const db = await open();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(['images', 'regions', 'snapshots'], 'readwrite');
      const images = tx.objectStore('images');
      const regions = tx.objectStore('regions');
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject('MAPBOX_OFFLINE_STORAGE_FAILED');
      if (!entries) tx.objectStore('snapshots').delete(id);
      else if (snapshot) tx.objectStore('snapshots').put(snapshot, id);
      const old = regions.get(id);
      old.onsuccess = () => {
        const next = entries ? Array.from(entries.keys()) : [];
        if (entries) regions.put(next, id);
        else regions.delete(id);
        for (const url of new Set((old.result || []).concat(next))) {
          const req = images.get(url);
          req.onsuccess = () => {
            const owners = new Set(req.result ? req.result.owners : []);
            if (entries && entries.has(url)) owners.add(id);
            else owners.delete(id);
            if (!owners.size) images.delete(url);
            else images.put({ owners: Array.from(owners),
              png: entries && entries.get(url) || req.result.png }, url);
          };
        }
      };
    });
  }
  return { read, save };
}

// Coordinates are [longitude, latitude]. Treat the outer boundary as covered.
function inside(ring, x, y) {
  let hit = false;
  for (let i = 0, k = ring.length - 1; i < ring.length; k = i++) {
    const [a,b] = ring[k], [c,d] = ring[i];
    const cross = (x-a)*(d-b) - (y-b)*(c-a);
    if (cross === 0 && (x-a)*(x-c) <= 0 && (y-b)*(y-d) <= 0) return true;
    if ((b > y) !== (d > y) && x < a + (c-a)*(y-b)/(d-b)) hit = !hit;
  }
  return hit;
}

function selectMarkers(list, polygon) {
  if (typeof list === 'string') {
    try { list = JSON.parse(list); } catch (_) { throw 'MAPBOX_INVALID_MARKERS'; }
  }
  if (!Array.isArray(list)) throw 'MAPBOX_INVALID_MARKERS';
  if (polygon?.type !== 'Polygon' || !Array.isArray(polygon.coordinates) || !polygon.coordinates.length ||
      polygon.coordinates.some(r => !Array.isArray(r) || r.length < 3 ||
        r.some(p => !Array.isArray(p) || !Number.isFinite(p[0]) || !Number.isFinite(p[1]))))
    throw 'MAPBOX_INVALID_POLYGON';
  const rows = new Map();
  const [outer, ...holes] = polygon.coordinates;
  for (const row of list) {
    if (!row || row.Id == null || !String(row.Id).trim() ||
        row.Longitude == null || row.Latitude == null ||
        !String(row.Longitude).trim() || !String(row.Latitude).trim()) throw 'MAPBOX_INVALID_MARKERS';
    const x = Number(row.Longitude), y = Number(row.Latitude);
    if (!Number.isFinite(x) || !Number.isFinite(y) || Math.abs(x) > 180 || Math.abs(y) > 90)
      throw 'MAPBOX_INVALID_COORDINATES';
    if (!inside(outer,x,y) || holes.some(ring => inside(ring,x,y))) continue;
    const copy = Object.assign({}, row, {Id:String(row.Id), Longitude:x, Latitude:y});
    if (copy.IsPublic === false) {
      delete copy.ImageUrl;
      delete copy.ImageBinary;
      delete copy.ImageMimeType;
    }
    rows.set(copy.Id, copy);
  }
  return Array.from(rows.values());
}

// For a convex selection, each edge bounds how far a north-up viewport can
// reach from the center. Native code evaluates these limits at layout time.
// A bounding box alone would still leave empty triangles on rotated downloads.
function coverageFit(polygon) {
  if (polygon.coordinates.length !== 1) return null;
  const points = polygon.coordinates[0].map(([lng,lat]) =>
    [lng/360, Math.asinh(Math.tan(lat*Math.PI/180))/(2*Math.PI)]);
  const last = points[points.length-1];
  if (last && last[0] === points[0][0] && last[1] === points[0][1]) points.pop();
  if (points.length < 3) return null;
  const x = points.reduce((sum,p) => sum+p[0],0)/points.length;
  const y = points.reduce((sum,p) => sum+p[1],0)/points.length;
  const edges = [];
  let winding = 0;
  for (let i=0; i<points.length; ++i) {
    const a = points[i], b = points[(i+1)%points.length], c = points[(i+2)%points.length];
    const dx = b[0]-a[0], dy = b[1]-a[1];
    if (!dx && !dy) continue;
    const turn = dx*(c[1]-b[1])-dy*(c[0]-b[0]);
    if (Math.abs(turn) > 1e-19) {
      if (winding && winding*turn < 0) return null;
      winding = Math.sign(turn);
    }
    const distance = Math.abs(dx*(y-a[1])-dy*(x-a[0]));
    if (!distance) return null;
    edges.push([Math.abs(dy)/distance, Math.abs(dx)/distance]);
  }
  return winding ? {longitude:x*360,latitude:Math.atan(Math.sinh(2*Math.PI*y))*180/Math.PI,edges} : null;
}

module.exports = function install(api, call, generation, cancelThumbnail, cache = imageStore(), forget = () => {}) {
  const base = Object.assign({}, api);
  let config, job, listener, offline = false;
  let preparation, preparing = false;

  // A WebView owns one warm-up, independent of the currently visible map.
  async function prepare(styles) {
    const results = [];
    for (const {id,url} of styles) {
      try {
        const status = await call('prepareOfflineStyle', [{url}]);
        results.push({id, status});
      } catch (error) {
        results.push({id, status:'failed', error:reason(error)});
      }
    }
    const count = status => results.filter(r => r.status === status).length;
    return {success: !count('failed'), totalStyles: results.length,
      alreadyDownloaded: count('available') + count('stale'),
      newlyDownloaded: count('downloaded'), failedStyles: count('failed'),
      refreshPending: count('stale'), allStylesReady: !count('failed'), styles: results};
  }
  api.whenOfflineStylesReady = () => preparation || Promise.reject('MAPBOX_OFFLINE_STYLES_REQUIRED');
  const records = new Map(), hidden = new Set(), layers = new Map();
  const cancelled = 'MAPBOX_DOWNLOAD_CANCELLED';
  const reason = e => typeof e === 'string' && /^MAPBOX_[A-Z0-9_]+$/.test(e) ? e : 'MAPBOX_OFFLINE_STORAGE_FAILED';

  function check(j) {
    if (job !== j || j.cancelled || j.generation !== generation()) throw cancelled;
  }
  function notify(j, phase, percent, fields = {}) {
    if (!listener || job !== j || (j.generation !== generation() && phase !== 'cancelled')) return;
    j.percent = Math.max(j.percent, Math.min(100, Math.round(percent)));
    const status = ['completed', 'failed', 'cancelled'].includes(phase) ? phase : 'downloading';
    const event = Object.assign({ phasePercent: 0, message: phase.replace(/-/g, ' '),
      completedMB: j.mb, estimatedTotalMB: j.estimate, completedResources: 0, requiredResources: 0 },
      fields, { phase, regionId: j.id, status, overallPercent: j.percent });
    try { listener(event); } catch (_) { /* UI errors must not interrupt persistence. */ }
  }

  api.onOfflineDownloadProgress = (fn, error) => {
    listener = fn;
    base.onOfflineDownloadProgress(p => {
      const j = job;
      if (!j || j.cancelled || j.stage !== 'map' || j.generation !== generation()) return;
      const tiles = /^tiles/.test(p.phase);
      const style = /^style/.test(p.phase);
      const pc = Math.min(100, Math.max(0, Number(p.percent) || 0));
      const stylePercent = p.styleCount ? ((p.styleIndex - 1) * 100 + pc) / p.styleCount : pc;
      if (tiles) j.mb = Math.max(j.mb, p.completedMB || 0);
      notify(j, tiles ? 'tiles' : style ? 'styles' : 'preparing',
        tiles ? 15 + pc * (j.withMarkers ? 0.7 : 0.83) : style ? 5 + stylePercent / 10 : 2,
        Object.assign({}, p, { nativePhase: p.phase, phasePercent: pc,
          completedResources: p.completed, requiredResources: p.required }));
    }, error);
  };

  api.getMarkersInArea = async ({markers, polygon} = {}) => {
    if (!polygon || polygon.type !== 'Polygon' || !polygon.coordinates?.length) throw 'MAPBOX_INVALID_POLYGON';
    const rows = selectMarkers(markers, polygon);
    const groups = new Map();
    for (const row of rows) groups.set(group(row), (groups.get(group(row)) || 0) + 1);
    return {hasMarkers: !!rows.length, totalMarkers: rows.length, markers: rows,
      groups: Array.from(groups, ([groupId,count]) => ({groupId,count}))};
  };

  function start(id, stage, estimate) {
    if (job) throw 'MAPBOX_DOWNLOAD_IN_PROGRESS';
    job = { id, stage, estimate, generation: generation(), mb: 0, percent: 0 };
    return job;
  }
  function fail(j, error) {
    const code = j.cancelled || j.generation !== generation() ? cancelled : reason(error);
    notify(j, code === cancelled || code === 'MAPBOX_OPERATION_CANCELLED' ? 'cancelled' : 'failed',
      j.percent, { error: code, message: code });
    throw code;
  }
  function release(j) { if (job === j) job = null; }

  for (const name of ['estimateOfflineRegionSize', 'estimateOfflineRegionSizeForRect']) {
    api[name] = async options => {
      const r = await base[name](options);
      if (!config || !Number.isFinite(r.estimatedBytes)) return r;
      // Conservative heuristic. A measured bytesPerTile can include all styles.
      const multiplier = options && options.bytesPerTile ? 1 : config.urls.length;
      const estimatedBytes = r.estimatedBytes * multiplier;
      return Object.assign({}, r, { estimatedBytes, estimatedMB: Math.round(estimatedBytes / 104857.6) / 10,
        styleCount: config.urls.length, estimateMultiplier: multiplier });
    };
  }

  for (const name of ['downloadOfflineRegion', 'downloadOfflineRegionForRect']) {
    api[name] = async (options = {}) => {
      if (!config) return base[name](options);
      if (offline) throw 'MAPBOX_OFFLINE_MAP_ACTIVE';
      const { markers, persist, estimatedTotalMB, ...native } = options;
      const id = options.regionId == null ? 'offline-' + Date.now() : String(options.regionId).trim();
      if (!id) throw 'MAPBOX_REGION_ID_REQUIRED';
      const styleUrl = options.styleUrl || config.defaultUrl;
      if (!config.urls.includes(styleUrl)) throw 'MAPBOX_STYLE_URL_NOT_ALLOWED';
      const j = start(id, 'map', estimatedTotalMB);
      j.withMarkers = markers !== undefined;
      try {
        notify(j, 'preparing', 0);
        check(j);
        notify(j, 'checking-styles', 2);
        if (preparing) {
          await Promise.race([preparation, new Promise(resolve => { j.stopWaiting = resolve; })]);
          j.stopWaiting = null;
          check(j);
        }
        const styleUrls = [styleUrl].concat(config.urls.filter(url => url !== styleUrl));
        check(j);
        const result = await base[name](Object.assign(native, { regionId: id, styleUrl, styleUrls }));
        check(j);
        j.mb = result.sizeBytes / 1048576;
        j.stage = 'markers';
        if (j.withMarkers) notify(j, 'markers', 85);
        // Pass a list (including []) or a promise-returning OutSystems adapter.
        const [prior] = await cache.read('snapshots', [id]);
        check(j);
        if (!j.withMarkers && !prior?.markers?.length) {
          await cache.save(id, new Map(), { polygon: result.polygon, markers: [], savedAt: Date.now() });
        } else {
          const supplied = typeof markers === 'function' ? await markers(result) : markers;
          check(j);
          const list = supplied === undefined ? (prior?.markers || []) : supplied;
          result.markerImages = await images(j, list, options.wifiOnly, result.polygon);
        }
        await finish(j, result, persist);
        return result;
      } catch (e) { fail(j, e); } finally { release(j); }
    };
  }

  async function finish(j, result, persist) {
    check(j);
    notify(j, 'verifying', 99);
    const status = await api.getOfflineRegionStatus({ regionId: j.id });
    check(j);
    if (!status.nativeResourcesReady) throw 'MAPBOX_OFFLINE_INCOMPLETE';
    if (persist) {
      j.stage = 'commit';
      await persist(result, status);
    }
    check(j);
    notify(j, 'completed', 100, { phasePercent: 100 });
  }

  async function images(j, list, wifiOnly, polygon) {
    if (!polygon?.coordinates?.length) throw 'MAPBOX_OFFLINE_GEOMETRY_MISSING';
    list = selectMarkers(list, polygon);
    if (list.length > 10000) throw 'MAPBOX_TOO_MANY_MARKERS';
    const urls = Array.from(new Set(list.filter(m => m.IsPublic !== false && !m.ImageBinary)
      .map(m => (m.ImageUrl || '').trim()).filter(url => url && !url.startsWith('data:'))));
    const saved = await cache.read('images', urls);
    const entries = new Map();
    const stats = { regionId: j.id, hasMarkers: !!list.length, totalMarkers: list.length,
      totalUniqueImages: urls.length, downloadedImages: 0, reusedImages: 0, failedImages: 0, sizeBytes: 0 };
    for (let i = 0; i < urls.length; i++) {
      check(j);
      let png = saved[i] && saved[i].png;
      if (png) stats.reusedImages++;
      else {
        const response = await call('offlineMarkerThumbnail', [{ url: urls[i], wifiOnly: !!wifiOnly }]);
        check(j);
        png = response.png || response;
        if (typeof png !== 'string' || !png) throw 'MAPBOX_MARKER_IMAGE_FAILED';
        stats.downloadedImages++;
      }
      entries.set(urls[i], png);
      stats.sizeBytes += Math.floor(png.replace(/=+$/, '').length * 3 / 4);
      const fraction = (i + 1) / urls.length;
      notify(j, 'marker-images', 90 + 8 * fraction, Object.assign({}, stats,
        { phasePercent: Math.round(fraction * 100), completedMB: j.mb + stats.sizeBytes / 1048576 }));
    }
    check(j);
    // Keep only rendering fields. Server records can contain unrelated private data.
    const fields = ['Id','Latitude','Longitude','CategoryId','GroupId','IsPublic','IsFind',
      'PinColor','PinStyle','IsOnline','ImageUrl','ImageBinary','ImageMimeType'];
    const pins = list.map(row => {
      const pin = {};
      for (const key of fields) if (row[key] != null) pin[key] = row[key];
      return pin;
    });
    await cache.save(j.id, entries, {polygon, markers:pins, savedAt:Date.now()});
    j.mb += stats.sizeBytes / 1048576;
    return Object.assign(stats, { imagesReady: true });
  }

  api.downloadOfflineMarkerImages = async (options = {}) => {
    if (!options.regionId) throw 'MAPBOX_REGION_ID_REQUIRED';
    const j = start(options.regionId, 'markers');
    try {
      const listing = await base.getOfflineRegionIds();
      check(j);
      if (!listing.regions.some(r => r.regionId === j.id && r.complete && r.markedComplete))
        throw 'MAPBOX_REGION_NOT_DOWNLOADED';
      const [snapshot] = await cache.read('snapshots', [j.id]);
      check(j);
      const result = await images(j, options.markers, options.wifiOnly, snapshot?.polygon);
      await finish(j, result, options.persist);
      return result;
    } catch (e) { fail(j, e); } finally { release(j); }
  };

  api.getOfflineRegionStatus = async ({ regionId } = {}) => {
    if (!regionId) throw 'MAPBOX_REGION_ID_REQUIRED';
    const list = await base.getOfflineRegionIds();
    const region = list.regions.find(r => r.regionId === regionId);
    const urls = region && region.styleUrls || [];
    const required = config ? config.urls : urls;
    const checks = await Promise.all(required.filter(url => urls.includes(url)).map(async url => {
      const value = await call('offlineStyleReady', [{ url }]);
      return value === 1 || value.ready === true;
    }));
    const availableStyles = checks.filter(Boolean).length;
    const tilesReady = !!(region && region.complete && region.markedComplete);
    const stylesReady = required.length > 0 && required.length === availableStyles;
    const [refs] = await cache.read('regions', [regionId]);
    const [snapshot] = await cache.read('snapshots', [regionId]);
    const thumbnails = await cache.read('images', refs || []);
    const markerImagesReady = !!refs && thumbnails.every(v => v && v.png && v.owners.includes(regionId));
    return { regionId, exists: !!region, tilesReady, stylesReady, availableStyles,
      totalStyles: required.length, markerImagesReady, markerManifestPresent: !!refs,
      markerCount: snapshot?.markers.length || 0, coverageReady: !!snapshot?.polygon,
      nativeResourcesReady: tilesReady && stylesReady && markerImagesReady && !!snapshot?.polygon, sizeBytes: region ? region.sizeBytes : 0 };
  };

  api.cancelOfflineDownload = async () => {
    const active = job;
    if (active && active.stage === 'commit') return { cancelled: false };
    if (active) {
      active.cancelled = true;
      if (active.stopWaiting) active.stopWaiting();
      cancelThumbnail();
    }
    const result = await base.cancelOfflineDownload();
    return active ? { cancelled: true } : result;
  };
  api.deleteOfflineRegion = async options => {
    if (job) throw 'MAPBOX_DOWNLOAD_IN_PROGRESS';
    const id = options && typeof options.regionId === 'string' ? options.regionId.trim() : '';
    if (!id) throw 'MAPBOX_REGION_ID_REQUIRED';
    const deletion = start(id, 'commit');
    try {
      const result = await base.deleteOfflineRegion(Object.assign({}, options, {regionId: id}));
      await cache.save(id, null);
      return result;
    } finally { release(deletion); }
  };

  function reset() {
    records.clear(); hidden.clear(); layers.clear(); offline = false;
  }
  for (const name of ['initialize', 'initializeOffline', 'close']) {
    api[name] = function (options) {
      reset();
      const pending = base[name](options);
      const session = generation();
      offline = name === 'initializeOffline';
      return pending.catch(error => {
        if (session === generation()) offline = false;
        throw error;
      });
    };
  }
  // Open only committed coverage, including overlaps. The selected ID determines the camera.
  let openRequest = 0;
  const openOffline = api.initializeOffline;
  api.initializeOffline = async (options = {}) => {
    if (!config) throw 'MAPBOX_OFFLINE_STYLES_REQUIRED';
    if (job) throw 'MAPBOX_DOWNLOAD_IN_PROGRESS';
    if (!options || typeof options.regionId !== 'string' || !options.regionId.trim()) throw 'MAPBOX_REGION_ID_REQUIRED';
    options = Object.assign({}, options, {regionId:options.regionId.trim()});
    const request = ++openRequest;
    const before = generation();
    const {regions} = await base.getOfflineRegionIds();
    const ids = regions.filter(r => r.complete && r.markedComplete &&
      config.urls.every(url => r.styleUrls?.includes(url))).map(r => r.regionId);
    const snapshots = await cache.read('snapshots', ids);
    if (before !== generation() || request !== openRequest) throw cancelled;
    if (!snapshots[ids.indexOf(options.regionId)]?.polygon) throw 'MAPBOX_OFFLINE_GEOMETRY_MISSING';
    const available = snapshots.filter(s => s?.polygon).sort((a,b) => a.savedAt-b.savedAt);
    const union = new Map();
    for (const snapshot of available) for (const m of snapshot.markers) union.set(m.Id, m);
    if (union.size > 10000) throw 'MAPBOX_TOO_MANY_MARKERS';
    if (options.zoom == null && options.latitude == null && options.longitude == null && options.fitMode !== 'contain') {
      const fit = coverageFit(snapshots[ids.indexOf(options.regionId)].polygon);
      if (fit) Object.assign(options, {latitude:fit.latitude, longitude:fit.longitude, offlineFitEdges:fit.edges});
    }
    const opening = openOffline(Object.assign({}, options, {offlineCoverage:available.map(s => s.polygon)}));
    const session = generation();
    const result = await opening;
    if (session !== generation() || request !== openRequest) throw cancelled;
    try {
      if (union.size) await api.loadMarkers(Array.from(union.values()));
      return result;
    } catch (error) {
      if (session === generation()) await api.close();
      throw error;
    }
  };
  function group(m) { return String(m.CategoryId ?? m.GroupId ?? ''); }
  async function render(list, options) {
    const session = generation();
    if (offline) {
      const urls = Array.from(new Set(list.filter(m => m.IsPublic !== false && !m.ImageBinary && m.ImageUrl)
        .map(m => m.ImageUrl.trim()).filter(url => !url.startsWith('data:'))));
      const data = await cache.read('images', urls);
      if (session !== generation()) throw cancelled;
      const byUrl = new Map(urls.map((url, i) => [url, data[i]]));
      list = list.map(m => {
        if (!m.ImageUrl || m.ImageBinary || m.ImageUrl.startsWith('data:')) return m;
        const cached = byUrl.get(m.ImageUrl.trim());
        if (cached && m.IsFind && m.IsPublic !== false) {
          // Find pins use URL sources. The MIME field enables size-aware bridge batching.
          return Object.assign({}, m, { ImageUrl: 'data:image/png;base64,' + cached.png, ImageMimeType: 'image/png' });
        }
        return Object.assign({}, m, { ImageUrl: '' }, cached && m.IsPublic !== false ?
          { ImageBinary: cached.png, ImageMimeType: 'image/png' } : {});
      });
    }
    return base.loadMarkers(list, options);
  }
  api.loadMarkers = async (list = [], options = {}) => {
    if (!Array.isArray(list) || list.some(m => !m || typeof m !== 'object')) throw 'MAPBOX_INVALID_MARKERS';
    const session = generation();
    const rows = list.map((m, i) => Object.assign({}, m, { Id: String(m.Id ?? i) }));
    if (rows.length > 10000) throw 'MAPBOX_TOO_MANY_MARKERS';
    await render(rows.filter(m => !hidden.has(group(m))), options);
    if (session !== generation()) throw cancelled;
    if (options.replace !== false) records.clear();
    rows.forEach(m => records.set(m.Id, m));
  };
  api.clearMarkers = () => { records.clear(); return base.clearMarkers(); };
  api.removeMarker = (id, ...args) => { records.delete(String(id)); return base.removeMarker(id, ...args); };
  api.setMarkerGroupVisibility = async ({ groupId, visible = true } = {}) => {
    if (groupId == null || String(groupId) === '') throw 'MAPBOX_GROUP_ID_REQUIRED';
    const session = generation();
    const id = String(groupId);
    const rows = Array.from(records.values()).filter(m => group(m) === id);
    if (visible) await render(rows, { replace: false });
    else if (!hidden.has(id)) {
      const ids = rows.map(m => m.Id);
      forget(ids);
      if (ids.length) await call('hideOfflineMarkers', [{ ids }]);
    }
    if (session !== generation()) throw cancelled;
    if (visible) hidden.delete(id); else hidden.add(id);
    return { groupId: id, visible, updatedCount: rows.length };
  };
  for (const name of ['setLayerVisibility', 'setLayerGroupVisibility']) {
    api[name] = async options => {
      const session = generation();
      const result = await base[name](options);
      if (session !== generation()) throw cancelled;
      const key = name + ':' + (options.layerId || options.groupId);
      layers.delete(key);
      layers.set(key, [name, Object.assign({}, options)]);
      return result;
    };
  }
  api.setMapStyle = async options => {
    if (offline && config && !config.urls.includes(options.styleUrl)) throw 'MAPBOX_STYLE_URL_NOT_ALLOWED';
    const session = generation();
    const result = await base.setMapStyle(options);
    if (generation() !== session) throw cancelled;
    if (records.size) await render(Array.from(records.values()).filter(m => !hidden.has(group(m))), { replace: false });
    for (const [name, opts] of layers.values()) {
      if (generation() !== session) throw cancelled;
      try {
        await base[name](opts);
      } catch (error) {
        // A layer may exist in only one style. Retain its preference for the return trip.
        if (error === 'MAPBOX_LAYER_NOT_FOUND') continue;
        if (name === 'setLayerGroupVisibility' && error === 'MAPBOX_GROUP_PARTIAL_FAILURE') {
          const group = await base.getLayersByGroup({groupId:opts.groupId});
          if (group.totalLayers === 0) continue;
        }
        throw error;
      }
    }
    return result;
  };

  return async function configure(options = {}) {
    if (job) throw 'MAPBOX_DOWNLOAD_IN_PROGRESS';
    const styles = options.styles;
    if (!Array.isArray(styles) || styles.length !== 3 ||
        styles.some(s => !s || !s.id || !/^mapbox:\/\/styles\/[\w-]+\/[\w-]+$/.test(s.url)) ||
        new Set(styles.map(s => s.id)).size !== 3) throw 'MAPBOX_INVALID_OFFLINE_STYLES';
    const urls = styles.map(s => s.url);
    const defaultUrl = options.defaultStyleUrl || urls[0];
    if (new Set(urls).size !== 3 || !urls.includes(defaultUrl)) throw 'MAPBOX_INVALID_OFFLINE_STYLES';
    const key = JSON.stringify(styles.map(({id,url}) => [id,url]));
    if (preparing && config.key !== key) throw 'MAPBOX_DOWNLOAD_IN_PROGRESS';
    config = { urls, defaultUrl, key };
    if (!preparing) {
      preparing = true;
      preparation = prepare(styles.map(({id,url}) => ({id,url}))).finally(() => { preparing = false; });
    }
    if (options.waitForReady === true) {
      const report = await preparation;
      return { ...report, styleCount: urls.length, defaultStyleUrl: defaultUrl, preparing: false };
    }
    return { styleCount: urls.length, defaultStyleUrl: defaultUrl, preparing: true };
  };
};
