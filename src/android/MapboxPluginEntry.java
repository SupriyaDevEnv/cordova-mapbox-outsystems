package com.outsystems.mapbox;

import android.Manifest;
import android.animation.Animator;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.Granularity;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;

import java.text.SimpleDateFormat;
import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;


import com.mapbox.bindgen.Value;

import com.mapbox.common.MapboxOptions;
import com.mapbox.common.OfflineSwitch;
import com.mapbox.common.Cancelable;
import com.mapbox.common.NetworkRestriction;
import com.mapbox.common.TileRegion;
import com.mapbox.common.TileRegionLoadOptions;
import com.mapbox.common.TileStore;
import com.mapbox.common.TilesetDescriptor;
import com.mapbox.geojson.Geometry;
import com.mapbox.geojson.GeometryCollection;
import com.mapbox.geojson.LineString;
import com.mapbox.geojson.MultiPolygon;
import com.mapbox.geojson.Point;
import com.mapbox.geojson.Polygon;
import com.mapbox.maps.CameraOptions;
import com.mapbox.maps.CameraBoundsOptions;
import com.mapbox.maps.CoordinateBounds;
import com.mapbox.maps.GlyphsRasterizationMode;
import com.mapbox.maps.MapInitOptions;
import com.mapbox.maps.MapView;
import com.mapbox.maps.MapboxMapsOptions;
import com.mapbox.maps.MapboxMap;
import com.mapbox.maps.OfflineManager;
import com.mapbox.maps.ScreenCoordinate;
import com.mapbox.maps.Style;
import com.mapbox.maps.StyleObjectInfo;
import com.mapbox.maps.StylePackLoadOptions;
import com.mapbox.maps.TilesetDescriptorOptions;
import com.mapbox.maps.extension.style.layers.properties.generated.IconAnchor;
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap;
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin;
import com.mapbox.maps.extension.style.layers.properties.PropertyValue;
import com.mapbox.maps.plugin.PuckBearing;
import com.mapbox.maps.plugin.Plugin;
import com.mapbox.maps.plugin.annotation.AnnotationPlugin;
import com.mapbox.maps.plugin.annotation.generated.CircleAnnotation;
import com.mapbox.maps.plugin.annotation.generated.CircleAnnotationManager;
import com.mapbox.maps.plugin.annotation.generated.CircleAnnotationManagerKt;
import com.mapbox.maps.plugin.annotation.generated.CircleAnnotationOptions;
import com.mapbox.maps.plugin.annotation.generated.PointAnnotation;
import com.mapbox.maps.plugin.annotation.generated.OnPointAnnotationClickListener;
import com.mapbox.maps.plugin.annotation.generated.PointAnnotationManager;
import com.mapbox.maps.plugin.annotation.generated.PointAnnotationManagerKt;
import com.mapbox.maps.plugin.annotation.generated.PointAnnotationOptions;
import com.mapbox.maps.plugin.annotation.generated.PolygonAnnotation;
import com.mapbox.maps.plugin.annotation.generated.PolygonAnnotationManager;
import com.mapbox.maps.plugin.annotation.generated.PolygonAnnotationManagerKt;
import com.mapbox.maps.plugin.annotation.generated.PolygonAnnotationOptions;
import com.mapbox.maps.plugin.annotation.generated.PolylineAnnotation;
import com.mapbox.maps.plugin.annotation.generated.PolylineAnnotationManager;
import com.mapbox.maps.plugin.annotation.generated.PolylineAnnotationManagerKt;
import com.mapbox.maps.plugin.annotation.generated.PolylineAnnotationOptions;
import com.mapbox.maps.plugin.animation.CameraAnimationsPlugin;
import com.mapbox.maps.plugin.animation.MapAnimationOptions;
import com.mapbox.maps.plugin.compass.CompassPlugin;
import com.mapbox.maps.plugin.gestures.GesturesPlugin;
import com.mapbox.maps.plugin.gestures.OnMapClickListener;
import com.mapbox.maps.plugin.locationcomponent.LocationComponentPlugin;
import com.mapbox.maps.plugin.scalebar.ScaleBarPlugin;

import org.apache.cordova.CallbackContext;
import org.apache.cordova.CordovaPlugin;
import org.apache.cordova.PluginResult;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class MapboxPluginEntry extends CordovaPlugin {
    private static final String OFFLINE_REGION_ROOT = "mapbox-offline-regions";
    private static final String OFFLINE_REGION_COMPLETE_MARKER = ".complete";
    private static final int MAX_MARKERS = 10000;
    private static final String MARKER_IMAGE_NOT_ALLOWED =
        "MAPBOX_MARKER_IMAGE_NOT_ALLOWED";
    private static final int MAX_BOUNDARIES = 1000;
    private static final double MAX_OFFLINE_RADIUS_KM = 50.0;
    // Stored offline regions; each is already limited to about 50,000 tiles.
    private static final int MAX_OFFLINE_REGIONS = 20;
    private static final double MIN_OFFLINE_ZOOM = 2.0;
    private static final double MAX_OFFLINE_ZOOM = 18.0;
    // Total vertices accepted in a downloadOfflineRegion polygon (all rings).
    private static final int MAX_OFFLINE_POLYGON_POINTS = 1000;
    private static final long MAX_LOCATION_AGE_MS = 30_000L;
    private static final float VERY_ACCURATE_METERS = 5f;
    private static final float ACCURATE_METERS = 15f;
    private static final float MODERATE_METERS = 30f;
    private static final float LOW_METERS = 100f;

    private static final long CAMERA_FOLLOW_INTERVAL_MS = 250L;
    private static final long CAMERA_FOLLOW_DURATION_MS = 200L;
    private static final long RECENTER_ANIMATION_DURATION_MS = 1500L;
    private static final long MAX_ANIMATION_MS = 10_000L;
    private static final String LEGACY_CREDENTIAL_PREFS = "mapbox_secure_prefs";
    private static final double MAX_LINE_WIDTH = 50.0;

    // GPS jitter filtering lives in LocationJitterFilter; this tag turns on its per-fix log:
    //   adb shell setprop log.tag.MapboxLocation DEBUG
    private static final String LOCATION_LOG_TAG = "MapboxLocation";
    /** How often the "lost" GPS status is checked while no fixes arrive. */
    private static final long GPS_STATUS_CHECK_MS = 5_000L;

    private volatile long sessionGeneration = 0;
    private MapView mapView;
    private Double initialCameraMinZoom;
    private Double initialCameraMaxZoom;
    private boolean offlineRegionCameraBoundsActive;

    protected void cancelPendingLocationActions() { }
    protected void requestInitialLocationPermission() { }

    private void runForSession(Runnable action) {
        runForGeneration(sessionGeneration, action);
    }

    private void runForGeneration(long generation, Runnable action) {
        cordova.getActivity().runOnUiThread(() -> {
            if (generation == sessionGeneration) action.run();
        });
    }

    private final List<CallbackContext> sessionCallbacks = new ArrayList<>();
    private CallbackContext closeCallback;
    private FrameLayout touchRouter;
    private View routedWebView;
    private ViewGroup.LayoutParams originalWebViewLayout;
    private android.graphics.drawable.Drawable originalWebViewBackground;
    private int originalWebViewBackgroundColor;
    private android.graphics.drawable.Drawable mapWebViewBackground;
    private com.mapbox.maps.plugin.gestures.OnMoveListener moveGestureListener;
    private com.mapbox.maps.plugin.gestures.OnScaleListener scaleGestureListener;

    private void releaseCallback(CallbackContext callback) {
        if (callback == null || callback.isFinished()) return;
        PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
        result.setKeepCallback(false);
        callback.sendPluginResult(result);
    }

    private FrameLayout rootView;
    private boolean mapBehindWebView = false;
    private final List<TouchRect> touchableRects = new ArrayList<>();
    private boolean currentGestureTargetsWebView = false;
    private SensorManager sensorManager;
    private SensorEventListener headingSensorListener;
    private final float[] headingRotationMatrix = new float[9];
    private final float[] headingOrientationValues = new float[3];
    private double lastHeadingBearing = -1.0;
    private long lastHeadingUpdateMs = 0L;
    private LocationManager locationManager;
    private Location latestRecenterLocation = null;
    /** The filtered position shown by the dot and followed by the camera. */
    private Point smoothedTrackingPoint = null;
    /** One filter for the whole map session: the dot, camera, path and JS all read it. */
    private final LocationJitterFilter locationFilter = new LocationJitterFilter();
    private Location lastRawLocation = null;
    private double lastFilteredSpeedMps = 0.0;
    private boolean lastFixMoving = false;
    private String lastReportedGpsStatus = null;
    private Runnable gpsStatusCheck = null;
    private final Handler cameraFollowHandler =
        new Handler(Looper.getMainLooper());
    private Runnable cameraFollowRunnable;
    private Point lastCameraFollowTarget = null;
    private SmoothedLocationProvider smoothedLocationProvider;
    private FusedLocationProviderClient fusedLocationClient;
    private LocationCallback fusedLocationCallback;
    private CallbackContext moveToCurrentLocationCallback = null;
    private static final long LOCATION_WAIT_MS = 15_000L;
    private final Handler locationWaitHandler = new Handler(Looper.getMainLooper());
    private Runnable recenterTimeout;
    private Runnable subscriptionTimeout;
    private boolean locationSubscriptionReady;
    private boolean recenterTimedOut;
    private long trackingRequestGeneration;
    private interface LocationStartCallback {
        void ready();
        void failed(String message);
    }
    private final List<LocationStartCallback> locationStartCallbacks = new ArrayList<>();
    private double moveToCurrentLocationZoom = 0.0;
    private boolean moveToCurrentLocationZoomSet = false;
    private float currentLocationAccuracy = -1f;
    private String currentLocationAccuracyLabel = "Unknown";
    private PointAnnotationManager pointAnnotationManager;
    private OnPointAnnotationClickListener markerTapListener;
    private PolygonAnnotationManager boundaryAnnotationManager;
    private final List<PolygonAnnotationOptions> boundaryAnnotationOptions = new ArrayList<>();
    private final List<PolygonAnnotation> boundaryAnnotations = new ArrayList<>();
    // Stores polygons that have already been saved.
    private final List<PolygonAnnotation> completedBoundaryDrawingPolygons =
        new ArrayList<>();
    private boolean isBoundaryDrawing = false;
    private final List<Point> boundaryDrawingPoints = new ArrayList<>();
    private PolylineAnnotationManager boundaryDrawingLineManager;
    private PolylineAnnotation boundaryDrawingLine;
    private CircleAnnotationManager boundaryDrawingPointManager;
    private final List<CircleAnnotation> boundaryDrawingPointAnnotations = new ArrayList<>();
    private PolygonAnnotationManager boundaryDrawingPolygonManager;
    private PolygonAnnotation boundaryDrawingPolygon;
    private static final int DEFAULT_BOUNDARY_DRAWING_COLOR = Color.RED;
    private static final double DEFAULT_BOUNDARY_LINE_WIDTH = 2.0;
    private static final double DEFAULT_BOUNDARY_FILL_OPACITY = 0.30;
    private final Map<String, String> markerRecordIds = new HashMap<>();
    private final Map<String, PointAnnotation> markerAnnotationsByRecordId = new HashMap<>();
    private final Map<String, Point> markerPointsByRecordId = new HashMap<>();
    private final Map<String, MarkerStyle> markerStylesByRecordId = new HashMap<>();
    private final Map<String, List<String>> pendingMarkerImages = new HashMap<>();
    private final MarkerIcons markerIcons = new MarkerIcons();

    private PolylineAnnotationManager lineAnnotationManager;
    private final List<PolylineAnnotation> pathAnnotations = new ArrayList<>();
    private PolylineAnnotation currentSegmentAnnotation = null;
    // The live line is drawn in pieces of PATH_CHUNK_POINTS, so each GPS fix redraws only
    // the newest piece instead of the whole recording. Finished pieces are kept in
    // pathAnnotations like any other drawn line.
    private static final int PATH_CHUNK_POINTS = 500;
    private final List<PolylineAnnotation> liveChunks = new ArrayList<>();
    private List<Point> liveChunkSegment = null;
    private int liveChunkStart = 0;
    private final List<Point> pathPoints = new ArrayList<>();
    private boolean isPathTrackingActive = false;
    private long pathTrackingStartTimeMs = 0L;
    private long pathPausedTotalMs = 0L;
    private long pathPauseStartMs = 0L;
    private boolean isPathVisible = true;
    private static final int DEFAULT_PATH_COLOR = 0xFFFF0000;
    private static final double DEFAULT_PATH_WIDTH = 3.0;
    private static final double MAX_PATH_WIDTH = 30.0;
    private static final int MAX_PATH_SEGMENTS = 1000;
    private int pathLineColor = DEFAULT_PATH_COLOR;
    private float pathLineWidth = 3.0f;
    private float pathLineOpacity = 1.0f;
    // Set by loadPath with gradientColors: the loaded track is drawn in TrackGradient pieces.
    private int[] pathGradientColors = null;
    private boolean isPathTrackingPaused = false;
    private final List<List<Point>> pathSegments = new ArrayList<>();
    private List<Point> currentSegment = null;
    private CallbackContext waypointSelectedCallback;
    private CallbackContext markerClickCallback;
    private CallbackContext mapTapCallback;
    private CallbackContext boundaryAreaCallback;
    private CallbackContext offlineDownloadProgressCallback;
    private OfflineManager activeOfflineManager;
    private TileStore activeOfflineTileStore;
    private TileStore legacyOfflineTileStore;
    private TileStore activeOfflineRegionStore;
    private String activeOfflineRegionId;
    private Cancelable activeStylePackDownload;
    private Cancelable activeTileRegionDownload;
    private boolean isOfflineDownloading = false;
    // Incremented for each download and on cancel; stale download callbacks are ignored.
    private long offlineDownloadToken = 0;
    private CallbackContext activeDownloadCallback;
    private boolean waypointSelectionEnabled = false;
    private boolean autoAddWaypointMarker = false;
    private OnMapClickListener mapClickListener;
    private float rawTapDownX = 0.0f;
    private float rawTapDownY = 0.0f;
    private long rawTapDownMs = 0L;
    private long lastMapSelectionCallbackMs = 0L;
    private long lastKeepCallbackOfflineMs = 0L;
    private long lastKeepCallbackWaypointMs = 0L;
    private long lastKeepCallbackMarkerMs = 0L;
    private static final long CALLBACK_RATE_LIMIT_MS = 100L;
    /** Tap area of a marker pin in dp, matching iOS (44x48 pt, bottom at the coordinate). */
    private static final double MARKER_HIT_WIDTH_DP = 44.0;
    private static final double MARKER_HIT_HEIGHT_DP = 48.0;
    private boolean boundaryVisible = true;
    private boolean isUserLocationEnabled = false;
    private boolean isUserTrackingEnabled = false;
    private boolean isDeviceHeadingEnabled = false;
    private boolean isHeadingFollowModeEnabled = false;
    private CallbackContext trackingStatusCallback;
    private CallbackContext locationAccuracyCallback;
    private Cancelable compassCameraSubscription;
    private CallbackContext compassCallback;

    private double lastCompassBearing = Double.NaN;
    private boolean lastCompassVisible = false;
    private long lastLocationAccuracyUpdateMs = 0L;
    private static final long LOCATION_ACCURACY_CALLBACK_INTERVAL_MS = 500L;
    private boolean isCameraFollowingUser = true;
    private boolean isRecenterAnimating = false;
    private int recenterAnimationGeneration = 0;

    @Override
    public boolean execute(String action, JSONArray args, CallbackContext callbackContext) {
        cordova.getActivity().runOnUiThread(() -> {
            if (!executeOnUiThread(action, args, callbackContext)) {
                callbackContext.sendPluginResult(new PluginResult(PluginResult.Status.INVALID_ACTION));
            }
        });
        return true;
    }

    private boolean executeOnUiThread(String action, JSONArray args, CallbackContext callbackContext) {
        sessionCallbacks.removeIf(CallbackContext::isFinished);
        // initialize/initializeOffline register their own callback after closing the previous map.
        if (!"close".equals(action) && !"initialize".equals(action)
                && !"initializeOffline".equals(action) && !"prepareOfflineStyle".equals(action)) sessionCallbacks.add(callbackContext);
        if (args.toString().length() > MapboxSecurity.MAX_INPUT_CHARS) {
            callbackContext.error("MAPBOX_INPUT_TOO_LARGE");
            return true;
        }
        JSONObject options = args.optJSONObject(0);
        if (options == null) {
            options = new JSONObject();
        }

        switch (action) {
            case "registerLocationAvailabilityCallback":
                if (mapView == null) {
                    callbackContext.error("MAPBOX_MAP_NOT_INITIALIZED");
                    return true;
                }
                observeAvailability();
                releaseCallback(availabilityCallback);
                availabilityCallback = callbackContext;
                lastAvailability = null;
                publishLocationAvailability();
                return true;
            case "registerCloseCallback":
                releaseCallback(closeCallback);
                closeCallback = callbackContext;
                if (mapView == null) { closeCallback.success(); closeCallback = null; }
                return true;
            case "ping":
                try {
                    JSONObject result = new JSONObject();
                    result.put("status", "ok");
                    result.put("service", "MapboxPlugin");
                    result.put("class", "MapboxPluginEntry");
                    callbackContext.success(result);
                } catch (Exception e) {
                    callbackContext.error(errorCode(e, "MAPBOX_INTERNAL_ERROR"));
                }
                return true;
            case "getMapboxVersion":
            {
                int versionResId = cordova.getActivity()
                    .getResources()
                    .getIdentifier(
                        "mapbox_version",
                        "string",
                        cordova.getActivity().getPackageName()
                    );

                String mapboxVersion = versionResId != 0
                    ? cordova.getActivity().getString(versionResId)
                    : "unknown";

                callbackContext.success(mapboxVersion);
                return true;
            }
            case "initialize":
                initialize(options, callbackContext);
                return true;
            case "initializeOffline":
                initializeOffline(options, callbackContext);
                return true;
            case "setViewport":
                setViewport(options, callbackContext);
                return true;
            case "resizeMap":
                resizeMap(options, callbackContext);
                return true;
            case "setTouchableRects":
                setTouchableRects(args, callbackContext);
                return true;
            case "setCamera":
                setCamera(options, callbackContext);
                return true;
            case "flyTo":
                flyTo(options, callbackContext);
                return true;
            case "enableUserLocation":
                enableUserLocation(callbackContext);
                return true;
            case "setDeviceHeadingEnabled":
                setDeviceHeadingEnabled(options, callbackContext);
                return true;
            case "setHeadingFollowMode":
                setHeadingFollowMode(options, callbackContext);
                return true;
            case "setUserTrackingEnabled":
                setUserTrackingEnabled(options, callbackContext);
                return true;
            case "moveToCurrentLocation":
                moveToCurrentLocation(options, callbackContext);
                return true;
            case "hideOfflineMarkers": {
                JSONArray ids = options.optJSONArray("ids");
                if (ids == null || ids.length() > MAX_MARKERS) {
                    callbackContext.error("MAPBOX_INVALID_MARKERS"); return true;
                }
                for (int i = 0; i < ids.length(); ++i) removeMarkerInternal(ids.optString(i));
                callbackContext.success();
                return true;
            }
            case "prepareOfflineStyle":
                prepareOfflineStyle(options.optString("url", ""), callbackContext);
                return true;
            case "offlineStyleReady":
                offlineStyleReady(options, callbackContext);
                return true;
            case "offlineMarkerThumbnail":
                offlineMarkerThumbnail(options, callbackContext);
                return true;
            case "downloadOfflineRegion":
                downloadOfflineRegion(options, callbackContext);
                return true;
            case "downloadOfflineRegionForRect":
                downloadOfflineRegionForRect(options, callbackContext);
                return true;
            case "showOfflineRegion":
                showOfflineRegion(options, callbackContext);
                return true;
            case "deleteOfflineRegion":
                deleteOfflineRegion(options, callbackContext);
                return true;
            case "registerOfflineDownloadProgressCallback":
                registerOfflineDownloadProgressCallback(callbackContext);
                return true;
            case "estimateOfflineRegionSize":
                estimateOfflineRegionSize(options, false, callbackContext);
                return true;
            case "estimateOfflineRegionSizeForRect":
                estimateOfflineRegionSize(options, true, callbackContext);
                return true;
            case "getAvailableStorage":
                getAvailableStorage(callbackContext);
                return true;
            case "cancelOfflineDownload":
                cancelOfflineDownload(callbackContext);
                return true;
            case "getOfflineRegionIds":
                getOfflineRegionIds(callbackContext);
                return true;
            case "setWaypointSelectionEnabled":
                setWaypointSelectionEnabled(options, callbackContext);
                return true;
            case "registerWaypointSelectedCallback":
                registerWaypointSelectedCallback(callbackContext);
                return true;
            case "registerMarkerClickCallback":
                registerMarkerClickCallback(callbackContext);
                return true;
            case "registerMapTapCallback":
                registerMapTapCallback(callbackContext);
                return true;
            case "registerBoundaryAreaCallback":
                registerBoundaryAreaCallback(callbackContext);
                return true;
            case "registerTrackingStatusCallback":
                registerTrackingStatusCallback(callbackContext);
                return true;
            case "registerLocationAccuracyCallback":
                registerLocationAccuracyCallback(callbackContext);
                return true;
            case "registerCompassCallback":
                registerCompassCallback(callbackContext);
                return true;
            case "resetMapBearing":
                resetMapBearing(callbackContext);
                return true;
            case "getCamera":
                getCamera(callbackContext);
                return true;
            case "getCurrentLocationAccuracy":
                getCurrentLocationAccuracy(callbackContext);
                return true;
            case "addMarker":
                addMarker(options, callbackContext);
                return true;
            case "loadMarkers":
                loadMarkers(options, callbackContext);
                return true;
            case "removeMarker":
                removeMarker(options, callbackContext);
                return true;
            case "clearMarkers":
                clearMarkers(callbackContext);
                return true;
            case "loadBoundaries":
                loadBoundaries(options, callbackContext);
                return true;
            case "setBoundaryVisibility":
                setBoundaryVisibility(options, callbackContext);
                return true;
            case "clearBoundaries":
                clearBoundaries(callbackContext);
                return true;
            case "startBoundaryDrawing":
                startBoundaryDrawing(options, callbackContext);
                return true;
            case "undoBoundaryPoint":
                undoBoundaryPoint(callbackContext);
                return true;
            case "saveBoundaryDrawing":
                saveBoundaryDrawing(options, callbackContext);
                return true;
            case "cancelBoundaryDrawing":
                cancelBoundaryDrawing(callbackContext);
                return true;
            case "startPathTracking":
                startPathTracking(options, callbackContext);
                return true;
            case "stopPathTracking":
                stopPathTracking(callbackContext);
                return true;
            case "pausePathTracking":
                pausePathTracking(callbackContext);
                return true;
            case "continuePathTracking":
                continuePathTracking(callbackContext);
                return true;
            case "loadPath":
                loadPath(options, callbackContext);
                return true;
            case "clearPaths":
                clearPaths(callbackContext);
                return true;
            case "setPathVisibility":
                setPathVisibility(options, callbackContext);
                return true;
            case "close":
                close(callbackContext);
                return true;
            case "setMapStyle":
                setMapStyle(options, callbackContext);
                return true;
            case "inspectStyleStructure":
                inspectStyleStructure(callbackContext);
                return true;
            case "setLayerVisibility":
                setLayerVisibility(options, callbackContext);
                return true;
            case "setLayerGroupVisibility":
                setLayerGroupVisibility(options, callbackContext);
                return true;
            case "getLayersByGroup":
                getLayersByGroup(options, callbackContext);
                return true;
            case "ToggleOverlays":
                ToggleOverlays(options, callbackContext);
                return true;
            case "ToggleMultipleOverlays":
                ToggleMultipleOverlays(options, callbackContext);
                return true;
            default:
                return false;
        }
    }

    private static Double optionalCameraZoom(JSONObject options, String key) {
        if (options.isNull(key)) return null;
        Object value = options.opt(key);
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException("MAPBOX_INVALID_ZOOM");
        }
        double zoom = ((Number) value).doubleValue();
        if (Double.isNaN(zoom) || Double.isInfinite(zoom) || zoom < 0 || zoom > 25.5) {
            throw new IllegalArgumentException("MAPBOX_INVALID_ZOOM");
        }
        return zoom;
    }

    private void initialize(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            final Double minZoom;
            final Double maxZoom;
            try {
                minZoom = optionalCameraZoom(options, "minZoom");
                maxZoom = optionalCameraZoom(options, "maxZoom");
                if (minZoom != null && maxZoom != null && minZoom > maxZoom) {
                    throw new IllegalArgumentException("MAPBOX_INVALID_ZOOM_RANGE");
                }
            } catch (IllegalArgumentException error) {
                callback.error(errorCode(error, "MAPBOX_INVALID_ZOOM"));
                return;
            }
            try {
                String token = getAccessToken();
                if (token.isEmpty()) {
                    callback.error("MAPBOX_TOKEN_MISSING");
                    return;
                }

                MapboxOptions.setAccessToken(token);

                String styleUrl = options.optString("styleUrl", Style.MAPBOX_STREETS);
            if (!styleAllowed(styleUrl)) {
                callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED");
                return;
            }
                double latitude = options.optDouble("latitude", 0.0);
                double longitude = options.optDouble("longitude", 0.0);
                boolean locationAvailable = false;
                try {
                    locationAvailable = locationServiceProblem() == null;
                } catch (RuntimeException unavailable) {
                    Log.w("MapboxPlugin", "Location check unavailable during map initialization");
                }
                double zoom = !locationAvailable && minZoom != null
                    ? minZoom : finiteOption(options, "zoom", locationAvailable ? 12.0 : 5.0);
                double bearing = finiteOption(options, "bearing", 0.0);
                double pitch = finiteOption(options, "pitch", 0.0);

                if (!isValidLatitude(latitude) || !isValidLongitude(longitude)) {
                    callback.error("MAPBOX_INVALID_COORDINATES");
                    return;
                }

                closeInternal();
                initialCameraMinZoom = minZoom;
                initialCameraMaxZoom = maxZoom;
                offlineRegionCameraBoundsActive = false;
                sessionCallbacks.add(callback);

                boolean behindWebView = options.optBoolean("behindWebView", false);
                mapBehindWebView = behindWebView;

                rootView = new FrameLayout(cordova.getActivity());
                rootView.setBackgroundColor(behindWebView ? Color.TRANSPARENT : Color.WHITE);
                rootView.setLayoutParams(layoutParamsFromOptions(options));

                mapView = new MapView(cordova.getActivity());

                if (minZoom != null || maxZoom != null) {
                    CameraBoundsOptions.Builder bounds = new CameraBoundsOptions.Builder();
                    if (minZoom != null) bounds.minZoom(minZoom);
                    if (maxZoom != null) bounds.maxZoom(maxZoom);
                    if (mapView.getMapboxMap().setBounds(bounds.build()).isError()) {
                        initialCameraMinZoom = null;
                        initialCameraMaxZoom = null;
                        Log.w("MapboxPlugin", "Ignoring conflicting zoom bounds");
                    }
                }

                CompassPlugin compassPlugin =
                    mapView.getPlugin(Plugin.MAPBOX_COMPASS_PLUGIN_ID);

                if (compassPlugin != null) {
                    compassPlugin.setEnabled(false);
                }

                ScaleBarPlugin scaleBarPlugin =
                    mapView.getPlugin(Plugin.MAPBOX_SCALEBAR_PLUGIN_ID);

                if (scaleBarPlugin != null) {
                    scaleBarPlugin.setEnabled(false);
                }

                mapView.setLayoutParams(new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                ));

                rootView.addView(mapView);
                mapView.onStart();
                installMapClickListener();
                GesturesPlugin gestures =
    mapView.getPlugin(Plugin.MAPBOX_GESTURES_PLUGIN_ID);

if (gestures != null) {
    final long gestureGeneration = sessionGeneration;

    moveGestureListener = new com.mapbox.maps.plugin.gestures.OnMoveListener() {
        @Override
        public void onMoveBegin(
                com.mapbox.android.gestures.MoveGestureDetector detector) {
            if (gestureGeneration == sessionGeneration) isCameraFollowingUser = false;
        }

        @Override
        public boolean onMove(
                com.mapbox.android.gestures.MoveGestureDetector detector) {
            return false;
        }

        @Override
        public void onMoveEnd(
                com.mapbox.android.gestures.MoveGestureDetector detector) {
        }
    };
    gestures.addOnMoveListener(moveGestureListener);

            scaleGestureListener = new com.mapbox.maps.plugin.gestures.OnScaleListener() {
                    @Override
                    public void onScaleBegin(
                            com.mapbox.android.gestures.StandardScaleGestureDetector detector) {
                        if (gestureGeneration == sessionGeneration) isCameraFollowingUser = false;
                    }
            
                    @Override
                    public void onScale(
                            com.mapbox.android.gestures.StandardScaleGestureDetector detector) {
                        // No additional action needed.
                    }
            
                    @Override
                    public void onScaleEnd(
                            com.mapbox.android.gestures.StandardScaleGestureDetector detector) {
                    }
                };
            gestures.addOnScaleListener(scaleGestureListener);
}    

                if (!options.optBoolean("inline", false)) {
                    Button closeButton = new Button(cordova.getActivity());
                    closeButton.setText("Close");
                    closeButton.setOnClickListener(view -> closeInternal());

                    FrameLayout.LayoutParams buttonParams = new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.END
                    );
                    buttonParams.topMargin = 48;
                    buttonParams.rightMargin = 24;
                    closeButton.setLayoutParams(buttonParams);
                    rootView.addView(closeButton);
                }

                if (behindWebView) {
                    addBehindWebView(rootView);
                } else {
                    ViewGroup decor = (ViewGroup) cordova.getActivity().getWindow().getDecorView();
                    decor.addView(rootView);
                }

                mapView.getMapboxMap().setCamera(new CameraOptions.Builder()
                    .center(Point.fromLngLat(longitude, latitude))
                    .zoom(zoom)
                    .bearing(bearing)
                    .pitch(pitch)
                    .build());

                loadReadyStyle(styleUrl, "initialized", callback);
                if (options.optBoolean("requestLocationOnInit", true)) {
                    requestInitialLocationPermission();
                }
            } catch (Throwable e) {
                callback.error(sanitizeError("MAPBOX_MAP_INIT_FAILED", e));
                closeInternal();
            }
        });
    }

    private static final class OfflineStoreEntry {
        final TileStore store;
        final boolean isolated;

        OfflineStoreEntry(TileStore store, boolean isolated) {
            this.store = store;
            this.isolated = isolated;
        }
    }

    private static final class OfflineRegionEntry {
        final TileRegion region;
        final boolean isolated;

        OfflineRegionEntry(TileRegion region, boolean isolated) {
            this.region = region;
            this.isolated = isolated;
        }
    }

    private interface OfflineRegionsCallback {
        void complete(Map<String, OfflineRegionEntry> regions, String error);
    }

    private File offlineRegionRoot(boolean create) throws IOException {
        File root = new File(cordova.getActivity().getNoBackupFilesDir(), OFFLINE_REGION_ROOT);
        if (create && !root.isDirectory() && !root.mkdirs()) {
            throw new IOException("MAPBOX_OFFLINE_STORAGE_UNAVAILABLE");
        }
        return root;
    }

    private synchronized TileStore legacyOfflineTileStore() {
        if (legacyOfflineTileStore == null) legacyOfflineTileStore = TileStore.create();
        return legacyOfflineTileStore;
    }

    private String offlineRegionKey(String regionId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(regionId.getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(digest.length * 2);
            for (byte value : digest) key.append(String.format(Locale.ROOT, "%02x", value & 0xff));
            return key.toString();
        } catch (Exception error) {
            throw new IllegalStateException("MAPBOX_OFFLINE_STORAGE_UNAVAILABLE", error);
        }
    }

    private File offlineRegionDirectory(String regionId, boolean create) throws IOException {
        File directory = new File(offlineRegionRoot(create), offlineRegionKey(regionId));
        if (create && !directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("MAPBOX_OFFLINE_STORAGE_UNAVAILABLE");
        }
        return directory;
    }

    /**
     * Mapbox allows one tile store location per app: TileStore.create(path) for a second
     * location throws java.lang.Error. Every region therefore lives in the shared tile store,
     * keyed by its regionId; the region folder still holds its marker and map data.
     */
    private TileStore offlineRegionTileStore(String regionId) throws IOException {
        offlineRegionDirectory(regionId, true);
        return legacyOfflineTileStore();
    }

    private boolean sharedRegion(String id) throws IOException {
        return new File(offlineRegionDirectory(id, false), OFFLINE_REGION_COMPLETE_MARKER).length() > 0;
    }

    private String offlineRegionDataPath(String regionId) throws IOException {
        File dataPath = sharedRegion(regionId) ? new File(offlineRegionRoot(true), "shared-data")
            : new File(offlineRegionDirectory(regionId, true), "map-data");
        return ensureDataPath(dataPath);
    }

    private String ensureDataPath(File dataPath) throws IOException {
        if (!dataPath.isDirectory() && !dataPath.mkdirs()) {
            throw new IOException("MAPBOX_OFFLINE_STORAGE_UNAVAILABLE");
        }
        return dataPath.getAbsolutePath();
    }

    private boolean isOfflineRegionMarkedComplete(String regionId) {
        try {
            return new File(offlineRegionDirectory(regionId, false), OFFLINE_REGION_COMPLETE_MARKER).isFile();
        } catch (IOException error) {
            return false;
        }
    }

    private void setOfflineRegionComplete(String regionId, boolean complete) throws IOException {
        File marker = new File(offlineRegionDirectory(regionId, true), OFFLINE_REGION_COMPLETE_MARKER);
        if (complete) {
            android.util.AtomicFile file = new android.util.AtomicFile(marker);
            java.io.FileOutputStream stream = file.startWrite();
            try {
                stream.write(new JSONArray(downloadStyles).toString().getBytes(StandardCharsets.UTF_8));
                file.finishWrite(stream);
            } catch (IOException e) {
                file.failWrite(stream);
                throw e;
            }
        } else if (marker.exists() && !marker.delete()) {
            throw new IOException("MAPBOX_OFFLINE_STORAGE_UNAVAILABLE");
        }
    }

    private List<OfflineStoreEntry> offlineStoreEntries() throws IOException {
        List<OfflineStoreEntry> entries = new ArrayList<>();
        // All regions share one tile store (see offlineRegionTileStore).
        entries.add(new OfflineStoreEntry(legacyOfflineTileStore(), false));
        return entries;
    }

    private void loadOfflineRegions(
        List<OfflineStoreEntry> stores,
        int index,
        Map<String, OfflineRegionEntry> regions,
        String readError,
        OfflineRegionsCallback callback
    ) {
        if (index >= stores.size()) {
            callback.complete(regions, readError);
            return;
        }
        OfflineStoreEntry entry = stores.get(index);
        entry.store.getAllTileRegions(result -> {
            if (result.isError()) {
                String storeError = result.getError() == null
                    ? "Unknown tile-region error."
                    : result.getError().getMessage();
                String nextError = readError == null
                    ? storeError
                    : readError + "; " + storeError;
                loadOfflineRegions(stores, index + 1, regions, nextError, callback);
                return;
            }
            for (TileRegion region : result.getValue()) {
                OfflineRegionEntry existing = regions.get(region.getId());
                boolean isolated = entry.isolated || isOfflineRegionMarkedComplete(region.getId());
                if (existing == null || isolated) {
                    regions.put(region.getId(), new OfflineRegionEntry(region, isolated));
                }
            }
            loadOfflineRegions(stores, index + 1, regions, readError, callback);
        });
    }

    /**
     * Opens only a region downloaded on this device. The region is checked before any
     * view is shown, no online starting style is loaded, and Mapbox network access is
     * switched off until the map closes so only downloaded data is displayed.
     */
    private void initializeOffline(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            final Double minZoom;
            final Double maxZoom;
            try {
                minZoom = optionalCameraZoom(options, "minZoom");
                maxZoom = optionalCameraZoom(options, "maxZoom");
                if (minZoom != null && maxZoom != null && minZoom > maxZoom) {
                    throw new IllegalArgumentException("MAPBOX_INVALID_ZOOM_RANGE");
                }
            } catch (IllegalArgumentException error) {
                callback.error(errorCode(error, "MAPBOX_INVALID_ZOOM"));
                return;
            }
            final String regionId = options.optString("regionId", "").trim();
            if (regionId.isEmpty()) {
                callback.error("MAPBOX_REGION_ID_REQUIRED");
                return;
            }
            if (regionId.length() > 256) {
                callback.error("MAPBOX_INVALID_REGION_ID");
                return;
            }
            final String token = getAccessToken();
            if (token.isEmpty()) {
                callback.error("MAPBOX_TOKEN_MISSING");
                return;
            }

            if (!isOfflineRegionMarkedComplete(regionId)) {
                callback.error("MAPBOX_REGION_NOT_ISOLATED");
                return;
            }

            final long generation = sessionGeneration;
            try {
                final TileStore regionStore = offlineRegionTileStore(regionId);
                regionStore.getTileRegionGeometry(regionId, result ->
                    cordova.getActivity().runOnUiThread(() -> {
                        if (generation != sessionGeneration) {
                            callback.error("MAPBOX_OPERATION_CANCELLED");
                            return;
                        }
                        if (!result.isValue()) {
                            callback.error("MAPBOX_REGION_NOT_DOWNLOADED");
                            return;
                        }
                        openOfflineMapView(regionId, options, minZoom, maxZoom, token, regionStore, callback);
                    }));
            } catch (Throwable error) {
                callback.error(sanitizeError("MAPBOX_OFFLINE_MAP_INIT_FAILED", error));
            }
        });
    }

    private Cancelable coverageSubscription;

    // Clip in Mercator space before calling pixelForCoordinate. Offscreen
    // vertices can otherwise collapse into a single invalid screen point.
    private static double[] coveragePoint(Point p, double anchor) {
        double x = p.longitude() / 360;
        return new double[]{x + Math.rint(anchor - x), mercatorY(p.latitude())};
    }

    private static double side(double[] a, double[] b, double[] p) {
        return (b[0]-a[0])*(p[1]-a[1]) - (b[1]-a[1])*(p[0]-a[0]);
    }

    private static List<double[]> clipCoverage(List<double[]> ring, double[][] frame) {
        for (int i = 0; i < 4 && !ring.isEmpty(); i++) {
            double[] a = frame[i], b = frame[(i+1)%4];
            List<double[]> output = new ArrayList<>();
            double[] last = ring.get(ring.size()-1);
            double before = side(a, b, last);
            for (double[] current : ring) {
                double after = side(a, b, current);
                if ((before < 0) != (after < 0)) {
                    double t = before / (before-after);
                    output.add(new double[]{last[0]+t*(current[0]-last[0]), last[1]+t*(current[1]-last[1])});
                }
                if (after >= 0) output.add(current);
                before = after;
                last = current;
            }
            ring = output;
        }
        return ring;
    }

    private void installOfflineCoverage(MapView target, JSONArray polygons) throws JSONException {
        if (polygons == null) return; // Legacy single-style session.
        if (polygons.length() == 0 || polygons.length() > MAX_OFFLINE_REGIONS)
            throw new IllegalArgumentException("MAPBOX_INVALID_OFFLINE_AREA");
        List<Polygon> coverage = new ArrayList<>();
        for (int i = 0; i < polygons.length(); i++) {
            coverage.add(offlineAreaPolygon(new JSONObject().put("polygon", polygons.getJSONObject(i))));
        }
        View mask = new View(target.getContext()) {
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                if (getWidth() < 2 || getHeight() < 2) return;
                double w = getWidth() - 0.1, h = getHeight() - 0.1;
                double anchor = target.getMapboxMap().getCameraState().getCenter().longitude()/360;
                double[][] frame = new double[4][];
                for (int i = 0; i < 4; i++) {
                    ScreenCoordinate corner = new ScreenCoordinate(i == 1 || i == 2 ? w : 0.1, i >= 2 ? h : 0.1);
                    frame[i] = coveragePoint(target.getMapboxMap().coordinateForPixel(corner), anchor);
                }
                int checkpoint = canvas.save();
                // Subtract each polygon separately. Overlapping downloads stay transparent.
                for (Polygon polygon : coverage) {
                    android.graphics.Path path = new android.graphics.Path();
                    path.setFillType(android.graphics.Path.FillType.EVEN_ODD);
                    boolean valid = true;
                    for (List<Point> ring : polygon.coordinates()) {
                        boolean first = true;
                        List<double[]> projected = new ArrayList<>();
                        double origin = coveragePoint(ring.get(0), anchor)[0];
                        for (Point coordinate : ring) projected.add(coveragePoint(coordinate, origin));
                        for (double[] point : clipCoverage(projected, frame)) {
                            double lon = point[0] * 360;
                            double lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * point[1]))));
                            Point coordinate = Point.fromLngLat(lon - 360 * Math.floor((lon+180)/360), lat);
                            ScreenCoordinate pixel = target.getMapboxMap().pixelForCoordinate(coordinate);
                            float x = (float) pixel.getX(), y = (float) pixel.getY();
                            if (!Float.isFinite(x) || !Float.isFinite(y) || (x == -1 && y == -1)) { valid = false; break; }
                            if (first) path.moveTo(x, y); else path.lineTo(x, y);
                            first = false;
                        }
                        path.close();
                    }
                    if (valid) canvas.clipPath(path, android.graphics.Region.Op.DIFFERENCE);
                }
                canvas.drawColor(Color.WHITE);
                canvas.restoreToCount(checkpoint);
            }
        };
        mask.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // Keep the Mapbox ornaments above the mask and gestures on the map.
        target.addView(mask, Math.min(1, target.getChildCount()), new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        coverageSubscription = target.getMapboxMap().subscribeCameraChanged(event -> mask.postInvalidateOnAnimation());
    }

    private void openOfflineMapView(String regionId, JSONObject options, Double minZoom,
                                    Double maxZoom, String token, TileStore regionStore,
                                    CallbackContext callback) {
        try {
            MapboxOptions.setAccessToken(token);

            closeInternal();
            activeOfflineRegionStore = regionStore;
            activeOfflineRegionId = regionId;
            initialCameraMinZoom = minZoom;
            initialCameraMaxZoom = maxZoom;
            offlineRegionCameraBoundsActive = false;
            sessionCallbacks.add(callback);

            mapBehindWebView = true;

            rootView = new FrameLayout(cordova.getActivity());
            rootView.setBackgroundColor(Color.TRANSPARENT);
            rootView.setLayoutParams(layoutParamsFromOptions(options));

            // Keep offline rendering separate from the browsing cache, including during creation.
            OfflineSwitch.getInstance().setMapboxStackConnected(false);
            TileStore previousTileStore = MapboxMapsOptions.getTileStore();
            String previousDataPath = MapboxMapsOptions.getDataPath();
            try {
                MapboxMapsOptions.setTileStore(regionStore);
                MapboxMapsOptions.setDataPath(offlineRegionDataPath(regionId));
                MapInitOptions defaults = new MapInitOptions(cordova.getActivity());
                MapInitOptions initOptions = new MapInitOptions(
                    cordova.getActivity(),
                    defaults.getMapOptions(),
                    defaults.getPlugins(),
                    defaults.getCameraOptions(),
                    defaults.getTextureView(),
                    null
                );
                mapView = new MapView(cordova.getActivity(), initOptions);
            } finally {
                MapboxMapsOptions.setTileStore(previousTileStore);
                MapboxMapsOptions.setDataPath(previousDataPath);
            }

            if (minZoom != null || maxZoom != null) {
                CameraBoundsOptions.Builder bounds = new CameraBoundsOptions.Builder();
                if (minZoom != null) bounds.minZoom(minZoom);
                if (maxZoom != null) bounds.maxZoom(maxZoom);
                if (mapView.getMapboxMap().setBounds(bounds.build()).isError()) {
                    closeInternal();
                    callback.error("MAPBOX_ZOOM_BOUNDS_CONFLICT");
                    return;
                }
            }

            CompassPlugin compassPlugin =
                mapView.getPlugin(Plugin.MAPBOX_COMPASS_PLUGIN_ID);

            if (compassPlugin != null) {
                compassPlugin.setEnabled(false);
            }

            ScaleBarPlugin scaleBarPlugin =
                mapView.getPlugin(Plugin.MAPBOX_SCALEBAR_PLUGIN_ID);

            if (scaleBarPlugin != null) {
                scaleBarPlugin.setEnabled(false);
            }

            mapView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            ));

            installOfflineCoverage(mapView, options.optJSONArray("offlineCoverage"));
            rootView.addView(mapView);
            mapView.onStart();
            installMapClickListener();
            GesturesPlugin gestures =
