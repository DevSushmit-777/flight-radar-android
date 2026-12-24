import type { CapacitorConfig } from "@capacitor/cli";

const config: CapacitorConfig = {
  appId: "com.entertainstudio.trackbharat",
  appName: "TrackBharat",
  webDir: "www",
  backgroundColor: "#071018",
  // Identify the app to tile/data APIs (a bare WebView UA is what
  // tile providers block under their usage policies).
  appendUserAgent:
    "TrackBharat/1.0 (Android; Entertain Studio)",
  plugins: {
    // Native HTTP bridge: adsb.lol has no CORS headers, so WebView
    // fetch would be blocked; CapacitorHttp bypasses CORS.
    CapacitorHttp: { enabled: true },
  },
  android: {
    // Live data comes from https APIs only (adsb.lol flight data,
    // Wikimedia photos); the basemap is the native Mappls SDK in
    // the Play build. No cleartext traffic needed.
    allowMixedContent: false,
  },
};

export default config;
