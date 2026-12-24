package com.entertainstudio.trackbharat;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.FrameLayout;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.mappls.sdk.maps.MapView;
import com.mappls.sdk.maps.MapplsMap;
import com.mappls.sdk.maps.OnMapReadyCallback;
import com.mappls.sdk.maps.camera.CameraUpdateFactory;
import com.mappls.sdk.maps.geometry.LatLng;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Mappls (MapmyIndia) native basemap for the Play build.
 *
 * The native MapView is inserted BEHIND the Capacitor WebView;
 * the web UI makes itself transparent (mapplsNative.ts) and
 * drives the camera, so plane markers/trails stay in the DOM
 * overlay with unchanged projection. The SDK's own Mappls logo
 * and copyright stay visible, as Mappls terms require — never
 * hide them.
 *
 * Auth comes from the owner's <appId>.a.conf / <appId>.a.olf
 * config files (package + upload-key SHA-256 bound), injected
 * in CI from GitHub secrets; they are never committed.
 *
 * start() resolves only when the SDK reports onMapReady
 * ({ ok: true }) or fails ({ ok: false, stage, code, message })
 * so the web layer can show the real diagnostic instead of a
 * generic "could not start". Stages: init (SDK initialise),
 * create (MapView construction/lifecycle), map-error
 * (onMapError from the SDK, code = SDK error code), timeout
 * (neither callback within 20s), no-parent.
 */
@CapacitorPlugin(name = "MapplsMap")
public class MapplsMapPlugin extends Plugin {

    private static final String TAG = "TrackBharatMappls";
    private static final long START_TIMEOUT_MS = 20_000;

    // JS camera zoom uses 512px-tile Web-Mercator (world =
    // 512 * 2^zoom), the same convention as Mapbox-derived SDKs,
    // so the offset should be 0. Verify on device: if markers sit
    // at exactly half/double scale vs the basemap, set ±1 here.
    private static final double ZOOM_OFFSET = 0.0;

    private MapView mapView;
    private MapplsMap map;
    private boolean ready = false;
    private boolean failed = false;
    private final List<PluginCall> pendingStarts = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable startTimeout;
    private double pendingLat = 21.0;
    private double pendingLon = 78.0;
    private double pendingZoom = 5.0;
    private boolean hasPending = false;

    /**
     * Initialise the Mappls SDK before any MapView exists.
     * Mappls docs: "You cannot use the Mappls Map Mobile SDK
     * without these function calls" — Mappls.getInstance(context)
     * must run before using the map; creating a MapView first
     * throws. Called reflectively so the build still compiles if
     * a future SDK renames/removes the entry point (config-file
     * auth may then auto-initialise); a present-but-throwing
     * getInstance is a real failure and is reported.
     */
    private void initSdk() throws Exception {
        Context ctx = getActivity().getApplicationContext();
        Class<?> cls;
        try {
            cls = Class.forName("com.mappls.sdk.maps.Mappls");
        } catch (ClassNotFoundException e) {
            Log.w(TAG, "Mappls.getInstance class absent; relying on config-file auto-init");
            return;
        }
        Method m = cls.getMethod("getInstance", Context.class);
        m.invoke(null, ctx);
        Log.i(TAG, "Mappls.getInstance() done");
    }

    @PluginMethod
    public void start(PluginCall call) {
        final double lat = call.getDouble("lat", 21.0);
        final double lon = call.getDouble("lon", 78.0);
        final double zoom = call.getDouble("zoom", 5.0);
        getActivity().runOnUiThread(() -> {
            applyCamera(lat, lon, zoom);
            if (ready && mapView != null) {
                mapView.setVisibility(View.VISIBLE);
                resolveResult(call, true, "ready", null, null);
                return;
            }
            pendingStarts.add(call);
            if (mapView != null && !failed) {
                // Creation already in flight; the ready/error/
                // timeout callback resolves every pending call.
                return;
            }
            // First attempt, or retry after a failure: tear any
            // dead MapView down so retry really retries.
            teardownMapView();
            failed = false;

            String stage = "init";
            try {
                initSdk();
                stage = "create";
                WebView webView = getBridge().getWebView();
                ViewGroup parent = (ViewGroup) webView.getParent();
                if (parent == null) {
                    failPending("no-parent", null, "WebView has no parent view");
                    return;
                }
                mapView = new MapView(getActivity());
                mapView.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                // Behind the WebView; the WebView goes
                // transparent so only UI chrome + markers
                // paint over the native map.
                parent.addView(mapView, 0);
                webView.setBackgroundColor(Color.TRANSPARENT);
                mapView.onCreate(null);
                mapView.onStart();
                mapView.onResume();
                mapView.getMapAsync(new OnMapReadyCallback() {
                    @Override
                    public void onMapReady(MapplsMap mapplsMap) {
                        Log.i(TAG, "onMapReady");
                        map = mapplsMap;
                        ready = true;
                        failed = false;
                        applyCamera(pendingLat, pendingLon, pendingZoom);
                        resolvePending(true, "ready", null, null);
                    }
                    @Override
                    public void onMapError(int code, String message) {
                        Log.e(TAG, "onMapError code=" + code + " message=" + message);
                        ready = false;
                        failed = true;
                        failPending("map-error", String.valueOf(code), message);
                    }
                });
                armStartTimeout();
            } catch (Throwable t) {
                Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                Log.e(TAG, "start failed at stage=" + stage, cause);
                ready = false;
                failed = true;
                failPending(stage, cause.getClass().getSimpleName(),
                        String.valueOf(cause.getMessage()));
            }
        });
    }

