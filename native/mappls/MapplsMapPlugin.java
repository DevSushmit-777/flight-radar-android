package com.entertainstudio.trackbharat;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.SurfaceView;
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
import com.mappls.sdk.maps.MapplsMapOptions;
import com.mappls.sdk.maps.OnMapReadyCallback;
import com.mappls.sdk.maps.Style;
import com.mappls.sdk.maps.camera.CameraPosition;
import com.mappls.sdk.maps.camera.CameraUpdateFactory;
import com.mappls.sdk.maps.geometry.LatLng;
import com.mappls.sdk.maps.style.OnStyleLoadListener;
import com.mappls.sdk.maps.style.model.MapplsStyle;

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
 * Black-map fix (device report 2026-12-24, 1.0.108): the web UI
 * was visible with Mappls attribution but the basemap area was
 * solid black and no error showed. Two causes, both fixed here:
 *
 * 1. Style never loaded/awaited. onMapReady only means the map
 *    object exists — it is NOT proof a style/tiles painted.
 *    The previous code resolved start() on onMapReady + 700ms
 *    and revealed whatever surface existed (black). Now the
 *    account's default Mappls style is loaded explicitly via
 *    setMapplsStyle(name, OnStyleLoadListener) and start()
 *    resolves only on onStyleLoaded (or the MapView
 *    did-finish-loading-style callback). A style failure fails
 *    start() with stage "style"/"style-load" so the web layer
 *    shows "Map unavailable / Error: style…" with Retry instead
 *    of silently showing black.
 *
 * 2. Surface compositing. The default MapView renders into a
 *    SurfaceView/GL surface; behind a transparent WebView that
 *    composites as opaque black on several Android/OEM
 *    WebViews (forcing LAYER_TYPE_HARDWARE on the WebView made
 *    it worse). The map is now created with
 *    MapplsMapOptions.textureMode(true) so it renders into a
 *    TextureView — a normal view that composites under the
 *    transparent WebView — with renderSurfaceOnTop(false),
 *    MapView at parent index 0 / elevation 0, WebView in front
 *    at elevation 1, and the WebView layer type left at
 *    LAYER_TYPE_NONE. SurfaceView z-order safeguards remain as
 *    a fallback if a future SDK ignores texture mode.
 *
 * Camera: the initial camera is baked into MapplsMapOptions,
 * sanitized (lat [-85,85], lon [-180,180], zoom [3,17],
 * NaN/infinity replaced), and reapplied after the style loads
 * in case style loading resets it. JS zoom uses 512px-tile
 * Web-Mercator, the Mapbox-derived convention, so ZOOM_OFFSET
 * stays 0; verify marker/basemap scale on device.
 *
 * Never-black rule: the WebView stays OPAQUE with the fallback
 * UI visible until the style has loaded; every failure/stop
 * path calls concealMap() to hide the native surface and
 * restore the opaque WebView.
 */
@CapacitorPlugin(name = "MapplsMap")
public class MapplsMapPlugin extends Plugin {

    private static final String TAG = "TrackBharatMappls";
    private static final long START_TIMEOUT_MS = 20_000;
    private static final long STYLE_RETRY_MS = 1_500;
    private static final int OPAQUE_BG = Color.parseColor("#071018");
    private static final int MAP_BG = Color.parseColor("#e8eef2");
    private static final double ZOOM_OFFSET = 0.0;
    private static final double MIN_ZOOM = 3.0;
    private static final double MAX_ZOOM = 17.0;

