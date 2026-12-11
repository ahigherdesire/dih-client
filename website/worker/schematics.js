/* Public Schematic Library: /api/schematics/*

   Reads are public. Writes (upload, star, report, delete) are signed by the DIH client:
     X-DIH-Id    the Discord ID token from auth.dihclient.com (Ed25519, claims did/uname/fp/exp[/role])
     X-DIH-Key   base64 SPKI of the client's Ed25519 key; sha256 hex of it must equal the token's fp
     X-DIH-Time  ms since epoch, within five minutes of ours
     X-DIH-Nonce random, single use (kept ten minutes)
     X-DIH-Sig   base64 Ed25519 signature by that key over
                 "DIH-SCHEM-V1\n<METHOD>\n<path?query>\n<sha256 hex of body>\n<time>\n<nonce>"
   A signed GET just adds the caller's own state (starred, mine) to the answer.

   Files live in R2 (binding SCHEMATICS) under files/<id> and thumbs/<id>; rows in D1 (binding DB, migration 0004).
   Every file is parsed here before it is stored: gzip (or raw) NBT, at most MAX_NBT_BYTES uncompressed, nesting at
   most MAX_DEPTH, and its tags must make a Litematica, Sponge (.schem) or vanilla structure (.nbt) file that matches
   its extension. Size and volume come from the file, not from the client.

   GET    /api/schematics                  ?q=&cat=&sort=stars|downloads|new&page=1&per=24[&author=<did>|&mine=1|&starred=1]
   GET    /api/schematics/me               who you are, uploads left, your star and upload counts (signed)
   GET    /api/schematics/<id>             one entry with its description
   GET    /api/schematics/<id>/file        the schematic (counted once per person and day; ?preview=1 does not count)
   GET    /api/schematics/<id>/thumb       its PNG thumbnail
   POST   /api/schematics                  upload (JSON: name, description, categories, fileName, file, thumb, blocks, types)
   POST   /api/schematics/<id>/star        { "on": true|false }
   POST   /api/schematics/<id>/report      { "reason": "...", "detail": "..." }
   DELETE /api/schematics/<id>             yours, or any as admin */

export const CATEGORIES = ['Base', 'Farm', 'Redstone', 'Decoration', 'PvP', 'Statue', 'Storage', 'Other'];
export const MAX_FILE_BYTES = 5 * 1024 * 1024;
const MAX_THUMB_BYTES = 256 * 1024;
const MAX_THUMB_SIDE = 512;
const MAX_BODY_BYTES = 8 * 1024 * 1024; // base64 of a 5 MB file plus a thumbnail
const MAX_NBT_BYTES = 48 * 1024 * 1024;
const MAX_DEPTH = 64;
const MAX_VOLUME = 48 * 1024 * 1024; // LoadedSchematic.MAX_VOLUME in the client
const MAX_SIDE = 8192;
const UPLOADS_PER_HOUR = 3;
const UPLOADS_PER_DAY = 12;
const REPORTS_PER_DAY = 20;
const HIDE_AFTER_REPORTS = 3;
const CLOCK_SKEW_MS = 5 * 60 * 1000;
const NONCE_TTL_MS = 10 * 60 * 1000;
const AUTH_PUBKEY_URL = 'https://auth.dihclient.com/idpubkey';
const REPORT_REASONS = ['Broken file', 'Stolen / not theirs', 'Offensive', 'Spam', 'Wrong category', 'Other'];
const ADMIN_ROLES = new Set(['god', 'admin']);
const NO_STORE = { 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' };

class HttpError extends Error {
  constructor(status, code, message, extra) {
    super(message);
    this.status = status;
    this.code = code;
    this.extra = extra;
  }
}

export async function schematics(request, env, ctx) {
  try {
    if (!env.DB) throw new HttpError(503, 'unavailable', 'The library database is not configured.');
    return await route(request, env, ctx);
  } catch (e) {
    if (e instanceof HttpError) {
      return Response.json({ error: e.code, message: e.message, ...(e.extra || {}) }, { status: e.status, headers: NO_STORE });
    }
    console.error('schematics failed', e);
    return Response.json({ error: 'internal', message: 'Something went wrong on the server.' }, { status: 500, headers: NO_STORE });
  }
}

async function route(request, env, ctx) {
  const url = new URL(request.url);
  const parts = url.pathname.replace(/\/+$/, '').split('/').slice(3); // after /api/schematics
  const method = request.method;
  const body = method === 'GET' || method === 'HEAD' ? new Uint8Array(0) : await readBody(request);

  if (parts.length === 0) {
    if (method === 'GET' || method === 'HEAD') return list(request, env, url, body);
    if (method === 'POST') return upload(request, env, url, body);
    throw notAllowed('GET, POST');
  }
  if (parts.length === 1 && parts[0] === 'me') {
    if (method !== 'GET') throw notAllowed('GET');
    return me(request, env, url, body);
  }
  const id = parts[0];
  if (!/^[a-z0-9]{12}$/.test(id)) throw new HttpError(404, 'not_found', 'No such schematic.');
  if (parts.length === 1) {
    if (method === 'GET' || method === 'HEAD') return detail(request, env, url, body, id);
    if (method === 'DELETE') return remove(request, env, url, body, id);
    throw notAllowed('GET, DELETE');
  }
  if (parts.length === 2) {
    switch (parts[1]) {
      case 'file': if (method === 'GET') return file(request, env, ctx, url, body, id); throw notAllowed('GET');
      case 'thumb': if (method === 'GET') return thumb(env, id); throw notAllowed('GET');
      case 'star': if (method === 'POST') return star(request, env, url, body, id); throw notAllowed('POST');
      case 'report': if (method === 'POST') return report(request, env, url, body, id); throw notAllowed('POST');
    }
  }
  throw new HttpError(404, 'not_found', 'No such endpoint.');
}

function notAllowed(allow) {
  return new HttpError(405, 'method_not_allowed', 'Method not allowed. Use ' + allow + '.');
}

async function readBody(request) {
  const declared = Number(request.headers.get('Content-Length') || '0');
  if (declared > MAX_BODY_BYTES) throw new HttpError(413, 'too_large', 'The request is larger than 8 MB.');
  if (!request.body) return new Uint8Array(0);
  return readCapped(request.body, MAX_BODY_BYTES, () => new HttpError(413, 'too_large', 'The request is larger than 8 MB.'));
}

async function readCapped(stream, cap, onOver) {
  const reader = stream.getReader();
  const chunks = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > cap) {
      try { await reader.cancel(); } catch { /* already closed */ }
      throw onOver();
    }
    chunks.push(value);
  }
  const out = new Uint8Array(total);
  let at = 0;
  for (const c of chunks) { out.set(c, at); at += c.byteLength; }
  return out;
}