mapView.getPlugin(Plugin.MAPBOX_GESTURES_PLUGIN_ID);

if (gestures != null) {
final long gestureGeneration = sessionGeneration;

moveGestureListener = new com.mapbox.maps.plugin.gestures.OnMoveListener() {
    @Override
    public void onMoveBegin(
            com.mapbox.android.gestures.MoveGestureDetector detector) {
        if (gestureGeneration == sessionGeneration) isCameraFollowingUser = false;
    }

    @Override
    public boolean onMove(
            com.mapbox.android.gestures.MoveGestureDetector detector) {
        return false;
    }

    @Override
    public void onMoveEnd(
            com.mapbox.android.gestures.MoveGestureDetector detector) {
    }
};
gestures.addOnMoveListener(moveGestureListener);

        scaleGestureListener = new com.mapbox.maps.plugin.gestures.OnScaleListener() {
                @Override
                public void onScaleBegin(
                        com.mapbox.android.gestures.StandardScaleGestureDetector detector) {
                    if (gestureGeneration == sessionGeneration) isCameraFollowingUser = false;
                }
        
                @Override
                public void onScale(
                        com.mapbox.android.gestures.StandardScaleGestureDetector detector) {
                    // No additional action needed.
                }
        
                @Override
                public void onScaleEnd(
                        com.mapbox.android.gestures.StandardScaleGestureDetector detector) {
                }
            };
        gestures.addOnScaleListener(scaleGestureListener);
}    

            if (!options.optBoolean("inline", false)) {
                Button closeButton = new Button(cordova.getActivity());
                closeButton.setText("Close");
                closeButton.setOnClickListener(view -> closeInternal());

                FrameLayout.LayoutParams buttonParams = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END
                );
                buttonParams.topMargin = 48;
                buttonParams.rightMargin = 24;
                closeButton.setLayoutParams(buttonParams);
                rootView.addView(closeButton);
            }

            addBehindWebView(rootView);

            final MapView opening = mapView;
            final long generation = sessionGeneration;
            if (opening.getWidth() > 0 && opening.getHeight() > 0) {
                showDownloadedRegion(regionId, options, callback);
                return;
            }
            class AwaitLayout implements View.OnLayoutChangeListener, Runnable {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                     int oldL, int oldT, int oldR, int oldB) {
                    if (r <= l || b <= t) return;
                    styleHandler.removeCallbacks(this);
                    v.removeOnLayoutChangeListener(this);
                    if (mapView == opening && generation == sessionGeneration)
                        showDownloadedRegion(regionId, options, callback);
                }

                @Override public void run() {
                    opening.removeOnLayoutChangeListener(this);
                    if (mapView == opening && generation == sessionGeneration) {
                        callback.error("MAPBOX_OFFLINE_LAYOUT_TIMEOUT");
                        closeInternal();
                    }
                }
            }
            AwaitLayout layout = new AwaitLayout();
            opening.addOnLayoutChangeListener(layout);
            styleHandler.postDelayed(layout, 10000L);
            opening.requestLayout();
        } catch (Throwable e) {
            callback.error(sanitizeError("MAPBOX_OFFLINE_MAP_INIT_FAILED", e));
            closeInternal();
        }
    }

    private String getAccessToken() {
        // Public runtime tokens are already bundled in config.xml. Read the
        // authoritative configuration on every initialization; never prefer an old cache.
        String token = preferences.getString("MAPBOX_ACCESS_TOKEN", "").trim();
        return MapboxSecurity.publicToken(token) ? token : "";
    }

    @Override
    protected void pluginInitialize() {
        super.pluginInitialize();
        // The plugin loads at app start (onload), so this runs even if no map is ever opened.
        clearLegacyCredentialCache();
    }

    /** Removes credentials cached by releases before the bundled public-token model. */
    private void clearLegacyCredentialCache() {
        Context context = cordova.getActivity();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            // Delete the file itself so later backups carry no copy of it.
            context.deleteSharedPreferences(LEGACY_CREDENTIAL_PREFS);
        } else {
            context.getSharedPreferences(LEGACY_CREDENTIAL_PREFS, Context.MODE_PRIVATE)
                .edit().clear().apply();
        }
    }

    private boolean styleAllowed(String style) {
        return MapboxSecurity.styleAllowed(style,
            preferences.getString("MAPBOX_ALLOWED_STYLE_HOSTS", "api.mapbox.com"));
    }

    private void setViewport(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (rootView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            rootView.setLayoutParams(layoutParamsFromOptions(options));
            rootView.requestLayout();
            callback.success();
        });
    }

    private void resizeMap(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (rootView == null || mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            int screenWidth = cordova.getActivity().getResources().getDisplayMetrics().widthPixels;
            int screenHeight = cordova.getActivity().getResources().getDisplayMetrics().heightPixels;
            int x = clamp(options.optInt("x", 0), -screenWidth, screenWidth);
            int y = clamp(options.optInt("y", 0), -screenHeight, screenHeight);
            int width = clamp(options.optInt("width", 1), 1, screenWidth);
            int height = clamp(options.optInt("height", 1), 1, screenHeight);

            ViewGroup parent = mapHostParent();
            int[] webViewOffset = parent == null
                ? new int[] {0, 0}
                : webViewOffsetInParent(parent);
            int nativeX = x + webViewOffset[0];
            int nativeY = y + webViewOffset[1];

            FrameLayout.LayoutParams params;
            ViewGroup.LayoutParams currentParams = rootView.getLayoutParams();

            if (currentParams instanceof FrameLayout.LayoutParams) {
                params = (FrameLayout.LayoutParams) currentParams;
            } else {
                params = new FrameLayout.LayoutParams(width, height);
            }

            params.width = width;
            params.height = height;
            params.leftMargin = nativeX;
            params.topMargin = nativeY;
            rootView.setLayoutParams(params);

            FrameLayout.LayoutParams mapParams =
                new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                );
            mapView.setLayoutParams(mapParams);

            rootView.requestLayout();
            mapView.requestLayout();
            callback.success();
        });
    }

   private void setTouchableRects(JSONArray args, CallbackContext callback) {
    runForSession(() -> {
        touchableRects.clear();

        JSONArray rects = args.optJSONArray(0);

        if (rects == null || rects.length() == 0) {
            callback.success();
            return;
        }

        int maxRects = 256;

        if (rects.length() > maxRects) {
            callback.error(
                "MAPBOX_TOO_MANY_TOUCH_REGIONS"
            );
            return;
        }

        for (int i = 0; i < rects.length(); i++) {
            JSONObject rect = rects.optJSONObject(i);

            if (rect == null) {
                continue;
            }

            double x = rect.optDouble("x", 0.0);
            double y = rect.optDouble("y", 0.0);
            double width = rect.optDouble("width", 0.0);
            double height = rect.optDouble("height", 0.0);

            if (width <= 0 || height <= 0) {
                continue;
            }
            
            // Rectangles are WebView-local native pixels (CSS viewport coordinates * DPR).
            touchableRects.add(
                new TouchRect(x, y, width, height)
            );
        }

        callback.success();
    });
}
    private void setCamera(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            Point currentCenter = mapView.getMapboxMap().getCameraState().getCenter();
            double setCamLat = options.optDouble("latitude", currentCenter.latitude());
            double setCamLng = options.optDouble("longitude", currentCenter.longitude());
            if (!isValidLatitude(setCamLat) || !isValidLongitude(setCamLng)) {
                callback.error("MAPBOX_INVALID_COORDINATES");
                return;
            }

            mapView.getMapboxMap().setCamera(new CameraOptions.Builder()
                .center(Point.fromLngLat(setCamLng, setCamLat))
                .zoom(finiteOption(options, "zoom", mapView.getMapboxMap().getCameraState().getZoom()))
                .bearing(finiteOption(options, "bearing", mapView.getMapboxMap().getCameraState().getBearing()))
                .pitch(finiteOption(options, "pitch", mapView.getMapboxMap().getCameraState().getPitch()))
                .build());

            callback.success();
        });
    }

    private void flyTo(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            Point currentCenter = mapView.getMapboxMap().getCameraState().getCenter();
            double flyLat = options.optDouble("latitude", currentCenter.latitude());
            double flyLng = options.optDouble("longitude", currentCenter.longitude());
            if (!isValidLatitude(flyLat) || !isValidLongitude(flyLng)) {
                callback.error("MAPBOX_INVALID_COORDINATES");
                return;
            }

            CameraAnimationsPlugin cameraAnimations = mapView.getPlugin(Plugin.MAPBOX_CAMERA_PLUGIN_ID);
            if (cameraAnimations == null) {
                callback.error("MAPBOX_CAMERA_ANIMATION_UNAVAILABLE");
                return;
            }

            CameraOptions cameraOptions = new CameraOptions.Builder()
                .center(Point.fromLngLat(flyLng, flyLat))
                .zoom(finiteOption(options, "zoom", mapView.getMapboxMap().getCameraState().getZoom()))
                .bearing(finiteOption(options, "bearing", mapView.getMapboxMap().getCameraState().getBearing()))
                .pitch(finiteOption(options, "pitch", mapView.getMapboxMap().getCameraState().getPitch()))
                .build();

            MapAnimationOptions.Builder animationOptions = new MapAnimationOptions.Builder();
            if (options.has("duration")) {
                animationOptions.duration(Math.max(0L, Math.min(options.optLong("duration", 2000L), MAX_ANIMATION_MS)));
            }

            cameraAnimations.flyTo(cameraOptions, animationOptions.build(), null);
            callback.success();
        });
    }

    private void enableUserLocation(CallbackContext callback) {
        runForSession(() -> {
            LocationComponentPlugin location =
                readyLocationComponent(callback, "MAPBOX_MAP_NOT_INITIALIZED");
            if (location == null) return;

            if (smoothedLocationProvider == null) {
                smoothedLocationProvider =
                    new SmoothedLocationProvider();
            }

            location.setLocationProvider(smoothedLocationProvider);
            location.setPuckBearing(PuckBearing.HEADING);
            location.setPuckBearingEnabled(true);
            location.setEnabled(true);

            isUserLocationEnabled = true;
            ensureLocationUpdates(new LocationStartCallback() {
                public void ready() {
                    updateInitialUserLocation(latestRecenterLocation);
                    showFilteredUserLocation();
                    fireTrackingStatusChanged();
                    callback.success();
                }
                public void failed(String message) { callback.error(message); }
            });
        });
    }

    private boolean hasPermission(String permission) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }

        return cordova.getActivity().checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    protected boolean hasLocationPermission() {
        return hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            || hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    /**
     * The location component when the map is ready and location is permitted;
     * otherwise reports why to the callback and returns null.
     */
    private LocationComponentPlugin readyLocationComponent(CallbackContext callback, String notInitialized) {
        if (mapView == null) {
            callback.error(notInitialized);
            return null;
        }
        if (!hasLocationPermission()) {
            callback.error("MAPBOX_LOCATION_PERMISSION_DENIED");
            return null;
        }
        LocationComponentPlugin location = mapView.getPlugin(Plugin.MAPBOX_LOCATION_COMPONENT_PLUGIN_ID);
        if (location == null) {
            callback.error("MAPBOX_LOCATION_COMPONENT_UNAVAILABLE");
        }
        return location;
    }

    private void setDeviceHeadingEnabled(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            LocationComponentPlugin location =
                readyLocationComponent(callback, "MAPBOX_MAP_NOT_INITIALIZED");
            if (location == null) return;

            boolean enabled = options.optBoolean("enabled", true);
            location.setEnabled(true);
            location.setPuckBearing(PuckBearing.HEADING);
            location.setPuckBearingEnabled(enabled);

            isDeviceHeadingEnabled = enabled;
            fireTrackingStatusChanged();

            callback.success();
        });
    }

    private void setHeadingFollowMode(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            boolean enabled = options.optBoolean("enabled", true);

            if (!enabled) {
                stopHeadingFollowMode();
                callback.success();
                return;
            }

            startHeadingFollowMode(callback);
        });
    }

    private void startHeadingFollowMode(CallbackContext callback) {
        stopHeadingFollowMode();

        sensorManager = (SensorManager) cordova.getActivity().getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager == null) {
            callback.error("MAPBOX_SENSOR_MANAGER_UNAVAILABLE");
            return;
        }

        Sensor rotationVectorSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (rotationVectorSensor == null) {
            callback.error("MAPBOX_HEADING_SENSOR_UNAVAILABLE");
            return;
        }

        final long headingGeneration = sessionGeneration;
        headingSensorListener = new SensorEventListener() {
            @Override
            public void onSensorChanged(SensorEvent event) {
                if (headingGeneration != sessionGeneration || this != headingSensorListener) return;
                if (mapView == null || event.sensor.getType() != Sensor.TYPE_ROTATION_VECTOR) {
                    return;
                }

                SensorManager.getRotationMatrixFromVector(headingRotationMatrix, event.values);
                SensorManager.getOrientation(headingRotationMatrix, headingOrientationValues);

                double bearing = Math.toDegrees(headingOrientationValues[0]);
                if (bearing < 0) {
                    bearing += 360.0;
                }

                long now = System.currentTimeMillis();
                if (now - lastHeadingUpdateMs < 80L) {
                    return;
                }

                if (lastHeadingBearing >= 0.0) {
                    double diff = Math.abs(bearing - lastHeadingBearing);
                    diff = Math.min(diff, 360.0 - diff);

                    if (diff < 1.5) {
                        return;
                    }

                    bearing = lastHeadingBearing + shortestBearingDelta(lastHeadingBearing, bearing) * 0.25;
                    if (bearing < 0.0) {
                        bearing += 360.0;
                    } else if (bearing >= 360.0) {
                        bearing -= 360.0;
                    }
                }

                lastHeadingBearing = bearing;
                lastHeadingUpdateMs = now;

                final double cameraBearing = bearing;
                runForSession(() -> {
                    if (mapView != null) {
                        mapView.getMapboxMap().setCamera(new CameraOptions.Builder()
                            .bearing(cameraBearing)
                            .build());
                    }
                });
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {
            }
        };

        sensorManager.registerListener(
            headingSensorListener,
            rotationVectorSensor,
            SensorManager.SENSOR_DELAY_UI
        );

        isHeadingFollowModeEnabled = true;
        fireTrackingStatusChanged();

        callback.success();
    }

    private void stopHeadingFollowMode() {
        if (sensorManager != null && headingSensorListener != null) {
            sensorManager.unregisterListener(headingSensorListener);
        }

        headingSensorListener = null;
        lastHeadingBearing = -1.0;
        lastHeadingUpdateMs = 0L;
        isHeadingFollowModeEnabled = false;
        fireTrackingStatusChanged();
    }

    private double shortestBearingDelta(double from, double to) {
        return (to - from + 540.0) % 360.0 - 180.0;
    }

    private void setUserTrackingEnabled(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            boolean enabled = options.optBoolean("enabled", true);
            if (!enabled) {
                stopUserTracking();
                callback.success();
                return;
            }

            if (!applyTrackingProfile(options, callback)) return;
            startUserTracking(callback);
        });
    }

    /**
     * Reads the optional trackingProfile ("walking", "cycling" or "driving") and applies
     * its thresholds. Absent keeps the current profile; anything else is an error.
     */
    private boolean applyTrackingProfile(JSONObject options, CallbackContext callback) {
        if (options == null || !options.has("trackingProfile") || options.isNull("trackingProfile")) {
            return true;
        }
        String name = options.optString("trackingProfile", "");
        if (!LocationJitterFilter.isKnownProfile(name)) {
            callback.error("MAPBOX_INVALID_TRACKING_PROFILE");
            return false;
        }
        locationFilter.setProfile(LocationJitterFilter.profileNamed(name));
        return true;
    }

    /** Milliseconds on the clock fixes are stamped with (time since boot, never adjusted). */
    private static long elapsedNowMs() {
        return android.os.SystemClock.elapsedRealtimeNanos() / 1_000_000L;
    }

    private static LocationJitterFilter.Fix toFilterFix(Location location) {
        double speed = location.hasSpeed() ? location.getSpeed() : Double.NaN;
        double speedAccuracy = Double.NaN;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy()) {
            speedAccuracy = location.getSpeedAccuracyMetersPerSecond();
        }
        return new LocationJitterFilter.Fix(
            location.getLatitude(),
            location.getLongitude(),
            location.hasAccuracy() ? location.getAccuracy() : Double.NaN,
            speed,
            speedAccuracy,
            location.getElapsedRealtimeNanos() / 1_000_000L
        );
    }

    /** Runs one fix through the filter and moves the dot, camera target and path from the result. */
    private void handleFilteredLocation(Location location) {
        lastRawLocation = new Location(location);
        LocationJitterFilter.Result filtered = locationFilter.process(toFilterFix(location), elapsedNowMs());
        lastFilteredSpeedMps = filtered.speedMps;
        lastFixMoving = filtered.moving;

        if (Log.isLoggable(LOCATION_LOG_TAG, Log.DEBUG)) {
            Log.d(LOCATION_LOG_TAG, String.format(java.util.Locale.US,
                "%s acc=%.1f speed=%s moving=%b record=%b segment=%b profile=%s",
                filtered.decision.code,
                location.hasAccuracy() ? location.getAccuracy() : -1f,
                location.hasSpeed() ? String.format(java.util.Locale.US, "%.2f", location.getSpeed()) : "-",
                filtered.moving, filtered.record, filtered.startSegment,
                locationFilter.profile().name));
        }

        if (filtered.moveDisplay) {
            smoothedTrackingPoint = Point.fromLngLat(filtered.displayLongitude, filtered.displayLatitude);
            showFilteredUserLocation();
        }
        if (filtered.record) {
            recordPathPoint(filtered.recordLatitude, filtered.recordLongitude, filtered.startSegment);
        }
    }

    /** Puts the filtered position on the dot. Raw fixes never reach it directly. */
    private void showFilteredUserLocation() {
        if (!isUserLocationEnabled || smoothedLocationProvider == null || smoothedTrackingPoint == null) return;
        final Point point = smoothedTrackingPoint;
        final SmoothedLocationProvider provider = smoothedLocationProvider;
        runForSession(() -> {
            if (mapView != null && smoothedLocationProvider == provider) provider.updateLocation(point);
        });
    }

    /** Adds one filtered point to the live path, starting a new segment after a GPS gap. */
    private void recordPathPoint(double latitude, double longitude, boolean startSegment) {
        if (!isUserTrackingEnabled || !isPathTrackingActive || isPathTrackingPaused) return;
        if (pathPoints.size() >= MapboxSecurity.MAX_POINTS) {
            stopUserTracking(); // Keep the recording available to stopPathTracking().
            return;
        }
        if (startSegment) startNewPathSegment();
        appendPathPoint(Point.fromLngLat(longitude, latitude));
    }

    private void appendPathPoint(Point point) {
        if (currentSegment == null) currentSegment = new ArrayList<>();
        pathPoints.add(point);
        currentSegment.add(point);
        runForSession(() -> {
            if (mapView != null) updatePathAnnotation();
        });
    }

    /**
     * Ends the live segment and opens a new one, exactly as pause followed by continue
     * does, so a GPS gap is drawn as a break instead of a straight line through buildings.
     */
    private void startNewPathSegment() {
        if (currentSegment == null) {
            currentSegment = new ArrayList<>();
            return;
        }
        if (currentSegment.isEmpty()) return;
        if (currentSegmentAnnotation != null) {
            pathAnnotations.add(currentSegmentAnnotation);
            currentSegmentAnnotation = null;
        }
        pathSegments.add(currentSegment);
        currentSegment = new ArrayList<>();
    }

    /** Starts a new or resumed segment at the user's last trusted position, if it is recent. */
    private void seedPathSegment() {
        double[] seed = locationFilter.seedPoint(elapsedNowMs());
        if (seed == null || currentSegment == null || !currentSegment.isEmpty()) return;
        if (pathPoints.size() >= MapboxSecurity.MAX_POINTS) return;
        appendPathPoint(Point.fromLngLat(seed[1], seed[0]));
    }

    /** Adds the user's real end point when recording pauses or stops, if it was not recorded yet. */
    private void appendPathFinishPoint() {
        if (currentSegment == null || currentSegment.isEmpty()) return;
        if (pathPoints.size() >= MapboxSecurity.MAX_POINTS) return;
        double[] end = locationFilter.finishPoint();
        if (end == null) return;
        locationFilter.markFinishRecorded();
        Point point = Point.fromLngLat(end[1], end[0]);
        pathPoints.add(point);
        currentSegment.add(point);
        updatePathAnnotation();
    }

    private void startUserTracking(CallbackContext callback) {
        final long request = ++trackingRequestGeneration;
        ensureLocationUpdates(new LocationStartCallback() {
            public void ready() {
                if (request != trackingRequestGeneration) {
                    callback.error("MAPBOX_LOCATION_REQUEST_CANCELLED");
                    return;
                }
                isUserTrackingEnabled = true;
                isCameraFollowingUser = true;
                startCameraFollow();
                fireTrackingStatusChanged();
                callback.success();
            }
            public void failed(String message) { callback.error(message); }
        });
    }

    private CallbackContext availabilityCallback;
    private boolean mapPaused;
    private boolean observingAvailability;
    private void observeAvailability() {
        if (observingAvailability) return;
        IntentFilter filter = new IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION);
        filter.addAction(LocationManager.MODE_CHANGED_ACTION);
        try {
            cordova.getActivity().registerReceiver(availabilityReceiver, filter);
            observingAvailability = true;
        } catch (RuntimeException unavailable) {
            Log.w("MapboxPlugin", "Checking location on resume without provider broadcasts");
        }
    }
    private Boolean lastAvailability;
    private final BroadcastReceiver availabilityReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            publishLocationAvailability();
        }
    };

    protected void publishLocationAvailability() {
        if (mapView == null || availabilityCallback == null) return;
        String problem = locationServiceProblem();
        boolean available = problem == null;
        // Invalidate a stopped provider immediately, but start the next fix only
        // after the map resumes. Settings can emit both broadcasts while paused.
        if (available && mapPaused) return;
        if (lastAvailability != null && lastAvailability == available) return;
        lastAvailability = available;
        if (!available && fusedLocationCallback != null) {
            stopSharedLocationUpdates(problem);
        }
        JSONObject payload = new JSONObject();
        try { payload.put("available", available); }
        catch (JSONException error) { return; }
        sendKeepCallback(availabilityCallback, payload);
    }

    protected String locationServiceProblem() {
        if (!hasLocationPermission()) return "MAPBOX_LOCATION_PERMISSION_DENIED";
        LocationManager manager = (LocationManager) cordova.getActivity().getSystemService(Context.LOCATION_SERVICE);
        if (manager == null) return "MAPBOX_LOCATION_SERVICE_UNAVAILABLE";
        if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
                && !manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            return "MAPBOX_LOCATION_DISABLED";
        }
        return null;
    }

    private void ensureLocationUpdates(LocationStartCallback callback) {
        String problem = locationServiceProblem();
        if (problem != null) { callback.failed(problem); return; }
        if (locationSubscriptionReady) { callback.ready(); return; }
        locationStartCallbacks.add(callback);
        if (fusedLocationCallback != null) return;
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(cordova.getActivity());
        final long trackingGeneration = sessionGeneration;
        fusedLocationCallback = new LocationCallback() {
            @Override
            public void onLocationResult(LocationResult locationResult) {
                if (locationResult == null
                        || locationResult.getLocations() == null
                        || locationResult.getLocations().isEmpty()) {
                    return;
                }

                if (trackingGeneration != sessionGeneration || fusedLocationCallback != this) return;

                for (Location location : locationResult.getLocations()) {
                    if (mapView == null || location == null) {
                        continue;
                    }

                    // One filtered stream feeds the dot, the camera, the path and JS.
                    handleFilteredLocation(location);
                    sendLocationAccuracyUpdate(location);

                    // Recentering uses its own, looser rule: any fresh fix, so the button
                    // still works indoors. It never moves the dot or the path.
                    if (!isUsableRecenterLocation(location)) continue;
                    if (latestRecenterLocation != null && location.getElapsedRealtimeNanos()
                            <= latestRecenterLocation.getElapsedRealtimeNanos()) continue;
                    latestRecenterLocation = new Location(location);
                    recenterTimedOut = false;
                    updateInitialUserLocation(location);
                    if (moveToCurrentLocationCallback != null) {
                        completeMoveToCurrentLocation(new Location(location));
                    }
                }
            }
        };

        final LocationCallback subscription = fusedLocationCallback;
        subscriptionTimeout = () -> {
            if (trackingGeneration == sessionGeneration && fusedLocationCallback == subscription
                    && !locationSubscriptionReady) {
                stopSharedLocationUpdates("MAPBOX_LOCATION_START_TIMEOUT");
            }
        };
        locationWaitHandler.postDelayed(subscriptionTimeout, LOCATION_WAIT_MS);
        try {
            // Fine granularity needs the precise-location permission; with "approximate"
            // only, ask at the permission level instead of failing.
            LocationRequest request = new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
                .setMinUpdateIntervalMillis(1000L)
                .setGranularity(hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    ? Granularity.GRANULARITY_FINE
                    : Granularity.GRANULARITY_PERMISSION_LEVEL)
                .setWaitForAccurateLocation(true)
                .build();
            fusedLocationClient.requestLocationUpdates(request, subscription, Looper.getMainLooper())
                .addOnSuccessListener(ignored -> {
                    if (trackingGeneration != sessionGeneration || fusedLocationCallback != subscription) {
                        // Registration may finish after teardown. Remove that exact listener.
                        LocationServices.getFusedLocationProviderClient(cordova.getActivity())
                            .removeLocationUpdates(subscription);
                        return;
                    }
                    locationSubscriptionReady = true;
                    locationWaitHandler.removeCallbacks(subscriptionTimeout);
                    subscriptionTimeout = null;
                    List<LocationStartCallback> waiting = new ArrayList<>(locationStartCallbacks);
                    locationStartCallbacks.clear();
                    for (LocationStartCallback pending : waiting) pending.ready();
                })
                .addOnFailureListener(error -> {
                    if (trackingGeneration != sessionGeneration || fusedLocationCallback != subscription) return;
                    Log.w("MapboxPlugin", "Location subscription failed", error);
                    stopSharedLocationUpdates("MAPBOX_LOCATION_SUBSCRIPTION_FAILED");
                });
        } catch (SecurityException error) {
            stopSharedLocationUpdates("MAPBOX_LOCATION_PERMISSION_DENIED");
        }
    }

    private void stopSharedLocationUpdates(String reason) {
        LocationCallback old = fusedLocationCallback;
        fusedLocationCallback = null;
        locationSubscriptionReady = false;
        recenterTimedOut = false;
        if (subscriptionTimeout != null) locationWaitHandler.removeCallbacks(subscriptionTimeout);
        subscriptionTimeout = null;
        if (old != null && fusedLocationClient != null) {
            try { fusedLocationClient.removeLocationUpdates(old); }
            catch (SecurityException ignored) { }
        }
        latestRecenterLocation = null;
        resetLocationFilter();
        List<LocationStartCallback> waiting = new ArrayList<>(locationStartCallbacks);
        locationStartCallbacks.clear();
        for (LocationStartCallback pending : waiting) pending.failed(reason);
        if (moveToCurrentLocationCallback != null) {
            CallbackContext pending = moveToCurrentLocationCallback;
            cancelMoveToCurrentLocation();
            pending.error(reason);
        }
    }

    private void resetLocationFilter() {
        locationFilter.reset();
        smoothedTrackingPoint = null;
        lastRawLocation = null;
        lastFilteredSpeedMps = 0.0;
        lastFixMoving = false;
        lastReportedGpsStatus = null;
    }

    private void stopUserTracking() {
        stopCameraFollow();
        trackingRequestGeneration++;
        // Stopping camera/path tracking must not stop the visible puck's stream, and the
        // filter keeps its position so the dot does not jump when tracking restarts.
        isUserTrackingEnabled = false;
        fireTrackingStatusChanged();
    }

    private void startCameraFollow() {
        cameraFollowHandler.removeCallbacks(cameraFollowRunnable);
        cameraFollowRunnable = new Runnable() {
            @Override
            public void run() {
                if (mapView != null
                        && isUserTrackingEnabled
                        && isCameraFollowingUser
                        && !isRecenterAnimating
                        && smoothedTrackingPoint != null) {
                    Point target = smoothedTrackingPoint;
                    boolean moved = lastCameraFollowTarget == null
                        || Math.abs(
                            target.latitude()
                            - lastCameraFollowTarget.latitude()) > 1e-9
                        || Math.abs(
                            target.longitude()
                            - lastCameraFollowTarget.longitude()) > 1e-9;
                    if (moved) {
                        CameraOptions cameraOptions =
                            new CameraOptions.Builder()
                                .center(target)
                                .build();
                        CameraAnimationsPlugin cameraAnimations =
                            mapView.getPlugin(
                                Plugin.MAPBOX_CAMERA_PLUGIN_ID
                            );
                        if (cameraAnimations != null) {
                            cameraAnimations.easeTo(
                                cameraOptions,
                                new MapAnimationOptions.Builder()
                                    .duration(CAMERA_FOLLOW_DURATION_MS)
                                    .build(),
                                null
                            );
                        } else {
                            mapView.getMapboxMap()
                                .setCamera(cameraOptions);
                        }
                        lastCameraFollowTarget = target;
                    }
                }
                if (isUserTrackingEnabled) {
                    cameraFollowHandler.postDelayed(
                        this,
                        CAMERA_FOLLOW_INTERVAL_MS
                    );
                }
            }
        };
        cameraFollowHandler.postDelayed(cameraFollowRunnable, 0L);
    }

    /**
     * Runs a recenter flight and holds the camera-follow ticker at bay until it
     * settles. Mapbox cancels any in-flight high-level animation when a new one
     * starts, so the ticker would otherwise interrupt the flight a quarter of
     * the way in. A superseded flight fires onAnimationCancel on its own
     * listener, so the generation check keeps that stale callback from
     * releasing the guard while the newer flight is still running.
     */
    private void runRecenterAnimation(
        CameraOptions cameraOptions,
        MapAnimationOptions animationOptions
    ) {
        final int generation = ++recenterAnimationGeneration;
        isRecenterAnimating = true;

        CameraAnimationsPlugin cameraAnimations = mapView.getPlugin(
            Plugin.MAPBOX_CAMERA_PLUGIN_ID
        );
        if (cameraAnimations == null) {
            mapView.getMapboxMap().setCamera(cameraOptions);
            isRecenterAnimating = false;
            return;
        }

        cameraAnimations.flyTo(
            cameraOptions,
            animationOptions,
            new Animator.AnimatorListener() {
                @Override
                public void onAnimationStart(Animator animation) {
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (generation == recenterAnimationGeneration) {
                        isRecenterAnimating = false;
                    }
                }

                @Override
                public void onAnimationCancel(Animator animation) {
                    if (generation == recenterAnimationGeneration) {
                        isRecenterAnimating = false;
                    }
                }

                @Override
                public void onAnimationRepeat(Animator animation) {
                }
            }
        );
    }

    private void stopCameraFollow() {
        cameraFollowHandler.removeCallbacksAndMessages(null);
        lastCameraFollowTarget = null;
        isRecenterAnimating = false;
    }

    private void moveToCurrentLocation(JSONObject options, CallbackContext callback) {
        isCameraFollowingUser = true;    
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            moveToCurrentLocationZoomSet = options.has("zoom");
            moveToCurrentLocationZoom = finiteOption(options, "zoom", 0.0);

            if (!hasLocationPermission()) {
                callback.error("MAPBOX_LOCATION_PERMISSION_DENIED");
                return;
            }

            startMoveToCurrentLocation(callback);
        });
    }

    private String recenterLocationProblem(Location location) {
        if (location == null) return "MAPBOX_LOCATION_FIX_INVALID";
        if (!isValidLatitude(location.getLatitude()) || !isValidLongitude(location.getLongitude())) {
            return "MAPBOX_LOCATION_FIX_INVALID";
        }
        if (!location.hasAccuracy()) return "MAPBOX_LOCATION_FIX_INVALID";
        if (!Float.isFinite(location.getAccuracy()) || location.getAccuracy() < 0) {
            return "MAPBOX_LOCATION_FIX_INVALID";
        }
        long fixNanos = location.getElapsedRealtimeNanos();
        if (fixNanos <= 0) return "MAPBOX_LOCATION_FIX_INVALID";
        long ageNanos = android.os.SystemClock.elapsedRealtimeNanos() - fixNanos;
        if (ageNanos < 0) return "MAPBOX_LOCATION_FIX_INVALID";
        if (ageNanos > MAX_LOCATION_AGE_MS * 1_000_000L) {
            return "MAPBOX_LOCATION_FIX_INVALID";
        }
        return null;
    }

    private boolean isUsableRecenterLocation(Location location) {
        return recenterLocationProblem(location) == null;
    }

    /**
     * Records the accuracy of a fresh fix and refreshes the dot from the jitter filter.
     * The dot itself only ever shows the filtered position, never this raw fix.
     */
    private void updateInitialUserLocation(Location location) {
        if (isUserLocationEnabled && smoothedLocationProvider != null && isUsableRecenterLocation(location)) {
            // Preserve the reported accuracy; an approximate position is not a precise fix.
            currentLocationAccuracy = location.getAccuracy();
            currentLocationAccuracyLabel = getAccuracyLabel(currentLocationAccuracy);
            showFilteredUserLocation();
        }
    }

    private void startMoveToCurrentLocation(CallbackContext callback) {
        if (moveToCurrentLocationCallback != null) moveToCurrentLocationCallback.error("MAPBOX_LOCATION_REQUEST_SUPERSEDED");
        unregisterMoveToCurrentLocation();
        String problem = locationServiceProblem();
        if (problem != null) { cancelMoveToCurrentLocation(); callback.error(problem); return; }
        // A successful registration alone does not guarantee fixes after Settings.
        // Let a late fix recover normally, or renew the stream on the next retry.
        if (recenterTimedOut && locationSubscriptionReady) {
            stopSharedLocationUpdates("MAPBOX_LOCATION_TIMEOUT");
        }
        moveToCurrentLocationCallback = callback;
        final long generation = sessionGeneration;
        recenterTimeout = () -> {
            if (generation != sessionGeneration || moveToCurrentLocationCallback != callback) return;
            String currentProblem = locationServiceProblem();
            recenterTimedOut = currentProblem == null;
            cancelMoveToCurrentLocation();
            callback.error(currentProblem != null ? currentProblem
                : "MAPBOX_LOCATION_TIMEOUT");
        };
        locationWaitHandler.postDelayed(recenterTimeout, LOCATION_WAIT_MS);
        ensureLocationUpdates(new LocationStartCallback() {
            public void ready() {
                if (generation != sessionGeneration || moveToCurrentLocationCallback != callback) return;
                if (isUsableRecenterLocation(latestRecenterLocation)) {
                    completeMoveToCurrentLocation(new Location(latestRecenterLocation));
                }
                // Otherwise the shared stream completes this request on its next valid fix.
            }
            public void failed(String message) {
                if (generation != sessionGeneration || moveToCurrentLocationCallback != callback) return;
                cancelMoveToCurrentLocation();
                callback.error(message);
            }
        });
    }

    private void completeMoveToCurrentLocation(Location location) {
        updateInitialUserLocation(location);
        currentLocationAccuracy =
            location.hasAccuracy() ? location.getAccuracy() : -1f;
        currentLocationAccuracyLabel =
            getAccuracyLabel(currentLocationAccuracy);

        // Center where the dot is, so the map does not land beside it. Before the filter
        // trusts a position (or after GPS is lost) use the fresh fix itself.
        final Point dot = smoothedTrackingPoint;
        final boolean centerOnDot = dot != null && locationFilter.hasGoodFix()
            && !LocationJitterFilter.STATUS_LOST.equals(locationFilter.gpsStatus(elapsedNowMs()));
        final double latitude = centerOnDot ? dot.latitude() : location.getLatitude();
        final double longitude = centerOnDot ? dot.longitude() : location.getLongitude();

        if (!isValidLatitude(latitude) || !isValidLongitude(longitude)) {
            if (moveToCurrentLocationCallback != null) {
                moveToCurrentLocationCallback.error(
                    "MAPBOX_INVALID_COORDINATES"
                );
            }
            cancelMoveToCurrentLocation();
            return;
        }

        if (moveToCurrentLocationCallback == null) {
            return;
        }

        final CallbackContext pendingCallback = moveToCurrentLocationCallback;
        final boolean applyZoom = moveToCurrentLocationZoomSet;
        final double zoom = moveToCurrentLocationZoom;

        moveToCurrentLocationCallback = null;
        cancelMoveToCurrentLocation();

        runForSession(() -> {
            if (mapView != null) {
                CameraOptions.Builder cameraBuilder = new CameraOptions.Builder()
                    .center(Point.fromLngLat(longitude, latitude));
                if (applyZoom) {
                    cameraBuilder.zoom(zoom);
                }
                CameraOptions cameraOptions = cameraBuilder.build();
                runRecenterAnimation(
                    cameraOptions,
                    new MapAnimationOptions.Builder()
                        .duration(RECENTER_ANIMATION_DURATION_MS)
                        .build()
                );
                // Seed the follow target so the first tick after the
                // flight lands does not issue a redundant camera move.
                lastCameraFollowTarget = cameraOptions.getCenter();
            }

            JSONObject result = new JSONObject();
            try {
                result.put("latitude", latitude);
                result.put("longitude", longitude);
                result.put("accuracy", currentLocationAccuracy);
                result.put("accuracyLabel", currentLocationAccuracyLabel);
                pendingCallback.success(result);
            } catch (JSONException e) {
                pendingCallback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
            }
        });
    }

    private String getAccuracyLabel(float accuracy) {
        if (accuracy < 0) {
            return "Unknown";
        } else if (accuracy <= VERY_ACCURATE_METERS) {
            return "Very accurate";
        } else if (accuracy <= ACCURATE_METERS) {
            return "Accurate";
        } else if (accuracy <= MODERATE_METERS) {
            return "Moderately";
        } else if (accuracy <= LOW_METERS) {
            return "Low";
        } else {
            return "Poor";
        }
    }

    private void unregisterMoveToCurrentLocation() {
        if (recenterTimeout != null) locationWaitHandler.removeCallbacks(recenterTimeout);
        recenterTimeout = null;
        moveToCurrentLocationCallback = null;
    }

    private void cancelMoveToCurrentLocation() {
        unregisterMoveToCurrentLocation();
        moveToCurrentLocationZoom = 0.0;
        moveToCurrentLocationZoomSet = false;
    }

    private void downloadOfflineRegion(JSONObject options, CallbackContext callback) {
        sendOfflineProgress("started", 0, 100);
        runForSession(() -> {
            try {
                sendOfflineProgress("native-entered", 0, 100);

                if (mapView == null) {
                    callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                    return;
                }

                // Optional area (bounds or GeoJSON polygon) instead of centre + radius.
                final Polygon area;
                try {
                    area = offlineAreaPolygon(options);
                } catch (IllegalArgumentException e) {
                    callback.error(errorCode(e, "MAPBOX_INVALID_OFFLINE_AREA"));
                    return;
                }

                double latitude = options.optDouble("latitude", 0.0);
                double longitude = options.optDouble("longitude", 0.0);
                if (area != null) {
                    double[] box = polygonBounds(area);
                    longitude = (box[0] + box[2]) / 2.0;
                    latitude = (box[1] + box[3]) / 2.0;
                }

                if (!isValidLatitude(latitude) || !isValidLongitude(longitude)) {
                    callback.error("MAPBOX_INVALID_COORDINATES");
                    return;
                }

                double radiusKm = area != null ? 0.0 : options.optDouble("radiusKm", 10.0);
                double minZoom = options.optDouble("minZoom", 10.0);
                double maxZoom = options.optDouble("maxZoom", 16.0);
                String styleUrl = options.optString("styleUrl", Style.MAPBOX_STREETS);
                if (!styleAllowed(styleUrl)) {
                    callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED");
                    return;
                }
                String regionId = options.optString(
                    "regionId",
                    area != null
                        ? "offline-area-" + System.currentTimeMillis()
                        : "offline-" + Math.round(latitude * 100000.0) + "-" + Math.round(longitude * 100000.0)
                );

                startOfflineDownload(
                    options.optJSONArray("styleUrls"), regionId,
                    latitude,
                    longitude,
                    radiusKm,
                    minZoom,
                    maxZoom,
                    styleUrl,
                    area,
                    options.optBoolean("wifiOnly", false),
                    callback
                );
            } catch (Throwable e) {
                callback.error(sanitizeError("MAPBOX_DOWNLOAD_START_FAILED", e));
            }
        });
    }

    private void downloadOfflineRegionForRect(JSONObject options, CallbackContext callback) {
        sendOfflineProgress("started", 0, 100);
        runForSession(() -> {
            try {
                sendOfflineProgress("native-entered", 0, 100);

                if (mapView == null) {
                    callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                    return;
                }

                double[] rect = offlineRect(options);
                if (rect == null) {
                    callback.error("MAPBOX_INVALID_OFFLINE_RECT"); return;
                }
                double x = rect[0], y = rect[1], width = rect[2], height = rect[3];
                double minZoom = options.optDouble("minZoom", 10.0);
                double maxZoom = options.optDouble("maxZoom", 16.0);
                String styleUrl = options.optString("styleUrl", Style.MAPBOX_STREETS);
            if (!styleAllowed(styleUrl)) {
                callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED");
                return;
            }
                String regionId = options.optString("regionId", "offline-rect-" + System.currentTimeMillis());

                Polygon polygon = createRectPolygon(x, y, width, height);
                Point center = mapView.getMapboxMap().coordinateForPixel(
                    new ScreenCoordinate(x + width / 2.0, y + height / 2.0)
                );

                startOfflineDownload(
                    options.optJSONArray("styleUrls"), regionId,
                    center.latitude(),
                    center.longitude(),
                    0.0,
                    minZoom,
                    maxZoom,
                    styleUrl,
                    polygon,
                    options.optBoolean("wifiOnly", false),
                    callback
                );
            } catch (Throwable e) {
                callback.error(sanitizeError("MAPBOX_DOWNLOAD_START_FAILED", e));
            }
        });
    }

    private List<String> downloadStyles = new ArrayList<>();

    private void startOfflineDownload(
        JSONArray styles,
        String regionId,
        double latitude,
        double longitude,
        double radiusKm,
        double minZoom,
        double maxZoom,
        String styleUrl,
        Polygon geometry,
        boolean wifiOnly,
        CallbackContext callback
    ) {
        if (isOfflineDownloading) {
            callback.error("MAPBOX_DOWNLOAD_IN_PROGRESS");
            return;
        }
        if (!Double.isFinite(radiusKm) || radiusKm < 0 || radiusKm > MAX_OFFLINE_RADIUS_KM
                || !MapboxSecurity.validZoom(minZoom) || !MapboxSecurity.validZoom(maxZoom)
                || minZoom > maxZoom || regionId.isEmpty() || regionId.length() > 256) {
            callback.error("MAPBOX_INVALID_OFFLINE_REQUEST"); return;
        }
        Polygon downloadGeometry = geometry == null ? createCirclePolygon(longitude, latitude, radiusKm) : geometry;
        double south = 90, west = 180, north = -90, east = -180;
        for (List<Point> ring : downloadGeometry.coordinates()) {
            for (Point point : ring) {
                south = Math.min(south, point.latitude()); north = Math.max(north, point.latitude());
                west = Math.min(west, point.longitude()); east = Math.max(east, point.longitude());
            }
        }
        if (!MapboxSecurity.offlineBounds(south, west, north, east, maxZoom)) {
            callback.error("MAPBOX_REGION_TOO_LARGE"); return;
        }
        List<String> requested = new ArrayList<>();
        requested.add(styleUrl);
        if (styles != null) {
            for (int i = 0; i < styles.length(); i++) {
                String url = styles.optString(i, "");
                if (!styleAllowed(url)) { callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED"); return; }
                if (!requested.contains(url)) requested.add(url);
            }
            if (requested.size() != 3 || styles.length() != 3 || !styleUrl.equals(styles.optString(0))) {
                callback.error("MAPBOX_INVALID_OFFLINE_STYLES"); return;
            }
        }
        downloadStyles = requested;
        final long downloadGeneration = sessionGeneration;
        // A cancelled download's late Mapbox callbacks are ignored by token.
        final long downloadToken = ++offlineDownloadToken;
        activeDownloadCallback = callback;
        final double clampedRadiusKm = clamp(radiusKm, 0.0, MAX_OFFLINE_RADIUS_KM);
        final double clampedMinZoom = clamp(minZoom, MIN_OFFLINE_ZOOM, MAX_OFFLINE_ZOOM);
        final double clampedMaxZoom = clamp(maxZoom, clampedMinZoom, MAX_OFFLINE_ZOOM);
        isOfflineDownloading = true;
        // Cap the number of stored regions so offline storage cannot grow without limit.
        // Enforce the limit using readable stores; a partial listing is logged and checked best-effort.
        try {
            loadOfflineRegions(offlineStoreEntries(), 0, new LinkedHashMap<>(), null, (stored, error) ->
                runForDownload(downloadGeneration, downloadToken, () -> {
                    if (downloadGeneration != sessionGeneration) return;
                    if (stored == null) {
                        isOfflineDownloading = false;
                        callback.error("MAPBOX_REGION_READ_FAILED");
                        return;
                    }
                    if (error != null) {
                        Log.w("MapboxPlugin", "Offline-region limit check is partial; continuing with readable stores: " + error);
                    }
                    if (stored.size() >= MAX_OFFLINE_REGIONS && !stored.containsKey(regionId)) {
                        isOfflineDownloading = false;
                        callback.error("MAPBOX_REGION_LIMIT_REACHED");
                        return;
                    }
                    beginOfflineDownload(downloadGeneration, downloadToken, regionId, latitude, longitude, clampedRadiusKm,
                        clampedMinZoom, clampedMaxZoom, styleUrl, downloadGeometry, wifiOnly, callback);
                }));
        } catch (Throwable error) {
            isOfflineDownloading = false;
            callback.error(sanitizeError("MAPBOX_REGION_READ_FAILED", error));
        }
    }

    private void beginOfflineDownload(
        long downloadGeneration,
        long downloadToken,
        String regionId,
        double latitude,
        double longitude,
        double clampedRadiusKm,
        double clampedMinZoom,
        double clampedMaxZoom,
        String styleUrl,
        Polygon geometry,
        boolean wifiOnly,
        CallbackContext callback
    ) {
        cancelCurrentDownload();
        final String regionDataPath;
        try {
            setOfflineRegionComplete(regionId, false);
            activeOfflineTileStore = offlineRegionTileStore(regionId);
            regionDataPath = ensureDataPath(new File(offlineRegionRoot(true), "shared-data"));
            TileStore previousTileStore = MapboxMapsOptions.getTileStore();
            String previousDataPath = MapboxMapsOptions.getDataPath();
            try {
                MapboxMapsOptions.setTileStore(activeOfflineTileStore);
                MapboxMapsOptions.setDataPath(regionDataPath);
                activeOfflineManager = new OfflineManager();
            } finally {
                MapboxMapsOptions.setTileStore(previousTileStore);
                MapboxMapsOptions.setDataPath(previousDataPath);
            }
        } catch (Throwable error) {
            isOfflineDownloading = false;
            callback.error(sanitizeError("MAPBOX_OFFLINE_STORAGE_FAILED", error));
            return;
        }


        StylePackLoadOptions stylePackOptions = new StylePackLoadOptions.Builder()
            .glyphsRasterizationMode(GlyphsRasterizationMode.IDEOGRAPHS_RASTERIZED_LOCALLY)
            .metadata(metadataValue(regionId))
            .acceptExpired(false)
            .build();

        // Only skip packs whose resources and expiry are known to be valid.
        OfflineManager manager = activeOfflineManager;
        manager.getAllStylePacks(result -> runForDownload(downloadGeneration, downloadToken, () -> {
            List<String> missing = new ArrayList<>(downloadStyles);
            if (result.isValue()) {
                for (com.mapbox.maps.StylePack pack : result.getValue()) {
                    if (pack.getRequiredResourceCount() > 0
                        && pack.getCompletedResourceCount() >= pack.getRequiredResourceCount()
                        && (pack.getExpires() == null || pack.getExpires().after(new java.util.Date()))) {
                        missing.remove(pack.getStyleURI());
                    }
                }
            }
            loadNextStyle(missing, 0, stylePackOptions, downloadGeneration, downloadToken, callback, () -> {
                sendOfflineProgress("tiles-start", 0, 100);
                downloadOfflineTiles(manager, downloadGeneration, downloadToken, regionId,
                    latitude, longitude, clampedRadiusKm, clampedMinZoom, clampedMaxZoom, styleUrl, geometry, wifiOnly, callback);
            });
        }));
    }

    private void loadNextStyle(List<String> missing, int index, StylePackLoadOptions stylePackOptions, long downloadGeneration,
                               long downloadToken, CallbackContext callback, Runnable ready) {
        if (index == missing.size()) { ready.run(); return; }
        sendOfflineProgress("style", 0, 1, -1, index + 1, missing.size(), missing.get(index));
        activeStylePackDownload = activeOfflineManager.loadStylePack(
            missing.get(index),
            stylePackOptions,
            progress -> runForDownload(downloadGeneration, downloadToken, () -> sendOfflineProgress("style", progress.getCompletedResourceCount(), progress.getRequiredResourceCount(),
                progress.getCompletedResourceSize(), index + 1, missing.size(), missing.get(index))),
            expectedStylePack -> runForDownload(downloadGeneration, downloadToken, () -> expectedStylePack.fold(
                error -> {
                    if (downloadGeneration != sessionGeneration) return null;
                    isOfflineDownloading = false;
                    callback.error(sanitizeError("MAPBOX_STYLE_PACK_DOWNLOAD_FAILED", error));
                    return null;
                },
                stylePack -> {
                    if (downloadGeneration != sessionGeneration) return null;
                    loadNextStyle(missing, index + 1, stylePackOptions, downloadGeneration, downloadToken, callback, ready);
                    return null;
                }
            ))
        );
    }

    private void downloadOfflineTiles(
        OfflineManager offlineManager,
        long downloadGeneration,
        long downloadToken,
        String regionId,
        double latitude,
        double longitude,
        double radiusKm,
        double minZoom,
        double maxZoom,
        String styleUrl,
        Polygon geometry,
        boolean wifiOnly,
        CallbackContext callback
    ) {
        runForSession(() -> {
            try {
                if (downloadGeneration != sessionGeneration || downloadToken != offlineDownloadToken) return;
                List<TilesetDescriptor> descriptors = new ArrayList<>();
                for (String url : downloadStyles) {
                    TilesetDescriptorOptions descriptorOptions = new TilesetDescriptorOptions.Builder()
                        .styleURI(url)
                        .pixelRatio(cordova.getActivity().getResources().getDisplayMetrics().density)
                        .minZoom(toZoomByte(minZoom))
                        .maxZoom(toZoomByte(maxZoom))
                        .build();

                    descriptors.add(offlineManager.createTilesetDescriptor(descriptorOptions));
                }

                final Polygon area = geometry == null ? createCirclePolygon(longitude, latitude, radiusKm) : geometry;
                TileRegionLoadOptions tileRegionOptions = new TileRegionLoadOptions.Builder()
                    .geometry(area)
                    .descriptors(descriptors)
                    // Style and zooms are saved so showOfflineRegion can reopen the region by id.
                    .metadata(regionMetadataValue(regionId, styleUrl, toZoomByte(minZoom), toZoomByte(maxZoom)))
                    .acceptExpired(false)
                    // wifiOnly: never use mobile data (or other metered networks) for tiles.
                    .networkRestriction(wifiOnly ? NetworkRestriction.DISALLOW_EXPENSIVE : NetworkRestriction.NONE)
                    .build();

                activeTileRegionDownload = activeOfflineTileStore.loadTileRegion(
                    regionId,
                    tileRegionOptions,
                    progress -> runForDownload(downloadGeneration, downloadToken, () -> sendOfflineProgress("tiles", progress.getCompletedResourceCount(), progress.getRequiredResourceCount(), progress.getCompletedResourceSize())),
                    expectedTileRegion -> runForDownload(downloadGeneration, downloadToken, () -> expectedTileRegion.fold(
                        error -> {
                            if (downloadGeneration != sessionGeneration) return null;
                            isOfflineDownloading = false;
                            callback.error(sanitizeError("MAPBOX_TILE_DOWNLOAD_FAILED", error));
                            return null;
                        },
                        tileRegion -> {
                            if (downloadGeneration != sessionGeneration) return null;
                            isOfflineDownloading = false;
                            try {
                                setOfflineRegionComplete(regionId, true);
                                callback.success(offlineDownloadResult(
                                    regionId, latitude, longitude, radiusKm, minZoom, maxZoom,
                                    styleUrl, area, tileRegion.getCompletedResourceSize()
                                ));
                            } catch (Exception e) {
                                callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
                            }
                            return null;
                        }
                    ))
                );
            } catch (Throwable e) {
                isOfflineDownloading = false;
                callback.error(sanitizeError("MAPBOX_TILE_DOWNLOAD_FAILED", e));
            }
        });
    }

    /**
     * Download area from {@code bounds} ({south, west, north, east}) or a GeoJSON
     * {@code polygon}. Returns null when neither is given; throws with a user-facing
     * message when the area is invalid.
     */
    private static Polygon offlineAreaPolygon(JSONObject options) {
        boolean hasBounds = options.has("bounds") && !options.isNull("bounds");
        boolean hasPolygon = options.has("polygon") && !options.isNull("polygon");
        if (hasBounds && hasPolygon) {
            throw new IllegalArgumentException("MAPBOX_BOUNDS_AND_POLYGON_CONFLICT");
        }
        if (hasBounds) {
            JSONObject bounds = options.optJSONObject("bounds");
            if (bounds == null) throw new IllegalArgumentException("MAPBOX_INVALID_BOUNDS");
            double south = bounds.optDouble("south", Double.NaN);
            double west = bounds.optDouble("west", Double.NaN);
            double north = bounds.optDouble("north", Double.NaN);
            double east = bounds.optDouble("east", Double.NaN);
            if (!isValidLatitude(south) || !isValidLatitude(north)
                    || !isValidLongitude(west) || !isValidLongitude(east)) {
                throw new IllegalArgumentException("MAPBOX_BOUNDS_OUT_OF_RANGE");
            }
            if (south >= north || west >= east) {
                throw new IllegalArgumentException("MAPBOX_BOUNDS_INVERTED");
            }
            List<Point> ring = new ArrayList<>();
            ring.add(Point.fromLngLat(west, south));
            ring.add(Point.fromLngLat(east, south));
            ring.add(Point.fromLngLat(east, north));
            ring.add(Point.fromLngLat(west, north));
            ring.add(Point.fromLngLat(west, south));
            return Polygon.fromLngLats(Collections.singletonList(ring));
        }
        if (hasPolygon) {
            JSONObject polygon = options.optJSONObject("polygon");
            JSONArray rings = polygon == null ? null : polygon.optJSONArray("coordinates");
            if (polygon == null || !"Polygon".equals(polygon.optString("type")) || rings == null || rings.length() == 0) {
                throw new IllegalArgumentException("MAPBOX_INVALID_POLYGON");
            }
            List<List<Point>> out = new ArrayList<>();
            int total = 0;
            for (int i = 0; i < rings.length(); i++) {
                JSONArray ring = rings.optJSONArray(i);
                if (ring == null) throw new IllegalArgumentException("MAPBOX_INVALID_POLYGON_RING");
                List<Point> points = new ArrayList<>();
                for (int j = 0; j < ring.length(); j++) {
                    JSONArray position = ring.optJSONArray(j);
                    double lng = position == null ? Double.NaN : position.optDouble(0, Double.NaN);
                    double lat = position == null ? Double.NaN : position.optDouble(1, Double.NaN);
                    if (!isValidLongitude(lng) || !isValidLatitude(lat)) {
                        throw new IllegalArgumentException("MAPBOX_INVALID_POLYGON_POSITION");
                    }
                    points.add(Point.fromLngLat(lng, lat));
                }
                if (points.isEmpty()) throw new IllegalArgumentException("MAPBOX_POLYGON_TOO_FEW_POSITIONS");
                Point first = points.get(0);
                Point last = points.get(points.size() - 1);
                if (first.longitude() != last.longitude() || first.latitude() != last.latitude()) {
                    points.add(first);
                }
                if (points.size() < 4) throw new IllegalArgumentException("MAPBOX_POLYGON_TOO_FEW_POSITIONS");
                total += points.size();
                if (total > MAX_OFFLINE_POLYGON_POINTS) {
                    throw new IllegalArgumentException("MAPBOX_POLYGON_TOO_MANY_POSITIONS");
                }
                out.add(points);
            }
            return Polygon.fromLngLats(out);
        }
        return null;
    }

    /** Returns {west, south, east, north}. */
    private static double[] polygonBounds(Polygon polygon) {
        double south = 90, west = 180, north = -90, east = -180;
        for (List<Point> ring : polygon.coordinates()) {
            for (Point point : ring) {
                south = Math.min(south, point.latitude()); north = Math.max(north, point.latitude());
                west = Math.min(west, point.longitude()); east = Math.max(east, point.longitude());
            }
        }
        return new double[] { west, south, east, north };
    }

    private static JSONObject offlineDownloadResult(
        String regionId,
        double latitude,
        double longitude,
        double radiusKm,
        double minZoom,
        double maxZoom,
        String styleUrl,
        Polygon area,
        long sizeBytes
    ) throws JSONException {
        JSONObject result = new JSONObject();
        result.put("regionId", regionId);
        result.put("latitude", latitude);
        result.put("longitude", longitude);
        result.put("radiusKm", radiusKm);
        // Tile data only; the region's style pack is not included.
        result.put("sizeBytes", sizeBytes);

        double[] box = polygonBounds(area);
        JSONObject bounds = new JSONObject();
        bounds.put("south", box[1]);
        bounds.put("west", box[0]);
        bounds.put("north", box[3]);
        bounds.put("east", box[2]);
        result.put("bounds", bounds);

        JSONArray rings = new JSONArray();
        for (List<Point> ring : area.coordinates()) {
            JSONArray positions = new JSONArray();
            for (Point point : ring) {
                JSONArray position = new JSONArray();
                position.put(point.longitude());
                position.put(point.latitude());
                positions.put(position);
            }
            rings.put(positions);
        }
        JSONObject polygon = new JSONObject();
        polygon.put("type", "Polygon");
        polygon.put("coordinates", rings);
        result.put("polygon", polygon);

        result.put("minZoom", (int) toZoomByte(minZoom));
        result.put("maxZoom", (int) toZoomByte(maxZoom));
        result.put("styleUrl", styleUrl);

        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        result.put("downloadedAt", iso.format(new Date()));
        return result;
    }

    // Like runForGeneration, but also dropped once the download was cancelled or replaced.
    private void runForDownload(long generation, long downloadToken, Runnable action) {
        cordova.getActivity().runOnUiThread(() -> {
            if (generation == sessionGeneration && downloadToken == offlineDownloadToken) action.run();
        });
    }

    /** {x, y, width, height} in native pixels, or null when the rectangle is invalid. */
    private static double[] offlineRect(JSONObject options) {
        double x = options.optDouble("x", 0.0);
        double y = options.optDouble("y", 0.0);
        double width = options.optDouble("width", 1.0);
        double height = options.optDouble("height", 1.0);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(width) || !Double.isFinite(height)
                || Math.abs(x) > 1000000 || Math.abs(y) > 1000000 || width <= 0 || height <= 0
                || width > 1000000 || height > 1000000) {
            return null;
        }
        return new double[] { x, y, width, height };
    }

    // Default when the app has no measured value; real sizes vary a lot by style and area.
    private static final double DEFAULT_BYTES_PER_TILE = 50 * 1024;
    private static final double MAX_BYTES_PER_TILE = 10 * 1024 * 1024;

    /**
     * Approximate download size for the same options as downloadOfflineRegion
     * (centre + radiusKm, bounds or polygon) or, with forRect, downloadOfflineRegionForRect.
     * Counts tiles over the area's bounding box, so circles and polygons are over-estimated.
     */
    private void estimateOfflineRegionSize(JSONObject options, boolean forRect, CallbackContext callback) {
        runForSession(() -> {
            try {
                Polygon area;
                if (forRect) {
                    if (mapView == null) {
                        callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                        return;
                    }
                    double[] rect = offlineRect(options);
                    if (rect == null) { callback.error("MAPBOX_INVALID_OFFLINE_RECT"); return; }
                    area = createRectPolygon(rect[0], rect[1], rect[2], rect[3]);
                } else {
                    try {
                        area = offlineAreaPolygon(options);
                    } catch (IllegalArgumentException e) {
                        callback.error(errorCode(e, "MAPBOX_INVALID_OFFLINE_AREA"));
                        return;
                    }
                    if (area == null) {
                        double latitude = options.optDouble("latitude", 0.0);
                        double longitude = options.optDouble("longitude", 0.0);
                        double radiusKm = options.optDouble("radiusKm", 10.0);
                        if (!isValidLatitude(latitude) || !isValidLongitude(longitude)) {
                            callback.error("MAPBOX_INVALID_COORDINATES");
                            return;
                        }
                        if (!Double.isFinite(radiusKm) || radiusKm < 0 || radiusKm > MAX_OFFLINE_RADIUS_KM) {
                            callback.error("MAPBOX_INVALID_OFFLINE_RADIUS"); return;
                        }
                        area = createCirclePolygon(longitude, latitude, radiusKm);
                    }
                }

                double minZoom = options.optDouble("minZoom", 10.0);
                double maxZoom = options.optDouble("maxZoom", 16.0);
                if (!MapboxSecurity.validZoom(minZoom) || !MapboxSecurity.validZoom(maxZoom) || minZoom > maxZoom) {
                    callback.error("MAPBOX_INVALID_OFFLINE_ZOOM"); return;
                }
                double bytesPerTile = options.optDouble("bytesPerTile", DEFAULT_BYTES_PER_TILE);
                if (!Double.isFinite(bytesPerTile) || bytesPerTile <= 0 || bytesPerTile > MAX_BYTES_PER_TILE) {
                    callback.error("MAPBOX_INVALID_BYTES_PER_TILE"); return;
                }

                double[] box = polygonBounds(area);
                int min = toZoomByte(minZoom);
                int max = toZoomByte(maxZoom);
                long tileCount = MapboxSecurity.estimatedTileCount(box[1], box[0], box[3], box[2], min, max);
                long estimatedBytes = Math.round(tileCount * bytesPerTile);

                JSONObject result = new JSONObject();
                result.put("tileCount", tileCount);
                if (forRect) {
                    double[] rect = offlineRect(options);
                    Point center = mapView.getMapboxMap().coordinateForPixel(new ScreenCoordinate(
                        rect[0] + rect[2] / 2, rect[1] + rect[3] / 2));
                    result.put("center", new JSONObject().put("latitude", center.latitude()).put("longitude", center.longitude()));
                    result.put("polygon", new JSONObject(area.toJson()));
                }
                result.put("bytesPerTile", bytesPerTile);
                result.put("estimatedBytes", estimatedBytes);
                result.put("estimatedMB", Math.round(estimatedBytes / 1048576.0 * 10.0) / 10.0);
                result.put("minZoom", min);
                result.put("maxZoom", max);
                JSONObject bounds = new JSONObject();
                bounds.put("south", box[1]);
                bounds.put("west", box[0]);
                bounds.put("north", box[3]);
                bounds.put("east", box[2]);
                result.put("bounds", bounds);
                // false when the same request would be rejected by the download limits.
                result.put("withinLimits", MapboxSecurity.offlineBounds(box[1], box[0], box[3], box[2], maxZoom));
                callback.success(result);
            } catch (Throwable e) {
                callback.error(sanitizeError("MAPBOX_SIZE_ESTIMATE_FAILED", e));
            }
        });
    }

    private void getAvailableStorage(CallbackContext callback) {
        try {
            android.os.StatFs stat = new android.os.StatFs(cordova.getActivity().getFilesDir().getAbsolutePath());
            long available = stat.getAvailableBytes();
            JSONObject result = new JSONObject();
            result.put("availableBytes", available);
            result.put("totalBytes", stat.getTotalBytes());
            result.put("availableGB", Math.round(available / 1073741824.0 * 100.0) / 100.0);
            callback.success(result);
        } catch (Throwable e) {
            callback.error(sanitizeError("MAPBOX_STORAGE_READ_FAILED", e));
        }
    }

    private void cancelOfflineDownload(CallbackContext callback) {
        runForSession(() -> {
            offlineIcons.cancelAll();
            boolean wasDownloading = isOfflineDownloading;
            if (wasDownloading) {
                offlineDownloadToken++;
                cancelCurrentDownload();
                isOfflineDownloading = false;
                CallbackContext pending = activeDownloadCallback;
                activeDownloadCallback = null;
                // JS turns this message into a MAPBOX_OPERATION_CANCELLED error.
                if (pending != null && !pending.isFinished()) pending.error("MAPBOX_DOWNLOAD_CANCELLED");
            }
            try {
                JSONObject result = new JSONObject();
                result.put("cancelled", wasDownloading);
                callback.success(result);
            } catch (JSONException e) {
                callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
            }
        });
    }

    private void getOfflineRegionIds(CallbackContext callback) {
        try {
            loadOfflineRegions(offlineStoreEntries(), 0, new LinkedHashMap<>(), null, (regions, error) -> {
                try {
                    if (error != null) {
                        callback.error(sanitizeError("MAPBOX_REGION_READ_FAILED", error));
                        return;
                    }
                    JSONArray ids = new JSONArray();
                    JSONArray details = new JSONArray();
                    for (OfflineRegionEntry entry : regions.values()) {
                        TileRegion region = entry.region;
                        ids.put(region.getId());
                        JSONObject detail = new JSONObject();
                        detail.put("regionId", region.getId());
                        detail.put("sizeBytes", region.getCompletedResourceSize());
                        detail.put("isolated", entry.isolated);
                        detail.put("markedComplete", isOfflineRegionMarkedComplete(region.getId()));
                        if (sharedRegion(region.getId())) {
                            File manifest = new File(offlineRegionDirectory(region.getId(), false), OFFLINE_REGION_COMPLETE_MARKER);
                            detail.put("styleUrls", new JSONArray(new String(new android.util.AtomicFile(manifest).readFully(), StandardCharsets.UTF_8)));
                        }
                        // false for a download that stopped part-way.
                        detail.put("complete", region.getRequiredResourceCount() > 0
                            && region.getCompletedResourceCount() >= region.getRequiredResourceCount());
                        details.put(detail);
                    }
                    JSONObject result = new JSONObject();
                    result.put("regionIds", ids);
                    result.put("regions", details);
                    callback.success(result);
                } catch (Throwable e) {
                    callback.error(sanitizeError("MAPBOX_REGION_READ_FAILED", e));
                }
            });
        } catch (Throwable e) {
            callback.error(sanitizeError("MAPBOX_REGION_READ_FAILED", e));
        }
    }

    private Polygon createRectPolygon(double x, double y, double width, double height) {
        Point topLeft = mapView.getMapboxMap().coordinateForPixel(new ScreenCoordinate(x, y));
        Point topRight = mapView.getMapboxMap().coordinateForPixel(new ScreenCoordinate(x + width, y));
        Point bottomRight = mapView.getMapboxMap().coordinateForPixel(new ScreenCoordinate(x + width, y + height));
        Point bottomLeft = mapView.getMapboxMap().coordinateForPixel(new ScreenCoordinate(x, y + height));

        List<Point> points = new ArrayList<>();
        points.add(topLeft);
        points.add(topRight);
        points.add(bottomRight);
        points.add(bottomLeft);
        points.add(topLeft);

        return Polygon.fromLngLats(Collections.singletonList(points));
    }

    private Polygon createCirclePolygon(double longitude, double latitude, double radiusKm) {
        List<Point> points = new ArrayList<>();
        double earthRadiusKm = 6371.0088;
        double angularDistance = radiusKm / earthRadiusKm;
        double latitudeRad = Math.toRadians(latitude);
        double longitudeRad = Math.toRadians(longitude);

        for (int i = 0; i <= 64; i++) {
            double bearing = 2.0 * Math.PI * i / 64.0;
            double pointLatitude = Math.asin(
                Math.sin(latitudeRad) * Math.cos(angularDistance)
                    + Math.cos(latitudeRad) * Math.sin(angularDistance) * Math.cos(bearing)
            );
            double pointLongitude = longitudeRad + Math.atan2(
                Math.sin(bearing) * Math.sin(angularDistance) * Math.cos(latitudeRad),
                Math.cos(angularDistance) - Math.sin(latitudeRad) * Math.sin(pointLatitude)
            );

            points.add(Point.fromLngLat(Math.toDegrees(pointLongitude), Math.toDegrees(pointLatitude)));
        }

        return Polygon.fromLngLats(Collections.singletonList(points));
    }

    private Value metadataValue(String regionId) {
        HashMap<String, Value> metadata = new HashMap<>();
        metadata.put("regionId", Value.valueOf(regionId));
        return Value.valueOf(metadata);
    }

    private Value regionMetadataValue(String regionId, String styleUrl, int minZoom, int maxZoom) {
        HashMap<String, Value> metadata = new HashMap<>();
        metadata.put("regionId", Value.valueOf(regionId));
        metadata.put("styleUrl", Value.valueOf(styleUrl));
        metadata.put("minZoom", Value.valueOf((long) minZoom));
        metadata.put("maxZoom", Value.valueOf((long) maxZoom));
        return Value.valueOf(metadata);
    }

    private static Object metadataEntry(Value metadata, String key) {
        if (metadata == null) return null;
        Object contents = metadata.getContents();
        if (!(contents instanceof Map)) return null;
        Object value = ((Map<?, ?>) contents).get(key);
        return value instanceof Value ? ((Value) value).getContents() : value;
    }

    private static Double metadataNumber(Value metadata, String key) {
        Object value = metadataEntry(metadata, key);
        return value instanceof Number ? ((Number) value).doubleValue() : null;
    }

    private static String metadataString(Value metadata, String key) {
        Object value = metadataEntry(metadata, key);
        return value instanceof String && !((String) value).isEmpty() ? (String) value : null;
    }

    private static void collectGeometryPoints(Geometry geometry, List<Point> out) {
        if (geometry instanceof Point) {
            out.add((Point) geometry);
        } else if (geometry instanceof LineString) {
            out.addAll(((LineString) geometry).coordinates());
        } else if (geometry instanceof Polygon) {
            for (List<Point> ring : ((Polygon) geometry).coordinates()) out.addAll(ring);
        } else if (geometry instanceof MultiPolygon) {
            for (List<List<Point>> polygon : ((MultiPolygon) geometry).coordinates()) {
                for (List<Point> ring : polygon) out.addAll(ring);
            }
        } else if (geometry instanceof GeometryCollection) {
            for (Geometry child : ((GeometryCollection) geometry).geometries()) collectGeometryPoints(child, out);
        }
    }

    /** {west, south, east, north} of a stored region outline, or null when it has no points. */
    private static double[] geometryBounds(Geometry geometry) {
        List<Point> points = new ArrayList<>();
        collectGeometryPoints(geometry, points);
        if (points.isEmpty()) return null;
        double west = 180, south = 90, east = -180, north = -90;
        for (Point point : points) {
            west = Math.min(west, point.longitude()); east = Math.max(east, point.longitude());
            south = Math.min(south, point.latitude()); north = Math.max(north, point.latitude());
        }
        return new double[] { west, south, east, north };
    }

    private static double mercatorY(double latitude) {
        double rad = Math.toRadians(Math.max(-85.0511, Math.min(85.0511, latitude)));
        return (1 - Math.log(Math.tan(rad) + 1 / Math.cos(rad)) / Math.PI) / 2;
    }

    /**
     * Zoom at which the box fills about 90% of a view of the given size (in dp; the
     * map's world is 512 dp wide at zoom 0). Shared formula with iOS (points).
     */
    static double fitZoom(double[] box, double viewWidth, double viewHeight) {
        double spanX = (box[2] - box[0]) / 360.0;
        double spanY = Math.abs(mercatorY(box[1]) - mercatorY(box[3]));
        double zoomX = spanX > 0 ? Math.log(viewWidth * 0.9 / (512.0 * spanX)) / Math.log(2) : Double.POSITIVE_INFINITY;
        double zoomY = spanY > 0 ? Math.log(viewHeight * 0.9 / (512.0 * spanY)) / Math.log(2) : Double.POSITIVE_INFINITY;
        return Math.min(zoomX, zoomY);
    }

    private void showOfflineRegion(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            final String regionId = options.optString("regionId", "").trim();
            if (!regionId.isEmpty()) {
                showDownloadedRegion(regionId, options, callback);
                return;
            }

            double latitude = options.optDouble("latitude", 0.0);
            double longitude = options.optDouble("longitude", 0.0);

            if (!isValidLatitude(latitude) || !isValidLongitude(longitude)) {
                callback.error("MAPBOX_INVALID_COORDINATES");
                return;
            }

            double zoom = finiteOption(options, "zoom", 13.0);
            String styleUrl = options.optString("styleUrl", Style.MAPBOX_STREETS);
            if (!styleAllowed(styleUrl)) {
                callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED");
                return;
            }

            if (!restoreInitialCameraBounds(callback)) return;

            mapView.getMapboxMap().setCamera(new CameraOptions.Builder()
                .center(Point.fromLngLat(longitude, latitude))
                .zoom(zoom)
                .build());

            loadReadyStyle(styleUrl, null, callback);
        });
    }

    private boolean restoreInitialCameraBounds(CallbackContext callback) {
        if (!offlineRegionCameraBoundsActive || mapView == null) return true;

        CameraBoundsOptions.Builder bounds = new CameraBoundsOptions.Builder()
            .bounds(new CoordinateBounds(
                Point.fromLngLat(-180.0, -90.0),
                Point.fromLngLat(180.0, 90.0)
            ));
        bounds.minZoom(initialCameraMinZoom != null ? initialCameraMinZoom : 0.0);
        bounds.maxZoom(initialCameraMaxZoom != null ? initialCameraMaxZoom : 25.5);
        if (mapView.getMapboxMap().setBounds(bounds.build()).isError()) {
            callback.error("MAPBOX_CAMERA_BOUNDS_RESTORE_FAILED");
            return false;
        }

        offlineRegionCameraBoundsActive = false;
        return true;
    }

    /**
     * Opens a region downloaded on this device: reads its outline and saved style and
     * zooms from the tile store, centres on it and fits it on screen, then loads the
     * style it was downloaded with. latitude, longitude, zoom and styleUrl in options
     * override the saved values; styleUrl is only used when the region has none saved
     * (regions downloaded by older versions).
     */
    private void showDownloadedRegion(String regionId, JSONObject options, CallbackContext callback) {
        if (regionId.length() > 256) {
            callback.error("MAPBOX_INVALID_REGION_ID"); return;
        }
        if (pendingStyle != null) {
            callback.error("MAPBOX_STYLE_LOAD_IN_PROGRESS");
            return;
        }
        final long generation = sessionGeneration;
        final TileStore tileStore;
        if (activeOfflineRegionStore != null && regionId.equals(activeOfflineRegionId)) {
            tileStore = activeOfflineRegionStore;
        } else if (isOfflineRegionMarkedComplete(regionId)) {
            callback.error("MAPBOX_REGION_REQUIRES_INITIALIZE_OFFLINE");
            return;
        } else {
            tileStore = legacyOfflineTileStore();
        }
        tileStore.getTileRegionGeometry(regionId, geometryResult -> runForGeneration(generation, () -> {
            if (mapView == null) { callback.error("MAPBOX_MAP_NOT_INITIALIZED"); return; }
            final double[] box = geometryResult.isValue() ? geometryBounds(geometryResult.getValue()) : null;
            if (box == null) {
                callback.error("MAPBOX_REGION_NOT_DOWNLOADED");
                return;
            }
            tileStore.getTileRegionMetadata(regionId, metadataResult -> runForGeneration(generation, () -> {
                if (mapView == null) { callback.error("MAPBOX_MAP_NOT_INITIALIZED"); return; }
                Value metadata = metadataResult.isValue() ? metadataResult.getValue() : null;
                openDownloadedRegion(box, metadata, options, callback);
            }));
        }));
    }

    private void openDownloadedRegion(double[] box, Value metadata, JSONObject options, CallbackContext callback) {
        String styleUrl = metadataString(metadata, "styleUrl");
        if (styleUrl == null) styleUrl = options.optString("styleUrl", Style.MAPBOX_STREETS);
        if (!styleAllowed(styleUrl)) {
            callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED");
            return;
        }

        double latitude = (box[1] + box[3]) / 2.0;
        double longitude = (box[0] + box[2]) / 2.0;
        if (options.has("latitude") && options.has("longitude")) {
            latitude = options.optDouble("latitude", Double.NaN);
            longitude = options.optDouble("longitude", Double.NaN);
            if (!isValidLatitude(latitude) || !isValidLongitude(longitude)) {
                callback.error("MAPBOX_INVALID_COORDINATES");
                return;
            }
        }

        // Keep the camera within the downloaded zoom range; geography remains world-wide.
        // initializeOffline maps are not restricted: the user can move and zoom freely,
        // and areas without downloaded tiles simply stay empty.
        boolean offlineSession = activeOfflineRegionStore != null;
        Double savedMin = offlineSession ? null : metadataNumber(metadata, "minZoom");
        Double savedMax = offlineSession ? null : metadataNumber(metadata, "maxZoom");
        double minZoom = Math.max(
            savedMin != null ? savedMin : MIN_OFFLINE_ZOOM,
            initialCameraMinZoom != null ? initialCameraMinZoom : MIN_OFFLINE_ZOOM
        );
        double maxZoom = Math.min(
            savedMax != null ? savedMax : MAX_OFFLINE_ZOOM,
            initialCameraMaxZoom != null ? initialCameraMaxZoom : MAX_OFFLINE_ZOOM
        );
        if (minZoom > maxZoom) {
            callback.error("MAPBOX_OFFLINE_ZOOM_CONFLICT");
            return;
        }
        double zoom = downloadedZoom(box, options, offlineSession, minZoom, maxZoom);

        CoordinateBounds worldBounds = new CoordinateBounds(
            Point.fromLngLat(-180.0, -90.0),
            Point.fromLngLat(180.0, 90.0)
        );
        CameraBoundsOptions bounds = new CameraBoundsOptions.Builder()
            .bounds(worldBounds)
            .minZoom(minZoom)
            .maxZoom(maxZoom)
            .build();
        if (mapView.getMapboxMap().setBounds(bounds).isError()) {
            callback.error("MAPBOX_CAMERA_BOUNDS_SET_FAILED");
            return;
        }
        offlineRegionCameraBoundsActive = true;

        // Keep the opening region even when another region is previewed.
        if (offlineSession && offlineHome == null) {
            Point home = Point.fromLngLat(longitude, latitude);
            offlineHome = () -> new CameraOptions.Builder()
                .center(home)
                .zoom(downloadedZoom(box, options, true, minZoom, maxZoom))
                .bearing(0.0).pitch(0.0).build();
        }

        mapView.getMapboxMap().setCamera(new CameraOptions.Builder()
            .center(Point.fromLngLat(longitude, latitude))
            .zoom(zoom)
            .bearing(0.0)
            .pitch(0.0)
            .build());

        loadReadyStyle(styleUrl, null, callback);
    }

    private double downloadedZoom(double[] box, JSONObject options, boolean offlineSession,
                                  double minZoom, double maxZoom) {
        double zoom;
        if (options.has("zoom")) {
            zoom = finiteOption(options, "zoom", 13.0);
        } else {
            float density = cordova.getActivity().getResources().getDisplayMetrics().density;
            double width = (mapView.getWidth() > 0 ? mapView.getWidth()
                : cordova.getActivity().getResources().getDisplayMetrics().widthPixels) / density;
            double height = (mapView.getHeight() > 0 ? mapView.getHeight()
                : cordova.getActivity().getResources().getDisplayMetrics().heightPixels) / density;
            zoom = fitZoom(box, width, height);
            if (offlineSession && !"contain".equals(options.optString("fitMode"))) {
                double spanX = (box[2] - box[0]) / 360;
                double spanY = Math.abs(mercatorY(box[1]) - mercatorY(box[3]));
                double scale = Math.max(width / spanX, height / spanY);
                JSONArray edges = options.optJSONArray("offlineFitEdges");
                for (int i = 0; edges != null && i < edges.length(); ++i) {
                    JSONArray edge = edges.optJSONArray(i);
                    if (edge != null) scale = Math.max(scale,
                        (width * edge.optDouble(0,0) + height * edge.optDouble(1,0)) / 2);
                }
                if (Double.isFinite(scale) && scale > 0) zoom = Math.log(scale * 1.01 / 512) / Math.log(2);
            }
        }
        return clamp(zoom, minZoom, maxZoom);
    }

    private interface OfflineCamera {
        CameraOptions target();
    }

    private OfflineCamera offlineHome;

    protected boolean recenterOfflineIfActive(CallbackContext callback) {
        if (activeOfflineRegionId == null) return false;
        if (offlineHome == null || mapView == null) {
            callback.error("MAPBOX_MAP_NOT_INITIALIZED");
            return true;
        }
        isCameraFollowingUser = false;
        runRecenterAnimation(offlineHome.target(),
            new MapAnimationOptions.Builder().duration(800L).build());
        callback.success();
        return true;
    }

    private void deleteOfflineRegion(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            try {
                String regionId = options.optString("regionId", "").trim();
                String styleUrl = options.optString("styleUrl", Style.MAPBOX_STREETS);
                if (!styleAllowed(styleUrl)) {
                    callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED");
                    return;
                }
                // Keep this region's style pack unless explicitly asked to delete it.
                boolean deleteStylePack = options.optBoolean("deleteStylePack", false);

                if (regionId.trim().isEmpty()) {
                    callback.error("MAPBOX_REGION_ID_REQUIRED");
                    return;
                }

                TileStore sharedStore = legacyOfflineTileStore();
                File regionDirectory = offlineRegionDirectory(regionId, false);
                boolean hasRegionDirectory = regionDirectory.isDirectory();
                if (isOfflineDownloading) { callback.error("MAPBOX_DOWNLOAD_IN_PROGRESS"); return; }
                boolean shared = sharedRegion(regionId);
                sharedStore.removeTileRegion(regionId);
                setOfflineRegionComplete(regionId, false);

                if (deleteStylePack && !shared) {
                    TileStore previousTileStore = MapboxMapsOptions.getTileStore();
                    String previousDataPath = MapboxMapsOptions.getDataPath();
                    OfflineManager offlineManager;
                    try {
                        if (hasRegionDirectory) {
                            MapboxMapsOptions.setTileStore(sharedStore);
                            MapboxMapsOptions.setDataPath(offlineRegionDataPath(regionId));
                        }
                        offlineManager = new OfflineManager();
                    } finally {
                        MapboxMapsOptions.setTileStore(previousTileStore);
                        MapboxMapsOptions.setDataPath(previousDataPath);
                    }
                    offlineManager.removeStylePack(styleUrl);
                }

                callback.success();
            } catch (Throwable e) {
                callback.error(sanitizeError("MAPBOX_REGION_DELETE_FAILED", e));
            }
        });
    }

    private void registerOfflineDownloadProgressCallback(CallbackContext callback) {
        releaseCallback(offlineDownloadProgressCallback);
        offlineDownloadProgressCallback = callback;
        PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
        result.setKeepCallback(true);
        callback.sendPluginResult(result);
    }

    private void sendOfflineProgress(String phase, long completed, long required) {
        sendOfflineProgress(phase, completed, required, -1);
    }

    /** completedBytes is -1 when unknown (start/setup phases). */
    private void sendOfflineProgress(String phase, long completed, long required, long completedBytes) {
        sendOfflineProgress(phase, completed, required, completedBytes, 0, 0, null);
    }

    private void sendOfflineProgress(String phase, long completed, long required, long completedBytes,
                                     int styleIndex, int styleCount, String styleUrl) {
        try {
            JSONObject payload = new JSONObject();
            payload.put("type", "offlineDownloadProgress");
            if (styleUrl != null) {
                payload.put("styleIndex", styleIndex);
                payload.put("styleCount", styleCount);
                payload.put("styleUrl", styleUrl);
            }
            payload.put("phase", phase);
            payload.put("completed", completed);
            payload.put("required", required);
            payload.put("percent", required > 0 ? Math.round((completed * 100.0) / required) : 0);
            if (completedBytes >= 0) {
                payload.put("completedBytes", completedBytes);
                payload.put("completedMB", Math.round(completedBytes / 1048576.0 * 10.0) / 10.0);
            }
            long now = System.currentTimeMillis();
            if ("tiles-start".equals(phase) || (styleUrl != null && completedBytes < 0)
                    || now - lastKeepCallbackOfflineMs >= CALLBACK_RATE_LIMIT_MS) {
                lastKeepCallbackOfflineMs = now;
                sendKeepCallback(offlineDownloadProgressCallback, payload);
            }
        } catch (Exception ignored) {
        }
    }

    private void setWaypointSelectionEnabled(JSONObject options, CallbackContext callback) {
        installMapClickListener();
        waypointSelectionEnabled = options.optBoolean("enabled", true);
        autoAddWaypointMarker = options.optBoolean("autoAddMarker", false);
        callback.success();
    }

    private void registerWaypointSelectedCallback(CallbackContext callback) {
        releaseCallback(waypointSelectedCallback);
        waypointSelectedCallback = callback;
        PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
        result.setKeepCallback(true);
        callback.sendPluginResult(result);
    }

    private void registerMarkerClickCallback(CallbackContext callback) {
        releaseCallback(markerClickCallback);
        markerClickCallback = callback;
        PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
        result.setKeepCallback(true);
        callback.sendPluginResult(result);
    }

    private void registerMapTapCallback(CallbackContext callback) {
        releaseCallback(mapTapCallback);
        mapTapCallback = callback;
        PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
        result.setKeepCallback(true);
        callback.sendPluginResult(result);
    }

    private void registerBoundaryAreaCallback(CallbackContext callback) {
        releaseCallback(boundaryAreaCallback);
        boundaryAreaCallback = callback;
        PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
        result.setKeepCallback(true);
        callback.sendPluginResult(result);
    }

    private void registerTrackingStatusCallback(CallbackContext callback) {
        releaseCallback(trackingStatusCallback);
        trackingStatusCallback = callback;
        PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
        result.setKeepCallback(true);
        callback.sendPluginResult(result);
        fireTrackingStatusChanged();
    }

    private void registerLocationAccuracyCallback(CallbackContext callback) {
        runForSession(() -> {
            if (!hasLocationPermission()) {
                callback.error("MAPBOX_LOCATION_PERMISSION_DENIED");
                return;
            }

            releaseCallback(locationAccuracyCallback);
            locationAccuracyCallback = callback;
            lastLocationAccuracyUpdateMs = 0L;
            lastReportedGpsStatus = null;
            startGpsStatusChecks();

            PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
            result.setKeepCallback(true);
            callback.sendPluginResult(result);

            // Accuracy comes from the shared location stream that also feeds the puck,
            // recentering and recording (it calls sendLocationAccuracyUpdate), so GPS is
            // never subscribed to twice.
            final long accuracyGeneration = sessionGeneration;
            ensureLocationUpdates(new LocationStartCallback() {
                public void ready() { }
                public void failed(String message) {
                    if (accuracyGeneration != sessionGeneration || locationAccuracyCallback != callback) return;
                    locationAccuracyCallback = null;
                    callback.error(message);
                }
            });
        });
    }

    private void stopLocationAccuracyMonitoring() {
        // Only the callback is dropped: the shared location stream belongs to the map session.
        locationAccuracyCallback = null;
        stopGpsStatusChecks();
    }

    private void registerCompassCallback(CallbackContext callback) {
        releaseCallback(compassCallback);
        compassCallback = callback;

        PluginResult result =
            new PluginResult(PluginResult.Status.NO_RESULT);

        result.setKeepCallback(true);
        callback.sendPluginResult(result);

        startCompassCameraListener();
    }

    private void startCompassCameraListener() {
        if (mapView == null) {
            return;
        }

        if (compassCameraSubscription != null) {
            compassCameraSubscription.cancel();
            compassCameraSubscription = null;
        }

        lastCompassBearing = Double.NaN;
        lastCompassVisible = false;

        final long compassGeneration = sessionGeneration;
        compassCameraSubscription =
            mapView.getMapboxMap().subscribeCameraChanged(cameraChanged -> {

                if (compassGeneration != sessionGeneration || compassCallback == null || mapView == null) {
                    return;
                }

                double bearing =
                    mapView.getMapboxMap()
                        .getCameraState()
                        .getBearing();

                bearing = ((bearing % 360.0) + 360.0) % 360.0;

                double distanceFromNorth =
                    Math.min(bearing, 360.0 - bearing);

                boolean visible = distanceFromNorth > 1.0;

                if (!Double.isNaN(lastCompassBearing)
                        && Math.abs(bearing - lastCompassBearing) < 0.5
                        && visible == lastCompassVisible) {
                    return;
                }

                lastCompassBearing = bearing;
                lastCompassVisible = visible;

                try {
                    JSONObject payload = new JSONObject();

                    payload.put("bearing", bearing);
                    payload.put("visible", visible);

                    sendKeepCallback(compassCallback, payload);

                } catch (Exception ignored) {
                }
            });
    }

    private void resetMapBearing(CallbackContext callback) {
        cordova.getActivity().runOnUiThread(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            CameraAnimationsPlugin cameraAnimations =
                mapView.getPlugin(Plugin.MAPBOX_CAMERA_PLUGIN_ID);

            if (cameraAnimations == null) {
                callback.error("MAPBOX_CAMERA_ANIMATION_UNAVAILABLE");
                return;
            }

            CameraOptions cameraOptions = new CameraOptions.Builder()
                .bearing(0.0)
                .build();

            MapAnimationOptions animationOptions =
                new MapAnimationOptions.Builder()
                    .duration(400L)
                    .build();

            cameraAnimations.easeTo(
                cameraOptions,
                animationOptions,
                null
            );

            callback.success();
        });
    }

    /**
     * Reports accuracy, the filtered position and speed, and the GPS status. latitude and
     * longitude are the filtered position the dot shows (raw* holds the fix itself), and
     * speed comes from the device's Doppler reading: never compute speed from positions.
     * Throttled to one update per interval, except that a GPS status change is sent at once.
     */
    private void sendLocationAccuracyUpdate(Location location) {
        if (locationAccuracyCallback == null || location == null) {
            return;
        }

        if (!location.hasAccuracy()) {
            return;
        }

        long now = System.currentTimeMillis();
        String status = locationFilter.gpsStatus(elapsedNowMs());
        boolean statusChanged = !status.equals(lastReportedGpsStatus);

        if (!statusChanged && now - lastLocationAccuracyUpdateMs
                < LOCATION_ACCURACY_CALLBACK_INTERVAL_MS) {
            return;
        }

        lastLocationAccuracyUpdateMs = now;
        lastReportedGpsStatus = status;

        try {
            sendKeepCallback(locationAccuracyCallback, locationPayload(location, status, now));
        } catch (Exception ignored) {
        }
    }

    private JSONObject locationPayload(Location location, String status, long now) throws JSONException {
        JSONObject payload = new JSONObject();
        boolean filtered = locationFilter.hasGoodFix() && smoothedTrackingPoint != null;
        payload.put("type", "locationAccuracy");
        payload.put("accuracy", Math.round(location.getAccuracy()));
        payload.put("latitude", filtered ? smoothedTrackingPoint.latitude() : location.getLatitude());
        payload.put("longitude", filtered ? smoothedTrackingPoint.longitude() : location.getLongitude());
        payload.put("rawLatitude", location.getLatitude());
        payload.put("rawLongitude", location.getLongitude());
        payload.put("filtered", filtered);
        payload.put("speed", Math.round(lastFilteredSpeedMps * 100.0) / 100.0);
        double speedAccuracy = -1;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy()) {
            speedAccuracy = Math.round(location.getSpeedAccuracyMetersPerSecond() * 100.0) / 100.0;
        }
        payload.put("speedAccuracy", speedAccuracy);
        payload.put("moving", lastFixMoving);
        payload.put("gpsStatus", status);
        payload.put("approximate", isApproximateLocationOnly());
        payload.put("trackingProfile", locationFilter.profile().name);
        payload.put("timestamp", now);
        return payload;
    }

    /** The user granted "approximate" location only: positions are blurred by design. */
    private boolean isApproximateLocationOnly() {
        return !hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            && hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    /** Fixes stop arriving when GPS is lost, so the "lost" status is checked on a timer. */
    private void startGpsStatusChecks() {
        stopGpsStatusChecks();
        final long generation = sessionGeneration;
        gpsStatusCheck = new Runnable() {
            @Override
            public void run() {
                if (generation != sessionGeneration || gpsStatusCheck != this || locationAccuracyCallback == null) return;
                String status = locationFilter.gpsStatus(elapsedNowMs());
                if (lastReportedGpsStatus != null && !status.equals(lastReportedGpsStatus) && lastRawLocation != null) {
                    lastReportedGpsStatus = status;
                    lastLocationAccuracyUpdateMs = System.currentTimeMillis();
                    try {
                        sendKeepCallback(locationAccuracyCallback,
                            locationPayload(lastRawLocation, status, lastLocationAccuracyUpdateMs));
                    } catch (Exception ignored) {
                    }
                }
                locationWaitHandler.postDelayed(this, GPS_STATUS_CHECK_MS);
            }
        };
        locationWaitHandler.postDelayed(gpsStatusCheck, GPS_STATUS_CHECK_MS);
    }

    private void stopGpsStatusChecks() {
        if (gpsStatusCheck != null) locationWaitHandler.removeCallbacks(gpsStatusCheck);
        gpsStatusCheck = null;
    }

    private void fireTrackingStatusChanged() {
        if (trackingStatusCallback == null) {
            return;
        }

        try {
            JSONObject payload = new JSONObject();
            payload.put("userLocation", isUserLocationEnabled);
            payload.put("userTracking", isUserTrackingEnabled);
            payload.put("deviceHeading", isDeviceHeadingEnabled);
            payload.put("headingFollowMode", isHeadingFollowModeEnabled);
            sendKeepCallback(trackingStatusCallback, payload);
        } catch (Exception ignored) {
        }
    }

    private void installMapClickListener() {
        if (mapView == null) {
            return;
        }

        if (mapClickListener != null) {
            GesturesPlugin oldGestures = mapView.getPlugin(Plugin.MAPBOX_GESTURES_PLUGIN_ID);
            if (oldGestures != null) {
                oldGestures.removeOnMapClickListener(mapClickListener);
            }
        }

        GesturesPlugin gestures = mapView.getPlugin(Plugin.MAPBOX_GESTURES_PLUGIN_ID);
        if (gestures == null) {
            return;
        }

        final long generation = sessionGeneration;
        mapClickListener = point -> {
            if (generation != sessionGeneration || mapView == null) return false;
            return handleMapPointSelected(point);
        };

        gestures.addOnMapClickListener(mapClickListener);
    }

    private boolean handleMapPointSelected(Point point) {
        long now = System.currentTimeMillis();
        if (isBoundaryDrawing) {
            addBoundaryDrawingPoint(point);
            lastMapSelectionCallbackMs = now;
            return true;
        }

        if (now - lastMapSelectionCallbackMs < 400L) {
            return true;
        }

        if (sendMarkerClickIfNear(point)) {
            lastMapSelectionCallbackMs = now;
            return true;
        }

        if (mapTapCallback != null) {
            try {
                JSONObject payload = new JSONObject();
                payload.put("type", "mapTapped");
                payload.put("latitude", point.latitude());
                payload.put("longitude", point.longitude());
                sendKeepCallback(mapTapCallback, payload);
                lastMapSelectionCallbackMs = now;
            } catch (Exception e) {
                Log.e("MapboxPlugin", "Map tap callback failed", e);
            }
        }

        if (!waypointSelectionEnabled) {
            return mapTapCallback != null;
        }

        String id = "";
        if (autoAddWaypointMarker) {
            id = String.valueOf(System.currentTimeMillis());
            addMarkerInternal(id, point.latitude(), point.longitude());
        }

        try {
            JSONObject payload = new JSONObject();
            payload.put("type", "waypointSelected");
            payload.put("id", id);
            payload.put("latitude", point.latitude());
            payload.put("longitude", point.longitude());
            if (now - lastKeepCallbackWaypointMs >= CALLBACK_RATE_LIMIT_MS) {
                lastKeepCallbackWaypointMs = now;
                sendKeepCallback(waypointSelectedCallback, payload);
            }
            lastMapSelectionCallbackMs = now;
        } catch (Exception ignored) {
        }

        return true;
    }

    private void handleRawTouchForTap(MotionEvent event) {
        if (mapView == null) {
            return;
        }

        // During boundary drawing, let Mapbox's gesture listener
        // handle the tap. Avoid processing the same tap twice.
        if (isBoundaryDrawing) {
            return;
        }

        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            rawTapDownX = event.getX();
            rawTapDownY = event.getY();
            rawTapDownMs = System.currentTimeMillis();
            return;
        }

        if (event.getAction() != MotionEvent.ACTION_UP) {
            return;
        }

        float dx = Math.abs(event.getX() - rawTapDownX);
        float dy = Math.abs(event.getY() - rawTapDownY);
        long duration = System.currentTimeMillis() - rawTapDownMs;

        if (dx > 24.0f || dy > 24.0f || duration > 600L) {
            return;
        }

        Point point = mapView.getMapboxMap().coordinateForPixel(
            new ScreenCoordinate(event.getX(), event.getY())
        );
        handleMapPointSelected(point);
    }

    private boolean ensurePointAnnotationManager() {
        if (mapView == null) {
            return false;
        }

        if (pointAnnotationManager != null) {
            return true;
        }

        AnnotationPlugin annotationPlugin = mapView.getPlugin(Plugin.MAPBOX_ANNOTATION_PLUGIN_ID);
        if (annotationPlugin == null) {
            return false;
        }

        pointAnnotationManager = PointAnnotationManagerKt.createPointAnnotationManager(annotationPlugin, null);
        final long generation = sessionGeneration;
        markerTapListener = annotation -> {
            if (generation != sessionGeneration || mapView == null) return true;
            String markerId = markerRecordIds.get(annotation.getId());
            MarkerStyle tapped = markerId == null ? null : markerStylesByRecordId.get(markerId);
            if (tapped != null && tapped.badge != null) {
                // Badges are labels: the tap belongs to the map underneath.
                return false;
            }
            if (markerId == null || markerClickCallback == null) {
                return true;
            }

            try {
                MarkerStyle style = markerStylesByRecordId.get(markerId);
                String type = (style != null && style.isFind) ? "Find" : "Waypoint";

                JSONObject payload = new JSONObject();
                payload.put("id", markerId);
                payload.put("type", type);
                payload.put("isOnline", style == null || style.isOnline);

                long now = System.currentTimeMillis();
                if (now - lastKeepCallbackMarkerMs >= CALLBACK_RATE_LIMIT_MS) {
                    lastKeepCallbackMarkerMs = now;
                    sendKeepCallback(markerClickCallback, payload);
                }
            } catch (Exception e) {
                Log.e("MapboxPlugin", "Failed to handle marker click", e);
            }

            return true;
        };
        pointAnnotationManager.addClickListener(markerTapListener);

        return true;
    }

    private boolean ensureBoundaryAnnotationManager() {
        if (mapView == null) {
            return false;
        }

        if (boundaryAnnotationManager != null) {
            return true;
        }

        AnnotationPlugin annotationPlugin = mapView.getPlugin(Plugin.MAPBOX_ANNOTATION_PLUGIN_ID);
        if (annotationPlugin == null) {
            return false;
        }

        boundaryAnnotationManager = PolygonAnnotationManagerKt.createPolygonAnnotationManager(annotationPlugin, null);
        return true;
    }

    private void startBoundaryDrawing(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            if (!ensureBoundaryDrawingLineManager()
                    || !ensureBoundaryDrawingPointManager()
                    || !ensureBoundaryAnnotationManager()) {
                callback.error("MAPBOX_DRAWING_INIT_FAILED");
                return;
            }

            clearBoundaryDrawingInternal();

            isBoundaryDrawing = true;

            callback.success();
        });
    }

    private void addBoundaryDrawingPoint(Point point) {
        if (!isBoundaryDrawing || point == null) return;

        boundaryDrawingPoints.add(point);

        redrawBoundaryDrawing();
        notifyBoundaryAreaChanged();
    }

    private void undoBoundaryPoint(CallbackContext callback) {
        runForSession(() -> {
            if (!isBoundaryDrawing) {
                callback.error("MAPBOX_DRAWING_NOT_ACTIVE");
                return;
            }

            if (boundaryDrawingPoints.isEmpty()) {
                callback.error("MAPBOX_NOTHING_TO_UNDO");
                return;
            }

            // Remove only the most recently added vertex.
            int lastIndex = boundaryDrawingPoints.size() - 1;
            boundaryDrawingPoints.remove(lastIndex);

            // Rebuild the drawing using the remaining vertices.
            redrawBoundaryDrawing();

            callback.success();
        });
    }

    private void saveBoundaryDrawing(
        JSONObject options,
        CallbackContext callback
    ) {
        runForSession(() -> {
            if (!isBoundaryDrawing) {
                callback.error("MAPBOX_DRAWING_NOT_ACTIVE");
                return;
            }

            if (boundaryDrawingPoints.size() < 3) {
                callback.error("MAPBOX_BOUNDARY_TOO_FEW_POINTS");
                return;
            }

            try {
                JSONArray coordinates = new JSONArray();

                for (Point point : boundaryDrawingPoints) {
                    JSONObject coordinate = new JSONObject();

                    coordinate.put("lat", point.latitude());
                    coordinate.put("lon", point.longitude());

                    coordinates.put(coordinate);
                }

                JSONObject result = new JSONObject();

                result.put("name", options.optString("name", ""));
                result.put("geometry", coordinates);
                result.put("count", boundaryDrawingPoints.size());
                result.put(
                    "areaAcres",
                    calculateBoundaryAreaAcres(boundaryDrawingPoints)
                );

                // Preserve the completed polygon on the map.
                if (boundaryDrawingPolygon != null) {
                    completedBoundaryDrawingPolygons.add(
                        boundaryDrawingPolygon
                    );

                    // Detach it from the active drawing session.
                    boundaryDrawingPolygon = null;
                }

                // Remove only the active drawing line and vertex markers.
                removeBoundaryDrawingLineAndVertices();

                // Reset active drawing state.
                boundaryDrawingPoints.clear();
                isBoundaryDrawing = false;

                callback.success(result);
            } catch (Exception e) {
                callback.error("MAPBOX_BOUNDARY_SAVE_FAILED");
            }
        });
    }

    private double calculateBoundaryAreaAcres(List<Point> points) {
        if (points == null || points.size() < 3) {
            return 0.0;
        }

        final double earthRadius = 6378137.0;
        double total = 0.0;

        for (int i = 0; i < points.size(); i++) {
            Point current = points.get(i);
            Point next = points.get((i + 1) % points.size());

            double lat1 = Math.toRadians(current.latitude());
            double lat2 = Math.toRadians(next.latitude());

            double lon1 = Math.toRadians(current.longitude());
            double lon2 = Math.toRadians(next.longitude());

            total += (lon2 - lon1) *
                (2.0 + Math.sin(lat1) + Math.sin(lat2));
        }

        double areaSquareMeters =
            Math.abs(total * earthRadius * earthRadius / 2.0);

        return areaSquareMeters / 4046.8564224;
    }

    private void notifyBoundaryAreaChanged() {
        if (boundaryAreaCallback == null) {
            return;
        }

        try {
            JSONObject result = new JSONObject();

            double areaAcres =
                calculateBoundaryAreaAcres(boundaryDrawingPoints);

            result.put("areaAcres", areaAcres);
            result.put("pointCount", boundaryDrawingPoints.size());

            sendKeepCallback(boundaryAreaCallback, result);
        } catch (Exception e) {
            Log.e("MapboxPlugin", "Boundary area callback failed", e);
        }
    }

    private void cancelBoundaryDrawing(CallbackContext callback) {
        runForSession(() -> {
            clearBoundaryDrawingInternal();
            callback.success();
        });
    }

    private void clearBoundaryDrawingInternal() {
        isBoundaryDrawing = false;

        boundaryDrawingPoints.clear();
        removeBoundaryDrawingLineAndVertices();
        removeBoundaryDrawingPolygon();
    }

    /** Removes the in-progress line and vertex circles; a saved polygon is kept. */
    private void removeBoundaryDrawingLineAndVertices() {
        if (boundaryDrawingLine != null
                && boundaryDrawingLineManager != null) {
            boundaryDrawingLineManager.delete(boundaryDrawingLine);
            boundaryDrawingLine = null;
        }

        if (boundaryDrawingPointManager != null && !boundaryDrawingPointAnnotations.isEmpty()) {
            boundaryDrawingPointManager.delete(new ArrayList<>(boundaryDrawingPointAnnotations));
        }

        boundaryDrawingPointAnnotations.clear();
    }

    private void removeBoundaryDrawingPolygon() {
        if (boundaryDrawingPolygon != null
                && boundaryDrawingPolygonManager != null) {
            boundaryDrawingPolygonManager.delete(boundaryDrawingPolygon);
            boundaryDrawingPolygon = null;
        }
    }

    private void redrawBoundaryDrawing() {
        if (boundaryDrawingLineManager == null
                || boundaryDrawingPointManager == null) {
            return;
        }

        removeBoundaryDrawingLineAndVertices();
        removeBoundaryDrawingPolygon();

        if (boundaryDrawingPoints.isEmpty()) return;

        if (boundaryDrawingPoints.size() >= 2) {
            boundaryDrawingLine =
                boundaryDrawingLineManager.create(
                    new PolylineAnnotationOptions()
                        .withPoints(new ArrayList<>(boundaryDrawingPoints))
                        .withLineColor("#FF0000")
                        .withLineWidth(DEFAULT_BOUNDARY_LINE_WIDTH)
                );
        }

        for (Point point : boundaryDrawingPoints) {
            CircleAnnotationOptions pointOptions =
                new CircleAnnotationOptions()
                    .withPoint(point)
                    .withCircleColor("#FF0000")
                    .withCircleRadius(6.0)
                    .withCircleStrokeColor("#FFFFFF")
                    .withCircleStrokeWidth(2.0);

            boundaryDrawingPointAnnotations.add(
                boundaryDrawingPointManager.create(pointOptions)
            );
        }

        if (boundaryDrawingPoints.size() >= 3) {
            List<Point> closedRing =
                new ArrayList<>(boundaryDrawingPoints);

            closedRing.add(boundaryDrawingPoints.get(0));

            if (ensureBoundaryAnnotationManager()) {
                boundaryDrawingPolygonManager = boundaryAnnotationManager;
                boundaryDrawingPolygon =
                    boundaryDrawingPolygonManager.create(
                        new PolygonAnnotationOptions()
                            .withPoints(Collections.singletonList(closedRing))
                            .withFillColor("#FF0000")
                            .withFillOpacity(DEFAULT_BOUNDARY_FILL_OPACITY)
                            .withFillOutlineColor("#FF0000")
                    );
            }
        }
    }

    private boolean ensureBoundaryDrawingLineManager() {
        if (mapView == null) return false;

        if (boundaryDrawingLineManager != null) return true;

        AnnotationPlugin annotationPlugin =
            mapView.getPlugin(Plugin.MAPBOX_ANNOTATION_PLUGIN_ID);

        if (annotationPlugin == null) return false;

        boundaryDrawingLineManager =
            PolylineAnnotationManagerKt.createPolylineAnnotationManager(
                annotationPlugin,
                null
            );

        return true;
    }

    private boolean ensureBoundaryDrawingPointManager() {
        if (mapView == null) return false;

        if (boundaryDrawingPointManager != null) return true;

        AnnotationPlugin annotationPlugin =
            mapView.getPlugin(Plugin.MAPBOX_ANNOTATION_PLUGIN_ID);

        if (annotationPlugin == null) return false;

        boundaryDrawingPointManager =
            CircleAnnotationManagerKt.createCircleAnnotationManager(
                annotationPlugin,
                null
            );

        return true;
    }

    private boolean sendMarkerClickIfNear(Point point) {
        if (markerPointsByRecordId.isEmpty()) {
            return false;
        }

        if (mapView == null) {
            return false;
        }

        // Hit-test on screen, like iOS: a tap counts only when it lands on the
        // drawn pin (36x48 dp, bottom-anchored), widened to the same 44x48 area
        // iOS uses. A fixed ground distance grew with zoom and swallowed map
        // taps when zoomed in, and shrank to a few pixels when zoomed out.
        float density = cordova.getActivity().getResources().getDisplayMetrics().density;
        double halfWidth = MARKER_HIT_WIDTH_DP / 2.0 * density;
        double height = MARKER_HIT_HEIGHT_DP * density;
        ScreenCoordinate tap = mapView.getMapboxMap().pixelForCoordinate(point);

        String nearestId = "";
        double nearestDistance = Double.MAX_VALUE;

        for (Map.Entry<String, Point> entry : markerPointsByRecordId.entrySet()) {
            MarkerStyle entryStyle = markerStylesByRecordId.get(entry.getKey());
            if (entryStyle != null && entryStyle.badge != null) {
                continue;   // badges never take taps
            }
            ScreenCoordinate tip = mapView.getMapboxMap().pixelForCoordinate(entry.getValue());
            double dx = tap.getX() - tip.getX();
            double dy = tap.getY() - tip.getY();
            if (Math.abs(dx) > halfWidth || dy < -height || dy > 0) {
                continue;
            }

            // Overlapping pins: pick the one whose centre is closest to the tap.
            double fromCentre = Math.hypot(dx, dy + height / 2.0);
            if (fromCentre < nearestDistance) {
                nearestDistance = fromCentre;
                nearestId = entry.getKey();
            }
        }

        if (nearestId.isEmpty()) {
            return false;
        }

        try {
            MarkerStyle style = markerStylesByRecordId.get(nearestId);
            String type = (style != null && style.isFind) ? "Find" : "Waypoint";

            JSONObject payload = new JSONObject();
            payload.put("id", nearestId);
            payload.put("type", type);
            payload.put("isOnline", style == null || style.isOnline);
            long now = System.currentTimeMillis();
            if (now - lastKeepCallbackMarkerMs >= CALLBACK_RATE_LIMIT_MS) {
                lastKeepCallbackMarkerMs = now;
                sendKeepCallback(markerClickCallback, payload);
            }
        } catch (Exception ignored) {
        }

        return true;
    }

    private void addMarker(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            String id = options.optString("id", String.valueOf(System.currentTimeMillis()));
            double latitude = options.optDouble("latitude", 0.0);
            double longitude = options.optDouble("longitude", 0.0);
            MarkerStyle style = markerStyle(
                options.optBoolean("isFind", false),
                options.optString("pinColor", null),
                options.optString("imageUrl", ""),
                "photo".equals(options.optString("pinStyle", "")),
                options.optBoolean("isOnline", true),
                options.optBoolean("isPublic", true),
                !options.isNull("isFind")
            );

            if (!isValidLatitude(latitude) || !isValidLongitude(longitude)) {
                callback.error("MAPBOX_INVALID_COORDINATES");
                return;
            }

            if (options.has("badge") && !options.isNull("badge")) {
                MarkerStyle.Badge badge = readBadge(options.optJSONObject("badge"));
                if (badge == null) {
                    callback.error("MAPBOX_INVALID_BADGE");
                    return;
                }
                style = MarkerStyle.badge(badge);
            }

            if (style == null) {
                callback.error(MARKER_IMAGE_NOT_ALLOWED);
                return;
            }

            if (!addMarkerInternal(id, latitude, longitude, style)) {
                callback.error("MAPBOX_MARKER_LIMIT_EXCEEDED");
                return;
            }

            try {
                JSONObject result = new JSONObject();
                result.put("id", id);
                callback.success(result);
            } catch (Exception e) {
                callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
            }
        });
    }

    private void loadMarkers(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            if (!ensurePointAnnotationManager()) {
                callback.error("MAPBOX_MARKER_LIMIT_EXCEEDED");
                return;
            }

            JSONArray markers = options.optJSONArray("markers");
            if (markers == null) { callback.success(); return; }
            java.util.Set<String> ids = new java.util.HashSet<>();
            if (!options.optBoolean("replace", true)) ids.addAll(markerAnnotationsByRecordId.keySet());
            MarkerStyle[] styles = new MarkerStyle[markers.length()];
            for (int i = 0; i < markers.length(); i++) {
                JSONObject marker = markers.optJSONObject(i);
                if (marker == null) continue;
                String id = marker.optString("Id", String.valueOf(i));
                if (id.isEmpty() || id.length() > 256) { callback.error("MAPBOX_INVALID_MARKER_ID"); return; }
                styles[i] = markerStyle(
                    marker.optBoolean("IsFind", false),
                    marker.optString("PinColor", null),
                    marker.optString("ImageUrl", ""),
                    "photo".equals(marker.optString("PinStyle", "")),
                    marker.optBoolean("IsOnline", true),
                    marker.optBoolean("IsPublic", true),
                    !marker.isNull("IsFind")
                );
                if (styles[i] == null) { callback.error(MARKER_IMAGE_NOT_ALLOWED); return; }
                ids.add(id);
            }
            if (markers.length() > MAX_MARKERS || ids.size() > MAX_MARKERS) {
                callback.error("MAPBOX_TOO_MANY_MARKERS");
                return;
            }
            if (options.optBoolean("replace", true)) clearMarkersInternal();

            // Create the whole batch in one call. Each single create() or delete()
            // rebuilds the manager's GeoJSON, which made large loads quadratic.
            Map<String, Integer> batchIndex = new HashMap<>();
            List<String> batchIds = new ArrayList<>();
            List<Point> batchPoints = new ArrayList<>();
            List<MarkerStyle> batchStyles = new ArrayList<>();
            for (int i = 0; i < markers.length(); i++) {
                JSONObject marker = markers.optJSONObject(i);
                if (marker == null) {
                    continue;
                }

                double markerLat = marker.optDouble("Latitude", 0.0);
                double markerLng = marker.optDouble("Longitude", 0.0);
                if (!isValidLatitude(markerLat) || !isValidLongitude(markerLng)) {
                    continue;
                }

                String id = marker.optString("Id", String.valueOf(i));
                Point point = Point.fromLngLat(markerLng, markerLat);
                Integer slot = batchIndex.get(id);
                if (slot != null) {
                    // A later duplicate id replaces the earlier one, as sequential adds did.
                    batchPoints.set(slot, point);
                    batchStyles.set(slot, styles[i]);
                    continue;
                }
                batchIndex.put(id, batchIds.size());
                batchIds.add(id);
                batchPoints.add(point);
                batchStyles.add(styles[i]);
            }

            List<PointAnnotation> replaced = new ArrayList<>();
            for (String id : batchIds) {
                PointAnnotation old = markerAnnotationsByRecordId.get(id);
                if (old != null) replaced.add(old);
            }
            if (!replaced.isEmpty()) {
                pointAnnotationManager.delete(replaced);
                for (String id : batchIds) forgetMarker(id);
            }

            List<PointAnnotationOptions> batchOptions = new ArrayList<>();
            for (int i = 0; i < batchIds.size(); i++) {
                batchOptions.add(markerOptions(batchPoints.get(i), batchStyles.get(i)));
            }
            List<PointAnnotation> created = batchOptions.isEmpty()
                ? Collections.<PointAnnotation>emptyList()
                : pointAnnotationManager.create(batchOptions);
            for (int i = 0; i < created.size(); i++) {
                registerMarker(batchIds.get(i), created.get(i), batchPoints.get(i), batchStyles.get(i));
            }

            callback.success();
        });
    }

