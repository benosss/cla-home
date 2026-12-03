// Encodes framebuffer stills as run-length strings for a Claude Docs widget (static SVG).
import fs from 'node:fs';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const O = require('./render.js');
const A = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
function rle(fb, fw, x0, y0, w, h) {
  let s = '';
  for (let y = y0; y < y0 + h; y++) {
    let x = x0;
    while (x < x0 + w) {
      const v = fb[y * fw + x];
      let n = 1;
      while (x + n < x0 + w && fb[y * fw + x + n] === v && n < 21) n++;
      s += A[v * 21 + n - 1];
      x += n;
    }
  }
  return s;
}
const fbOf = (opts, t) => { const e = O.create(opts); return Uint8Array.from(e.frame(t)); };
const base = { mode: 'ambient', theme: 'night', clock: 'solid', art: 'dither', speed: 34 };
const out = {};
out.full = rle(fbOf(base, 3.02), 640, 0, 0, 640, 240);
for (const c of ['solid', 'scan', 'glyph']) out['clock_' + c] = rle(fbOf({ ...base, clock: c }, 3.02), 640, 48, 4, 144, 116);
for (const a of ['dither', 'glyph', 'viz']) out['art_' + a] = rle(fbOf({ ...base, art: a }, 3.02), 640, 192, 0, 192, 236);
for (const [k, v] of Object.entries(out)) console.log(k.padEnd(12), v.length);
fs.writeFileSync('out/rle.json', JSON.stringify(out));