// ---------------------------------------------------------------- identity

let authKey = null;
let authKeyAt = 0;

async function idTokenKey(env) {
  const now = Date.now();
  if (authKey && now - authKeyAt < 3600_000) return authKey;
  let spkiB64 = env.ID_PUBKEY || '';
  if (!spkiB64) {
    const res = await fetch(AUTH_PUBKEY_URL, { cf: { cacheTtl: 3600, cacheEverything: true } });
    if (!res.ok) throw new HttpError(503, 'auth_unavailable', 'Could not reach the DIH sign-in service. Try again shortly.');
    spkiB64 = (await res.json()).pub || '';
  }
  authKey = await crypto.subtle.importKey('spki', b64decode(spkiB64), { name: 'Ed25519' }, false, ['verify']);
  authKeyAt = now;
  return authKey;
}

/**
 * @returns the signed-in caller; when not {@code required}, null for an unsigned or badly signed request
 */
async function caller(request, env, url, body, required) {
  if (required) return verifyCaller(request, env, url, body);
  // a public read with a stale or broken signature is answered as if unsigned rather than refused
  try {
    return await verifyCaller(request, env, url, body);
  } catch (e) {
    if (e instanceof HttpError && e.status === 401) return null;
    throw e;
  }
}

async function verifyCaller(request, env, url, body) {
  const h = request.headers;
  const token = h.get('X-DIH-Id');
  if (!token) throw new HttpError(401, 'sign_in', 'Sign in with Discord in DIH to do that.');
  const keyB64 = h.get('X-DIH-Key') || '';
  const time = Number(h.get('X-DIH-Time') || '0');
  const nonce = h.get('X-DIH-Nonce') || '';
  const sig = h.get('X-DIH-Sig') || '';
  const bad = msg => new HttpError(401, 'bad_signature', msg);
  if (!keyB64 || !sig || !/^[A-Za-z0-9_-]{16,64}$/.test(nonce)) throw bad('The request is not signed.');
  if (!Number.isFinite(time) || Math.abs(Date.now() - time) > CLOCK_SKEW_MS) throw bad('Your clock is off by more than five minutes.');

  // the ID token: header.payload.signature, Ed25519 by auth.dihclient.com
  const p = token.split('.');
  if (p.length !== 3) throw bad('Your Discord sign-in is damaged. Sign in again.');
  let claims;
  try {
    const ok = await crypto.subtle.verify('Ed25519', await idTokenKey(env), b64urlDecode(p[2]),
      new TextEncoder().encode(p[0] + '.' + p[1]));
    if (!ok) throw bad('Your Discord sign-in is not valid. Sign in again.');
    claims = JSON.parse(new TextDecoder().decode(b64urlDecode(p[1])));
  } catch (e) {
    if (e instanceof HttpError) throw e;
    throw bad('Your Discord sign-in is damaged. Sign in again.');
  }
  if (!claims || typeof claims.did !== 'string' || !/^\d{5,25}$/.test(claims.did)) throw bad('Your Discord sign-in has no account id.');
  if (!(Number(claims.exp) * 1000 > Date.now())) throw new HttpError(401, 'expired', 'Your Discord sign-in expired. Sign in again.');

  // bound to this client key
  const spki = b64decode(keyB64);
  if (hex(await sha256(spki)) !== String(claims.fp || '').toLowerCase()) throw bad('Your Discord sign-in belongs to another DIH install.');
  const canonical = 'DIH-SCHEM-V1\n' + request.method + '\n' + url.pathname + url.search + '\n'
    + hex(await sha256(body)) + '\n' + h.get('X-DIH-Time') + '\n' + nonce;
  let valid = false;
  try {
    const key = await crypto.subtle.importKey('spki', spki, { name: 'Ed25519' }, false, ['verify']);
    valid = await crypto.subtle.verify('Ed25519', key, b64decode(sig), new TextEncoder().encode(canonical));
  } catch { valid = false; }
  if (!valid) throw bad('The request signature does not match.');

  if (request.method !== 'GET') {
    // single use; GETs only read, so a replayed one gains nothing
    const first = await env.DB.prepare('INSERT OR IGNORE INTO schematic_nonces (nonce, exp) VALUES (?, ?)')
      .bind(nonce, Date.now() + NONCE_TTL_MS).run();
    if (!first.meta.changes) throw bad('This request was already used.');
    if (Math.random() < 0.05) await env.DB.prepare('DELETE FROM schematic_nonces WHERE exp < ?').bind(Date.now()).run();
  }
  const role = typeof claims.role === 'string' && /^[a-z]{1,16}$/.test(claims.role) ? claims.role : 'user';
  const admins = String(env.SCHEMATIC_ADMINS || '').split(',').map(s => s.trim()).filter(Boolean);
  return {
    did: claims.did,
    name: cleanText(String(claims.uname || 'Discord user'), 32) || 'Discord user',
    role,
    admin: ADMIN_ROLES.has(role) || admins.includes(claims.did)
  };
}

