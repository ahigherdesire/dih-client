/* Public Macro Library API (the in-game Macro Library screen talks to this).

   Reads are public:
     GET  /api/macros?q=&tag=&sort=stars|downloads|newest|trending&page=1&author=<id>&ids=a,b
          { items: [...], total, page, pages }              (no payloads)
     GET  /api/macros/<id>                                   one item with its payload
     GET  /api/macros/tags                                   { tags: { farming: 12, ... }, total }

   Writes carry the DIH identity (see verify()):
     POST   /api/macros                 { name, description, tags[], minecraft, payload }  -> { id }
     POST   /api/macros/<id>/star       { on: true|false }                                  -> { stars, starred }
     POST   /api/macros/<id>/report     { reason }
     POST   /api/macros/<id>/download   (unsigned; counted once per visitor, macro and day)
     DELETE /api/macros/<id>            author, or a moderator (god/admin)
     GET    /api/macros/starred         (signed) { ids: [...] }

   Safety on the server side: the payload must be gzip NBT under 64 KiB that decodes to a macro whose every step
   type is a built-in one (UPPER_SNAKE; addon steps are "namespace:id" and are refused), with no Java source,
   payload script or file path anywhere in it. The client runs a fuller scan on upload and again on download. */

const AUTH_BASE = 'https://auth.dihclient.com';
const TAGS = ['farming', 'automation', 'duping', 'basehunting', 'pvp', 'pve', 'building', 'trading', 'utility'];
const MAX_PAYLOAD = 64 * 1024;
const MAX_STEPS = 512;
const PAGE_SIZE = 12;
const UPLOADS_PER_DAY = 10;
const HIDE_AFTER_REPORTS = 5;
const MODERATORS = new Set(['god', 'admin']);
// keys that must never survive sharing (the client's sanitizeForSharing already clears them)
const FORBIDDEN_KEYS = new Set(['javaSource', 'payloadScript', 'customFilePath']);
const LIST_COLUMNS = 'id, name, description, tags, author_id, author_name, author_role, steps, step_types, size, sha256, minecraft, stars, downloads, created, updated';
const NO_STORE = { 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' };

export async function macrosApi(request, env, ctx, pathname) {
  try {
    const parts = pathname.replace(/\/+$/, '').split('/').slice(3); // after /api/macros
    const m = request.method;
    if (parts.length === 0) {
      if (m === 'GET') return list(request, env);
      if (m === 'POST') return upload(request, env);
    } else if (parts.length === 1) {
      if (parts[0] === 'tags' && m === 'GET') return tagCounts(env);
      if (parts[0] === 'starred' && m === 'GET') return starred(request, env);
      if (!validId(parts[0])) return err(404, 'not_found');
      if (m === 'GET') return one(env, parts[0]);
      if (m === 'DELETE') return remove(request, env, parts[0]);
    } else if (parts.length === 2 && validId(parts[0]) && m === 'POST') {
      if (parts[1] === 'star') return star(request, env, parts[0]);
      if (parts[1] === 'report') return report(request, env, parts[0]);
      if (parts[1] === 'download') return countDownload(request, env, ctx, parts[0]);
    }
    return err(404, 'not_found');
  } catch (e) {
    console.error('macros api', e);
    return err(500, 'server_error');
  }
}

// ---- reads ----

async function list(request, env) {
  const url = new URL(request.url);
  const q = (url.searchParams.get('q') || '').trim().slice(0, 64);
  const tag = (url.searchParams.get('tag') || '').toLowerCase();
  const sort = url.searchParams.get('sort') || 'stars';
  const author = (url.searchParams.get('author') || '').slice(0, 32);
  const ids = (url.searchParams.get('ids') || '').split(',').filter(validId).slice(0, 100);
  const page = Math.max(1, Math.min(500, parseInt(url.searchParams.get('page') || '1', 10) || 1));

  const where = ['hidden = 0'];
  const args = [];
  if (q) {
    where.push("(name LIKE ? ESCAPE '\\' OR description LIKE ? ESCAPE '\\' OR author_name LIKE ? ESCAPE '\\')");
    const like = '%' + q.replace(/[\\%_]/g, c => '\\' + c) + '%';
    args.push(like, like, like);
  }
  if (TAGS.includes(tag)) {
    where.push("(',' || tags || ',') LIKE ?");
    args.push('%,' + tag + ',%');
  }
  if (author) { where.push('author_id = ?'); args.push(author); }
  if (url.searchParams.has('ids')) {
    if (!ids.length) return Response.json({ items: [], total: 0, page: 1, pages: 1 }, { headers: NO_STORE });
    where.push('id IN (' + ids.map(() => '?').join(',') + ')');
    args.push(...ids);
  }
  const order = {
    downloads: 'downloads DESC, stars DESC',
    newest: 'created DESC',
    // stars weighted down by age in days (a simple gravity rank)
    trending: '(stars * 3 + downloads + 1) / ((? - created) / 86400000.0 + 2) DESC',
  }[sort] || 'stars DESC, downloads DESC';
  const orderArgs = sort === 'trending' ? [Date.now()] : [];
  const whereSql = where.join(' AND ');

  const total = await env.DB.prepare(`SELECT COUNT(*) AS n FROM macros WHERE ${whereSql}`).bind(...args).first('n');
  const { results } = await env.DB.prepare(
    `SELECT ${LIST_COLUMNS} FROM macros WHERE ${whereSql} ORDER BY ${order} LIMIT ? OFFSET ?`
  ).bind(...args, ...orderArgs, PAGE_SIZE, (page - 1) * PAGE_SIZE).all();
  return Response.json({
    items: results.map(shape), total, page, pages: Math.max(1, Math.ceil(total / PAGE_SIZE)), pageSize: PAGE_SIZE
  }, { headers: { 'Cache-Control': 'public, max-age=15', 'X-Content-Type-Options': 'nosniff' } });
}

async function one(env, id) {
  const row = await env.DB.prepare(`SELECT ${LIST_COLUMNS}, payload FROM macros WHERE id = ? AND hidden = 0`).bind(id).first();
  if (!row) return err(404, 'not_found');
  return Response.json({ ...shape(row), payload: row.payload }, { headers: { 'Cache-Control': 'public, max-age=30' } });
}

async function tagCounts(env) {
  const { results } = await env.DB.prepare('SELECT tags FROM macros WHERE hidden = 0').all();
  const tags = Object.fromEntries(TAGS.map(t => [t, 0]));
  for (const r of results) for (const t of r.tags.split(',')) if (t in tags) tags[t]++;
  return Response.json({ tags, total: results.length }, { headers: { 'Cache-Control': 'public, max-age=60' } });
}

async function starred(request, env) {
  const who = await verify(request, env, '');
  if (who.error) return err(401, who.error);
  const { results } = await env.DB.prepare('SELECT macro_id FROM macro_stars WHERE user_id = ? LIMIT 500').bind(who.id).all();
  return Response.json({ ids: results.map(r => r.macro_id) }, { headers: NO_STORE });
}

function shape(r) {
  return {
    id: r.id, name: r.name, description: r.description,
    tags: r.tags ? r.tags.split(',') : [],
    author: { id: r.author_id, name: r.author_name, role: r.author_role },
    steps: r.steps, stepTypes: r.step_types ? r.step_types.split(',') : [],
    size: r.size, sha256: r.sha256, minecraft: r.minecraft,
    stars: r.stars, downloads: r.downloads, created: r.created, updated: r.updated
  };
}

// ---- writes ----

async function upload(request, env) {
  const body = await request.text();
  if (body.length > MAX_PAYLOAD * 2) return err(413, 'too_large');
  const who = await verify(request, env, body);
  if (who.error) return err(401, who.error);
  let data;
  try { data = JSON.parse(body); } catch { return err(400, 'bad_json'); }

  const name = clean(data.name, 40);
  const description = clean(data.description, 400);
  const tags = [...new Set((Array.isArray(data.tags) ? data.tags : []).map(t => String(t).toLowerCase()))].filter(t => TAGS.includes(t));
  if (name.length < 3) return err(400, 'name_too_short');
  if (description.length < 10) return err(400, 'description_too_short');
  if (tags.length < 1 || tags.length > 3) return err(400, 'pick_1_to_3_tags');

  let bytes;
  try { bytes = Uint8Array.from(atob(String(data.payload || '')), c => c.charCodeAt(0)); } catch { return err(400, 'bad_payload'); }
  if (!bytes.length || bytes.length > MAX_PAYLOAD) return err(413, 'payload_too_large');
  let scan;
  try { scan = await scanPayload(bytes); } catch (e) { return err(422, 'not_a_macro'); }
  if (scan.error) return err(422, scan.error);

  const since = Date.now() - 86400000;
  const recent = await env.DB.prepare('SELECT COUNT(*) AS n FROM macros WHERE author_id = ? AND created > ?').bind(who.id, since).first('n');
  if (recent >= UPLOADS_PER_DAY && !MODERATORS.has(who.role)) return err(429, 'daily_upload_limit');

  const sha = hex(await crypto.subtle.digest('SHA-256', bytes));
  const dupe = await env.DB.prepare('SELECT id FROM macros WHERE author_id = ? AND sha256 = ?').bind(who.id, sha).first('id');
  if (dupe) return err(409, 'already_uploaded', { id: dupe });

  const id = newId();
  const now = Date.now();
  await env.DB.prepare(`INSERT INTO macros (id, name, description, tags, author_id, author_name, author_role, steps, step_types,
      size, sha256, payload, minecraft, created, updated) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`)
    .bind(id, name, description, tags.join(','), who.id, who.name, who.role, scan.steps, scan.types.join(','),
      bytes.length, sha, String(data.payload), clean(data.minecraft, 16), now, now).run();
  return Response.json({ id }, { status: 201, headers: NO_STORE });
}

async function star(request, env, id) {
  const body = await request.text();
  const who = await verify(request, env, body);
  if (who.error) return err(401, who.error);
  let on = true;
  try { on = JSON.parse(body || '{}').on !== false; } catch { /* default on */ }
  if (!await env.DB.prepare('SELECT 1 AS x FROM macros WHERE id = ? AND hidden = 0').bind(id).first('x')) return err(404, 'not_found');
  const change = on
    ? await env.DB.prepare('INSERT OR IGNORE INTO macro_stars (macro_id, user_id) VALUES (?, ?)').bind(id, who.id).run()
    : await env.DB.prepare('DELETE FROM macro_stars WHERE macro_id = ? AND user_id = ?').bind(id, who.id).run();
  if (change.meta.changes) {
    await env.DB.prepare('UPDATE macros SET stars = MAX(0, stars + ?) WHERE id = ?').bind(on ? 1 : -1, id).run();
  }
  const stars = await env.DB.prepare('SELECT stars FROM macros WHERE id = ?').bind(id).first('stars');
  return Response.json({ stars, starred: on }, { headers: NO_STORE });
}

async function report(request, env, id) {
  const body = await request.text();
  const who = await verify(request, env, body);
  if (who.error) return err(401, who.error);
  let reason = '';
  try { reason = clean(JSON.parse(body || '{}').reason, 200); } catch { /* empty */ }
  const res = await env.DB.prepare('INSERT OR IGNORE INTO macro_reports (macro_id, user_id, reason, created) VALUES (?, ?, ?, ?)')
    .bind(id, who.id, reason, Date.now()).run();
  if (res.meta.changes) {
    await env.DB.prepare('UPDATE macros SET reports = reports + 1, hidden = CASE WHEN reports + 1 >= ? THEN 1 ELSE hidden END WHERE id = ?')
      .bind(HIDE_AFTER_REPORTS, id).run();
  }
  return Response.json({ ok: true }, { headers: NO_STORE });
}

async function remove(request, env, id) {
  const who = await verify(request, env, '');
  if (who.error) return err(401, who.error);
  const owner = await env.DB.prepare('SELECT author_id FROM macros WHERE id = ?').bind(id).first('author_id');
  if (!owner) return err(404, 'not_found');
  if (owner !== who.id && !MODERATORS.has(who.role)) return err(403, 'not_yours');
  await env.DB.batch([
    env.DB.prepare('DELETE FROM macros WHERE id = ?').bind(id),
    env.DB.prepare('DELETE FROM macro_stars WHERE macro_id = ?').bind(id),
    env.DB.prepare('DELETE FROM macro_reports WHERE macro_id = ?').bind(id)
  ]);
  return Response.json({ ok: true }, { headers: NO_STORE });
}

async function countDownload(request, env, ctx, id) {
  const day = new Date().toISOString().slice(0, 10);
  const ip = request.headers.get('CF-Connecting-IP') || '';
  const key = await visitorKey(env, 'macro|' + day + '|' + ip + '|' + id);
  ctx.waitUntil((async () => {
    const first = await env.DB.prepare('INSERT OR IGNORE INTO macro_seen (key, day) VALUES (?, ?)').bind(key, day).run();
    if (!first.meta.changes) return;
    await env.DB.batch([
      env.DB.prepare('UPDATE macros SET downloads = downloads + 1 WHERE id = ?').bind(id),
      env.DB.prepare('DELETE FROM macro_seen WHERE day < ?').bind(day)
    ]);
  })().catch(e => console.error('macro download count', e)));
  return Response.json({ ok: true }, { headers: NO_STORE });
}

// ---- identity ----
// Headers: X-Dih-Token  the Ed25519 identity token from auth.dihclient.com (header.claims.sig, base64url)
//          X-Dih-Pub    the client's Ed25519 public key, SPKI base64; sha256(hex) must equal the token's `fp`
//          X-Dih-Ts     unix ms, within 5 minutes
//          X-Dih-Sig    base64 Ed25519 signature by that key over
//                       "dih-macros/1\n" + METHOD + "\n" + path + "\n" + ts + "\n" + sha256hex(body)
// So a leaked token alone cannot post: the request must also be signed by the key the token was issued to.

let authKey = null;
let authKeyAt = 0;

async function verify(request, env, body) {
  const token = request.headers.get('X-Dih-Token') || '';
  const pub = request.headers.get('X-Dih-Pub') || '';
  const ts = request.headers.get('X-Dih-Ts') || '';
  const sig = request.headers.get('X-Dih-Sig') || '';
  if (!token || !pub || !ts || !sig) return { error: 'sign_in_required' };
  if (Math.abs(Date.now() - Number(ts)) > 5 * 60 * 1000) return { error: 'clock_skew' };

  const dots = token.split('.');
  if (dots.length !== 3) return { error: 'bad_token' };
  const key = await authPublicKey();
  if (!key) return { error: 'auth_unreachable' };
  const enc = new TextEncoder();
  if (!await crypto.subtle.verify('Ed25519', key, b64url(dots[2]), enc.encode(dots[0] + '.' + dots[1]))) return { error: 'bad_token' };
  let claims;
  try { claims = JSON.parse(new TextDecoder().decode(b64url(dots[1]))); } catch { return { error: 'bad_token' }; }
  if (!claims.did || !(claims.exp * 1000 > Date.now())) return { error: 'token_expired' };

  const spki = b64(pub);
  if (hex(await crypto.subtle.digest('SHA-256', spki)).toLowerCase() !== String(claims.fp || '').toLowerCase()) return { error: 'key_mismatch' };
  const clientKey = await crypto.subtle.importKey('spki', spki, { name: 'Ed25519' }, false, ['verify']);
  const path = new URL(request.url).pathname;
  const msg = `dih-macros/1\n${request.method}\n${path}\n${ts}\n${hex(await crypto.subtle.digest('SHA-256', enc.encode(body)))}`;
  if (!await crypto.subtle.verify('Ed25519', clientKey, b64(sig), enc.encode(msg))) return { error: 'bad_signature' };

  const role = ['god', 'admin', 'gold', 'aqua', 'notbroke', 'blue'].includes(claims.role) ? claims.role : 'user';
  return { id: String(claims.did), name: clean(claims.uname || 'player', 32), role };
}

async function authPublicKey() {
  if (authKey && Date.now() - authKeyAt < 3600000) return authKey;
  try {
    const res = await fetch(AUTH_BASE + '/idpubkey', { cf: { cacheTtl: 3600, cacheEverything: true } });
    const { pub } = await res.json();
    authKey = await crypto.subtle.importKey('spki', b64(pub), { name: 'Ed25519' }, false, ['verify']);
    authKeyAt = Date.now();
  } catch (e) {
    console.error('idpubkey', e);
  }
  return authKey;
}

let hmacKey = null;
async function visitorKey(env, data) {
  if (!hmacKey) {
    const salt = await env.DB.prepare("SELECT v FROM meta WHERE k = 'salt'").first('v');
    hmacKey = await crypto.subtle.importKey('raw', new TextEncoder().encode(salt), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  }
  return hex((await crypto.subtle.sign('HMAC', hmacKey, new TextEncoder().encode(data))).slice(0, 16));
}

// ---- payload scan: gzip NBT -> { macro: { actions: [ { type, ... } ] } } ----

export async function scanPayload(gz) {
  const raw = new Uint8Array(await new Response(new Blob([gz]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer());
  if (raw.length > 1024 * 1024) return { error: 'payload_too_large' };
  const root = readNbt(raw);
  const macro = root && root.macro;
  const actions = macro && Array.isArray(macro.actions) ? macro.actions : null;
  if (!actions || !actions.length) return { error: 'no_steps' };
  if (actions.length > MAX_STEPS) return { error: 'too_many_steps' };
  const types = new Set();
  for (const a of actions) {
    const t = a && typeof a.type === 'string' ? a.type : '';
    if (!/^[A-Z][A-Z0-9_]{0,40}$/.test(t)) return { error: 'non_builtin_step' };
    types.add(t);
  }
  if (findForbidden(root, 0)) return { error: 'contains_code_or_path' };
  return { steps: actions.length, types: [...types].sort() };
}

function findForbidden(v, depth) {
  if (depth > 64 || v === null || typeof v !== 'object') return false;
  if (Array.isArray(v)) return v.some(x => findForbidden(x, depth + 1));
  for (const [k, x] of Object.entries(v)) {
    if (FORBIDDEN_KEYS.has(k) && x !== '' && x !== 0) return true;
    if (k === 'payloadScriptEnabled' && x) return true;
    if (findForbidden(x, depth + 1)) return true;
  }
  return false;
}

/** Minimal NBT reader (big-endian, Java edition). Strings use Java's modified UTF-8, which decodes as UTF-8 for
 *  everything but NUL and astral characters; good enough to read step types and key names. */
export function readNbt(buf) {
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  let p = 0;
  let nodes = 0;
  const dec = new TextDecoder();
  const need = n => { if (p + n > buf.length) throw new Error('eof'); };
  const str = () => { need(2); const n = dv.getUint16(p); p += 2; need(n); const s = dec.decode(buf.subarray(p, p + n)); p += n; return s; };
  const payload = (type, depth) => {
    if (depth > 64 || ++nodes > 200000) throw new Error('too deep');
    switch (type) {
      case 1: need(1); return dv.getInt8(p++);
      case 2: need(2); p += 2; return dv.getInt16(p - 2);
      case 3: need(4); p += 4; return dv.getInt32(p - 4);
      case 4: need(8); p += 8; return Number(dv.getBigInt64(p - 8));
      case 5: need(4); p += 4; return dv.getFloat32(p - 4);
      case 6: need(8); p += 8; return dv.getFloat64(p - 8);
      case 7: { need(4); const n = dv.getInt32(p); p += 4; if (n < 0) throw new Error('neg'); need(n); p += n; return n; }
      case 8: return str();
      case 9: {
        need(5); const t = dv.getUint8(p++); const n = dv.getInt32(p); p += 4;
        if (n < 0 || n > 100000) throw new Error('list');
        const out = [];
        for (let i = 0; i < n; i++) out.push(payload(t, depth + 1));
        return out;
      }
      case 10: {
        const out = {};
        for (;;) {
          need(1); const t = dv.getUint8(p++);
          if (t === 0) return out;
          const k = str();
          out[k] = payload(t, depth + 1);
        }
      }
      case 11: { need(4); const n = dv.getInt32(p); p += 4; if (n < 0) throw new Error('neg'); need(n * 4); p += n * 4; return n; }
      case 12: { need(4); const n = dv.getInt32(p); p += 4; if (n < 0) throw new Error('neg'); need(n * 8); p += n * 8; return n; }
      default: throw new Error('tag ' + type);
    }
  };
  need(1);
  const rootType = dv.getUint8(p++);
  if (rootType !== 10) throw new Error('root');
  str();
  return payload(10, 0);
}

// ---- helpers ----

function validId(s) { return /^[a-z2-7]{10}$/.test(s || ''); }
function newId() {
  const a = 'abcdefghijklmnopqrstuvwxyz234567';
  return Array.from(crypto.getRandomValues(new Uint8Array(10)), b => a[b & 31]).join('');
}
function clean(s, max) {
  return String(s == null ? '' : s).replace(/[\u0000-\u001f\u007f§]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, max);
}
function hex(buf) { return Array.from(new Uint8Array(buf), x => x.toString(16).padStart(2, '0')).join(''); }
function b64(s) { return Uint8Array.from(atob(s), c => c.charCodeAt(0)); }
function b64url(s) { return b64(s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4)); }
function err(status, code, extra) {
  return Response.json({ error: code, ...(extra || {}) }, { status, headers: NO_STORE });
}
