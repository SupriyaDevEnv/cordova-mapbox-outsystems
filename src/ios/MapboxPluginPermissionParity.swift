import Foundation
import CoreLocation
import UIKit
import MapboxMaps

/// Adds a first-run location authorization flow in front of MapboxPluginParity.
/// Location-dependent Cordova actions are queued while iOS shows the native
/// permission dialog and are resumed automatically after the user grants access.
@objc(MapboxPluginPermissionParity)
class MapboxPluginPermissionParity: MapboxPluginParity {
    private enum PendingLocationAction {
        case enableUserLocation(CDVInvokedUrlCommand)
        case setDeviceHeadingEnabled(CDVInvokedUrlCommand)
        case setHeadingFollowMode(CDVInvokedUrlCommand)
        case setUserTrackingEnabled(CDVInvokedUrlCommand)
        case moveToCurrentLocation(CDVInvokedUrlCommand)
        case startPathTracking(CDVInvokedUrlCommand)
    }

    private let permissionLocationManager = CLLocationManager()
    private var pendingLocationActions: [PendingLocationAction] = []
    private var locationPermissionRequestInFlight = false
    private var availabilityCallback: String?
    private var lastAvailability: Bool?
    private weak var locationSettingsDialog: UIAlertController?

    private func offerLocationSettings(servicesEnabled: Bool) {
        guard let presenter = mapView?.window?.rootViewController,
              presenter.presentedViewController == nil, locationSettingsDialog == nil,
              let url = URL(string: UIApplication.openSettingsURLString) else { return }
        let alert = UIAlertController(title: servicesEnabled ? "Allow location access?" : "Turn on Location Services?",
            message: servicesEnabled ? "Allow location in app settings to center the map on your position."
                : "In Settings, go to Privacy & Security → Location Services and turn on Location Services.",
            preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "Cancel", style: .cancel))
        alert.addAction(UIAlertAction(title: "Open Settings", style: .default) { _ in
            UIApplication.shared.open(url)
        })
        locationSettingsDialog = alert
        presenter.present(alert, animated: true)
    }

    @objc(registerLocationAvailabilityCallback:)
    func registerLocationAvailabilityCallback(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runForSession {
            guard self.mapView != nil else {
                self.sendError("MAPBOX_MAP_NOT_INITIALIZED", command)
                return
            }
            self.availabilityCallback = command.callbackId
            self.lastAvailability = nil
            self.permissionLocationManager.delegate = self
            self.publishLocationAvailability()
        }
    }

    override func pluginInitialize() {
        super.pluginInitialize()
        NotificationCenter.default.addObserver(self, selector: #selector(locationAppResumed(_:)),
            name: UIApplication.didBecomeActiveNotification, object: nil)
    }

    @objc private func locationAppResumed(_ notification: Notification) {
        if availabilityCallback != nil { publishLocationAvailability() }
    }

    private func publishLocationAvailability() {
        guard mapView != nil else { return }
        let status = permissionLocationManager.authorizationStatus
        let available = (status == .authorizedAlways || status == .authorizedWhenInUse)
            && CLLocationManager.locationServicesEnabled()
        guard available != lastAvailability else { return }
        lastAvailability = available
        guard let id = availabilityCallback else { return }
        sendKeepCallback(id, payload: ["available": available])
    }

    @objc(enableUserLocation:)
    override func enableUserLocation(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runWhenLocationAuthorized(.enableUserLocation(command))
    }

    @objc(setDeviceHeadingEnabled:)
    override func setDeviceHeadingEnabled(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runWhenLocationAuthorized(.setDeviceHeadingEnabled(command))
    }

    @objc(setHeadingFollowMode:)
    override func setHeadingFollowMode(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runWhenLocationAuthorized(.setHeadingFollowMode(command))
    }

    @objc(setUserTrackingEnabled:)
    override func setUserTrackingEnabled(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runWhenLocationAuthorized(.setUserTrackingEnabled(command))
    }

    @objc(moveToCurrentLocation:)
    override func moveToCurrentLocation(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runWhenLocationAuthorized(.moveToCurrentLocation(command))
    }

    @objc(startPathTracking:)
    override func startPathTracking(command: CDVInvokedUrlCommand) {
        rememberCommand(command)
        runWhenLocationAuthorized(.startPathTracking(command))
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        guard manager === permissionLocationManager else {
            return
        }

        let status = manager.authorizationStatus
        publishLocationAvailability()
        if status == .notDetermined {
            return
        }

        locationPermissionRequestInFlight = false
        let actions = pendingLocationActions
        pendingLocationActions.removeAll()

        if status == .authorizedWhenInUse || status == .authorizedAlways {
            for action in actions {
                resume(action)
            }
        } else {
            for action in actions {
                fail(action, message: "MAPBOX_LOCATION_PERMISSION_DENIED")
            }
        }
    }

    override func closeInternal() {
        locationSettingsDialog?.dismiss(animated: false)
        availabilityCallback = nil
        lastAvailability = nil
        for action in pendingLocationActions {
            fail(action, message: "MAPBOX_LOCATION_REQUEST_CANCELLED")
        }
        pendingLocationActions.removeAll()
        // An outstanding system dialog survives map replacement.
        if !locationPermissionRequestInFlight { permissionLocationManager.delegate = nil }
        super.closeInternal()
    }

    override func requestInitialLocationPermission() {
        permissionLocationManager.delegate = self
        guard permissionLocationManager.authorizationStatus == .notDetermined,
              !locationPermissionRequestInFlight else { return }
        locationPermissionRequestInFlight = true
        permissionLocationManager.requestWhenInUseAuthorization()
    }

    private func runWhenLocationAuthorized(_ action: PendingLocationAction) {
        runForSession {
            if case .moveToCurrentLocation(let command) = action {
                let options = command.argument(at: 0) as? [String: Any]
                if options?["automatic"] as? Bool != true && self.recenterOfflineIfActive(command) { return }
            }
            self.permissionLocationManager.delegate = self
            let status = self.permissionLocationManager.authorizationStatus

            if status == .authorizedWhenInUse || status == .authorizedAlways {
                if case .moveToCurrentLocation(let command) = action,
                   !CLLocationManager.locationServicesEnabled() {
                    let options = command.argument(at: 0) as? [String: Any]
                    if options?["automatic"] as? Bool != true {
                        self.offerLocationSettings(servicesEnabled: false)
                    }
                    self.fail(action, message: "MAPBOX_LOCATION_DISABLED")
                    return
                }
                self.resume(action)
                return
            }

            if case .moveToCurrentLocation(let command) = action {
                let options = command.argument(at: 0) as? [String: Any]
                if options?["automatic"] as? Bool == true {
                    self.fail(action, message: "MAPBOX_LOCATION_PERMISSION_DENIED")
                    return
                }
                if status == .denied, let view = self.mapView {
                    DispatchQueue.global(qos: .userInitiated).async {
                        let servicesEnabled = CLLocationManager.locationServicesEnabled()
                        DispatchQueue.main.async { [weak self, weak view] in
                            guard let self = self, let view = view, self.mapView === view,
                                  self.permissionLocationManager.authorizationStatus == .denied else { return }
                            self.offerLocationSettings(servicesEnabled: servicesEnabled)
                        }
                    }
                }
            }
            if status == .denied || status == .restricted {
                self.fail(action, message: "MAPBOX_LOCATION_PERMISSION_DENIED")
                return
            }

            guard self.pendingLocationActions.count < 32 else {
                self.fail(action, message: "MAPBOX_TOO_MANY_LOCATION_REQUESTS"); return
            }
            self.pendingLocationActions.append(action)
            self.requestInitialLocationPermission()
        }
    }

    private func resume(_ action: PendingLocationAction) {
        switch action {
        case .enableUserLocation(let command):
            super.enableUserLocation(command: command)
        case .setDeviceHeadingEnabled(let command):
            super.setDeviceHeadingEnabled(command: command)
        case .setHeadingFollowMode(let command):
            super.setHeadingFollowMode(command: command)
        case .setUserTrackingEnabled(let command):
            super.setUserTrackingEnabled(command: command)
        case .moveToCurrentLocation(let command):
            super.moveToCurrentLocation(command: command)
        case .startPathTracking(let command):
            super.startPathTracking(command: command)
        }
    }

    private func fail(_ action: PendingLocationAction, message: String) {
        let callbackId: String
        switch action {
        case .enableUserLocation(let command),
             .setDeviceHeadingEnabled(let command),
             .setHeadingFollowMode(let command),
             .setUserTrackingEnabled(let command),
             .moveToCurrentLocation(let command),
             .startPathTracking(let command):
            callbackId = command.callbackId
        }

        let result = CDVPluginResult(
            status: CDVCommandStatus_ERROR,
            messageAs: message
        )
        forgetCallback(callbackId)
        commandDelegate.send(result, callbackId: callbackId)
    }
}
