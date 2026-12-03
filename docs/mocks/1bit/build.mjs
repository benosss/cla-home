// Builds the 1-bit Home mock: the interactive HTML page, animated GIFs and comparison PNGs.
// Usage: node build.mjs            (writes into ./out and ./home-1bit.html)
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const DIR = path.dirname(fileURLToPath(import.meta.url));
const OUT = path.join(DIR, 'out');
fs.mkdirSync(OUT, { recursive: true });
const require = createRequire(import.meta.url);
const OneBit = require('./render.js');
const { W, H, FPS } = OneBit;
const DELAY = Math.round(100 / FPS); // centiseconds

// ---------------- GIF (greyscale palette, transparent diff frames) ----------------
function lzw(indices, minCode) {
  const clear = 1 << minCode, eoi = clear + 1, out = [];
  let size = minCode + 1, next = eoi + 1, cur = 0, bits = 0, dict = new Map();
  const emit = c => { cur |= c << bits; bits += size; while (bits >= 8) { out.push(cur & 255); cur >>>= 8; bits -= 8; } };
  emit(clear);
  let prefix = indices[0];
  for (let i = 1; i < indices.length; i++) {
    const k = indices[i], key = prefix * 256 + k, c = dict.get(key);
    if (c !== undefined) { prefix = c; continue; }
    emit(prefix);
    if (next === 4096) { emit(clear); next = eoi + 1; size = minCode + 1; dict = new Map(); }
    else { if (next >= (1 << size)) size++; dict.set(key, next++); }
    prefix = k;
  }
  emit(prefix); emit(eoi);
  if (bits > 0) out.push(cur & 255);
  return Uint8Array.from(out);
}
function encodeGIF(frames, w, h, delay) {
  const pal = Buffer.alloc(768);
  pal[0] = 255; pal[1] = 0; pal[2] = 255; // index 0 = transparent
  for (let i = 1; i < 256; i++) { const g = Math.round((i - 1) * 255 / 254); pal[i * 3] = pal[i * 3 + 1] = pal[i * 3 + 2] = g; }
  const toIdx = new Uint8Array(256);
  for (let g = 0; g < 256; g++) toIdx[g] = 1 + Math.round(g * 254 / 255);
  const hdr = Buffer.alloc(13);
  hdr.write('GIF89a', 0, 'ascii'); hdr.writeUInt16LE(w, 6); hdr.writeUInt16LE(h, 8); hdr[10] = 0xF7; hdr[11] = 1; hdr[12] = 0;
  const parts = [hdr, pal, Buffer.from([0x21, 0xFF, 0x0B, ...Buffer.from('NETSCAPE2.0'), 0x03, 0x01, 0x00, 0x00, 0x00])];
  const list = [];
  let prev = null;
  for (const cur of frames) {
    let x0 = 0, y0 = 0, x1 = w - 1, y1 = h - 1;
    if (prev) {
      x0 = w; y0 = h; x1 = -1; y1 = -1;
      for (let y = 0; y < h; y++) { const o = y * w; for (let x = 0; x < w; x++) if (cur[o + x] !== prev[o + x]) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; y1 = y; } }
      if (x1 < 0) { list[list.length - 1].delay += delay; continue; }
    }
    const fw = x1 - x0 + 1, fh = y1 - y0 + 1, idx = new Uint8Array(fw * fh);
    for (let y = 0; y < fh; y++) for (let x = 0; x < fw; x++) {
      const i = (y0 + y) * w + x0 + x;
      idx[y * fw + x] = prev && cur[i] === prev[i] ? 0 : toIdx[cur[i]];
    }
    list.push({ x0, y0, fw, fh, idx, delay, transparent: !!prev });
    prev = cur;
  }
  for (const f of list) {
    parts.push(Buffer.from([0x21, 0xF9, 0x04, (1 << 2) | (f.transparent ? 1 : 0), f.delay & 255, f.delay >> 8, 0, 0]));
    const id = Buffer.alloc(10);
    id[0] = 0x2C; id.writeUInt16LE(f.x0, 1); id.writeUInt16LE(f.y0, 3); id.writeUInt16LE(f.fw, 5); id.writeUInt16LE(f.fh, 7); id[9] = 0;
    parts.push(id, Buffer.from([8]));
    const data = lzw(f.idx, 8);
    for (let i = 0; i < data.length; i += 255) { const n = Math.min(255, data.length - i); parts.push(Buffer.from([n]), Buffer.from(data.subarray(i, i + n))); }
    parts.push(Buffer.from([0]));
  }
  parts.push(Buffer.from([0x3B]));
  return Buffer.concat(parts);
}

