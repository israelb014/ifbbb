// Generates the "if" monogram icons (PWA, favicon, site, Tauri source PNG) from shared/icons.json.
// Usage: node scripts/gen-icons.mjs   (output is committed; CI does not need to run this)
import { Resvg } from '@resvg/resvg-js';
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const icons = JSON.parse(readFileSync(resolve(root, 'shared/icons.json'), 'utf8'));
const P = icons.if_logo;

/** opts: rounded (corner radius as fraction), glyph scale (fraction of size) */
function svg({ radius = 0.3, glyph = 0.75, stroke = 2.6 } = {}) {
  const S = 512;
  const g = (S * glyph) / 24; // scale of 24-unit glyph
  const off = (S - 24 * g) / 2;
  const r = S * radius;
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${S}" height="${S}" viewBox="0 0 ${S} ${S}">
  <defs>
    <linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#8FA6FF"/><stop offset=".55" stop-color="#6C8CFF"/><stop offset="1" stop-color="#3D5CFF"/></linearGradient>
    <radialGradient id="h" cx=".3" cy=".2" r=".8"><stop offset="0" stop-color="#fff" stop-opacity=".28"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></radialGradient>
  </defs>
  <rect width="${S}" height="${S}" rx="${r}" fill="url(#g)"/>
  <rect width="${S}" height="${S}" rx="${r}" fill="url(#h)"/>
  <g transform="translate(${off} ${off + g * 0.25}) scale(${g})" fill="none" stroke="#fff" stroke-width="${stroke}" stroke-linecap="round" stroke-linejoin="round"><path d="${P}"/></g>
</svg>`;
}

function png(svgText, size, out) {
  const r = new Resvg(svgText, { fitTo: { mode: 'width', value: size } });
  mkdirSync(dirname(out), { recursive: true });
  writeFileSync(out, r.render().asPng());
  console.log('wrote', out);
}

const app = svg({ radius: 0.3, glyph: 0.75 });
const maskable = svg({ radius: 0, glyph: 0.56 });
const desktop = svg({ radius: 0.225, glyph: 0.72 });

writeFileSync(resolve(root, 'web/public/favicon.svg'), app);
png(app, 192, resolve(root, 'web/public/icons/icon-192.png'));
png(app, 512, resolve(root, 'web/public/icons/icon-512.png'));
png(maskable, 512, resolve(root, 'web/public/icons/maskable-512.png'));
png(svg({ radius: 0, glyph: 0.66 }), 180, resolve(root, 'web/public/icons/apple-touch-icon.png'));
writeFileSync(resolve(root, 'site/favicon.svg'), app);
png(app, 192, resolve(root, 'site/icon-192.png'));
png(svg({ radius: 0, glyph: 0.66 }), 180, resolve(root, 'site/apple-touch-icon.png'));
png(desktop, 1024, resolve(root, 'desktop/src-tauri/app-icon.png'));
