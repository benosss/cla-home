/* CLA Home, 1-bit mock renderer.
   One 640x240 framebuffer (0 = ground, 1 = ink, 2 = Waze shows through), presented at k x k screen
   pixels per framebuffer pixel (k = 3 on the 1920x720 head unit). Deterministic in t: the same t
   always draws the same frame, so the HTML mock and the GIF build share this file. */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.OneBit = factory();
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  const W = 640, H = 240;
  const L = {
    rail:  { x: 8,   y: 8,   w: 36,  h: 224 },
    time:  { x: 52,  y: 8,   w: 136, h: 108 },
    car:   { x: 52,  y: 124, w: 136, h: 108 },
    music: { x: 196, y: 8,   w: 184, h: 224 },
    waze:  { x: 388, y: 8,   w: 244, h: 224 },
  };
  const MX = 389, MY = 9, MW = 242, MH = 222;   // Waze interior
  const AW = 168, AH = 64;                       // album art
  const CLOCK0 = 15 * 3600 + 41 * 60 + 56;       // minute rolls over at t = 4 s
  const FPS = 12.5;

  // ---------- 5x7 caps font: [width, row0..row6], MSB = leftmost column ----------
  const FONT = {
    A: [5, 0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11], B: [5, 0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E],
    C: [5, 0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E], D: [5, 0x1C, 0x12, 0x11, 0x11, 0x11, 0x12, 0x1C],
    E: [5, 0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F], F: [5, 0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10],
    G: [5, 0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F], H: [5, 0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11],
    I: [3, 0x7, 0x2, 0x2, 0x2, 0x2, 0x2, 0x7],         J: [5, 0x07, 0x02, 0x02, 0x02, 0x02, 0x12, 0x0C],
    K: [5, 0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11], L: [5, 0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F],
    M: [5, 0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11], N: [5, 0x11, 0x11, 0x19, 0x15, 0x13, 0x11, 0x11],
    O: [5, 0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E], P: [5, 0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10],
    Q: [5, 0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D], R: [5, 0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11],
    S: [5, 0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E], T: [5, 0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04],
    U: [5, 0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E], V: [5, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04],
    W: [5, 0x11, 0x11, 0x11, 0x15, 0x15, 0x15, 0x0A], X: [5, 0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11],
    Y: [5, 0x11, 0x11, 0x11, 0x0A, 0x04, 0x04, 0x04], Z: [5, 0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F],
    0: [5, 0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E], 1: [5, 0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E],
    2: [5, 0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F], 3: [5, 0x1F, 0x02, 0x04, 0x02, 0x01, 0x11, 0x0E],
    4: [5, 0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02], 5: [5, 0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E],
    6: [5, 0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E], 7: [5, 0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08],
    8: [5, 0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E], 9: [5, 0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C],
    ' ': [3, 0, 0, 0, 0, 0, 0, 0], ':': [2, 0, 3, 3, 0, 3, 3, 0], '.': [1, 0, 0, 0, 0, 0, 0, 1],
    ',': [2, 0, 0, 0, 0, 0, 1, 2], '-': [3, 0, 0, 0, 7, 0, 0, 0], '+': [5, 0, 4, 4, 0x1F, 4, 4, 0],
    '/': [5, 1, 1, 2, 4, 8, 0x10, 0x10], '%': [5, 0x18, 0x19, 2, 4, 8, 0x13, 3], '°': [3, 2, 5, 2, 0, 0, 0, 0],
    '(': [3, 1, 2, 4, 4, 4, 2, 1], ')': [3, 4, 2, 1, 1, 1, 2, 4], '[': [3, 7, 4, 4, 4, 4, 4, 7],
    ']': [3, 7, 1, 1, 1, 1, 1, 7], '<': [4, 1, 2, 4, 8, 4, 2, 1], '>': [4, 8, 4, 2, 1, 2, 4, 8],
    '!': [1, 1, 1, 1, 1, 1, 0, 1], '?': [5, 0x0E, 0x11, 1, 2, 4, 0, 4], '·': [1, 0, 0, 0, 1, 0, 0, 0],
    '_': [5, 0, 0, 0, 0, 0, 0, 0x1F], '=': [5, 0, 0, 0x1F, 0, 0x1F, 0, 0], '#': [5, 0x0A, 0x0A, 0x1F, 0x0A, 0x1F, 0x0A, 0x0A],
    '*': [5, 0, 4, 0x15, 0x0E, 0x15, 4, 0], '&': [5, 0x0C, 0x12, 0x14, 0x08, 0x15, 0x12, 0x0D],
    '@': [5, 0x0E, 0x11, 0x17, 0x15, 0x17, 0x10, 0x0E], '$': [5, 4, 0x0F, 0x14, 0x0E, 5, 0x1E, 4],
    '\\': [5, 0x10, 0x10, 8, 4, 2, 1, 1], '|': [1, 1, 1, 1, 1, 1, 1, 1], "'": [1, 1, 1, 0, 0, 0, 0, 0],
  };
  const gl = ch => FONT[ch] || FONT['?'];
  function textW(s, scale, track) {
    scale = scale || 1; track = track === undefined ? 1 : track;
    let w = 0, n = 0;
    for (const ch of s) { w += gl(ch)[0]; n++; }
    return n ? (w + (n - 1) * track) * scale : 0;
  }
  // Text straight into a greyscale buffer (labels on the comparison sheets, Waze's own UI).
  function grayText(buf, bw, s, x, y, scale, g) {
    let cx = x;
    const bh = buf.length / bw;
    for (const ch of s) {
      const G = gl(ch), gw = G[0];
      for (let r = 0; r < 7; r++) for (let c = 0; c < gw; c++) if (G[r + 1] & (1 << (gw - 1 - c)))
        for (let j = 0; j < scale; j++) for (let i = 0; i < scale; i++) {
          const X = cx + c * scale + i, Y = y + r * scale + j;
          if (X >= 0 && X < bw && Y >= 0 && Y < bh) buf[Y * bw + X] = g;
        }
      cx += (gw + 1) * scale;
    }
  }

  // ---------- glyph cells (4x4, 3x3 glyph + 1 px gutter): ' ' · + × □ ▪ ■ ----------
  const CELL = [[0, 0, 0, 0], [0, 4, 0, 0], [4, 14, 4, 0], [10, 4, 10, 0], [14, 10, 14, 0], [14, 14, 14, 0], [15, 15, 15, 15]];
  function putCell(buf, bw, x, y, idx) {
    const c = CELL[idx];
    for (let j = 0; j < 4; j++) { const b = c[j]; if (b) for (let i = 0; i < 4; i++) if (b & (8 >> i)) buf[(y + j) * bw + x + i] = 1; }
  }

  // ---------- 11x11 icons ----------
  const ICON = {
    home: ['.....#.....', '....###....', '...##.##...', '..##...##..', '.##.....##.', '##.......##', '.#.......#.', '.#..###..#.', '.#..#.#..#.', '.#..#.#..#.', '.#########.'],
    music: ['...........', '....#######', '....#######', '....#.....#', '....#.....#', '....#.....#', '..###...###', '.####..####', '.####..####', '..##....##.', '...........'],
    phone: ['##.........', '###........', '###........', '.##........', '.##........', '..##.......', '...##......', '....##..###', '.....######', '........###', '...........'],
    car: ['...........', '...#####...', '..#.....#..', '.#.......#.', '###########', '#.........#', '#.##...##.#', '#.........#', '###########', '.##.....##.', '...........'],
    apps: ['####...####', '#..#...#..#', '#..#...#..#', '####...####', '...........', '...........', '...........', '####...####', '#..#...#..#', '#..#...#..#', '####...####'],
    search: ['..####.....', '.#....#....', '#......#...', '#......#...', '#......#...', '#......#...', '.#....#....', '..####.#...', '.......##..', '........##.', '.........##'],
    expand: ['......#####', '.........##', '........#.#', '.......#..#', '......#...#', '...........', '#...#......', '#..#.......', '#.#........', '##.........', '#####......'],
    turn: ['...........', '.......#...', '.......##..', '.......###.', '..#########', '..#########', '..##...###.', '..##...##..', '..##...#...', '..##.......', '..##.......'],
  };

  // ---------- maths ----------
  const clamp = (v, a, b) => (v < a ? a : v > b ? b : v);
  const frac = v => v - Math.floor(v);
  function hash3(a, b, c) {
    let h = Math.imul(a | 0, 374761393) ^ Math.imul(b | 0, 668265263) ^ Math.imul(c | 0, 1274126177);
    h = Math.imul(h ^ (h >>> 13), 1103515245);
    h ^= h >>> 16;
    return (h >>> 0) / 4294967296;
  }
  function vnoise(x, y, s) {
    const xi = Math.floor(x), yi = Math.floor(y), xf = x - xi, yf = y - yi;
    const u = xf * xf * (3 - 2 * xf), v = yf * yf * (3 - 2 * yf);
    const a = hash3(xi, yi, s), b = hash3(xi + 1, yi, s), c = hash3(xi, yi + 1, s), d = hash3(xi + 1, yi + 1, s);
    return a + (b - a) * u + (c - a) * v + (a - b - c + d) * u * v;
  }
  function bayer(n) {
    let m = [[0]], s = 1;
    while (s < n) {
      const s2 = s * 2, nm = [];
      for (let y = 0; y < s2; y++) {
        const row = [];
        for (let x = 0; x < s2; x++) row.push(4 * m[y % s][x % s] + [0, 2, 3, 1][(y < s ? 0 : 2) + (x < s ? 0 : 1)]);
        nm.push(row);
      }
      m = nm; s = s2;
    }
    return m;
  }
  const B8 = bayer(8);
  const bay = (x, y) => (B8[y & 7][x & 7] + 0.5) / 64;

  function atkinson(lum, w, h) {
    const e = Float32Array.from(lum), out = new Uint8Array(w * h);
    const add = (x, y, v) => { if (x >= 0 && x < w && y < h) e[y * w + x] += v; };
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x, o = e[i], n = o >= 0.5 ? 1 : 0, er = (o - n) / 8;
      out[i] = n;
      add(x + 1, y, er); add(x + 2, y, er); add(x - 1, y + 1, er); add(x, y + 1, er); add(x + 1, y + 1, er); add(x, y + 2, er);
    }
    return out;
  }

  // ---------- covers (procedural stand-ins for album art), u,v in 0..1 ----------
  const ASP = AW / AH;
  function coverSea(u, v) {
    const sx = (u - 0.66) * ASP, sy = v - 0.34, d2 = sx * sx + sy * sy, horizon = 0.62;
    let L;
    if (v < horizon) {
      L = 0.08 + 0.3 * (v / horizon) + 0.95 * Math.exp(-d2 / 0.018) + 0.22 * Math.exp(-d2 / 0.09);
    } else {
      L = 0.26 + 0.1 * (v - horizon) / (1 - horizon);
      const col = Math.exp(-Math.pow((u - 0.66) * ASP, 2) / 0.05);
      if (Math.sin(v * 110) > 0.5) L += 0.6 * col;
      if (Math.abs(v - 0.76) < 0.016 && u > 0.1 && u < 0.5) L = 0.8;
      if (Math.abs(v - 0.9) < 0.016 && u > 0.22 && u < 0.56) L = 0.8;
    }
    return clamp(L, 0, 1);
  }
  function coverMoon(u, v) {
    let L = 0.05 + 0.2 * v;
    const mx = (u - 0.28) * ASP, my = v - 0.34, md = Math.hypot(mx, my);
    if (md < 0.17) L = Math.hypot((u - 0.315) * ASP, v - 0.3) < 0.15 ? 0.1 : 0.96;
    else L += 0.2 * Math.exp(-(md - 0.17) * (md - 0.17) / 0.008);
    if (v < 0.5 && hash3(Math.floor(u * AW), Math.floor(v * AH), 4) > 0.982) L = 1;
    const r1 = 0.56 + 0.1 * Math.sin(u * 9) + 0.05 * Math.sin(u * 23 + 1);
    const r2 = 0.74 + 0.06 * Math.sin(u * 6 + 2) + 0.04 * Math.sin(u * 17);
    if (v > r1) L = 0.36 - 0.12 * (v - r1);
    if (v > r2) L = 0.12;
    return clamp(L, 0, 1);
  }
  function coverTunnel(u, v) {
    const x = (u - 0.5) * ASP, y = v - 0.5, r = Math.hypot(x, y) + 1e-3, a = Math.atan2(y, x);
    let L = (0.5 + 0.5 * Math.sin(2.4 / r)) * 0.8 * Math.min(1, r * 2.4) + 0.14 * (0.5 + 0.5 * Math.sin(a * 8)) * Math.min(1, r * 1.5);
    if (r < 0.05) L = 1;
    return clamp(L, 0, 1);
  }
  const COVERS = [coverSea, coverMoon, coverTunnel];
  const TRACKS = [
    { title: 'OCEAN STATIC', artist: 'TIDEWATER', src: 'SPOTIFY', dur: 228 },
    { title: 'LOW BEAM', artist: 'HALOGEN', src: 'SPOTIFY', dur: 201 },
    { title: 'CARBON DUSK', artist: 'MERIDIAN', src: 'YT MUSIC', dur: 254 },
  ];
  const SCRAMBLE = '#%&@$*+=<>/?0123456789ABCDEFXZ';
  const pad2 = n => (n < 10 ? '0' : '') + n;
  const hhmm = s => pad2(Math.floor(s / 3600) % 24) + ':' + pad2(Math.floor(s / 60) % 60);
  const fmt = s => { s = Math.max(0, Math.floor(s)); return Math.floor(s / 60) + ':' + pad2(s % 60); };

  // ---------- Waze map (greyscale, not 1-bit: it is Waze's own surface) ----------
  function distSeg(px, py, ax, ay, bx, by) {
    const dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
    const u = l2 ? clamp(((px - ax) * dx + (py - ay) * dy) / l2, 0, 1) : 0;
    return Math.hypot(ax + u * dx - px, ay + u * dy - py);
  }
  function sdRR(x, y, bx, by, bw, bh, r) {
    const qx = Math.abs(x - bx - bw / 2) - bw / 2 + r, qy = Math.abs(y - by - bh / 2) - bh / 2 + r;
    return Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) - r;
  }
  function inPoly(x, y, pts) {
    let ins = false;
    for (let i = 0, j = pts.length - 1; i < pts.length; j = i++) {
      const xi = pts[i][0], yi = pts[i][1], xj = pts[j][0], yj = pts[j][1];
      if ((yi > y) !== (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) ins = !ins;
    }
    return ins;
  }
  function buildMap(k, day) {
    const w = MW * k, h = MH * k, out = new Uint8Array(w * h);
    const P = day
      ? { land: 226, park: 212, water: 192, minor: 252, minorCase: 204, major: 255, majorCase: 176, route: 46, routeCase: 255, car: 18, carCase: 255, ui: 52, uiText: 245, eta: 252, etaEdge: 200, etaText: 28 }
      : { land: 32, park: 40, water: 17, minor: 60, minorCase: 32, major: 88, majorCase: 32, route: 234, routeCase: 10, car: 255, carCase: 0, ui: 20, uiText: 236, eta: 24, etaEdge: 50, etaText: 226 };
    const majors = [[0, 92, 242, 112], [120, -10, 120, 232], [0, 200, 242, 30]];
    const route = [[120, 232], [120, 101.9], [242, 112]];
    const mix = (a, b, f) => a + (b - a) * f;
    for (let iy = 0; iy < h; iy++) for (let ix = 0; ix < w; ix++) {
      const x = (ix + 0.5) / k, y = (iy + 0.5) / k;
      const cov = (d, hw) => clamp(0.5 + (hw - d) * k, 0, 1);
      let c = P.land;
      const pk = vnoise(x * 0.035, y * 0.035, 3);
      if (pk > 0.66) c = mix(c, P.park, clamp((pk - 0.66) * 20, 0, 1));
      const wc = cov(Math.abs(x - (30 + 12 * Math.sin(y / 23))), 8);
      c = mix(c, P.water, wc);
      const dm = Math.min(Math.abs(x - 24 * Math.round(x / 24)), Math.abs(y - 20 * Math.round(y / 20)));
      if (day) c = mix(c, P.minorCase, cov(dm, 1.3) * (1 - wc));
      c = mix(c, P.minor, cov(dm, 0.7) * (1 - wc));
      let dM = 1e9;
      for (const s of majors) dM = Math.min(dM, distSeg(x, y, s[0], s[1], s[2], s[3]));
      c = mix(c, P.majorCase, cov(dM, 2.6)); c = mix(c, P.major, cov(dM, 1.8));
      const dR = Math.min(distSeg(x, y, route[0][0], route[0][1], route[1][0], route[1][1]), distSeg(x, y, route[1][0], route[1][1], route[2][0], route[2][1]));
      c = mix(c, P.routeCase, cov(dR, 3.4)); c = mix(c, P.route, cov(dR, 2.3));
      out[iy * w + ix] = c;
    }
    // car chevron, 4x4 supersampled
    const cx0 = 120, cy0 = 162, shape = [[0, -8], [6, 6], [0, 2], [-6, 6]];
    const caseP = shape.map(p => [cx0 + p[0] * 1.45, cy0 + p[1] * 1.45 + 0.6]), fillP = shape.map(p => [cx0 + p[0], cy0 + p[1]]);
    for (let iy = Math.floor((cy0 - 14) * k); iy < (cy0 + 12) * k; iy++) for (let ix = Math.floor((cx0 - 11) * k); ix < (cx0 + 11) * k; ix++) {
      let a = 0, b = 0;
      for (let sj = 0; sj < 4; sj++) for (let si = 0; si < 4; si++) {
        const x = (ix + (si + 0.5) / 4) / k, y = (iy + (sj + 0.5) / 4) / k;
        if (inPoly(x, y, caseP)) a++;
        if (inPoly(x, y, fillP)) b++;
      }
      const i = iy * w + ix;
      out[i] = mix(mix(out[i], P.carCase, a / 16), P.car, b / 16);
    }
    // Waze's own banner and ETA bar
    const box = (bx, by, bw, bh, r, fill, edge) => {
      for (let iy = Math.floor(by * k) - 1; iy < (by + bh) * k + 1; iy++) for (let ix = Math.floor(bx * k) - 1; ix < (bx + bw) * k + 1; ix++) {
        if (ix < 0 || iy < 0 || ix >= w || iy >= h) continue;
        const d = sdRR((ix + 0.5) / k, (iy + 0.5) / k, bx, by, bw, bh, r), i = iy * w + ix;
        if (edge !== undefined) out[i] = mix(out[i], edge, clamp(0.5 - (d - 0.8) * k, 0, 1));
        out[i] = mix(out[i], fill, clamp(0.5 - d * k, 0, 1));
      }
    };
    box(8, 8, 150, 38, 6, P.ui);
    const tr = ICON.turn;
    for (let j = 0; j < 11; j++) for (let i = 0; i < 11; i++) if (tr[j][i] === '#')
      for (let sj = 0; sj < 2 * k; sj++) for (let si = 0; si < 2 * k; si++) out[(Math.round(15 * k) + j * 2 * k + sj) * w + Math.round(15 * k) + i * 2 * k + si] = P.uiText;
    grayText(out, w, '250 M', 44 * k, 14 * k, 2 * k, P.uiText);
    grayText(out, w, 'MAIN ST', 44 * k, 32 * k, k, P.uiText);
    box(8, MH - 36, MW - 16, 28, 8, P.eta, P.etaEdge);
    grayText(out, w, '15:58', 16 * k, (MH - 29) * k, 2 * k, P.etaText);
    grayText(out, w, '16 MIN · 9.4 KM', 82 * k, (MH - 25) * k, k, P.etaText);
    return out;
  }

  // =====================================================================================
  function create(opts) {
    opts = opts || {};
    const S = {
      mode: opts.mode || 'ambient', theme: opts.theme || 'night', prevTheme: opts.theme || 'night', themeAt: -100,
      clock: opts.clock || 'solid', art: opts.art || 'dither', speed: opts.speed === undefined ? 34 : opts.speed,
      track: 0, prevTrack: null, trackAt: -100, pos0: -28,
      door: false, doorAt: -100, bootAt: -100, phase: 0, lastT: 0, peaks: new Float32Array(42),
    };
    const fb = new Uint8Array(W * H), bootFb = new Uint8Array(W * H);
    let T = fb, cx0 = 0, cy0 = 0, cx1 = W, cy1 = H;

    // ---------- primitives ----------
    function clip(x, y, w, h) { cx0 = Math.max(0, x); cy0 = Math.max(0, y); cx1 = Math.min(W, x + w); cy1 = Math.min(H, y + h); }
    function noclip() { cx0 = 0; cy0 = 0; cx1 = W; cy1 = H; }
    function px(x, y, v) {
      if (x < cx0 || y < cy0 || x >= cx1 || y >= cy1) return;
      const i = y * W + x;
      if (v === 3) { if (T[i] < 2) T[i] ^= 1; } else T[i] = v;
    }
    function rect(x, y, w, h, v) { for (let j = y; j < y + h; j++) for (let i = x; i < x + w; i++) px(i, j, v); }
    function hline(x0, x1, y, v) { for (let i = x0; i <= x1; i++) px(i, y, v); }
    function vline(x, y0, y1, v) { for (let j = y0; j <= y1; j++) px(x, j, v); }
    function dotted(x0, x1, y, v) { for (let i = x0; i <= x1; i += 2) px(i, y, v); }
    function line(x0, y0, x1, y1, v) {
      const dx = Math.abs(x1 - x0), sx = x0 < x1 ? 1 : -1, dy = -Math.abs(y1 - y0), sy = y0 < y1 ? 1 : -1;
      let err = dx + dy;
      for (;;) {
        px(x0, y0, v);
        if (x0 === x1 && y0 === y1) break;
        const e2 = 2 * err;
        if (e2 >= dy) { err += dy; x0 += sx; }
        if (e2 <= dx) { err += dx; y0 += sy; }
      }
    }
    function circleFill(cx, cy, r, v) { for (let j = -r; j <= r; j++) for (let i = -r; i <= r; i++) if (i * i + j * j <= r * r + r * 0.8) px(cx + i, cy + j, v); }
    function ring(cx, cy, r) { for (let j = -r - 1; j <= r + 1; j++) for (let i = -r - 1; i <= r + 1; i++) if (Math.abs(Math.hypot(i, j) - r) < 0.5 && ((i + j) & 1) === 0) px(cx + i, cy + j, 1); }
    function sprite(rows, x, y, v) { for (let j = 0; j < rows.length; j++) for (let i = 0; i < rows[j].length; i++) if (rows[j][i] === '#') px(x + i, y + j, v); }
    function cell(x, y, idx, v) {
      if (!idx) return;
      const c = CELL[idx];
      for (let j = 0; j < 4; j++) { const b = c[j]; if (b) for (let i = 0; i < 4; i++) if (b & (8 >> i)) px(x + i, y + j, v === undefined ? 1 : v); }
    }
    function card(b, fill) {
      const x = b.x, y = b.y, w = b.w, h = b.h;
      rect(x, y, w, h, fill || 0);
      hline(x + 2, x + w - 3, y, 1); hline(x + 2, x + w - 3, y + h - 1, 1);
      vline(x, y + 2, y + h - 3, 1); vline(x + w - 1, y + 2, y + h - 3, 1);
      px(x + 1, y + 1, 1); px(x + w - 2, y + 1, 1); px(x + 1, y + h - 2, 1); px(x + w - 2, y + h - 2, 1);
      for (const c of [[x, y], [x + 1, y], [x, y + 1], [x + w - 1, y], [x + w - 2, y], [x + w - 1, y + 1],
        [x, y + h - 1], [x + 1, y + h - 1], [x, y + h - 2], [x + w - 1, y + h - 1], [x + w - 2, y + h - 1], [x + w - 1, y + h - 2]]) px(c[0], c[1], 0);
    }
    function dot(x, y, s, style, v) {
      if (s === 1 || style === 'solid') { rect(x, y, s, s, v); return; }
      if (style === 'scan') { for (let j = 0; j < s; j += 2) hline(x, x + s - 1, y + j, v); return; }
      for (let j = 0; j < s - 1; j++) for (let i = 0; i < s - 1; i++) if (j === 0 || j === s - 2 || i === 0 || i === s - 2) px(x + i, y + j, v);
    }
    function text(s, x, y, o) {
      o = o || {};
      const scale = o.scale || 1, v = o.v === undefined ? 1 : o.v, track = o.track === undefined ? 1 : o.track, style = o.style || 'solid';
      let cx = x, n = 0;
      for (const ch of s) {
        const g = gl(ch), gw = g[0];
        for (let r = 0; r < 7; r++) {
          const bits = g[r + 1];
          if (bits) for (let c = 0; c < gw; c++) if (bits & (1 << (gw - 1 - c))) dot(cx + c * scale, y + r * scale, scale, style, v);
        }
        cx += (gw + track) * scale; n++;
      }
      return n ? cx - x - track * scale : 0;
    }
    function chip(label, x, yb, inverted) {
      const w = textW(label) + 6;
      rect(x, yb - 5, w, 11, inverted ? 1 : 0);
      if (!inverted) { hline(x, x + w - 1, yb - 5, 1); hline(x, x + w - 1, yb + 5, 1); vline(x, yb - 5, yb + 5, 1); vline(x + w - 1, yb - 5, yb + 5, 1); }
      text(label, x + 3, yb - 3, { v: inverted ? 0 : 1 });
      return w;
    }
    function cropMarks(x, y, w, h) {
      hline(x - 2, x + 1, y - 2, 1); vline(x - 2, y - 2, y + 1, 1);
      hline(x + w - 2, x + w + 1, y - 2, 1); vline(x + w + 1, y - 2, y + 1, 1);
      hline(x - 2, x + 1, y + h + 1, 1); vline(x - 2, y + h - 2, y + h + 1, 1);
      hline(x + w - 2, x + w + 1, y + h + 1, 1); vline(x + w + 1, y + h - 2, y + h + 1, 1);
    }
    function decoded(str, t0, t, seed) {
      const el = t - t0;
      if (el > 2 || el < 0) return str;
      let out = '';
      for (let i = 0; i < str.length; i++) {
        const ch = str[i];
        if (ch === ' ' || el > 0.12 + i * 0.05) { out += ch; continue; }
        out += SCRAMBLE[Math.floor(hash3(i, Math.floor(t * FPS), seed) * SCRAMBLE.length)];
      }
      return out;
    }

    // ---------- glyph field behind the cards ----------
    let fieldCells = null;
    function buildField() {
      fieldCells = [];
      const boxes = [L.rail, L.time, L.car, L.music, L.waze];
      for (let cy = 0; cy < H / 4; cy++) for (let cx = 0; cx < W / 4; cx++) {
        const x = cx * 4, y = cy * 4;
        if (!boxes.some(b => x >= b.x && x + 3 < b.x + b.w && y >= b.y && y + 3 < b.y + b.h)) fieldCells.push([cx, cy]);
      }
    }
    function drawField() {
      if (!fieldCells) buildField();
      const max = S.mode === 'maximal', ph = S.phase, th = max ? 0.36 : 0.47;
      for (const c of fieldCells) {
        const n = vnoise(c[0] * 0.16 + ph, c[1] * 0.21 - ph * 0.4, 7) * 0.7 + vnoise(c[0] * 0.45 - ph * 1.6, c[1] * 0.45 + ph * 0.5, 11) * 0.3;
        if (n < th) continue;
        const idx = Math.min(max ? 6 : 5, 1 + Math.floor((n - th) / (1 - th) * (max ? 8 : 6)));
        cell(c[0] * 4, c[1] * 4, idx);
      }
    }

    // ---------- rail ----------
    function drawRail() {
      const b = L.rail;
      card(b);
      const names = ['home', 'music', 'phone', 'car', 'apps'];
      for (let i = 0; i < 5; i++) {
        const iy = b.y + 12 + Math.round(i * (b.h - 24 - 27) / 4), ix = b.x + 5;
        if (i === 0) {
          rect(ix, iy, 27, 27, 1);
          for (const c of [[ix, iy], [ix + 26, iy], [ix, iy + 26], [ix + 26, iy + 26]]) px(c[0], c[1], 0);
          sprite(ICON[names[i]], ix + 8, iy + 8, 0);
        } else sprite(ICON[names[i]], ix + 8, iy + 8, 1);
      }
    }

    // ---------- time and weather ----------
    function drawClock(t, x, y) {
      const secs = CLOCK0 + t, cur = hhmm(secs), old = hhmm(secs - 0.4);
      const since = frac(secs / 60) * 60, wiping = since < 0.4 && cur !== old, p = wiping ? since / 0.4 : 1;
      const xs = [0, 24, 60, 84], ci = [0, 1, 3, 4];
      for (let i = 0; i < 4; i++) {
        const dx = x + xs[i], nc = cur[ci[i]], oc = old[ci[i]];
        if (wiping && nc !== oc) {
          const wy = y + Math.round(28 * p);
          clip(dx, y, 20, wy - y); text(nc, dx, y, { scale: 4, style: S.clock });
          clip(dx, wy, 20, y + 28 - wy); text(oc, dx, y, { scale: 4, style: S.clock });
          noclip(); hline(dx - 1, dx + 20, wy, 1);
        } else text(nc, dx, y, { scale: 4, style: S.clock });
      }
      if (frac(secs) < 0.5) text(':', x + 48, y, { scale: 4, style: S.clock });
    }
    function weatherIcon(x, y, phase) {
      for (let j = -3; j <= 3; j++) for (let i = -3; i <= 3; i++) if (i * i + j * j <= 9.5) px(x + 5 + i, y + 5 + j, 1);
      const dirs = phase ? [[1, 0], [0, 1], [-1, 0], [0, -1]] : [[1, 1], [-1, 1], [-1, -1], [1, -1]];
      for (const d of dirs) { const r0 = d[0] && d[1] ? 4 : 5; for (let k = 0; k < 2; k++) px(x + 5 + d[0] * (r0 + k), y + 5 + d[1] * (r0 + k), 1); }
      const inC = (i, j) => j <= 14 && ((i - 8) ** 2 + (j - 11) ** 2 <= 9.5 || (i - 11.5) ** 2 + (j - 8.5) ** 2 <= 12.5 || (i - 14.5) ** 2 + (j - 11.5) ** 2 <= 6.5 || (i >= 8 && i <= 15 && j >= 11 && j <= 14));
      for (let j = 3; j <= 15; j++) for (let i = 3; i <= 18; i++) if (inC(i, j)) {
        const edge = !inC(i - 1, j) || !inC(i + 1, j) || !inC(i, j - 1) || !inC(i, j + 1);
        px(x + i, y + j, edge ? 1 : 0);
      }
    }
    function drawTime(t) {
      const b = L.time, x = b.x, y = b.y, max = S.mode === 'maximal';
      card(b);
      const sy = y + 10, hs = [2, 4, 5, 7];
      for (let i = 0; i < 4; i++) rect(x + 8 + i * 3, sy + 7 - hs[i], 2, hs[i], 1);
      text('SIM 4G · IPHONE', x + 23, sy);
      drawClock(t, x + 8, y + 24);
      text('FRIDAY 20 NOVEMBER', x + 8, y + 58);
      dotted(x + 8, x + b.w - 9, y + 72, 1);
      weatherIcon(x + 7, y + 79, Math.floor(t / (max ? 0.25 : 0.7)) % 2);
      const tw = text('26°', x + 29, y + 82, { scale: 2 });
      text('PARTLY', x + 29 + tw + 6, y + 82); text('CLOUDY', x + 29 + tw + 6, y + 90);
    }

    // ---------- car ----------
    function carSprite(x, y, open, visible) {
      const inB = (i, j) => {
        if (i < 0 || i > 46 || j < 3 || j > 19) return false;
        const r = i < 23 ? 4 : 6, cx = i < r ? r : i > 46 - r ? 46 - r : i, cy = j < 3 + r ? 3 + r : j > 19 - r ? 19 - r : j;
        return (i - cx) ** 2 + (j - cy) ** 2 <= r * r + r * 0.6;
      };
      for (let j = 3; j <= 19; j++) for (let i = 0; i <= 46; i++) if (inB(i, j) && (!inB(i - 1, j) || !inB(i + 1, j) || !inB(i, j - 1) || !inB(i, j + 1))) px(x + i, y + j, 1);
      for (const w of [[7, 1], [33, 1], [7, 20], [33, 20]]) rect(x + w[0], y + w[1], 6, 2, 1);
      rect(x + 28, y + 1, 2, 2, 1); rect(x + 28, y + 20, 2, 2, 1);
      for (let i = 29; i <= 33; i++) vline(x + i, y + 6 + (i >= 32 ? 1 : 0), y + 16 - (i >= 32 ? 1 : 0), 1);
      hline(x + 15, x + 28, y + 6, 1); hline(x + 15, x + 28, y + 16, 1);
      rect(x + 11, y + 7, 3, 9, 1);
      hline(x + 37, x + 42, y + 8, 1); hline(x + 37, x + 42, y + 14, 1);
      px(x + 22, y + 4, 1); px(x + 22, y + 5, 1); px(x + 22, y + 17, 1); px(x + 22, y + 18, 1);
      if (open) {
        hline(x + 23, x + 29, y + 3, 0);
        if (visible) { line(x + 30, y + 3, x + 24, y - 3, 1); line(x + 29, y + 3, x + 23, y - 3, 1); }
      }
    }
    function stat(label, val, unit, x, y) {
      text(label, x, y);
      const w = text(val, x, y + 9, { scale: 2 });
      if (unit) text(unit, x + w + 3, y + 16);
    }
    function drawCar(t) {
      const b = L.car, x = b.x, y = b.y;
      card(b);
      chip('//CLA 180', x + 6, y, true);
      const open = S.door, blink = frac((t - S.doorAt) * 2) < 0.5;
      const label = open ? 'DOOR OPEN' : 'ALL CLOSED';
      chip(label, x + b.w - 6 - (textW(label) + 6), y, open && blink);
      carSprite(x + 8, y + 16, open, !open || blink);
      text('ODO', x + 64, y + 18); text('70,129 KM', x + 64, y + 27);
      dotted(x + 8, x + b.w - 9, y + 46, 1);
      stat('RANGE', '512', 'KM', x + 8, y + 52);
      stat('AVG SPEED', '34', 'KM/H', x + 72, y + 52);
      stat('CLIMATE', '21.5°', '', x + 8, y + 79);
      stat('TRIP', '0:42', '', x + 72, y + 79);
    }

    // ---------- music ----------
    const artCache = {};
    function artData(ti) {
      if (artCache[ti]) return artCache[ti];
      const fn = COVERS[ti], lum = new Float32Array(AW * AH);
      for (let j = 0; j < AH; j++) for (let i = 0; i < AW; i++) lum[j * AW + i] = fn((i + 0.5) / AW, (j + 0.5) / AH);
      const cellL = new Float32Array(42 * 16);
      for (let cy = 0; cy < 16; cy++) for (let cx = 0; cx < 42; cx++) {
        let s = 0;
        for (let j = 0; j < 4; j++) for (let i = 0; i < 4; i++) s += lum[(cy * 4 + j) * AW + cx * 4 + i];
        cellL[cy * 42 + cx] = s / 16;
      }
      return (artCache[ti] = { lum, dN: atkinson(lum, AW, AH), dD: atkinson(lum.map(v => 1 - v), AW, AH), cell: cellL });
    }
    function artBits(ti, t, isDay) {
      const A = artData(ti), max = S.mode === 'maximal', f = Math.floor(t * FPS);
      if (S.art === 'dither') {
        if (!max) return isDay ? A.dD : A.dN;
        const l2 = new Float32Array(AW * AH);
        for (let i = 0; i < l2.length; i++) { const v = A.lum[i] + (hash3(i, f, 3) - 0.5) * 0.14; l2[i] = isDay ? 1 - v : v; }
        return atkinson(l2, AW, AH);
      }
      const out = new Uint8Array(AW * AH);
      for (let cy = 0; cy < 16; cy++) for (let cx = 0; cx < 42; cx++) {
        let l = A.cell[cy * 42 + cx];
        if (isDay) l = 1 - l;
        l += (max ? 0.12 : 0.07) * Math.sin(cx * 0.55 + cy * 0.8 - t * (max ? 4.2 : 1.6));
        if (max && hash3(cx, cy, f) < 0.03) l = hash3(cy, cx, f + 1);
        putCell(out, AW, cx * 4, cy * 4, clamp(Math.round(l * 6.6 - 0.3), 0, 6));
      }
      return out;
    }
    function level(col, t) {
      const energy = 0.45 + 0.55 * Math.min(1, S.speed / 100), beat = Math.exp(-((t * 2) % 1) * 5), pos = col / 42;
      const bass = Math.max(0, 1 - pos * 2.2), mid = 0.5 + 0.5 * Math.sin(t * 3.1 + col * 0.45) * Math.sin(t * 1.27 - col * 0.21);
      const nz = hash3(col, Math.floor(t * FPS), 5);
      return clamp(energy * (0.12 + 0.62 * beat * bass + 0.42 * mid * (0.55 + 0.45 * nz) * (1 - 0.35 * pos)), 0, 1);
    }
    function drawVizSmall(x, y, t) {
      const max = S.mode === 'maximal';
      for (let c = 0; c < 42; c++) {
        const l = level(c, t) * 4;
        for (let r = 0; r < 4; r++) {
          const f = l - r;
          let idx = 0;
          if (f >= 1) idx = max && r === 0 ? 6 : 5; else if (f > 0.66) idx = max ? 3 : 4; else if (f > 0.33) idx = 2; else if (f > 0.08) idx = 1;
          cell(x + c * 4, y + (3 - r) * 4, idx);
        }
      }
    }
    function drawVizBig(x, y, t) {
      const max = S.mode === 'maximal', rows = 21;
      for (let c = 0; c < 42; c++) {
        const l = level(c, t);
        S.peaks[c] = Math.max(l, S.peaks[c] - 0.025);
        if (max) {
          const hr = l * 10.5;
          for (let r = 0; r <= 10; r++) {
            const f = hr - r, idx = f >= 1 ? (r < 3 ? 6 : r < 6 ? 5 : 3) : f > 0.5 ? 2 : f > 0.1 ? 1 : 0;
            if (idx) { cell(x + c * 4, y + (10 - r) * 4, idx); if (r) cell(x + c * 4, y + (10 + r) * 4, idx); }
          }
        } else {
          const hr = l * rows;
          for (let r = 0; r < rows; r++) {
            const f = hr - r;
            const idx = f >= 1 ? (r < 6 ? 5 : r < 12 ? 4 : 3) : f > 0.5 ? 2 : f > 0.1 ? 1 : 0;
            cell(x + c * 4, y + (rows - 1 - r) * 4, idx);
          }
          const pr = Math.min(rows - 1, Math.floor(S.peaks[c] * rows));
          if (pr > Math.floor(hr)) cell(x + c * 4, y + (rows - 1 - pr) * 4, 1);
        }
      }
    }
    function nextIcon(cx, cy) { for (let c = 0; c <= 10; c++) { const h = Math.round(7 * (1 - c / 10.5)); vline(cx - 7 + c, cy - h, cy + h, 1); } rect(cx + 4, cy - 7, 3, 15, 1); }
    function prevIcon(cx, cy) { for (let c = 0; c <= 10; c++) { const h = Math.round(7 * (1 - c / 10.5)); vline(cx + 7 - c, cy - h, cy + h, 1); } rect(cx - 6, cy - 7, 3, 15, 1); }
    function drawMusic(t) {
      const b = L.music, x = b.x, y = b.y, max = S.mode === 'maximal', tr = TRACKS[S.track], el = t - S.trackAt;
      card(b);
      chip('//' + tr.src, x + 6, y, true);
      text('> STREAMING' + '.'.repeat(Math.floor(t * 3) % 7), x + 8, y + 9);
      const no = '0' + (S.track + 1) + '/03';
      text(no, x + b.w - 9 - textW(no), y + 9);
      const ax = x + 8, ay = y + 21, isDay = S.theme === 'day';
      if (S.art === 'viz') drawVizBig(ax, ay - 1, t);
      else {
        let bits = artBits(S.track, t, isDay);
        if (S.prevTrack !== null && el >= 0 && el < 0.7) {
          const old = artBits(S.prevTrack, t, isDay), p = el / 0.7, mixed = new Uint8Array(AW * AH);
          for (let j = 0; j < AH; j++) for (let i = 0; i < AW; i++) {
            const k = j * AW + i;
            if (max) { const hb = hash3(i >> 2, j >> 2, 99); mixed[k] = (hb < p ? bits[k] : old[k]) ^ (Math.abs(hb - p) < 0.07 ? 1 : 0); }
            else mixed[k] = bay(i, j) < p ? bits[k] : old[k];
          }
          bits = mixed;
        }
        for (let j = 0; j < AH; j++) for (let i = 0; i < AW; i++) px(ax + i, ay + j, bits[j * AW + i]);
        cropMarks(ax, ay, AW, AH);
        drawVizSmall(ax, y + 89, t);
      }
      text(decoded(tr.title, S.trackAt, t, 11), x + 8, y + 111, { scale: 2 });
      text(decoded(tr.artist, S.trackAt + 0.15, t, 13), x + 8, y + 129);
      const pos = S.pos0 + (t - S.trackAt), p = clamp(pos / tr.dur, 0, 1), cells = 33, filled = Math.floor(p * cells), march = Math.floor(t * 6);
      for (let i = 0; i < cells; i++) {
        const cx = x + 8 + i * 5;
        if (i < filled) { if ((((i - march) % 4) + 4) % 4 !== 0) text('>', cx, y + 143); }
        else if (i === filled) { if (frac(t * 2) < 0.5) rect(cx, y + 143, 3, 7, 1); }
        else px(cx + 1, y + 146, 1);
      }
      text(fmt(pos), x + 8, y + 153);
      const rem = '-' + fmt(tr.dur - pos);
      text(rem, x + b.w - 9 - textW(rem), y + 153);
      const cx = x + 92, cy = y + 199;
      if (max) { const beat = Math.exp(-((t * 2) % 1) * 5); if (beat > 0.35) ring(cx, cy, 18 + Math.round((1 - beat) * 4)); }
      circleFill(cx, cy, 15, 1); rect(cx - 6, cy - 6, 4, 13, 0); rect(cx + 2, cy - 6, 4, 13, 0);
      prevIcon(cx - 50, cy); nextIcon(cx + 50, cy);
    }

    // ---------- Waze panel: map shows through (2); our two buttons on top ----------
    function btn(x, y, icon) { card({ x, y, w: 27, h: 27 }); sprite(ICON[icon], x + 8, y + 8, 1); }
    function drawWaze() {
      const b = L.waze;
      card(b, 2);
      btn(b.x + b.w - 8 - 27, b.y + 8, 'expand');
      btn(b.x + b.w - 8 - 27 - 6 - 27, b.y + 8, 'search');
    }

    // ---------- maximal: glitch bursts and a rolling scanline (1-bit only) ----------
    function flip(x, y) { if (x >= 0 && y >= 0 && x < W && y < H) { const i = y * W + x; if (fb[i] < 2) fb[i] ^= 1; } }
    function postMax(t) {
      const f = Math.floor(t * FPS);
      if (frac(t / 3.7) < 0.07) {
        const seed = Math.floor(t / 3.7) * 31 + f, bands = 3 + Math.floor(hash3(seed, 1, 9) * 4);
        for (let k = 0; k < bands; k++) {
          const y0 = Math.floor(hash3(seed, k, 2) * H), h = 2 + Math.floor(hash3(seed, k, 3) * 12);
          const sh = Math.floor((hash3(seed, k, 4) - 0.5) * 70), inv = hash3(seed, k, 5) < 0.3;
          for (let y = y0; y < Math.min(H, y0 + h); y++) {
            const row = fb.slice(y * W, y * W + W);
            for (let x = 0; x < W; x++) { let v = row[(((x - sh) % W) + W) % W]; if (inv && v < 2) v ^= 1; fb[y * W + x] = v; }
          }
        }
        for (let k = 0; k < 2; k++) {
          const bx = Math.floor(hash3(seed, k, 6) * 150) * 4, by = Math.floor(hash3(seed, k, 7) * 55) * 4;
          const bw = 4 + Math.floor(hash3(seed, k, 8) * 10), bh = 2 + Math.floor(hash3(seed, k, 10) * 4);
          for (let j = 0; j < bh; j++) for (let i = 0; i < bw; i++) { rect(bx + i * 4, by + j * 4, 4, 4, 0); cell(bx + i * 4, by + j * 4, Math.floor(hash3(seed + i, j, k) * 7)); }
        }
      }
      const sy = Math.floor(frac(t / 4.2) * (H + 24)) - 12;
      for (let x = 0; x < W; x++) { flip(x, sy); if ((x & 1) === 0) flip(x, sy - 2); if (((x + sy) & 3) === 0) flip(x, sy - 4); }
    }

    // ---------- boot: wordmark, shaken-loose pixels, typed log, then a Bayer dissolve ----------
    function drawBoot(be) {
      T = bootFb; bootFb.fill(0); noclip();
      const word = 'CLA HOME', sc = 6, ww = textW(word, sc), wx = (W - ww) >> 1, wy = 58;
      clip(0, wy, W, Math.round(42 * clamp(be / 0.3, 0, 1)));
      text(word, wx, wy, { scale: sc, style: S.clock });
      noclip();
      for (let i = 0; i < 140; i++) {
        const bx = wx + Math.floor(hash3(i, 1, 7) * (ww / 6)) * 6, row = Math.floor(Math.pow(hash3(i, 2, 7), 2.2) * 8);
        if (be > 0.1 + hash3(i, 3, 7) * 0.5) rect(bx, wy + 48 + row * 6, 6, 6, 1);
      }
      const lines = ['CLA HOME 1-BIT V3.0', '> CAN BUS ............ OK', '> SPOTIFY ............ OK', '> WAZE ............... OK', '> HOME'];
      let budget = Math.floor(clamp(be - 0.25, 0, 9) * 120), cur = null;
      for (let i = 0; i < lines.length; i++) {
        const n = Math.min(lines[i].length, budget);
        budget -= n;
        const w = text(lines[i].slice(0, n), wx, 170 + i * 10);
        cur = [wx + w + (n ? 2 : 0), 170 + i * 10];
        if (n < lines[i].length) break;
      }
      if (cur && frac(be * 4) < 0.5) rect(cur[0], cur[1], 5, 7, 1);
      T = fb;
    }

    // ---------- one frame ----------
    function frame(t) {
      const dt = clamp(t - S.lastT, 0, 0.25);
      S.lastT = t;
      S.phase += dt * 0.375 * (1 + S.speed / 30) * (S.mode === 'maximal' ? 0.5 : 0.2);
      T = fb; noclip(); fb.fill(0);
      drawField();
      drawRail(); drawTime(t); drawCar(t); drawMusic(t); drawWaze();
      if (S.mode === 'maximal') postMax(t);
      const be = t - S.bootAt;
      if (be >= 0 && be < 1.85) {
        drawBoot(be);
        if (be < 1.1) fb.set(bootFb);
        else { const p = (be - 1.1) / 0.75; for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) if (bay(x, y) >= p) fb[y * W + x] = bootFb[y * W + x]; }
      }
      return fb;
    }

    // ---------- present: k x k grey pixels per framebuffer pixel ----------
    const maps = {};
    function getMap(k, day) { const key = k + (day ? 'd' : 'n'); return maps[key] || (maps[key] = buildMap(k, day)); }
    function present(out, k, t) {
      const OW = W * k, tp = S.prevTheme === S.theme ? 1 : clamp((t - S.themeAt) / 0.8, 0, 1);
      const newDay = S.theme === 'day', oldDay = S.prevTheme === 'day', map = getMap(k, tp < 0.5 ? oldDay : newDay), mw = MW * k;
      const max = S.mode === 'maximal', dim = max && frac(t / 2.3) < 0.035, grid = max && k >= 2;
      for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
        const v = fb[y * W + x], base = y * k * OW + x * k;
        if (v === 2 && x >= MX && y >= MY && x < MX + MW && y < MY + MH) {
          const src = (y - MY) * k * mw + (x - MX) * k;
          for (let j = 0; j < k; j++) for (let i = 0; i < k; i++) out[base + j * OW + i] = map[src + j * mw + i];
          continue;
        }
        const day = tp >= 1 ? newDay : bay(x, y) < tp ? newDay : oldDay, ink = v === 1;
        let c = ink !== day ? 255 : 0;
        if (dim && ink) c = day ? 110 : 140;
        for (let j = 0; j < k; j++) for (let i = 0; i < k; i++)
          out[base + j * OW + i] = grid && (i === k - 1 || j === k - 1) ? Math.round(c * 0.7 + (day ? 45 : 0)) : c;
      }
      return out;
    }

    return {
      S, W, H, fb, frame, present,
      nextTrack(t) { S.prevTrack = S.track; S.track = (S.track + 1) % TRACKS.length; S.trackAt = t; S.pos0 = 2; },
      toggleDoor(t) { S.door = !S.door; S.doorAt = t; },
      setTheme(v, t) { if (v === S.theme) return; S.prevTheme = S.theme; S.theme = v; S.themeAt = t; },
      boot(t) { S.bootAt = t; },
    };
  }

  return { create, W, H, FPS, L, MX, MY, MW, MH, FONT, textW, grayText };
});
