var nativeExec = require('cordova/exec');
var callbacks = new Set();
var lifecycleGeneration = 0;
var locationSession = null;
var hasInitialMinZoom = false;
// Every failure reaches the app as one error code string, such as 'MAPBOX_TOKEN_MISSING'.
// No message text is ever passed on.
var CANCELLATION_CODES = {
  MAPBOX_OPERATION_CANCELLED: true,
  MAPBOX_LOCATION_REQUEST_CANCELLED: true,
  MAPBOX_LOCATION_REQUEST_SUPERSEDED: true,
  MAPBOX_DOWNLOAD_CANCELLED: true
};
function isCancellationError(error) {
  return typeof error === 'string' && CANCELLATION_CODES[error] === true;
}
function cancellationError() {
  return 'MAPBOX_OPERATION_CANCELLED';
}
// Turns anything that is not already an error code (an exception, Cordova's own status
// text) into a code, so the app never receives message text.
function errorCode(value) {
  if (typeof value === 'string' && /^MAPBOX_[A-Z0-9_]+$/.test(value)) return value;
  if (value === 'Invalid action') return 'MAPBOX_INVALID_ACTION';
  return 'MAPBOX_INTERNAL_ERROR';
}
function exec(success, error, service, action, args) {
  callbacks.forEach(function (previous) {
    if (previous.stream && previous.action === action) {
      previous.active = false; callbacks.delete(previous);
    }
  });
  var record = { action: action, error: error, active: true, stream: action.indexOf('register') === 0 };
  callbacks.add(record);
  function finish(handler, value) {
    if (!record.active) return;
    if (!record.stream) { record.active = false; callbacks.delete(record); }
    if (handler) handler(value);
  }
  try {
    nativeExec(function (value) { finish(success, value); }, function (value) {
      record.stream = false; finish(error, errorCode(value));
    }, service, action, args);
  } catch (e) { record.stream = false; finish(error, errorCode(e)); }
}
function cancelCallbacks() {
  locationSession = null;
  hasInitialMinZoom = false;
  var old = Array.from(callbacks);
  old.forEach(function (record) {
    if (record.action === 'close' || record.action === 'prepareOfflineStyle') return;
    callbacks.delete(record);
    record.active = false;
    if (!record.stream && record.error) {
      try { record.error(cancellationError()); }
      catch (e) { if (typeof console !== 'undefined') console.warn('Mapbox cancellation callback failed.', e); }
    }
  });
}
function observeNativeClose(generation) {
  nativeExec(function () {
    if (generation !== lifecycleGeneration) return;
    lifecycleGeneration++;
    stopTouchRegions();
    cancelCallbacks();
  }, function () {}, SERVICE, 'registerCloseCallback', []);
}

var SERVICE = 'MapboxPlugin';

// Share one native accuracy stream between the GPS block and automatic centering.
function locationState() {
  if (!locationSession) locationSession = { revision: 0 };
  return locationSession;
}

function startAccuracy(state) {
  if (!state.available || state.streaming || (!state.block && !state.automatic)) return;
  var revision = state.revision;
  state.streaming = true;
  exec(function (data) {
    if (state !== locationSession || revision !== state.revision) return;
    state.hasReading = true;
    if (state.automatic) state.automatic(data);
    if (state.block) state.block(data);
  }, function (code) {
    if (state !== locationSession || revision !== state.revision) return;
    state.streaming = false;
    if (state.automaticError) state.automaticError(code);
    if (state.blockError) state.blockError(code);
  }, SERVICE, 'registerLocationAccuracyCallback', []);
}

function observeLocation(state) {
  if (state.listening) return;
  state.listening = true;
  exec(function (event) {
    if (state !== locationSession || state.available === event.available) return;
    state.available = event.available;
    state.revision++;
    state.streaming = false;
    state.hasReading = false;
    state.automatic = state.automaticError = null;
    if (state.center) state.center(event);
    if (state !== locationSession) return;
    if (state.available) startAccuracy(state);
    else if (state.block) state.block({ accuracy: -1, gpsStatus: 'unavailable' });
  }, function (code) {
    if (state !== locationSession) return;
    state.listening = false;
    state.available = undefined;
    if (state.centerError) state.centerError(code);
    if (state.blockError) state.blockError(code);
  }, SERVICE, 'registerLocationAvailabilityCallback', []);
}
var touchRegions = null;
var touchGeneration = 0;

function validateCameraZoomBounds(options) {
  ['minZoom', 'maxZoom'].forEach(function (key) {
    var value = options[key];
    if (value != null && (typeof value !== 'number' || !isFinite(value) || value < 0 || value > 25.5)) {
      throw 'MAPBOX_INVALID_ZOOM';
    }
  });
  if (options.minZoom != null && options.maxZoom != null && options.minZoom > options.maxZoom) {
    throw 'MAPBOX_INVALID_ZOOM_RANGE';
  }
}

