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

- `www/` — standalone web bundle (incl. bundled pilot/ATC voice
  clips). It calls adsb.lol and Wikimedia Commons directly from
  the app; no server needed. Flights only for the first Play
  release — buses/trains/ships show "Coming soon".
  `window.__FR_STANDALONE__` switches the app to direct-API mode.
- `capacitor.config.ts` — app id `com.entertainstudio.trackbharat`, name
  "TrackBharat", native HTTP bridge enabled (adsb.lol has no CORS
  headers, so plain WebView fetch would be blocked).
- `.github/workflows/build-apk.yml` — Node 22 + Java 21 +
  Capacitor 8 (SDK 36), `cap add android`, location permissions,
  `scripts/inject-android.mjs --skip-mappls`, `assembleDebug`.
  Debug builds show the web fallback tiles: a debug signature
  cannot authenticate to Mappls.
- `.github/workflows/build-play.yml` — manual-only signed Play
  AAB: decodes keystore + Mappls config from GitHub secrets,
  injects SDK 36 / current versionCode+versionName (see scripts/inject-android.mjs) /
  Mappls SDK, `gradlew bundleRelease`.
- `native/mappls/MapplsMapPlugin.java` — native Mappls basemap
  behind the WebView (single map provider in the Play build,
  Mappls logo/copyright visible). Config files
  (`<appId>.a.conf` / `.a.olf`) are never committed.

## Updating the app later

Re-export `www/` from the web build, commit, push — the
workflow rebuilds the APK automatically.

## Play Store path

1. Add GitHub secrets (Settings → Secrets and variables →
   Actions): `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
   `KEY_PASSWORD`, `MAPPLS_A_CONF_BASE64`, `MAPPLS_A_OLF_BASE64`,
   `MAPPLS_CONFIG_BASENAME` (the part before `.a.conf`, e.g.
   `app1797968426502i1520707093`). Base64-encode files with
   `base64 -w0 file` (Linux) / `[Convert]::ToBase64String([IO.File]::ReadAllBytes("file"))`
   (PowerShell). Never commit the keystore or Mappls config.
2. Actions → **Build Play AAB (signed)** → Run workflow. Check the
   printed signing SHA-256 matches the Mappls registration.
3. Download the `trackbharat-play-aab-*` artifact, upload to Play
   Console, enrol in Play App Signing. Keep the upload keystore
   backed up offline — losing it blocks updates.
- Licences: flight data adsb.lol (ODbL 1.0, attribution in-app),
  map © Mappls · CE Info Systems Ltd. (logo/copyright in-app),
  photos Wikimedia Commons with per-photo credit/licence,
  pilot/ATC voices are simulated ElevenLabs audio disclosed
  in-app.