// ---- LZ77 over the run string: '_' + 2-char offset (1..4096) + 1-char length (5..68)
function lz(s) {
  let o = '', i = 0;
  while (i < s.length) {
    let best = 0, bo = 0;
    for (let j = Math.max(0, i - 4096); j < i; j++) {
      let l = 0;
      while (l < 68 && i + l < s.length && s[j + l] === s[i + l]) l++;
      if (l > best) { best = l; bo = i - j; }
    }
    if (best >= 5) { const off = bo - 1; o += '_' + A[off >> 6] + A[off & 63] + A[best - 5]; i += best; }
    else { o += s[i]; i++; }
  }
  return o;
}
function unlz(s) {
  let o = '';
  for (let i = 0; i < s.length; i++) {
    const c = s.charAt(i);
    if (c !== '_') { o += c; continue; }
    const off = A.indexOf(s.charAt(i + 1)) * 64 + A.indexOf(s.charAt(i + 2)) + 1, n = A.indexOf(s.charAt(i + 3)) + 5;
    for (let k = 0; k < n; k++) o += o.charAt(o.length - off);
    i += 3;
  }
  return o;
}
const D = lz(out.full);
if (unlz(D) !== out.full) throw new Error('lz round trip failed');
const river = Array.from({ length: 38 }, (_, i) => { const y = Math.min(222, i * 6); return `${i ? 'L' : 'M'}${(30 + 12 * Math.sin(y / 23)).toFixed(1)} ${y}`; }).join('');
const code = `const A = '${A}';
const D = '${D}';
const unlz = s => { let o = ''; for (let i = 0; i < s.length; i++) { const c = s.charAt(i); if (c !== '_') { o += c; continue; } const off = A.indexOf(s.charAt(i + 1)) * 64 + A.indexOf(s.charAt(i + 2)) + 1, n = A.indexOf(s.charAt(i + 3)) + 5; for (let k = 0; k < n; k++) o += o.charAt(o.length - off); i += 3; } return o; };
const runs = () => { const s = unlz(D), ink = [], art = [], gm = []; let x = 0, y0 = 0; for (let i = 0; i < s.length; i++) { const c = A.indexOf(s.charAt(i)), v = Math.floor(c / 21), n = (c % 21) + 1, seg = 'M' + x + ' ' + (y0 + 0.5) + 'h' + n; if (v === 1) { if (x >= 204 && x < 372 && y0 >= 29 && y0 < 93) art.push(seg); else ink.push(seg); } else if (v === 0 && x >= 389 && x < 631 && y0 >= 9 && y0 < 231) gm.push(seg); x += n; if (x >= 640) { x = 0; y0 += 1; } } return { ink: ink.join(''), art: art.join(''), gm: gm.join('') }; };
const R = runs();
const RIVER = '${river}';
const NIGHT = { bg: '#000', fg: '#fff', land: '#202020', water: '#111', minor: '#3c3c3c', minorCase: '#202020', major: '#585858', majorCase: '#202020', route: '#eaeaea', routeCase: '#0a0a0a', car: '#fff', carCase: '#000', ui: '#141414', uiText: '#ececec', eta: '#181818', etaEdge: '#323232', etaText: '#e2e2e2' };
const DAY = { bg: '#fff', fg: '#000', land: '#e2e2e2', water: '#c0c0c0', minor: '#fcfcfc', minorCase: '#cccccc', major: '#fff', majorCase: '#b0b0b0', route: '#2e2e2e', routeCase: '#fff', car: '#121212', carCase: '#fff', ui: '#343434', uiText: '#f5f5f5', eta: '#fcfcfc', etaEdge: '#c8c8c8', etaText: '#1c1c1c' };
const map = P => <g transform='translate(389 9)'><rect width='242' height='222' fill={P.land}/><path d={RIVER} fill='none' stroke={P.water} strokeWidth='16'/>{Array.from({ length: 11 }, (_, i) => <line key={'v' + i} x1={i * 24} y1='0' x2={i * 24} y2='222' stroke={P.minorCase} strokeWidth='2.6'/>)}{Array.from({ length: 12 }, (_, i) => <line key={'h' + i} x1='0' y1={i * 20} x2='242' y2={i * 20} stroke={P.minorCase} strokeWidth='2.6'/>)}{Array.from({ length: 11 }, (_, i) => <line key={'v2' + i} x1={i * 24} y1='0' x2={i * 24} y2='222' stroke={P.minor} strokeWidth='1.4'/>)}{Array.from({ length: 12 }, (_, i) => <line key={'h2' + i} x1='0' y1={i * 20} x2='242' y2={i * 20} stroke={P.minor} strokeWidth='1.4'/>)}<g stroke={P.majorCase} strokeWidth='5.2'><line x1='0' y1='92' x2='242' y2='112'/><line x1='120' y1='0' x2='120' y2='222'/><line x1='0' y1='200' x2='242' y2='30'/></g><g stroke={P.major} strokeWidth='3.6'><line x1='0' y1='92' x2='242' y2='112'/><line x1='120' y1='0' x2='120' y2='222'/><line x1='0' y1='200' x2='242' y2='30'/></g><path d='M120 222V101.9L242 112' fill='none' stroke={P.routeCase} strokeWidth='6.8'/><path d='M120 222V101.9L242 112' fill='none' stroke={P.route} strokeWidth='4.6'/><polygon points='120,151 128.7,171.3 120,165.5 111.3,171.3' fill={P.carCase}/><polygon points='120,154 126,168 120,164 114,168' fill={P.car}/><rect x='8' y='8' width='150' height='38' rx='6' fill={P.ui}/><polygon points='19,37 19,23 29,23 29,17 37,25 29,33 29,27 23,27 23,37' fill={P.uiText}/><rect x='8' y='186' width='226' height='28' rx='8' fill={P.eta} stroke={P.etaEdge}/></g>;
export default () => <svg viewBox='0 0 640 496' role='img' aria-label='CLA Home as a 1-bit display, night and day' shapeRendering='crispEdges' fontFamily='system-ui, sans-serif'><rect width='640' height='240' fill={NIGHT.bg}/>{map(NIGHT)}<text data-claude-text-id='n-dist' x='433' y='40' fontSize='16' fontWeight='700' fill={NIGHT.uiText}>250 m</text><text data-claude-text-id='n-street' x='433' y='51' fontSize='9' fill={NIGHT.uiText}>Main St</text><text data-claude-text-id='n-eta' x='405' y='214' fontSize='15' fontWeight='700' fill={NIGHT.etaText}>15:58</text><text data-claude-text-id='n-trip' x='471' y='213' fontSize='10' fill={NIGHT.etaText}>16 min · 9.4 km</text><path d={R.gm} stroke={NIGHT.bg} fill='none'/><path d={R.ink} stroke={NIGHT.fg} fill='none'/><path d={R.art} stroke={NIGHT.fg} fill='none'/><g transform='translate(0 256)'><rect width='640' height='240' fill={DAY.bg}/>{map(DAY)}<text data-claude-text-id='d-dist' x='433' y='40' fontSize='16' fontWeight='700' fill={DAY.uiText}>250 m</text><text data-claude-text-id='d-street' x='433' y='51' fontSize='9' fill={DAY.uiText}>Main St</text><text data-claude-text-id='d-eta' x='405' y='214' fontSize='15' fontWeight='700' fill={DAY.etaText}>15:58</text><text data-claude-text-id='d-trip' x='471' y='213' fontSize='10' fill={DAY.etaText}>16 min · 9.4 km</text><path d={R.gm} stroke={DAY.bg} fill='none'/><path d={R.ink} stroke={DAY.fg} fill='none'/><rect x='204' y='29' width='168' height='64' fill={DAY.fg}/><path d={R.art} stroke={DAY.bg} fill='none'/></g></svg>;`;
const one = code.replace(/\n/g, ' ');
if (one.includes('"') || one.includes('\\')) throw new Error('unsafe chars');
for (const bad of ['window', 'self', 'top', 'parent']) if (new RegExp('\\b' + bad + '\\b').test(one)) throw new Error('reserved: ' + bad);
fs.writeFileSync('out/widget.tsx', one);
console.log('lz', D.length, 'module', one.length);