function stopTouchRegions() {
  touchGeneration++;
  var previous = touchRegions;
  touchRegions = null;
  if (previous) cleanup(function () { previous.stop(); });
  stopLegacyTouchBridge();
}

function cleanup(work) {
  try { work(); } catch (e) {
    if (typeof console !== 'undefined') console.warn('Mapbox cleanup failed.', e);
  }
}

function stopLegacyTouchBridge() {
  if (typeof window === 'undefined') return;
  var win = window;
  var bridge = win.__mapboxTouchBridge;
  var handlers = win.__mapboxTouchHandlers;
  // Snapshot before stop(): older implementations clear their own globals.
  var observers = [win.__mapboxTouchObserver, win.__mapboxResizeObserver];
  var frame = bridge && bridge.frame;
  var retry = bridge && bridge.retry;
  if (bridge) {
    if (typeof bridge.stop === 'function') cleanup(function () { bridge.stop(); });
    cleanup(function () { bridge.stopped = true; });
    if (frame != null) cleanup(function () { win.cancelAnimationFrame(frame); });
    if (retry != null) cleanup(function () { win.clearTimeout(retry); });
  }
  observers.forEach(function (observer) {
    if (observer && typeof observer.disconnect === 'function') cleanup(function () { observer.disconnect(); });
  });
  function remove(target, names, handler, capture) {
    if (!target || typeof handler !== 'function') return;
    names.forEach(function (name) {
      cleanup(function () { target.removeEventListener(name, handler, capture); });
    });
  }
  if (handlers) {
    remove(win, ['resize'], handlers.schedule, false);
    remove(win, ['scroll'], handlers.schedule, true);
    remove(win.document, ['transitionrun', 'transitionend', 'transitioncancel',
      'animationstart', 'animationend', 'animationcancel', 'load'], handlers.schedule, true);
    remove(win, ['pagehide'], handlers.pagehide, false);
  }
  ['__mapboxTouchBridge', '__mapboxTouchHandlers', '__mapboxTouchObserver', '__mapboxResizeObserver'].forEach(function (key) {
    cleanup(function () { win[key] = null; });
  });
}

// Android, iOS and JS must agree on the unit: measure UTF-8 bytes, not UTF-16 units.
function utf8Length(text) {
  if (typeof TextEncoder !== 'undefined') return new TextEncoder().encode(text).length;
  return unescape(encodeURIComponent(text)).length;
}

// Offline detail levels map to the highest zoom downloaded. Shared by both platforms.
var OFFLINE_DETAIL_MAX_ZOOM = Object.freeze({ low: 13, medium: 15, high: 16 });
var OFFLINE_AREA_ACTIONS = {
  downloadOfflineRegion: true,
  downloadOfflineRegionForRect: true,
  estimateOfflineRegionSize: true,
  estimateOfflineRegionSizeForRect: true
};

// Returns a copy with maxZoom set from `detail`; the caller's object is not modified.
function applyOfflineDetail(options) {
  if (options.detail == null) return options;
  if (!Object.prototype.hasOwnProperty.call(OFFLINE_DETAIL_MAX_ZOOM, options.detail)) {
    throw 'MAPBOX_INVALID_OFFLINE_DETAIL';
  }
  if (options.maxZoom != null) throw 'MAPBOX_DETAIL_AND_MAXZOOM_CONFLICT';
  var copy = {};
  Object.keys(options).forEach(function (key) { copy[key] = options[key]; });
  copy.maxZoom = OFFLINE_DETAIL_MAX_ZOOM[options.detail];
  return copy;
}

function call(action, args) {
  return new Promise(function (resolve, reject) {
    try {
      if (OFFLINE_AREA_ACTIONS[action] && args && args[0]) {
        args = [applyOfflineDetail(args[0])].concat(args.slice(1));
      }
      var json = JSON.stringify(args || []);
      if (utf8Length(json) > 4 * 1024 * 1024) throw 'MAPBOX_INPUT_TOO_LARGE';
      var options = (args || [])[0] || {};
      if (OFFLINE_AREA_ACTIONS[action]) {
        var minZoom = options.minZoom === undefined ? 10 : Number(options.minZoom);
        var maxZoom = options.maxZoom === undefined ? 16 : Number(options.maxZoom);
        if (!isFinite(minZoom) || !isFinite(maxZoom) || minZoom < 2 || maxZoom > 18 || minZoom > maxZoom) {
          throw 'MAPBOX_INVALID_OFFLINE_ZOOM';
        }
      }
    } catch (error) {
      reject(errorCode(error));
      return;
    }
    exec(resolve, reject, SERVICE, action, args || []);
  });
}

