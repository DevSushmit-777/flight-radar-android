# TrackBharat — Android APK via GitHub Actions

Developer: **Entertain Studio** · Package: `com.entertainstudio.trackbharat`

This folder is a complete Capacitor project. GitHub Actions compiles
the APK in the cloud — no Android Studio needed on your PC.

## Get your APK (5 minutes)

1. Create a new GitHub repository (private is fine).
2. Push this whole folder to it:
   ```
   git init
   git add .
   git commit -m "Flight Radar Android"
   git branch -M main
   git remote add origin https://github.com/<you>/<repo>.git
   git push -u origin main
   ```
3. On GitHub, open the **Actions** tab → **Build Android APK** →
   **Run workflow** (it also runs automatically on push to main).
4. When the run finishes (~3-5 min), open it and download the
   **flight-radar-debug-apk** artifact — inside is `app-debug.apk`.
5. Copy the APK to your Android phone and install it (allow
   "install from unknown apps" for your file manager/browser when
   Android asks). This is a debug-signed APK for personal use.

## What's inside

- `www/` — standalone web bundle (5.9 MB incl. bundled pilot/ATC
  voice clips). It calls adsb.lol, OpenStreetMap tiles, adsbdb and
  Wikimedia Commons directly from the app; no server needed.
  `window.__FR_STANDALONE__` switches the app to direct-API mode.
- `capacitor.config.ts` — app id `com.entertainstudio.trackbharat`, name
  "TrackBharat", native HTTP bridge enabled (adsb.lol has no CORS
  headers, so plain WebView fetch would be blocked).
- `.github/workflows/build-apk.yml` — Node 20 + Java 17 + Android
  SDK, `cap add android`, location permissions injected into the
  manifest, `gradlew assembleDebug`, APK uploaded as artifact.

## Updating the app later

Re-export `www/` from the Muse artifact build, commit, push — the
workflow rebuilds the APK automatically.

## Play Store path (later)

- Generate a signed release AAB (`gradlew bundleRelease`) with your
  own keystore; keep the keystore safe — losing it blocks updates.
- Play Console listing + privacy policy: precise location stays on
  the phone; only ~1 km-rounded coordinates go to the flight feed.
- Licences: flight data adsb.lol (ODbL 1.0, attribution in-app),
  routes adsbdb, map tiles OpenStreetMap — at store scale OSM's tile
  policy requires your own tile server or a commercial provider,
  photos are Wikimedia Commons with per-photo credit/licence shown
  in-app, pilot/ATC voices are simulated ElevenLabs audio disclosed
  in-app (check your ElevenLabs plan for commercial store use).
