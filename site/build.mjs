// Builds the download page into an output dir: node site/build.mjs <outDir>
// Copies site files, bundles the Heebo font, inlines icons from shared/icons.json (<!--icon:name-->).
import { readFileSync, writeFileSync, mkdirSync, copyFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const root = resolve(here, '..');
const out = resolve(process.cwd(), process.argv[2] || '_pages');
mkdirSync(out, { recursive: true });

const icons = JSON.parse(readFileSync(join(root, 'shared/icons.json'), 'utf8'));
const svg = (name, size = 24) => {
  const d = icons[name];
  if (!d || name === '_') throw new Error('unknown icon ' + name);
  return `<svg class="ic" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${d}"/></svg>`;
};

const SKIP = new Set(['build.mjs']);
for (const f of readdirSync(here)) {
  if (SKIP.has(f) || statSync(join(here, f)).isDirectory()) continue;
  if (f.endsWith('.html')) {
    let html = readFileSync(join(here, f), 'utf8');
    html = html.replace(/<!--icon:([a-z_]+)(?::(\d+))?-->/g, (_, n, s) => svg(n, s ? +s : 24));
    html = html.replace('__IF_LOGO_PATH__', icons.if_logo);
    writeFileSync(join(out, f), html);
  } else {
    copyFileSync(join(here, f), join(out, f));
  }
}
mkdirSync(join(out, 'fonts'), { recursive: true });
copyFileSync(join(root, 'shared/fonts/Heebo-Variable.ttf'), join(out, 'fonts/Heebo-Variable.ttf'));
copyFileSync(join(root, 'shared/fonts/OFL.txt'), join(out, 'fonts/OFL.txt'));
console.log('site built to', out);