    private MapView mapView;
    private MapplsMap map;
    /** Map object exists (onMapReady). Not safe to reveal yet. */
    private boolean mapReady = false;
    /** Style loaded: the only state safe to reveal/resolve. */
    private boolean styleReady = false;
    private boolean styleLoadRequested = false;
    private boolean revealed = false;
    private boolean failed = false;
    /** start() wants the map shown; stop() clears this so a
     *  style finishing late never reveals over another mode. */
    private boolean desiredVisible = false;
    private final List<PluginCall> pendingStarts = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable startTimeout;
    private Runnable styleRetry;
    private double pendingLat = 21.0;
    private double pendingLon = 78.0;
    private double pendingZoom = 5.0;
    /** Native-side camera coalescing: JS sends every paint frame;
     *  only the latest camera is applied, once per UI frame, so
     *  superseded cameras never reach the GL thread and sends are
     *  not serialised by bridge round-trip (basemap stepping). */
    private boolean cameraApplyPosted = false;
    private final Runnable cameraApply = () -> {
        cameraApplyPosted = false;
        try {
            applyCamera(pendingLat, pendingLon, pendingZoom);
        } catch (Throwable ignored) {
            // Next frame retries.
        }
    };
    /** Settings Map view: dark/light/grey (radar stops native). */
    private String desiredView = "light";
    private String appliedView = null;
    private String currentStyleName = null;
    private String availableStyleNames = "";
    /** Actual loaded style's view (may differ from desired
     *  when the account lacks that style). */
    private String styleView = null;
    /** Tint fallback overlay between map and WebView. */
    private View tintView;
    private String overlayMode = "none";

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

    private void fixZOrder() {
        try {
            WebView webView = getBridge().getWebView();
            if (mapView != null) {
                mapView.setElevation(0f);
                keepSurfacesBehind(mapView);
            }
            webView.setElevation(1f);
            webView.bringToFront();
        } catch (Throwable t) {
            Log.w(TAG, "fixZOrder failed", t);
        }
    }

