import Foundation
import CoreFoundation
import CryptoKit
import Security
import CoreLocation
import UIKit
import WebKit
import Combine
import MapboxMaps
import Turf

@objc(MapboxPlugin)
class MapboxPlugin: CDVPlugin, CLLocationManagerDelegate, UIGestureRecognizerDelegate {
    private var sessionGeneration: UInt64 = 0
    func runForSession(_ work: @escaping () -> Void) {
        runForGeneration(sessionGeneration, work)
    }

    private func runForGeneration(_ generation: UInt64, _ work: @escaping () -> Void) {
        DispatchQueue.main.async { [weak self] in
            guard let self = self, self.sessionGeneration == generation else { return }
            work()
        }
    }

    private var sessionCallbacks: [String: Bool] = [:]
    private var streamCallbacks: [String: String] = [:]
    private var closeCallbackId: String?
    private var savedWebViewAppearance: (Bool, UIColor?, UIColor?)?

    func rememberCommand(_ command: CDVInvokedUrlCommand) {
        guard let id = command.callbackId else { return }
        let method = command.methodName ?? ""
        let stream = method.hasPrefix("register")
        if stream, let old = streamCallbacks[method], old != id {
            releaseCallback(old)
        }
        if stream { streamCallbacks[method] = id }
        sessionCallbacks[id] = stream
    }

    func forgetCallback(_ id: String) {
        sessionCallbacks.removeValue(forKey: id)
        streamCallbacks = streamCallbacks.filter { $0.value != id }
    }

    func releaseCallback(_ id: String) {
        forgetCallback(id)
        // Cordova 7 imports this initializer as nullable; Cordova 8 as nonnull.
        let result: CDVPluginResult! = CDVPluginResult(status: CDVCommandStatus_NO_RESULT)
        result?.setKeepCallbackAs(false)
        commandDelegate.send(result, callbackId: id)
    }

    @objc(registerCloseCallback:)
    func registerCloseCallback(command: CDVInvokedUrlCommand) {
        if let old = closeCallbackId { releaseCallback(old) }
        closeCallbackId = command.callbackId
        if mapView == nil {
            sendSuccess(command)
            closeCallbackId = nil
        }
    }

    private(set) var mapView: MapView?
    private var initialCameraMinZoom: CGFloat?
    private var initialCameraMaxZoom: CGFloat?
    private var offlineRegionCameraBoundsActive = false
    private var activeOfflineRegionStore: TileStore?
    private var activeOfflineRegionId: String?
    private var activeOfflineDownloadStore: TileStore?
    // Kept alive for the whole download: the tile region resolves its style descriptor through it.
    private var activeOfflineManager: OfflineManager?
    private var mapTouchOverlay: MapTouchOverlayView?
    /// Two-finger vertical drag that tilts a behind-WebView map, as Mapbox does on Android.
    private weak var mapTiltRecognizer: UIPanGestureRecognizer?
    private var isMapTilting = false
    /// Degrees of pitch per point of two-finger vertical drag. Raise or lower to tune the feel.
    private let tiltDegreesPerPoint = 0.5
    private var annotations: PointAnnotationManager?
    private var markers: [String: PointAnnotation] = [:]
    private var markerStyles: [String: MarkerStyle] = [:]
    private var pendingMarkerImages: [String: [String]] = [:]
    private let markerIcons = MarkerIcons()
    private let markerImageNotAllowed =
        "MAPBOX_MARKER_IMAGE_NOT_ALLOWED"
    private var boundaryAnnotationManager: PolygonAnnotationManager?
    private var boundaryAnnotations: [PolygonAnnotation] = []
    private var isBoundaryDrawing = false
    private var boundaryDrawingPoints: [CLLocationCoordinate2D] = []
    private var boundaryDrawingLineAnnotationManager: PolylineAnnotationManager?
    private var boundaryDrawingLine: PolylineAnnotation?
    private var boundaryDrawingPointAnnotationManager: CircleAnnotationManager?
    private var boundaryDrawingPointAnnotations: [CircleAnnotation] = []
    private var boundaryDrawingPolygonAnnotationManager: PolygonAnnotationManager?
    private var boundaryDrawingPolygon: PolygonAnnotation?
    private var completedBoundaryDrawingPolygons: [PolygonAnnotation] = []
    private var lineAnnotationManager: PolylineAnnotationManager?
    private var pathAnnotations: [PolylineAnnotation] = []
    private var currentSegmentAnnotation: PolylineAnnotation?
    private var pathPoints: [CLLocationCoordinate2D] = []
    private var isPathTrackingActive = false
    private var isPathTrackingPaused = false
    private var pathTrackingStartTime: TimeInterval = 0
    private var pathPausedTotal: TimeInterval = 0
    private var pathPauseStart: TimeInterval = 0
    private var isPathVisible = true
    private var pathLineColor: String = "#FF0000"
    private var pathLineWidth: Double = 3.0
    private var pathLineOpacity: Double = 1.0
    /// Set by loadPath with gradientColors: the loaded track is drawn in TrackGradient pieces.
    private var pathGradientColors: [UInt32]?
    private var pathSegments: [[CLLocationCoordinate2D]] = []
    private var currentSegment: [CLLocationCoordinate2D] = []
    // The live line is drawn in pieces of pathChunkPoints, so each GPS fix redraws only the
    // newest piece instead of the whole recording. Finished pieces are kept in
    // pathAnnotations like any other drawn line.
    private let pathChunkPoints = 500
    private var liveChunkIds: [String] = []
    private var liveChunkStart = 0
    private var liveChunkFirst: CLLocationCoordinate2D?
    private var waypointSelectedCallbackId: String?
    private var markerClickCallbackId: String?
    private var mapTapCallbackId: String?
    private var boundaryAreaCallbackId: String?
    private var offlineDownloadProgressCallbackId: String?
    private var compassCallbackId: String?
    private var lastCompassBearing: Double = -1
    private var lastCompassVisible = false
    private var activeStylePackDownload: Cancelable?
    private var activeTileRegionDownload: Cancelable?
    private var isOfflineDownloading = false
    // Incremented for each download and on cancel; stale download callbacks are ignored.
    private var offlineDownloadToken: UInt64 = 0
    private var activeDownloadCommand: CDVInvokedUrlCommand?
    private var waypointSelectionEnabled = false
    private var autoAddWaypointMarker = false
    private var cancelables = Set<AnyCancelable>()
    private var compassSubscription: AnyCancelable?
    private var headingLocationManager: CLLocationManager?
    private var lastHeadingBearing: CLLocationDirection = -1
    private var lastHeadingUpdate: TimeInterval = 0
    private var isUserTrackingEnabled = false
    private(set) var isCameraFollowingUser = false
    private var isUserLocationEnabled = false
    private var isDeviceHeadingEnabled = false
    private var isHeadingFollowModeEnabled = false
    private var trackingStatusCallbackId: String?
    /// One jitter filter for the whole map session: the dot, camera, path and JS all read it.
    let locationFilter = LocationJitterFilter()
    private let filteredPuckLocations = CurrentValueSubject<[Location], Never>([])
    private var puckDataModel: LocationDataModel?
    private var puckHeadingProvider: AppleLocationProvider?
    /// The filtered position shown by the dot and followed by the camera.
    private(set) var filteredDisplayCoordinate: CLLocationCoordinate2D?
    private(set) var lastFilteredSpeed: Double = 0
    private(set) var lastFixMoving = false
    private let trackingCameraAnimationDuration: TimeInterval = 0.25
    private var lastKeepCallbackOfflineTs: TimeInterval = 0
    private var lastKeepCallbackWaypointTs: TimeInterval = 0
    private var lastKeepCallbackMarkerTs: TimeInterval = 0
    private var lastKeepCallbackMapTapTs: TimeInterval = 0
    private var lastBoundaryDrawingTapTs: TimeInterval = 0
    private let callbackRateLimit: TimeInterval = 0.1
    private let maxMarkers = 10000
    private let maxBoundaries = 1000
    private let maxOfflineRadiusKm: Double = 50.0
    // Stored offline regions; each is already limited to about 50,000 tiles.
    private let maxOfflineRegions = 20
    private let minOfflineZoom: UInt8 = 2
    private let maxOfflineZoom: UInt8 = 18
    // Total vertices accepted in a downloadOfflineRegion polygon (all rings).
    private let maxOfflinePolygonPoints = 1000
    private var boundaryVisible = true

    @objc(ping:)
    func ping(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        sendSuccess([
            "status": "ok",
            "service": "MapboxPlugin",
            "class": "MapboxPlugin"
        ], command)
    }

    private func optionalCameraZoom(_ options: [String: Any], _ key: String) throws -> CGFloat? {
        guard let value = options[key], !(value is NSNull) else { return nil }
        guard let number = value as? NSNumber,
              CFGetTypeID(number) != CFBooleanGetTypeID(),
              number.doubleValue.isFinite,
              (0...25.5).contains(number.doubleValue) else {
            throw NSError(domain: "MapboxPlugin", code: 1, userInfo: [
                NSLocalizedDescriptionKey: "MAPBOX_INVALID_ZOOM"
            ])
        }
        return CGFloat(number.doubleValue)
    }

    func requestInitialLocationPermission() {}

    @objc(initialize:)
    func initialize(command: CDVInvokedUrlCommand) {
        DispatchQueue.main.async {
            guard let options = command.argument(at: 0) as? [String: Any] else {
                self.sendError("MAPBOX_OPTIONS_REQUIRED", command)
                return
            }

            guard self.validInput(options, command) else { return }
            let minZoom: CGFloat?
            let maxZoom: CGFloat?
            do {
                minZoom = try self.optionalCameraZoom(options, "minZoom")
                maxZoom = try self.optionalCameraZoom(options, "maxZoom")
            } catch {
                self.sendError(self.errorCode(error, fallback: "MAPBOX_INVALID_ZOOM"), command)
                return
            }
            if let minZoom = minZoom, let maxZoom = maxZoom, minZoom > maxZoom {
                self.sendError("MAPBOX_INVALID_ZOOM_RANGE", command)
                return
            }
            let token = self.getAccessToken()

            guard !token.isEmpty else {
                self.sendError("MAPBOX_TOKEN_MISSING", command)
                return
            }

            let latitude = self.doubleOption(options["latitude"], defaultValue: 0)
            let longitude = self.doubleOption(options["longitude"], defaultValue: 0)

            guard self.isValidLatitude(latitude), self.isValidLongitude(longitude) else {
                self.sendError("MAPBOX_INVALID_COORDINATES", command)
                return
            }

            let locationAvailable = self.locationServicesAvailable()
            let requestedZoom = self.doubleOption(options["zoom"], defaultValue: locationAvailable ? 12 : 5)
            let zoom = locationAvailable ? requestedZoom : (minZoom.map { Double($0) } ?? requestedZoom)
            let bearing = self.doubleOption(options["bearing"], defaultValue: 0)
            let pitch = self.doubleOption(options["pitch"], defaultValue: 0)
            let styleUrl = options["styleUrl"] as? String ?? StyleURI.streets.rawValue
            guard self.styleAllowed(styleUrl) else {
                self.sendError("MAPBOX_STYLE_URL_NOT_ALLOWED", command)
                return
            }
            let behindWebView = options["behindWebView"] as? Bool ?? false

            self.closeInternal()
            self.initialCameraMinZoom = minZoom
            self.initialCameraMaxZoom = maxZoom
            self.offlineRegionCameraBoundsActive = false
            self.rememberCommand(command)

            MapboxOptions.accessToken = token

            let camera = CameraOptions(
                center: CLLocationCoordinate2D(latitude: latitude, longitude: longitude),
                zoom: zoom,
                bearing: bearing,
                pitch: pitch
            )

            let styleURI = StyleURI(rawValue: styleUrl) ?? .streets
            let initOptions = MapInitOptions(cameraOptions: camera, styleURI: nil)

            let isInline = options["inline"] as? Bool ?? false
            let mapView = MapView(
                frame: isInline ? self.frameFromOptions(options) : self.webView.bounds,
                mapInitOptions: initOptions
            )

            if minZoom != nil || maxZoom != nil {
                do {
                    try mapView.mapboxMap.setCameraBounds(with: CameraBoundsOptions(
                        maxZoom: maxZoom, minZoom: minZoom
                    ))
                    // Reapply after bounds: MapInitOptions may have clamped zoom to SDK defaults.
                    mapView.mapboxMap.setCamera(to: camera)
                } catch {
                    self.initialCameraMinZoom = nil
                    self.initialCameraMaxZoom = nil
                    NSLog("MapboxPlugin: Ignoring conflicting zoom bounds")
                }
            }

            mapView.ornaments.options.compass.visibility = .hidden
            mapView.ornaments.options.scaleBar.visibility = .hidden

            mapView.autoresizingMask = isInline ? [] : [.flexibleWidth, .flexibleHeight]

            if behindWebView, let superview = self.webView.superview {
                self.makeWebViewTransparent()

                // frameFromOptions() returns coordinates relative to the WebView.
                // Convert them to the WebView's superview coordinate system
                // before adding the native Mapbox view.
                let mapFrameInWebView = self.frameFromOptions(options)

                let mapFrameInSuperview =
                    self.webView.convert(mapFrameInWebView, to: superview)

                mapView.frame = mapFrameInSuperview

                superview.insertSubview(mapView, belowSubview: self.webView)

                self.installMapTouchOverlay(
                    in: superview,
                    frame: mapFrameInSuperview
                )
            } else {
                self.webView.superview?.addSubview(mapView)
            }

            self.mapView = mapView
            mapView.gestures.panGestureRecognizer.addTarget(self, action: #selector(self.pauseCameraFollowForGesture(_:)))
            mapView.gestures.pinchGestureRecognizer.addTarget(self, action: #selector(self.pauseCameraFollowForGesture(_:)))
            self.annotations = mapView.annotations.makePointAnnotationManager()
            self.installMapTapHandler(on: mapView)

            if !isInline {
                let closeButton = UIButton(type: .system)
                closeButton.setTitle("Close", for: .normal)
                closeButton.backgroundColor = UIColor.white
                closeButton.layer.cornerRadius = 6
                closeButton.contentEdgeInsets = UIEdgeInsets(top: 8, left: 14, bottom: 8, right: 14)
                closeButton.addTarget(self, action: #selector(self.closeFromButton), for: .touchUpInside)
                closeButton.translatesAutoresizingMaskIntoConstraints = false
                mapView.addSubview(closeButton)

                NSLayoutConstraint.activate([
                    closeButton.topAnchor.constraint(equalTo: mapView.safeAreaLayoutGuide.topAnchor, constant: 12),
                    closeButton.trailingAnchor.constraint(equalTo: mapView.trailingAnchor, constant: -16)
                ])
            }

            self.loadReadyStyle(styleURI, status: "initialized", command: command)
            if options["requestLocationOnInit"] as? Bool ?? true {
                self.requestInitialLocationPermission()
            }
        }
    }

    private struct OfflineStoreEntry {
        let store: TileStore
        let isolated: Bool
    }

    private struct OfflineRegionEntry {
        let region: TileRegion
        let isolated: Bool
    }

    private func offlineRegionRoot(create: Bool) throws -> URL {
        guard let support = FileManager.default.urls(
            for: .applicationSupportDirectory,
            in: .userDomainMask
        ).first else {
            throw NSError(domain: "MapboxPlugin", code: 1,
                          userInfo: [NSLocalizedDescriptionKey: "MAPBOX_OFFLINE_STORAGE_UNAVAILABLE"])
        }
        let root = support.appendingPathComponent("mapbox-offline-regions", isDirectory: true)
        if create {
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        }
        return root
    }

    private func offlineRegionDirectory(_ regionId: String, create: Bool) throws -> URL {
        let digest = SHA256.hash(data: Data(regionId.utf8))
            .map { String(format: "%02x", $0) }
            .joined()
        let directory = try offlineRegionRoot(create: create)
            .appendingPathComponent(digest, isDirectory: true)
        if create {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        }
        return directory
    }

    private func offlineRegionTileStore(_ regionId: String) throws -> TileStore {
        _ = TileStore.default
        if isOfflineRegionMarkedComplete(regionId), sharedStyleURLs(regionId).isEmpty,
           let legacy = existingOfflineRegionTileStore(regionId) { return legacy }
        let tilePath = try offlineRegionRoot(create: true)
            .appendingPathComponent("shared-tiles", isDirectory: true)
        try FileManager.default.createDirectory(at: tilePath, withIntermediateDirectories: true)
        return TileStore.shared(for: tilePath)
    }

    private func existingOfflineRegionTileStore(_ regionId: String) -> TileStore? {
        guard let directory = try? offlineRegionDirectory(regionId, create: false) else { return nil }
        let tilePath = directory.appendingPathComponent("tiles", isDirectory: true)
        guard FileManager.default.fileExists(atPath: tilePath.path) else { return nil }
        return TileStore.shared(for: tilePath)
    }

    private func offlineRegionDataPath(_ regionId: String) throws -> URL {
        let legacy = isOfflineRegionMarkedComplete(regionId) && sharedStyleURLs(regionId).isEmpty
        let path: URL
        if legacy {
            path = try offlineRegionDirectory(regionId, create: true).appendingPathComponent("map-data", isDirectory: true)
        } else {
            path = try offlineRegionRoot(create: true).appendingPathComponent("shared-data", isDirectory: true)
        }
        try FileManager.default.createDirectory(at: path, withIntermediateDirectories: true)
        return path
    }

    private func isOfflineRegionMarkedComplete(_ regionId: String) -> Bool {
        guard let directory = try? offlineRegionDirectory(regionId, create: false) else { return false }
        return FileManager.default.fileExists(
            atPath: directory.appendingPathComponent(".complete").path
        )
    }

    private var downloadStyles: [StyleURI] = []

    private func sharedStyleURLs(_ id: String) -> [String] {
        guard let directory = try? offlineRegionDirectory(id, create: false),
              let data = try? Data(contentsOf: directory.appendingPathComponent(".complete")),
              let urls = try? JSONDecoder().decode([String].self, from: data) else { return [] }
        return urls
    }

    private func setOfflineRegionComplete(_ regionId: String, complete: Bool) throws {
        let marker = try offlineRegionDirectory(regionId, create: true)
            .appendingPathComponent(".complete")
        if complete {
            try JSONEncoder().encode(downloadStyles.map { $0.rawValue }).write(to: marker, options: .atomic)
        } else if FileManager.default.fileExists(atPath: marker.path) {
            try FileManager.default.removeItem(at: marker)
        }
    }

    private func offlineRegionStores() throws -> [OfflineStoreEntry] {
        _ = TileStore.default
        var stores: [OfflineStoreEntry] = []
        let root = try offlineRegionRoot(create: false)
        if FileManager.default.fileExists(atPath: root.path) {
            let directories = try FileManager.default.contentsOfDirectory(
                at: root,
                includingPropertiesForKeys: [.isDirectoryKey],
                options: [.skipsHiddenFiles]
            )
            for directory in directories where directory.lastPathComponent.count == 64 {
                let values = try directory.resourceValues(forKeys: [.isDirectoryKey])
                let tilePath = directory.appendingPathComponent("tiles", isDirectory: true)
                if values.isDirectory == true && FileManager.default.fileExists(atPath: tilePath.path) {
                    stores.append(OfflineStoreEntry(store: TileStore.shared(for: tilePath), isolated: true))
                }
            }
        }
        let shared = root.appendingPathComponent("shared-tiles", isDirectory: true)
        if FileManager.default.fileExists(atPath: shared.path) {
            stores.append(OfflineStoreEntry(store: TileStore.shared(for: shared), isolated: true))
        }
        stores.append(OfflineStoreEntry(store: TileStore.default, isolated: false))
        return stores
    }

    private func loadOfflineRegions(
        _ stores: [OfflineStoreEntry],
        index: Int = 0,
        regions: [String: OfflineRegionEntry] = [:],
        readError: String? = nil,
        onStoreProgress: ((Int, Int, Bool, String?) -> Void)? = nil,
        completion: @escaping ([String: OfflineRegionEntry]?, String?) -> Void
    ) {
        guard index < stores.count else {
            completion(regions, readError)
            return
        }
        let entry = stores[index]
        onStoreProgress?(index + 1, stores.count, false, nil)
        entry.store.allTileRegions { result in
            switch result {
            case .success(let tileRegions):
                onStoreProgress?(index + 1, stores.count, true, nil)
                var updated = regions
                for region in tileRegions {
                    if updated[region.id] == nil || entry.isolated {
                        updated[region.id] = OfflineRegionEntry(region: region, isolated: entry.isolated)
                    }
                }
                self.loadOfflineRegions(
                    stores, index: index + 1, regions: updated,
                    readError: readError, onStoreProgress: onStoreProgress,
                    completion: completion
                )
            case .failure(let error):
                onStoreProgress?(index + 1, stores.count, true, error.localizedDescription)
                let storeError = readError.map { "\($0); \(error.localizedDescription)" }
                    ?? error.localizedDescription
                self.loadOfflineRegions(
                    stores, index: index + 1, regions: regions,
                    readError: storeError, onStoreProgress: onStoreProgress,
                    completion: completion
                )
            }
        }
    }

    /// Opens only a region downloaded on this device. The region is checked before any
    /// view is shown, no online starting style is loaded, and Mapbox network access is
    /// switched off until the map closes so only downloaded data is displayed.
    @objc(initializeOffline:)
    func initializeOffline(command: CDVInvokedUrlCommand) {
        DispatchQueue.main.async {
            guard let options = command.argument(at: 0) as? [String: Any] else {
                self.sendError("MAPBOX_OPTIONS_REQUIRED", command)
                return
            }
            guard self.validInput(options, command) else { return }

            let regionId = (options["regionId"] as? String ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            guard !regionId.isEmpty else {
                self.sendError("MAPBOX_REGION_ID_REQUIRED", command)
                return
            }
            guard regionId.utf8.count <= 256 else {
                self.sendError("MAPBOX_INVALID_REGION_ID", command)
                return
            }

            let minZoom: CGFloat?
            let maxZoom: CGFloat?
            do {
                minZoom = try self.optionalCameraZoom(options, "minZoom")
                maxZoom = try self.optionalCameraZoom(options, "maxZoom")
            } catch {
                self.sendError(self.errorCode(error, fallback: "MAPBOX_INVALID_ZOOM"), command)
                return
            }
            if let minZoom = minZoom, let maxZoom = maxZoom, minZoom > maxZoom {
                self.sendError("MAPBOX_INVALID_ZOOM_RANGE", command)
                return
            }
            let token = self.getAccessToken()
            guard !token.isEmpty else {
                self.sendError("MAPBOX_TOKEN_MISSING", command)
                return
            }

            guard self.isOfflineRegionMarkedComplete(regionId) else {
                self.sendError("MAPBOX_REGION_NOT_ISOLATED", command)
                return
            }

            let generation = self.sessionGeneration
            let regionStore: TileStore
            do {
                regionStore = try self.offlineRegionTileStore(regionId)
            } catch {
                self.sendError(self.sanitizeError(contextMessage: "MAPBOX_OFFLINE_STORAGE_FAILED", error: error), command)
                return
            }
            regionStore.tileRegionGeometry(forId: regionId) { result in
                DispatchQueue.main.async {
                    guard generation == self.sessionGeneration else {
                        self.sendError("MAPBOX_OPERATION_CANCELLED", command)
                        return
                    }
                    guard case .success = result else {
                        self.sendError("MAPBOX_REGION_NOT_DOWNLOADED", command)
                        return
                    }
                    self.openOfflineMapView(regionId: regionId, options: options,
                                            minZoom: minZoom, maxZoom: maxZoom,
                                            token: token, regionStore: regionStore, command: command)
                }
            }
        }
    }

    private var coverageSubscription: AnyCancelable?

    private func installOfflineCoverage(_ target: MapView, _ values: [Any]) throws {
        guard !values.isEmpty && values.count <= maxOfflineRegions else {
            throw OfflineAreaError(message: "MAPBOX_INVALID_OFFLINE_AREA")
        }
        let mask = OfflineCoverageView(frame: target.bounds)
        mask.map = target
        mask.polygons = try values.map { value in
            guard let polygon = try self.offlineAreaPolygon(["polygon": value]) else {
                throw OfflineAreaError(message: "MAPBOX_INVALID_POLYGON")
            }
            return polygon
        }
        mask.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        mask.contentMode = .redraw
        mask.backgroundColor = .clear
        mask.isOpaque = false
        mask.isUserInteractionEnabled = false
        target.insertSubview(mask, at: min(1, target.subviews.count))
        coverageSubscription = target.mapboxMap.onCameraChanged.observe { [weak mask] _ in
            mask?.setNeedsDisplay()
        }
    }

    private func openOfflineMapView(regionId: String, options: [String: Any],
                                    minZoom: CGFloat?, maxZoom: CGFloat?,
                                    token: String, regionStore: TileStore,
                                    command: CDVInvokedUrlCommand) {
        self.closeInternal()
        self.activeOfflineRegionStore = regionStore
        self.activeOfflineRegionId = regionId
        self.initialCameraMinZoom = minZoom
        self.initialCameraMaxZoom = maxZoom
        self.offlineRegionCameraBoundsActive = false
        self.rememberCommand(command)

        MapboxOptions.accessToken = token

        // Placeholder camera; showDownloadedRegion centres and fits the region.
        let camera = CameraOptions(
            center: CLLocationCoordinate2D(latitude: 0, longitude: 0),
            zoom: 12
        )
        let isInline = options["inline"] as? Bool ?? false
        let behindWebView = options["behindWebView"] as? Bool ?? true
        // Keep offline rendering separate from the browsing cache, including during creation.
        OfflineSwitch.shared.isMapboxStackConnected = false
        let previousTileStore = MapboxMapsOptions.tileStore
        let previousDataPath = MapboxMapsOptions.dataPath
        let mapView: MapView
        do {
            MapboxMapsOptions.tileStore = regionStore
            MapboxMapsOptions.dataPath = try offlineRegionDataPath(regionId)
            // No starting style: the online default map is never requested.
            let initOptions = MapInitOptions(cameraOptions: camera, styleURI: nil)
            mapView = MapView(
                frame: isInline ? self.frameFromOptions(options) : self.webView.bounds,
                mapInitOptions: initOptions
            )
            if let polygons = options["offlineCoverage"] as? [Any] {
                try installOfflineCoverage(mapView, polygons)
            }
        } catch {
            MapboxMapsOptions.tileStore = previousTileStore
            MapboxMapsOptions.dataPath = previousDataPath
            sendError(sanitizeError(contextMessage: "MAPBOX_OFFLINE_MAP_INIT_FAILED", error: error), command)
            closeInternal()
            return
        }
        MapboxMapsOptions.tileStore = previousTileStore
        MapboxMapsOptions.dataPath = previousDataPath

        if minZoom != nil || maxZoom != nil {
            do {
                try mapView.mapboxMap.setCameraBounds(with: CameraBoundsOptions(
                    maxZoom: maxZoom, minZoom: minZoom
                ))
                // Reapply after bounds: MapInitOptions may have clamped zoom to SDK defaults.
                mapView.mapboxMap.setCamera(to: camera)
            } catch {
                self.sendError("MAPBOX_ZOOM_BOUNDS_CONFLICT", command)
                return
            }
        }

        mapView.ornaments.options.compass.visibility = .hidden
        mapView.ornaments.options.scaleBar.visibility = .hidden

        mapView.autoresizingMask = isInline ? [] : [.flexibleWidth, .flexibleHeight]

        if behindWebView, let superview = self.webView.superview {
            self.makeWebViewTransparent()

            // frameFromOptions() returns coordinates relative to the WebView.
            // Convert them to the WebView's superview coordinate system
            // before adding the native Mapbox view.
            let mapFrameInWebView = self.frameFromOptions(options)

            let mapFrameInSuperview =
                self.webView.convert(mapFrameInWebView, to: superview)

            mapView.frame = mapFrameInSuperview

            superview.insertSubview(mapView, belowSubview: self.webView)

            self.installMapTouchOverlay(
                in: superview,
                frame: mapFrameInSuperview
            )
        } else {
            self.webView.superview?.addSubview(mapView)
        }

        self.mapView = mapView
        mapView.gestures.panGestureRecognizer.addTarget(self, action: #selector(self.pauseCameraFollowForGesture(_:)))
        mapView.gestures.pinchGestureRecognizer.addTarget(self, action: #selector(self.pauseCameraFollowForGesture(_:)))
        self.annotations = mapView.annotations.makePointAnnotationManager()
        self.installMapTapHandler(on: mapView)

        if !isInline {
            let closeButton = UIButton(type: .system)
            closeButton.setTitle("Close", for: .normal)
            closeButton.backgroundColor = UIColor.white
            closeButton.layer.cornerRadius = 6
            closeButton.contentEdgeInsets = UIEdgeInsets(top: 8, left: 14, bottom: 8, right: 14)
            closeButton.addTarget(self, action: #selector(self.closeFromButton), for: .touchUpInside)
            closeButton.translatesAutoresizingMaskIntoConstraints = false
            mapView.addSubview(closeButton)

            NSLayoutConstraint.activate([
                closeButton.topAnchor.constraint(equalTo: mapView.safeAreaLayoutGuide.topAnchor, constant: 12),
                closeButton.trailingAnchor.constraint(equalTo: mapView.trailingAnchor, constant: -16)
            ])
        }

        mapView.superview?.layoutIfNeeded()
        mapView.layoutIfNeeded()
        self.showDownloadedRegion(regionId: regionId, options: options, command: command)
    }

    @objc(setCamera:)
    func setCamera(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            guard let camera = self.cameraFromOptions(options, mapView: mapView, command) else { return }
            mapView.mapboxMap.setCamera(to: camera)

            self.sendSuccess(command)
        }
    }

    /// Camera for setCamera/flyTo: omitted values keep the current camera. Returns nil
    /// after reporting the error when the coordinates are invalid.
    private func cameraFromOptions(_ options: [String: Any], mapView: MapView,
                                   _ command: CDVInvokedUrlCommand) -> CameraOptions? {
        let latitude = doubleOption(options["latitude"], defaultValue: mapView.cameraState.center.latitude)
        let longitude = doubleOption(options["longitude"], defaultValue: mapView.cameraState.center.longitude)

        guard isValidLatitude(latitude), isValidLongitude(longitude) else {
            sendError("MAPBOX_INVALID_COORDINATES", command)
            return nil
        }

        let zoom = doubleOption(options["zoom"], defaultValue: mapView.cameraState.zoom)
        let bearing = doubleOption(options["bearing"], defaultValue: mapView.cameraState.bearing)
        let pitch = doubleOption(options["pitch"], defaultValue: mapView.cameraState.pitch)
        return CameraOptions(
            center: CLLocationCoordinate2D(latitude: latitude, longitude: longitude),
            zoom: zoom,
            bearing: bearing,
            pitch: pitch
        )
    }

    @objc(resetMapBearing:)
    func resetMapBearing(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            mapView.camera.ease(
                to: CameraOptions(bearing: 0),
                duration: 0.4
            )

            self.sendSuccess(command)
        }
    }

    @objc(flyTo:)
    func flyTo(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            guard let camera = self.cameraFromOptions(options, mapView: mapView, command) else { return }

            let duration = (options["duration"] as? Double)
                .flatMap { $0.isFinite ? min(max($0, 0), 10000) / 1000.0 : nil }
            mapView.camera.fly(to: camera, duration: duration)

            self.sendSuccess(command)
        }
    }

    @objc(setViewport:)
    func setViewport(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            let newFrame = self.frameFromOptions(options)

            if let superview = mapView.superview,
               self.webView.superview === superview {

                let convertedFrame =
                    self.webView.convert(newFrame, to: superview)

                mapView.frame = convertedFrame
                self.mapTouchOverlay?.frame = convertedFrame

            } else {

                mapView.frame = newFrame
                self.mapTouchOverlay?.frame = newFrame
            }

            self.sendSuccess(command)
        }
    }

    @objc(setTouchableRects:)
    func setTouchableRects(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            let rects = command.argument(at: 0) as? [[String: Any]] ?? []

            let maxRects = 256
            guard rects.count <= maxRects else {
                self.sendError("MAPBOX_TOO_MANY_TOUCH_REGIONS", command)
                return
            }

            self.mapTouchOverlay?.touchableRects = rects.compactMap {
                self.touchRectFromOptions($0)
            }
            self.sendSuccess(command)
        }
    }

    @objc(enableUserLocation:)
    func enableUserLocation(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            self.requestLocationAuthorizationIfNeeded()
            self.installFilteredPuck(on: mapView)
            mapView.location.options.puckType = .puck2D()
            mapView.location.options.puckBearingEnabled = true
            self.isUserLocationEnabled = true
            // The dot is fed by the jitter filter, so it needs fixes even without tracking.
            self.headingLocationManager?.startUpdatingLocation()
            if let display = self.filteredDisplayCoordinate {
                self.publishFilteredPuck(display)
            }
            self.fireTrackingStatusChanged()
            self.sendSuccess(command)
        }
    }

    @objc(setDeviceHeadingEnabled:)
    func setDeviceHeadingEnabled(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            let enabled = options["enabled"] as? Bool ?? true

            if enabled {
                mapView.location.options.puckType = .puck2D(.makeDefault(showBearing: true))
                mapView.location.options.puckBearing = .heading
            }

            mapView.location.options.puckBearingEnabled = enabled
            self.isDeviceHeadingEnabled = enabled
            self.fireTrackingStatusChanged()
            self.sendSuccess(command)
        }
    }

