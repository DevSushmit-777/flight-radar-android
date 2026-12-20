import type { CapacitorConfig } from "@capacitor/cli";

const config: CapacitorConfig = {
  appId: "com.sushmit.flightradar",
  appName: "Flight Radar",
  webDir: "www",
  backgroundColor: "#071018",
  // Identify the app to tile/data APIs (a bare WebView UA is what
  // tile providers block under their usage policies).
  appendUserAgent:
    "FlightRadar/1.0 (Android; +https://github.com/DevSushmit-777/flight-radar-android)",
  plugins: {
    // Native HTTP bridge: adsb.lol has no CORS headers, so WebView
    // fetch would be blocked; CapacitorHttp bypasses CORS.
    CapacitorHttp: { enabled: true },
  },
  android: {
    // Live data comes from https APIs (adsb.lol, OpenFreeMap vector tiles + Esri satellite imagery,
    // adsbdb, Wikimedia); no cleartext traffic needed.
    allowMixedContent: false,
  },
};

export default config;