    private void armStartTimeout() {
        cancelStartTimeout();
        startTimeout = () -> {
            if (!ready && !pendingStarts.isEmpty()) {
                Log.e(TAG, "start timed out waiting for onMapReady/onMapError");
                failed = true;
                failPending("timeout", null,
                        "No onMapReady/onMapError within " + (START_TIMEOUT_MS / 1000) + "s");
            }
        };
        handler.postDelayed(startTimeout, START_TIMEOUT_MS);
    }

    private void cancelStartTimeout() {
        if (startTimeout != null) {
            handler.removeCallbacks(startTimeout);
            startTimeout = null;
        }
    }

    private void resolvePending(boolean ok, String stage, String code, String message) {
        cancelStartTimeout();
        List<PluginCall> calls = new ArrayList<>(pendingStarts);
        pendingStarts.clear();
        for (PluginCall c : calls) resolveResult(c, ok, stage, code, message);
    }

    private void failPending(String stage, String code, String message) {
        resolvePending(false, stage, code, message);
    }

    private void resolveResult(PluginCall call, boolean ok, String stage,
                               String code, String message) {
        JSObject ret = new JSObject();
        ret.put("ok", ok);
        ret.put("stage", stage);
        if (code != null) ret.put("code", code);
        if (message != null) ret.put("message", message);
        call.resolve(ret);
    }

    private void teardownMapView() {
        cancelStartTimeout();
        if (mapView != null) {
            try {
                ViewGroup parent = (ViewGroup) mapView.getParent();
                if (parent != null) parent.removeView(mapView);
            } catch (Throwable ignored) { }
            try { mapView.onPause(); } catch (Throwable ignored) { }
            try { mapView.onStop(); } catch (Throwable ignored) { }
            try { mapView.onDestroy(); } catch (Throwable ignored) { }
            mapView = null;
            map = null;
            ready = false;
        }
    }

    @PluginMethod
    public void setCamera(PluginCall call) {
        final double lat = call.getDouble("lat", pendingLat);
        final double lon = call.getDouble("lon", pendingLon);
        final double zoom = call.getDouble("zoom", pendingZoom);
        getActivity().runOnUiThread(() -> {
            try {
                applyCamera(lat, lon, zoom);
            } catch (Throwable ignored) {
                // Next frame retries.
            }
            call.resolve();
        });
    }

    @PluginMethod
    public void stop(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            try {
                if (mapView != null) {
                    mapView.setVisibility(View.GONE);
                }
                WebView webView = getBridge().getWebView();
                webView.setBackgroundColor(Color.parseColor("#071018"));
            } catch (Throwable ignored) {
            }
            call.resolve();
        });
    }

    private void applyCamera(double lat, double lon, double zoom) {
        pendingLat = lat;
        pendingLon = lon;
        pendingZoom = zoom;
        hasPending = true;
        if (map != null) {
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(
                    new LatLng(lat, lon), zoom + ZOOM_OFFSET));
        }
    }

    @Override
    protected void handleOnStart() {
        super.handleOnStart();
        if (mapView != null) {
            try { mapView.onStart(); } catch (Throwable ignored) { }
        }
    }

    @Override
    protected void handleOnResume() {
        super.handleOnResume();
        if (mapView != null) {
            try { mapView.onResume(); } catch (Throwable ignored) { }
        }
    }

    @Override
    protected void handleOnPause() {
        if (mapView != null) {
            try { mapView.onPause(); } catch (Throwable ignored) { }
        }
        super.handleOnPause();
    }

    @Override
    protected void handleOnStop() {
        if (mapView != null) {
            try { mapView.onStop(); } catch (Throwable ignored) { }
        }
        super.handleOnStop();
    }

    @Override
    protected void handleOnDestroy() {
        teardownMapView();
        super.handleOnDestroy();
    }
}
