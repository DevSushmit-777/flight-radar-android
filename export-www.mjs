// Export the standalone Android bundle (www/) from the Muse
// artifact build, with ALL CSS inlined into index.html.
//
// Why: on device (v1.0.43) the external hashed stylesheet did not
// apply in the Capacitor WebView — UI rendered with only the inline
// critical CSS (plain Callsign/Find, grey pills) and plane markers
// stacked in a vertical line at the left edge. Tailwind v4 also
// puts utilities in @layer blocks and relies on @property initial
// values, color-mix, dvh and the standalone translate property,
// all of which older Android WebViews drop. So the standalone CSS
// is transformed to widely-supported equivalents and inlined;
// there is no external stylesheet left to fail.
//
// Usage: node export-www.mjs   (after building the artifact)
// No APK is built by this script.
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const artifact = join(here, "..", "ts-spaces", "flight-radar-prototype");
const dist = join(artifact, "client", "dist");
const www = join(here, "www");

if (!existsSync(join(dist, "index.html"))) {
  console.error(`No build at ${dist} — build the artifact first.`);
  process.exit(1);
}

/* ---------- CSS transform for older Android WebViews ---------- */

// Remove/unwrap an at-rule with a balanced { } block. Returns the
// CSS with each match replaced by `replace(innerCss)`.
function mapAtRule(css, name, replace) {
  let out = "";
  let i = 0;
  const needle = `@${name}`;
  while (i < css.length) {
    const at = css.indexOf(needle, i);
    if (at === -1) { out += css.slice(i); break; }
    const after = css[at + needle.length];
    if (after !== " " && after !== "{" && after !== ";") {
      out += css.slice(i, at + needle.length);
      i = at + needle.length;
      continue;
    }
    const brace = css.indexOf("{", at);
    const semi = css.indexOf(";", at);
    if (semi !== -1 && (brace === -1 || semi < brace)) {
      // Statement form, e.g. `@layer theme, base, utilities;`
      out += css.slice(i, at);
      i = semi + 1;
      continue;
    }
    if (brace === -1) { out += css.slice(i); break; }
    let depth = 0;
    let j = brace;
    for (; j < css.length; j++) {
      if (css[j] === "{") depth++;
      else if (css[j] === "}" && --depth === 0) break;
    }
    out += css.slice(i, at);
    out += replace(css.slice(brace + 1, j), css.slice(at, brace));
    i = j + 1;
  }
  return out;
}

