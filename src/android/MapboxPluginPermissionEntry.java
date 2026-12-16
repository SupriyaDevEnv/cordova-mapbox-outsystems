package com.outsystems.mapbox;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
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
    private boolean previousDenialBlockedPrompt;
    private AlertDialog locationSettingsDialog;

    @Override
    public boolean execute(String action, JSONArray args, CallbackContext callbackContext) {
        if (!requiresLocationPermission(action) || hasLocationPermission()) {
            return super.execute(action, args, callbackContext);
        }

        if ("moveToCurrentLocation".equals(action)) {
            if (args.optJSONObject(0) != null && args.optJSONObject(0).optBoolean("automatic", false)) {
                callbackContext.error("MAPBOX_LOCATION_PERMISSION_DENIED");
                return true;
            }
            cordova.getActivity().runOnUiThread(() -> {
                if (hasLocationPermission()) {
                    super.execute(action, args, callbackContext);
                } else if (previousDenialBlockedPrompt && !locationPermissionRequestInFlight) {
                    offerLocationSettings();
                    callbackContext.error("MAPBOX_LOCATION_PERMISSION_DENIED");
                } else {
                    queueLocationAction(action, args, callbackContext);
                }
            });
            return true;
        }
        return queueLocationAction(action, args, callbackContext);
    }

    private void offerLocationSettings() {
        Activity activity = cordova.getActivity();
        if (activity.isFinishing() || activity.isDestroyed() || locationSettingsDialog != null) return;
        Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", activity.getPackageName(), null));
        locationSettingsDialog = new AlertDialog.Builder(activity)
            .setTitle("Allow location access?")
            .setMessage("Allow location in app settings to center the map on your position.")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Open Settings", (dialog, which) -> {
                if (settings.resolveActivity(activity.getPackageManager()) != null) activity.startActivity(settings);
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
            || "moveToCurrentLocation".equals(action)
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

        previousDenialBlockedPrompt = !granted && grantResults.length > 0
            && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
            && !cordova.getActivity().shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
            && !cordova.getActivity().shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION);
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
