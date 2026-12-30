// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 EF Mesh contributors
//
// Real map render check without an emulator. Takes the map package out of the BUILT debug APK
// (assets/map/package), rewrites the style's url token exactly as the app does (MapPackage.ASSET_URL,
// "asset://map/package/"), and renders it with MapLibre GL JS in headless Chromium at the app's
// default camera (manifest centre + default zoom), the place-focus zoom and the minimum zoom.
// asset:// requests are answered from the APK copy; any other URL (network) fails the check.
// Output: screenshots/map-render/*.png and report.txt. Browser and server are closed at the end.
//
//   node tools/map-render-check.mjs [path/to/app-debug.apk]
//
// Needs: unzip, Node 18+, playwright-core (PLAYWRIGHT_CORE=/path, else the global @playwright/test copy),
// and maplibre-gl's dist folder (MAPLIBRE_DIST=/path, else ../efmesh-app/map/.cache/maplibre-gl/dist,
// which map/tools/preview.mjs fetches with npm pack).
import { createServer } from 'node:http';
import { readFile, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { execFileSync, execSync } from 'node:child_process';
import { join, resolve, dirname, extname, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';
import { tmpdir } from 'node:os';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const APK = resolve(process.argv[2] || join(ROOT, 'app/build/outputs/apk/debug/app-debug.apk'));
const OUT = join(ROOT, 'screenshots/map-render');
const DIST = process.env.MAPLIBRE_DIST || resolve(ROOT, '../efmesh-app/map/.cache/maplibre-gl/dist');
const core = process.env.PLAYWRIGHT_CORE || join(execSync('npm root -g').toString().trim(), '@playwright/test/node_modules/playwright-core');
const { chromium } = await import(join(core, 'index.mjs'));

// The app's constants (app/src/main/kotlin/com/efmesh/app/model/MapData.kt) and chip keys (MapLayers.CHIPS).
const ASSET_URL = 'asset://map/package/';
const CHIPS = ['stages', 'water', 'medical', 'toilets', 'food', 'info', 'camping', 'art', 'gates', 'transport'];

// The page: maplibre-gl, with asset:// answered by this server (as the app's asset file source does).
// No baseApiUrl, no tiles, nothing from the network.
const PAGE = `<!DOCTYPE html><html><head><meta charset="utf-8"><link rel="stylesheet" href="/dist/maplibre-gl.css">
<style>html,body,#map{margin:0;height:100%;width:100%}</style></head><body><div id="map"></div>
<script src="/dist/maplibre-gl.js"></script><script>
window.render = (styleText, lon, lat, zoom, hide, chips) => new Promise((ok) => {
  const style = JSON.parse(styleText);
  const map = new maplibregl.Map({ container: 'map', style, center: [lon, lat], zoom, attributionControl: false,
    canvasContextAttributes: { preserveDrawingBuffer: true },
    transformRequest: (url) => { console.log('REQ ' + url);
      return url.startsWith('asset://') ? { url: location.origin + '/asset/' + url.slice('asset://'.length) } : { url }; } });
  map.on('error', e => console.error('maplibre error ' + (e.error && e.error.message)));
  map.on('load', () => {
    for (const g of hide) style.layers.filter(l => l.id.startsWith('efm-' + g + '-')).forEach(l => map.setLayoutProperty(l.id, 'visibility', 'none'));
    // Squad demo dots so the live layers draw too (made-up positions, like the app's demo).
    const P = (c, p) => ({ type: 'Feature', properties: p, geometry: { type: 'Point', coordinates: c } });
    map.getSource('you').setData({ type: 'FeatureCollection', features: [P([-86.3668, 43.5208], { role: 'position' })] });
    map.getSource('squad').setData({ type: 'FeatureCollection', features: [
      P([-86.3622, 43.5224], { name: 'Alex', initial: 'A', color: 0, age_text: '2 min ago', stale: false }),
      P([-86.3690, 43.5178], { name: 'Robin', initial: 'R', color: 2, age_text: '25 min ago', stale: true })] });
  });
  map.once('idle', () => setTimeout(() => {
    const ids = style.layers.map(l => l.id);
    const fs = map.queryRenderedFeatures().filter(f => f.layer.id.startsWith('efm-'));
    const groups = {}; fs.forEach(f => { const g = f.layer.id.split('-')[1]; groups[g] = (groups[g] || 0) + 1; });
    ok({ festivalRendered: fs.length, groups: Object.entries(groups).map(([g, n]) => g + ' ' + n).join(', '),
      symbolsWithText: fs.filter(f => f.layer.type === 'symbol' && f.properties.name).length,
      emptyChips: chips.filter(c => !ids.some(i => i.startsWith('efm-' + c + '-'))),
      hiddenStillRendered: fs.filter(f => hide.includes(f.layer.id.split('-')[1])).length });
  }, 500));
});
</script></body></html>`;

const tmp = await mkdtemp(join(tmpdir(), 'efm-apk-'));
const report = [];
const log = (s) => { console.log(s); report.push(s); };
let failed = false;
try {
  execFileSync('unzip', ['-q', APK, 'assets/map/*', 'assets/licence/*', '-d', tmp]);
  const pkg = join(tmp, 'assets/map/package');
  const manifest = JSON.parse(await readFile(join(pkg, 'manifest.json'), 'utf8'));
  const token = manifest.url_token || 'efmap://';
  const [lon, lat] = manifest.center; const z = manifest.zoom;
  log(`APK ${APK.replace(ROOT + '/', '')}: map package ${manifest.files.length} files listed, centre ${lon},${lat}, zoom default ${z.default}`);
  for (const f of manifest.files) {
    if (f.path.includes('official-overlay') || f.path.startsWith('landmarks')) continue; // left out on purpose
    try { await readFile(join(pkg, f.path)); } catch { failed = true; log(`MISSING in APK: ${f.path}`); }
  }
  try { await readFile(join(tmp, 'assets/licence/LICENSE.txt')); log('licence text in APK: ok'); } catch { failed = true; log('MISSING in APK: licence/LICENSE.txt'); }

  const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json',
    '.geojson': 'application/geo+json', '.pbf': 'application/x-protobuf', '.png': 'image/png' };
  const server = createServer(async (req, res) => {
    const p = normalize(decodeURIComponent(new URL(req.url, 'http://x').pathname));
    const file = p.startsWith('/asset/') ? join(tmp, 'assets', p.slice(7)) : p.startsWith('/dist/') ? join(DIST, p.slice(6)) : null;
    if (p === '/') return res.writeHead(200, { 'content-type': 'text/html' }).end(PAGE);
    try { res.writeHead(200, { 'content-type': TYPES[extname(p)] || 'application/octet-stream' }).end(await readFile(file)); }
    catch { res.writeHead(404).end(); }
  });
  await new Promise(ok => server.listen(0, '127.0.0.1', ok));
  const port = server.address().port;
  const browser = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  try {
    const shots = [
      ['day-default', 'day', z.default, ''], ['night-default', 'night', z.default, ''],
      ['day-min-zoom', 'day', z.min, ''], ['day-place-focus', 'day', 16.5, ''], ['night-place-focus', 'night', 16.5, ''],
      ['day-place-focus-hidden', 'day', 16.5, 'toilets,food,info,art'],
    ];
    for (const [name, theme, zoom, hide] of shots) {
      const style = (await readFile(join(pkg, manifest.styles[theme]), 'utf8')).replaceAll(token, ASSET_URL);
      const page = await browser.newPage({ viewport: { width: 412, height: 892 }, deviceScaleFactor: 2 });
      const errors = []; const requested = new Set();
      page.on('console', m => { if (m.type() === 'error') errors.push(m.text()); if (m.text().startsWith('REQ ')) requested.add(m.text().slice(4)); });
      page.on('pageerror', e => errors.push('pageerror ' + e.message));
      page.on('response', r => r.status() >= 400 && errors.push(`${r.status()} ${r.url()}`));
      await page.goto(`http://127.0.0.1:${port}/`);
      const result = await page.evaluate(([style, lon, lat, zoom, hide, chips]) => window.render(style, lon, lat, zoom, hide, chips),
        [style, lon, lat, zoom, hide ? hide.split(',') : [], CHIPS]);
      await page.screenshot({ path: join(OUT, `${name}.png`) });
      const offline = [...requested].filter(u => !u.startsWith(ASSET_URL));
      if (offline.length) errors.push('non-asset URLs: ' + offline.join(', '));
      if (result.festivalRendered === 0 && zoom >= z.default) errors.push('no festival features rendered');
      if (result.emptyChips.length) errors.push('chips with no layers: ' + result.emptyChips.join(','));
      if (hide && result.hiddenStillRendered > 0) errors.push(`hidden groups still drew ${result.hiddenStillRendered} features`);
      log(`${name}.png z${zoom}${hide ? ' hidden=' + hide : ''}: ${requested.size} asset:// requests, ` +
        `${result.festivalRendered} festival features drawn (${result.groups}), labels ${result.symbolsWithText} -> ${errors.length ? 'FAIL: ' + errors.join(' | ') : 'ok'}`);
      if (errors.length) failed = true;
      await page.close();
    }
  } finally { await browser.close(); server.close(); }
} finally { await rm(tmp, { recursive: true, force: true }); }
log(failed ? 'RESULT: FAIL' : 'RESULT: ok');
await writeFile(join(OUT, 'report.txt'), report.join('\n') + '\n');
process.exit(failed ? 1 : 0);