// ---------------------------------------------------------------- reads

const COLUMNS = 'id, name, categories, author_did, author_name, author_role, format, file_size, size_x, size_y, size_z, '
  + 'block_count, block_types, has_thumb, stars, downloads, hidden, created_at';

function entry(r, extra) {
  return {
    id: r.id,
    name: r.name,
    author: { id: r.author_did, name: r.author_name, role: r.author_role },
    categories: r.categories.split(',').filter(Boolean),
    format: r.format,
    fileSize: r.file_size,
    size: [r.size_x, r.size_y, r.size_z],
    blocks: r.block_count,
    types: r.block_types,
    thumb: !!r.has_thumb,
    stars: r.stars,
    downloads: r.downloads,
    hidden: !!r.hidden,
    createdAt: r.created_at,
    ...(extra || {})
  };
}

async function list(request, env, url, body) {
  const q = url.searchParams;
  const who = await caller(request, env, url, body, q.get('mine') === '1' || q.get('starred') === '1');
  const page = clampInt(q.get('page'), 1, 1, 10000);
  const per = clampInt(q.get('per'), 24, 1, 48);
  const sort = { stars: 's.stars DESC, s.downloads DESC', downloads: 's.downloads DESC, s.stars DESC', new: 's.created_at DESC' }[q.get('sort') || 'stars'];
  if (!sort) throw new HttpError(400, 'bad_sort', 'sort is stars, downloads or new.');

  const where = ['s.deleted_at IS NULL'];
  const args = [];
  let from = 'schematics s';
  if (q.get('starred') === '1') {
    from = 'schematic_stars st JOIN schematics s ON s.id = st.schematic_id';
    where.push('st.did = ?');
    args.push(who.did);
  }
  if (q.get('mine') === '1') {
    where.push('s.author_did = ?');
    args.push(who.did);
  } else if (q.get('author')) {
    where.push('s.author_did = ?');
    args.push(String(q.get('author')).slice(0, 25));
  }
  if (!(who && (who.admin || q.get('mine') === '1'))) where.push('s.hidden = 0');
  const text = (q.get('q') || '').trim().toLowerCase().slice(0, 64);
  if (text) {
    const like = '%' + text.replace(/[\\%_]/g, m => '\\' + m) + '%';
    where.push("(s.name_lc LIKE ? ESCAPE '\\' OR lower(s.author_name) LIKE ? ESCAPE '\\')");
    args.push(like, like);
  }
  // the sidebar's counts follow the search but not the category
  const baseWhere = where.join(' AND ');
  const countsSql = 'SELECT COUNT(*) AS total, ' + CATEGORIES.map((c, i) => `SUM(CASE WHEN s.categories LIKE '%,${c},%' THEN 1 ELSE 0 END) AS c${i}`).join(', ')
    + ` FROM ${from} WHERE ${baseWhere}`;
  const cat = q.get('cat');
  if (cat) {
    if (!CATEGORIES.includes(cat)) throw new HttpError(400, 'bad_category', 'Unknown category.');
    where.push('s.categories LIKE ?');
    args.push('%,' + cat + ',%');
  }
  const whereSql = where.join(' AND ');
  const [counts, total, rows] = await env.DB.batch([
    env.DB.prepare(countsSql).bind(...args.slice(0, args.length - (cat ? 1 : 0))),
    env.DB.prepare(`SELECT COUNT(*) AS n FROM ${from} WHERE ${whereSql}`).bind(...args),
    env.DB.prepare(`SELECT ${COLUMNS.split(', ').map(c => 's.' + c).join(', ')} FROM ${from} WHERE ${whereSql} ORDER BY ${sort}, s.id LIMIT ? OFFSET ?`)
      .bind(...args, per, (page - 1) * per)
  ]);
  const c = counts.results[0] || {};
  const categories = {};
  CATEGORIES.forEach((name, i) => { categories[name] = c['c' + i] || 0; });
  let starred = new Set();
  if (who && rows.results.length) {
    const ids = rows.results.map(r => r.id);
    const st = await env.DB.prepare(`SELECT schematic_id FROM schematic_stars WHERE did = ? AND schematic_id IN (${ids.map(() => '?').join(',')})`)
      .bind(who.did, ...ids).all();
    starred = new Set(st.results.map(r => r.schematic_id));
  }
  return Response.json({
    items: rows.results.map(r => entry(r, who ? { starred: starred.has(r.id), mine: r.author_did === who.did } : null)),
    total: total.results[0].n,
    all: c.total || 0,
    categories,
    page,
    per
  }, { headers: who ? NO_STORE : { 'Cache-Control': 'public, max-age=30', 'X-Content-Type-Options': 'nosniff' } });
}