// Loaded on first use, like AndroidTouchRegions, so module load order never matters.
function markerImages() { return require('./MarkerImageSource'); }

// Checked here, without loading the module, so URL-only and Find markers keep the exact
// original call path. Keys: addMarker uses imageBinary/imageMimeType, loadMarkers the
// capitalized ImageBinary/ImageMimeType.
function hasBinaryFields(markers, binaryKey, mimeKey) {
  for (var i = 0; i < markers.length; i++) {
    var marker = markers[i];
    if (marker && typeof marker === 'object' &&
        (Object.prototype.hasOwnProperty.call(marker, binaryKey) ||
         Object.prototype.hasOwnProperty.call(marker, mimeKey))) return true;
  }
  return false;
}
// Native rejects calls above 4 MiB; keep headroom for the options wrapper.
var MARKER_BATCH_BUDGET = 4 * 1024 * 1024 - 64 * 1024;

function markerLabel(id, index) {
  if (id !== undefined && id !== null && id !== '') return '"' + String(id).slice(0, 64) + '"';
  return index === null ? '(no id)' : 'at index ' + index;
}

// Markers whose binary image is still being converted, mapped to the loadMarkers request
// that owns them. A later change to the same marker (remove, add, replace or clear) drops
// the entry, so a late image never re-adds or overwrites a marker the screen changed.
var pendingMarkerImages = {};
var markerImageRequests = 0;
// Converted images are sent in small groups: at most every FLUSH_MS, or FLUSH_COUNT at once.
var MARKER_IMAGE_FLUSH_MS = 250;
var MARKER_IMAGE_FLUSH_COUNT = 10;

function forgetPendingMarkerImages(ids) {
  if (!ids) { pendingMarkerImages = {}; return; }
  ids.forEach(function (id) {
    if (id !== undefined && id !== null) delete pendingMarkerImages[String(id)];
  });
}

function now() { return Date.now ? Date.now() : new Date().getTime(); }

// Sends a marker list as one or more loadMarkers calls under the bridge limit. The first
// call honours base.replace; later ones append.
function sendMarkerBatches(base, markers, lifecycle) {
  var batches = splitMarkerBatches(markers, base);
  var chain = Promise.resolve();
  batches.forEach(function (batch, number) {
    chain = chain.then(function () {
      if (lifecycle !== lifecycleGeneration) throw cancellationError();
      var request = Object.assign({}, base);
      if (number > 0) request.replace = false;
      request.markers = batch.items.map(function (entry) { return entry.marker; });
      return call('loadMarkers', [request]);
    });
  });
  return chain.then(function () { return undefined; });
}

// Waypoint binaries become data URIs. Every binary is validated before any native change;
// an invalid binary rejects the whole call, like an invalid imageUrl. The markers are then
// drawn at once (plain pins), and photos are converted one at a time and filled in as
// they finish, so a list with many photos neither blocks the map nor fills memory.
// The returned Promise resolves when every photo has been applied.
function loadMarkersWithImages(options) {
  var lifecycle = lifecycleGeneration;
  var token = ++markerImageRequests;
  var images = markerImages();
  var keys = images.LOAD_KEYS;
  var staged;
  try {
    staged = options.markers.map(function (marker, index) {
      var entry = images.stage(window, marker, keys, markerLabel(marker && marker.Id, index));
      // Photos are applied later by Id; give Id-less markers their list index, which is
      // also native's default.
      if (entry.image && (entry.marker.Id === undefined || entry.marker.Id === null)) {
        entry.marker.Id = String(index);
      }
      entry.index = index;
      return entry;
    });
  } catch (error) {
    return Promise.reject(errorCode(error));
  }

  var base = {};
  Object.keys(options).forEach(function (key) { if (key !== 'markers') base[key] = options[key]; });
  var work = staged.filter(function (entry) { return entry.image; });
  var multiple = splitMarkerBatches(staged.map(function (entry) { return entry.marker; }), base).length > 1;
  var first = staged.map(function (entry) {
    var marker = entry.marker;
    // Several calls: missing Ids keep their whole-list index, matching the single-call default.
    if (multiple && marker && typeof marker === 'object' && (marker.Id === undefined || marker.Id === null)) {
      marker = Object.assign({}, marker, { Id: String(entry.index) });
    }
    return marker;
  });
  work.forEach(function (entry) { pendingMarkerImages[String(entry.marker.Id)] = token; });

  return sendMarkerBatches(base, first, lifecycle).then(function () {
    return applyMarkerImages(work, base, keys, token, lifecycle);
  });
}