function transformCss(css) {
  // @property: remember initial values (Tailwind relies on them,
  // e.g. --tw-translate-y defaults to 0), then drop the rules —
  // older WebViews ignore @property, which would leave var()
  // references without fallbacks invalid.
  const initials = new Map();
  css = mapAtRule(css, "property", (inner, prelude) => {
    const name = prelude.match(/@property\s+(--[\w-]+)/)?.[1];
    const initial = inner.match(/initial-value:\s*([^;}]+)/)?.[1]?.trim();
    if (name && initial) initials.set(name, initial);
    return "";
  });
  for (const [name, initial] of initials) {
    css = css.split(`var(${name})`).join(`var(${name},${initial})`);
  }

  // @layer: unwrap in place. Order is preserved (theme, base,
  // utilities, then unlayered theme.css), so cascade ties resolve
  // the same way they did with layers.
  css = mapAtRule(css, "layer", (inner) => inner);

  // Standalone translate property (Chrome 104+) -> transform.
  css = css.replace(
    /translate:var\(--tw-translate-x,0\)var\(--tw-translate-y,0\)/g,
    "transform:translate(var(--tw-translate-x,0),var(--tw-translate-y,0))",
  );

  // color-mix (Chrome 111+) -> rgba / opaque equivalent.
  css = css.replace(
    /color-mix\(in (?:srgb|oklab),\s*(.+?)\s*(\d+(?:\.\d+)?)%,\s*transparent\)/g,
    (_m, color, pct) => {
      const a = Number(pct) / 100;
      const c = color.trim();
      if (c === "var(--color-black)") return `rgba(0,0,0,${a})`;
      if (c === "var(--color-white)") return `rgba(255,255,255,${a})`;
      if (/^currentcolor$/i.test(c)) return `rgba(148,180,198,${a})`;
      const hex = c.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i)?.[1];
      if (hex) {
        const h = hex.length === 3 ? [...hex].map((x) => x + x).join("") : hex;
        const n = parseInt(h, 16);
        return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`;
      }
      // Theme vars (e.g. --surface at 90-94%): opaque is fine and
      // keeps panels readable over the map.
      return c;
    },
  );

  // dvh/svh/lvh (Chrome 108+) -> vh.
  css = css.replace(/(\d+(?:\.\d+)?)[dsl]vh/g, "$1vh");

  return css;
}

/* ---------- copy + inline ---------- */

rmSync(www, { recursive: true, force: true });
cpSync(dist, www, { recursive: true });
// Root-level PWA/Android extras kept beside the bundle.
for (const f of ["manifest.webmanifest", "sw.js"]) {
  const src = join(artifact, "client", f);
  if (existsSync(src)) cpSync(src, join(www, f));
}
for (const f of ["icon-192.png", "icon-512.png", "icon-maskable-512.png"]) {
  const src = join(artifact, "client", "src", "assets", f);
  if (existsSync(src)) cpSync(src, join(www, f));
}
// Android launcher icons: the workflow copies
// www/assets/icon/ic_launcher-<density>.png into the mipmap
// folders. The rmSync above wipes www, so restore them from the
// kept source in ../assets/icon on every export — a missing file
// here fails the GitHub Actions build (cp: cannot stat).
const iconSrc = join(here, "assets", "icon");
const iconDst = join(www, "assets", "icon");
mkdirSync(iconDst, { recursive: true });
for (const d of ["mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"]) {
  const f = `ic_launcher-${d}.png`;
  const src = join(iconSrc, f);
  if (!existsSync(src)) {
    console.error(`Launcher icon missing: ${src} — refusing to export.`);
    process.exit(1);
  }
  cpSync(src, join(iconDst, f));
}

let html = readFileSync(join(www, "index.html"), "utf8");
const link = html.match(/<link rel="stylesheet"[^>]*href="\.\/assets\/([^"]+\.css)"[^>]*>/);
if (!link) {
  console.error("No stylesheet link found in dist/index.html — refusing to export.");
  process.exit(1);
}
const cssFile = join(www, "assets", link[1]);
const css = transformCss(readFileSync(cssFile, "utf8"));
// A literal </style> inside the CSS would close the inline style
// element early and dump the rest of the stylesheet into the page
// as markup — refuse rather than ship a broken/black app.
if (/<\/style/i.test(css)) {
  console.error("CSS contains </style> — refusing to export.");
  process.exit(1);
}
const openBraces = (css.match(/{/g) ?? []).length;
const closeBraces = (css.match(/}/g) ?? []).length;
if (openBraces !== closeBraces) {
  console.error(`CSS braces unbalanced (${openBraces} open / ${closeBraces} close) — refusing to export.`);
  process.exit(1);
}
html = html.replace(link[0], `<style>\n${css}\n</style>`);
rmSync(cssFile); // no external stylesheet remains to fail on device

if (!html.includes("__FR_STANDALONE__")) {
  html = html.replace(
    /<script type="module"/,
    "<script>window.__FR_STANDALONE__=true;</script><script type=\"module\"",
  );
}
writeFileSync(join(www, "index.html"), html);

/* ---------- verify ---------- */

const problems = [];
if (/rel="stylesheet"/.test(html)) problems.push("external stylesheet link remains");
for (const bad of ["@layer", "@property", "color-mix", "translate:var("]) {
  if (html.includes(bad)) problems.push(`modern CSS remains: ${bad}`);
}
// dvh is allowed only as the progressive enhancement after a vh
// fallback in the inline critical CSS (height:100vh;height:100dvh).
if (/dvh/.test(html.replace(/height: 100vh; height: 100dvh;/g, ""))) {
  problems.push("modern CSS remains: dvh without vh fallback");
}
const js = readdirSync(join(www, "assets")).find((f) => f.endsWith(".js"));
const jsText = js ? readFileSync(join(www, "assets", js), "utf8") : "";
if (!jsText.includes("plane-marker")) problems.push("plane-marker missing from JS bundle");
// Boot fallback (v1.0.50 all-black): the inline loading screen +
// watchdog must be in the exported HTML, and the module script it
// watches must actually exist in www — a missing/truncated bundle
// is exactly what renders as a silent black page on device.
if (!html.includes('id="fr-boot"')) problems.push("boot loading screen missing from index.html");
if (!html.includes("__FR_BOOTED__")) problems.push("boot watchdog missing from index.html");
const scriptSrc = html.match(/<script type="module"[^>]*src="\.\/assets\/([^"]+\.js)"/)?.[1];
if (!scriptSrc) problems.push("module script tag missing from index.html");
else if (!existsSync(join(www, "assets", scriptSrc))) {
  problems.push(`module script not in www: assets/${scriptSrc}`);
} else if (readFileSync(join(www, "assets", scriptSrc), "utf8").length < 100_000) {
  problems.push(`module script suspiciously small (truncated?): assets/${scriptSrc}`);
}
if ((html.match(/<\/style>/g) ?? []).length !== (html.match(/<style[ >]/g) ?? []).length) {
  problems.push("style tags unbalanced in index.html");
}
for (const d of ["mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"]) {
  if (!existsSync(join(www, "assets", "icon", `ic_launcher-${d}.png`))) {
    problems.push(`launcher icon missing: ic_launcher-${d}.png`);
  }
}
const assets = readdirSync(join(www, "assets")).length;
console.log(
  `www exported: ${assets} assets, CSS inlined (${(css.length / 1024).toFixed(0)} KB), ` +
  `index.html ${(html.length / 1024).toFixed(0)} KB, standalone flag set.`,
);
if (problems.length) {
  console.error("VERIFY FAILED:", problems.join("; "));
  process.exit(1);
}
console.log("verify ok: no external stylesheet, no @layer/@property/color-mix/dvh.");