async function me(request, env, url, body) {
  const who = await caller(request, env, url, body, true);
  const now = Date.now();
  const [hour, day, stars, uploads, oldest] = await env.DB.batch([
    env.DB.prepare('SELECT COUNT(*) AS n FROM schematics WHERE author_did = ? AND created_at > ?').bind(who.did, now - 3600_000),
    env.DB.prepare('SELECT COUNT(*) AS n FROM schematics WHERE author_did = ? AND created_at > ?').bind(who.did, now - 86400_000),
    env.DB.prepare('SELECT COUNT(*) AS n FROM schematic_stars st JOIN schematics s ON s.id = st.schematic_id WHERE st.did = ? AND s.deleted_at IS NULL').bind(who.did),
    env.DB.prepare('SELECT COUNT(*) AS n FROM schematics WHERE author_did = ? AND deleted_at IS NULL').bind(who.did),
    env.DB.prepare('SELECT MIN(created_at) AS t FROM schematics WHERE author_did = ? AND created_at > ?').bind(who.did, now - 3600_000)
  ]);
  const leftHour = Math.max(0, UPLOADS_PER_HOUR - hour.results[0].n);
  const leftDay = Math.max(0, UPLOADS_PER_DAY - day.results[0].n);
  return Response.json({
    id: who.did,
    name: who.name,
    role: who.role,
    admin: who.admin,
    uploadsLeft: Math.min(leftHour, leftDay),
    uploadsPerHour: UPLOADS_PER_HOUR,
    nextUploadAt: leftHour > 0 ? 0 : (oldest.results[0].t || now) + 3600_000,
    starred: stars.results[0].n,
    uploads: uploads.results[0].n,
    categories: CATEGORIES,
    maxFileBytes: MAX_FILE_BYTES
  }, { headers: NO_STORE });
}

async function row(env, id) {
  return env.DB.prepare(`SELECT ${COLUMNS}, description FROM schematics WHERE id = ? AND deleted_at IS NULL`).bind(id).first();
}

async function detail(request, env, url, body, id) {
  const who = await caller(request, env, url, body, false);
  const r = await row(env, id);
  if (!r || (r.hidden && !(who && (who.admin || who.did === r.author_did)))) throw new HttpError(404, 'not_found', 'No such schematic.');
  let extra = { description: r.description };
  if (who) {
    const s = await env.DB.prepare('SELECT 1 FROM schematic_stars WHERE schematic_id = ? AND did = ?').bind(id, who.did).first();
    extra = { ...extra, starred: !!s, mine: r.author_did === who.did, canDelete: r.author_did === who.did || who.admin };
  }
  return Response.json(entry(r, extra), { headers: NO_STORE });
}

async function file(request, env, ctx, url, body, id) {
  bucket(env);
  const who = await caller(request, env, url, body, false);
  const r = await env.DB.prepare('SELECT id, name, format, file_sha256, hidden, author_did FROM schematics WHERE id = ? AND deleted_at IS NULL').bind(id).first();
  if (!r || (r.hidden && !(who && (who.admin || who.did === r.author_did)))) throw new HttpError(404, 'not_found', 'No such schematic.');
  const obj = await env.SCHEMATICS.get('files/' + id);
  if (!obj) throw new HttpError(404, 'not_found', 'The file is missing.');
  // the client fetches the file to draw its 3D preview and materials with ?preview=1; only real downloads count
  if (url.searchParams.get('preview') !== '1') {
    ctx.waitUntil(countDownload(env, request, id, who).catch(e => console.error('download count failed', id, e)));
  }
  const safe = r.name.replace(/[^A-Za-z0-9 _.()-]/g, '_').slice(0, 40) || 'schematic';
  return new Response(obj.body, {
    headers: {
      'Content-Type': 'application/octet-stream',
      'Content-Length': String(obj.size),
      'Content-Disposition': `attachment; filename="${safe}.${r.format}"`,
      'X-DIH-Sha256': r.file_sha256,
      'X-DIH-Format': r.format,
      ...NO_STORE
    }
  });
}