// ---------------- PNG (8-bit greyscale) ----------------
const CRC = new Int32Array(256).map((_, n) => { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; return c; });
const crc32 = buf => { let c = -1; for (const b of buf) c = CRC[(c ^ b) & 255] ^ (c >>> 8); return (c ^ -1) >>> 0; };
function chunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
  const td = Buffer.concat([Buffer.from(type, 'ascii'), data]), crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(td));
  return Buffer.concat([len, td, crc]);
}
function encodePNG(gray, w, h) {
  const raw = Buffer.alloc((w + 1) * h);
  for (let y = 0; y < h; y++) raw.set(gray.subarray(y * w, y * w + w), y * (w + 1) + 1);
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 0;
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw, { level: 9 })), chunk('IEND', Buffer.alloc(0))]);
}

// ---------------- timelines ----------------
function run(opts, events, dur, ks) {
  const e = OneBit.create(opts), frames = ks.map(() => []), n = Math.round(dur * FPS);
  const evs = events.slice().sort((a, b) => a.t - b.t);
  let ei = 0;
  for (let f = 0; f < n; f++) {
    const t = f / FPS;
    while (ei < evs.length && evs[ei].t <= t + 1e-9) { evs[ei].fn(e, evs[ei].t); ei++; }
    e.frame(t);
    ks.forEach((k, i) => frames[i].push(e.present(new Uint8Array(W * k * H * k), k, t)));
  }
  return frames;
}
function still(opts, t, k, setup) {
  const e = OneBit.create(opts);
  if (setup) setup(e);
  e.frame(t);
  return e.present(new Uint8Array(W * k * H * k), k, t);
}
function crop(img, k, lx, ly, lw, lh) {
  const ow = W * k, w = lw * k, h = lh * k, out = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) out.set(img.subarray((ly * k + y) * ow + lx * k, (ly * k + y) * ow + lx * k + w), y * w);
  return { w, h, px: out };
}
function sheet(tiles, labels, gap, bg, fg, labelScale) {
  const lh = 7 * labelScale + gap;
  const w = tiles.reduce((s, t) => s + t.w, 0) + gap * (tiles.length + 1), h = Math.max(...tiles.map(t => t.h)) + gap * 2 + lh;
  const out = new Uint8Array(w * h).fill(bg);
  let x = gap;
  tiles.forEach((t, i) => {
    for (let y = 0; y < t.h; y++) out.set(t.px.subarray(y * t.w, y * t.w + t.w), (gap + y) * w + x);
    OneBit.grayText(out, w, labels[i], x, gap + t.h + gap * 0.6 | 0, labelScale, fg);
    x += t.w + gap;
  });
  return { w, h, px: out };
}
const save = (name, buf) => { fs.writeFileSync(path.join(OUT, name), buf); console.log(name.padEnd(22), (buf.length / 1024).toFixed(0).padStart(6), 'KB'); };

const only = process.argv[2] || 'all';
const base = { theme: 'night', clock: 'solid', art: 'dither', speed: 34 };
const showEvents = [
  { t: 0, fn: (e, t) => e.boot(t) },
  { t: 4.8, fn: (e, t) => e.nextTrack(t) },
  { t: 6.4, fn: (e, t) => e.toggleDoor(t) },
];

