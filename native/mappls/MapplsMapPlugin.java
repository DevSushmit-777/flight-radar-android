package com.entertainstudio.trackbharat;

import android.graphics.Color;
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
 * Any failure resolves { ok: false } so the web layer keeps its
 * OpenStreetMap fallback tiles instead of a blank map.
 */
@CapacitorPlugin(name = "MapplsMap")
public class MapplsMapPlugin extends Plugin {

    // JS camera zoom uses 512px-tile Web-Mercator (world =
    // 512 * 2^zoom), the same convention as Mapbox-derived SDKs,
    // so the offset should be 0. Verify on device: if markers sit
    // at exactly half/double scale vs the basemap, set ±1 here.
    private static final double ZOOM_OFFSET = 0.0;

    private MapView mapView;
    private MapplsMap map;
    private double pendingLat = 21.0;
    private double pendingLon = 78.0;
    private double pendingZoom = 5.0;
    private boolean hasPending = false;

    @PluginMethod
    public void start(PluginCall call) {
        final double lat = call.getDouble("lat", 21.0);
        final double lon = call.getDouble("lon", 78.0);
        final double zoom = call.getDouble("zoom", 5.0);
        getActivity().runOnUiThread(() -> {
            try {
                if (mapView == null) {
                    WebView webView = getBridge().getWebView();
                    ViewGroup parent = (ViewGroup) webView.getParent();
                    if (parent == null) {
                        resolveOk(call, false);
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
                            map = mapplsMap;
                            applyCamera(
                                    hasPending ? pendingLat : lat,
                                    hasPending ? pendingLon : lon,
                                    hasPending ? pendingZoom : zoom);
                        }
                        @Override
                        public void onMapError(int code, String message) {
                        }
                    });
                } else {
                    mapView.setVisibility(android.view.View.VISIBLE);
                }
                applyCamera(lat, lon, zoom);
                resolveOk(call, true);
            } catch (Throwable t) {
                // Missing/invalid config or SDK failure: web
                // fallback tiles stay on screen.
                resolveOk(call, false);
            }
        });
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
                    mapView.setVisibility(android.view.View.GONE);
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

    private void resolveOk(PluginCall call, boolean ok) {
        JSObject ret = new JSObject();
        ret.put("ok", ok);
        call.resolve(ret);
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
    protected void handleOnDestroy() {
        if (mapView != null) {
            try { mapView.onDestroy(); } catch (Throwable ignored) { }
            mapView = null;
            map = null;
        }
        super.handleOnDestroy();
    }
}