function applyMarkerImages(work, base, keys, token, lifecycle) {
  var images = markerImages();
  var cache = {};
  var ready = [];
  var lastFlush = now();
  var sending = Promise.resolve();
  var failure = null;

  function current(entry) {
    return pendingMarkerImages[String(entry.marker.Id)] === token;
  }
  function flush() {
    var group = ready;
    ready = [];
    lastFlush = now();
    if (!group.length) return;
    sending = sending.then(function () {
      if (lifecycle !== lifecycleGeneration) throw cancellationError();
      // Checked when sending: the screen may have changed these markers meanwhile.
      var live = group.filter(current);
      if (!live.length) return undefined;
      live.forEach(function (entry) { delete pendingMarkerImages[String(entry.marker.Id)]; });
      return sendMarkerBatches(Object.assign({}, base, { replace: false }),
        live.map(function (entry) { return entry.marker; }), lifecycle);
    }).catch(function (error) { failure = failure || error; });
  }

  var chain = Promise.resolve();
  work.forEach(function (entry) {
    chain = chain.then(function () {
      if (lifecycle !== lifecycleGeneration || failure) return undefined;
      if (!current(entry)) return undefined; // removed or replaced meanwhile: skip the decode
      return images.convert(window, entry.image, cache).then(function (data) {
        if (lifecycle !== lifecycleGeneration || !current(entry)) return;
        var label = markerLabel(entry.marker.Id, entry.index);
        var hadUrl = entry.url !== undefined && entry.url !== null && entry.url !== '';
        // A new object: the one already sent for the first drawing is left unchanged.
        var update = { marker: Object.assign({}, entry.marker), url: entry.url };
        images.finish(window, update, data, keys, label);
        // No photo and no URL: the plain pin already drawn is the final result.
        if (!data && !hadUrl) {
          delete pendingMarkerImages[String(entry.marker.Id)];
          return;
        }
        ready.push(update);
        if (ready.length >= MARKER_IMAGE_FLUSH_COUNT || now() - lastFlush >= MARKER_IMAGE_FLUSH_MS) flush();
      });
    });
  });

  return chain.then(function () {
    flush();
    return sending;
  }).then(function () {
    if (lifecycle !== lifecycleGeneration) throw cancellationError();
    if (failure) throw failure;
    return undefined;
  });
}

function splitMarkerBatches(markers, base) {
  var overhead = markerImages().nativeJsonSize(Object.assign({}, base, { replace: false, markers: [] }));
  var batches = [];
  var current = { items: [], size: overhead };
  markers.forEach(function (marker, index) {
    var size = markerImages().nativeJsonSize(marker === undefined ? null : marker) + 1;
    if (current.items.length && current.size + size > MARKER_BATCH_BUDGET) {
      batches.push(current);
      current = { items: [], size: overhead };
    }
    current.items.push({ marker: marker, index: index });
    current.size += size;
  });
  batches.push(current);
  return batches;
}

// The HTML header stays outside the native map. Floating controls and the
// bottom sheet stay over it. Explicit inline rectangles always take priority.
function offlineViewport(options) {
  var result = Object.assign({}, options, { behindWebView: true });
  if (options.inline !== undefined || typeof window === 'undefined' ||
      !window.document || typeof window.document.querySelectorAll !== 'function') return result;
  var width = window.innerWidth, height = window.innerHeight;
  if (!(width > 0 && height > 0)) return result;
  var selectors = ['[data-mapbox-header]', '.header', 'header', '[data-mapbox-map]', '.map-area'];
  for (var selector of selectors) {
    var elements = window.document.querySelectorAll(selector);
    for (var i = elements.length - 1; i >= 0; i--) {
      var rect = elements[i].getBoundingClientRect();
      if (!(rect.width > 0 && rect.height > 0 && rect.right > 0 && rect.left < width &&
            rect.bottom > 0 && rect.top < height)) continue;
      var top = selector === '.map-area' || selector === '[data-mapbox-map]' ? rect.top : rect.bottom;
      if (top < 0 || top >= height) continue;
      var scale = window.devicePixelRatio || 1;
      var y = Math.round(top * scale);
      return Object.assign(result, { inline: true, x: 0, y: y, width: Math.round(width * scale),
        height: Math.max(1, Math.round(height * scale) - y) });
    }
  }
  return result;
}