if (only === 'all' || only === 'gif') {
  for (const mode of ['ambient', 'maximal']) {
    const [f2, f1] = run({ ...base, mode }, showEvents, 8, [2, 1]);
    save(`${mode}-2x.gif`, encodeGIF(f2, W * 2, H * 2, DELAY));
    save(`${mode}-1x.gif`, encodeGIF(f1, W, H, DELAY));
  }
  const [d2, d1] = run({ ...base, mode: 'ambient' }, [{ t: 0.8, fn: (e, t) => e.setTheme('day', t) }, { t: 2.4, fn: (e, t) => e.nextTrack(t) }], 4.8, [2, 1]);
  save('day-2x.gif', encodeGIF(d2, W * 2, H * 2, DELAY));
  save('day-1x.gif', encodeGIF(d1, W, H, DELAY));
}
if (only === 'frames') {
  const [fr] = run({ ...base, mode: process.argv[3] || 'ambient' }, showEvents, 8, [2]);
  for (const t of [0.5, 1.3, 1.6, 4.0, 4.9, 5.1, 6.5, 6.8]) save(`f-${t}.png`, encodePNG(fr[Math.round(t * FPS)], W * 2, H * 2));
}
if (only === 'all' || only === 'png') {
  const night = still({ ...base, mode: 'ambient' }, 3.02, 2);
  save('night.png', encodePNG(night, W * 2, H * 2));
  const day = still({ ...base, mode: 'ambient', theme: 'day' }, 3.02, 2);
  save('day.png', encodePNG(day, W * 2, H * 2));
  const maxi = still({ ...base, mode: 'maximal' }, 7.42, 2);
  save('maximal.png', encodePNG(maxi, W * 2, H * 2));
  const clocks = ['solid', 'scan', 'glyph'].map(c => crop(still({ ...base, mode: 'ambient', clock: c }, 3.02, 3), 3, 48, 4, 144, 116));
  const cs = sheet(clocks, ['SOLID BLOCKS', 'SCANLINES', 'GLYPH CELLS'], 24, 0, 170, 3);
  save('clocks.png', encodePNG(cs.px, cs.w, cs.h));
  const arts = ['dither', 'glyph', 'viz'].map(a => crop(still({ ...base, mode: 'ambient', art: a }, 3.02, 2), 2, 192, 0, 192, 236));
  const as = sheet(arts, ['DITHERED COVER', 'GLYPH PORTRAIT', 'BIG VISUALISER'], 24, 0, 170, 2);
  save('art.png', encodePNG(as.px, as.w, as.h));
}

