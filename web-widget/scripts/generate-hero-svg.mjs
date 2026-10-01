import assert from 'node:assert/strict';
import { mkdir, readFile, readdir, unlink, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';

// Original mathematical line art, generated only at authoring/build time.
// The restricted M/Q grammar cannot encode typography or external content.
const out = fileURLToPath(new URL('../public/images/hero/', import.meta.url));
const check = process.argv.includes('--check');
assert(process.argv.slice(2).every(arg => arg === '--check'), 'Only --check is supported');
const n = value => Number(value.toFixed(3));
function geometry(width, height, columns, rows, upper = false) {
  const cx = width / 2;
  const y = value => n(upper ? height - value : value);
  const longitudinal = Array.from({ length: columns }, (_, i) => {
    const x = width * (-0.4 + 1.8 * i / (columns - 1));
    return `M${cx} ${y(0)} Q${n(cx + (x - cx) * .22)} ${y(height * .38)} ${n(x)} ${y(height)}`;
  });
  const cross = Array.from({ length: rows }, (_, i) => {
    const depth = height * Math.pow((i + 1) / (rows + .4), 1.75);
    return `M0 ${y(depth)} Q${cx} ${y(depth * .87)} ${width} ${y(depth)}`;
  });
  return { width, height, viewBox: `0 0 ${width} ${height}`, paths: [...longitudinal, ...cross] };
}
const assets = new Map();
function add(name, g, indices = null) {
  const mask = indices !== null;
  const paths = mask ? indices.map(i => g.paths[i]) : g.paths;
  assert(paths.every(Boolean) && new Set(paths).size === paths.length, `${name}: invalid paths`);
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${g.width}" height="${g.height}" viewBox="${g.viewBox}" preserveAspectRatio="none" fill="none">\n<g stroke="${mask ? '#fff' : '#6EE7B7'}" stroke-opacity="${mask ? '1' : '.14'}" stroke-width="${mask ? '1.5' : '1'}" stroke-linecap="round">\n${paths.map(d => `<path vector-effect="non-scaling-stroke" d="${d}"/>`).join('\n')}\n</g>\n</svg>\n`;
  assets.set(name, { svg, g, mask, paths });
}
function routes(prefix, g, partitions) {
  const ownership = partitions.flat();
  assert.equal(new Set(ownership).size, ownership.length, `${prefix}: routes overlap`);
  assert.deepEqual([...ownership].sort((a, b) => a - b), g.paths.map((_, i) => i), `${prefix}: missing route`);
  partitions.forEach((indices, i) => add(`${prefix}${i + 1}.svg`, g, indices));
}
const upper = geometry(1680, 280, 17, 7, true);
const lower = geometry(1680, 192, 17, 7);
const mobileUpper = geometry(390, 150, 9, 3, true);
const mobileLower = geometry(390, 94, 9, 4);
// The 768/769 screenshots exposed a density jump. A shared tablet composition
// spans that breakpoint, with its own native coordinates and paired masks.
const tabletUpper = geometry(800, 150, 9, 3, true);
const tabletLower = geometry(800, 112, 9, 4);
add('hero-grid-upper-base.svg', upper);
add('hero-grid-lower-base.svg', lower);
// Three independent routes; the fourth partition is reserved exclusively for the ray.
routes('hero-grid-lower-line-', lower, [
  [3, 5, 7, 8, 18, 21], [10, 12, 14, 16, 17, 23],
  [0, 2, 4, 6, 11, 13, 19, 22], [1, 9, 15, 20],
]);
assets.set('hero-grid-lower-ray.svg', assets.get('hero-grid-lower-line-4.svg'));
assets.delete('hero-grid-lower-line-4.svg');
add('hero-mobile-upper-base.svg', mobileUpper);
add('hero-mobile-lower-base.svg', mobileLower);
routes('hero-mobile-lower-line-', mobileLower, [[0, 2, 4, 6, 9, 11], [1, 3, 5, 7, 8, 10, 12]]);
add('hero-tablet-upper-base.svg', tabletUpper);
add('hero-tablet-lower-base.svg', tabletLower);
routes('hero-tablet-lower-line-', tabletLower, [[0, 2, 4, 6, 9, 11], [1, 3, 5, 7, 8, 10, 12]]);
assert.equal(assets.size, 14);

function validate(name, svg, asset) {
  // Validate the entire XML document against a deliberately tiny SVG grammar.
  // Every attribute is allowlisted; no declarations, entities, links or embedded data.
  const number = '-?\\d+(?:\\.\\d+)?';
  const path = `M${number} ${number} Q${number} ${number} ${number} ${number}`;
  const syntax = new RegExp(`^<svg xmlns="http://www\\.w3\\.org/2000/svg" width="\\d+" height="\\d+" viewBox="0 0 \\d+ \\d+" preserveAspectRatio="none" fill="none">\\n<g stroke="(?:#fff|#6EE7B7)" stroke-opacity="(?:1|\\.14)" stroke-width="(?:1|1\\.5)" stroke-linecap="round">\\n(?:<path vector-effect="non-scaling-stroke" d="${path}"/>\\n)+</g>\\n</svg>\\n$`);
  assert(syntax.test(svg), `${name}: invalid SVG syntax or forbidden content`);
  const viewBox = svg.match(/viewBox="([^"]+)"/)[1];
  assert.equal(viewBox, asset.g.viewBox, `${name}: base/mask viewBox mismatch`);
  const paths = [...svg.matchAll(/ d="([^"]+)"/g)].map(match => match[1]);
  assert(paths.every(d => asset.g.paths.includes(d)), `${name}: non-geometric or unmatched path`);
  assert.equal(paths.length, asset.paths.length, `${name}: wrong path count`);
  assert.equal(new Set(paths).size, paths.length, `${name}: duplicate path`);
  assert(Buffer.byteLength(svg) < (asset.mask ? 1024 : 3072), `${name}: raw byte budget exceeded`);
  assert.equal(svg, asset.svg, `${name}: stale asset; regenerate with node scripts/generate-hero-svg.mjs`);
}

if (!check) {
  await mkdir(out, { recursive: true });
  for (const [name, asset] of assets) {
    validate(name, asset.svg, asset);
    await writeFile(`${out}/${name}`, asset.svg);
  }
  // Only retire the two known outputs superseded by the approved motion contract.
  for (const name of ['hero-grid-upper-mask.svg', 'hero-grid-lower-line-4.svg']) {
    await unlink(`${out}/${name}`).catch(error => { if (error.code !== 'ENOENT') throw error; });
  }
}
const files = (await readdir(out)).filter(name => name.endsWith('.svg')).sort();
assert.deepEqual(files, [...assets.keys()].sort(), 'Unexpected/missing hero SVG files');
let bytes = 0;
const signatures = new Set();
for (const name of files) {
  const svg = await readFile(`${out}/${name}`, 'utf8');
  const asset = assets.get(name);
  validate(name, svg, asset);
  bytes += gzipSync(svg, { level: 9 }).length;
  if (asset.mask) {
    const signature = `${asset.g.viewBox}:${asset.paths.join('|')}`;
    assert(!signatures.has(signature), `${name}: identical masks`);
    signatures.add(signature);
  }
}
assert(bytes < 8192, `Hero gzip budget exceeded: ${bytes}`);
console.log(`${check ? 'Verified' : 'Generated and verified'} ${files.length} original SVGs, ${bytes} bytes gzip; disjoint routes, matching bases, valid geometry-only XML.`);