    private void keepSurfacesBehind(View view) {
        if (view instanceof SurfaceView) {
            SurfaceView surface = (SurfaceView) view;
            surface.setZOrderOnTop(false);
            surface.setZOrderMediaOverlay(false);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                keepSurfacesBehind(group.getChildAt(i));
            }
        }
    }

    /** Dark/Grey must visibly work even without the paid
     *  Mappls night/grey account styles: tint the basemap
     *  only (markers/UI live in the WebView above). Real
     *  matching style disables the tint (no double-dark). */
    private void applyTint() {
        try {
            if (tintView == null) return;
            boolean needDark = "dark".equals(desiredView)
                    && !"dark".equals(styleView);
            boolean needGrey = "grey".equals(desiredView)
                    && !"grey".equals(styleView);
            if (needDark) {
                tintView.setBackgroundColor(
                        Color.argb(150, 3, 8, 20));
                overlayMode = "dark-tint";
            } else if (needGrey) {
                tintView.setBackgroundColor(
                        Color.argb(115, 128, 128, 128));
                overlayMode = "grey-tint";
            } else {
                tintView.setBackgroundColor(Color.TRANSPARENT);
                overlayMode = "none";
            }
            tintView.setVisibility(desiredVisible && revealed
                    && !"none".equals(overlayMode)
                    ? View.VISIBLE : View.GONE);
        } catch (Throwable t) {
            Log.w(TAG, "applyTint failed", t);
        }
    }

    private void ensureTintView(ViewGroup parent) {
        if (tintView != null && tintView.getParent() == parent) return;
        tintView = new View(getActivity());
        tintView.setClickable(false);
        tintView.setFocusable(false);
        tintView.setElevation(0.5f);
        tintView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        tintView.setVisibility(View.GONE);
        parent.addView(tintView, Math.min(1, parent.getChildCount()));
    }

    /** Style loaded: only now may the WebView go transparent. */
    private void revealMap() {
        if (!desiredVisible) return;
        revealed = true;
        try {
            if (mapView != null) mapView.setVisibility(View.VISIBLE);
            WebView webView = getBridge().getWebView();
            // TextureView under a transparent WebView composites
            // as a normal view; a forced hardware layer on the
            // WebView is what turned its alpha black on device.
            webView.setLayerType(View.LAYER_TYPE_NONE, null);
            webView.setBackgroundColor(Color.TRANSPARENT);
            fixZOrder();
            applyTint();
        } catch (Throwable t) {
            Log.w(TAG, "revealMap failed", t);
        }
    }

    private void concealMap() {
        revealed = false;
        try {
            if (mapView != null) mapView.setVisibility(View.GONE);
            if (tintView != null) tintView.setVisibility(View.GONE);
            WebView webView = getBridge().getWebView();
            webView.setBackgroundColor(OPAQUE_BG);
            webView.setLayerType(View.LAYER_TYPE_NONE, null);
            webView.bringToFront();
        } catch (Throwable t) {
            Log.w(TAG, "concealMap failed", t);
        }
    }

    private int dp(float value) {
        float density = getActivity().getResources()
                .getDisplayMetrics().density;
        return Math.round(value * density);
    }

    private MapplsMapOptions buildOptions() {
        CameraPosition camera = new CameraPosition.Builder()
                .target(new LatLng(pendingLat, pendingLon))
                .zoom(pendingZoom + ZOOM_OFFSET)
                .bearing(0.0)
                .tilt(0.0)
                .build();
        // Logo bottom-start, attribution bottom-end, lifted
        // above the web bottom bar / mascot. Never hidden.
        int bottom = dp(96);
        MapplsMapOptions options = MapplsMapOptions
                .createFromAttributes(getActivity())
                .camera(camera)
                .textureMode(true)
                .translucentTextureSurface(false)
                .foregroundLoadColor(MAP_BG)
                .logoEnabled(true)
                .logoGravity(Gravity.BOTTOM | Gravity.START)
                .logoMargins(new int[]{dp(8), 0, 0, bottom})
                .attributionEnabled(true)
                .attributionGravity(Gravity.BOTTOM | Gravity.END)
                .attributionMargins(new int[]{0, 0, dp(8), bottom})
                .compassEnabled(false)
                .scrollGesturesEnabled(false)
                .zoomGesturesEnabled(false)
                .rotateGesturesEnabled(false)
                .tiltGesturesEnabled(false)
                .doubleTapGesturesEnabled(false)
                .quickZoomGesturesEnabled(false)
                .minZoomPreference(MIN_ZOOM)
                .maxZoomPreference(MAX_ZOOM);
        options.renderSurfaceOnTop(false);
        return options;
    }

    @PluginMethod
    public void start(PluginCall call) {
        final double lat = call.getDouble("lat", 21.0);
        final double lon = call.getDouble("lon", 78.0);
        final double zoom = call.getDouble("zoom", 5.0);
        String view = call.getString("view", "light");
        desiredView = ("dark".equals(view) || "grey".equals(view))
                ? view : "light";
        getActivity().runOnUiThread(() -> {
            desiredVisible = true;
            applyCamera(lat, lon, zoom);
            applyTint();
            if (styleReady && mapView != null) {
                revealMap();
                if (desiredView.equals(appliedView)) {
                    resolveResult(call, true, "ready", null, null);
                } else {
                    // Live style switch; map stays revealed.
                    // Queue even if a switch is already in
                    // flight: onStyleReady loads the newest
                    // desired view next, so rapid Dark->Grey->
                    // Light taps land on the last choice.
                    pendingStarts.add(call);
                    armStartTimeout();
                    loadStyleForView();
                }
                return;
            }
            pendingStarts.add(call);
            if (mapView != null && !failed) {
                // Creation/style load already in flight; keep the
                // surface visible behind the opaque WebView so
                // texture rendering can proceed, and let the
                // style/error/timeout callback resolve the call.
                mapView.setVisibility(View.VISIBLE);
                fixZOrder();
                return;
            }
            teardownMapView();
            failed = false;

            String stage = "init";
            try {
                initSdk();
                stage = "create";
                WebView webView = getBridge().getWebView();
                ViewGroup parent = (ViewGroup) webView.getParent();
                if (parent == null) {
                    concealMap();
                    failPending("no-parent", null, "WebView has no parent view");
                    return;
                }
                mapView = new MapView(getActivity(), buildOptions());
                if (parent instanceof FrameLayout) {
                    mapView.setLayoutParams(new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                } else {
                    mapView.setLayoutParams(new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                }
                mapView.setBackgroundColor(MAP_BG);
                parent.addView(mapView, 0);
                ensureTintView(parent);
                webView.setBackgroundColor(OPAQUE_BG);
                mapView.requestLayout();
                parent.requestLayout();

                // Style/map-load listeners BEFORE getMapAsync so
                // no callback can be missed.
                mapView.addOnDidFinishLoadingStyleListener(() -> {
                    Log.i(TAG, "onDidFinishLoadingStyle");
                    // Ignore an early callback before the map
                    // object exists; explicit style loading in
                    // onMapReady will finish the start then.
                    if (map != null) onStyleReady();
                });
                mapView.addOnDidFailLoadingMapListener(message -> {
                    Log.e(TAG, "onDidFailLoadingMap: " + message);
                    if (!styleReady) {
                        failed = true;
                        concealMap();
                        failPending("style-load", null, message);
                    }
                });

                mapView.onCreate(null);
                mapView.onStart();
                mapView.onResume();
                fixZOrder();
                mapView.getMapAsync(new OnMapReadyCallback() {
                    @Override
                    public void onMapReady(MapplsMap mapplsMap) {
                        Log.i(TAG, "onMapReady — loading default style");
                        map = mapplsMap;
                        mapReady = true;
                        failed = false;
                        applyCamera(pendingLat, pendingLon, pendingZoom);
                        loadStyleForView();
                    }
                    @Override
                    public void onMapError(int code, String message) {
                        Log.e(TAG, "onMapError code=" + code + " message=" + message);
                        mapReady = false;
                        styleReady = false;
                        failed = true;
                        concealMap();
                        failPending("map-error", String.valueOf(code), message);
                    }
                });
                armStartTimeout();
            } catch (Throwable t) {
                Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                Log.e(TAG, "start failed at stage=" + stage, cause);
                mapReady = false;
                styleReady = false;
                failed = true;
                concealMap();
                failPending(stage, cause.getClass().getSimpleName(),
                        String.valueOf(cause.getMessage()));
            }
        });
    }

    /** Explicitly load the account's default Mappls style.
     *  The style list can be empty until the SDK finishes
     *  fetching account config, so retry until the start
     *  timeout instead of failing (or revealing black). */
    private void loadStyleForView() {
        if (map == null || styleLoadRequested) return;
        if (styleReady && desiredView.equals(appliedView)) return;
        try {
            List<?> styles = map.getMapplsAvailableStyles();
            MapplsStyle chosen = null;
            MapplsStyle first = null;
            MapplsStyle def = null;
            StringBuilder names = new StringBuilder();
            String[] keys = "dark".equals(desiredView)
                    ? new String[]{"dark", "night", "black"}
                    : "grey".equals(desiredView)
                    ? new String[]{"grey", "gray", "grayscale",
                            "mono", "lite"}
                    : new String[]{"light", "day", "standard"};
            // Style `name` can be an opaque id; the human
            // label ("Night Mode", "Grey Mode") lives in
            // displayName/description (Mappls Map Style docs),
            // so match against all three. Keyword priority
            // first: a real "grey" beats a "lite" light style.
            List<MapplsStyle> usable = new ArrayList<>();
            List<String> haystacks = new ArrayList<>();
            if (styles != null) {
                for (Object item : styles) {
                    if (!(item instanceof MapplsStyle)) continue;
                    MapplsStyle style = (MapplsStyle) item;
                    String name = style.getName();
                    if (name == null || name.trim().isEmpty()) continue;
                    String display = styleText(style,
                            "getDisplayName", "getDescription");
                    if (names.length() > 0) names.append(",");
                    names.append(display.isEmpty()
                            ? name : name + "(" + display + ")");
                    if (first == null) first = style;
                    Integer isDefault = style.isDefault();
                    if (isDefault != null && isDefault == 1) def = style;
                    usable.add(style);
                    haystacks.add((name + " " + display).toLowerCase());
                }
            }
            for (String k : keys) {
                for (int i = 0; i < usable.size(); i++) {
                    if (haystacks.get(i).contains(k)) {
                        chosen = usable.get(i);
                        break;
                    }
                }
                if (chosen != null) break;
            }
            availableStyleNames = names.toString();
            final boolean matched = chosen != null;
            if (chosen == null) chosen = def != null ? def : first;
            final String viewToApply = matched ? desiredView : "light";
            if (chosen == null) {
                Log.w(TAG, "No Mappls styles yet; retrying");
                scheduleStyleRetry();
                return;
            }
            if (styleReady && chosen.getName().equals(currentStyleName)) {
                styleView = viewToApply;
                appliedView = desiredView;
                applyTint();
                resolvePending(true, "ready", null, null);
                return;
            }
            styleLoadRequested = true;
            String name = chosen.getName();
            Log.i(TAG, "Loading Mappls style: " + name
                    + " for view " + desiredView
                    + " available=" + availableStyleNames);
            map.setMapplsStyle(name, new OnStyleLoadListener() {
                @Override
                public void onError(String message) {
                    Log.e(TAG, "Style load error: " + message);
                    styleLoadRequested = false;
                    if (styleReady) {
                        // Switch failed: keep previous style/map,
                        // unless the user already picked a newer
                        // view while this load was in flight.
                        if (!desiredView.equals(appliedView)
                                && !desiredView.equals(viewToApply)) {
                            loadStyleForView();
                            if (styleLoadRequested) return;
                        }
                        resolvePending(true, "ready", null, null);
                    } else {
                        failed = true;
                        concealMap();
                        failPending("style", null, message);
                    }
                }
                @Override
                public void onStyleLoaded(Style style) {
                    Log.i(TAG, "onStyleLoaded");
                    styleLoadRequested = false;
                    currentStyleName = name;
                    styleView = viewToApply;
                    appliedView = desiredView;
                    applyTint();
                    onStyleReady();
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "loadStyleForView failed", t);
            styleLoadRequested = false;
            scheduleStyleRetry();
        }
    }

    /** Reflective displayName/description read: compile-safe
     *  if a future SDK renames the getters. */
    private String styleText(MapplsStyle style, String... methods) {
        StringBuilder out = new StringBuilder();
        for (String method : methods) {
            try {
                Object value = style.getClass()
                        .getMethod(method).invoke(style);
                if (value != null && !String.valueOf(value).trim().isEmpty()) {
                    if (out.length() > 0) out.append(" ");
                    out.append(String.valueOf(value).trim());
                }
            } catch (Throwable ignored) { }
        }
        return out.toString();
    }

    private void scheduleStyleRetry() {
        cancelStyleRetry();
        styleRetry = () -> {
            if (mapReady && !failed
                    && (!styleReady
                        || !desiredView.equals(appliedView))) {
                loadStyleForView();
            }
        };
        handler.postDelayed(styleRetry, STYLE_RETRY_MS);
    }

    private void cancelStyleRetry() {
        if (styleRetry != null) {
            handler.removeCallbacks(styleRetry);
            styleRetry = null;
        }
    }

    /** Single finish line for start(): style is painting. */
    private void onStyleReady() {
        styleReady = true;
        failed = false;
        cancelStyleRetry();
        // Style loading can reset the camera; reapply ours.
        applyCamera(pendingLat, pendingLon, pendingZoom);
        revealMap();
        // User picked a newer Map view while this style was
        // loading: load that one next and keep pending calls
        // queued until it lands (or proves unavailable, which
        // resolves via the same-style branch in
        // loadStyleForView).
        if (desiredVisible && appliedView != null
                && !desiredView.equals(appliedView)
                && !styleLoadRequested) {
            loadStyleForView();
            if (!pendingStarts.isEmpty()) armStartTimeout();
            return;
        }
        resolvePending(true, "ready", null, null);
    }

    private void armStartTimeout() {
        cancelStartTimeout();
        startTimeout = () -> {
            if (pendingStarts.isEmpty()) return;
            if (!styleReady) {
                Log.e(TAG, "start timed out waiting for style load");
                failed = true;
                concealMap();
                failPending("timeout", null,
                        "No Mappls style loaded within "
                                + (START_TIMEOUT_MS / 1000) + "s");
            } else if (!desiredView.equals(appliedView)) {
                // Style switch hung: keep the working map,
                // just release the queued calls.
                Log.e(TAG, "style switch timed out; keeping "
                        + appliedView);
                styleLoadRequested = false;
                resolvePending(true, "ready", null, null);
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
        cancelStyleRetry();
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
        ret.put("view", desiredView);
        ret.put("overlay", overlayMode);
        if (styleView != null) ret.put("styleView", styleView);
        if (appliedView != null) ret.put("appliedView", appliedView);
        if (currentStyleName != null) ret.put("styleName", currentStyleName);
        if (!availableStyleNames.isEmpty())
            ret.put("availableStyles", availableStyleNames);
        call.resolve(ret);
    }

    private void teardownMapView() {
        cancelStartTimeout();
        cancelStyleRetry();
        concealMap();
        if (mapView != null) {
            try {
                ViewGroup parent = (ViewGroup) mapView.getParent();
                if (parent != null) parent.removeView(mapView);
            } catch (Throwable ignored) { }
            try { mapView.onPause(); } catch (Throwable ignored) { }
            try { mapView.onStop(); } catch (Throwable ignored) { }
            try { mapView.onDestroy(); } catch (Throwable ignored) { }
            if (tintView != null) {
                try {
                    ViewGroup p = (ViewGroup) tintView.getParent();
                    if (p != null) p.removeView(tintView);
                } catch (Throwable ignored) { }
                tintView = null;
            }
            overlayMode = "none";
            styleView = null;
            mapView = null;
            map = null;
        }
        mapReady = false;
        styleReady = false;
        styleLoadRequested = false;
        appliedView = null;
        currentStyleName = null;
    }

    @PluginMethod
    public void setCamera(PluginCall call) {
        final double lat = call.getDouble("lat", pendingLat);
        final double lon = call.getDouble("lon", pendingLon);
        final double zoom = call.getDouble("zoom", pendingZoom);
        // Store latest only; apply once per UI frame (coalesced).
        pendingLat = sanitize(lat, pendingLat, -85.0, 85.0);
        pendingLon = sanitize(lon, pendingLon, -180.0, 180.0);
        pendingZoom = sanitize(zoom, pendingZoom, MIN_ZOOM, MAX_ZOOM);
        if (!cameraApplyPosted) {
            cameraApplyPosted = true;
            handler.post(cameraApply);
        }
        call.resolve();
    }

    @PluginMethod
    public void stop(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            desiredVisible = false;
            concealMap();
            call.resolve();
        });
    }

    private static double sanitize(double value, double fallback,
                                   double min, double max) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return fallback;
        return Math.max(min, Math.min(max, value));
    }

    private void applyCamera(double lat, double lon, double zoom) {
        pendingLat = sanitize(lat, 21.0, -85.0, 85.0);
        pendingLon = sanitize(lon, 78.0, -180.0, 180.0);
        pendingZoom = sanitize(zoom, 5.0, MIN_ZOOM, MAX_ZOOM);
        if (map != null) {
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(
                    new LatLng(pendingLat, pendingLon),
                    pendingZoom + ZOOM_OFFSET));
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
            handler.post(() -> {
                if (styleReady && desiredVisible) revealMap();
                else if (!styleReady) concealMap();
            });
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
