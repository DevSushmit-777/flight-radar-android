import type { CapacitorConfig } from "@capacitor/cli";

const config: CapacitorConfig = {
  appId: "com.sushmit.flightradar",
  appName: "Flight Radar",
  webDir: "www",
  backgroundColor: "#071018",
  plugins: {
    // Native HTTP bridge: adsb.lol has no CORS headers, so WebView
    // fetch would be blocked; CapacitorHttp bypasses CORS.
    CapacitorHttp: { enabled: true },
  },
  android: {
    // Live data comes from https APIs (adsb.lol, OSM, adsbdb,
    // Wikimedia); no cleartext traffic needed.
    allowMixedContent: false,
  },
};

export default config;