// Shared start-up for initialize and initializeOffline.
function startMap(action, options) {
  options = options || {};
  // Validate before serialization (which turns NaN/Infinity into null) or changing touch routing.
  try {
    validateCameraZoomBounds(options);
  } catch (error) {
    return Promise.reject(errorCode(error));
  }
  // Work on a copy so the caller's options object is never changed.
  options = Object.assign({}, options);
  delete options.token;
  stopTouchRegions();
  cancelCallbacks();
  hasInitialMinZoom = options.minZoom != null;
  var lifecycle = ++lifecycleGeneration;
  var generation = touchGeneration;
  var automatic = typeof window !== 'undefined' && window.cordova &&
    (window.cordova.platformId === 'android' || window.cordova.platformId === 'ios') &&
    options.behindWebView === true;
  var controlsOnly = options.autoTouchRouting === false;
  return call(action, [options]).then(function (result) {
    if (lifecycle !== lifecycleGeneration) throw cancellationError();
    if (typeof window !== 'undefined' && window.cordova &&
        /^(android|ios)$/.test(window.cordova.platformId)) observeNativeClose(lifecycle);
    if (!automatic || generation !== touchGeneration) return result;
    var start = require('./AndroidTouchRegions');
    touchRegions = start(window, function (rects) { return call('setTouchableRects', [rects]); },
      { controlsOnly: controlsOnly });
    return touchRegions.ready.then(function () {
      if (lifecycle !== lifecycleGeneration) throw cancellationError();
      return result;
    });
  });
}

// A badge marker: 1 to 12 characters of text (one line break allowed) and optional colours.
function isBadge(badge) {
  if (!badge || typeof badge !== 'object' || Array.isArray(badge)) return false;
  if (typeof badge.text !== 'string') return false;
  var text = badge.text.trim();
  if (!text || text.length > 12 || /\r/.test(text) || text.split('\n').length > 2) return false;
  return ['backgroundColor', 'textColor', 'borderColor'].every(function (key) {
    return badge[key] == null || isColor(badge[key]);
  });
}

function isColor(color) {
  return typeof color === 'string' && /^#?([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$/.test(color.trim());
}

// 2 to 8 colours, each "#RRGGBB" or "#RRGGBBAA" (the "#" is optional), like lineColor.
function isGradientColors(value) {
  return Array.isArray(value) && value.length >= 2 && value.length <= 8 &&
    value.every(isColor);
}