// ---------------- interactive page ----------------
const engine = fs.readFileSync(path.join(DIR, 'render.js'), 'utf8');
const page = start => `<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>CLA Home in 1-bit</title>
<style>
  body { margin: 0; font-family: var(--font-sans, -apple-system, system-ui, sans-serif); color: var(--foreground, #e6e6e6); }
  .wrap { display: flex; flex-direction: column; gap: 12px; }
  .bezel { background: #000; padding: 16px; border-radius: var(--radius, 12px); overflow-x: auto; }
  canvas { display: block; image-rendering: pixelated; image-rendering: crisp-edges; }
  .row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 12px; font-size: 12px; }
  .lab { color: var(--muted-foreground, #9a9a9a); font-size: 11px; letter-spacing: .06em; text-transform: uppercase; }
  .seg { display: inline-flex; border: 1px solid var(--border, #444); border-radius: 8px; overflow: hidden; }
  .seg button, .btn { font: inherit; font-size: 12px; padding: 5px 10px; background: transparent; color: inherit; border: 0; cursor: pointer; }
  .seg button + button { border-left: 1px solid var(--border, #444); }
  .seg button.on { background: var(--foreground, #eee); color: var(--background, #111); }
  .btn { border: 1px solid var(--border, #444); border-radius: 8px; }
  input[type=range] { width: 110px; accent-color: var(--foreground, #eee); }
  .num { font-family: var(--font-mono, ui-monospace, monospace); min-width: 60px; }
</style></head><body>
<div class="wrap">
  <div class="bezel"><canvas id="screen"></canvas></div>
  <div class="row">
    <span class="lab">Motion</span><div class="seg" data-key="mode"><button data-v="ambient" class="on">Ambient</button><button data-v="maximal">Maximal</button></div>
    <span class="lab">Theme</span><div class="seg" data-key="theme"><button data-v="night" class="on">Night</button><button data-v="day">Day</button></div>
    <span class="lab">Zoom</span><div class="seg" data-key="zoom"><button data-v="1" class="on">1x</button><button data-v="2">2x</button><button data-v="3">3x (real size)</button></div>
  </div>
  <div class="row">
    <span class="lab">Clock</span><div class="seg" data-key="clock"><button data-v="solid" class="on">Solid</button><button data-v="scan">Scanlines</button><button data-v="glyph">Glyph cells</button></div>
    <span class="lab">Art</span><div class="seg" data-key="art"><button data-v="dither" class="on">Dithered</button><button data-v="glyph">Glyph portrait</button><button data-v="viz">Visualiser</button></div>
  </div>
  <div class="row">
    <span class="lab">Speed</span><input id="speed" type="range" min="0" max="130" value="34"><span class="num" id="speedv">34 km/h</span>
    <button class="btn" id="next">Next track</button><button class="btn" id="door">Open door</button><button class="btn" id="boot">Replay boot</button>
  </div>
</div>
<script>${engine}</script>
<script>
(function () {
  var e = OneBit.create({ mode: 'ambient', theme: 'night', clock: 'solid', art: 'dither', speed: 34 });
  var cv = document.getElementById('screen'), ctx = cv.getContext('2d'), zoom = 1, k = 2, img, gray, last = -1;
  function size() {
    var dpr = globalThis.devicePixelRatio || 1;
    k = Math.max(1, Math.min(3, Math.round(zoom * dpr)));
    cv.width = e.W * k; cv.height = e.H * k;
    cv.style.width = e.W * zoom + 'px'; cv.style.height = e.H * zoom + 'px';
    img = ctx.createImageData(cv.width, cv.height); gray = new Uint8Array(cv.width * cv.height); last = -1;
  }
  size();
  var t0 = performance.now() - ${start} * 1000;
  function now() { return (performance.now() - t0) / 1000; }
  if (${start} === 0) e.boot(0);
  function loop() {
    var f = Math.floor(now() * OneBit.FPS);
    if (f !== last) {
      last = f;
      var t = f / OneBit.FPS;
      e.frame(t); e.present(gray, k, t);
      var d = img.data;
      for (var i = 0, j = 0; i < gray.length; i++, j += 4) { var g = gray[i]; d[j] = g; d[j + 1] = g; d[j + 2] = g; d[j + 3] = 255; }
      ctx.putImageData(img, 0, 0);
    }
    requestAnimationFrame(loop);
  }
  requestAnimationFrame(loop);
  document.querySelectorAll('.seg').forEach(function (seg) {
    seg.addEventListener('click', function (ev) {
      var b = ev.target.closest('button'); if (!b) return;
      seg.querySelectorAll('button').forEach(function (x) { x.classList.toggle('on', x === b); });
      var key = seg.dataset.key, v = b.dataset.v;
      if (key === 'theme') e.setTheme(v, now());
      else if (key === 'zoom') { zoom = +v; size(); }
      else e.S[key] = v;
    });
  });
  var sp = document.getElementById('speed'), spv = document.getElementById('speedv');
  sp.addEventListener('input', function () { e.S.speed = +sp.value; spv.textContent = sp.value + ' km/h'; });
  document.getElementById('next').onclick = function () { e.nextTrack(now()); };
  var door = document.getElementById('door');
  door.onclick = function () { e.toggleDoor(now()); door.textContent = e.S.door ? 'Close door' : 'Open door'; };
  document.getElementById('boot').onclick = function () { e.boot(now()); };
})();
</script>
</body></html>
`;
fs.writeFileSync(path.join(DIR, 'home-1bit.html'), page(0));
fs.writeFileSync(path.join(OUT, 'home-1bit-preview.html'), page(2.6));
console.log('home-1bit.html written');