private boolean addMarkerInternal(
        String id,
        double latitude,
        double longitude) {

    return addMarkerInternal(id, latitude, longitude, MarkerStyle.DEFAULT);
}

private boolean addMarkerInternal(
        String id,
        double latitude,
        double longitude,
        MarkerStyle style) {

    if (!ensurePointAnnotationManager()) {
        return false;
    }

    if (id == null || id.isEmpty() || id.length() > 256
            || (!markerAnnotationsByRecordId.containsKey(id)
                && markerAnnotationsByRecordId.size() >= MAX_MARKERS)) {
        return false;
    }

    removeMarkerInternal(id);

    Point point = Point.fromLngLat(longitude, latitude);
    PointAnnotation annotation =
        pointAnnotationManager.create(markerOptions(point, style));
    registerMarker(id, annotation, point, style);
    return true;
}

    private PointAnnotationOptions markerOptions(Point point, MarkerStyle style) {
        float density = cordova.getActivity().getResources().getDisplayMetrics().density;
        if (style.badge != null) {
            // Badges sit centred on their point, like a track's start or end dot.
            MarkerStyle.Badge badge = style.badge;
            return new PointAnnotationOptions()
                .withPoint(point)
                .withIconImage(markerIcons.badge(badge.text, badge.fill, badge.textColor, badge.border, density))
                .withIconAnchor(IconAnchor.CENTER)
                .withIconSize(MarkerIcons.ICON_SIZE);
        }
        return new PointAnnotationOptions()
            .withPoint(point)
            // Every marker uses the Find (square) / Waypoint (circle) design; pinStyle "photo"
            // is still accepted from older screens but no longer selects a different pin.
            // Private markers (isPublic: false) show a lock tile instead of their image.
            // Plain location pins (no isFind) and offline markers without an image show the classic red pin.
            .withIconImage(!style.isPublic
                ? markerIcons.lockedPin(style.color, style.isFind, density)
                : style.classicPin
                ? markerIcons.offlinePin(style.color, density)
                : markerIcons.pin(style.color, style.isFind, style.imageUrl, density))
            .withIconAnchor(IconAnchor.BOTTOM)
            .withIconSize(MarkerIcons.ICON_SIZE);
    }

    private void registerMarker(String id, PointAnnotation annotation, Point point, MarkerStyle style) {
        markerRecordIds.put(annotation.getId(), id);
        markerAnnotationsByRecordId.put(id, annotation);
        markerPointsByRecordId.put(id, point);
        markerStylesByRecordId.put(id, style);

        if (style.imageUrl != null && !markerIcons.hasImage(style.imageUrl)) {
            requestMarkerImage(id, style.imageUrl);
        }
    }

    /** Returns null when imageUrl is not an allowed image source. */
    private MarkerStyle markerStyle(boolean isFind, String pinColor, String rawImageUrl) {
        return markerStyle(isFind, pinColor, rawImageUrl, false);
    }

    private MarkerStyle markerStyle(boolean isFind, String pinColor, String rawImageUrl, boolean photo) {
        return markerStyle(isFind, pinColor, rawImageUrl, photo, true);
    }

    private MarkerStyle markerStyle(boolean isFind, String pinColor, String rawImageUrl, boolean photo, boolean isOnline) {
        return markerStyle(isFind, pinColor, rawImageUrl, photo, isOnline, true);
    }

    private MarkerStyle markerStyle(boolean isFind, String pinColor, String rawImageUrl, boolean photo,
            boolean isOnline, boolean isPublic) {
        return markerStyle(isFind, pinColor, rawImageUrl, photo, isOnline, isPublic, true);
    }

    /**
     * findGiven is false when the caller sent no isFind / IsFind at all: a plain location pin
     * (for example a searched place), not a Find or Waypoint.
     */
    private MarkerStyle markerStyle(boolean isFind, String pinColor, String rawImageUrl, boolean photo,
            boolean isOnline, boolean isPublic, boolean findGiven) {
        String trimmedUrl = rawImageUrl == null ? "" : rawImageUrl.trim();
        // Classic red teardrop: public, no image, and either offline or a plain location pin.
        boolean classicPin = isPublic && trimmedUrl.isEmpty() && (!isOnline || !findGiven);
        int defaultColor = classicPin ? MarkerIcons.OFFLINE_PIN_COLOR
            : isFind ? MarkerIcons.FIND_PIN_COLOR : MarkerIcons.DEFAULT_PIN_COLOR;
        int color = MarkerIcons.parseColor(pinColor, defaultColor);
        if (!isPublic) {
            // Private markers show the lock tile; their image is never validated or downloaded.
            return new MarkerStyle(color, isFind, null, photo, isOnline, false);
        }
        String imageUrl = trimmedUrl;
        if (imageUrl.isEmpty()) {
            return new MarkerStyle(color, isFind, null, photo, isOnline, true, classicPin);
        }
        if (!MapboxSecurity.markerImageAllowed(imageUrl, allowedMarkerImageHosts())) {
            return null;
        }
        return new MarkerStyle(color, isFind, imageUrl, photo, isOnline);
    }

    private String allowedMarkerImageHosts() {
        return preferences.getString("MAPBOX_ALLOWED_MARKER_IMAGE_HOSTS", "");
    }

    /** The badge of addMarker, or null when it is not valid. */
    private static MarkerStyle.Badge readBadge(JSONObject badge) {
        if (badge == null) return null;
        Object rawText = badge.opt("text");
        if (!(rawText instanceof String)) return null;
        String text = ((String) rawText).trim();
        if (text.isEmpty() || text.length() > MarkerIcons.BADGE_MAX_TEXT) return null;
        // At most two lines, split by one "\n".
        if (text.indexOf('\r') >= 0 || text.indexOf('\n') != text.lastIndexOf('\n')) return null;
        Integer fill = badgeColor(badge, "backgroundColor", MarkerIcons.BADGE_DEFAULT_FILL);
        Integer textColor = badgeColor(badge, "textColor", MarkerIcons.BADGE_DEFAULT_TEXT);
        Integer border = badgeColor(badge, "borderColor", MarkerIcons.BADGE_DEFAULT_BORDER);
        if (fill == null || textColor == null || border == null) return null;
        return new MarkerStyle.Badge(text, fill, textColor, border);
    }

    /** The colour under {@code key}, {@code fallback} when absent, or null when it is not a colour. */
    private static Integer badgeColor(JSONObject badge, String key, int fallback) {
        if (!badge.has(key) || badge.isNull(key)) return fallback;
        Object raw = badge.opt(key);
        if (!(raw instanceof String)) return null;
        int parsed = MarkerIcons.parseColor((String) raw, 0);
        if (parsed == 0 && MarkerIcons.parseColor((String) raw, 1) == 1) return null;
        return parsed;
    }

    // Markers show a plain pin until their image arrives; one download serves every marker using it.
    private OfflineManager startupManager;
    private Cancelable startupLoad;
    private Runnable startupTimeout;

    private void stopStartupStyle() {
        if (startupTimeout != null) styleHandler.removeCallbacks(startupTimeout);
        startupTimeout = null;
        startupManager = null;
        if (startupLoad != null) startupLoad.cancel();
        startupLoad = null;
    }

    private void prepareOfflineStyle(String url, CallbackContext callback) {
        if (!styleAllowed(url)) { callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED"); return; }
        if (startupManager != null || isOfflineDownloading) { callback.error("MAPBOX_DOWNLOAD_IN_PROGRESS"); return; }
        String token = getAccessToken();
        if (token.isEmpty()) { callback.error("MAPBOX_TOKEN_MISSING"); return; }
        TileStore previous = MapboxMapsOptions.getTileStore();
        String path = MapboxMapsOptions.getDataPath();
        try {
            MapboxOptions.setAccessToken(token);
            MapboxMapsOptions.setTileStore(legacyOfflineTileStore());
            MapboxMapsOptions.setDataPath(ensureDataPath(new File(offlineRegionRoot(true), "shared-data")));
            OfflineManager manager = new OfflineManager();
            startupManager = manager;
            startupTimeout = () -> {
                if (startupManager != manager) return;
                stopStartupStyle();
                callback.error("MAPBOX_STYLE_PACK_TIMEOUT");
            };
            styleHandler.postDelayed(startupTimeout, 90000);
            manager.getAllStylePacks(result -> styleHandler.post(() -> {
                if (startupManager != manager) return;
                if (!result.isValue()) {
                    stopStartupStyle();
                    callback.error("MAPBOX_REGION_READ_FAILED");
                    return;
                }
                boolean existing = false;
                for (com.mapbox.maps.StylePack pack : result.getValue()) {
                    if (!url.equals(pack.getStyleURI()) || pack.getRequiredResourceCount() == 0
                            || pack.getCompletedResourceCount() < pack.getRequiredResourceCount()) continue;
                    if (pack.getExpires() == null || pack.getExpires().after(new java.util.Date())) {
                        stopStartupStyle();
                        callback.success("available");
                        return;
                    }
                    existing = true;
                }
                final boolean stale = existing;
                if (activeOfflineRegionId != null) {
                    stopStartupStyle();
                    if (stale) callback.success("stale"); else callback.error("MAPBOX_OFFLINE_MAP_ACTIVE");
                    return;
                }
                try {
                    StylePackLoadOptions options = new StylePackLoadOptions.Builder()
                        .glyphsRasterizationMode(GlyphsRasterizationMode.IDEOGRAPHS_RASTERIZED_LOCALLY)
                        .acceptExpired(false).build();
                    startupLoad = manager.loadStylePack(url, options, progress -> {}, loaded -> styleHandler.post(() -> {
                        if (startupManager != manager) return;
                        startupLoad = null;
                        stopStartupStyle();
                        if (loaded.isValue() && loaded.getValue().getRequiredResourceCount() > 0
                                && loaded.getValue().getCompletedResourceCount() >= loaded.getValue().getRequiredResourceCount())
                            callback.success("downloaded");
                        else if (stale) callback.success("stale");
                        else callback.error("MAPBOX_STYLE_PACK_DOWNLOAD_FAILED");
                    }));
                } catch (RuntimeException error) {
                    stopStartupStyle();
                    callback.error("MAPBOX_STYLE_PACK_DOWNLOAD_FAILED");
                }
            }));
        } catch (Exception error) {
            stopStartupStyle();
            callback.error("MAPBOX_OFFLINE_STORAGE_FAILED");
        } finally {
            MapboxMapsOptions.setTileStore(previous);
            MapboxMapsOptions.setDataPath(path);
        }
    }

    private void offlineStyleReady(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            String url = options.optString("url", "");
            if (!styleAllowed(url)) { callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED"); return; }
            TileStore previous = MapboxMapsOptions.getTileStore();
            String path = MapboxMapsOptions.getDataPath();
            try {
                MapboxMapsOptions.setTileStore(legacyOfflineTileStore());
                MapboxMapsOptions.setDataPath(ensureDataPath(new File(offlineRegionRoot(true), "shared-data")));
                OfflineManager manager = new OfflineManager();
                manager.getStylePack(url, result -> {
                    boolean ready = result.isValue() && result.getValue().getRequiredResourceCount() > 0
                        && result.getValue().getCompletedResourceCount() >= result.getValue().getRequiredResourceCount();
                    callback.success(ready ? 1 : 0);
                });
            } catch (Exception error) {
                callback.error("MAPBOX_OFFLINE_STORAGE_FAILED");
            } finally {
                MapboxMapsOptions.setTileStore(previous);
                MapboxMapsOptions.setDataPath(path);
            }
        });
    }

    private final MarkerIcons offlineIcons = new MarkerIcons();

    private void offlineMarkerThumbnail(JSONObject options, CallbackContext callback) {
        String url = options.optString("url", "");
        String hosts = allowedMarkerImageHosts();
        if (!url.startsWith("https://") || !MapboxSecurity.markerImageAllowed(url, hosts)) {
            callback.error(MARKER_IMAGE_NOT_ALLOWED); return;
        }
        if (options.optBoolean("wifiOnly", false)) {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                cordova.getActivity().getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm == null || cm.isActiveNetworkMetered()) {
                callback.error("MAPBOX_METERED_NETWORK"); return;
            }
        }
        offlineIcons.load(url, hosts, image -> {
            if (image == null) { callback.error("MAPBOX_MARKER_IMAGE_FAILED"); return; }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                callback.error("MAPBOX_MARKER_IMAGE_FAILED"); return;
            }
            if (out.size() > MapboxSecurity.MAX_MARKER_IMAGE_BYTES) {
                callback.error("MAPBOX_MARKER_IMAGE_FAILED"); return;
            }
            callback.success(android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP));
        });
    }

    private void requestMarkerImage(String id, String imageUrl) {
        if (activeOfflineRegionId != null && !imageUrl.startsWith("data:")) return;
        List<String> waiting = pendingMarkerImages.get(imageUrl);
        if (waiting != null) {
            waiting.add(id);
            return;
        }

        waiting = new ArrayList<>();
        waiting.add(id);
        pendingMarkerImages.put(imageUrl, waiting);

        long generation = sessionGeneration;
        markerIcons.load(imageUrl, allowedMarkerImageHosts(), image ->
            runForGeneration(generation, () -> applyMarkerImage(imageUrl, image)));
    }

    private void applyMarkerImage(String imageUrl, Bitmap image) {
        List<String> waiting = pendingMarkerImages.remove(imageUrl);
        if (waiting == null || image == null || pointAnnotationManager == null) {
            return;
        }

        List<PointAnnotation> changed = new ArrayList<>();
        for (String id : waiting) {
            PointAnnotation annotation = markerAnnotationsByRecordId.get(id);
            MarkerStyle style = markerStylesByRecordId.get(id);
            if (annotation == null || style == null || !imageUrl.equals(style.imageUrl)) {
                continue;
            }
            float density = cordova.getActivity().getResources().getDisplayMetrics().density;
            annotation.setIconImageBitmap(markerIcons.pin(style.color, style.isFind, imageUrl, image, density));
            changed.add(annotation);
        }

        if (!changed.isEmpty()) {
            pointAnnotationManager.update(changed);
        }
    }

    private static final class MarkerStyle {
        static final MarkerStyle DEFAULT = new MarkerStyle(MarkerIcons.DEFAULT_PIN_COLOR, false, null);

        final int color;
        final boolean isFind;
        final String imageUrl;
        final boolean photo;
        /** False for a marker created on the device that has not been synced to the backend yet. */
        final boolean isOnline;
        /** False for a private Find or Waypoint: drawn as a lock tile, image never loaded. */
        final boolean isPublic;
        /** Drawn as the classic red teardrop (offline or plain location pin without an image). */
        final boolean classicPin;
        /** Set for a badge marker: a round label that taps pass through. */
        final Badge badge;

        static final class Badge {
            final String text;
            final int fill;
            final int textColor;
            final int border;

            Badge(String text, int fill, int textColor, int border) {
                this.text = text;
                this.fill = fill;
                this.textColor = textColor;
                this.border = border;
            }
        }

        static MarkerStyle badge(Badge badge) {
            return new MarkerStyle(badge.fill, false, null, false, true, true, false, badge);
        }

        MarkerStyle(int color, boolean isFind, String imageUrl) {
            this(color, isFind, imageUrl, false);
        }

        MarkerStyle(int color, boolean isFind, String imageUrl, boolean photo) {
            this(color, isFind, imageUrl, photo, true);
        }

        MarkerStyle(int color, boolean isFind, String imageUrl, boolean photo, boolean isOnline) {
            this(color, isFind, imageUrl, photo, isOnline, true);
        }

        MarkerStyle(int color, boolean isFind, String imageUrl, boolean photo, boolean isOnline, boolean isPublic) {
            this(color, isFind, imageUrl, photo, isOnline, isPublic, false);
        }

        MarkerStyle(int color, boolean isFind, String imageUrl, boolean photo, boolean isOnline, boolean isPublic,
                boolean classicPin) {
            this(color, isFind, imageUrl, photo, isOnline, isPublic, classicPin, null);
        }

        MarkerStyle(int color, boolean isFind, String imageUrl, boolean photo, boolean isOnline, boolean isPublic,
                boolean classicPin, Badge badge) {
            this.color = color;
            this.isFind = isFind;
            this.imageUrl = imageUrl;
            this.photo = photo;
            this.isOnline = isOnline;
            this.isPublic = isPublic;
            this.classicPin = classicPin;
            this.badge = badge;
        }
    }

    private void removeMarker(JSONObject options, CallbackContext callback) {
        Object value = options.opt("id");
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            callback.error("MAPBOX_MARKER_ID_REQUIRED");
            return;
        }
        String id = (String) value;
        runForSession(() -> {
            try {
                removeMarkerInternal(id);
                callback.success();
            } catch (Exception e) {
                callback.error("MAPBOX_MARKER_REMOVE_FAILED");
            }
        });
    }

    private void removeMarkerInternal(String id) {
        if (id == null || id.isEmpty()) {
            return;
        }

        PointAnnotation annotation = markerAnnotationsByRecordId.get(id);
        if (annotation != null && pointAnnotationManager != null) {
            pointAnnotationManager.delete(annotation);
        }
        forgetMarker(id);
    }

    /** Drops the bookkeeping for a marker whose annotation has already been deleted. */
    private void forgetMarker(String id) {
        PointAnnotation annotation = markerAnnotationsByRecordId.remove(id);
        if (annotation != null) {
            markerRecordIds.remove(annotation.getId());
        }
        markerPointsByRecordId.remove(id);
        markerStylesByRecordId.remove(id);
        // Keep in-flight downloads for other markers, but forget this subscriber.
        for (List<String> waiting : pendingMarkerImages.values()) {
            waiting.removeIf(id::equals);
        }
    }

    private void clearMarkers(CallbackContext callback) {
        runForSession(() -> {
            clearMarkersInternal();
            callback.success();
        });
    }

    private void clearMarkersInternal() {
        if (pointAnnotationManager != null) {
            pointAnnotationManager.deleteAll();
        }

        markerRecordIds.clear();
        markerAnnotationsByRecordId.clear();
        markerPointsByRecordId.clear();
        markerStylesByRecordId.clear();
    }

    private void loadBoundaries(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            JSONArray boundaries = options.optJSONArray("boundaries");
            int vertices = 0;
            if (boundaries != null) {
                if (boundaries.length() > MAX_BOUNDARIES) {
                    callback.error(
                        "MAPBOX_TOO_MANY_BOUNDARIES"
                    );
                    return;
                }

                for (int i = 0; i < boundaries.length(); i++) {
                    JSONObject boundary = boundaries.optJSONObject(i);
                    JSONArray ring =
                        boundary == null
                            ? null
                            : boundary.optJSONArray("geometry");
                    vertices += ring == null ? 0 : ring.length();
                    if (vertices > MapboxSecurity.MAX_POINTS) {
                        callback.error("MAPBOX_TOO_MANY_BOUNDARY_VERTICES");
                        return;
                    }
                }
            }

            boundaryVisible = options.optBoolean("visible", true);
            boundaryAnnotationOptions.clear();
            clearBoundaryAnnotations();

            if (boundaries != null) {
                String fillColor = options.optString("fillColor", "#2E7D32");
                double fillOpacity = clamp(finiteOption(options, "fillOpacity", 0.18), 0.0, 1.0);
                String lineColor = options.optString("lineColor", "#1B5E20");

                for (int i = 0; i < boundaries.length(); i++) {
                    JSONObject boundary = boundaries.optJSONObject(i);
                    PolygonAnnotationOptions boundaryOptions =
                        boundaryOptionsFromJson(
                            boundary,
                            fillColor,
                            fillOpacity,
                            lineColor
                        );
                    if (boundaryOptions != null) {
                        boundaryAnnotationOptions.add(boundaryOptions);
                    }
                }
            }

            applyBoundaryVisibility();

            try {
                JSONObject result = new JSONObject();
                result.put(
                    "count",
                    boundaryAnnotationOptions.size()
                );
                callback.success(result);
            } catch (Exception e) {
                callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
            }
        });
    }

    private void setBoundaryVisibility(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            boundaryVisible = options.optBoolean("visible", true);
            applyBoundaryVisibility();
            callback.success();
        });
    }

    private void setLayerVisibility(
        JSONObject options,
        CallbackContext callback
    ) {
        final String layerId = options.optString("layerId", "").trim();
        final boolean visible = options.optBoolean("visible", true);

        if (layerId.isEmpty()) {
            callback.error("MAPBOX_LAYER_ID_REQUIRED");
            return;
        }

        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            Style style = mapView.getMapboxMap().getStyle();

            if (style == null) {
                callback.error("MAPBOX_STYLE_NOT_LOADED");
                return;
            }

            try {
                if (!style.styleLayerExists(layerId)) {
                    callback.error("MAPBOX_LAYER_NOT_FOUND");
                    return;
                }

                style.setStyleLayerProperty(
                    layerId,
                    "visibility",
                    Value.valueOf(visible ? "visible" : "none")
                );

                callback.success();
            } catch (Throwable e) {
                callback.error(
                    "MAPBOX_LAYER_VISIBILITY_FAILED"
                );
            }
        });
    }

    /** A style layer with its Mapbox Studio metadata. */
    private static final class LayerMetadata {
        final String id;
        final String type;
        final JSONObject metadata;

        LayerMetadata(String id, String type, JSONObject metadata) {
            this.id = id;
            this.type = type;
            this.metadata = metadata;
        }

        /** The Mapbox Studio folder the layer belongs to, or "". */
        String group() {
            return metadata.optString("mapbox:group", "");
        }
    }

    /**
     * Every layer that has metadata, in drawing order. Reads each layer's metadata
     * instead of parsing the whole style JSON, which can be large.
     */
    private List<LayerMetadata> layersWithMetadata(Style style) {
        List<LayerMetadata> result = new ArrayList<>();
        for (StyleObjectInfo layer : style.getStyleLayers()) {
            try {
                String json = style.getStyleLayerProperty(layer.getId(), "metadata").getValue().toJson();
                if (json == null || !json.trim().startsWith("{")) continue;
                result.add(new LayerMetadata(layer.getId(), layer.getType(), new JSONObject(json)));
            } catch (Exception ignored) {
                // A layer without readable metadata belongs to no group.
            }
        }
        return result;
    }

    /** The current style, or null after telling the callback why there is none. */
    private Style loadedStyle(CallbackContext callback) {
        if (mapView == null) {
            callback.error("MAPBOX_MAP_NOT_INITIALIZED");
            return null;
        }
        Style style = mapView.getMapboxMap().getStyle();
        if (style == null) {
            callback.error("MAPBOX_STYLE_NOT_LOADED");
        }
        return style;
    }

    private void setLayerGroupVisibility(
        JSONObject options,
        CallbackContext callback
    ) {
        runForSession(() -> {
            try {
                String groupId = options.optString("groupId", "").trim();
                boolean visible = options.optBoolean("visible", true);

                if (groupId.isEmpty()) {
                    callback.error("MAPBOX_GROUP_ID_REQUIRED");
                    return;
                }

                Style style = loadedStyle(callback);
                if (style == null) return;

                String styleJsonString = style.getStyleJSON();
                if (styleJsonString == null || styleJsonString.isEmpty()) {
                    callback.error("MAPBOX_STYLE_LAYERS_UNAVAILABLE");
                    return;
                }

                JSONObject styleJson = new JSONObject(styleJsonString);
                JSONArray layers = styleJson.optJSONArray("layers");
                if (layers == null) {
                    callback.error("MAPBOX_STYLE_LAYERS_UNAVAILABLE");
                    return;
                }

                Value visibility = Value.valueOf(
                    visible ? "visible" : "none"
                );
                JSONArray updatedLayers = new JSONArray();
                JSONArray failedLayers = new JSONArray();
                int matchedLayerCount = 0;

                for (int i = 0; i < layers.length(); i++) {
                    JSONObject layer = layers.optJSONObject(i);
                    if (layer == null) continue;

                    JSONObject metadata = layer.optJSONObject("metadata");
                    if (metadata == null) continue;

                    String layerGroup = metadata.optString(
                        "mapbox:group",
                        ""
                    ).trim();
                    if (!groupId.equals(layerGroup)) continue;

                    matchedLayerCount++;
                    String layerId = layer.optString("id", "").trim();
                    if (layerId.isEmpty()) continue;

                    try {
                        if (!style.styleLayerExists(layerId)) {
                            throw new Exception(
                                "MAPBOX_LAYER_NOT_FOUND"
                            );
                        }

                        style.setStyleLayerProperty(
                            layerId,
                            "visibility",
                            visibility
                        );
                        updatedLayers.put(layerId);
                    } catch (Exception layerError) {
                        JSONObject failure = new JSONObject();
                        failure.put("layerId", layerId);
                        failure.put("error", layerError.getMessage());
                        failedLayers.put(failure);
                    }
                }

                if (updatedLayers.length() == 0) {
                    JSONObject errorResult = new JSONObject();
                    errorResult.put("groupId", groupId);
                    errorResult.put("matchedLayers", matchedLayerCount);
                    errorResult.put("updatedCount", 0);
                    errorResult.put("failedLayers", failedLayers);
                    Log.w("MapboxPlugin", "setLayerGroupVisibility: no layer updated: " + errorResult);
                    callback.error("MAPBOX_GROUP_PARTIAL_FAILURE");
                    return;
                }

                JSONObject result = new JSONObject();
                result.put("groupId", groupId);
                result.put("visible", visible);
                result.put("updatedCount", updatedLayers.length());
                result.put("updatedLayers", updatedLayers);
                result.put("failedCount", failedLayers.length());
                result.put("failedLayers", failedLayers);
                callback.success(result);
            } catch (Exception e) {
                android.util.Log.e(
                    "MapboxPlugin",
                    "setLayerGroupVisibility failed",
                    e
                );
                callback.error(
                    "MAPBOX_GROUP_VISIBILITY_FAILED"
                );
            }
        });
    }

    private void getLayersByGroup(
        JSONObject options,
        CallbackContext callback
    ) {
        runForSession(() -> {
            try {
                String groupId = options.optString("groupId", "").trim();

                if (groupId.isEmpty()) {
                    callback.error("MAPBOX_GROUP_ID_REQUIRED");
                    return;
                }

                Style style = loadedStyle(callback);
                if (style == null) return;

                JSONArray resultLayers = new JSONArray();
                for (LayerMetadata layer : layersWithMetadata(style)) {
                    if (!groupId.equals(layer.group())) continue;
                    JSONObject layerInfo = new JSONObject();
                    layerInfo.put("id", layer.id);
                    layerInfo.put("name", layer.id);
                    layerInfo.put("type", layer.type);
                    resultLayers.put(layerInfo);
                }

                JSONObject response = new JSONObject();
                response.put("groupId", groupId);
                response.put("totalLayers", resultLayers.length());
                response.put("layers", resultLayers);
                callback.success(response);
            } catch (Exception e) {
                callback.error("MAPBOX_GROUP_LAYERS_READ_FAILED");
            }
        });
    }

    private void clearBoundaries(CallbackContext callback) {
        runForSession(() -> {
            clearBoundariesInternal();
            callback.success();
        });
    }

    private PolygonAnnotationOptions boundaryOptionsFromJson(
        JSONObject boundary,
        String fillColor,
        double fillOpacity,
        String lineColor
    ) {
        if (boundary == null) {
            return null;
        }

        JSONArray geometry = boundary.optJSONArray("geometry");
        if (geometry == null) {
            return null;
        }

        List<Point> ring = new ArrayList<>();
        for (int i = 0; i < geometry.length(); i++) {
            JSONObject coordinate = geometry.optJSONObject(i);
            if (coordinate == null) {
                continue;
            }

            double latitude = readFiniteDouble(
                coordinate,
                "lat",
                "latitude"
            );
            double longitude = readFiniteDouble(
                coordinate,
                "lon",
                "lng",
                "longitude"
            );

            if (!Double.isNaN(latitude)
                    && !Double.isNaN(longitude)
                    && isValidLatitude(latitude)
                    && isValidLongitude(longitude)) {
                ring.add(
                    Point.fromLngLat(longitude, latitude)
                );
            }
        }

        if (ring.size() < 3) {
            return null;
        }

        // Close polygon ring.
        Point firstPoint = ring.get(0);
        Point lastPoint = ring.get(ring.size() - 1);
        if (firstPoint.latitude() != lastPoint.latitude()
                || firstPoint.longitude() != lastPoint.longitude()) {
            ring.add(firstPoint);
        }

        return new PolygonAnnotationOptions()
            .withPoints(Collections.singletonList(ring))
            .withFillColor(fillColor)
            .withFillOpacity(fillOpacity)
            .withFillOutlineColor(lineColor);
    }

    private static boolean isValidLatitude(double lat) {
        return !Double.isNaN(lat) && !Double.isInfinite(lat) && lat >= -90.0 && lat <= 90.0;
    }

    private static boolean isValidLongitude(double lon) {
        return !Double.isNaN(lon) && !Double.isInfinite(lon) && lon >= -180.0 && lon <= 180.0;
    }

    /** JSONObject.optDouble parses the strings "NaN" and "Infinity"; never pass those on. */
    private static double finiteOption(JSONObject options, String key, double fallback) {
        double value = readFiniteDouble(options, key);
        return Double.isNaN(value) ? fallback : value;
    }

    /** The first present key's finite number (numbers or numeric strings), else NaN. */
    private static double readFiniteDouble(JSONObject object, String... keys) {
        for (String key : keys) {
            if (!object.has(key)) {
                continue;
            }

            double value = object.optDouble(key, Double.NaN);
            if (!Double.isNaN(value) && !Double.isInfinite(value)) {
                return value;
            }
        }

        return Double.NaN;
    }

    /** Path line width in pixels: numeric or numeric string, > 0, capped; otherwise the default. */
    private double readLineWidth(JSONObject options) {
        double width = readFiniteDouble(options, "lineWidth");
        if (Double.isNaN(width) || width <= 0) {
            return DEFAULT_PATH_WIDTH;
        }
        return Math.min(width, MAX_PATH_WIDTH);
    }

    /** Path line opacity clamped to 0..1; missing or invalid falls back to fully opaque. */
    private double readLineOpacity(JSONObject options) {
        double opacity = readFiniteDouble(options, "lineOpacity");
        if (Double.isNaN(opacity)) {
            return 1.0;
        }
        return Math.max(0.0, Math.min(1.0, opacity));
    }

    private void applyBoundaryVisibility() {

        if (!boundaryVisible) {
            clearBoundaryAnnotations();
            return;
        }

        if (!ensureBoundaryAnnotationManager()) {
            return;
        }

        clearBoundaryAnnotations();
        if (!boundaryAnnotationOptions.isEmpty()) {
            boundaryAnnotations.addAll(boundaryAnnotationManager.create(boundaryAnnotationOptions));
        }
    }

    private void clearBoundaryAnnotations() {
        if (boundaryAnnotationManager != null && !boundaryAnnotations.isEmpty()) {
            boundaryAnnotationManager.delete(new ArrayList<>(boundaryAnnotations));
        }

        boundaryAnnotations.clear();
    }

    private void clearBoundariesInternal() {

        boundaryAnnotationOptions.clear();

        clearBoundaryAnnotations();

        boundaryVisible = true;
    }

    // --- Path Tracking Methods ---

    private boolean ensureLineAnnotationManager() {
        if (mapView == null) {
            return false;
        }

        if (lineAnnotationManager != null) {
            return true;
        }

        AnnotationPlugin annotationPlugin = mapView.getPlugin(Plugin.MAPBOX_ANNOTATION_PLUGIN_ID);
        if (annotationPlugin == null) {
            return false;
        }

        lineAnnotationManager = PolylineAnnotationManagerKt.createPolylineAnnotationManager(annotationPlugin, null);
        // Round ends and joins: tracks turn smoothly, and gradient pieces meet without notches.
        lineAnnotationManager.setLineCap(LineCap.ROUND);
        return true;
    }

    /** Length in metres of one segment; segments are never joined to each other. */
    private double segmentDistance(List<Point> segment) {
        double total = 0.0;
        for (int i = 1; i < segment.size(); i++) {
            float[] results = new float[1];
            Location.distanceBetween(
                segment.get(i - 1).latitude(),
                segment.get(i - 1).longitude(),
                segment.get(i).latitude(),
                segment.get(i).longitude(),
                results
            );
            total += results[0];
        }
        return total;
    }

    /**
     * Draws one polyline per finished segment, or, for a loaded path with gradientColors, the
     * TrackGradient pieces. A segment needs two points to be a line.
     */
    private void drawSegmentAnnotations() {
        if (!ensureLineAnnotationManager()) {
            return;
        }
        if (pathGradientColors != null) {
            drawGradientAnnotations();
            return;
        }
        for (List<Point> segment : pathSegments) {
            if (segment.size() < 2) {
                continue;
            }
            pathAnnotations.add(lineAnnotationManager.create(new PolylineAnnotationOptions()
                .withGeometry(LineString.fromLngLats(segment))
                .withLineColor(pathLineColor)
                .withLineWidth(pathLineWidth)
                .withLineOpacity(pathLineOpacity)
                .withLineJoin(LineJoin.ROUND)));
        }
    }

    private void drawGradientAnnotations() {
        List<double[]> segments = new ArrayList<>(pathSegments.size());
        for (List<Point> segment : pathSegments) {
            double[] latLon = new double[segment.size() * 2];
            for (int i = 0; i < segment.size(); i++) {
                latLon[i * 2] = segment.get(i).latitude();
                latLon[i * 2 + 1] = segment.get(i).longitude();
            }
            segments.add(latLon);
        }
        List<PolylineAnnotationOptions> pieces = new ArrayList<>();
        for (TrackGradient.Piece piece : TrackGradient.pieces(segments, pathGradientColors)) {
            pieces.add(new PolylineAnnotationOptions()
                .withGeometry(LineString.fromLngLats(new ArrayList<>(
                    pathSegments.get(piece.segment).subList(piece.start, piece.end + 1))))
                .withLineColor(piece.color)
                .withLineWidth(pathLineWidth)
                .withLineOpacity(pathLineOpacity)
                .withLineJoin(LineJoin.ROUND));
        }
        if (!pieces.isEmpty()) {
            pathAnnotations.addAll(lineAnnotationManager.create(pieces));
        }
    }

    /** gradientColors as ARGB, or null when absent. Throws IllegalArgumentException when invalid. */
    private static int[] readGradientColors(JSONObject options) {
        if (!options.has("gradientColors") || options.isNull("gradientColors")) {
            return null;
        }
        JSONArray values = options.optJSONArray("gradientColors");
        if (values == null || values.length() < 2 || values.length() > TrackGradient.MAX_COLORS) {
            throw new IllegalArgumentException("gradientColors");
        }
        int[] colors = new int[values.length()];
        for (int i = 0; i < values.length(); i++) {
            String value = values.optString(i, null);
            int parsed = MarkerIcons.parseColor(value, 0);
            if (parsed == 0 && MarkerIcons.parseColor(value, 1) == 1) {
                throw new IllegalArgumentException("gradientColors");
            }
            colors[i] = parsed;
        }
        return colors;
    }

    private void updatePathAnnotation() {
        if (currentSegment == null || currentSegment.size() < 2) {
            return;
        }

        if (!ensureLineAnnotationManager()) {
            return;
        }

        // Delete the old annotation for the current segment
        if (currentSegmentAnnotation != null) {
            lineAnnotationManager.delete(currentSegmentAnnotation);
            currentSegmentAnnotation = null;
        }

        if (!isPathVisible) {
            return;
        }

        if (liveChunkSegment != currentSegment) {
            // A new segment: earlier pieces now belong to finished segments.
            liveChunkSegment = currentSegment;
            liveChunkStart = 0;
            liveChunks.clear();
        } else if (!liveChunks.isEmpty() && !lineAnnotationManager.getAnnotations().contains(liveChunks.get(0))) {
            // The path was hidden and shown again: draw this segment's finished pieces again.
            List<PolylineAnnotationOptions> pieces = new ArrayList<>();
            for (int start = 0; start < liveChunkStart; start += PATH_CHUNK_POINTS) {
                pieces.add(pathLineOptions(currentSegment.subList(start, start + PATH_CHUNK_POINTS + 1)));
            }
            liveChunks.clear();
            List<PolylineAnnotation> created = lineAnnotationManager.create(pieces);
            liveChunks.addAll(created);
            pathAnnotations.addAll(created);
        }

        // Freeze full pieces; consecutive pieces share an end point so the line is continuous.
        while (currentSegment.size() - liveChunkStart > PATH_CHUNK_POINTS + 1) {
            PolylineAnnotation piece = lineAnnotationManager.create(pathLineOptions(
                currentSegment.subList(liveChunkStart, liveChunkStart + PATH_CHUNK_POINTS + 1)));
            liveChunks.add(piece);
            pathAnnotations.add(piece);
            liveChunkStart += PATH_CHUNK_POINTS;
        }

        currentSegmentAnnotation = lineAnnotationManager.create(
            pathLineOptions(currentSegment.subList(liveChunkStart, currentSegment.size())));
    }

    private PolylineAnnotationOptions pathLineOptions(List<Point> points) {
        // Copied: the live segment keeps growing after this line is drawn.
        return new PolylineAnnotationOptions()
            .withGeometry(LineString.fromLngLats(new ArrayList<>(points)))
            .withLineColor(pathLineColor)
            .withLineWidth(pathLineWidth)
            .withLineOpacity(pathLineOpacity)
            .withLineJoin(LineJoin.ROUND);
    }

    private void startPathTracking(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            if (isPathTrackingActive) {
                callback.error("MAPBOX_TRACKING_ALREADY_ACTIVE");
                return;
            }

            if (!applyTrackingProfile(options, callback)) return;

            isPathTrackingActive = true;
            isPathTrackingPaused = false;
            isPathVisible = true;
            pathTrackingStartTimeMs = System.currentTimeMillis();
            pathPausedTotalMs = 0L;
            pathPauseStartMs = 0L;
            pathPoints.clear();
            pathAnnotations.clear();
            currentSegmentAnnotation = null;
            pathSegments.clear();
            currentSegment = new ArrayList<>();

            pathLineColor = MarkerIcons.parseColor(options.optString("lineColor", null), DEFAULT_PATH_COLOR);
            pathLineWidth = (float) readLineWidth(options);
            pathLineOpacity = (float) readLineOpacity(options);
            // Live tracking draws one colour; a gradient belongs to a loaded path only.
            pathGradientColors = null;

            String trackCamera = options.optString("trackCamera", "true");
            if ("true".equals(trackCamera)) {
                // Start at the user's current position, even if they are standing still.
                seedPathSegment();
                startUserTracking(callback);
            } else {
                try {
                    JSONObject result = new JSONObject();
                    result.put("status", "started");
                    callback.success(result);
                } catch (Exception e) {
                    callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
                }
            }
        });
    }

    private void stopPathTracking(CallbackContext callback) {
        runForSession(() -> {
            if (!isPathTrackingActive) {
                callback.error("MAPBOX_TRACKING_NOT_ACTIVE");
                return;
            }

            boolean wasPaused = isPathTrackingPaused;
            if (!wasPaused && isUserTrackingEnabled) {
                appendPathFinishPoint();
            }
            isPathTrackingActive = false;
            isPathTrackingPaused = false;
            long nowMs = System.currentTimeMillis();
            if (wasPaused) {
                pathPausedTotalMs += nowMs - pathPauseStartMs;
            }
            // Moving time: wall-clock time minus every pause.
            long durationMs = Math.max(0L, nowMs - pathTrackingStartTimeMs - pathPausedTotalMs);

            // Freeze current segment annotation into the permanent list
            if (currentSegmentAnnotation != null) {
                pathAnnotations.add(currentSegmentAnnotation);
                currentSegmentAnnotation = null;
            }

            // Finish current segment if it has points
            if (currentSegment != null && !currentSegment.isEmpty()) {
                pathSegments.add(currentSegment);
                currentSegment = null;
            }

            // Measured inside each segment so the jump across a pause adds nothing.
            double totalDistance = 0.0;
            for (List<Point> segment : pathSegments) {
                totalDistance += segmentDistance(segment);
            }

            try {
                JSONObject result = new JSONObject();
                JSONArray pointsArray = new JSONArray();
                for (Point point : pathPoints) {
                    JSONObject pointObj = new JSONObject();
                    pointObj.put("lat", point.latitude());
                    pointObj.put("lon", point.longitude());
                    pointsArray.put(pointObj);
                }
                result.put("points", pointsArray);
                result.put("distance", Math.round(totalDistance * 100.0) / 100.0);
                result.put("duration", durationMs);

                // Return segment boundaries
                JSONArray segmentsArray = new JSONArray();
                int startIndex = 0;
                for (List<Point> segment : pathSegments) {
                    JSONObject segmentObj = new JSONObject();
                    segmentObj.put("startIndex", startIndex);
                    segmentObj.put("endIndex", startIndex + segment.size() - 1);
                    segmentsArray.put(segmentObj);
                    startIndex += segment.size();
                }
                result.put("segments", segmentsArray);
                result.put("segmentCount", pathSegments.size());

                callback.success(result);
            } catch (Exception e) {
                callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
            }
        });
    }

    private void pausePathTracking(CallbackContext callback) {
        runForSession(() -> {
            if (!isPathTrackingActive) {
                callback.error("MAPBOX_TRACKING_NOT_ACTIVE");
                return;
            }

            if (isPathTrackingPaused) {
                callback.error("MAPBOX_TRACKING_ALREADY_PAUSED");
                return;
            }

            if (isUserTrackingEnabled) {
                appendPathFinishPoint();
            }
            isPathTrackingPaused = true;
            pathPauseStartMs = System.currentTimeMillis();

            // Freeze current segment annotation into the permanent list
            if (currentSegmentAnnotation != null) {
                pathAnnotations.add(currentSegmentAnnotation);
                currentSegmentAnnotation = null;
            }

            // Finish current segment
            if (currentSegment != null && !currentSegment.isEmpty()) {
                pathSegments.add(currentSegment);
                currentSegment = null;
            }

            try {
                JSONObject result = new JSONObject();
                result.put("status", "paused");
                result.put("segmentCount", pathSegments.size());
                callback.success(result);
            } catch (Exception e) {
                callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
            }
        });
    }

    private void continuePathTracking(CallbackContext callback) {
        runForSession(() -> {
            if (!isPathTrackingActive) {
                callback.error("MAPBOX_TRACKING_NOT_ACTIVE");
                return;
            }

            if (!isPathTrackingPaused) {
                callback.error("MAPBOX_TRACKING_NOT_PAUSED");
                return;
            }

            isPathTrackingPaused = false;
            pathPausedTotalMs += System.currentTimeMillis() - pathPauseStartMs;
            pathPauseStartMs = 0L;
            currentSegment = new ArrayList<>();
            if (isUserTrackingEnabled) {
                seedPathSegment();
            }

            try {
                JSONObject result = new JSONObject();
                result.put("status", "continued");
                result.put("segmentCount", pathSegments.size() + 1);
                callback.success(result);
            } catch (Exception e) {
                callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
            }
        });
    }

    private void loadPath(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            if (isPathTrackingActive) {
                callback.error("MAPBOX_TRACKING_IN_PROGRESS");
                return;
            }

            JSONArray pointsArray = options.optJSONArray("points");
            if (pointsArray == null || pointsArray.length() < 2 || pointsArray.length() > MapboxSecurity.MAX_POINTS) {
                callback.error("MAPBOX_INVALID_PATH_POINT_COUNT");
                return;
            }

            int lineColor = MarkerIcons.parseColor(options.optString("lineColor", null), DEFAULT_PATH_COLOR);
            double lineWidth = readLineWidth(options);
            double lineOpacity = readLineOpacity(options);
            int[] gradientColors;
            try {
                gradientColors = readGradientColors(options);
            } catch (IllegalArgumentException e) {
                callback.error("MAPBOX_INVALID_GRADIENT");
                return;
            }

            // Keep each valid point's original index so segment ranges still line up
            // when invalid points are skipped.
            List<Point> validPoints = new ArrayList<>();
            List<Integer> validIndexes = new ArrayList<>();
            for (int i = 0; i < pointsArray.length(); i++) {
                JSONObject pointObj = pointsArray.optJSONObject(i);
                if (pointObj == null) continue;
                double lat = readFiniteDouble(pointObj, "lat", "latitude");
                double lon = readFiniteDouble(pointObj, "lon", "lng", "longitude");
                if (!Double.isNaN(lat) && !Double.isNaN(lon)
                        && isValidLatitude(lat) && isValidLongitude(lon)) {
                    validPoints.add(Point.fromLngLat(lon, lat));
                    validIndexes.add(i);
                }
            }

            if (validPoints.size() < 2) {
                callback.error("MAPBOX_PATH_TOO_FEW_VALID_POINTS");
                return;
            }

            // Optional segments keep the pause gaps; without them the path is one line.
            List<List<Point>> nextSegments = new ArrayList<>();
            JSONArray segmentsArray = options.optJSONArray("segments");
            if (segmentsArray != null) {
                int segmentLimit = Math.min(segmentsArray.length(), MAX_PATH_SEGMENTS);
                for (int s = 0; s < segmentLimit; s++) {
                    JSONObject segmentObj = segmentsArray.optJSONObject(s);
                    if (segmentObj == null) continue;
                    int startIndex = segmentObj.optInt("startIndex", -1);
                    int endIndex = segmentObj.optInt("endIndex", -1);
                    if (startIndex < 0 || endIndex < startIndex) continue;
                    List<Point> part = new ArrayList<>();
                    for (int k = 0; k < validPoints.size(); k++) {
                        int original = validIndexes.get(k);
                        if (original >= startIndex && original <= endIndex) {
                            part.add(validPoints.get(k));
                        }
                    }
                    if (!part.isEmpty()) {
                        nextSegments.add(part);
                    }
                }
            }
            if (nextSegments.isEmpty()) {
                nextSegments.add(new ArrayList<>(validPoints));
            }

            if (!ensureLineAnnotationManager()) {
                callback.error("MAPBOX_PATH_LAYER_UNAVAILABLE");
                return;
            }

            pathGradientColors = gradientColors;
            pathLineColor = lineColor;
            pathLineWidth = (float) lineWidth;
            pathLineOpacity = (float) lineOpacity;
            isPathVisible = true;
            pathPoints.clear();
            pathPoints.addAll(validPoints);
            pathSegments.clear();
            pathSegments.addAll(nextSegments);
            // A loaded path replaces any live segment.
            if (currentSegment != null) currentSegment.clear();

            // Clear any existing path annotations
            for (PolylineAnnotation ann : pathAnnotations) {
                lineAnnotationManager.delete(ann);
            }
            pathAnnotations.clear();

            drawSegmentAnnotations();

            try {
                JSONObject result = new JSONObject();
                result.put("status", "loaded");
                result.put("pointCount", pathPoints.size());
                result.put("segmentCount", pathSegments.size());
                callback.success(result);
            } catch (Exception e) {
                callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
            }
        });
    }

    private void clearPaths(CallbackContext callback) {
        runForSession(() -> {
            if (lineAnnotationManager != null) {
                for (PolylineAnnotation ann : pathAnnotations) {
                    lineAnnotationManager.delete(ann);
                }
                if (currentSegmentAnnotation != null) {
                    lineAnnotationManager.delete(currentSegmentAnnotation);
                    currentSegmentAnnotation = null;
                }
            }
            pathAnnotations.clear();
            pathPoints.clear();
            // Segment indices returned by stopPathTracking must match the points.
            pathSegments.clear();
            if (currentSegment != null) currentSegment.clear();
            callback.success();
        });
    }

    private void setPathVisibility(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            boolean visible = options.optBoolean("visible", true);
            boolean wasVisible = isPathVisible;

            isPathVisible = visible;

            if (!visible) {
                // Hide: delete all annotations from map
                if (lineAnnotationManager != null) {
                    for (PolylineAnnotation ann : pathAnnotations) {
                        lineAnnotationManager.delete(ann);
                    }
                    if (currentSegmentAnnotation != null) {
                        lineAnnotationManager.delete(currentSegmentAnnotation);
                        currentSegmentAnnotation = null;
                    }
                }
                pathAnnotations.clear();
            } else {
                // Show: bring back the finished segments (only if they were hidden, so a
                // repeated call does not stack duplicates), then the live segment.
                if (!wasVisible) {
                    drawSegmentAnnotations();
                }
                updatePathAnnotation();
            }

            callback.success();
        });
    }

    private void sendKeepCallback(CallbackContext callback, JSONObject payload) {
        if (callback == null) {
            return;
        }

        PluginResult result = new PluginResult(PluginResult.Status.OK, payload);
        result.setKeepCallback(true);
        callback.sendPluginResult(result);
    }

    private void getCamera(CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            try {
                JSONObject result = new JSONObject();
                result.put("latitude", mapView.getMapboxMap().getCameraState().getCenter().latitude());
                result.put("longitude", mapView.getMapboxMap().getCameraState().getCenter().longitude());
                result.put("zoom", mapView.getMapboxMap().getCameraState().getZoom());
                result.put("bearing", mapView.getMapboxMap().getCameraState().getBearing());
                result.put("pitch", mapView.getMapboxMap().getCameraState().getPitch());
                callback.success(result);
            } catch (Exception e) {
                callback.error(sanitizeError("MAPBOX_INTERNAL_ERROR", e));
            }
        });
    }

    private void getCurrentLocationAccuracy(final CallbackContext callbackContext) {
        runForSession(() -> {
            if (!hasLocationPermission()) {
                Log.d("MapboxPlugin", "getCurrentLocationAccuracy: location permission not granted");
                deliverAccuracy(callbackContext, -1f, "Unknown");
                return;
            }

            if (fusedLocationClient == null) {
                fusedLocationClient = LocationServices
                    .getFusedLocationProviderClient(cordova.getActivity());
            }

            fusedLocationClient.getLastLocation()
                .addOnSuccessListener(last -> {
                    if (last != null
                            && last.hasAccuracy()
                            && System.currentTimeMillis() - last.getTime()
                            <= MAX_LOCATION_AGE_MS) {
                        deliverAccuracy(
                            callbackContext,
                            last.getAccuracy(),
                            getAccuracyLabel(last.getAccuracy())
                        );
                        return;
                    }
                    useLocationManagerCache(callbackContext);
                })
                .addOnFailureListener(e -> useLocationManagerCache(callbackContext));
        });
    }

    private void useLocationManagerCache(final CallbackContext callbackContext) {
        runForSession(() -> {
            if (callbackContext == null) {
                return;
            }

            LocationManager locationManager =
                (LocationManager) cordova.getActivity()
                    .getSystemService(Context.LOCATION_SERVICE);

            if (locationManager == null) {
                Log.d("MapboxPlugin", "getCurrentLocationAccuracy: LocationManager unavailable");
                deliverAccuracy(callbackContext, -1f, "Unknown");
                return;
            }

            Location bestLocation = getBestAvailableLocation(locationManager);

            if (bestLocation == null || !bestLocation.hasAccuracy()) {
                Log.d("MapboxPlugin", "getCurrentLocationAccuracy: no recent location with accuracy available");
                deliverAccuracy(callbackContext, -1f, "Unknown");
                return;
            }

            float accuracy = bestLocation.getAccuracy();
            deliverAccuracy(callbackContext, accuracy, getAccuracyLabel(accuracy));
        });
    }

    private void deliverAccuracy(
        final CallbackContext callbackContext,
        final float accuracy,
        final String label
    ) {
        runForSession(() -> {
            if (callbackContext != null) {
                callbackContext.success(buildAccuracyResult(accuracy, label));
            }
        });
    }

    /**
     * Builds the result payload for getCurrentLocationAccuracy, mirroring the
     * {accuracy, accuracyLabel} shape already returned by moveToCurrentLocation
     * so callers get the raw value in addition to the bucketed label.
     */
    private JSONObject buildAccuracyResult(float accuracy, String label) {
        JSONObject result = new JSONObject();
        try {
            result.put("accuracy", accuracy);
            result.put("accuracyLabel", label);
        } catch (JSONException e) {
            // Unreachable: keys/values above are simple literals that cannot fail to serialize.
        }
        return result;
    }

    private Location getBestAvailableLocation(LocationManager locationManager) {
        Location gpsLocation = null;
        Location networkLocation = null;

        try {
            gpsLocation = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
        } catch (SecurityException e) {
            // Permission checked by the caller, but it can be revoked between the check
            // and this call. Log it rather than swallowing silently, to aid diagnosis.
            Log.w("MapboxPlugin", "getBestAvailableLocation: lost permission reading GPS provider", e);
        }

        try {
            networkLocation = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
        } catch (SecurityException e) {
            Log.w("MapboxPlugin", "getBestAvailableLocation: lost permission reading network provider", e);
        }

        long now = System.currentTimeMillis();

        boolean gpsValid =
            gpsLocation != null &&
            gpsLocation.hasAccuracy() &&
            now - gpsLocation.getTime() <= MAX_LOCATION_AGE_MS;

        boolean networkValid =
            networkLocation != null &&
            networkLocation.hasAccuracy() &&
            now - networkLocation.getTime() <= MAX_LOCATION_AGE_MS;

        if (gpsValid && networkValid) {
            return gpsLocation.getAccuracy() <= networkLocation.getAccuracy()
                ? gpsLocation
                : networkLocation;
        }

        if (gpsValid) {
            return gpsLocation;
        }

        if (networkValid) {
            return networkLocation;
        }

        return null;
    }

    private void close(CallbackContext callback) {
        cordova.getActivity().runOnUiThread(() -> {
            closeInternal();
            callback.success();
        });
    }

    private void inspectStyleStructure(CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            Style style = mapView.getMapboxMap().getStyle();

            if (style == null) {
                callback.error("MAPBOX_STYLE_NOT_LOADED");
                return;
            }

            try {
                JSONObject result = new JSONObject();

                JSONArray layers = new JSONArray();
                for (StyleObjectInfo layer : style.getStyleLayers()) {
                    JSONObject item = new JSONObject();
                    item.put("id", layer.getId());
                    item.put("type", layer.getType());
                    layers.put(item);
                }
                result.put("rootLayerCount", layers.length());
                result.put("rootLayers", layers);

                JSONArray imports = new JSONArray();
                for (StyleObjectInfo item : style.getStyleImports()) {
                    JSONObject importedStyle = new JSONObject();
                    importedStyle.put("id", item.getId());
                    importedStyle.put("type", item.getType());
                    imports.put(importedStyle);
                }
                result.put("importCount", imports.length());
                result.put("imports", imports);
                result.put(
                    "styleJSON",
                    new JSONObject(style.getStyleJSON())
                );

                callback.success(result);
            } catch (Exception e) {
                callback.error(
                    "MAPBOX_STYLE_INSPECTION_FAILED"
                );
            }
        });
    }

    private void ToggleOverlays(
        JSONObject options,
        CallbackContext callback
    ) {
        runForSession(() -> {
            String groupId = options.optString("groupId", "").trim();
            boolean visible = options.optBoolean("visible", true);
            if (groupId.isEmpty()) {
                callback.error("MAPBOX_GROUP_ID_REQUIRED");
                return;
            }

            pendingOverlayToggles.addLast(
                new OverlayToggleRequest(groupId, visible, callback)
            );
            processNextOverlayToggle();
        });
    }

    private void applyOverlayToggle(OverlayToggleRequest request) {
        if (request.overlays != null) {
            applyMultipleOverlayToggles(request.overlays, request.callback);
            return;
        }
        CallbackContext callback = request.callback;
        String groupId = request.groupId;
        boolean visible = request.visible;
        try {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            Style currentStyle = mapView.getMapboxMap().getStyle();
            if (currentStyle == null) {
                callback.error("MAPBOX_STYLE_NOT_LOADED");
                return;
            }

            JSONObject styleJson = new JSONObject(currentStyle.getStyleJSON());
            JSONArray layers = styleJson.optJSONArray("layers");
            if (layers == null) {
                callback.error("MAPBOX_STYLE_LAYERS_UNAVAILABLE");
                return;
            }

            String requestedVisibility = visible ? "visible" : "none";
            JSONArray matchedLayers = new JSONArray();
            JSONArray updatedLayers = new JSONArray();

            for (int i = 0; i < layers.length(); i++) {
                JSONObject layer = layers.optJSONObject(i);
                if (layer == null) {
                    continue;
                }

                JSONObject metadata = layer.optJSONObject("metadata");
                if (metadata == null) {
                    continue;
                }

                String layerGroup = metadata
                    .optString("mapbox:group", "")
                    .trim();
                if (!groupId.equals(layerGroup)) {
                    continue;
                }

                String layerId = layer.optString("id", "").trim();
                if (layerId.isEmpty()) {
                    continue;
                }

                matchedLayers.put(layerId);
                JSONObject layout = layer.optJSONObject("layout");
                if (layout == null) {
                    layout = new JSONObject();
                    layer.put("layout", layout);
                }
                layout.put("visibility", requestedVisibility);
                updatedLayers.put(layerId);
            }

            if (matchedLayers.length() == 0) {
                JSONObject result = new JSONObject();
                result.put("groupId", groupId);
                result.put("visible", visible);
                result.put("matchedCount", 0);
                result.put("message", "No layers found for this group");
                callback.success(result);
                return;
            }

            JSONObject result = new JSONObject();
            result.put("method", "ROOT_STYLE_JSON_RELOAD");
            result.put("groupId", groupId);
            result.put("visible", visible);
            result.put("requestedVisibility", requestedVisibility);
            result.put("matchedCount", matchedLayers.length());
            result.put("updatedCount", updatedLayers.length());
            result.put("matchedLayers", matchedLayers);
            result.put("updatedLayers", updatedLayers);
            result.put("message", "Group visibility updated successfully");

            loadReadyStyle(styleJson.toString(), null, result, callback);
        } catch (Exception e) {
            callback.error(
                "MAPBOX_GROUP_VISIBILITY_FAILED"
            );
        }
    }

    private void processNextOverlayToggle() {
        if (pendingStyle != null || processingOverlayToggles) {
            return;
        }

        processingOverlayToggles = true;
        try {
            while (pendingStyle == null && !pendingOverlayToggles.isEmpty()) {
                applyOverlayToggle(pendingOverlayToggles.removeFirst());
            }
        } finally {
            processingOverlayToggles = false;
        }
    }

    private static final class OverlayToggleRequest {
        final String groupId;
        final boolean visible;
        final CallbackContext callback;
        final JSONArray overlays;

        OverlayToggleRequest(
            String groupId,
            boolean visible,
            CallbackContext callback
        ) {
            this.groupId = groupId;
            this.visible = visible;
            this.callback = callback;
            this.overlays = null;
        }

        OverlayToggleRequest(JSONArray overlays, CallbackContext callback) {
            this.groupId = null;
            this.visible = false;
            this.callback = callback;
            this.overlays = overlays;
        }
    }

    private void ToggleMultipleOverlays(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            JSONArray overlays = options.optJSONArray("overlays");
            if (overlays == null || overlays.length() == 0) {
                callback.error("MAPBOX_OVERLAYS_REQUIRED");
                return;
            }
            java.util.HashSet<String> groups = new java.util.HashSet<>();
            for (int i = 0; i < overlays.length(); i++) {
                JSONObject item = overlays.optJSONObject(i);
                Object group = item == null ? null : item.opt("groupId");
                Object visible = item == null ? null : item.opt("visible");
                if (!(group instanceof String) || ((String) group).trim().isEmpty()
                        || !(visible instanceof Boolean)) {
                    callback.error("MAPBOX_INVALID_OVERLAY");
                    return;
                }
                if (!groups.add(((String) group).trim())) {
                    callback.error("MAPBOX_DUPLICATE_OVERLAY_GROUP");
                    return;
                }
            }
            pendingOverlayToggles.addLast(new OverlayToggleRequest(overlays, callback));
            processNextOverlayToggle();
        });
    }

    private void applyMultipleOverlayToggles(JSONArray overlays, CallbackContext callback) {
        try {
            if (mapView == null) { callback.error("MAPBOX_MAP_NOT_INITIALIZED"); return; }
            Style style = mapView.getMapboxMap().getStyle();
            if (style == null) { callback.error("MAPBOX_STYLE_NOT_LOADED"); return; }
            JSONObject json = new JSONObject(style.getStyleJSON());
            JSONArray layers = json.optJSONArray("layers");
            if (layers == null) { callback.error("MAPBOX_STYLE_LAYERS_UNAVAILABLE"); return; }
            JSONArray groups = new JSONArray();
            int total = 0;
            for (int i = 0; i < overlays.length(); i++) {
                JSONObject item = overlays.getJSONObject(i);
                String groupId = item.getString("groupId").trim();
                boolean visible = item.getBoolean("visible");
                JSONArray matched = new JSONArray();
                for (int j = 0; j < layers.length(); j++) {
                    JSONObject layer = layers.optJSONObject(j);
                    JSONObject metadata = layer == null ? null : layer.optJSONObject("metadata");
                    if (metadata == null || !groupId.equals(metadata.optString("mapbox:group", "").trim())) continue;
                    String id = layer.optString("id", "").trim();
                    if (id.isEmpty()) continue;
                    JSONObject layout = layer.optJSONObject("layout");
                    if (layout == null) { layout = new JSONObject(); layer.put("layout", layout); }
                    layout.put("visibility", visible ? "visible" : "none");
                    matched.put(id);
                }
                total += matched.length();
                JSONObject group = new JSONObject();
                group.put("groupId", groupId);
                group.put("visible", visible);
                group.put("matchedCount", matched.length());
                group.put("matchedLayers", matched);
                groups.put(group);
            }
            JSONObject result = new JSONObject();
            result.put("method", "ROOT_STYLE_JSON_RELOAD");
            result.put("groups", groups);
            result.put("matchedCount", total);
            result.put("reloaded", total > 0);
            if (total == 0) { callback.success(result); return; }
            loadReadyStyle(json.toString(), null, result, callback);
        } catch (Exception error) {
            callback.error("MAPBOX_GROUP_VISIBILITY_FAILED");
        }
    }

    private void setMapStyle(JSONObject options, CallbackContext callback) {
        runForSession(() -> {
            if (mapView == null) {
                callback.error("MAPBOX_MAP_NOT_INITIALIZED");
                return;
            }

            String styleUrl = options.optString("styleUrl", "");
            if (!styleAllowed(styleUrl)) {
                callback.error("MAPBOX_STYLE_URL_NOT_ALLOWED");
                return;
            }
            if (styleUrl.isEmpty()) {
                callback.error("MAPBOX_STYLE_URL_REQUIRED");
                return;
            }

            loadReadyStyle(styleUrl, "styleChanged", callback);
        });
    }

    // All style replacements use this gate. Never resolve readiness on a timer.
    private final Handler styleHandler = new Handler(Looper.getMainLooper());
    private StyleRequest pendingStyle;
    private final ArrayDeque<OverlayToggleRequest> pendingOverlayToggles =
        new ArrayDeque<>();
    private boolean processingOverlayToggles;

    private static final class StyleRequest {
        final MapView view;
        final CallbackContext callback;
        final String status;
        final JSONObject successPayload;
        Cancelable errors;
        Runnable timeout;
        StyleRequest(
            MapView view,
            CallbackContext callback,
            String status,
            JSONObject successPayload
        ) {
            this.view = view;
            this.callback = callback;
            this.status = status;
            this.successPayload = successPayload;
        }
    }

    private void cancelPendingStyle() {
        StyleRequest request = pendingStyle;
        pendingStyle = null;
        if (request == null) return;
        if (request.timeout != null) styleHandler.removeCallbacks(request.timeout);
        if (request.errors != null) cleanupStep(() -> request.errors.cancel());
        // closeInternal settles the registered Cordova callback.
    }

    private void finishStyle(StyleRequest request, String error) {
        if (pendingStyle != request || mapView != request.view) return;
        cancelPendingStyle();
        if (!request.callback.isFinished()) {
            if (error != null) {
                request.callback.error(error);
            } else if (request.successPayload != null) {
                request.callback.success(request.successPayload);
            } else if (request.status == null) {
                request.callback.success();
            } else {
                try {
                    JSONObject result = new JSONObject();
                    result.put("status", request.status);
                    request.callback.success(result);
                } catch (JSONException e) {
                    request.callback.error("MAPBOX_STYLE_RESULT_FAILED");
                }
            }
        }
        processNextOverlayToggle();
    }

    private void loadReadyStyle(String uri, String status, CallbackContext callback) {
        loadReadyStyle(uri, status, null, callback);
    }

    private void loadReadyStyle(
        String uri,
        String status,
        JSONObject successPayload,
        CallbackContext callback
    ) {
        if (pendingStyle != null) {
            callback.error("MAPBOX_STYLE_LOAD_IN_PROGRESS");
            return;
        }
        final StyleRequest request =
            new StyleRequest(mapView, callback, status, successPayload);
        pendingStyle = request;
        request.timeout = () -> finishStyle(request, "MAPBOX_STYLE_LOAD_TIMEOUT");
        styleHandler.postDelayed(request.timeout, 30000L);
        try {
            request.errors = request.view.getMapboxMap().subscribeMapLoadingError(event -> {
                if (event.getType() == com.mapbox.maps.MapLoadingErrorType.STYLE) {
                    styleHandler.post(() -> finishStyle(request, "MAPBOX_STYLE_LOAD_FAILED"));
                }
            });
            request.view.getMapboxMap().loadStyle(uri,
                style -> finishStyle(request, null));
        } catch (RuntimeException error) {
            finishStyle(request, "MAPBOX_STYLE_LOAD_FAILED");
        }
    }

    private void cancelCurrentDownload() {
        if (activeStylePackDownload != null) {
            activeStylePackDownload.cancel();
            activeStylePackDownload = null;
        }

        if (activeTileRegionDownload != null) {
            activeTileRegionDownload.cancel();
            activeTileRegionDownload = null;
        }
        activeOfflineManager = null;
        activeOfflineTileStore = null;
    }

    private void cleanupStep(Runnable work) {
        try { work.run(); }
        catch (RuntimeException error) {
            Log.w("MapboxPlugin", "Map cleanup step failed; continuing teardown.", error);
        }
    }

    protected void closeInternal() {
        sessionGeneration++;
        // Reconnect Mapbox networking switched off by initializeOffline.
        cleanupStep(() -> OfflineSwitch.getInstance().setMapboxStackConnected(true));
        cancelPendingStyle();
        pendingOverlayToggles.clear();
        lastAvailability = null;
        if (observingAvailability) {
            observingAvailability = false;
            cleanupStep(() -> cordova.getActivity().unregisterReceiver(availabilityReceiver));
        }
        if (availabilityCallback != null) {
            releaseCallback(availabilityCallback);
            availabilityCallback = null;
        }
        if (closeCallback != null) { closeCallback.success(); closeCallback = null; }
        for (CallbackContext pending : sessionCallbacks) {
            if (!pending.isFinished()) {
                boolean stream = pending == waypointSelectedCallback || pending == markerClickCallback
                    || pending == offlineDownloadProgressCallback || pending == trackingStatusCallback
                    || pending == boundaryAreaCallback
                    || pending == locationAccuracyCallback || pending == compassCallback;
                if (stream) releaseCallback(pending);
                else pending.error("MAPBOX_OPERATION_CANCELLED");
            }
        }
        sessionCallbacks.clear();
        cleanupStep(this::cancelPendingLocationActions);
        compassCallback = null;
        if (compassCameraSubscription != null) {
            cleanupStep(() -> compassCameraSubscription.cancel());
            compassCameraSubscription = null;
        }
        if (coverageSubscription != null) {
            cleanupStep(() -> coverageSubscription.cancel());
            coverageSubscription = null;
        }
        cleanupStep(this::cancelCurrentDownload);
        cleanupStep(markerIcons::cancelAll);
        cleanupStep(offlineIcons::cancelAll);
        cleanupStep(() -> stopSharedLocationUpdates("MAPBOX_OPERATION_CANCELLED"));
        recenterAnimationGeneration++;
        isCameraFollowingUser = true;
        if (mapView != null) {
            MotionEvent cancel = MotionEvent.obtain(android.os.SystemClock.uptimeMillis(),
                android.os.SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0, 0, 0);
            try { cleanupStep(() -> mapView.dispatchTouchEvent(cancel)); } finally { cancel.recycle(); }
            mapView.setEnabled(false);
        }
        cleanupStep(this::removeTouchRouter);
        // Remove the visible native map before SDK/service cleanup can fail.
        if (rootView != null && rootView.getParent() instanceof ViewGroup) {
            ((ViewGroup) rootView.getParent()).removeView(rootView);
        }
        // Clear callbacks before stopping services so cleanup emits no stale events.
        trackingStatusCallback = null;
        cleanupStep(this::stopLocationAccuracyMonitoring);
        locationAccuracyCallback = null;
        cleanupStep(this::stopHeadingFollowMode);
        cleanupStep(this::stopUserTracking);
        cleanupStep(this::cancelMoveToCurrentLocation);

        if (pointAnnotationManager != null && markerTapListener != null) {
            cleanupStep(() -> pointAnnotationManager.removeClickListener(markerTapListener));
        }
        markerTapListener = null;

        if (mapView != null) {
            cleanupStep(() -> {
                GesturesPlugin gestures = mapView.getPlugin(Plugin.MAPBOX_GESTURES_PLUGIN_ID);
                if (gestures != null) {
                    if (mapClickListener != null) cleanupStep(() -> gestures.removeOnMapClickListener(mapClickListener));
                    if (moveGestureListener != null) cleanupStep(() -> gestures.removeOnMoveListener(moveGestureListener));
                    if (scaleGestureListener != null) cleanupStep(() -> gestures.removeOnScaleListener(scaleGestureListener));
                }
            });
            cleanupStep(() -> {
                CameraAnimationsPlugin camera = mapView.getPlugin(Plugin.MAPBOX_CAMERA_PLUGIN_ID);
                if (camera != null) camera.cancelAllAnimators(Collections.emptyList());
            });
            cleanupStep(() -> mapView.onStop());
            cleanupStep(() -> mapView.onDestroy());
        }

        mapView = null;
        rootView = null;
        activeOfflineRegionStore = null;
        activeOfflineRegionId = null;
        offlineHome = null;
        mapBehindWebView = false;
        pointAnnotationManager = null;
        boundaryAnnotationManager = null;
        boundaryAnnotationOptions.clear();
        boundaryAnnotations.clear();
        boundaryVisible = true;
        lineAnnotationManager = null;
        pathAnnotations.clear();
        currentSegmentAnnotation = null;
        pathPoints.clear();
        isPathTrackingActive = false;
        isPathTrackingPaused = false;
        pathTrackingStartTimeMs = 0L;
        pathPausedTotalMs = 0L;
        pathPauseStartMs = 0L;
        isPathVisible = true;
        pathLineColor = DEFAULT_PATH_COLOR;
        pathLineWidth = 3.0f;
        pathLineOpacity = 1.0f;
        pathGradientColors = null;
        pathSegments.clear();
        currentSegment = null;
        markerRecordIds.clear();
        markerAnnotationsByRecordId.clear();
        markerPointsByRecordId.clear();
        markerStylesByRecordId.clear();
        pendingMarkerImages.clear();
        waypointSelectedCallback = null;
        markerClickCallback = null;
        mapTapCallback = null;
        offlineDownloadProgressCallback = null;
        trackingStatusCallback = null;
        locationAccuracyCallback = null;
        lastLocationAccuracyUpdateMs = 0L;
        cleanupStep(this::cancelCurrentDownload);
        isOfflineDownloading = false;
        waypointSelectionEnabled = false;
        autoAddWaypointMarker = false;
        isUserLocationEnabled = false;
        isUserTrackingEnabled = false;
        stopCameraFollow();
        isDeviceHeadingEnabled = false;
        isHeadingFollowModeEnabled = false;
        currentGestureTargetsWebView = false;
        mapClickListener = null;
        moveGestureListener = null;
        scaleGestureListener = null;
        rawTapDownMs = 0L;
        lastMapSelectionCallbackMs = lastKeepCallbackOfflineMs = lastKeepCallbackWaypointMs = lastKeepCallbackMarkerMs = 0L;
        lastCompassBearing = Double.NaN;
        lastCompassVisible = false;
        fusedLocationClient = null;
        smoothedLocationProvider = null;
        stopGpsStatusChecks();
        resetLocationFilter();
        locationFilter.setProfile(LocationJitterFilter.WALKING);
        touchableRects.clear();
    }

    private void addBehindWebView(View nativeView) {
        View webViewView = webView.getView();
        installTouchRouter(webViewView);
        originalWebViewBackground = webViewView.getBackground();
        originalWebViewBackgroundColor = originalWebViewBackground instanceof android.graphics.drawable.ColorDrawable
            ? ((android.graphics.drawable.ColorDrawable) originalWebViewBackground).getColor()
            : preferences.getInteger("BackgroundColor", Color.WHITE);
        // Use a new drawable so View.setBackgroundColor cannot mutate the saved one.
        webViewView.setBackground(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        // WebView overrides this API to update Chromium's page background. A
        // transparent View drawable alone still leaves an opaque WebView surface.
        webViewView.setBackgroundColor(Color.TRANSPARENT);
        mapWebViewBackground = webViewView.getBackground();

        View anchor = touchRouter != null ? touchRouter : webViewView;
        if (anchor.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) anchor.getParent();
            int webViewIndex = parent.indexOfChild(anchor);
            parent.addView(nativeView, Math.max(0, webViewIndex));
            return;
        }

        ViewGroup decor = (ViewGroup) cordova.getActivity().getWindow().getDecorView();
        decor.addView(nativeView, 0);
    }

    private void installTouchRouter(View webViewView) {
        if (!(webViewView.getParent() instanceof ViewGroup)) {
            throw new IllegalStateException("MAPBOX_WEBVIEW_NOT_ATTACHED");
        }
        ViewGroup parent = (ViewGroup) webViewView.getParent();
        int index = parent.indexOfChild(webViewView);
        originalWebViewLayout = webViewView.getLayoutParams();
        routedWebView = webViewView;
        touchRouter = new FrameLayout(webViewView.getContext()) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                return routeMapTouch(routedWebView, event) || super.dispatchTouchEvent(event);
            }
        };
        parent.removeView(webViewView);
        parent.addView(touchRouter, index, originalWebViewLayout);
        touchRouter.addView(webViewView, new FrameLayout.LayoutParams(-1, -1));
    }

    private void removeTouchRouter() {
        View view = routedWebView;
        FrameLayout router = touchRouter;
        if (view != null && view.getBackground() == mapWebViewBackground) {
            view.setBackgroundColor(originalWebViewBackgroundColor);
            view.setBackground(originalWebViewBackground);
        }
        if (router != null && view != null && view.getParent() == router
                && router.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) router.getParent();
            int index = parent.indexOfChild(router);
            router.removeView(view);
            parent.removeView(router);
            parent.addView(view, index, originalWebViewLayout);
        } else if (router != null && view != null && view.getParent() == router) {
            router.removeView(view);
            view.setLayoutParams(originalWebViewLayout);
        } else if (router != null && router.getParent() instanceof ViewGroup) {
            ((ViewGroup) router.getParent()).removeView(router);
        }
        touchRouter = null;
        routedWebView = null;
        originalWebViewLayout = null;
        originalWebViewBackground = mapWebViewBackground = null;
    }

    private boolean routeMapTouch(View view, MotionEvent event) {
        if (view == null || mapView == null) return false;
        final int[] webViewLocation = new int[2];
        final int[] mapViewLocation = new int[2];
            int action = event.getActionMasked();

            // Choose one target on ACTION_DOWN and keep the entire gesture with it.
            // Re-testing every MOVE can steal a bottom-sheet drag when the pointer
            // leaves its original rectangle or the sheet moves under the pointer.
            if (action == MotionEvent.ACTION_DOWN) {
                currentGestureTargetsWebView =
                    mapView == null || isInsideTouchableRect(event.getX(), event.getY());
                if (!currentGestureTargetsWebView) {
                    view.getLocationInWindow(webViewLocation);
                    mapView.getLocationInWindow(mapViewLocation);
                    float mapX = event.getX() + webViewLocation[0] - mapViewLocation[0];
                    float mapY = event.getY() + webViewLocation[1] - mapViewLocation[1];
                    // The laid-out MapView reflects initialize/setViewport/resizeMap.
                    // Only gestures starting inside it belong to native Mapbox;
                    // OutSystems overlay exclusions above always retain priority.
                    currentGestureTargetsWebView =
                        mapX < 0 || mapY < 0
                        || mapX >= mapView.getWidth() || mapY >= mapView.getHeight();
                }
            }

            if (currentGestureTargetsWebView || mapView == null) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    currentGestureTargetsWebView = false;
                }
                return false;
            }

            view.getLocationInWindow(webViewLocation);
            mapView.getLocationInWindow(mapViewLocation);
            MotionEvent mapEvent = MotionEvent.obtain(event);
            try {
                // Convert only the copy to MapView-local pixels, including current view offsets.
                mapEvent.offsetLocation(
                    webViewLocation[0] - mapViewLocation[0],
                    webViewLocation[1] - mapViewLocation[1]
                );
                handleRawTouchForTap(mapEvent);
                mapView.dispatchTouchEvent(mapEvent);
            } finally {
                mapEvent.recycle();
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                currentGestureTargetsWebView = false;
            }
            return true;
    }

    private boolean isInsideTouchableRect(float x, float y) {
        for (TouchRect rect : touchableRects) {
            if (rect.contains(x, y)) {
                return true;
            }
        }

        return false;
    }

    private FrameLayout.LayoutParams layoutParamsFromOptions(JSONObject options) {
        if (!options.optBoolean("inline", false)) {
            return new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            );
        }

        int screenWidth = cordova.getActivity().getResources().getDisplayMetrics().widthPixels;
        int screenHeight = cordova.getActivity().getResources().getDisplayMetrics().heightPixels;

        int x = clamp((int) options.optDouble("x", 0.0), 0, screenWidth - 1);
        int y = clamp((int) options.optDouble("y", 0.0), 0, screenHeight - 1);
        int width = clamp((int) options.optDouble("width", 1.0), 1, screenWidth - x);
        int height = clamp((int) options.optDouble("height", 1.0), 1, screenHeight - y);
        if (mapBehindWebView) {
            ViewGroup parent = mapHostParent();
            if (parent != null) {
                int[] offset = webViewOffsetInParent(parent);
                x += offset[0];
                y += offset[1];
            }
        }

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width, height);
        params.leftMargin = x;
        params.topMargin = y;
        return params;
    }

    private ViewGroup mapHostParent() {
        if (rootView != null && rootView.getParent() instanceof ViewGroup) {
            return (ViewGroup) rootView.getParent();
        }
        if (touchRouter != null && touchRouter.getParent() instanceof ViewGroup) {
            return (ViewGroup) touchRouter.getParent();
        }
        android.view.ViewParent parent = webView.getView().getParent();
        return parent instanceof ViewGroup ? (ViewGroup) parent : null;
    }

    private int[] webViewOffsetInParent(ViewGroup parent) {
        int[] webViewLocation = new int[2];
        int[] parentLocation = new int[2];
        webView.getView().getLocationInWindow(webViewLocation);
        parent.getLocationInWindow(parentLocation);
        return new int[] {
            webViewLocation[0] - parentLocation[0],
            webViewLocation[1] - parentLocation[1]
        };
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, Math.max(min, max)));
    }

    // The app receives only error codes. An exception whose message is already a code (as the
    // validation helpers throw) keeps it; any other exception becomes the fallback code.
    private static String errorCode(Throwable t, String fallback) {
        String message = t == null ? null : t.getMessage();
        return message != null && message.matches("MAPBOX_[A-Z0-9_]+") ? message : fallback;
    }

    private String sanitizeError(String contextMessage, Throwable t) {
        // The caller gets only the generic message; logcat keeps the real cause.
        Log.e("MapboxPlugin", contextMessage, t);
        return contextMessage;
    }

    private String sanitizeError(String contextMessage, Object t) {
        Log.e("MapboxPlugin", contextMessage + " Cause: " + t);
        return contextMessage;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static byte toZoomByte(double value) {
        return (byte) Math.max(0, Math.min(Math.round(value), 127));
    }

    private static class SmoothedLocationProvider
        implements com.mapbox.maps.plugin.locationcomponent.LocationProvider {

        private com.mapbox.maps.plugin.locationcomponent.LocationConsumer locationConsumer;

        @Override
        public void registerLocationConsumer(
            com.mapbox.maps.plugin.locationcomponent.LocationConsumer consumer
        ) {
            this.locationConsumer = consumer;
        }

        @Override
        public void unRegisterLocationConsumer(
            com.mapbox.maps.plugin.locationcomponent.LocationConsumer consumer
        ) {
            this.locationConsumer = null;
        }

        public void updateLocation(Point point) {
            if (locationConsumer != null && point != null) {
                locationConsumer.onLocationUpdated(new Point[]{point}, null);
            }
        }
    }

    private static class TouchRect {
        private final double x;
        private final double y;
        private final double width;
        private final double height;

        private TouchRect(double x, double y, double width, double height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        private boolean contains(double pointX, double pointY) {
            return pointX >= x && pointX <= x + width && pointY >= y && pointY <= y + height;
        }
    }

    @Override
    public void onResume(boolean multitasking) {
        super.onResume(multitasking);
        if (mapView != null) {
            mapView.onStart();
        }
        mapPaused = false;
        publishLocationAvailability();
        // Some devices expose the provider change after the activity resumes.
        if (availabilityCallback != null && Boolean.FALSE.equals(lastAvailability)) {
            final long generation = sessionGeneration;
            locationWaitHandler.postDelayed(() -> {
                if (generation == sessionGeneration && !mapPaused) publishLocationAvailability();
            }, 1000L);
        }
        if (isUserTrackingEnabled) {
            startCameraFollow();
        }
    }

    @Override
    public void onPause(boolean multitasking) {
        mapPaused = true;
        if (mapView != null) {
            mapView.onStop();
        }
        stopCameraFollow();
        super.onPause(multitasking);
    }

    @Override
    public void onDestroy() {
        cordova.getActivity().runOnUiThread(() -> {
            closeInternal();
            stopStartupStyle();
            markerIcons.shutdown();
        });
        super.onDestroy();
    }

    @Override
    public void onReset() {
        // Invalidate queued work immediately, then release UI-owned resources.
        sessionGeneration++;
        cordova.getActivity().runOnUiThread(() -> { stopStartupStyle(); closeInternal(); });
        super.onReset();
    }
}