    @objc(setHeadingFollowMode:)
    func setHeadingFollowMode(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            let enabled = options["enabled"] as? Bool ?? true

            if !enabled {
                self.stopHeadingFollowMode()
                self.sendSuccess(command)
                return
            }

            mapView.location.options.puckType = .puck2D(.makeDefault(showBearing: true))
            mapView.location.options.puckBearing = .heading
            mapView.location.options.puckBearingEnabled = true

            self.startHeadingFollowMode(command)
        }
    }

    @objc(setUserTrackingEnabled:)
    func setUserTrackingEnabled(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            let enabled = options["enabled"] as? Bool ?? true

            if !enabled {
                self.stopUserTracking()
                self.sendSuccess(command)
                return
            }

            guard self.applyTrackingProfile(options, command) else { return }
            self.startUserTracking(command)
        }
    }

    private func startHeadingFollowMode(_ command: CDVInvokedUrlCommand) {
        guard CLLocationManager.headingAvailable() else {
            sendError("MAPBOX_HEADING_SENSOR_UNAVAILABLE", command)
            return
        }

        requestLocationAuthorizationIfNeeded()
        headingLocationManager?.startUpdatingHeading()
        isHeadingFollowModeEnabled = true
        fireTrackingStatusChanged()
        sendSuccess(command)
    }

    private func startUserTracking(_ command: CDVInvokedUrlCommand) {
        requestLocationAuthorizationIfNeeded()
        isUserTrackingEnabled = true
        resumeCameraFollowing()
        fireTrackingStatusChanged()
        headingLocationManager?.startUpdatingLocation()
        sendSuccess(command)
    }

    private func stopUserTracking() {
        isUserTrackingEnabled = false
        isCameraFollowingUser = false
        fireTrackingStatusChanged()
        // The dot keeps its stream while user location is shown; the filter keeps its
        // position so the dot does not jump when tracking restarts.
        if !isUserLocationEnabled {
            headingLocationManager?.stopUpdatingLocation()
        }
    }

    private(set) var isRecenterAnimating = false
    private var recenterAnimationGeneration: UInt64 = 0

    func resetRecenterAnimation() {
        recenterAnimationGeneration &+= 1
        isRecenterAnimating = false
    }

    func runRecenterAnimation(to camera: CameraOptions, duration: Double = 1.5) {
        guard let mapView = mapView else { return }
        recenterAnimationGeneration &+= 1
        let generation = recenterAnimationGeneration
        isRecenterAnimating = true
        mapView.camera.fly(to: camera, duration: duration) { [weak self] _ in
            guard let self = self, self.recenterAnimationGeneration == generation else { return }
            self.isRecenterAnimating = false
        }
    }

    func resumeCameraFollowing() {
        isCameraFollowingUser = true
    }

    func isTrackingLocationManager(_ manager: CLLocationManager) -> Bool {
        isUserTrackingEnabled && manager === headingLocationManager
    }

    @objc private func pauseCameraFollowForGesture(_ recognizer: UIGestureRecognizer) {
        guard recognizer.state == .began || recognizer.state == .changed else { return }
        guard isCameraFollowingUser else { return }
        isCameraFollowingUser = false
        resetRecenterAnimation()
        mapView?.camera.cancelAnimations()
    }

    private func locationServicesAvailable() -> Bool {
        guard CLLocationManager.locationServicesEnabled() else { return false }
        let authorization = CLLocationManager.authorizationStatus()
        return authorization == .authorizedWhenInUse || authorization == .authorizedAlways
    }

    private func stopHeadingFollowMode() {
        headingLocationManager?.stopUpdatingHeading()
        lastHeadingBearing = -1
        lastHeadingUpdate = 0
        isHeadingFollowModeEnabled = false
        fireTrackingStatusChanged()
    }

    /// Creates the shared heading/location manager once and asks for permission if needed.
    private func requestLocationAuthorizationIfNeeded() {
        if headingLocationManager == nil {
            let manager = CLLocationManager()
            manager.delegate = self
            manager.headingFilter = 1
            manager.desiredAccuracy = kCLLocationAccuracyBest
            // Every fix is wanted: the jitter filter decides what counts as movement, and
            // a distance filter would starve it (and the "lost" GPS status) while still.
            manager.distanceFilter = kCLDistanceFilterNone
            manager.activityType = Self.activityType(for: locationFilter.profile)
            // A recording must not stop by itself when the user pauses for a while.
            manager.pausesLocationUpdatesAutomatically = false
            headingLocationManager = manager
        }

        if CLLocationManager.authorizationStatus() == .notDetermined {
            headingLocationManager?.requestWhenInUseAuthorization()
        }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateHeading newHeading: CLHeading) {
        guard manager === headingLocationManager else { return }
        var bearing = newHeading.trueHeading >= 0 ? newHeading.trueHeading : newHeading.magneticHeading
        guard bearing >= 0 else {
            return
        }

        let now = Date().timeIntervalSince1970
        if now - lastHeadingUpdate < 0.08 {
            return
        }

        if lastHeadingBearing >= 0 {
            var diff = abs(bearing - lastHeadingBearing)
            diff = min(diff, 360.0 - diff)

            if diff < 1.5 {
                return
            }

            bearing = lastHeadingBearing + shortestBearingDelta(from: lastHeadingBearing, to: bearing) * 0.25
            if bearing < 0 {
                bearing += 360.0
            } else if bearing >= 360.0 {
                bearing -= 360.0
            }
        }

        lastHeadingBearing = bearing
        lastHeadingUpdate = now

        runForSession {
            guard !self.isRecenterAnimating else { return }
            self.mapView?.mapboxMap.setCamera(to: CameraOptions(bearing: bearing))
        }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard manager === headingLocationManager else { return }
        for location in locations {
            handleFilteredLocation(location)
        }
    }

    /// Milliseconds on the clock CLLocation timestamps use.
    func locationNowMs() -> Int64 {
        Int64((Date().timeIntervalSince1970 * 1000).rounded())
    }

    /// Runs one fix through the jitter filter and moves the dot, camera and path from the
    /// result. Every location manager may feed it: a fix seen twice is ignored by its time.
    func handleFilteredLocation(_ location: CLLocation) {
        let fix = LocationJitterFilter.Fix(
            latitude: location.coordinate.latitude,
            longitude: location.coordinate.longitude,
            accuracy: location.horizontalAccuracy >= 0 ? location.horizontalAccuracy : .nan,
            speed: location.speed >= 0 ? location.speed : .nan,
            speedAccuracy: location.speedAccuracy >= 0 ? location.speedAccuracy : .nan,
            timeMs: Int64((location.timestamp.timeIntervalSince1970 * 1000).rounded())
        )
        let result = locationFilter.process(fix, nowMs: locationNowMs())
        lastFilteredSpeed = result.speedMps
        lastFixMoving = result.moving
#if DEBUG
        NSLog("MapboxLocation %@ acc=%.1f speed=%.2f moving=%ld record=%ld segment=%ld profile=%@",
              result.decision.rawValue, location.horizontalAccuracy, location.speed,
              result.moving ? 1 : 0, result.record ? 1 : 0, result.startSegment ? 1 : 0,
              locationFilter.profile.name)
#endif

        if result.moveDisplay {
            let display = CLLocationCoordinate2D(latitude: result.displayLatitude, longitude: result.displayLongitude)
            filteredDisplayCoordinate = display
            publishFilteredPuck(display)
            runForSession {
                guard self.isUserTrackingEnabled, self.isCameraFollowingUser, !self.isRecenterAnimating,
                      let mapView = self.mapView else { return }
                mapView.camera.ease(
                    to: CameraOptions(center: display),
                    duration: self.trackingCameraAnimationDuration
                )
            }
        }

        if result.record {
            let coordinate = CLLocationCoordinate2D(latitude: result.recordLatitude, longitude: result.recordLongitude)
            let startSegment = result.startSegment
            runForSession {
                guard self.isUserTrackingEnabled else { return }
                self.recordPathPoint(coordinate, startSegment: startSegment)
            }
        }
    }

    /// Puts the filtered position on the dot. Raw fixes never reach it directly.
    func publishFilteredPuck(_ coordinate: CLLocationCoordinate2D) {
        guard isUserLocationEnabled else { return }
        filteredPuckLocations.send([Location(coordinate: coordinate)])
    }

    /// Feeds the dot from the jitter filter instead of raw Core Location fixes. The compass
    /// heading still comes from Mapbox's own provider, turned for the screen orientation as
    /// Mapbox does for its default data.
    private func installFilteredPuck(on mapView: MapView) {
        if let model = puckDataModel, mapView.location.dataModel === model { return }
        let headingProvider = AppleLocationProvider()
        let heading = headingProvider.onHeadingUpdate.map { [weak mapView] heading -> Heading in
            let orientation = mapView?.window?.windowScene?.interfaceOrientation ?? .portrait
            let adjustment: CLLocationDirection
            switch orientation {
            case .portraitUpsideDown: adjustment = 180
            case .landscapeLeft: adjustment = -90
            case .landscapeRight: adjustment = 90
            default: adjustment = 0
            }
            var direction = (heading.direction + adjustment).truncatingRemainder(dividingBy: 360)
            if direction < 0 { direction += 360 }
            return Heading(direction: direction, accuracy: heading.accuracy)
        }
        let model = LocationDataModel(
            location: filteredPuckLocations.filter { !$0.isEmpty }.eraseToAnyPublisher(),
            heading: heading.eraseToAnyPublisher()
        )
        puckHeadingProvider = headingProvider
        puckDataModel = model
        mapView.location.dataModel = model
    }

    private func resetLocationFilter() {
        locationFilter.reset()
        locationFilter.setProfile(LocationJitterFilter.walking)
        filteredDisplayCoordinate = nil
        lastFilteredSpeed = 0
        lastFixMoving = false
        filteredPuckLocations.send([])
        puckDataModel = nil
        puckHeadingProvider = nil
    }

    /// Reads the optional trackingProfile ("walking", "cycling" or "driving") and applies its
    /// thresholds. Absent keeps the current profile; anything else is an error.
    func applyTrackingProfile(_ options: [String: Any], _ command: CDVInvokedUrlCommand) -> Bool {
        guard let value = options["trackingProfile"], !(value is NSNull) else { return true }
        guard let name = value as? String, LocationJitterFilter.isKnownProfile(name) else {
            sendError("MAPBOX_INVALID_TRACKING_PROFILE", command)
            return false
        }
        locationFilter.setProfile(LocationJitterFilter.profile(named: name))
        headingLocationManager?.activityType = Self.activityType(for: locationFilter.profile)
        return true
    }

    static func activityType(for profile: LocationJitterFilter.Profile) -> CLActivityType {
        if profile.name == LocationJitterFilter.driving.name { return .automotiveNavigation }
        if profile.name == LocationJitterFilter.cycling.name { return .otherNavigation }
        return .fitness
    }

    /// Adds one filtered point to the live path, starting a new segment after a GPS gap.
    private func recordPathPoint(_ coordinate: CLLocationCoordinate2D, startSegment: Bool) {
        guard isPathTrackingActive, !isPathTrackingPaused else { return }
        guard pathPoints.count < MapboxSecurity.maxPoints else {
            stopUserTracking()
            return // Keep the recording available to stopPathTracking().
        }
        if startSegment {
            startNewPathSegment()
        }
        pathPoints.append(coordinate)
        currentSegment.append(coordinate)
        updatePathAnnotation()
    }

    /// Ends the live segment and opens a new one, exactly as pause followed by continue
    /// does, so a GPS gap is drawn as a break instead of a straight line through buildings.
    private func startNewPathSegment() {
        guard !currentSegment.isEmpty else { return }
        if let annotation = currentSegmentAnnotation {
            pathAnnotations.append(annotation)
            currentSegmentAnnotation = nil
        }
        pathSegments.append(currentSegment)
        currentSegment.removeAll()
    }

    /// Starts a new or resumed segment at the user's last trusted position, if it is recent.
    private func seedPathSegment() {
        guard currentSegment.isEmpty, pathPoints.count < MapboxSecurity.maxPoints,
              let seed = locationFilter.seedPoint(nowMs: locationNowMs()) else { return }
        let coordinate = CLLocationCoordinate2D(latitude: seed.latitude, longitude: seed.longitude)
        pathPoints.append(coordinate)
        currentSegment.append(coordinate)
        updatePathAnnotation()
    }

    /// Adds the user's real end point when recording pauses or stops, if it was not recorded yet.
    private func appendPathFinishPoint() {
        guard !currentSegment.isEmpty, pathPoints.count < MapboxSecurity.maxPoints,
              let end = locationFilter.finishPoint() else { return }
        locationFilter.markFinishRecorded()
        let coordinate = CLLocationCoordinate2D(latitude: end.latitude, longitude: end.longitude)
        pathPoints.append(coordinate)
        currentSegment.append(coordinate)
        updatePathAnnotation()
    }

    func locationManagerShouldDisplayHeadingCalibration(_ manager: CLLocationManager) -> Bool {
        return true
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        // Tracking keeps running after a transient failure; one-shot location requests are
        // answered by MapboxPluginParity, which overrides this method.
    }

    private func shortestBearingDelta(from: CLLocationDirection, to: CLLocationDirection) -> CLLocationDirection {
        return (to - from + 540.0).truncatingRemainder(dividingBy: 360.0) - 180.0
    }

    @objc(addMarker:)
    func addMarker(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }

            let id: String
            if let rawId = options["id"] {
                guard let idStr = self.stringOption(rawId) else {
                    self.sendError("MAPBOX_INVALID_MARKER_ID_TYPE", command)
                    return
                }
                guard !idStr.isEmpty else {
                    self.sendError("MAPBOX_EMPTY_MARKER_ID", command)
                    return
                }
                id = idStr
            } else {
                id = String(Int(Date().timeIntervalSince1970 * 1000))
            }

            let latitude = self.doubleOption(options["latitude"], defaultValue: 0)
            let longitude = self.doubleOption(options["longitude"], defaultValue: 0)

            guard self.isValidLatitude(latitude), self.isValidLongitude(longitude) else {
                self.sendError("MAPBOX_INVALID_COORDINATES", command)
                return
            }

            guard self.markers[id] != nil || self.markers.count < self.maxMarkers,
                  id.utf8.count <= 256 else { self.sendError("MAPBOX_MARKER_LIMIT_EXCEEDED", command); return }
            let isFind = options["isFind"] as? Bool ?? false
            if let rawBadge = options["badge"], !(rawBadge is NSNull) {
                guard let badge = self.badgeOption(rawBadge) else {
                    self.sendError("MAPBOX_INVALID_BADGE", command)
                    return
                }
                self.addMarkerInternal(id: id, latitude: latitude, longitude: longitude,
                                       style: MarkerStyle(color: badge.fill, isFind: false, imageUrl: nil, badge: badge))
                self.sendSuccess(["id": id], command)
                return
            }
            guard let style = self.markerStyle(isFind: isFind, pinColor: options["pinColor"], imageUrl: options["imageUrl"], pinStyle: options["pinStyle"], isOnline: options["isOnline"] as? Bool ?? true, isPublic: options["isPublic"] as? Bool ?? true, findGiven: (options["isFind"] as? Bool) != nil) else {
                self.sendError(self.markerImageNotAllowed, command)
                return
            }
            self.addMarkerInternal(id: id, latitude: latitude, longitude: longitude, style: style)
            self.sendSuccess(["id": id], command)
        }
    }

    @objc(loadMarkers:)
    func loadMarkers(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            let replace = options["replace"] as? Bool ?? true
            let markers = options["markers"] as? [[String: Any]] ?? []
            var ids = replace ? Set<String>() : Set(self.markers.keys)
            var styles: [MarkerStyle] = []
            for (index, marker) in markers.enumerated() {
                let id = marker["Id"].flatMap(self.stringOption) ?? String(index)
                guard !id.isEmpty, id.utf8.count <= 256 else { self.sendError("MAPBOX_INVALID_MARKER_ID", command); return }
                let isFind = marker["IsFind"] as? Bool ?? false
                guard let style = self.markerStyle(isFind: isFind, pinColor: marker["PinColor"], imageUrl: marker["ImageUrl"], pinStyle: marker["PinStyle"], isOnline: marker["IsOnline"] as? Bool ?? true, isPublic: marker["IsPublic"] as? Bool ?? true, findGiven: (marker["IsFind"] as? Bool) != nil) else {
                    self.sendError(self.markerImageNotAllowed, command); return
                }
                styles.append(style)
                ids.insert(id)
            }
            guard markers.count <= self.maxMarkers, ids.count <= self.maxMarkers else {
                self.sendError("MAPBOX_TOO_MANY_MARKERS", command); return
            }
            if replace { self.clearMarkersInternal() }
            for (index, marker) in markers.enumerated() {
                let id = marker["Id"].flatMap(self.stringOption) ?? String(index)
                let latitude = self.doubleOption(marker["Latitude"], defaultValue: 0)
                let longitude = self.doubleOption(marker["Longitude"], defaultValue: 0)
                guard self.isValidLatitude(latitude), self.isValidLongitude(longitude) else {
                    continue
                }
                self.addMarkerInternal(id: id, latitude: latitude, longitude: longitude, style: styles[index], publish: false)
            }
            self.annotations?.annotations = Array(self.markers.values)

            self.sendSuccess(command)
        }
    }

    @objc(removeMarker:)
    func removeMarker(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            guard let id = options["id"] as? String, !id.isEmpty else {
                self.sendError("MAPBOX_MARKER_ID_REQUIRED", command)
                return
            }
            self.markers.removeValue(forKey: id)
            self.markerStyles.removeValue(forKey: id)
            // Keep shared downloads alive without retaining the removed marker.
            for imageUrl in Array(self.pendingMarkerImages.keys) {
                self.pendingMarkerImages[imageUrl]?.removeAll { $0 == id }
            }
            self.annotations?.annotations = Array(self.markers.values)
            self.sendSuccess(command)
        }
    }

    @objc(clearMarkers:)
    func clearMarkers(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            self.clearMarkersInternal()
            self.sendSuccess(command)
        }
    }

    @objc(loadBoundaries:)
    func loadBoundaries(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            let boundaries = options["boundaries"] as? [[String: Any]] ?? []
            guard boundaries.count <= self.maxBoundaries else {
                self.sendError("MAPBOX_TOO_MANY_BOUNDARIES", command)
                return
            }
            var vertices = 0
            for boundary in boundaries {
                vertices += (boundary["geometry"] as? [Any])?.count ?? 0
                guard vertices <= MapboxSecurity.maxPoints else { self.sendError("MAPBOX_TOO_MANY_BOUNDARY_VERTICES", command); return }
            }
            self.boundaryVisible = options["visible"] as? Bool ?? true
            self.boundaryAnnotations = self.boundaryAnnotationsFromOptions(options, boundaries: boundaries)
            self.applyBoundaryVisibility()
            self.sendSuccess(["count": self.boundaryAnnotations.count], command)
        }
    }

    @objc(setBoundaryVisibility:)
    func setBoundaryVisibility(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            self.boundaryVisible = options["visible"] as? Bool ?? true
            self.applyBoundaryVisibility()
            self.sendSuccess(command)
        }
    }

    @objc(clearBoundaries:)
    func clearBoundaries(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            self.clearBoundariesInternal()
            self.sendSuccess(command)
        }
    }

    @objc(startBoundaryDrawing:)
    func startBoundaryDrawing(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            guard self.ensureBoundaryDrawingAnnotationManagers() else {
                self.sendError("MAPBOX_DRAWING_INIT_FAILED", command)
                return
            }

            self.clearBoundaryDrawingInternal()
            self.isBoundaryDrawing = true
            self.lastBoundaryDrawingTapTs = 0
            self.sendSuccess(command)
        }
    }

    @objc(undoBoundaryPoint:)
    func undoBoundaryPoint(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.isBoundaryDrawing else {
                self.sendError("MAPBOX_DRAWING_NOT_ACTIVE", command)
                return
            }

            guard !self.boundaryDrawingPoints.isEmpty else {
                self.sendError("MAPBOX_NOTHING_TO_UNDO", command)
                return
            }

            self.boundaryDrawingPoints.removeLast()
            self.redrawBoundaryDrawing()
            self.notifyBoundaryAreaChanged()
            self.sendSuccess(command)
        }
    }

    @objc(saveBoundaryDrawing:)
    func saveBoundaryDrawing(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.isBoundaryDrawing else {
                self.sendError("MAPBOX_DRAWING_NOT_ACTIVE", command)
                return
            }

            guard self.boundaryDrawingPoints.count >= 3 else {
                self.sendError("MAPBOX_BOUNDARY_TOO_FEW_POINTS", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }

            let geometry = self.boundaryDrawingPoints.map { point in
                ["lat": point.latitude, "lon": point.longitude]
            }
            let result: [String: Any] = [
                "name": options["name"] as? String ?? "",
                "geometry": geometry,
                "count": self.boundaryDrawingPoints.count,
                "areaAcres": self.calculateBoundaryAreaAcres(self.boundaryDrawingPoints)
            ]

            if let polygon = self.boundaryDrawingPolygon {
                self.completedBoundaryDrawingPolygons.append(polygon)
                self.boundaryDrawingPolygon = nil
            }
            self.removeActiveBoundaryDrawingLine()
            self.removeActiveBoundaryDrawingPointAnnotations()
            self.boundaryDrawingPoints.removeAll()
            self.isBoundaryDrawing = false
            self.sendSuccess(result, command)
        }
    }

    @objc(cancelBoundaryDrawing:)
    func cancelBoundaryDrawing(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            self.clearBoundaryDrawingInternal()
            self.sendSuccess(command)
        }
    }

    // --- Path Tracking Methods ---

    private func ensureLineAnnotationManager() -> Bool {
        guard let mapView = mapView else { return false }
        if lineAnnotationManager != nil { return true }
        lineAnnotationManager = mapView.annotations.makePolylineAnnotationManager()
        // Round ends and joins: tracks turn smoothly, and gradient pieces meet without notches.
        lineAnnotationManager?.lineCap = .round
        return lineAnnotationManager != nil
    }

    /// Draws one polyline per finished segment, or, for a loaded path with gradientColors, the
    /// TrackGradient pieces. A segment needs two points to be a line.
    private func drawSegmentAnnotations() {
        guard ensureLineAnnotationManager() else { return }
        if let gradient = pathGradientColors {
            drawGradientAnnotations(gradient)
            return
        }
        for segment in pathSegments where segment.count >= 2 {
            var annotation = PolylineAnnotation(lineCoordinates: segment)
            annotation.lineColor = StyleColor(colorOption(pathLineColor, defaultColor: .red))
            annotation.lineWidth = pathLineWidth
            annotation.lineOpacity = pathLineOpacity
            annotation.lineJoin = .round
            pathAnnotations.append(annotation)
            lineAnnotationManager?.annotations.append(annotation)
        }
    }

    private func drawGradientAnnotations(_ colors: [UInt32]) {
        let segments = pathSegments.map { segment in segment.map { ($0.latitude, $0.longitude) } }
        var added: [PolylineAnnotation] = []
        for piece in TrackGradient.pieces(segments, colors: colors) {
            var annotation = PolylineAnnotation(
                lineCoordinates: Array(pathSegments[piece.segment][piece.start...piece.end]))
            annotation.lineColor = StyleColor(UIColor(
                red: CGFloat((piece.color >> 16) & 0xFF) / 255,
                green: CGFloat((piece.color >> 8) & 0xFF) / 255,
                blue: CGFloat(piece.color & 0xFF) / 255,
                alpha: CGFloat((piece.color >> 24) & 0xFF) / 255))
            annotation.lineWidth = pathLineWidth
            annotation.lineOpacity = pathLineOpacity
            annotation.lineJoin = .round
            added.append(annotation)
        }
        pathAnnotations.append(contentsOf: added)
        lineAnnotationManager?.annotations.append(contentsOf: added)
    }

    /// One "#RRGGBB" or "#RRGGBBAA" colour as 0xAARRGGBB, or nil when it is not one.
    private func argbColor(_ value: Any?) -> UInt32? {
        guard var hex = (value as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) else { return nil }
        if hex.hasPrefix("#") { hex.removeFirst() }
        guard hex.count == 6 || hex.count == 8,
              hex.allSatisfy({ $0.isHexDigit }),
              let parsed = UInt32(hex, radix: 16) else { return nil }
        return hex.count == 6 ? 0xFF00_0000 | parsed : (parsed >> 8) | ((parsed & 0xFF) << 24)
    }

    private func updatePathAnnotation() {
        guard currentSegment.count >= 2, ensureLineAnnotationManager() else { return }

        // Delete old annotation for current segment
        if let old = currentSegmentAnnotation {
            lineAnnotationManager?.annotations.removeAll { $0.id == old.id }
            currentSegmentAnnotation = nil
        }

        guard isPathVisible else { return }

        let first = currentSegment[0]
        if liveChunkStart > currentSegment.count || liveChunkFirst?.latitude != first.latitude
            || liveChunkFirst?.longitude != first.longitude {
            // A new segment: earlier pieces now belong to finished segments.
            liveChunkStart = 0
            liveChunkIds.removeAll()
            liveChunkFirst = first
        }

        var added: [PolylineAnnotation] = []
        if let firstId = liveChunkIds.first,
           !(lineAnnotationManager?.annotations.contains { $0.id == firstId } ?? false) {
            // The path was hidden and shown again: draw this segment's finished pieces again.
            liveChunkIds.removeAll()
            var start = 0
            while start < liveChunkStart {
                let piece = pathLine(Array(currentSegment[start...(start + pathChunkPoints)]))
                added.append(piece)
                liveChunkIds.append(piece.id)
                start += pathChunkPoints
            }
        }

        // Freeze full pieces; consecutive pieces share an end point so the line is continuous.
        while currentSegment.count - liveChunkStart > pathChunkPoints + 1 {
            let piece = pathLine(Array(currentSegment[liveChunkStart...(liveChunkStart + pathChunkPoints)]))
            added.append(piece)
            liveChunkIds.append(piece.id)
            liveChunkStart += pathChunkPoints
        }

        let live = pathLine(Array(currentSegment[liveChunkStart...]))
        currentSegmentAnnotation = live
        pathAnnotations.append(contentsOf: added)
        lineAnnotationManager?.annotations.append(contentsOf: added + [live])
    }

    private func pathLine(_ coordinates: [CLLocationCoordinate2D]) -> PolylineAnnotation {
        var annotation = PolylineAnnotation(lineCoordinates: coordinates)
        annotation.lineColor = StyleColor(colorOption(pathLineColor, defaultColor: .red))
        annotation.lineWidth = pathLineWidth
        annotation.lineOpacity = pathLineOpacity
        annotation.lineJoin = .round
        return annotation
    }

    @objc(startPathTracking:)
    func startPathTracking(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            if self.isPathTrackingActive {
                self.sendError("MAPBOX_TRACKING_ALREADY_ACTIVE", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            guard self.applyTrackingProfile(options, command) else { return }
            self.isPathTrackingActive = true
            self.isPathTrackingPaused = false
            self.isPathVisible = true
            self.pathTrackingStartTime = Date().timeIntervalSince1970
            self.pathPausedTotal = 0
            self.pathPauseStart = 0
            self.pathPoints.removeAll()
            self.pathAnnotations.removeAll()
            self.currentSegmentAnnotation = nil
            self.pathSegments.removeAll()
            self.currentSegment.removeAll()

            self.pathLineColor = options["lineColor"] as? String ?? "#FF0000"
            self.pathLineWidth = self.lineWidthOption(options["lineWidth"])
            self.pathLineOpacity = self.lineOpacityOption(options["lineOpacity"])
            // Live tracking draws one colour; a gradient belongs to a loaded path only.
            self.pathGradientColors = nil

            if self.boolOption(options["trackCamera"], defaultValue: true) {
                // Start at the user's current position, even if they are standing still.
                self.seedPathSegment()
                self.startUserTracking(command)
            } else {
                self.sendSuccess(["status": "started"], command)
            }
        }
    }

    @objc(stopPathTracking:)
    func stopPathTracking(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.isPathTrackingActive else {
                self.sendError("MAPBOX_TRACKING_NOT_ACTIVE", command)
                return
            }

            let wasPaused = self.isPathTrackingPaused
            if !wasPaused && self.isUserTrackingEnabled {
                self.appendPathFinishPoint()
            }
            self.isPathTrackingActive = false
            self.isPathTrackingPaused = false
            let now = Date().timeIntervalSince1970
            if wasPaused {
                self.pathPausedTotal += now - self.pathPauseStart
            }
            // Moving time: wall-clock time minus every pause.
            let duration = max(0, now - self.pathTrackingStartTime - self.pathPausedTotal)

            // Freeze current segment annotation into the permanent list
            if let ann = self.currentSegmentAnnotation {
                self.pathAnnotations.append(ann)
                self.currentSegmentAnnotation = nil
            }

            // Finish current segment if it has points
            if !self.currentSegment.isEmpty {
                self.pathSegments.append(self.currentSegment)
                self.currentSegment.removeAll()
            }

            // Measured inside each segment so the jump across a pause adds nothing.
            var totalDistance: Double = 0
            for segment in self.pathSegments {
                for (previous, current) in zip(segment, segment.dropFirst()) {
                    let from = CLLocation(latitude: previous.latitude, longitude: previous.longitude)
                    let to = CLLocation(latitude: current.latitude, longitude: current.longitude)
                    totalDistance += from.distance(from: to)
                }
            }

            let pointsArray: [[String: Double]] = self.pathPoints.map { ["lat": $0.latitude, "lon": $0.longitude] }

            // Build segment boundaries
            var segmentsArray: [[String: Int]] = []
            var startIndex = 0
            for segment in self.pathSegments {
                segmentsArray.append([
                    "startIndex": startIndex,
                    "endIndex": startIndex + segment.count - 1
                ])
                startIndex += segment.count
            }

            self.sendSuccess([
                "points": pointsArray,
                "distance": (totalDistance * 100).rounded() / 100,
                "duration": (duration * 1000).rounded(),
                "segments": segmentsArray,
                "segmentCount": self.pathSegments.count
            ], command)
        }
    }

    @objc(pausePathTracking:)
    func pausePathTracking(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.isPathTrackingActive else {
                self.sendError("MAPBOX_TRACKING_NOT_ACTIVE", command)
                return
            }

            guard !self.isPathTrackingPaused else {
                self.sendError("MAPBOX_TRACKING_ALREADY_PAUSED", command)
                return
            }

            if self.isUserTrackingEnabled {
                self.appendPathFinishPoint()
            }
            self.isPathTrackingPaused = true
            self.pathPauseStart = Date().timeIntervalSince1970

            // Freeze current segment annotation into the permanent list
            if let ann = self.currentSegmentAnnotation {
                self.pathAnnotations.append(ann)
                self.currentSegmentAnnotation = nil
            }

            // Finish current segment
            if !self.currentSegment.isEmpty {
                self.pathSegments.append(self.currentSegment)
                self.currentSegment.removeAll()
            }

            self.sendSuccess([
                "status": "paused",
                "segmentCount": self.pathSegments.count
            ], command)
        }
    }

    @objc(continuePathTracking:)
    func continuePathTracking(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.isPathTrackingActive else {
                self.sendError("MAPBOX_TRACKING_NOT_ACTIVE", command)
                return
            }

            guard self.isPathTrackingPaused else {
                self.sendError("MAPBOX_TRACKING_NOT_PAUSED", command)
                return
            }

            self.isPathTrackingPaused = false
            self.pathPausedTotal += Date().timeIntervalSince1970 - self.pathPauseStart
            self.pathPauseStart = 0
            self.currentSegment.removeAll()
            if self.isUserTrackingEnabled {
                self.seedPathSegment()
            }

            self.sendSuccess([
                "status": "continued",
                "segmentCount": self.pathSegments.count + 1
            ], command)
        }
    }

    @objc(loadPath:)
    func loadPath(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            if self.isPathTrackingActive {
                self.sendError("MAPBOX_TRACKING_IN_PROGRESS", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            guard let pointsArray = options["points"] as? [[String: Any]], pointsArray.count >= 2, pointsArray.count <= MapboxSecurity.maxPoints else {
                self.sendError("MAPBOX_INVALID_PATH_POINT_COUNT", command)
                return
            }

            let lineColorHex = options["lineColor"] as? String ?? "#FF0000"
            let lineWidth = self.lineWidthOption(options["lineWidth"])
            let lineOpacity = self.lineOpacityOption(options["lineOpacity"])
            var gradientColors: [UInt32]?
            if let rawGradient = options["gradientColors"], !(rawGradient is NSNull) {
                guard let values = rawGradient as? [Any],
                      (2...TrackGradient.maxColors).contains(values.count) else {
                    self.sendError("MAPBOX_INVALID_GRADIENT", command)
                    return
                }
                let parsed = values.compactMap { self.argbColor($0) }
                guard parsed.count == values.count else {
                    self.sendError("MAPBOX_INVALID_GRADIENT", command)
                    return
                }
                gradientColors = parsed
            }

            // Keep each valid point's original index so segment ranges still line up
            // when invalid points are skipped.
            var validPoints: [CLLocationCoordinate2D] = []
            var validIndexes: [Int] = []
            for (index, pointDict) in pointsArray.enumerated() {
                let lat = self.doubleOption(pointDict["lat"] ?? pointDict["latitude"], defaultValue: Double.nan)
                let lon = self.doubleOption(pointDict["lon"] ?? pointDict["lng"] ?? pointDict["longitude"], defaultValue: Double.nan)
                guard lat.isFinite, lon.isFinite, self.isValidLatitude(lat), self.isValidLongitude(lon) else { continue }
                validPoints.append(CLLocationCoordinate2D(latitude: lat, longitude: lon))
                validIndexes.append(index)
            }

            guard validPoints.count >= 2 else {
                self.sendError("MAPBOX_PATH_TOO_FEW_VALID_POINTS", command)
                return
            }

            // Optional segments keep the pause gaps; without them the path is one line.
            var nextSegments: [[CLLocationCoordinate2D]] = []
            if let segmentObjects = options["segments"] as? [[String: Any]] {
                for segmentObject in segmentObjects.prefix(1000) {
                    guard let startIndex = (segmentObject["startIndex"] as? NSNumber)?.intValue,
                          let endIndex = (segmentObject["endIndex"] as? NSNumber)?.intValue,
                          startIndex >= 0, endIndex >= startIndex else { continue }
                    var part: [CLLocationCoordinate2D] = []
                    for (position, original) in validIndexes.enumerated()
                    where original >= startIndex && original <= endIndex {
                        part.append(validPoints[position])
                    }
                    if !part.isEmpty {
                        nextSegments.append(part)
                    }
                }
            }
            if nextSegments.isEmpty {
                nextSegments.append(validPoints)
            }

            guard self.ensureLineAnnotationManager() else {
                self.sendError("MAPBOX_PATH_LAYER_UNAVAILABLE", command)
                return
            }

            self.pathGradientColors = gradientColors
            self.pathLineColor = lineColorHex
            self.pathLineWidth = lineWidth
            self.pathLineOpacity = lineOpacity
            self.isPathVisible = true
            self.pathPoints = validPoints
            self.pathSegments = nextSegments
            // A loaded path replaces any live segment.
            self.currentSegment.removeAll()

            // Clear any existing path annotations
            self.lineAnnotationManager?.annotations.removeAll()
            self.pathAnnotations.removeAll()
            self.currentSegmentAnnotation = nil

            self.drawSegmentAnnotations()

            self.sendSuccess([
                "status": "loaded",
                "pointCount": self.pathPoints.count,
                "segmentCount": self.pathSegments.count
            ], command)
        }
    }

    @objc(clearPaths:)
    func clearPaths(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            self.lineAnnotationManager?.annotations.removeAll()
            self.pathAnnotations.removeAll()
            self.currentSegmentAnnotation = nil
            self.pathPoints.removeAll()
            // Segment indices returned by stopPathTracking must match the points.
            self.pathSegments.removeAll()
            self.currentSegment.removeAll()
            self.sendSuccess(command)
        }
    }

    @objc(setPathVisibility:)
    func setPathVisibility(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            let visible = self.boolOption(options["visible"], defaultValue: true)
            let wasVisible = self.isPathVisible

            self.isPathVisible = visible

            if !visible {
                // Hide: remove all annotations from map
                self.lineAnnotationManager?.annotations.removeAll()
                self.pathAnnotations.removeAll()
                self.currentSegmentAnnotation = nil
            } else {
                // Show: bring back the finished segments (only if they were hidden, so a
                // repeated call does not stack duplicates), then the live segment.
                if !wasVisible {
                    self.drawSegmentAnnotations()
                }
                self.updatePathAnnotation()
            }

            self.sendSuccess(command)
        }
    }

    @objc(downloadOfflineRegion:)
    func downloadOfflineRegion(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        sendOfflineProgress(phase: "started", completed: 0, required: 100)
        runForSession {
            self.sendOfflineProgress(phase: "native-entered", completed: 0, required: 100)

            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }

            // Optional area (bounds or GeoJSON polygon) instead of centre + radius.
            let area: Polygon?
            do {
                area = try self.offlineAreaPolygon(options)
            } catch let error as OfflineAreaError {
                self.sendError(error.message, command)
                return
            } catch {
                self.sendError("MAPBOX_INVALID_OFFLINE_AREA", command)
                return
            }

            var latitude = self.doubleOption(options["latitude"], defaultValue: 0)
            var longitude = self.doubleOption(options["longitude"], defaultValue: 0)
            if let area = area {
                let box = self.polygonBounds(area)
                latitude = (box.south + box.north) / 2
                longitude = (box.west + box.east) / 2
            }

            guard self.isValidLatitude(latitude), self.isValidLongitude(longitude) else {
                self.sendError("MAPBOX_INVALID_COORDINATES", command)
                return
            }

            let radiusKm = area != nil ? 0 : self.doubleOption(options["radiusKm"], defaultValue: 10)
            guard let minZoom = MapboxSecurity.zoom(self.doubleOption(options["minZoom"], defaultValue: 10)),
                  let maxZoom = MapboxSecurity.zoom(self.doubleOption(options["maxZoom"], defaultValue: 16)), minZoom <= maxZoom else {
                self.sendError("MAPBOX_INVALID_OFFLINE_ZOOM", command); return
            }
            let styleUrl = options["styleUrl"] as? String ?? StyleURI.streets.rawValue
            guard self.styleAllowed(styleUrl) else {
                self.sendError("MAPBOX_STYLE_URL_NOT_ALLOWED", command)
                return
            }
            let defaultRegionId = area != nil
                ? "offline-area-\(Int(Date().timeIntervalSince1970 * 1000))"
                : "offline-\(Int(latitude * 100000))-\(Int(longitude * 100000))"
            let regionId = options["regionId"] as? String ?? defaultRegionId

            guard let styleURI = StyleURI(rawValue: styleUrl) else {
                self.sendError("MAPBOX_STYLE_URL_INVALID", command)
                return
            }

            self.startOfflineDownload(
                regionId: regionId,
                latitude: latitude,
                longitude: longitude,
                radiusKm: radiusKm,
                minZoom: minZoom,
                maxZoom: maxZoom,
                styleURI: styleURI,
                geometry: area?.geometry,
                wifiOnly: self.boolOption(options["wifiOnly"], defaultValue: false),
                command: command
            )
        }
    }

    @objc(downloadOfflineRegionForRect:)
    func downloadOfflineRegionForRect(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        sendOfflineProgress(phase: "started", completed: 0, required: 100, force: true)
        runForSession {
            self.sendOfflineProgress(phase: "native-entered", completed: 0, required: 100, force: true)

            guard let mapView = self.mapView else {
                self.sendOfflineFailure(
                    stage: "validation",
                    message: "MAPBOX_MAP_NOT_INITIALIZED",
                    command: command,
                    reportProgress: true
                )
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else {
                self.sendOfflineProgress(
                    phase: "failed",
                    completed: 0,
                    required: 0,
                    stage: "validation",
                    message: "MAPBOX_INVALID_OFFLINE_RECT",
                    force: true
                )
                return
            }
            let nativeX = self.doubleOption(options["x"], defaultValue: 0)
            let nativeY = self.doubleOption(options["y"], defaultValue: 0)
            let nativeWidth = self.doubleOption(options["width"], defaultValue: 1)
            let nativeHeight = self.doubleOption(options["height"], defaultValue: 1)
            guard [nativeX, nativeY, nativeWidth, nativeHeight].allSatisfy({
                $0.isFinite && abs($0) <= 1000000
            }), nativeWidth > 0, nativeHeight > 0 else {
                self.sendOfflineFailure(
                    stage: "validation",
                    message: "MAPBOX_INVALID_OFFLINE_RECT",
                    command: command,
                    reportProgress: true
                )
                return
            }
            let scale = Double(UIScreen.main.scale)
            let x = nativeX / scale
            let y = nativeY / scale
            let width = nativeWidth / scale
            let height = nativeHeight / scale
            guard let minZoom = MapboxSecurity.zoom(self.doubleOption(options["minZoom"], defaultValue: 10)),
                  let maxZoom = MapboxSecurity.zoom(self.doubleOption(options["maxZoom"], defaultValue: 16)), minZoom <= maxZoom else {
                self.sendOfflineFailure(
                    stage: "validation",
                    message: "MAPBOX_INVALID_OFFLINE_ZOOM",
                    command: command,
                    reportProgress: true
                )
                return
            }
            let styleUrl = options["styleUrl"] as? String ?? StyleURI.streets.rawValue
            guard self.styleAllowed(styleUrl) else {
                self.sendOfflineFailure(
                    stage: "validation",
                    message: "MAPBOX_STYLE_URL_NOT_ALLOWED",
                    command: command,
                    reportProgress: true
                )
                return
            }
            let regionId = options["regionId"] as? String ?? "offline-rect-\(Int(Date().timeIntervalSince1970 * 1000))"

            guard let styleURI = StyleURI(rawValue: styleUrl) else {
                self.sendOfflineFailure(
                    stage: "validation",
                    message: "MAPBOX_STYLE_URL_INVALID",
                    command: command,
                    reportProgress: true
                )
                return
            }

            let topLeft = mapView.mapboxMap.coordinate(for: CGPoint(x: x, y: y))
            let topRight = mapView.mapboxMap.coordinate(for: CGPoint(x: x + width, y: y))
            let bottomRight = mapView.mapboxMap.coordinate(for: CGPoint(x: x + width, y: y + height))
            let bottomLeft = mapView.mapboxMap.coordinate(for: CGPoint(x: x, y: y + height))
            let center = mapView.mapboxMap.coordinate(for: CGPoint(x: x + width / 2, y: y + height / 2))

            let polygon = Polygon([[
                topLeft,
                topRight,
                bottomRight,
                bottomLeft,
                topLeft
            ]])
            self.sendOfflineProgress(
                phase: "rect-validated",
                completed: 1,
                required: 1,
                stage: "rectangle",
                force: true
            )

            self.startOfflineDownload(
                regionId: regionId,
                latitude: center.latitude,
                longitude: center.longitude,
                radiusKm: 0,
                minZoom: minZoom,
                maxZoom: maxZoom,
                styleURI: styleURI,
                geometry: polygon.geometry,
                wifiOnly: self.boolOption(options["wifiOnly"], defaultValue: false),
                command: command,
                detailedProgress: true
            )
        }
    }

    private func startOfflineDownload(
        regionId: String,
        latitude: Double,
        longitude: Double,
        radiusKm: Double,
        minZoom: UInt8,
        maxZoom: UInt8,
        styleURI: StyleURI,
        geometry: Geometry?,
        wifiOnly: Bool,
        command: CDVInvokedUrlCommand,
        detailedProgress: Bool = false
    ) {
        guard !isOfflineDownloading else {
            sendOfflineFailure(
                stage: "validation",
                message: "MAPBOX_DOWNLOAD_IN_PROGRESS",
                command: command,
                reportProgress: detailedProgress
            )
            return
        }
        guard radiusKm.isFinite, radiusKm >= 0, radiusKm <= maxOfflineRadiusKm,
              !regionId.isEmpty, regionId.utf8.count <= 256 else {
            sendOfflineFailure(
                stage: "validation",
                message: "MAPBOX_INVALID_OFFLINE_REQUEST",
                command: command,
                reportProgress: detailedProgress
            )
            return
        }
        let downloadGeneration = sessionGeneration
        // A cancelled download's late Mapbox callbacks are ignored by token.
        offlineDownloadToken &+= 1
        let downloadToken = offlineDownloadToken
        activeDownloadCommand = command
        let center = CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
        let polygon = Polygon(center: center, radius: radiusKm * 1000, vertices: 64)
        let regionGeometry = geometry ?? polygon.geometry
        guard case .polygon(let regionPolygon) = regionGeometry else {
            sendOfflineFailure(
                stage: "validation",
                message: "MAPBOX_INVALID_OFFLINE_AREA",
                command: command,
                reportProgress: detailedProgress
            )
            return
        }
        let coordinates = regionPolygon.coordinates.flatMap { $0 }
        guard let south = coordinates.map({ $0.latitude }).min(),
              let north = coordinates.map({ $0.latitude }).max(),
              let west = coordinates.map({ $0.longitude }).min(),
              let east = coordinates.map({ $0.longitude }).max(),
              MapboxSecurity.offlineBounds(south: south, west: west, north: north, east: east, zoom: Double(maxZoom)) else {
            sendOfflineFailure(
                stage: "validation",
                message: "MAPBOX_REGION_TOO_LARGE",
                command: command,
                reportProgress: detailedProgress
            )
            return
        }
        let boundedRadiusKm = max(0, min(radiusKm, maxOfflineRadiusKm))
        let boundedMinZoom = max(minOfflineZoom, min(minZoom, maxOfflineZoom))
        let boundedMaxZoom = max(boundedMinZoom, min(maxZoom, maxOfflineZoom))
        isOfflineDownloading = true
        // Cap the number of stored regions so offline storage cannot grow without limit.
        // Enforce the limit using readable stores; a partial listing is logged and checked best-effort.
        let stores: [OfflineStoreEntry]
        do {
            stores = try offlineRegionStores()
        } catch {
            isOfflineDownloading = false
            sendOfflineFailure(
                stage: "region-scan",
                message: sanitizeError(contextMessage: "MAPBOX_REGION_READ_FAILED", error: error),
                command: command,
                reportProgress: detailedProgress
            )
            return
        }
        if detailedProgress {
            sendOfflineProgress(
                phase: "region-scan-start",
                completed: 0,
                required: UInt64(stores.count),
                stage: "region-scan",
                force: true
            )
        }
        var regionScanTimeout: DispatchWorkItem?
        if detailedProgress {
            let timeout = DispatchWorkItem { [weak self] in
                guard let self = self,
                      self.sessionGeneration == downloadGeneration,
                      self.offlineDownloadToken == downloadToken,
                      self.isOfflineDownloading else { return }
                self.offlineDownloadToken &+= 1
                self.isOfflineDownloading = false
                self.sendOfflineFailure(
                    stage: "region-scan",
                    message: "MAPBOX_REGION_SCAN_TIMEOUT",
                    command: command,
                    reportProgress: true
                )
            }
            regionScanTimeout = timeout
            DispatchQueue.main.asyncAfter(deadline: .now() + 60, execute: timeout)
        }
        let storeProgress: ((Int, Int, Bool, String?) -> Void)?
        if detailedProgress {
            storeProgress = { index, total, finished, error in
                self.runForDownload(downloadGeneration, downloadToken) {
                    self.sendOfflineProgress(
                        phase: "region-scan",
                        completed: UInt64(finished ? index : index - 1),
                        required: UInt64(total),
                        stage: finished ? (error == nil ? "store-complete" : "store-error") : "store-start",
                        message: error == nil ? nil : "MAPBOX_REGION_READ_FAILED",
                        force: true
                    )
                }
            }
        } else {
            storeProgress = nil
        }
        loadOfflineRegions(stores, onStoreProgress: storeProgress) { stored, error in
            self.runForDownload(downloadGeneration, downloadToken) {
                regionScanTimeout?.cancel()
                guard let stored = stored else {
                    self.isOfflineDownloading = false
                    self.sendOfflineFailure(
                        stage: "region-scan",
                        message: self.sanitizeError(code: "MAPBOX_REGION_READ_FAILED", detail: error),
                        command: command,
                        reportProgress: detailedProgress
                    )
                    return
                }
                if let error = error {
                    NSLog("MapboxPlugin: Offline-region limit check is partial; continuing with readable stores: \(error)")
                }
                if detailedProgress {
                    self.sendOfflineProgress(
                        phase: "region-scan-complete",
                        completed: UInt64(stores.count),
                        required: UInt64(stores.count),
                        stage: "region-scan",
                        message: error == nil ? nil : "MAPBOX_REGION_READ_FAILED",
                        force: true
                    )
                }
                if stored.count >= self.maxOfflineRegions && stored[regionId] == nil {
                    self.isOfflineDownloading = false
                    self.sendOfflineFailure(
                        stage: "region-scan",
                        message: "MAPBOX_REGION_LIMIT_REACHED",
                        command: command,
                        reportProgress: detailedProgress
                    )
                    return
                }
                self.beginOfflineDownload(
                    downloadGeneration: downloadGeneration,
                    downloadToken: downloadToken,
                    regionId: regionId,
                    latitude: latitude,
                    longitude: longitude,
                    boundedRadiusKm: boundedRadiusKm,
                    boundedMinZoom: boundedMinZoom,
                    boundedMaxZoom: boundedMaxZoom,
                    styleURI: styleURI,
                    // Final area (circle already built) so the result reports exactly what was downloaded.
                    geometry: regionGeometry,
                    wifiOnly: wifiOnly,
                    command: command,
                    detailedProgress: detailedProgress
                )
            }
        }
    }

    private func beginOfflineDownload(
        downloadGeneration: UInt64,
        downloadToken: UInt64,
        regionId: String,
        latitude: Double,
        longitude: Double,
        boundedRadiusKm: Double,
        boundedMinZoom: UInt8,
        boundedMaxZoom: UInt8,
        styleURI: StyleURI,
        geometry: Geometry?,
        wifiOnly: Bool,
        command: CDVInvokedUrlCommand,
        detailedProgress: Bool
    ) {
        cancelCurrentDownload()
        let options = command.argument(at: 0) as? [String: Any] ?? [:]
        downloadStyles = [styleURI]
        if let urls = options["styleUrls"] as? [String] {
            guard urls.count == 3, Set(urls).count == 3, urls.contains(styleURI.rawValue),
                  urls.allSatisfy({ self.styleAllowed($0) && StyleURI(rawValue: $0) != nil }) else {
                isOfflineDownloading = false
                sendError("MAPBOX_INVALID_OFFLINE_STYLES", command)
                return
            }
            downloadStyles = urls.compactMap { StyleURI(rawValue: $0) }
        }
        let regionStore: TileStore
        let offlineManager: OfflineManager
        do {
            try setOfflineRegionComplete(regionId, complete: false)
            regionStore = try offlineRegionTileStore(regionId)
            let dataPath = try offlineRegionDataPath(regionId)
            let previousTileStore = MapboxMapsOptions.tileStore
            let previousDataPath = MapboxMapsOptions.dataPath
            MapboxMapsOptions.tileStore = regionStore
            MapboxMapsOptions.dataPath = dataPath
            offlineManager = OfflineManager()
            MapboxMapsOptions.tileStore = previousTileStore
            MapboxMapsOptions.dataPath = previousDataPath
            activeOfflineDownloadStore = regionStore
            activeOfflineManager = offlineManager
        } catch {
            isOfflineDownloading = false
            sendOfflineFailure(
                stage: "storage",
                message: sanitizeError(contextMessage: "MAPBOX_OFFLINE_STORAGE_FAILED", error: error),
                command: command,
                reportProgress: detailedProgress
            )
            return
        }
        if detailedProgress {
            sendOfflineProgress(
                phase: "storage-prepared",
                completed: 1,
                required: 1,
                stage: "storage",
                force: true
            )
        }

        guard let stylePackOptions = StylePackLoadOptions(
            glyphsRasterizationMode: .ideographsRasterizedLocally,
            metadata: ["regionId": regionId],
            acceptExpired: false
        ) else {
            isOfflineDownloading = false
            sendOfflineFailure(
                stage: "style",
                message: "MAPBOX_STYLE_PACK_DOWNLOAD_FAILED",
                command: command,
                reportProgress: detailedProgress
            )
            return
        }

        func startTiles() {
            self.sendOfflineProgress(
                phase: "tiles-start",
                completed: 0,
                required: 100,
                force: true
            )
            self.downloadOfflineTiles(
                offlineManager: offlineManager,
                downloadGeneration: downloadGeneration,
                downloadToken: downloadToken,
                regionId: regionId,
                latitude: latitude,
                longitude: longitude,
                radiusKm: boundedRadiusKm,
                minZoom: boundedMinZoom,
                maxZoom: boundedMaxZoom,
                styleURI: styleURI,
                geometry: geometry,
                wifiOnly: wifiOnly,
                regionStore: regionStore,
                command: command,
                detailedProgress: detailedProgress
            )
        }

        func loadNextStyle(_ styles: [StyleURI], _ index: Int) {
            guard index < styles.count else { startTiles(); return }
            self.sendOfflineProgress(phase: "style", completed: 0, required: 1, force: true,
                styleIndex: index + 1, styleCount: styles.count, styleUrl: styles[index].rawValue)
            self.activeStylePackDownload = offlineManager.loadStylePack(
                for: styles[index],
                loadOptions: stylePackOptions
            ) { progress in
                self.runForDownload(downloadGeneration, downloadToken) {
                    self.sendOfflineProgress(
                        phase: "style",
                        completed: UInt64(progress.completedResourceCount),
                        required: UInt64(progress.requiredResourceCount),
                        completedBytes: Int64(progress.completedResourceSize),
                        styleIndex: index + 1, styleCount: styles.count, styleUrl: styles[index].rawValue
                    )
                }
            } completion: { result in
                self.runForDownload(downloadGeneration, downloadToken) {
                    switch result {
                    case .success:
                        if index + 1 < styles.count {
                            loadNextStyle(styles, index + 1)
                            return
                        }
                        if detailedProgress {
                            self.sendOfflineProgress(
                                phase: "style-complete",
                                completed: 1,
                                required: 1,
                                stage: "style",
                                force: true
                            )
                        }
                        startTiles()
                    case .failure(let error):
                        self.isOfflineDownloading = false
                        self.sendOfflineFailure(
                            stage: "style",
                            message: self.sanitizeError(contextMessage: "MAPBOX_STYLE_PACK_DOWNLOAD_FAILED", error: error),
                            command: command,
                            reportProgress: detailedProgress
                        )
                    }
                }
            }
        }
        offlineManager.allStylePacks { result in
            self.runForDownload(downloadGeneration, downloadToken) {
                var missing = self.downloadStyles
                if case .success(let packs) = result {
                    for pack in packs where pack.requiredResourceCount > 0 &&
                        pack.completedResourceCount >= pack.requiredResourceCount &&
                        (pack.expires ?? .distantFuture) > Date() {
                        missing.removeAll { $0.rawValue == pack.styleURI }
                    }
                }
                loadNextStyle(missing, 0)
            }
        }
    }

    private func downloadOfflineTiles(
        offlineManager: OfflineManager,
        downloadGeneration: UInt64,
        downloadToken: UInt64,
        regionId: String,
        latitude: Double,
        longitude: Double,
        radiusKm: Double,
        minZoom: UInt8,
        maxZoom: UInt8,
        styleURI: StyleURI,
        geometry: Geometry? = nil,
        wifiOnly: Bool = false,
        regionStore: TileStore,
        command: CDVInvokedUrlCommand,
        detailedProgress: Bool
    ) {
        guard downloadGeneration == sessionGeneration, downloadToken == offlineDownloadToken else { return }
        let descriptors = downloadStyles.map { uri in
            offlineManager.createTilesetDescriptor(for: TilesetDescriptorOptions(
                styleURI: uri, zoomRange: minZoom...maxZoom, tilesets: nil
            ))
        }
        let center = CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
        let polygon = Polygon(center: center, radius: radiusKm * 1000.0, vertices: 64)
        let area = geometry ?? polygon.geometry

        guard let loadOptions = TileRegionLoadOptions(
            geometry: area,
            descriptors: descriptors,
            // Style and zooms are saved so showOfflineRegion can reopen the region by id.
            metadata: [
                "regionId": regionId,
                "styleUrl": styleURI.rawValue,
                "minZoom": Int(minZoom),
                "maxZoom": Int(maxZoom)
            ],
            acceptExpired: false,
            // wifiOnly: never use mobile data (or other metered networks) for tiles.
            networkRestriction: wifiOnly ? .disallowExpensive : .none
        ) else {
            isOfflineDownloading = false
            sendOfflineFailure(
                stage: "tiles",
                message: "MAPBOX_TILE_DOWNLOAD_FAILED",
                command: command,
                reportProgress: detailedProgress
            )
            return
        }

        activeTileRegionDownload = regionStore.loadTileRegion(
            forId: regionId,
            loadOptions: loadOptions
        ) { progress in
            self.runForDownload(downloadGeneration, downloadToken) {
                self.sendOfflineProgress(
                    phase: "tiles",
                    completed: UInt64(progress.completedResourceCount),
                    required: UInt64(progress.requiredResourceCount),
                    completedBytes: Int64(progress.completedResourceSize)
                )
            }
        } completion: { result in
            self.runForDownload(downloadGeneration, downloadToken) {
                self.isOfflineDownloading = false
                self.activeOfflineManager = nil
                self.activeTileRegionDownload = nil
                switch result {
                case .success(let region):
                    do {
                        try self.setOfflineRegionComplete(regionId, complete: true)
                        if detailedProgress {
                            self.sendOfflineProgress(
                                phase: "tiles-complete",
                                completed: 1,
                                required: 1,
                                stage: "tiles",
                                force: true
                            )
                            self.sendOfflineProgress(
                                phase: "completed",
                                completed: 1,
                                required: 1,
                                stage: "complete",
                                force: true
                            )
                        }
                        self.sendSuccess(self.offlineDownloadResult(
                            regionId: regionId,
                            latitude: latitude,
                            longitude: longitude,
                            radiusKm: radiusKm,
                            minZoom: minZoom,
                            maxZoom: maxZoom,
                            styleURI: styleURI,
                            area: area,
                            sizeBytes: region.completedResourceSize
                        ), command)
                    } catch {
                        self.sendOfflineFailure(
                            stage: "complete",
                            message: self.sanitizeError(contextMessage: "MAPBOX_REGION_STATE_SAVE_FAILED", error: error),
                            command: command,
                            reportProgress: detailedProgress
                        )
                    }
                case .failure(let error):
                    self.sendOfflineFailure(
                        stage: "tiles",
                        message: self.sanitizeError(contextMessage: "MAPBOX_TILE_DOWNLOAD_FAILED", error: error),
                        command: command,
                        reportProgress: detailedProgress
                    )
                }
            }
        }
    }

    // Like runForGeneration, but also dropped once the download was cancelled or replaced.
    private func runForDownload(_ generation: UInt64, _ downloadToken: UInt64, _ work: @escaping () -> Void) {
        DispatchQueue.main.async { [weak self] in
            guard let self = self, self.sessionGeneration == generation,
                  self.offlineDownloadToken == downloadToken else { return }
            work()
        }
    }

    // Default when the app has no measured value; real sizes vary a lot by style and area.
    private let defaultBytesPerTile: Double = 50 * 1024
    private let maxBytesPerTile: Double = 10 * 1024 * 1024

    /// Approximate download size for the same options as downloadOfflineRegion
    /// (centre + radiusKm, bounds or polygon). Counts tiles over the area's bounding box,
    /// so circles and polygons are over-estimated.
    @objc(estimateOfflineRegionSize:)
    func estimateOfflineRegionSize(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            let area: Polygon
            do {
                if let given = try self.offlineAreaPolygon(options) {
                    area = given
                } else {
                    let latitude = self.doubleOption(options["latitude"], defaultValue: 0)
                    let longitude = self.doubleOption(options["longitude"], defaultValue: 0)
                    let radiusKm = self.doubleOption(options["radiusKm"], defaultValue: 10)
                    guard self.isValidLatitude(latitude), self.isValidLongitude(longitude) else {
                        self.sendError("MAPBOX_INVALID_COORDINATES", command)
                        return
                    }
                    guard radiusKm.isFinite, radiusKm >= 0, radiusKm <= self.maxOfflineRadiusKm else {
                        self.sendError("MAPBOX_INVALID_OFFLINE_RADIUS", command)
                        return
                    }
                    area = Polygon(
                        center: CLLocationCoordinate2D(latitude: latitude, longitude: longitude),
                        radius: radiusKm * 1000.0,
                        vertices: 64
                    )
                }
            } catch let error as OfflineAreaError {
                self.sendError(error.message, command)
                return
            } catch {
                self.sendError("MAPBOX_INVALID_OFFLINE_AREA", command)
                return
            }
            self.sendOfflineEstimate(area: area, options: options, command: command)
        }
    }

    /// Same as estimateOfflineRegionSize for the on-screen rectangle used by
    /// downloadOfflineRegionForRect (native pixels, like the download).
    @objc(estimateOfflineRegionSizeForRect:)
    func estimateOfflineRegionSizeForRect(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }
            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            let nativeX = self.doubleOption(options["x"], defaultValue: 0)
            let nativeY = self.doubleOption(options["y"], defaultValue: 0)
            let nativeWidth = self.doubleOption(options["width"], defaultValue: 1)
            let nativeHeight = self.doubleOption(options["height"], defaultValue: 1)
            guard [nativeX, nativeY, nativeWidth, nativeHeight].allSatisfy({
                $0.isFinite && abs($0) <= 1000000
            }), nativeWidth > 0, nativeHeight > 0 else {
                self.sendError("MAPBOX_INVALID_OFFLINE_RECT", command); return
            }
            let scale = Double(UIScreen.main.scale)
            let x = nativeX / scale
            let y = nativeY / scale
            let width = nativeWidth / scale
            let height = nativeHeight / scale
            let topLeft = mapView.mapboxMap.coordinate(for: CGPoint(x: x, y: y))
            let topRight = mapView.mapboxMap.coordinate(for: CGPoint(x: x + width, y: y))
            let bottomRight = mapView.mapboxMap.coordinate(for: CGPoint(x: x + width, y: y + height))
            let bottomLeft = mapView.mapboxMap.coordinate(for: CGPoint(x: x, y: y + height))
            let area = Polygon([[topLeft, topRight, bottomRight, bottomLeft, topLeft]])
            let center = mapView.mapboxMap.coordinate(for: CGPoint(x: x + width / 2, y: y + height / 2))
            self.sendOfflineEstimate(area: area, options: options, command: command, center: center)
        }
    }

    private func sendOfflineEstimate(area: Polygon, options: [String: Any], command: CDVInvokedUrlCommand,
                                     center: CLLocationCoordinate2D? = nil) {
        guard let minZoom = MapboxSecurity.zoom(doubleOption(options["minZoom"], defaultValue: 10)),
              let maxZoom = MapboxSecurity.zoom(doubleOption(options["maxZoom"], defaultValue: 16)), minZoom <= maxZoom else {
            sendError("MAPBOX_INVALID_OFFLINE_ZOOM", command); return
        }
        let bytesPerTile = doubleOption(options["bytesPerTile"], defaultValue: defaultBytesPerTile)
        guard bytesPerTile > 0, bytesPerTile <= maxBytesPerTile else {
            sendError("MAPBOX_INVALID_BYTES_PER_TILE", command); return
        }
        let box = polygonBounds(area)
        let tileCount = MapboxSecurity.estimatedTileCount(
            south: box.south, west: box.west, north: box.north, east: box.east,
            minZoom: Int(minZoom), maxZoom: Int(maxZoom)
        )
        let estimatedBytes = Int64((Double(tileCount) * bytesPerTile).rounded())
        var response: [String: Any] = [
            "tileCount": NSNumber(value: tileCount),
            "bytesPerTile": bytesPerTile,
            "estimatedBytes": NSNumber(value: estimatedBytes),
            "estimatedMB": (Double(estimatedBytes) / 1048576.0 * 10).rounded() / 10,
            "minZoom": Int(minZoom),
            "maxZoom": Int(maxZoom),
            "bounds": [
                "south": box.south,
                "west": box.west,
                "north": box.north,
                "east": box.east
            ],
            // false when the same request would be rejected by the download limits.
            "withinLimits": MapboxSecurity.offlineBounds(
                south: box.south, west: box.west, north: box.north, east: box.east, zoom: Double(maxZoom)
            )
        ]
        if let center = center {
            response["center"] = ["latitude": center.latitude, "longitude": center.longitude]
            response["polygon"] = ["type": "Polygon", "coordinates": area.coordinates.map { ring in
                ring.map { [$0.longitude, $0.latitude] }
            }] as [String: Any]
        }
        sendSuccess(response, command)
    }

    @objc(getAvailableStorage:)
    func getAvailableStorage(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        do {
            let values = try URL(fileURLWithPath: NSHomeDirectory()).resourceValues(forKeys: [
                .volumeAvailableCapacityForImportantUsageKey,
                .volumeTotalCapacityKey
            ])
            let available = values.volumeAvailableCapacityForImportantUsage ?? 0
            sendSuccess([
                "availableBytes": NSNumber(value: available),
                "totalBytes": NSNumber(value: values.volumeTotalCapacity ?? 0),
                "availableGB": (Double(available) / 1073741824.0 * 100).rounded() / 100
            ], command)
        } catch {
            sendError(sanitizeError(contextMessage: "MAPBOX_STORAGE_READ_FAILED", error: error), command)
        }
    }

    @objc(cancelOfflineDownload:)
    func cancelOfflineDownload(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            self.offlineIcons.cancelAll()
            let wasDownloading = self.isOfflineDownloading
            if wasDownloading {
                self.offlineDownloadToken &+= 1
                self.cancelCurrentDownload()
                self.isOfflineDownloading = false
                if let pending = self.activeDownloadCommand {
                    // JS turns this message into a MAPBOX_OPERATION_CANCELLED error.
                    self.sendError("MAPBOX_DOWNLOAD_CANCELLED", pending)
                }
            }
            self.activeDownloadCommand = nil
            self.sendSuccess(["cancelled": wasDownloading], command)
        }
    }

    @objc(getOfflineRegionIds:)
    func getOfflineRegionIds(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        let stores: [OfflineStoreEntry]
        do {
            stores = try offlineRegionStores()
        } catch {
            sendError(sanitizeError(contextMessage: "MAPBOX_REGION_READ_FAILED", error: error), command)
            return
        }
        loadOfflineRegions(stores) { regions, error in
            DispatchQueue.main.async {
                if let regions = regions, error == nil {
                    let entries = Array(regions.values)
                    self.sendSuccess([
                        "regionIds": entries.map { $0.region.id },
                        "regions": entries.map { entry -> [String: Any] in
                            let region = entry.region
                            return [
                                "regionId": region.id,
                                "sizeBytes": NSNumber(value: region.completedResourceSize),
                                "isolated": entry.isolated,
                                "markedComplete": self.isOfflineRegionMarkedComplete(region.id),
                                "styleUrls": self.sharedStyleURLs(region.id),
                                // false for a download that stopped part-way.
                                "complete": region.requiredResourceCount > 0
                                    && region.completedResourceCount >= region.requiredResourceCount
                            ]
                        }
                    ], command)
                } else {
                    self.sendError(self.sanitizeError(code: "MAPBOX_REGION_READ_FAILED", detail: error), command)
                }
            }
        }
    }

    struct OfflineAreaError: Error {
        let message: String
    }

    /// Download area from `bounds` ({south, west, north, east}) or a GeoJSON `polygon`.
    /// Returns nil when neither is given; throws a user-facing message when invalid.
    private func offlineAreaPolygon(_ options: [String: Any]) throws -> Polygon? {
        let boundsValue: Any? = options["bounds"] is NSNull ? nil : options["bounds"]
        let polygonValue: Any? = options["polygon"] is NSNull ? nil : options["polygon"]
        if boundsValue != nil && polygonValue != nil {
            throw OfflineAreaError(message: "MAPBOX_BOUNDS_AND_POLYGON_CONFLICT")
        }
        if let value = boundsValue {
            guard let bounds = value as? [String: Any] else {
                throw OfflineAreaError(message: "MAPBOX_INVALID_BOUNDS")
            }
            let south = doubleOption(bounds["south"], defaultValue: .nan)
            let west = doubleOption(bounds["west"], defaultValue: .nan)
            let north = doubleOption(bounds["north"], defaultValue: .nan)
            let east = doubleOption(bounds["east"], defaultValue: .nan)
            guard isValidLatitude(south), isValidLatitude(north),
                  isValidLongitude(west), isValidLongitude(east) else {
                throw OfflineAreaError(message: "MAPBOX_BOUNDS_OUT_OF_RANGE")
            }
            guard south < north, west < east else {
                throw OfflineAreaError(message: "MAPBOX_BOUNDS_INVERTED")
            }
            return Polygon([[
                CLLocationCoordinate2D(latitude: south, longitude: west),
                CLLocationCoordinate2D(latitude: south, longitude: east),
                CLLocationCoordinate2D(latitude: north, longitude: east),
                CLLocationCoordinate2D(latitude: north, longitude: west),
                CLLocationCoordinate2D(latitude: south, longitude: west)
            ]])
        }
        if let value = polygonValue {
            guard let polygon = value as? [String: Any],
                  polygon["type"] as? String == "Polygon",
                  let rings = polygon["coordinates"] as? [Any], !rings.isEmpty else {
                throw OfflineAreaError(message: "MAPBOX_INVALID_POLYGON")
            }
            var out: [[CLLocationCoordinate2D]] = []
            var total = 0
            for ringValue in rings {
                guard let ring = ringValue as? [Any] else {
                    throw OfflineAreaError(message: "MAPBOX_INVALID_POLYGON_RING")
                }
                var points: [CLLocationCoordinate2D] = []
                for positionValue in ring {
                    let position = positionValue as? [Any] ?? []
                    let lng = position.count >= 2 ? doubleOption(position[0], defaultValue: .nan) : .nan
                    let lat = position.count >= 2 ? doubleOption(position[1], defaultValue: .nan) : .nan
                    guard isValidLongitude(lng), isValidLatitude(lat) else {
                        throw OfflineAreaError(message: "MAPBOX_INVALID_POLYGON_POSITION")
                    }
                    points.append(CLLocationCoordinate2D(latitude: lat, longitude: lng))
                }
                guard let first = points.first, let last = points.last else {
                    throw OfflineAreaError(message: "MAPBOX_POLYGON_TOO_FEW_POSITIONS")
                }
                if first.latitude != last.latitude || first.longitude != last.longitude {
                    points.append(first)
                }
                guard points.count >= 4 else {
                    throw OfflineAreaError(message: "MAPBOX_POLYGON_TOO_FEW_POSITIONS")
                }
                total += points.count
                guard total <= maxOfflinePolygonPoints else {
                    throw OfflineAreaError(message: "MAPBOX_POLYGON_TOO_MANY_POSITIONS")
                }
                out.append(points)
            }
            return Polygon(out)
        }
        return nil
    }

    private func polygonBounds(_ polygon: Polygon) -> (south: Double, west: Double, north: Double, east: Double) {
        let points = polygon.coordinates.flatMap { $0 }
        return (
            south: points.map { $0.latitude }.min() ?? 0,
            west: points.map { $0.longitude }.min() ?? 0,
            north: points.map { $0.latitude }.max() ?? 0,
            east: points.map { $0.longitude }.max() ?? 0
        )
    }

    private func offlineDownloadResult(
        regionId: String,
        latitude: Double,
        longitude: Double,
        radiusKm: Double,
        minZoom: UInt8,
        maxZoom: UInt8,
        styleURI: StyleURI,
        area: Geometry,
        sizeBytes: UInt64
    ) -> [String: Any] {
        var rings: [[CLLocationCoordinate2D]] = []
        if case .polygon(let polygon) = area {
            rings = polygon.coordinates
        }
        let box = polygonBounds(Polygon(rings))
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return [
            "regionId": regionId,
            "latitude": latitude,
            "longitude": longitude,
            "radiusKm": radiusKm,
            // Tile data only; the region's style pack is not included.
            "sizeBytes": NSNumber(value: sizeBytes),
            "bounds": [
                "south": box.south,
                "west": box.west,
                "north": box.north,
                "east": box.east
            ],
            "polygon": [
                "type": "Polygon",
                "coordinates": rings.map { ring in ring.map { [$0.longitude, $0.latitude] } }
            ],
            "minZoom": Int(minZoom),
            "maxZoom": Int(maxZoom),
            "styleUrl": styleURI.rawValue,
            "downloadedAt": formatter.string(from: Date())
        ]
    }

    @objc(showOfflineRegion:)
    func showOfflineRegion(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }

            let regionId = (options["regionId"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if !regionId.isEmpty {
                self.showDownloadedRegion(regionId: regionId, options: options, command: command)
                return
            }

            let latitude = self.doubleOption(options["latitude"], defaultValue: 0)
            let longitude = self.doubleOption(options["longitude"], defaultValue: 0)

            guard self.isValidLatitude(latitude), self.isValidLongitude(longitude) else {
                self.sendError("MAPBOX_INVALID_COORDINATES", command)
                return
            }

            let zoom = self.doubleOption(options["zoom"], defaultValue: 13)
            let styleUrl = options["styleUrl"] as? String ?? StyleURI.streets.rawValue
            guard self.styleAllowed(styleUrl) else {
                self.sendError("MAPBOX_STYLE_URL_NOT_ALLOWED", command)
                return
            }
            let styleURI = StyleURI(rawValue: styleUrl) ?? .streets
            guard self.restoreInitialCameraBounds(command) else { return }

            mapView.mapboxMap.setCamera(to: CameraOptions(
                center: CLLocationCoordinate2D(latitude: latitude, longitude: longitude),
                zoom: zoom
            ))
            self.loadReadyStyle(styleURI, status: nil, command: command)
        }
    }

    /// Opens a region downloaded on this device: reads its outline and saved style and
    /// zooms from the tile store, centres on it and fits it on screen, then loads the
    /// style it was downloaded with. latitude, longitude, zoom and styleUrl in options
    /// override the saved values; styleUrl is only used when the region has none saved
    /// (regions downloaded by older versions).
    private func showDownloadedRegion(regionId: String, options: [String: Any], command: CDVInvokedUrlCommand) {
        guard regionId.utf8.count <= 256 else {
            sendError("MAPBOX_INVALID_REGION_ID", command); return
        }
        guard pendingStyle == nil else {
            sendError("MAPBOX_STYLE_LOAD_IN_PROGRESS", command)
            return
        }
        let generation = sessionGeneration
        let regionStore: TileStore
        if self.activeOfflineRegionId == regionId, let activeStore = self.activeOfflineRegionStore {
            regionStore = activeStore
        } else if self.isOfflineRegionMarkedComplete(regionId) {
            self.sendError("MAPBOX_REGION_REQUIRES_INITIALIZE_OFFLINE", command)
            return
        } else {
            regionStore = TileStore.default
        }
        regionStore.tileRegionGeometry(forId: regionId) { geometryResult in
            self.runForGeneration(generation) {
                guard case .success(let geometry) = geometryResult,
                      let box = self.geometryBounds(geometry) else {
                    self.sendError("MAPBOX_REGION_NOT_DOWNLOADED", command)
                    return
                }
                regionStore.tileRegionMetadata(forId: regionId) { metadataResult in
                    self.runForGeneration(generation) {
                        var metadata: [String: Any] = [:]
                        if case .success(let value) = metadataResult, let dictionary = value as? [String: Any] {
                            metadata = dictionary
                        }
                        self.openDownloadedRegion(box: box, metadata: metadata, options: options, command: command)
                    }
                }
            }
        }
    }

    private func geometryCoordinates(_ geometry: Geometry) -> [CLLocationCoordinate2D] {
        switch geometry {
        case .point(let point): return [point.coordinates]
        case .lineString(let line): return line.coordinates
        case .polygon(let polygon): return polygon.coordinates.flatMap { $0 }
        case .multiPolygon(let multi): return multi.coordinates.flatMap { $0.flatMap { $0 } }
        case .geometryCollection(let collection): return collection.geometries.flatMap { geometryCoordinates($0) }
        default: return []
        }
    }

    /// Bounds of a stored region outline, or nil when it has no points.
    private func geometryBounds(_ geometry: Geometry) -> (south: Double, west: Double, north: Double, east: Double)? {
        let points = geometryCoordinates(geometry)
        guard let south = points.map({ $0.latitude }).min(),
              let north = points.map({ $0.latitude }).max(),
              let west = points.map({ $0.longitude }).min(),
              let east = points.map({ $0.longitude }).max() else { return nil }
        return (south: south, west: west, north: north, east: east)
    }

    /// Zoom at which the box fills about 90% of a view of the given size in points
    /// (the map's world is 512 points wide at zoom 0). Same formula as Android (dp).
    static func fitZoom(south: Double, west: Double, north: Double, east: Double,
                        viewWidth: Double, viewHeight: Double) -> Double {
        func mercatorY(_ latitude: Double) -> Double {
            let rad = max(-85.0511, min(85.0511, latitude)) * Double.pi / 180
            return (1 - log(tan(rad) + 1 / cos(rad)) / Double.pi) / 2
        }
        let spanX = (east - west) / 360
        let spanY = abs(mercatorY(south) - mercatorY(north))
        let zoomX = spanX > 0 ? log2(viewWidth * 0.9 / (512 * spanX)) : Double.infinity
        let zoomY = spanY > 0 ? log2(viewHeight * 0.9 / (512 * spanY)) : Double.infinity
        return min(zoomX, zoomY)
    }

    private func restoreInitialCameraBounds(_ command: CDVInvokedUrlCommand) -> Bool {
        guard offlineRegionCameraBoundsActive, let mapView = mapView else { return true }
        do {
            try mapView.mapboxMap.setCameraBounds(with: CameraBoundsOptions(
                bounds: CoordinateBounds.world,
                maxZoom: initialCameraMaxZoom ?? 25.5,
                minZoom: initialCameraMinZoom ?? 0
            ))
        } catch {
            sendError("MAPBOX_CAMERA_BOUNDS_RESTORE_FAILED", command)
            return false
        }
        offlineRegionCameraBoundsActive = false
        return true
    }

    private func openDownloadedRegion(
        box: (south: Double, west: Double, north: Double, east: Double),
        metadata: [String: Any],
        options: [String: Any],
        command: CDVInvokedUrlCommand
    ) {
        guard let mapView = mapView else { sendError("MAPBOX_MAP_NOT_INITIALIZED", command); return }

        let savedStyle = (metadata["styleUrl"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let styleUrl = savedStyle ?? options["styleUrl"] as? String ?? StyleURI.streets.rawValue
        guard styleAllowed(styleUrl), let styleURI = StyleURI(rawValue: styleUrl) else {
            sendError("MAPBOX_STYLE_URL_NOT_ALLOWED", command)
            return
        }

        var latitude = (box.south + box.north) / 2
        var longitude = (box.west + box.east) / 2
        if options["latitude"] != nil && options["longitude"] != nil {
            latitude = doubleOption(options["latitude"], defaultValue: .nan)
            longitude = doubleOption(options["longitude"], defaultValue: .nan)
            guard isValidLatitude(latitude), isValidLongitude(longitude) else {
                sendError("MAPBOX_INVALID_COORDINATES", command)
                return
            }
        }

        // Keep the camera within downloaded zooms; geography remains world-wide.
        let savedMinZoom = (metadata["minZoom"] as? NSNumber)?.doubleValue ?? Double(minOfflineZoom)
        let savedMaxZoom = (metadata["maxZoom"] as? NSNumber)?.doubleValue ?? Double(maxOfflineZoom)
        let configuredMinZoom = initialCameraMinZoom.map { Double($0) } ?? Double(minOfflineZoom)
        let configuredMaxZoom = initialCameraMaxZoom.map { Double($0) } ?? Double(maxOfflineZoom)
        let minZoom = Swift.max(savedMinZoom, configuredMinZoom)
        let maxZoom = Swift.min(savedMaxZoom, configuredMaxZoom)
        guard minZoom <= maxZoom else {
            sendError("MAPBOX_OFFLINE_ZOOM_CONFLICT", command)
            return
        }
        let offlineSession = activeOfflineRegionStore != nil
        let explicitZoom = options["zoom"].map { doubleOption($0, defaultValue: 13) }
        func downloadedZoom(_ size: CGSize) -> Double {
            var zoom: Double
            if let explicitZoom = explicitZoom {
                zoom = explicitZoom
            } else {
                zoom = MapboxPlugin.fitZoom(
                    south: box.south, west: box.west, north: box.north, east: box.east,
                    viewWidth: Double(size.width), viewHeight: Double(size.height)
                )
                if offlineSession && options["fitMode"] as? String != "contain" {
                    let width = Double(size.width), height = Double(size.height)
                    let spanX = (box.east - box.west) / 360
                    let north = asinh(tan(box.north * Double.pi / 180))
                    let south = asinh(tan(box.south * Double.pi / 180))
                    let spanY = abs(north - south) / (2 * Double.pi)
                    var scale = max(width / spanX, height / spanY)
                    for edge in options["offlineFitEdges"] as? [[Double]] ?? [] where edge.count == 2 {
                        scale = max(scale, (width * edge[0] + height * edge[1]) / 2)
                    }
                    if scale.isFinite && scale > 0 { zoom = log2(scale * 1.01 / 512) }
                }
            }
            return Swift.max(minZoom, Swift.min(maxZoom, zoom))
        }
        let size = mapView.bounds.width > 0 && mapView.bounds.height > 0
            ? mapView.bounds.size : UIScreen.main.bounds.size
        let zoom = downloadedZoom(size)

        do {
            try mapView.mapboxMap.setCameraBounds(with: CameraBoundsOptions(
                bounds: CoordinateBounds.world,
                maxZoom: CGFloat(maxZoom),
                minZoom: CGFloat(minZoom)
            ))
        } catch {
            sendError("MAPBOX_CAMERA_BOUNDS_SET_FAILED", command)
            return
        }
        offlineRegionCameraBoundsActive = true

        if offlineSession && offlineHome == nil {
            let home = CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
            offlineHome = { size in
                CameraOptions(center: home, zoom: CGFloat(downloadedZoom(size)), bearing: 0, pitch: 0)
            }
        }

        mapView.mapboxMap.setCamera(to: CameraOptions(
            center: CLLocationCoordinate2D(latitude: latitude, longitude: longitude),
            zoom: zoom, bearing: 0, pitch: 0
        ))
        self.loadReadyStyle(styleURI, status: nil, command: command)
    }

    private var offlineHome: ((CGSize) -> CameraOptions)?

    func recenterOfflineIfActive(_ command: CDVInvokedUrlCommand) -> Bool {
        guard activeOfflineRegionId != nil else { return false }
        guard let mapView = mapView, let home = offlineHome,
              mapView.bounds.width > 0, mapView.bounds.height > 0 else {
            sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
            return true
        }
        isCameraFollowingUser = false
        runRecenterAnimation(to: home(mapView.bounds.size), duration: 0.8)
        sendSuccess(command)
        return true
    }

    @objc(deleteOfflineRegion:)
    func deleteOfflineRegion(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        let options = command.argument(at: 0) as? [String: Any] ?? [:]
        guard self.validInput(options, command) else { return }
        let regionId = (options["regionId"] as? String ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let styleUrl = options["styleUrl"] as? String ?? StyleURI.streets.rawValue
        guard self.styleAllowed(styleUrl) else {
            self.sendError("MAPBOX_STYLE_URL_NOT_ALLOWED", command)
            return
        }
        // Keep this region's style pack unless explicitly asked to delete it.
        let deleteStylePack = options["deleteStylePack"] as? Bool ?? false

        guard !regionId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            sendError("MAPBOX_REGION_ID_REQUIRED", command)
            return
        }

        guard !isOfflineDownloading else { sendError("MAPBOX_DOWNLOAD_IN_PROGRESS", command); return }
        let shared = !sharedStyleURLs(regionId).isEmpty
        if let root = try? offlineRegionRoot(create: false) {
            let path = root.appendingPathComponent("shared-tiles", isDirectory: true)
            if FileManager.default.fileExists(atPath: path.path) {
                TileStore.shared(for: path).removeTileRegion(forId: regionId)
            }
        }
        let legacyStore = TileStore.default
        let isolatedStore = existingOfflineRegionTileStore(regionId)
        legacyStore.removeTileRegion(forId: regionId)
        isolatedStore?.removeTileRegion(forId: regionId)
        do {
            try setOfflineRegionComplete(regionId, complete: false)
        } catch {
            sendError(sanitizeError(contextMessage: "MAPBOX_REGION_DELETE_FAILED", error: error), command)
            return
        }

        if deleteStylePack, !shared, let styleURI = StyleURI(rawValue: styleUrl) {
            let previousTileStore = MapboxMapsOptions.tileStore
            let previousDataPath = MapboxMapsOptions.dataPath
            let offlineManager: OfflineManager
            do {
                if let isolatedStore = isolatedStore {
                    MapboxMapsOptions.tileStore = isolatedStore
                    MapboxMapsOptions.dataPath = try offlineRegionDataPath(regionId)
                }
                offlineManager = OfflineManager()
            } catch {
                MapboxMapsOptions.tileStore = previousTileStore
                MapboxMapsOptions.dataPath = previousDataPath
                sendError(sanitizeError(contextMessage: "MAPBOX_REGION_DELETE_FAILED", error: error), command)
                return
            }
            MapboxMapsOptions.tileStore = previousTileStore
            MapboxMapsOptions.dataPath = previousDataPath
            offlineManager.removeStylePack(for: styleURI)
        }

        sendSuccess(command)
    }

    @objc(setWaypointSelectionEnabled:)
    func setWaypointSelectionEnabled(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        let options = command.argument(at: 0) as? [String: Any] ?? [:]
        guard self.validInput(options, command) else { return }
        waypointSelectionEnabled = options["enabled"] as? Bool ?? true
        autoAddWaypointMarker = options["autoAddMarker"] as? Bool ?? false
        sendSuccess(command)
    }

    @objc(registerWaypointSelectedCallback:)
    func registerWaypointSelectedCallback(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        waypointSelectedCallbackId = command.callbackId
        sendNoResultKeepCallback(command)
    }

    @objc(registerMarkerClickCallback:)
    func registerMarkerClickCallback(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        markerClickCallbackId = command.callbackId
        sendNoResultKeepCallback(command)
    }

    @objc(registerMapTapCallback:)
    func registerMapTapCallback(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        mapTapCallbackId = command.callbackId
        sendNoResultKeepCallback(command)
    }

    @objc(registerBoundaryAreaCallback:)
    func registerBoundaryAreaCallback(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        boundaryAreaCallbackId = command.callbackId
        sendNoResultKeepCallback(command)
    }

    @objc(registerOfflineDownloadProgressCallback:)
    func registerOfflineDownloadProgressCallback(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        offlineDownloadProgressCallbackId = command.callbackId
        sendNoResultKeepCallback(command)
    }

    @objc(registerTrackingStatusCallback:)
    func registerTrackingStatusCallback(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        trackingStatusCallbackId = command.callbackId
        sendNoResultKeepCallback(command)
        fireTrackingStatusChanged()
    }

    @objc(registerCompassCallback:)
    func registerCompassCallback(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        compassCallbackId = command.callbackId
        sendNoResultKeepCallback(command)

        startCompassCameraListener()
    }

    private func startCompassCameraListener() {
        guard let mapView = mapView else {
            return
        }

        compassSubscription?.cancel()
        let generation = sessionGeneration
        let cancellable = mapView.mapboxMap.onCameraChanged.observe { [weak self] _ in
            guard let self = self, self.sessionGeneration == generation, self.mapView === mapView else {
                return
            }

            let bearing = mapView.cameraState.bearing

            let normalizedBearing = ((bearing.truncatingRemainder(dividingBy: 360.0)) + 360.0)
                .truncatingRemainder(dividingBy: 360.0)

            let distanceFromNorth = min(
                normalizedBearing,
                360.0 - normalizedBearing
            )

            let visible = distanceFromNorth > 1.0

            let bearingChanged: Bool

            if self.lastCompassBearing < 0 {
                bearingChanged = true
            } else {
                bearingChanged =
                    abs(self.shortestBearingDelta(
                        from: self.lastCompassBearing,
                        to: normalizedBearing
                    )) >= 0.5
            }

            let visibilityChanged = visible != self.lastCompassVisible

            guard bearingChanged || visibilityChanged else {
                return
            }

            self.lastCompassBearing = normalizedBearing
            self.lastCompassVisible = visible

            self.sendKeepCallback(
                self.compassCallbackId,
                payload: [
                    "bearing": normalizedBearing,
                    "visible": visible
                ]
            )
        }

        compassSubscription = cancellable
    }

    private func fireTrackingStatusChanged() {
        sendKeepCallback(trackingStatusCallbackId, payload: [
            "userLocation": isUserLocationEnabled,
            "userTracking": isUserTrackingEnabled,
            "deviceHeading": isDeviceHeadingEnabled,
            "headingFollowMode": isHeadingFollowModeEnabled
        ])
    }

    /// completedBytes is -1 when unknown (start/setup phases).
    private func sendOfflineProgress(
        phase: String,
        completed: UInt64,
        required: UInt64,
        completedBytes: Int64 = -1,
        stage: String? = nil,
        message: String? = nil,
        force: Bool = false,
        styleIndex: Int = 0,
        styleCount: Int = 0,
        styleUrl: String? = nil
    ) {
        let percent = required > 0 ? Int(round((Double(completed) * 100.0) / Double(required))) : 0
        let now = ProcessInfo.processInfo.systemUptime
        guard force || now - lastKeepCallbackOfflineTs >= callbackRateLimit else { return }
        lastKeepCallbackOfflineTs = now
        var payload: [String: Any] = [
            "type": "offlineDownloadProgress",
            "phase": phase,
            "completed": completed,
            "required": required,
            "percent": percent
        ]
        if completedBytes >= 0 {
            payload["completedBytes"] = NSNumber(value: completedBytes)
            payload["completedMB"] = (Double(completedBytes) / 1048576.0 * 10).rounded() / 10
        }
        if let styleUrl = styleUrl {
            payload["styleIndex"] = styleIndex
            payload["styleCount"] = styleCount
            payload["styleUrl"] = styleUrl
        }
        if let stage = stage { payload["stage"] = stage }
        if let message = message { payload["message"] = message }
        sendKeepCallback(offlineDownloadProgressCallbackId, payload: payload)
    }

    private func sendOfflineFailure(
        stage: String,
        message: String,
        command: CDVInvokedUrlCommand,
        reportProgress: Bool
    ) {
        if reportProgress {
            sendOfflineProgress(
                phase: "failed",
                completed: 0,
                required: 0,
                stage: stage,
                message: message,
                force: true
            )
        }
        sendError(message, command)
    }

    private func installMapTapHandler(on mapView: MapView) {
        cancelables.forEach { $0.cancel() }
        cancelables.removeAll()
        let generation = sessionGeneration
        mapView.gestures.onMapTap.observe { [weak self] context in
            guard let self = self, self.sessionGeneration == generation else {
                return
            }

            if self.isBoundaryDrawing {
                self.addBoundaryDrawingPoint(context.coordinate)
                return
            }

            self.sendMapTap(context.coordinate)

            guard self.waypointSelectionEnabled else {
                return
            }

            var id = ""
            if self.autoAddWaypointMarker {
                id = String(Int(Date().timeIntervalSince1970 * 1000))
                self.addMarkerInternal(
                    id: id,
                    latitude: context.coordinate.latitude,
                    longitude: context.coordinate.longitude
                )
            }

            let now = ProcessInfo.processInfo.systemUptime
            guard now - self.lastKeepCallbackWaypointTs >= self.callbackRateLimit else { return }
            self.lastKeepCallbackWaypointTs = now
            self.sendKeepCallback(self.waypointSelectedCallbackId, payload: [
                "type": "waypointSelected",
                "id": id,
                "latitude": context.coordinate.latitude,
                "longitude": context.coordinate.longitude
            ])
        }.store(in: &cancelables)
    }

    private func sendMapTap(_ coordinate: CLLocationCoordinate2D) {
        guard mapTapCallbackId != nil else { return }
        let now = ProcessInfo.processInfo.systemUptime
        guard now - lastKeepCallbackMapTapTs >= callbackRateLimit else { return }
        lastKeepCallbackMapTapTs = now
        sendKeepCallback(mapTapCallbackId, payload: [
            "type": "mapTapped",
            "latitude": coordinate.latitude,
            "longitude": coordinate.longitude
        ])
    }

    private func addMarkerInternal(id: String, latitude: Double, longitude: Double, style: MarkerStyle = .default, publish: Bool = true) {
        guard !id.isEmpty, id.utf8.count <= 256,
              markers[id] != nil || markers.count < maxMarkers else { return }
        guard var manager = annotations else {
            return
        }

        var marker = PointAnnotation(
            coordinate: CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
        )
        // Every marker uses the Find (square) / Waypoint (circle) design; pinStyle "photo"
        // is still accepted from older screens but no longer selects a different pin.
        // Private markers (isPublic: false) show a lock tile instead of their image.
        // Plain location pins (no isFind) and offline markers without an image show the classic red pin.
        if let badge = style.badge {
            // Badges sit centred on their point, like a track's start or end dot.
            marker.image = markerIcons.badge(text: badge.text, fill: badge.fill,
                                             textColor: badge.textColor, border: badge.border)
            marker.iconAnchor = .center
        } else {
            marker.image = !style.isPublic
                ? markerIcons.lockedPin(color: style.color, isFind: style.isFind)
                : style.classicPin
                ? markerIcons.offlinePin(color: style.color)
                : markerIcons.pin(color: style.color, isFind: style.isFind, source: style.imageUrl)
            marker.iconAnchor = .bottom
        }
        marker.iconSize = 0.5
        let generation = sessionGeneration
        let annotationId = marker.id
        let isBadge = style.badge != nil
        marker.tapHandler = { [weak self, id] context in
            // Badges are labels: the tap belongs to the map underneath.
            if isBadge { return false }
            guard let self = self, self.sessionGeneration == generation,
                  self.markers[id]?.id == annotationId else { return true }
            let now = ProcessInfo.processInfo.systemUptime
            guard now - self.lastKeepCallbackMarkerTs >= self.callbackRateLimit else { return true }
            self.lastKeepCallbackMarkerTs = now
            self.sendKeepCallback(self.markerClickCallbackId, payload: [
                "type": self.markerType(for: id),
                "id": id,
                "isOnline": self.markerStyles[id]?.isOnline ?? true
            ])
            return true
        }

        markers[id] = marker
        markerStyles[id] = style
        if publish { manager.annotations = Array(markers.values) }
        annotations = manager

        if let imageUrl = style.imageUrl, !markerIcons.hasImage(imageUrl) {
            requestMarkerImage(id: id, imageUrl: imageUrl)
        }
    }

    /// Returns nil when imageUrl is not an allowed image source.
    /// findGiven is false when the caller sent no isFind / IsFind at all: a plain location pin
    /// (for example a searched place), not a Find or Waypoint.
    private func markerStyle(isFind: Bool, pinColor: Any?, imageUrl rawImageUrl: Any?, pinStyle: Any? = nil, isOnline: Bool = true, isPublic: Bool = true, findGiven: Bool = true) -> MarkerStyle? {
        let photo = (pinStyle as? String) == "photo"
        let trimmedUrl = (rawImageUrl as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        // Classic red teardrop: public, no image, and either offline or a plain location pin.
        let classicPin = isPublic && trimmedUrl.isEmpty && (!isOnline || !findGiven)
        let defaultColor = classicPin ? MarkerIcons.offlinePinColor
            : isFind ? MarkerIcons.findPinColor : MarkerIcons.defaultPinColor
        let color = colorOption(pinColor, defaultColor: defaultColor)
        if !isPublic {
            // Private markers show the lock tile; their image is never validated or downloaded.
            return MarkerStyle(color: color, isFind: isFind, imageUrl: nil, photo: photo, isOnline: isOnline, isPublic: false)
        }
        let imageUrl = (rawImageUrl as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if imageUrl.isEmpty {
            return MarkerStyle(color: color, isFind: isFind, imageUrl: nil, photo: photo, isOnline: isOnline, classicPin: classicPin)
        }
        guard MapboxSecurity.markerImageAllowed(imageUrl, hosts: preferenceValue("MAPBOX_ALLOWED_MARKER_IMAGE_HOSTS")) else {
            return nil
        }
        return MarkerStyle(color: color, isFind: isFind, imageUrl: imageUrl, photo: photo, isOnline: isOnline)
    }

    // Markers show a plain pin until their image arrives; one download serves every marker using it.
    @objc(hideOfflineMarkers:)
    func hideOfflineMarkers(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            guard let values = options["ids"] as? [String], values.count <= self.maxMarkers else {
                self.sendError("MAPBOX_INVALID_MARKERS", command)
                return
            }
            let ids = Set(values)
            for id in ids {
                self.markers.removeValue(forKey: id)
                self.markerStyles.removeValue(forKey: id)
            }
            for url in Array(self.pendingMarkerImages.keys) {
                self.pendingMarkerImages[url]?.removeAll { ids.contains($0) }
            }
            self.annotations?.annotations = Array(self.markers.values)
            self.sendSuccess(command)
        }
    }

    // Startup work survives map initialization, but ends with its Cordova WebView.
    private var startupManager: OfflineManager?
    private var startupLoad: Cancelable?
    private var startupTimeout: DispatchWorkItem?

    private func stopStartupStyle() {
        startupTimeout?.cancel()
        startupTimeout = nil
        startupManager = nil
        startupLoad?.cancel()
        startupLoad = nil
    }

    @objc(prepareOfflineStyle:)
    func prepareOfflineStyle(command: CDVInvokedUrlCommand) {
        DispatchQueue.main.async {
            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard let url = options["url"] as? String, self.styleAllowed(url),
                  let uri = StyleURI(rawValue: url) else {
                self.sendError("MAPBOX_STYLE_URL_NOT_ALLOWED", command)
                return
            }
            guard self.startupManager == nil, !self.isOfflineDownloading else {
                self.sendError("MAPBOX_DOWNLOAD_IN_PROGRESS", command)
                return
            }
            let token = self.getAccessToken()
            guard !token.isEmpty else { self.sendError("MAPBOX_TOKEN_MISSING", command); return }
            MapboxOptions.accessToken = token
            let previous = MapboxMapsOptions.tileStore
            let path = MapboxMapsOptions.dataPath
            defer {
                MapboxMapsOptions.tileStore = previous
                MapboxMapsOptions.dataPath = path
            }
            do {
                let root = try self.offlineRegionRoot(create: true)
                let tiles = root.appendingPathComponent("shared-tiles", isDirectory: true)
                let data = root.appendingPathComponent("shared-data", isDirectory: true)
                for folder in [tiles, data] {
                    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                }
                MapboxMapsOptions.tileStore = TileStore.shared(for: tiles)
                MapboxMapsOptions.dataPath = data
                let manager = OfflineManager()
                self.startupManager = manager
                func finish(_ status: String) {
                    guard self.startupManager === manager else { return }
                    self.stopStartupStyle()
                    if status.hasPrefix("MAPBOX_") { self.sendError(status, command); return }
                    let result = CDVPluginResult(status: CDVCommandStatus_OK, messageAs: status)
                    self.commandDelegate.send(result, callbackId: command.callbackId)
                }
                let timeout = DispatchWorkItem { finish("MAPBOX_STYLE_PACK_TIMEOUT") }
                self.startupTimeout = timeout
                DispatchQueue.main.asyncAfter(deadline: .now() + 90, execute: timeout)
                manager.allStylePacks { result in
                    DispatchQueue.main.async {
                        guard self.startupManager === manager else { return }
                        guard case .success(let packs) = result else {
                            finish("MAPBOX_REGION_READ_FAILED")
                            return
                        }
                        let existing = packs.first {
                            $0.styleURI == url && $0.requiredResourceCount > 0 &&
                                $0.completedResourceCount >= $0.requiredResourceCount
                        }
                        if let pack = existing, (pack.expires ?? .distantFuture) > Date() {
                            finish("available")
                            return
                        }
                        if self.activeOfflineRegionId != nil {
                            finish(existing == nil ? "MAPBOX_OFFLINE_MAP_ACTIVE" : "stale")
                            return
                        }
                        guard let loadOptions = StylePackLoadOptions(
                            glyphsRasterizationMode: .ideographsRasterizedLocally,
                            metadata: ["source": "startup"], acceptExpired: false
                        ) else { finish("MAPBOX_STYLE_PACK_DOWNLOAD_FAILED"); return }
                        self.startupLoad = manager.loadStylePack(for: uri, loadOptions: loadOptions) { _ in
                        } completion: { response in
                            DispatchQueue.main.async {
                                guard self.startupManager === manager else { return }
                                self.startupLoad = nil
                                if case .success(let pack) = response, pack.requiredResourceCount > 0,
                                   pack.completedResourceCount >= pack.requiredResourceCount {
                                    finish("downloaded")
                                } else {
                                    finish(existing == nil ? "MAPBOX_STYLE_PACK_DOWNLOAD_FAILED" : "stale")
                                }
                            }
                        }
                    }
                }
            } catch {
                self.sendError("MAPBOX_OFFLINE_STORAGE_FAILED", command)
            }
        }
    }

    @objc(offlineStyleReady:)
    func offlineStyleReady(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard let url = options["url"] as? String, self.styleAllowed(url) else {
                self.sendError("MAPBOX_STYLE_URL_NOT_ALLOWED", command)
                return
            }
            let previous = MapboxMapsOptions.tileStore
            let path = MapboxMapsOptions.dataPath
            defer {
                MapboxMapsOptions.tileStore = previous
                MapboxMapsOptions.dataPath = path
            }
            do {
                let root = try self.offlineRegionRoot(create: false)
                MapboxMapsOptions.tileStore = TileStore.shared(for: root.appendingPathComponent("shared-tiles", isDirectory: true))
                MapboxMapsOptions.dataPath = root.appendingPathComponent("shared-data", isDirectory: true)
                let manager = OfflineManager()
                let generation = self.sessionGeneration
                manager.allStylePacks { result in
                    self.runForGeneration(generation) {
                        guard case .success(let packs) = result else {
                            self.sendError("MAPBOX_REGION_READ_FAILED", command)
                            return
                        }
                        let ready = packs.contains {
                            $0.styleURI == url && $0.requiredResourceCount > 0 &&
                                $0.completedResourceCount >= $0.requiredResourceCount
                        }
                        self.sendSuccess(["ready": ready], command)
                    }
                }
            } catch {
                self.sendError("MAPBOX_OFFLINE_STORAGE_FAILED", command)
            }
        }
    }

    private let offlineIcons = MarkerIcons()

    @objc(offlineMarkerThumbnail:)
    func offlineMarkerThumbnail(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        let options = command.argument(at: 0) as? [String: Any] ?? [:]
        let hosts = preferenceValue("MAPBOX_ALLOWED_MARKER_IMAGE_HOSTS")
        guard validInput(options, command) else { return }
        guard let url = options["url"] as? String, url.hasPrefix("https://"),
              MapboxSecurity.markerImageAllowed(url, hosts: hosts) else {
            sendError(markerImageNotAllowed, command)
            return
        }
        let generation = sessionGeneration
        offlineIcons.load(url, hosts: hosts, wifiOnly: options["wifiOnly"] as? Bool ?? false) { image in
            let data = image?.pngData()
            let png = data.flatMap { bytes in
                bytes.count <= MapboxSecurity.maxMarkerImageBytes ? bytes.base64EncodedString() : nil
            }
            self.runForGeneration(generation) {
                guard let png = png else { self.sendError("MAPBOX_MARKER_IMAGE_FAILED", command); return }
                self.sendSuccess(["png": png], command)
            }
        }
    }

    private func requestMarkerImage(id: String, imageUrl: String) {
        if activeOfflineRegionId != nil && !imageUrl.hasPrefix("data:") { return }
        if pendingMarkerImages[imageUrl] != nil {
            pendingMarkerImages[imageUrl]?.append(id)
            return
        }
        pendingMarkerImages[imageUrl] = [id]

        let generation = sessionGeneration
        markerIcons.load(imageUrl, hosts: preferenceValue("MAPBOX_ALLOWED_MARKER_IMAGE_HOSTS")) { [weak self] image in
            self?.runForGeneration(generation) {
                self?.applyMarkerImage(imageUrl, image: image)
            }
        }
    }

    private func applyMarkerImage(_ imageUrl: String, image: UIImage?) {
        guard let ids = pendingMarkerImages.removeValue(forKey: imageUrl), let image = image else { return }

        var changed = false
        for id in ids {
            guard var marker = markers[id], let style = markerStyles[id], style.imageUrl == imageUrl else { continue }
            marker.image = markerIcons.pin(color: style.color, isFind: style.isFind, source: imageUrl, image: image)
            markers[id] = marker
            changed = true
        }
        if changed { annotations?.annotations = Array(markers.values) }
    }

    private func clearMarkersInternal() {
        markers.removeAll()
        markerStyles.removeAll()
        annotations?.annotations = []
    }

    private func boundaryAnnotationsFromOptions(_ options: [String: Any], boundaries: [[String: Any]]) -> [PolygonAnnotation] {
        let fillColor = colorOption(options["fillColor"], defaultColor: UIColor(red: 46 / 255, green: 125 / 255, blue: 50 / 255, alpha: 1))
        let fillOpacity = doubleOption(options["fillOpacity"], defaultValue: 0.18)
        let outlineColor = colorOption(options["lineColor"], defaultColor: UIColor(red: 27 / 255, green: 94 / 255, blue: 32 / 255, alpha: 1))

        return boundaries.compactMap { boundary in
            guard let geometry = boundary["geometry"] as? [[String: Any]] else {
                return nil
            }

            var ring = geometry.compactMap { point -> CLLocationCoordinate2D? in
                let latitude = doubleOption(point["lat"] ?? point["latitude"], defaultValue: Double.nan)
                let longitude = doubleOption(point["lon"] ?? point["lng"] ?? point["longitude"], defaultValue: Double.nan)
                guard latitude.isFinite, longitude.isFinite,
                      isValidLatitude(latitude), isValidLongitude(longitude) else {
                    return nil
                }
                return CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
            }

            guard ring.count >= 3 else {
                return nil
            }

            if let first = ring.first, let last = ring.last,
               first.latitude != last.latitude || first.longitude != last.longitude {
                ring.append(first)
            }

            var annotation = PolygonAnnotation(polygon: Polygon([ring]))
            annotation.fillColor = StyleColor(fillColor)
            annotation.fillOpacity = fillOpacity
            annotation.fillOutlineColor = StyleColor(outlineColor)
            return annotation
        }
    }

    private func applyBoundaryVisibility() {
        guard let mapView = mapView else {
            return
        }

        if boundaryAnnotationManager == nil {
            boundaryAnnotationManager = mapView.annotations.makePolygonAnnotationManager()
        }

        boundaryAnnotationManager?.annotations = boundaryVisible ? boundaryAnnotations : []
    }

    private func clearBoundariesInternal() {
        boundaryAnnotations.removeAll()
        boundaryAnnotationManager?.annotations = []
        boundaryVisible = true
    }

    private func ensureBoundaryDrawingAnnotationManagers() -> Bool {
        guard let mapView = mapView else { return false }
        if boundaryDrawingLineAnnotationManager == nil {
            boundaryDrawingLineAnnotationManager = mapView.annotations.makePolylineAnnotationManager()
        }
        if boundaryDrawingPointAnnotationManager == nil {
            boundaryDrawingPointAnnotationManager = mapView.annotations.makeCircleAnnotationManager()
        }
        if boundaryDrawingPolygonAnnotationManager == nil {
            boundaryDrawingPolygonAnnotationManager = mapView.annotations.makePolygonAnnotationManager()
        }
        return boundaryDrawingLineAnnotationManager != nil
            && boundaryDrawingPointAnnotationManager != nil
            && boundaryDrawingPolygonAnnotationManager != nil
    }

    private func addBoundaryDrawingPoint(_ coordinate: CLLocationCoordinate2D) {
        guard isBoundaryDrawing,
              ensureBoundaryDrawingAnnotationManagers() else {
            return
        }

        let now = ProcessInfo.processInfo.systemUptime
        guard now - lastBoundaryDrawingTapTs >= callbackRateLimit else { return }
        lastBoundaryDrawingTapTs = now

        boundaryDrawingPoints.append(coordinate)
        redrawBoundaryDrawing()
        notifyBoundaryAreaChanged()
    }

    private func redrawBoundaryDrawing() {
        guard ensureBoundaryDrawingAnnotationManagers() else { return }

        removeActiveBoundaryDrawingLine()
        removeActiveBoundaryDrawingPointAnnotations()
        removeActiveBoundaryDrawingPolygon()

        if boundaryDrawingPoints.count >= 2 {
            var line = PolylineAnnotation(lineCoordinates: boundaryDrawingPoints)
            line.lineColor = StyleColor(colorOption("#FF0000", defaultColor: .red))
            line.lineWidth = 2.0
            boundaryDrawingLine = line
            boundaryDrawingLineAnnotationManager?.annotations.append(line)
        }

        for coordinate in boundaryDrawingPoints {
            var point = CircleAnnotation(centerCoordinate: coordinate)
            point.circleColor = StyleColor(colorOption("#FF0000", defaultColor: .red))
            point.circleRadius = 6.0
            point.circleStrokeColor = StyleColor(colorOption("#FFFFFF", defaultColor: .white))
            point.circleStrokeWidth = 2.0
            boundaryDrawingPointAnnotations.append(point)
        }
        boundaryDrawingPointAnnotationManager?.annotations =
            boundaryDrawingPointAnnotations

        if boundaryDrawingPoints.count >= 3 {
            var ring = boundaryDrawingPoints
            if let first = ring.first {
                ring.append(first)
            }
            var polygon = PolygonAnnotation(polygon: Polygon([ring]))
            polygon.fillColor = StyleColor(colorOption("#FF0000", defaultColor: .red))
            polygon.fillOpacity = 0.30
            polygon.fillOutlineColor = StyleColor(colorOption("#FF0000", defaultColor: .red))
            boundaryDrawingPolygon = polygon
            boundaryDrawingPolygonAnnotationManager?.annotations.append(polygon)
        }
    }

    private func removeActiveBoundaryDrawingLine() {
        guard let line = boundaryDrawingLine else { return }
        boundaryDrawingLineAnnotationManager?.annotations.removeAll { $0.id == line.id }
        boundaryDrawingLine = nil
    }

    private func removeActiveBoundaryDrawingPointAnnotations() {
        let pointIds = Set(boundaryDrawingPointAnnotations.map(\.id))
        boundaryDrawingPointAnnotationManager?.annotations.removeAll {
            pointIds.contains($0.id)
        }
        boundaryDrawingPointAnnotations.removeAll()
    }

    private func removeActiveBoundaryDrawingPolygon() {
        guard let polygon = boundaryDrawingPolygon else { return }
        boundaryDrawingPolygonAnnotationManager?.annotations.removeAll {
            $0.id == polygon.id
        }
        boundaryDrawingPolygon = nil
    }

    private func clearBoundaryDrawingInternal() {
        isBoundaryDrawing = false
        boundaryDrawingPoints.removeAll()
        removeActiveBoundaryDrawingLine()
        removeActiveBoundaryDrawingPointAnnotations()
        removeActiveBoundaryDrawingPolygon()
        lastBoundaryDrawingTapTs = 0
    }

    private func calculateBoundaryAreaAcres(
        _ points: [CLLocationCoordinate2D]
    ) -> Double {
        guard points.count >= 3 else { return 0 }

        let earthRadius = 6_378_137.0
        var total = 0.0

        for index in points.indices {
            let current = points[index]
            let next = points[(index + 1) % points.count]
            let latitude1 = current.latitude * .pi / 180
            let latitude2 = next.latitude * .pi / 180
            let longitude1 = current.longitude * .pi / 180
            let longitude2 = next.longitude * .pi / 180

            total += (longitude2 - longitude1)
                * (2 + sin(latitude1) + sin(latitude2))
        }

        let areaSquareMeters = abs(total * earthRadius * earthRadius / 2)
        return areaSquareMeters / 4046.8564224
    }

    private func notifyBoundaryAreaChanged() {
        guard boundaryAreaCallbackId != nil else { return }
        sendKeepCallback(boundaryAreaCallbackId, payload: [
            "areaAcres": calculateBoundaryAreaAcres(boundaryDrawingPoints),
            "pointCount": boundaryDrawingPoints.count
        ])
    }

    private func sendMarkerClickIfNear(_ coordinate: CLLocationCoordinate2D) -> Bool {
        let tapLocation = CLLocation(latitude: coordinate.latitude, longitude: coordinate.longitude)
        var nearestId = ""
        var nearestMarker: PointAnnotation?
        var nearestDistance = CLLocationDistance.greatestFiniteMagnitude

        for (id, marker) in markers {
            let markerLocation = CLLocation(
                latitude: marker.point.coordinates.latitude,
                longitude: marker.point.coordinates.longitude
            )
            let distance = tapLocation.distance(from: markerLocation)
            if distance < nearestDistance {
                nearestDistance = distance
                nearestId = id
                nearestMarker = marker
            }
        }

        guard let marker = nearestMarker, nearestDistance <= 75 else {
            return false
        }

        let now = ProcessInfo.processInfo.systemUptime
        guard now - lastKeepCallbackMarkerTs >= callbackRateLimit else { return true }
        lastKeepCallbackMarkerTs = now
        sendKeepCallback(markerClickCallbackId, payload: [
            "type": markerType(for: nearestId),
            "id": nearestId,
            "isOnline": markerStyles[nearestId]?.isOnline ?? true
        ])
        return true
    }

    private func markerType(for id: String) -> String {
        let isFind = markerStyles[id]?.isFind ?? false
        return isFind ? "Find" : "Waypoint"
    }

    @objc(getCamera:)
    func getCamera(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let state = mapView.cameraState
            self.sendSuccess([
                "latitude": state.center.latitude,
                "longitude": state.center.longitude,
                "zoom": state.zoom,
                "bearing": state.bearing,
                "pitch": state.pitch
            ], command)
        }
    }

    @objc(close:)
    func close(command: CDVInvokedUrlCommand) {
        DispatchQueue.main.async {
            self.closeInternal()
            self.sendSuccess(command)
        }
    }

    @objc(setMapStyle:)
    func setMapStyle(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let mapView = self.mapView else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            let options = command.argument(at: 0) as? [String: Any] ?? [:]
            guard self.validInput(options, command) else { return }
            guard let styleUrl = options["styleUrl"] as? String, !styleUrl.isEmpty else {
                self.sendError("MAPBOX_STYLE_URL_REQUIRED", command)
                return
            }

            guard self.styleAllowed(styleUrl) else {
                self.sendError("MAPBOX_STYLE_URL_NOT_ALLOWED", command); return
            }
            let styleURI = StyleURI(rawValue: styleUrl) ?? StyleURI.streets
            self.loadReadyStyle(styleURI, status: "styleChanged", command: command)
        }
    }

    @objc(inspectStyleStructure:)
    func inspectStyleStructure(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard let map = self.mapView?.mapboxMap else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }

            guard !map.allLayerIdentifiers.isEmpty else {
                self.sendError("MAPBOX_STYLE_NOT_LOADED", command)
                return
            }

            do {
                let rootLayers = map.allLayerIdentifiers.map {
                    ["id": $0.id, "type": $0.type.rawValue]
                }
                let imports = map.styleImports.map {
                    ["id": $0.id, "type": $0.type]
                }
                guard let styleJSON = try JSONSerialization.jsonObject(
                    with: Data(map.styleJSON.utf8)
                ) as? [String: Any] else {
                    self.sendError(
                        "MAPBOX_STYLE_INSPECTION_FAILED",
                        command
                    )
                    return
                }

                self.sendSuccess([
                    "rootLayerCount": rootLayers.count,
                    "rootLayers": rootLayers,
                    "importCount": imports.count,
                    "imports": imports,
                    "styleJSON": styleJSON
                ], command)
            } catch {
                self.sendError(
                    "MAPBOX_STYLE_INSPECTION_FAILED",
                    command
                )
            }
        }
    }

    private final class StyleRequest {
        let view: MapView
        let command: CDVInvokedUrlCommand
        let status: String?
        let successPayload: [String: Any]?
        var timeout: DispatchWorkItem?
        init(
            view: MapView,
            command: CDVInvokedUrlCommand,
            status: String?,
            successPayload: [String: Any]? = nil
        ) {
            self.view = view
            self.command = command
            self.status = status
            self.successPayload = successPayload
        }
    }
    private var pendingStyle: StyleRequest?
    var queuedOverlayToggles: [() -> Void] = []
    private var processingQueuedOverlayToggles = false

    func enqueueOverlayToggle(_ operation: @escaping () -> Void) {
        queuedOverlayToggles.append(operation)
        processNextQueuedOverlayToggle()
    }

    func processNextQueuedOverlayToggle() {
        guard pendingStyle == nil, !processingQueuedOverlayToggles else { return }
        processingQueuedOverlayToggles = true
        defer { processingQueuedOverlayToggles = false }

        while pendingStyle == nil, !queuedOverlayToggles.isEmpty {
            let operation = queuedOverlayToggles.removeFirst()
            operation()
        }
    }

    private func cancelPendingStyle() {
        pendingStyle?.timeout?.cancel()
        pendingStyle = nil
        // closeInternal settles the registered Cordova callback.
    }

    private func finishStyle(_ request: StyleRequest, error: String?) {
        guard pendingStyle === request, mapView === request.view else { return }
        cancelPendingStyle()
        if let error = error { sendError(error, request.command) }
        else if let successPayload = request.successPayload {
            sendSuccess(successPayload, request.command)
        }
        else if let status = request.status { sendSuccess(["status": status], request.command) }
        else { sendSuccess(request.command) }
        processNextQueuedOverlayToggle()
    }

    private func loadReadyStyle(_ uri: StyleURI, status: String?, command: CDVInvokedUrlCommand) {
        guard let mapView = mapView else { sendError("MAPBOX_MAP_NOT_INITIALIZED", command); return }
        guard pendingStyle == nil else {
            sendError("MAPBOX_STYLE_LOAD_IN_PROGRESS", command)
            return
        }
        let request = StyleRequest(view: mapView, command: command, status: status)
        pendingStyle = request
        let timeout = DispatchWorkItem { [weak self, weak request] in
            guard let request = request else { return }
            self?.finishStyle(request, error: "MAPBOX_STYLE_LOAD_TIMEOUT")
        }
        request.timeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 30, execute: timeout)
        mapView.mapboxMap.loadStyle(uri) { [weak self, weak request] error in
            DispatchQueue.main.async {
                guard let request = request else { return }
                self?.finishStyle(request, error: error == nil ? nil : "MAPBOX_STYLE_LOAD_FAILED")
            }
        }
    }

    func loadReadyStyleJSON(
        _ styleJSON: String,
        successPayload: [String: Any],
        command: CDVInvokedUrlCommand
    ) {
        guard let mapView = mapView else {
            sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
            return
        }
        guard pendingStyle == nil else {
            sendError("MAPBOX_STYLE_LOAD_IN_PROGRESS", command)
            return
        }

        let request = StyleRequest(
            view: mapView,
            command: command,
            status: nil,
            successPayload: successPayload
        )
        pendingStyle = request
        let timeout = DispatchWorkItem { [weak self, weak request] in
            guard let request = request else { return }
            self?.finishStyle(request, error: "MAPBOX_STYLE_LOAD_TIMEOUT")
        }
        request.timeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 30, execute: timeout)
        mapView.mapboxMap.loadStyle(styleJSON) { [weak self, weak request] error in
            DispatchQueue.main.async {
                guard let request = request else { return }
                self?.finishStyle(request, error: error == nil ? nil : "MAPBOX_STYLE_LOAD_FAILED")
            }
        }
    }

    private func cancelCurrentDownload() {
        activeStylePackDownload?.cancel()
        activeTileRegionDownload?.cancel()
        activeStylePackDownload = nil
        activeTileRegionDownload = nil
        activeOfflineDownloadStore = nil
        activeOfflineManager = nil
    }

    func closeInternal() {
        sessionGeneration &+= 1
        // Reconnect Mapbox networking switched off by initializeOffline.
        OfflineSwitch.shared.isMapboxStackConnected = true
        resetRecenterAnimation()
        cancelPendingStyle()
        queuedOverlayToggles.removeAll()
        if let id = closeCallbackId {
            closeCallbackId = nil
            sendSuccess(["closed": true], callbackId: id)
        }
        let pending = sessionCallbacks
        sessionCallbacks.removeAll()
        streamCallbacks.removeAll()
        for (id, stream) in pending {
            if stream { releaseCallback(id) }
            else { sendError("MAPBOX_OPERATION_CANCELLED", callbackId: id) }
        }
        cancelCurrentDownload()
        markerIcons.cancelAll()
        offlineIcons.cancelAll()
        coverageSubscription?.cancel()
        coverageSubscription = nil
        compassSubscription?.cancel()
        compassSubscription = nil
        cancelables.forEach { $0.cancel() }
        cancelables.removeAll()
        // Detach immediately, even while SDK cancellation callbacks are draining.
        mapView?.isUserInteractionEnabled = false
        mapView?.removeFromSuperview()
        mapView?.camera.cancelAnimations()
        mapView?.gestures.panGestureRecognizer.removeTarget(self, action: #selector(pauseCameraFollowForGesture(_:)))
        mapView?.gestures.pinchGestureRecognizer.removeTarget(self, action: #selector(pauseCameraFollowForGesture(_:)))
        if let overlay = mapTouchOverlay {
            overlay.isUserInteractionEnabled = false
            for gesture in overlay.gestureRecognizers ?? [] {
                gesture.isEnabled = false
                gesture.removeTarget(self, action: nil)
                gesture.delegate = nil
                overlay.removeGestureRecognizer(gesture)
            }
            overlay.touchableRects.removeAll()
            overlay.coordinateView = nil
        }
        isMapTilting = false
        if let saved = savedWebViewAppearance {
            if webView.backgroundColor == UIColor.clear { webView.backgroundColor = saved.1 }
            if let scrollView = (webView as? WKWebView)?.scrollView,
               scrollView.backgroundColor == UIColor.clear {
                scrollView.backgroundColor = saved.2
            }
            if !webView.isOpaque { webView.isOpaque = saved.0 }
            savedWebViewAppearance = nil
        }
        trackingStatusCallbackId = nil
        headingLocationManager?.stopUpdatingLocation()
        headingLocationManager?.stopUpdatingHeading()
        headingLocationManager?.delegate = nil
        headingLocationManager = nil
        stopHeadingFollowMode()
        stopUserTracking()
        resetLocationFilter()
        annotations?.annotations.removeAll()
        clearBoundariesInternal()
        clearBoundaryDrawingInternal()
        lineAnnotationManager?.annotations.removeAll()
        if let mapView = mapView {
            let managerIds = [
                annotations?.id,
                boundaryAnnotationManager?.id,
                lineAnnotationManager?.id,
                boundaryDrawingLineAnnotationManager?.id,
                boundaryDrawingPointAnnotationManager?.id,
                boundaryDrawingPolygonAnnotationManager?.id
            ]
            for id in managerIds.compactMap({ $0 }) {
                mapView.annotations.removeAnnotationManager(withId: id)
            }
        }
        markers.removeAll()
        markerStyles.removeAll()
        pendingMarkerImages.removeAll()
        annotations = nil
        boundaryAnnotationManager = nil
        lineAnnotationManager = nil
        boundaryDrawingLineAnnotationManager = nil
        boundaryDrawingPointAnnotationManager = nil
        boundaryDrawingPolygonAnnotationManager = nil
        completedBoundaryDrawingPolygons.removeAll()
        pathAnnotations.removeAll()
        currentSegmentAnnotation = nil
        pathPoints.removeAll()
        isPathTrackingActive = false
        isPathTrackingPaused = false
        pathTrackingStartTime = 0
        pathPausedTotal = 0
        pathPauseStart = 0
        isPathVisible = true
        pathLineColor = "#FF0000"
        pathLineWidth = 3.0
        pathLineOpacity = 1.0
        pathGradientColors = nil
        pathSegments.removeAll()
        currentSegment.removeAll()
        waypointSelectedCallbackId = nil
        markerClickCallbackId = nil
        mapTapCallbackId = nil
        boundaryAreaCallbackId = nil
        offlineDownloadProgressCallbackId = nil
        compassCallbackId = nil
        lastCompassBearing = -1
        lastCompassVisible = false
        trackingStatusCallbackId = nil
        cancelCurrentDownload()
        isOfflineDownloading = false
        isUserLocationEnabled = false
        isUserTrackingEnabled = false
        isDeviceHeadingEnabled = false
        isHeadingFollowModeEnabled = false
        waypointSelectionEnabled = false
        autoAddWaypointMarker = false
        lastKeepCallbackOfflineTs = 0
        lastKeepCallbackWaypointTs = 0
        lastKeepCallbackMarkerTs = 0
        lastKeepCallbackMapTapTs = 0
        lastBoundaryDrawingTapTs = 0
        cancelables.removeAll()
        mapTouchOverlay?.removeFromSuperview()
        mapTouchOverlay = nil
        mapView?.removeFromSuperview()
        mapView = nil
        activeOfflineRegionStore = nil
        activeOfflineRegionId = nil
        offlineHome = nil
    }

    @objc private func closeFromButton() {
        closeInternal()
    }

    override func dispose() {
        stopStartupStyle()
        if Thread.isMainThread { closeInternal() }
        else { DispatchQueue.main.sync { self.closeInternal() } }
        super.dispose()
    }

    override func onAppTerminate() {
        stopStartupStyle()
        closeInternal()
        super.onAppTerminate()
    }

    override func onReset() {
        stopStartupStyle()
        closeInternal()
        super.onReset()
    }

    override func pluginInitialize() {
        super.pluginInitialize()
        // The plugin loads at app start (onload), so this runs even if no map is ever opened.
        clearLegacyTokenCache()
    }

    /// Erases the token cached by earlier releases. Keychain items survive app deletion,
    /// so this must not wait for a map to be initialized.
    private func clearLegacyTokenCache() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "com.outsystems.mapbox",
            kSecAttrAccount as String: "mapbox_access_token"
        ]
        SecItemDelete(query as CFDictionary)
    }

    private func getAccessToken() -> String {
        // The bundled public token is authoritative; never read a cached copy.
        let token = preferenceValue("MAPBOX_ACCESS_TOKEN").trimmingCharacters(in: .whitespacesAndNewlines)
        return MapboxSecurity.publicToken(token) ? token : ""
    }

    private func styleAllowed(_ style: String) -> Bool {
        let hosts = preferenceValue("MAPBOX_ALLOWED_STYLE_HOSTS")
        return MapboxSecurity.styleAllowed(style, hosts: hosts.isEmpty ? "api.mapbox.com" : hosts)
    }

    private func validInput(_ options: [String: Any], _ command: CDVInvokedUrlCommand) -> Bool {
        guard JSONSerialization.isValidJSONObject(options),
              let data = try? JSONSerialization.data(withJSONObject: options),
              data.count <= MapboxSecurity.maxInputBytes else {
            sendError("MAPBOX_INPUT_TOO_LARGE", command)
            return false
        }
        return true
    }

    private func preferenceValue(_ key: String) -> String {
        if let value = commandDelegate.settings[key] as? String, !value.isEmpty {
            return value == "__MAPBOX_ACCESS_TOKEN_NOT_SET__" ? "" : value
        }
        let lowerKey = key.lowercased()
        if let value = commandDelegate.settings[lowerKey] as? String, !value.isEmpty {
            return value == "__MAPBOX_ACCESS_TOKEN_NOT_SET__" ? "" : value
        }
        return ""
    }

    private func frameFromOptions(_ options: [String: Any]) -> CGRect {
        let scale = Double(UIScreen.main.scale)
        let x = doubleOption(options["x"], defaultValue: 0) / scale
        let y = doubleOption(options["y"], defaultValue: 0) / scale
        let width = doubleOption(
            options["width"],
            defaultValue: Double(webView.bounds.width) * scale
        ) / scale
        let height = doubleOption(
            options["height"],
            defaultValue: Double(webView.bounds.height) * scale
        ) / scale

        // Keep the map inside Metal's 16384 px texture limit and near the WebView.
        let maxSide = 16384 / scale
        func bounded(_ value: Double, _ lower: Double, _ upper: Double) -> CGFloat {
            CGFloat(min(max(value, lower), upper))
        }
        return CGRect(
            x: bounded(x, -maxSide, maxSide),
            y: bounded(y, -maxSide, maxSide),
            width: bounded(width, 1, maxSide),
            height: bounded(height, 1, maxSide)
        )
    }

    private func touchRectFromOptions(_ options: [String: Any]) -> CGRect {
        var x = doubleOption(options["x"], defaultValue: 0)
        var y = doubleOption(options["y"], defaultValue: 0)
        var width = doubleOption(options["width"], defaultValue: 0)
        var height = doubleOption(options["height"], defaultValue: 0)

        let scale = Double(UIScreen.main.scale)
        if scale > 1 {
            x /= scale
            y /= scale
            width /= scale
            height /= scale
        }

        let rect = CGRect(x: x, y: y, width: max(width, 0), height: max(height, 0))
        guard rect.width > 0, rect.height > 0 else { return .null }
        // Keep WebView-local points; convert the hit-test point at touch time.
        // Pre-clipping to the map frame would leave stale exclusions after resize.
        return rect
    }

    private func installMapTouchOverlay(in superview: UIView, frame: CGRect) {
        let overlay = MapTouchOverlayView(frame: frame)
        overlay.coordinateView = self.webView
        overlay.backgroundColor = UIColor.clear
        overlay.autoresizingMask = []

        let pan = UIPanGestureRecognizer(target: self, action: #selector(handleMapOverlayPan(_:)))
        pan.maximumNumberOfTouches = 1
        pan.delegate = self
        overlay.addGestureRecognizer(pan)

        let pinch = UIPinchGestureRecognizer(target: self, action: #selector(handleMapOverlayPinch(_:)))
        pinch.delegate = self
        overlay.addGestureRecognizer(pinch)

        let rotation = UIRotationGestureRecognizer(target: self, action: #selector(handleMapOverlayRotation(_:)))
        rotation.delegate = self
        overlay.addGestureRecognizer(rotation)

        let tilt = UIPanGestureRecognizer(target: self, action: #selector(handleMapOverlayTilt(_:)))
        tilt.minimumNumberOfTouches = 2
        tilt.maximumNumberOfTouches = 2
        tilt.delegate = self
        overlay.addGestureRecognizer(tilt)
        mapTiltRecognizer = tilt
        isMapTilting = false

        let tap = UITapGestureRecognizer(target: self, action: #selector(handleMapOverlayTap(_:)))
        tap.delegate = self
        overlay.addGestureRecognizer(tap)

        superview.addSubview(overlay)
        mapTouchOverlay = overlay
    }

    @objc private func handleMapOverlayPan(_ recognizer: UIPanGestureRecognizer) {
        pauseCameraFollowForGesture(recognizer)
        guard let mapView = mapView, let overlay = mapTouchOverlay else {
            return
        }

        // The map moves with one finger only. A second finger (tilt, pinch,
        // rotate) must not drag the map, and lifting it must not make it jump.
        if isMapTilting || recognizer.numberOfTouches > 1 {
            recognizer.setTranslation(.zero, in: overlay)
            return
        }

        if recognizer.state == .changed {
            let translation = recognizer.translation(in: overlay)
            let centerPoint = CGPoint(
                x: mapView.bounds.midX - translation.x,
                y: mapView.bounds.midY - translation.y
            )
            let center = mapView.mapboxMap.coordinate(for: centerPoint)

            mapView.mapboxMap.setCamera(to: CameraOptions(center: center))
            recognizer.setTranslation(.zero, in: overlay)
        }
    }

    @objc private func handleMapOverlayPinch(_ recognizer: UIPinchGestureRecognizer) {
        pauseCameraFollowForGesture(recognizer)
        guard let mapView = mapView else {
            return
        }

        if isMapTilting {
            recognizer.scale = 1
            return
        }

        if recognizer.state == .changed {
            let zoomDelta = log2(Double(recognizer.scale))
            // Zoom around the point between the fingers so it stays under them.
            mapView.mapboxMap.setCamera(to: CameraOptions(
                anchor: gestureAnchor(recognizer, in: mapView),
                zoom: mapView.cameraState.zoom + zoomDelta
            ))
            recognizer.scale = 1
        }
    }

    @objc private func handleMapOverlayRotation(_ recognizer: UIRotationGestureRecognizer) {
        guard let mapView = mapView else {
            return
        }

        if isMapTilting {
            recognizer.rotation = 0
            return
        }

        if recognizer.state == .changed {
            let deltaDegrees = Double(recognizer.rotation) * 180.0 / .pi
            // Rotate around the point between the fingers, not the map centre.
            mapView.mapboxMap.setCamera(to: CameraOptions(
                anchor: gestureAnchor(recognizer, in: mapView),
                bearing: mapView.cameraState.bearing - deltaDegrees
            ))
            recognizer.rotation = 0
        }
    }

    /// The midpoint between the fingers in map coordinates, or nil (map centre)
    /// when fewer than two fingers are down, so lifting one cannot jerk the map.
    private func gestureAnchor(_ recognizer: UIGestureRecognizer, in mapView: MapView) -> CGPoint? {
        guard recognizer.numberOfTouches >= 2 else { return nil }
        return recognizer.location(in: mapView)
    }

    @objc private func handleMapOverlayTilt(_ recognizer: UIPanGestureRecognizer) {
        guard let mapView = mapView, let overlay = mapTouchOverlay else {
            isMapTilting = false
            return
        }

        switch recognizer.state {
        case .began:
            isMapTilting = true
            recognizer.setTranslation(.zero, in: overlay)
        case .changed:
            // Dragging up tilts toward the horizon, dragging down flattens the map,
            // matching Android. The SDK clamps pitch to the camera bounds (max 85ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°).
            let deltaY = Double(recognizer.translation(in: overlay).y)
            let pitch = max(0, mapView.cameraState.pitch - deltaY * tiltDegreesPerPoint)
            mapView.mapboxMap.setCamera(to: CameraOptions(pitch: pitch))
            recognizer.setTranslation(.zero, in: overlay)
        default:
            isMapTilting = false
        }
    }

    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard gestureRecognizer === mapTiltRecognizer,
              let tilt = gestureRecognizer as? UIPanGestureRecognizer,
              let view = tilt.view,
              tilt.numberOfTouches == 2 else {
            return true
        }

        // Tilt only when the two fingers sit side by side (the line between them
        // is closer to horizontal than vertical) and move mostly up or down.
        // Anything else is a pinch or rotation.
        let first = tilt.location(ofTouch: 0, in: view)
        let second = tilt.location(ofTouch: 1, in: view)
        guard abs(first.y - second.y) < abs(first.x - second.x) else { return false }

        let velocity = tilt.velocity(in: view)
        return abs(velocity.y) > abs(velocity.x) * 2
    }

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        // A tilt never runs together with pinch or rotation, so tilting does not
        // also zoom or spin the map. Everything else may run together as before.
        if gestureRecognizer === mapTiltRecognizer || otherGestureRecognizer === mapTiltRecognizer {
            let other = gestureRecognizer === mapTiltRecognizer ? otherGestureRecognizer : gestureRecognizer
            return !(other is UIPinchGestureRecognizer || other is UIRotationGestureRecognizer)
        }
        return true
    }

    @objc private func handleMapOverlayTap(_ recognizer: UITapGestureRecognizer) {
        guard recognizer.state == .ended,
              let mapView = mapView,
              let overlay = mapTouchOverlay else {
            return
        }

        let overlayPoint = recognizer.location(in: overlay)
        let tapPoint = overlay.convert(overlayPoint, to: mapView)
        let coordinate = mapView.mapboxMap.coordinate(for: tapPoint)

        if isBoundaryDrawing {
            addBoundaryDrawingPoint(coordinate)
            return
        }

        if let markerId = hitMarkerAtScreenPoint(tapPoint, mapView: mapView) {
            sendKeepCallback(markerClickCallbackId, payload: [
                "type": markerType(for: markerId),
                "id": markerId,
                "isOnline": markerStyles[markerId]?.isOnline ?? true
            ])
            return
        }

        sendMapTap(coordinate)

        guard waypointSelectionEnabled else {
            return
        }

        var id = ""

        if autoAddWaypointMarker {
            id = String(Int(Date().timeIntervalSince1970 * 1000))
            addMarkerInternal(
                id: id,
                latitude: coordinate.latitude,
                longitude: coordinate.longitude
            )
        }

        let now = ProcessInfo.processInfo.systemUptime
        guard now - lastKeepCallbackWaypointTs >= callbackRateLimit else {
            return
        }

        lastKeepCallbackWaypointTs = now

        sendKeepCallback(waypointSelectedCallbackId, payload: [
            "type": "waypointSelected",
            "id": id,
            "latitude": coordinate.latitude,
            "longitude": coordinate.longitude
        ])
    }

    private func hitMarkerAtScreenPoint(_ tapPoint: CGPoint, mapView: MapView) -> String? {
        let markerWidth: CGFloat = 44
        let markerHeight: CGFloat = 48

        for (id, marker) in markers where markerStyles[id]?.badge == nil {
            let coordinate = marker.point.coordinates
            let markerPoint = mapView.mapboxMap.point(for: coordinate)
            let markerRect = CGRect(
                x: markerPoint.x - markerWidth / 2,
                y: markerPoint.y - markerHeight,
                width: markerWidth,
                height: markerHeight
            )

            if markerRect.contains(tapPoint) {
                return id
            }
        }

        return nil
    }

    func doubleOption(_ value: Any?, defaultValue: Double) -> Double {
        let parsed: Double?
        if let value = value as? Double {
            parsed = value
        } else if let value = value as? Float {
            parsed = Double(value)
        } else if let value = value as? Int {
            parsed = Double(value)
        } else if let value = value as? NSNumber {
            parsed = value.doubleValue
        } else if let value = value as? String {
            parsed = Double(value)
        } else {
            parsed = nil
        }

        // Strings such as "NaN" or "Infinity" parse to non-finite values that make
        // CALayer raise CALayerInvalidGeometry and terminate the app.
        guard let number = parsed, number.isFinite else {
            return defaultValue
        }
        return number
    }

    func boolOption(_ value: Any?, defaultValue: Bool) -> Bool {
        if let value = value as? Bool { return value }
        if let value = value as? String {
            if value.caseInsensitiveCompare("true") == .orderedSame { return true }
            if value.caseInsensitiveCompare("false") == .orderedSame { return false }
        }
        return defaultValue
    }

    /// Path line width in points: numeric or numeric string, > 0, capped at 30; otherwise 3.
    private func lineWidthOption(_ value: Any?) -> Double {
        let width = doubleOption(value, defaultValue: Double.nan)
        guard width.isFinite, width > 0 else { return 3.0 }
        return min(width, 30.0)
    }

    /// Path line opacity clamped to 0...1; missing or invalid falls back to fully opaque.
    private func lineOpacityOption(_ value: Any?) -> Double {
        let opacity = doubleOption(value, defaultValue: Double.nan)
        guard opacity.isFinite else { return 1.0 }
        return max(0.0, min(1.0, opacity))
    }

    private func stringOption(_ value: Any) -> String? {
        if let value = value as? String { return value }
        if let value = value as? Bool { return value ? "true" : "false" }
        if let value = value as? NSNumber { return value.stringValue }
        return nil
    }

    private func isValidLatitude(_ lat: Double) -> Bool {
        lat.isFinite && lat >= -90 && lat <= 90
    }

    private func isValidLongitude(_ lon: Double) -> Bool {
        lon.isFinite && lon >= -180 && lon <= 180
    }

    private func sanitizeError(contextMessage: String, error: Error) -> String {
        NSLog("MapboxPlugin: %@", contextMessage)
        return contextMessage
    }

    // Logs the detail for developers and returns only the code for the app.
    private func sanitizeError(code: String, detail: String?) -> String {
        if let detail = detail { NSLog("MapboxPlugin: %@ %@", code, detail) }
        return code
    }

    // The app receives only error codes. An error whose description is already a code (as the
    // validation helpers throw) keeps it; any other error becomes the fallback code.
    func errorCode(_ error: Error, fallback: String) -> String {
        let description = error.localizedDescription
        return description.range(of: "^MAPBOX_[A-Z0-9_]+$", options: .regularExpression) != nil
            ? description : fallback
    }

    /// The badge of addMarker, or nil when it is not valid.
    private func badgeOption(_ value: Any) -> MarkerBadge? {
        guard let badge = value as? [String: Any],
              let rawText = badge["text"] as? String else { return nil }
        let text = rawText.trimmingCharacters(in: .whitespacesAndNewlines)
        // Count UTF-16 units, as Java's String.length() does, so both platforms accept the same text.
        guard !text.isEmpty, text.utf16.count <= MarkerIcons.badgeMaxText else { return nil }
        // At most two lines, split by one "\n".
        guard !text.unicodeScalars.contains("\r"),
              text.unicodeScalars.filter({ $0 == "\n" }).count <= 1 else { return nil }
        func color(_ key: String, _ fallback: UIColor) -> UIColor? {
            guard let raw = badge[key], !(raw is NSNull) else { return fallback }
            guard let argb = argbColor(raw) else { return nil }
            return UIColor(red: CGFloat((argb >> 16) & 0xFF) / 255, green: CGFloat((argb >> 8) & 0xFF) / 255,
                           blue: CGFloat(argb & 0xFF) / 255, alpha: CGFloat((argb >> 24) & 0xFF) / 255)
        }
        guard let fill = color("backgroundColor", MarkerIcons.badgeDefaultFill),
              let textColor = color("textColor", MarkerIcons.badgeDefaultText),
              let border = color("borderColor", MarkerIcons.badgeDefaultBorder) else { return nil }
        return MarkerBadge(text: text, fill: fill, textColor: textColor, border: border)
    }

    private func colorOption(_ value: Any?, defaultColor: UIColor) -> UIColor {
        guard let rawValue = value as? String else {
            return defaultColor
        }

        var hex = rawValue.trimmingCharacters(in: .whitespacesAndNewlines)
        if hex.hasPrefix("#") {
            hex.removeFirst()
        }

        guard hex.count == 6 || hex.count == 8, let colorValue = UInt64(hex, radix: 16) else {
            return defaultColor
        }

        let red: CGFloat
        let green: CGFloat
        let blue: CGFloat
        let alpha: CGFloat

        if hex.count == 8 {
            red = CGFloat((colorValue & 0xff000000) >> 24) / 255
            green = CGFloat((colorValue & 0x00ff0000) >> 16) / 255
            blue = CGFloat((colorValue & 0x0000ff00) >> 8) / 255
            alpha = CGFloat(colorValue & 0x000000ff) / 255
        } else {
            red = CGFloat((colorValue & 0xff0000) >> 16) / 255
            green = CGFloat((colorValue & 0x00ff00) >> 8) / 255
            blue = CGFloat(colorValue & 0x0000ff) / 255
            alpha = 1
        }

        return UIColor(red: red, green: green, blue: blue, alpha: alpha)
    }

    private func makeWebViewTransparent() {
        let scrollView = (webView as? WKWebView)?.scrollView
        savedWebViewAppearance = (webView.isOpaque, webView.backgroundColor, scrollView?.backgroundColor)
        webView.isOpaque = false
        webView.backgroundColor = UIColor.clear
        scrollView?.backgroundColor = UIColor.clear
    }

    func sendSuccess(_ command: CDVInvokedUrlCommand) {
        let result = CDVPluginResult(status: CDVCommandStatus_OK)
        forgetCallback(command.callbackId)
        commandDelegate.send(result, callbackId: command.callbackId)
    }

    func sendSuccess(_ payload: [String: Any], _ command: CDVInvokedUrlCommand) {
        let result = CDVPluginResult(status: CDVCommandStatus_OK, messageAs: payload)
        forgetCallback(command.callbackId)
        commandDelegate.send(result, callbackId: command.callbackId)
    }

    func sendSuccess(_ payload: [String: Any], callbackId: String) {
        let result = CDVPluginResult(status: CDVCommandStatus_OK, messageAs: payload)
        forgetCallback(callbackId)
        commandDelegate.send(result, callbackId: callbackId)
    }

    private func sendNoResultKeepCallback(_ command: CDVInvokedUrlCommand) {
        let result: CDVPluginResult! = CDVPluginResult(status: CDVCommandStatus_NO_RESULT)
        result?.setKeepCallbackAs(true)
        commandDelegate.send(result, callbackId: command.callbackId)
    }

    func sendKeepCallback(_ callbackId: String?, payload: [String: Any]) {
        guard let callbackId = callbackId else {
            return
        }

        let result: CDVPluginResult! = CDVPluginResult(status: CDVCommandStatus_OK, messageAs: payload)
        result?.setKeepCallbackAs(true)
        commandDelegate.send(result, callbackId: callbackId)
    }

    func sendError(_ message: String, _ command: CDVInvokedUrlCommand) {
        let result = CDVPluginResult(status: CDVCommandStatus_ERROR, messageAs: message)
        forgetCallback(command.callbackId)
        commandDelegate.send(result, callbackId: command.callbackId)
    }

    func sendError(_ message: String, callbackId: String) {
        let result = CDVPluginResult(status: CDVCommandStatus_ERROR, messageAs: message)
        forgetCallback(callbackId)
        commandDelegate.send(result, callbackId: callbackId)
    }
}

private final class OfflineCoverageView: UIView {
    weak var map: MapView?
    var polygons: [Polygon] = []

    private struct XY {
        let x: Double
        let y: Double

        init(_ x: Double, _ y: Double) { self.x = x; self.y = y }

        init(_ position: CLLocationCoordinate2D, anchor: Double) {
            let u = position.longitude / 360
            x = u + (anchor - u).rounded()
            let latitude = min(85.0511, max(-85.0511, position.latitude))
            y = (1 - asinh(tan(latitude * Double.pi / 180)) / Double.pi) / 2
        }

        var coordinate: CLLocationCoordinate2D {
            let lon = x * 360
            return CLLocationCoordinate2D(latitude: atan(sinh(Double.pi * (1 - 2*y))) * 180 / Double.pi,
                                          longitude: lon - 360 * floor((lon + 180) / 360))
        }
    }

    // Intersect with the camera footprint before projecting to screen coordinates.
    private func clip(_ input: [XY], frame: [XY]) -> [XY] {
        var ring = input
        for i in frame.indices {
            guard var last = ring.last else { return [] }
            let a = frame[i], b = frame[(i + 1) % frame.count]
            func side(_ p: XY) -> Double {
                (b.x - a.x)*(p.y - a.y) - (b.y - a.y)*(p.x - a.x)
            }
            var before = side(last)
            var output: [XY] = []
            for current in ring {
                let after = side(current)
                if (before < 0) != (after < 0) {
                    let t = before / (before - after)
                    output.append(XY(last.x + t*(current.x - last.x), last.y + t*(current.y - last.y)))
                }
                if after >= 0 { output.append(current) }
                last = current
                before = after
            }
            ring = output
        }
        return ring
    }

    override func draw(_ rect: CGRect) {
        guard let context = UIGraphicsGetCurrentContext() else { return }
        context.setFillColor(UIColor.white.cgColor)
        context.fill(bounds)
        guard let map = map, bounds.width > 1, bounds.height > 1 else { return }
        let anchor = map.cameraState.center.longitude / 360
        let w = bounds.width - 0.1, h = bounds.height - 0.1
        let corners = [CGPoint(x: 0.1, y: 0.1), CGPoint(x: w, y: 0.1),
                       CGPoint(x: w, y: h), CGPoint(x: 0.1, y: h)]
        let footprint = corners.map { XY(map.mapboxMap.coordinate(for: $0), anchor: anchor) }
        context.setBlendMode(.clear)
        // Each independent clear adds coverage without cancelling overlapping regions.
        for polygon in polygons {
            let path = CGMutablePath()
            var valid = true
            for ring in polygon.coordinates {
                guard let first = ring.first else { continue }
                let origin = XY(first, anchor: anchor).x
                let projected = ring.map { XY($0, anchor: origin) }
                for (index, point) in clip(projected, frame: footprint).enumerated() {
                    let p = map.mapboxMap.point(for: point.coordinate)
                    guard p.x.isFinite, p.y.isFinite, !(p.x == -1 && p.y == -1) else { valid = false; break }
                    if index == 0 { path.move(to: p) } else { path.addLine(to: p) }
                }
                path.closeSubpath()
            }
            if valid {
                context.addPath(path)
                context.drawPath(using: .eoFill)
            }
        }
    }
}

private class MapTouchOverlayView: UIView {
    var touchableRects: [CGRect] = []
    weak var coordinateView: UIView?

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        guard super.point(inside: point, with: event) else { return false }
        guard let coordinateView = coordinateView else { return false }
        let webViewPoint = convert(point, to: coordinateView)

        for rect in touchableRects {
            if rect.contains(webViewPoint) {
                return false
            }
        }

        return true
    }
}

private struct MarkerStyle {
    static let `default` = MarkerStyle(color: MarkerIcons.defaultPinColor, isFind: false, imageUrl: nil)

    let color: UIColor
    let isFind: Bool
    let imageUrl: String?
    var photo = false
    /// False for a marker created on the device that has not been synced to the backend yet.
    var isOnline = true
    /// False for a private Find or Waypoint: drawn as a lock tile, image never loaded.
    var isPublic = true
    /// Drawn as the classic red teardrop (offline or plain location pin without an image).
    var classicPin = false
    /// Set for a badge marker: a round label that taps pass through.
    var badge: MarkerBadge?
}

private struct MarkerBadge {
    let text: String
    let fill: UIColor
    let textColor: UIColor
    let border: UIColor
}