var api = {
  // Cancellation settles the old request; it does not mean the next map failed.
  isCancellationError: isCancellationError,
  diagnostic: function () {
    var result = {
      cordova: !!window.cordova,
      service: SERVICE,
      pluginObject: !!window.MapboxPlugin,
      plugins: []
    };

    try {
      var pluginList = cordova.require('cordova/plugin_list');
      result.plugins = pluginList.map(function (plugin) {
        return {
          id: plugin.id,
          pluginId: plugin.pluginId,
          clobbers: plugin.clobbers || []
        };
      });
    } catch (e) {
      result.pluginListError = e && e.message ? e.message : String(e);
    }

    return result;
  },

  initialize: function (options) {
    return startMap('initialize', options);
  },

  // Opens only a region already downloaded on this device (see README).
  initializeOffline: function (options) {
    if (!options || typeof options.regionId !== 'string' || !options.regionId.trim()) {
      return Promise.reject('MAPBOX_REGION_ID_REQUIRED');
    }
    return startMap('initializeOffline', offlineViewport(options));
  },

  ping: function () {
    return call('ping', []);
  },

  getMapboxVersion: function (success, error) {
    exec(success, error, SERVICE, 'getMapboxVersion', []);
  },

  setCamera: function (options) {
    return call('setCamera', [options || {}]);
  },

  resetMapBearing: function () {
    return call('resetMapBearing', []);
  },

  flyTo: function (options) {
    return call('flyTo', [options || {}]);
  },

  setViewport: function (options) {
    return call('setViewport', [options || {}]);
  },

  resizeMap: function (options) {
    return call('resizeMap', [options || {}]);
  },

  setTouchableRects: function (rects) {
    // An explicit caller takes ownership until the next initialize.
    stopTouchRegions();
    return call('setTouchableRects', [rects || []]);
  },

  // Call once after initialization. Native observers emit the current state and changes.
  autoCenterWhenAvailable: function (options, onError) {
    var session = lifecycleGeneration;
    var stream = locationState();
    if (stream.center) return;
    var moveOptions = Object.assign({}, options);
    var onAccuracy = moveOptions.onAccuracyChanged;
    delete moveOptions.onAccuracyChanged;
    var preserveCamera = moveOptions.preserveCameraWhenUnavailable === true || hasInitialMinZoom;
    delete moveOptions.preserveCameraWhenUnavailable;
    moveOptions.automatic = true;
    var available;
    var change = 0;
    function report(code) {
      if (session === lifecycleGeneration && onError && !isCancellationError(code)) onError(code);
    }
    stream.center = function (state) {
      if (session !== lifecycleGeneration || available === state.available) return;
      available = state.available;
      var current = ++change;
      var receivedAccuracy = false;
      var listenerFailed = false;
      function active() {
        return current === change && session === lifecycleGeneration;
      }
      function usable(data) {
        return data && Number.isFinite(data.accuracy) && data.accuracy >= 0 &&
          data.gpsStatus !== 'lost' && data.gpsStatus !== 'waiting';
      }
      function listen() {
        stream.automatic = function (data) {
          if (!active()) return;
          if (usable(data)) receivedAccuracy = true;
          onAccuracy(data);
        };
        stream.automaticError = function (code) {
          if (!active()) return;
          listenerFailed = true;
          if (!/^MAPBOX_LOCATION_/.test(code)) report(code);
        };
        startAccuracy(stream);
      }
      function showOverview() {
        if (preserveCamera) return;
        api.setCamera({ zoom: 5 }).catch(function (code) {
          if (active()) report(code);
        });
      }
      if (!available) {
        showOverview();
        if (typeof onAccuracy === 'function') onAccuracy(null);
        return;
      }
      if (typeof onAccuracy === 'function') listen();
      api.enableUserLocation().then(function () {
        if (active()) {
          return api.moveToCurrentLocation(moveOptions);
        }
      }).then(function (fix) {
        if (!active()) return;
        if (stream.block && !stream.hasReading && usable(fix)) stream.block(fix);
        if (stream.block && !stream.streaming) startAccuracy(stream);
        if (typeof onAccuracy !== 'function') return;
        // The first fix can arrive before the accuracy stream is ready after GPS resumes.
        if (!receivedAccuracy && usable(fix)) onAccuracy(fix);
        if (listenerFailed) listen();
      }).catch(function (code) {
        if (!active() || isCancellationError(code)) return;
        if (!stream.streaming) startAccuracy(stream);
        if (/^MAPBOX_LOCATION_/.test(code)) {
          if (!receivedAccuracy) showOverview();
        } else report(code);
      });
    };
    stream.centerError = function (code) {
      stream.center = null;
      report(code);
    };
    if (stream.available !== undefined) stream.center(stream);
    observeLocation(stream);
  },

  enableUserLocation: function () {
    return call('enableUserLocation', []);
  },

  setDeviceHeadingEnabled: function (options) {
    return call('setDeviceHeadingEnabled', [options || {}]);
  },

  setHeadingFollowMode: function (options) {
    return call('setHeadingFollowMode', [options || {}]);
  },

  setUserTrackingEnabled: function (options) {
    return call('setUserTrackingEnabled', [options || {}]);
  },

  moveToCurrentLocation: function (options) {
    return call('moveToCurrentLocation', [options || {}]);
  },

  downloadOfflineRegion: function (options) {
    return call('downloadOfflineRegion', [options || {}]);
  },

  downloadOfflineRegionForRect: function (options) {
    return call('downloadOfflineRegionForRect', [options || {}]);
  },

  estimateOfflineRegionSize: function (options) {
    return call('estimateOfflineRegionSize', [options || {}]);
  },

  estimateOfflineRegionSizeForRect: function (options) {
    return call('estimateOfflineRegionSizeForRect', [options || {}]);
  },

  getAvailableStorage: function () {
    return call('getAvailableStorage', [{}]);
  },

  cancelOfflineDownload: function () {
    return call('cancelOfflineDownload', [{}]);
  },

  getOfflineRegionIds: function () {
    return call('getOfflineRegionIds', [{}]);
  },

  offlineDetailMaxZoom: OFFLINE_DETAIL_MAX_ZOOM,

  showOfflineRegion: function (options) {
    return call('showOfflineRegion', [options || {}]);
  },

  deleteOfflineRegion: function (options) {
    return call('deleteOfflineRegion', [options || {}]);
  },

  onOfflineDownloadProgress: function (callback, errorCallback) {
    exec(callback, errorCallback || function () {}, SERVICE, 'registerOfflineDownloadProgressCallback', []);
  },

  setWaypointSelectionEnabled: function (options) {
    return call('setWaypointSelectionEnabled', [options || {}]);
  },

  onWaypointSelected: function (callback, errorCallback) {
    exec(callback, errorCallback || function () {}, SERVICE, 'registerWaypointSelectedCallback', []);
  },

  onMarkerClick: function (callback, errorCallback) {
    exec(callback, errorCallback || function () {}, SERVICE, 'registerMarkerClickCallback', []);
  },

  onMapTap: function (callback, errorCallback) {
    exec(
      callback,
      errorCallback || function () {},
      SERVICE,
      'registerMapTapCallback',
      []
    );
  },

  onBoundaryAreaChanged: function (callback, errorCallback) {
    exec(
      callback,
      errorCallback || function () {},
      SERVICE,
      'registerBoundaryAreaCallback',
      []
    );
  },

  onTrackingStatusChanged: function (callback, errorCallback) {
    exec(callback, errorCallback || function () {}, SERVICE, 'registerTrackingStatusCallback', []);
  },

  onLocationAccuracyChanged: function (callback, errorCallback) {
    var state = locationState();
    state.block = callback;
    state.blockError = errorCallback;
    if (state.available === false) callback({ accuracy: -1, gpsStatus: 'unavailable' });
    else startAccuracy(state);
    observeLocation(state);
    return function () {
      if (state.block === callback) state.block = state.blockError = null;
    };
  },
  onCompassChanged: function (callback, errorCallback) {
    exec(
      callback,
      errorCallback || function () {},
      SERVICE,
      'registerCompassCallback',
      []
    );
  },

  addMarker: function (options) {
    options = options || {};
    if (options.badge != null && !isBadge(options.badge)) {
      return Promise.reject('MAPBOX_INVALID_BADGE');
    }
    if (options.id !== undefined && options.id !== null) forgetPendingMarkerImages([options.id]);
    // Find markers and URL-only markers take the original synchronous path unchanged.
    if (!hasBinaryFields([options], 'imageBinary', 'imageMimeType')) {
      return call('addMarker', [options]);
    }
    var lifecycle = lifecycleGeneration;
    return markerImages().prepare(window, options, markerImages().ADD_KEYS, {},
      markerLabel(options.id, null)).then(function (prepared) {
      if (lifecycle !== lifecycleGeneration) throw cancellationError();
      return call('addMarker', [prepared]);
    }).catch(function (error) { throw errorCode(error); });
  },

  loadMarkers: function (markers, options) {
    options = Object.assign({}, options);
    options.markers = markers || [];
    var MAX_MARKERS = 10000;
    if (options.markers.length > MAX_MARKERS) {
      return Promise.reject('MAPBOX_TOO_MANY_MARKERS');
    }
    if (options.replace === false) {
      if (Array.isArray(options.markers)) {
        forgetPendingMarkerImages(options.markers.map(function (marker) { return marker && marker.Id; }));
      }
    } else {
      forgetPendingMarkerImages();
    }
    if (!Array.isArray(options.markers) ||
        !hasBinaryFields(options.markers, 'ImageBinary', 'ImageMimeType')) {
      return call('loadMarkers', [options]);
    }
    return loadMarkersWithImages(options).catch(function (error) { throw errorCode(error); });
  },

  // Returns a Promise; optional callbacks also support Cordova/OutSystems callers.
  removeMarker: function (markerId, success, error) {
    if (typeof markerId === 'string' && markerId.length > 0) forgetPendingMarkerImages([markerId]);
    var request = typeof markerId === 'string' && markerId.length > 0
      ? call('removeMarker', [{ id: markerId }])
      : Promise.reject('MAPBOX_MARKER_ID_REQUIRED');
    return request.then(success, error);
  },

  clearMarkers: function () {
    forgetPendingMarkerImages();
    return call('clearMarkers', []);
  },

  loadBoundaries: function (boundaries, options) {
    if (typeof boundaries === 'string') {
      if (utf8Length(boundaries) > 4 * 1024 * 1024) {
        return Promise.reject('MAPBOX_BOUNDARY_INPUT_TOO_LARGE');
      }

      try {
        boundaries = JSON.parse(boundaries);
      } catch (error) {
        return Promise.reject('MAPBOX_INVALID_BOUNDARY_JSON');
      }
    }

    if (!Array.isArray(boundaries) && boundaries &&
        typeof boundaries === 'object' && options === undefined) {
      options = boundaries;
      boundaries = options.boundaries;
    }

    if (!Array.isArray(boundaries)) {
      return Promise.reject('MAPBOX_INVALID_BOUNDARY_PAYLOAD');
    }

    var MAX_BOUNDARIES = 1000;
    if (boundaries.length > MAX_BOUNDARIES) {
      return Promise.reject('MAPBOX_TOO_MANY_BOUNDARIES');
    }

    var vertices = 0;
    for (var i = 0; i < boundaries.length; i++) {
      var geometry = boundaries[i] && boundaries[i].geometry;
      vertices += Array.isArray(geometry) ? geometry.length : 0;
      if (vertices > 20000) return Promise.reject('MAPBOX_TOO_MANY_BOUNDARY_VERTICES');
    }

    options = Object.assign({}, options || {});
    options.boundaries = boundaries;
    return call('loadBoundaries', [options]);
  },

  setBoundaryVisibility: function (options) {
    return call('setBoundaryVisibility', [options || {}]);
  },

  setLayerVisibility: function (options) {
    return call('setLayerVisibility', [options || {}]);
  },

  setLayerGroupVisibility: function (options) {
    return call('setLayerGroupVisibility', [options || {}]);
  },

  ToggleOverlays: function (options) {
    return call('ToggleOverlays', [options || {}]);
  },

  ToggleMultipleOverlays: function (options) {
    return call('ToggleMultipleOverlays', [options || {}]);
  },

  getLayersByGroup: function (options) {
    return call('getLayersByGroup', [options || {}]);
  },

  clearBoundaries: function () {
    return call('clearBoundaries', []);
  },

  startBoundaryDrawing: function () {
    return call('startBoundaryDrawing', [{}]);
  },

  undoBoundaryPoint: function () {
    return call('undoBoundaryPoint', []);
  },

  saveBoundaryDrawing: function (options) {
    return call('saveBoundaryDrawing', [options || {}]);
  },

  cancelBoundaryDrawing: function () {
    return call('cancelBoundaryDrawing', []);
  },

  getCamera: function () {
    return call('getCamera', []);
  },

  getCurrentLocationAccuracy: function () {
    return call('getCurrentLocationAccuracy', []);
  },

  close: function () {
    lifecycleGeneration++;
    stopTouchRegions();
    cancelCallbacks();
    return call('close', []);
  },

  setMapStyle: function (options) {
    return call('setMapStyle', [options || {}]);
  },

  inspectStyleStructure: function () {
    return call('inspectStyleStructure', []);
  },

  startPathTracking: function (options) {
    return call('startPathTracking', [options || {}]);
  },

  stopPathTracking: function () {
    return call('stopPathTracking', []);
  },

  pausePathTracking: function () {
    return call('pausePathTracking', []);
  },

  continuePathTracking: function () {
    return call('continuePathTracking', []);
  },

  loadPath: function (pathData, options) {
    options = Object.assign({}, options);
    if (typeof pathData === 'string') {
      if (utf8Length(pathData) > 4 * 1024 * 1024) return Promise.reject('MAPBOX_PATH_INPUT_TOO_LARGE');
      try {
        pathData = JSON.parse(pathData);
      } catch (error) {
        return Promise.reject('MAPBOX_INVALID_PATH_JSON');
      }
    }
    if (!pathData || !Array.isArray(pathData.points)) {
      return Promise.reject('MAPBOX_PATH_POINTS_MISSING');
    }
    if (pathData.points.length < 2 || pathData.points.length > 20000) {
      return Promise.reject('MAPBOX_INVALID_PATH_POINT_COUNT');
    }
    // Style and segments may sit on the path object itself, as documented; an
    // explicit second argument still wins.
    ['lineColor', 'lineWidth', 'lineOpacity', 'segments', 'gradientColors'].forEach(function (key) {
      if (options[key] === undefined && pathData[key] !== undefined) {
        options[key] = pathData[key];
      }
    });
    if (options.gradientColors != null && !isGradientColors(options.gradientColors)) {
      return Promise.reject('MAPBOX_INVALID_GRADIENT');
    }
    options.points = pathData.points;
    return call('loadPath', [options]);
  },

  clearPaths: function () {
    return call('clearPaths', []);
  },

  setPathVisibility: function (options) {
    return call('setPathVisibility', [options || {}]);
  }
};

