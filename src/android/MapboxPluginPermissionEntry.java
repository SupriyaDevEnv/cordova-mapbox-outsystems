package com.outsystems.mapbox;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;

import org.apache.cordova.CallbackContext;
import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;

/**
 * Adds a first-run runtime location permission flow in front of the existing
 * MapboxPluginEntry implementation. Location-dependent Cordova actions are
 * queued while Android shows the native permission dialog and are resumed
 * automatically after the user grants permission.
 */
public class MapboxPluginPermissionEntry extends MapboxPluginEntry {
    private static final int LOCATION_PERMISSION_REQUEST_CODE = 7341;

    private final List<PendingAction> pendingLocationActions = new ArrayList<>();
    private volatile boolean locationPermissionRequestInFlight = false;
    private AlertDialog locationSettingsDialog;

    @Override
    public boolean execute(String action, JSONArray args, CallbackContext callbackContext) {
        if ("moveToCurrentLocation".equals(action)) {
            boolean automatic = args.optJSONObject(0) != null && args.optJSONObject(0).optBoolean("automatic", false);
            cordova.getActivity().runOnUiThread(() -> {
                if (!automatic && recenterOfflineIfActive(callbackContext)) return;
                String problem = locationServiceProblem();
                if (problem == null) {
                    super.execute(action, args, callbackContext);
                } else if (!automatic && locationPermissionRequestInFlight) {
                    queueLocationAction(action, args, callbackContext);
                } else {
                    // Record the unavailable state even if Android missed the provider broadcast.
                    publishLocationAvailability();
                    if (!automatic) offerLocationSettings("MAPBOX_LOCATION_PERMISSION_DENIED".equals(problem));
                    callbackContext.error(problem);
                }
            });
            return true;
        }
        if (!requiresLocationPermission(action) || hasLocationPermission()) {
            return super.execute(action, args, callbackContext);
        }
        return queueLocationAction(action, args, callbackContext);
    }

    private void offerLocationSettings(boolean needsPermission) {
        Activity activity = cordova.getActivity();
        if (activity.isFinishing() || activity.isDestroyed() || locationSettingsDialog != null) return;
        Intent settings = needsPermission
            ? new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", activity.getPackageName(), null))
            : new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS);
        locationSettingsDialog = new AlertDialog.Builder(activity)
            .setTitle(needsPermission ? "Allow location access?" : "Turn on location?")
            .setMessage(needsPermission ? "Allow location in app settings to center the map on your position."
                : "Turn on device location to center the map on your position.")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Open Settings", (dialog, which) -> {
                try { activity.startActivity(settings); }
                catch (android.content.ActivityNotFoundException unavailable) {
                    activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
                }
            }).create();
        locationSettingsDialog.setOnDismissListener(dialog -> locationSettingsDialog = null);
        locationSettingsDialog.show();
    }

    private boolean queueLocationAction(String action, JSONArray args, CallbackContext callbackContext) {
        synchronized (pendingLocationActions) {
            if (pendingLocationActions.size() >= 32 || args.toString().length() > MapboxSecurity.MAX_INPUT_CHARS) {
                callbackContext.error("MAPBOX_TOO_MANY_LOCATION_REQUESTS");
                return true;
            }
            pendingLocationActions.add(new PendingAction(action, args, callbackContext));
        }

        requestLocationPermissionIfNeeded();
        return true;
    }

    private boolean requiresLocationPermission(String action) {
        return "enableUserLocation".equals(action)
            || "setDeviceHeadingEnabled".equals(action)
            || "setUserTrackingEnabled".equals(action)
            || "startPathTracking".equals(action)
            || "registerLocationAccuracyCallback".equals(action);
    }


    @Override
    protected void requestInitialLocationPermission() {
        // Never queue map initialization behind the permission dialog.
        if (!hasLocationPermission()) requestLocationPermissionIfNeeded();
    }

    private void requestLocationPermissionIfNeeded() {
        synchronized (pendingLocationActions) {
            if (locationPermissionRequestInFlight) {
                return;
            }
            locationPermissionRequestInFlight = true;
        }

        try {
            cordova.requestPermissions(
                this,
                LOCATION_PERMISSION_REQUEST_CODE,
                new String[] {
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                }
            );
        } catch (RuntimeException unavailable) {
            // A host unable to display the dialog can still render the map.
            finishLocationPermissionRequest(false);
        }
    }

    @Override
    public void onRequestPermissionResult(
        int requestCode,
        String[] permissions,
        int[] grantResults
    ) throws JSONException {
        if (requestCode != LOCATION_PERMISSION_REQUEST_CODE) {
            super.onRequestPermissionResult(requestCode, permissions, grantResults);
            return;
        }

        boolean granted = false;
        for (int result : grantResults) {
            if (result == PackageManager.PERMISSION_GRANTED) {
                granted = true;
                break;
            }
        }

        finishLocationPermissionRequest(granted);
        cordova.getActivity().runOnUiThread(this::publishLocationAvailability);
    }

    private void finishLocationPermissionRequest(boolean granted) {
        List<PendingAction> actions;
        synchronized (pendingLocationActions) {
            locationPermissionRequestInFlight = false;
            actions = new ArrayList<>(pendingLocationActions);
            pendingLocationActions.clear();
        }
        if (!granted) {
            for (PendingAction action : actions) {
                action.callbackContext.error("MAPBOX_LOCATION_PERMISSION_DENIED");
            }
            return;
        }

        for (PendingAction action : actions) {
            super.execute(action.action, action.args, action.callbackContext);
        }
    }

    @Override
    protected void cancelPendingLocationActions() {
        if (locationSettingsDialog != null) locationSettingsDialog.dismiss();
        synchronized (pendingLocationActions) {
            for (PendingAction action : pendingLocationActions) {
                action.callbackContext.error("MAPBOX_LOCATION_REQUEST_CANCELLED");
            }
            pendingLocationActions.clear();
        }
    }

    private static final class PendingAction {
        private final String action;
        private final JSONArray args;
        private final CallbackContext callbackContext;

        private PendingAction(
            String action,
            JSONArray args,
            CallbackContext callbackContext
        ) {
            this.action = action;
            this.args = args;
            this.callbackContext = callbackContext;
        }
    }
}