async function thumb(env, id) {
  bucket(env);
  const obj = await env.SCHEMATICS.get('thumbs/' + id);
  if (!obj) throw new HttpError(404, 'not_found', 'No thumbnail.');
  return new Response(obj.body, {
    headers: { 'Content-Type': 'image/png', 'Cache-Control': 'public, max-age=86400, immutable', 'X-Content-Type-Options': 'nosniff' }
  });
}

async function countDownload(env, request, id, who) {
  const day = new Date().toISOString().slice(0, 10);
  const person = who ? 'd:' + who.did : 'i:' + (request.headers.get('CF-Connecting-IP') || '');
  const key = await hmacKey(env, day + '|' + person + '|' + id);
  const first = await env.DB.prepare('INSERT OR IGNORE INTO schematic_seen (key, day) VALUES (?, ?)').bind(key, day).run();
  if (!first.meta.changes) return;
  await env.DB.batch([
    env.DB.prepare('UPDATE schematics SET downloads = downloads + 1 WHERE id = ?').bind(id),
    env.DB.prepare('DELETE FROM schematic_seen WHERE day < ?').bind(day)
  ]);
}

let hmac = null;
async function hmacKey(env, data) {
  if (!hmac) {
    const salt = await env.DB.prepare("SELECT v FROM meta WHERE k = 'salt'").first('v');
    hmac = await crypto.subtle.importKey('raw', new TextEncoder().encode(salt || 'dih'), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  }
  const mac = new Uint8Array(await crypto.subtle.sign('HMAC', hmac, new TextEncoder().encode(data)));
  return hex(mac.subarray(0, 16));
}

// ---------------------------------------------------------------- writes

async function upload(request, env, url, body) {
  bucket(env);
  const who = await caller(request, env, url, body, true);
  const now = Date.now();
  const [hour, day] = await env.DB.batch([
    env.DB.prepare('SELECT COUNT(*) AS n, MIN(created_at) AS t FROM schematics WHERE author_did = ? AND created_at > ?').bind(who.did, now - 3600_000),
    env.DB.prepare('SELECT COUNT(*) AS n FROM schematics WHERE author_did = ? AND created_at > ?').bind(who.did, now - 86400_000)
  ]);
  if (hour.results[0].n >= UPLOADS_PER_HOUR) {
    const wait = Math.max(1, Math.ceil(((hour.results[0].t || now) + 3600_000 - now) / 60_000));
    throw new HttpError(429, 'rate_limited', `You can upload ${UPLOADS_PER_HOUR} schematics an hour. Try again in ${wait} min.`, { retryAfterMs: wait * 60_000 });
  }
  if (day.results[0].n >= UPLOADS_PER_DAY) throw new HttpError(429, 'rate_limited', `You can upload ${UPLOADS_PER_DAY} schematics a day. Try again tomorrow.`);

  const req = parseJson(body);
  const name = cleanText(String(req.name || ''), 64);
  if (name.length < 3 || name.length > 32) throw new HttpError(400, 'bad_name', 'The name must be 3 to 32 characters.');
  const description = cleanText(String(req.description || ''), 600, true);
  if (description.length < 20 || description.length > 500) throw new HttpError(400, 'bad_description', 'The description must be 20 to 500 characters.');
  const categories = Array.isArray(req.categories) ? [...new Set(req.categories.map(String))] : [];
  if (categories.length < 1 || categories.length > 3 || !categories.every(c => CATEGORIES.includes(c))) {
    throw new HttpError(400, 'bad_categories', 'Pick 1 to 3 categories.');
  }
  const fileName = String(req.fileName || '');
  const ext = (fileName.match(/\.([A-Za-z]+)$/) || [])[1]?.toLowerCase();
  if (!['litematic', 'schem', 'nbt'].includes(ext)) throw new HttpError(400, 'bad_format', 'Only .litematic, .schem and .nbt files can be shared.');

  let bytes;
  try { bytes = b64decode(String(req.file || '')); } catch { throw new HttpError(400, 'bad_file', 'The file is not valid base64.'); }
  if (bytes.length === 0) throw new HttpError(400, 'bad_file', 'The file is empty.');
  if (bytes.length > MAX_FILE_BYTES) throw new HttpError(413, 'too_large', 'Schematics can be at most 5 MB.');
  const info = await inspectSchematic(bytes, ext);

  let thumbBytes = null;
  if (req.thumb) {
    try { thumbBytes = b64decode(String(req.thumb)); } catch { throw new HttpError(400, 'bad_thumb', 'The thumbnail is not valid base64.'); }
    checkPng(thumbBytes);
  }
  const sum = hex(await sha256(bytes));
  const dupe = await env.DB.prepare('SELECT id, name FROM schematics WHERE file_sha256 = ? AND deleted_at IS NULL').bind(sum).first();
  if (dupe) throw new HttpError(409, 'duplicate', `This file is already in the library as "${dupe.name}".`, { id: dupe.id });

  const volume = info.size[0] * info.size[1] * info.size[2];
  const blocks = info.blocks >= 0 ? info.blocks : clampInt(req.blocks, 0, 0, volume);
  const types = clampInt(req.types, 0, 0, 100000);
  const id = randomId();
  await env.SCHEMATICS.put('files/' + id, bytes, {
    httpMetadata: { contentType: 'application/octet-stream' },
    customMetadata: { sha256: sum, format: ext, author: who.did }
  });
  if (thumbBytes) await env.SCHEMATICS.put('thumbs/' + id, thumbBytes, { httpMetadata: { contentType: 'image/png' } });
  try {
    await env.DB.prepare(`INSERT INTO schematics (id, name, name_lc, description, categories, author_did, author_name, author_role,
        format, file_name, file_size, file_sha256, size_x, size_y, size_z, block_count, block_types, has_thumb, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`)
      .bind(id, name, name.toLowerCase(), description, ',' + categories.join(',') + ',', who.did, who.name, who.role,
        ext, cleanText(fileName, 128), bytes.length, sum, info.size[0], info.size[1], info.size[2], blocks, types,
        thumbBytes ? 1 : 0, now)
      .run();
  } catch (e) {
    await env.SCHEMATICS.delete(['files/' + id, 'thumbs/' + id]);
    throw e;
  }
  return Response.json(entry(await row(env, id), { description, starred: false, mine: true, canDelete: true }),
    { status: 201, headers: NO_STORE });
}

async function star(request, env, url, body, id) {
  const who = await caller(request, env, url, body, true);
  const on = parseJson(body).on !== false;
  const r = await env.DB.prepare('SELECT id FROM schematics WHERE id = ? AND deleted_at IS NULL AND hidden = 0').bind(id).first();
  if (!r) throw new HttpError(404, 'not_found', 'No such schematic.');
  const change = on
    ? await env.DB.prepare('INSERT OR IGNORE INTO schematic_stars (schematic_id, did, created_at) VALUES (?, ?, ?)').bind(id, who.did, Date.now()).run()
    : await env.DB.prepare('DELETE FROM schematic_stars WHERE schematic_id = ? AND did = ?').bind(id, who.did).run();
  if (change.meta.changes) {
    await env.DB.prepare('UPDATE schematics SET stars = (SELECT COUNT(*) FROM schematic_stars WHERE schematic_id = ?) WHERE id = ?').bind(id, id).run();
  }
  const stars = await env.DB.prepare('SELECT stars FROM schematics WHERE id = ?').bind(id).first('stars');
  return Response.json({ id, starred: on, stars }, { headers: NO_STORE });
}

async function report(request, env, url, body, id) {
  const who = await caller(request, env, url, body, true);
  const req = parseJson(body);
  const reason = String(req.reason || '');
  if (!REPORT_REASONS.includes(reason)) throw new HttpError(400, 'bad_reason', 'Pick one of: ' + REPORT_REASONS.join(', ') + '.');
  const detailText = cleanText(String(req.detail || ''), 300, true);
  const r = await env.DB.prepare('SELECT author_did FROM schematics WHERE id = ? AND deleted_at IS NULL').bind(id).first();
  if (!r) throw new HttpError(404, 'not_found', 'No such schematic.');
  if (r.author_did === who.did) throw new HttpError(400, 'own', 'You cannot report your own upload. Delete it instead.');
  const today = await env.DB.prepare('SELECT COUNT(*) AS n FROM schematic_reports WHERE did = ? AND created_at > ?').bind(who.did, Date.now() - 86400_000).first('n');
  if (today >= REPORTS_PER_DAY) throw new HttpError(429, 'rate_limited', 'You have sent a lot of reports today. Try again tomorrow.');
  const added = await env.DB.prepare('INSERT OR IGNORE INTO schematic_reports (schematic_id, did, reason, detail, created_at) VALUES (?, ?, ?, ?, ?)')
    .bind(id, who.did, reason, detailText, Date.now()).run();
  if (added.meta.changes) {
    await env.DB.prepare(`UPDATE schematics SET reports = (SELECT COUNT(*) FROM schematic_reports WHERE schematic_id = ?),
        hidden = CASE WHEN (SELECT COUNT(*) FROM schematic_reports WHERE schematic_id = ?) >= ? THEN 1 ELSE hidden END WHERE id = ?`)
      .bind(id, id, HIDE_AFTER_REPORTS, id).run();
  }
  return Response.json({ id, reported: true, already: !added.meta.changes }, { headers: NO_STORE });
}

async function remove(request, env, url, body, id) {
  bucket(env);
  const who = await caller(request, env, url, body, true);
  const r = await env.DB.prepare('SELECT author_did FROM schematics WHERE id = ? AND deleted_at IS NULL').bind(id).first();
  if (!r) throw new HttpError(404, 'not_found', 'No such schematic.');
  if (r.author_did !== who.did && !who.admin) throw new HttpError(403, 'forbidden', 'Only the uploader can delete this.');
  // the row stays (deleted) so the upload still counts against the hourly limit
  await env.DB.prepare('UPDATE schematics SET deleted_at = ? WHERE id = ?').bind(Date.now(), id).run();
  await env.SCHEMATICS.delete(['files/' + id, 'thumbs/' + id]);
  return Response.json({ id, deleted: true }, { headers: NO_STORE });
}

function bucket(env) {
  if (!env.SCHEMATICS) throw new HttpError(503, 'unavailable', 'The library file store is not configured.');
}

// ---------------------------------------------------------------- file checks

/**
 * Parses the whole file as NBT within the limits and works out its format and size from its tags.
 * @returns {{ format: string, size: number[], blocks: number }} blocks is -1 when the file does not record it
 */
export async function inspectSchematic(bytes, ext) {
  let nbt = bytes;
  if (bytes[0] === 0x1f && bytes[1] === 0x8b) {
    try {
      nbt = await readCapped(new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip')), MAX_NBT_BYTES,
        () => new HttpError(413, 'too_large', 'The schematic unpacks to more than 48 MB of NBT.'));
    } catch (e) {
      if (e instanceof HttpError) throw e;
      throw new HttpError(400, 'bad_file', 'The file is damaged: its gzip data is corrupt.');
    }
  } else if (bytes[0] !== 10) {
    throw new HttpError(400, 'bad_file', 'This is not an NBT file, so it is no schematic.');
  }
  let root;
  try {
    root = new NbtReader(nbt).root();
  } catch (e) {
    throw new HttpError(400, 'bad_file', 'The file is damaged or not NBT (' + e.message + ').');
  }
  const info = classify(root);
  if (!info) throw new HttpError(400, 'bad_file', 'This NBT file is not a Litematica, Sponge or structure schematic.');
  if (info.format !== ext) throw new HttpError(400, 'bad_format', `The file holds a .${info.format} schematic but is named .${ext}. Rename it and try again.`);
  const [x, y, z] = info.size;
  if (![x, y, z].every(n => Number.isInteger(n) && n >= 1 && n <= MAX_SIDE)) throw new HttpError(400, 'bad_file', 'The schematic has an impossible size.');
  if (x * y * z > MAX_VOLUME) throw new HttpError(413, 'too_large', `${x}x${y}x${z} is more than the ${MAX_VOLUME} blocks DIH can load.`);
  if (info.blocks > x * y * z) info.blocks = x * y * z;
  return info;
}

function classify(root) {
  const v = root.value;
  if (v.Regions && v.Regions.type === 10) {
    const meta = v.Metadata && v.Metadata.value;
    const enc = meta && meta.EnclosingSize && meta.EnclosingSize.value;
    let size = enc ? [num(enc.x), num(enc.y), num(enc.z)] : null;
    if (!size) {
      // no metadata: the bounding box of the regions
      let min = [Infinity, Infinity, Infinity], max = [-Infinity, -Infinity, -Infinity];
      for (const r of Object.values(v.Regions.value)) {
        const pos = r.value && r.value.Position && r.value.Position.value;
        const sz = r.value && r.value.Size && r.value.Size.value;
        if (!pos || !sz) continue;
        const p = [num(pos.x), num(pos.y), num(pos.z)], s = [num(sz.x), num(sz.y), num(sz.z)];
        for (let i = 0; i < 3; i++) {
          const a = p[i] + (s[i] < 0 ? s[i] + 1 : 0), b = p[i] + (s[i] < 0 ? 0 : s[i] - 1);
          min[i] = Math.min(min[i], a); max[i] = Math.max(max[i], b);
        }
      }
      size = min.map((m, i) => max[i] - m + 1);
    }
    size = size.map(Math.abs);
    const total = meta && meta.TotalBlocks ? num(meta.TotalBlocks) : -1;
    return { format: 'litematic', size, blocks: Number.isFinite(total) ? total : -1 };
  }
  const sponge = v.Schematic && v.Schematic.type === 10 ? v.Schematic.value : v;
  if ((v.Schematic && v.Schematic.type === 10) || v.BlockData || (v.Palette && v.Width && !v.Materials)) {
    return { format: 'schem', size: [num(sponge.Width), num(sponge.Height), num(sponge.Length)].map(n => n & 0xffff), blocks: -1 };
  }
  if (v.size && v.size.type === 9 && v.blocks && v.blocks.type === 9) {
    const s = v.size.value;
    if (!Array.isArray(s) || s.length !== 3) return null;
    return { format: 'nbt', size: s.map(num), blocks: -1 };
  }
  return null;
}

function num(tag) {
  if (!tag) return NaN;
  return typeof tag.value === 'bigint' ? Number(tag.value) : Number(tag.value);
}

/**
 * A strict NBT reader. Compounds and short lists become JS values; big arrays and long lists are walked but only
 * their length is kept, so a 48 MB file costs little memory. Throws on truncation, bad tag ids, negative lengths and
 * nesting deeper than MAX_DEPTH.
 */
class NbtReader {
  constructor(bytes) {
    this.b = bytes;
    this.v = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    this.p = 0;
    this.decoder = new TextDecoder();
  }

  need(n) {
    if (n < 0 || this.p + n > this.b.length) throw new Error('cut short');
  }

  u8() { this.need(1); return this.b[this.p++]; }
  i16() { this.need(2); const x = this.v.getInt16(this.p); this.p += 2; return x; }
  u16() { this.need(2); const x = this.v.getUint16(this.p); this.p += 2; return x; }
  i32() { this.need(4); const x = this.v.getInt32(this.p); this.p += 4; return x; }
  str() {
    const n = this.u16();
    this.need(n);
    const s = this.decoder.decode(this.b.subarray(this.p, this.p + n));
    this.p += n;
    return s;
  }

  root() {
    const type = this.u8();
    if (type !== 10) throw new Error('root is not a compound');
    this.str();
    return { type, value: this.payload(10, 0) };
  }

  payload(type, depth) {
    if (depth > MAX_DEPTH) throw new Error('nested too deep');
    switch (type) {
      case 1: this.need(1); return this.v.getInt8(this.p++);
      case 2: return this.i16();
      case 3: return this.i32();
      case 4: { this.need(8); const x = this.v.getBigInt64(this.p); this.p += 8; return x; }
      case 5: { this.need(4); const x = this.v.getFloat32(this.p); this.p += 4; return x; }
      case 6: { this.need(8); const x = this.v.getFloat64(this.p); this.p += 8; return x; }
      case 7: { const n = this.i32(); this.need(n); this.p += n; return { length: n }; }
      case 8: return this.str();
      case 9: {
        const inner = this.u8();
        const n = this.i32();
        if (n < 0) throw new Error('negative list length');
        if (inner === 0 && n > 0) throw new Error('list of end tags');
        if (inner > 12) throw new Error('bad tag id ' + inner);
        const keep = n <= 64;
        const out = keep ? [] : { length: n };
        for (let i = 0; i < n; i++) {
          const val = this.payload(inner, depth + 1);
          if (keep) out.push({ type: inner, value: val });
        }
        return out;
      }
      case 10: {
        const out = Object.create(null);
        for (;;) {
          const t = this.u8();
          if (t === 0) return out;
          if (t > 12) throw new Error('bad tag id ' + t);
          const name = this.str();
          out[name] = { type: t, value: this.payload(t, depth + 1) };
        }
      }
      case 11: { const n = this.i32(); this.need(n * 4); this.p += n * 4; return { length: n }; }
      case 12: { const n = this.i32(); this.need(n * 8); this.p += n * 8; return { length: n }; }
      default: throw new Error('bad tag id ' + type);
    }
  }
}

function checkPng(bytes) {
  const sig = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
  if (bytes.length > MAX_THUMB_BYTES) throw new HttpError(413, 'bad_thumb', 'The thumbnail is larger than 256 KB.');
  if (bytes.length < 33 || !sig.every((b, i) => bytes[i] === b)) throw new HttpError(400, 'bad_thumb', 'The thumbnail is not a PNG.');
  const v = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  if (String.fromCharCode(...bytes.subarray(12, 16)) !== 'IHDR') throw new HttpError(400, 'bad_thumb', 'The thumbnail is not a PNG.');
  const w = v.getUint32(16), h = v.getUint32(20);
  if (w < 1 || h < 1 || w > MAX_THUMB_SIDE || h > MAX_THUMB_SIDE) throw new HttpError(400, 'bad_thumb', 'The thumbnail is larger than 512x512.');
}

// ---------------------------------------------------------------- helpers

function parseJson(body) {
  try {
    const o = JSON.parse(new TextDecoder().decode(body) || '{}');
    if (o && typeof o === 'object' && !Array.isArray(o)) return o;
  } catch { /* below */ }
  throw new HttpError(400, 'bad_json', 'The request body is not a JSON object.');
}

/** Trims, drops control characters and Minecraft § codes, and collapses spaces (keeping line breaks if asked). */
function cleanText(s, max, multiline) {
  let t = s.normalize('NFC').replace(/§./g, '').replace(/\r\n?/g, '\n');
  t = multiline
    ? t.replace(/[\u0000-\u0009\u000b-\u001f\u007f​-‏‪-‮⁦-⁩]/g, '').replace(/[ \t]+/g, ' ').replace(/\n{3,}/g, '\n\n')
    : t.replace(/[\u0000-\u001f\u007f​-‏‪-‮⁦-⁩]/g, '').replace(/\s+/g, ' ');
  return t.trim().slice(0, max);
}

function clampInt(v, dflt, min, max) {
  const n = Number.parseInt(v, 10);
  return Number.isFinite(n) ? Math.min(max, Math.max(min, n)) : dflt;
}

function randomId() {
  const alphabet = 'abcdefghijkmnopqrstuvwxyz23456789';
  const bytes = crypto.getRandomValues(new Uint8Array(12));
  let s = '';
  for (const b of bytes) s += alphabet[b % alphabet.length];
  return s.padEnd(12, 'a').replace(/[^a-z0-9]/g, 'a');
}

async function sha256(bytes) {
  return new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
}

function hex(bytes) {
  return Array.from(bytes, x => x.toString(16).padStart(2, '0')).join('');
}

function b64decode(s) {
  const bin = atob(s.replace(/\s+/g, ''));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function b64urlDecode(s) {
  const t = s.replace(/-/g, '+').replace(/_/g, '/');
  return b64decode(t + '='.repeat((4 - t.length % 4) % 4));
}