if (typeof window !== 'undefined') {
  window.MapboxPlugin = window.MapboxPlugin || api;
}

// Load the multi-style coordinator only when the application opts in.
api.getSelectedAreaBounds = function (rect) {
  if (!rect || ![rect.x, rect.y, rect.width, rect.height].every(Number.isFinite) ||
      rect.width <= 0 || rect.height <= 0) return Promise.reject('MAPBOX_INVALID_OFFLINE_RECT');
  return api.estimateOfflineRegionSizeForRect(rect).then(function (r) {
    return { bounds: r.bounds, polygon: r.polygon, center: r.center };
  });
};

var coordinator;
api.configureOfflineStyles = function (options) {
  if (!coordinator) coordinator = require('./OfflineMaps')(api, call, function () {
    return lifecycleGeneration;
  }, function () {
    callbacks.forEach(function (record) {
      if (record.action === 'offlineMarkerThumbnail') {
        record.active = false;
        callbacks.delete(record);
        record.error('MAPBOX_DOWNLOAD_CANCELLED');
      }
    });
  }, undefined, forgetPendingMarkerImages);
  return coordinator(options);
};
['downloadOfflineMarkerImages', 'setMarkerGroupVisibility', 'getOfflineRegionStatus', 'getMarkersInArea'].forEach(function (key) {
  api[key] = function () { return Promise.reject('MAPBOX_OFFLINE_STYLES_REQUIRED'); };
});

module.exports = api;
