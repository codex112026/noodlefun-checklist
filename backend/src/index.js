import {adminHomeDrop, mobileHomeDrop, cleanHomeDropLogs} from './homedrop.js';
// NF Checkliste – Backend (Cloudflare Worker + D1 + R2)
// - Handy-App synchronisiert ueber /api/sync (Geraete-Token)
// - Web-Verwaltung (public/) nutzt /api/admin/* (Passwort + Session-Cookie)

const enc = new TextEncoder();

const FORMS = [
  'kuehl', 'wareneingang', 'reinigung', 'getraenke',
  'schaedlinge', 'massnahme', 'notlicht', 'notlicht_jahr',
];
const LISTS = ['cleaning', 'drinks', 'devices', 'lights', 'wareneingang', 'schaedlinge'];
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const ARCHIVE_RE = /^\d{4}-\d{2}_[a-z_]{3,40}\.pdf$/;
const ITEM_ID_RE = /^[A-Za-z0-9_-]{1,40}$/;

// ---------- Helfer ----------

const toHex = (buf) => [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, '0')).join('');
const sha256Hex = async (s) => toHex(await crypto.subtle.digest('SHA-256', enc.encode(s)));
const randomHex = (n) => {
  const a = new Uint8Array(n);
  crypto.getRandomValues(a);
  return toHex(a);
};

function timingSafeEqual(a, b) {
  if (a.length !== b.length) return false;
  let r = 0;
  for (let i = 0; i < a.length; i++) r |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return r === 0;
}

async function hmacHex(secret, msg) {
  const key = await crypto.subtle.importKey('raw', enc.encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return toHex(await crypto.subtle.sign('HMAC', key, enc.encode(msg)));
}

function json(data, status = 200, extra = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store', ...extra },
  });
}
const fail = (status, message) => json({ error: message }, status);

async function readJson(request, maxBytes = 5_000_000) {
  const text = await request.text();
  if (text.length > maxBytes) throw new HttpError(413, 'Anfrage zu gross');
  try {
    return JSON.parse(text || '{}');
  } catch (e) {
    throw new HttpError(400, 'Ungueltiges JSON');
  }
}

class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

const clientIp = (request) => request.headers.get('cf-connecting-ip') || 'unknown';

// ---------- Sperre gegen Raten ----------

// Reserve an attempt atomically before any expensive or asynchronous checks.
async function takeAttempt(env, key, limit = 10, windowMs = 15 * 60 * 1000) {
  const now = Date.now();
  return !!(await env.DB.prepare(
    `INSERT INTO throttle(k,n,ts) VALUES(?,1,?)
     ON CONFLICT(k) DO UPDATE SET n=CASE WHEN ?-ts>=? THEN 1 ELSE n+1 END,
     ts=CASE WHEN ?-ts>=? THEN ? ELSE ts END
     WHERE n < ? OR ?-ts>=? RETURNING n`
  ).bind(key,now,now,windowMs,now,windowMs,now,limit,now,windowMs).first());
}
const clearFailures = (env, key) => env.DB.prepare('DELETE FROM throttle WHERE k = ?').bind(key).run();

// ---------- Anmeldung (Verwaltung) ----------

function requireConfigured(env) {
  if (!env.ADMIN_PASSWORD || !env.SESSION_SECRET) throw new HttpError(500, 'Server nicht konfiguriert (ADMIN_PASSWORD / SESSION_SECRET fehlen)');
}

const adminSessionHash=async(env,token)=>hmacHex(env.SESSION_SECRET,'admin-session:'+token+':'+await sha256Hex(env.ADMIN_PASSWORD));

async function login(request, env) {
  requireConfigured(env);
  const key = 'login:' + clientIp(request);
  if (!(await takeAttempt(env, key))) return fail(429, 'Zu viele Versuche. Bitte spaeter erneut versuchen.');
  const body = await readJson(request, 10_000);
  const given = await sha256Hex(String(body.password || ''));
  const real = await sha256Hex(env.ADMIN_PASSWORD);
  if (!timingSafeEqual(given, real)) {
    await new Promise((r) => setTimeout(r, 400));
    return fail(401, 'Passwort falsch');
  }
  await clearFailures(env, key);
  const exp = Date.now() + 12 * 3600 * 1000;
  const token = randomHex(32);
  await env.DB.prepare('INSERT INTO admin_sessions(id_hash,expires_at) VALUES(?,?)').bind(await adminSessionHash(env,token),exp).run();
  const cookie = `nf_session=${token}; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=${12 * 3600}`;
  return json({ ok: true }, 200, { 'set-cookie': cookie });
}
function sessionToken(request) {
  return (request.headers.get('cookie') || '').match(/(?:^|;\s*)nf_session=([a-f0-9]{64})(?:;|$)/)?.[1];
}
async function logout(request,env) {
  const token=sessionToken(request);
  if(token&&env.SESSION_SECRET&&env.ADMIN_PASSWORD) await env.DB.prepare('DELETE FROM admin_sessions WHERE id_hash=?').bind(await adminSessionHash(env,token)).run();
  return json({ok:true},200,{'set-cookie':'nf_session=; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=0'});
}
async function hasSession(request, env) {
  if (!env.SESSION_SECRET || !env.ADMIN_PASSWORD) return false;
  const token=sessionToken(request);
  return !!token && !!(await env.DB.prepare('SELECT id_hash FROM admin_sessions WHERE id_hash=? AND expires_at>?').bind(await adminSessionHash(env,token),Date.now()).first());
}

async function requireAdmin(request, env) {
  if (!(await hasSession(request, env))) throw new HttpError(401, 'Nicht angemeldet');
  if (request.method !== 'GET' && request.headers.get('x-requested-with') !== 'nf') {
    throw new HttpError(403, 'Ungueltige Anfrage');
  }
}

// ---------- Geraete ----------

async function authDevice(request, env, allowPending=false) {
  const m = (request.headers.get('authorization') || '').match(/^Bearer\s+([0-9a-f]{64})$/i);
  if (!m) return null;
  const hash = await sha256Hex(m[1].toLowerCase());
  const row = await env.DB.prepare('SELECT d.id, d.name, d.approved, d.last_seen, d.email, d.test_mode_quarantine, a.can_view, a.can_fill, a.can_edit, a.can_manage_forms, a.test_mode, a.visible_forms FROM devices d INNER JOIN authorized_emails a ON a.email = d.email AND a.active = 1 WHERE d.token_hash = ? AND d.revoked = 0').bind(hash).first();
  if (!row || (!row.approved && !allowPending)) return null;
  if (!row.approved) return {id:row.id,approved:false,permissions:noPermissions()};
  const now = Date.now();
  if (!row.test_mode && !row.test_mode_quarantine && (!row.last_seen || now - row.last_seen > 60_000)) {
    await env.DB.prepare('UPDATE devices SET last_seen = ? WHERE id = ?').bind(now, row.id).run();
  }
  row.testModeQuarantine = !!row.test_mode_quarantine;
  row.permissions = { canView: !!row.can_view, canFill: !!row.can_fill, canEdit: !!row.can_edit, canManageForms: !!row.can_manage_forms, testMode: !!row.test_mode, visibleForms: JSON.parse(row.visible_forms || '[]'), canExport: !!row.can_view };
  return row;
}

const noPermissions=()=>({canView:false,canFill:false,canEdit:false,canManageForms:false,testMode:false,visibleForms:[],canExport:false});

function cleanEmail(value) {
  // Trim only. Deliberately do not lowercase: the whitelist is case-sensitive.
  return String(value || '').trim();
}

async function activateDevice(request, env) {
  const body = await readJson(request, 10_000);
  const email = cleanEmail(body.email);
  const name = String(body.name || 'Geraet').trim().slice(0, 60) || 'Geraet';
  const key = 'activate:' + clientIp(request);
  if (!(await takeAttempt(env, key, 20)) || !(await takeAttempt(env, "activate:global",120,3600000))) return fail(429, 'Zu viele Versuche. Bitte spaeter erneut versuchen.');
  if (!email || email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    return fail(400, 'E-Mail-Adresse ungueltig');
  }
  const allowed = await env.DB.prepare('SELECT email FROM authorized_emails WHERE email = ? AND active = 1').bind(email).first();
  if (!allowed) {
    await new Promise((r) => setTimeout(r, 250));
    return fail(403, 'E-Mail-Adresse nicht freigegeben oder deaktiviert');
  }
  const token = randomHex(32);
  const id = crypto.randomUUID();
  await env.DB.prepare('INSERT INTO devices (id, name, token_hash, created_at, email, test_mode_quarantine) VALUES (?, ?, ?, ?, ?, (SELECT test_mode FROM authorized_emails WHERE email = ?))')
    .bind(id, name, await sha256Hex(token), Date.now(), email, email).run();
  return json({token,deviceId:id,pendingApproval:true,permissions:noPermissions()});
}

// ---------- Datenpruefung ----------

function cleanStringMap(obj, maxEntries, maxValueLen) {
  const out = {};
  if (!obj || typeof obj !== 'object') return out;
  let n = 0;
  for (const [k, v] of Object.entries(obj)) {
    if (n++ >= maxEntries) break;
    if (typeof k !== 'string' || k.length > 60) continue;
    out[k] = String(v ?? '').slice(0, maxValueLen);
  }
  return out;
}

function sanitizeEntry(e) {
  if (!e || typeof e !== 'object') return null;
  if (!UUID_RE.test(String(e.id || ''))) return null;
  if (!FORMS.includes(e.form)) return null;
  const t = Number(e.t);
  const updatedAt = Number(e.updatedAt);
  if (!Number.isFinite(t) || !Number.isFinite(updatedAt)) return null;
  return {
    id: String(e.id).toLowerCase(),
    form: e.form,
    t: Math.trunc(t),
    name: String(e.name || '').slice(0, 200),
    v: cleanStringMap(e.v, 400, 4000),
    updatedAt: Math.trunc(updatedAt),
    deleted: e.deleted ? 1 : 0,
  };
}

function sanitizeItem(it) {
  if (!it || typeof it !== 'object') return null;
  if (!LISTS.includes(it.list)) return null;
  if (!ITEM_ID_RE.test(String(it.id || ''))) return null;
  const updatedAt = Number(it.updatedAt);
  if (!Number.isFinite(updatedAt)) return null;
  const name = String(it.name || '').slice(0, 200);
  if (!name) return null;
  return {
    list: it.list,
    id: String(it.id),
    name,
    attrs: cleanStringMap(it.attrs, 30, 1000),
    active: it.active === false || it.active === 0 ? 0 : 1,
    deleted: it.deleted ? 1 : 0,
    updatedAt: Math.trunc(updatedAt),
  };
}

function upsertEntryStmt(env, e, srvTs, deviceId, createOnly=false) {
  return env.DB.prepare(
    `INSERT INTO entries (id, form, t, name, v, updated_at, deleted, srv_ts, device, creator_device)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(id) ${createOnly?"DO NOTHING":"DO UPDATE SET form = excluded.form, t = excluded.t, name = excluded.name, v = excluded.v, updated_at = excluded.updated_at, deleted = excluded.deleted, srv_ts = excluded.srv_ts, device = excluded.device WHERE excluded.updated_at > entries.updated_at AND excluded.form = entries.form"}`,
  ).bind(e.id, e.form, e.t, e.name, JSON.stringify(e.v), e.updatedAt, e.deleted, srvTs, deviceId, deviceId);
}

function upsertItemStmt(env, it, srvTs, deviceId) {
  return env.DB.prepare(
    `INSERT INTO items (list_key, id, name, attrs, active, deleted, updated_at, srv_ts, device)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(list_key, id) DO UPDATE SET name = excluded.name, attrs = excluded.attrs, active = excluded.active,
       deleted = excluded.deleted, updated_at = excluded.updated_at, srv_ts = excluded.srv_ts, device = excluded.device
     WHERE excluded.updated_at > items.updated_at`,
  ).bind(it.list, it.id, it.name, JSON.stringify(it.attrs), it.active, it.deleted, it.updatedAt, srvTs, deviceId);
}

async function runBatches(env, stmts) {
  for (let i = 0; i < stmts.length; i += 50) await env.DB.batch(stmts.slice(i, i + 50));
}

const entryOut = (r) => ({
  id: r.id, form: r.form, t: r.t, name: r.name, v: JSON.parse(r.v),
  updatedAt: r.updated_at, deleted: !!r.deleted, hasSig: !!r.has_sig, sigHash: r.has_sig ? r.sig_hash || null : null,
});
const sameItem=(r,it)=>r.name===it.name && r.updated_at===it.updatedAt && r.active===it.active &&
  r.deleted===it.deleted && JSON.stringify(Object.entries(JSON.parse(r.attrs)).sort())===JSON.stringify(Object.entries(it.attrs).sort());
const itemOut = (r) => ({
  list: r.list_key, id: r.id, name: r.name, attrs: JSON.parse(r.attrs),
  active: !!r.active, deleted: !!r.deleted, updatedAt: r.updated_at,
});

// ---------- Sync (Handy) ----------

async function sync(request, env, dev) {
  const body = await readJson(request);
  const now = Date.now();
  const base = now * 1000;
  if (dev.permissions.testMode) {
    const rows = (await env.DB.prepare('SELECT list_key, id, name, attrs, active, deleted, updated_at FROM items ORDER BY list_key, id').all()).results;
    return json({ workspaceId: 'noodlefun-test-local', now, cursor: Number(body.since) || 0, more: false,
      entries: [], items: rows.map(itemOut), deletedArchive: [], permissions: dev.permissions, testMode: true });
  }
  if (dev.testModeQuarantine || body.completeTestQuarantine === true) {
    // Quarantine is sticky. A device may release it only with an explicit empty acknowledgement
    // after the client has permanently marked all test-period changes as local-only.
    const hasPayload = (Array.isArray(body.entries) && body.entries.length > 0) ||
      (Array.isArray(body.items) && body.items.length > 0);
    if (body.completeTestQuarantine === true && !hasPayload) {
      await env.DB.prepare('UPDATE devices SET test_mode_quarantine = 0 WHERE id = ?').bind(dev.id).run();
      const rows = (await env.DB.prepare('SELECT list_key, id, name, attrs, active, deleted, updated_at FROM items ORDER BY list_key, id').all()).results;
      return json({ workspaceId: 'noodlefun', now, cursor: Number(body.since) || 0, more: false,
        entries: [], items: rows.map(itemOut), deletedArchive: [], permissions: dev.permissions, testMode: false, testQuarantineReleased: true });
    }
    return json({ workspaceId: 'noodlefun-test-quarantine', now, cursor: Number(body.since) || 0, more: false,
      entries: [], items: [], deletedArchive: [], permissions: dev.permissions, testMode: false, testDataQuarantined: true });
  }
  let counter = 0;
  const since = Number(body.since) || 0;

  const stmts = [];
  const visibleForms = new Set(dev.permissions.canView ? dev.permissions.visibleForms : []);
  const rejectedEntries = [], rejectedItems = [], attempted = [], itemAttempts = [];
  const sameEntry=(row,e)=>row.form===e.form&&row.t===e.t&&row.name===e.name&&row.updated_at===e.updatedAt&&row.deleted===e.deleted&&JSON.stringify(Object.entries(JSON.parse(row.v)).sort())===JSON.stringify(Object.entries(e.v).sort());
  const entries = Array.isArray(body.entries) ? body.entries : [];
  const items = Array.isArray(body.items) ? body.items : [];
  if (entries.length > 500 || items.length > 500) return fail(413, 'Zu viele Einträge pro Synchronisierung');
  for (const raw of entries) {
    const e = sanitizeEntry(raw);
    const reject = reason => rejectedEntries.push({id:String(raw?.id||''),reason});
    if (!e || !visibleForms.has(e.form)) { reject('invalid_or_hidden_form'); continue; }
    const existing = await env.DB.prepare('SELECT * FROM entries WHERE id = ?').bind(e.id).first();
    if (existing && existing.form !== e.form) { reject('form_mismatch'); continue; }
    if (!existing && !dev.permissions.canFill) { reject('create_denied'); continue; }
    if (existing && !dev.permissions.canEdit) {
      // Retrying an identical acknowledged version is safe, but a different payload is not.
      if (!sameEntry(existing,e)) reject('edit_denied');
      continue;
    }
    if (existing && e.updatedAt < existing.updated_at) { reject('newer_server_record'); continue; }
    if (existing && e.updatedAt === existing.updated_at) { if(!sameEntry(existing,e))reject("version_conflict"); continue; }
    stmts.push(upsertEntryStmt(env, e, base + counter++, dev.id,!dev.permissions.canEdit));attempted.push(e);
  }
  for (const raw of items) {
    const it = sanitizeItem(raw);
    if(it) {
      const row = await env.DB.prepare('SELECT * FROM items WHERE list_key=? AND id=?').bind(it.list,it.id).first();
      if(row && sameItem(row,it)) continue;
      if(row && row.updated_at >= it.updatedAt){
        rejectedItems.push({list:it.list,id:it.id,reason:'version_conflict'});
        continue;
      }
    }
    if (!it || !dev.permissions.canManageForms) {
      rejectedItems.push({id:String(raw?.id||''),list:String(raw?.list||''),reason:'invalid_or_denied'});
      continue;
    }
    itemAttempts.push(it);
    stmts.push(upsertItemStmt(env, it, base + counter++, dev.id));
  }
  await runBatches(env, stmts);
  for(const e of attempted){ const saved=await env.DB.prepare("SELECT * FROM entries WHERE id=?").bind(e.id).first();if(!saved||!sameEntry(saved,e))rejectedEntries.push({id:e.id,reason:"concurrent_conflict"}); }

  for(const it of itemAttempts){
    const row=await env.DB.prepare('SELECT * FROM items WHERE list_key=? AND id=?').bind(it.list,it.id).first();
    if(!row || !sameItem(row,it)) rejectedItems.push({list:it.list,id:it.id,reason:'concurrent_conflict'});
  }
  for(const r of rejectedEntries){
    const row=await env.DB.prepare('SELECT * FROM entries WHERE id=?').bind(r.id).first();
    if(row && visibleForms.has(row.form)) r.server=entryOut(row);
  }
  for(const r of rejectedItems){
    const row=await env.DB.prepare('SELECT * FROM items WHERE list_key=? AND id=?').bind(r.list,r.id).first();
    if(row && dev.permissions.canView) r.server=itemOut(row);
  }
  const entRows = (await env.DB.prepare(
    `SELECT id, form, t, name, v, updated_at, deleted, has_sig, sig_hash, srv_ts FROM entries
     WHERE srv_ts > ? AND (device IS NULL OR device != ?) AND form IN (${[...visibleForms].map(() => '?').join(',') || "'__none__'"}) ORDER BY srv_ts LIMIT 501`,
  ).bind(since, dev.id, ...visibleForms).all()).results;
  const itemRows = (await env.DB.prepare(
    `SELECT list_key, id, name, attrs, active, deleted, updated_at, srv_ts FROM items
     WHERE srv_ts > ? AND (device IS NULL OR device != ?) ORDER BY srv_ts LIMIT 501`,
  ).bind(since, dev.id).all()).results;

  let more = false;
  let cursor = base + 999;
  let ents = entRows;
  let its = itemRows;
  if (ents.length > 500) {
    more = true;
    ents = ents.slice(0, 500);
    cursor = Math.min(cursor, ents[499].srv_ts);
  }
  if (its.length > 500) {
    more = true;
    its = its.slice(0, 500);
    cursor = Math.min(cursor, its[499].srv_ts);
  }

  const deletedArchive = dev.permissions.canExport ? (await env.DB.prepare('SELECT name FROM archive WHERE deleted = 1').all()).results.map((r) => r.name) : [];

  return json({
    workspaceId: 'noodlefun',
    now,
    cursor,
    more,
    rejectedEntries, rejectedItems,
    entries: ents.map(entryOut),
    items: its.map(itemOut),
    deletedArchive,
    permissions: dev.permissions,
    testMode: false,
  });
}

// ---------- Unterschriften & Archiv ----------

async function signatureRecord(env,id,dev) {
  const row = await env.DB.prepare('SELECT updated_at,sig_hash,sig_version,form, deleted, has_sig, creator_device FROM entries WHERE id = ?').bind(id).first();
  if (!row || row.deleted || (dev && (!dev.permissions.canView || !dev.permissions.visibleForms.includes(row.form)))) return null;
  return row;
}
async function putSignature(request, env, id, dev) {
  const row = await signatureRecord(env,id,dev);
  if (!row) return fail(404, 'Eintrag nicht gefunden');
  const version=request.headers.get('X-Entry-Version');
  const digest=request.headers.get('X-Signature-SHA256');
  const legacy=version===null && digest===null;
  if(!dev.permissions.canEdit && !(dev.permissions.canFill && row.creator_device===dev.id)) return fail(403,'Keine Berechtigung');
  if(legacy && row.has_sig) return fail(403,'App-Update erforderlich');
  if(!legacy && version!==String(row.updated_at)) return fail(409,'Versionskonflikt');
  const buf=await request.arrayBuffer();
  if(buf.byteLength<50 || buf.byteLength>400000) return fail(400,'Bild ungueltig');
  const hash=toHex(await crypto.subtle.digest('SHA-256',buf));
  if(!legacy && digest!==hash) return fail(400,'Prüfsumme ungültig');
  if(row.sig_version===row.updated_at && row.has_sig)
    return row.sig_hash===hash ? json({ok:true}) : fail(409,'Versionskonflikt');
  if(row.has_sig && !dev.permissions.canEdit) return fail(403,'Keine Berechtigung');
  const written=await env.FILES.put(signatureKey(id,hash,row.updated_at),buf,{httpMetadata:{contentType:'image/png'}});
  if(!written) return fail(503,'Speicherfehler');
  const result=await env.DB.prepare(`UPDATE entries SET has_sig=1,sig_hash=?,sig_version=updated_at,srv_ts=?,device=NULL
    WHERE id=? AND deleted=0 AND updated_at=? AND has_sig=? AND sig_hash IS ? AND sig_version IS ?`)
    .bind(hash,Date.now()*1000,id,row.updated_at,row.has_sig,row.sig_hash,row.sig_version).run();
  if(!result.meta.changes){
    const current=await signatureRecord(env,id,dev);
    if(!current || current.updated_at!==row.updated_at || current.sig_hash!==hash || current.sig_version!==row.updated_at)
      return fail(409,'Versionskonflikt');
  } else if(row.has_sig) {
    // Cleanup only after the pointer commits. A later version may reuse the same bytes.
    try { await removeSignature(env,id,row); }
    catch { console.warn('Previous signature cleanup failed'); }
  }
  return json({ok:true});
}

const signatureKey=(id,hash,version)=>hash
  ? `sig/${id}/${version==null?'':version+'-'}${hash}.png`
  : `sig/${id}.png`;
async function removeSignature(env,id,row){
  await env.FILES.delete(signatureKey(id,row.sig_hash,row.sig_version));
  // R3 wrote hash-only objects. R4 never writes these keys.
  if(row.sig_hash && row.sig_version!=null) await env.FILES.delete(signatureKey(id,row.sig_hash));
}
async function getSignature(env,id){
  const row=await signatureRecord(env,id);
  if(!row?.has_sig) return fail(404,'Keine Unterschrift');
  let obj=await env.FILES.get(signatureKey(id,row.sig_hash,row.sig_version));
  if(!obj && row.sig_hash && row.sig_version!=null) obj=await env.FILES.get(signatureKey(id,row.sig_hash));
  if (!obj) return fail(404, 'Keine Unterschrift');
  return new Response(obj.body, { headers: { 'content-type': 'image/png', 'cache-control': 'private, no-store' } });
}

async function uploadArchive(request, env, name) {
  if (!ARCHIVE_RE.test(name)) return fail(400, 'Dateiname ungueltig');
  const row = await env.DB.prepare('SELECT deleted FROM archive WHERE name = ?').bind(name).first();
  if (row && row.deleted) return fail(410, 'Wurde im Backend geloescht');
  const buf = await request.arrayBuffer();
  if (buf.byteLength < 200 || buf.byteLength > 30_000_000) return fail(400, 'PDF ungueltig');
  const head = new TextDecoder().decode(buf.slice(0, 5));
  if (head !== '%PDF-') return fail(400, 'Keine PDF-Datei');
  const key = `archive/${name}`;
  if (!row) await env.FILES.put(key, buf, {onlyIf:{etagDoesNotMatch:'*'},httpMetadata:{contentType:'application/pdf'}});
  const obj = await env.FILES.get(key);
  if (!obj) return fail(409, 'Archivdatei fehlt; lokale Datei behalten');
  const old = await new Response(obj.body).arrayBuffer();
  const hexDigest = async value => Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',value)), b => b.toString(16).padStart(2,'0')).join('');
  if (old.byteLength !== buf.byteLength || await hexDigest(old) !== await hexDigest(buf)) return fail(409,'Gleicher Dateiname, anderer Inhalt; lokale PDF behalten');
  await env.DB.prepare('INSERT OR IGNORE INTO archive (name, size, uploaded_at) VALUES (?, ?, ?)').bind(name, buf.byteLength, Date.now()).run();
  const final = await env.DB.prepare('SELECT deleted FROM archive WHERE name=?').bind(name).first();
  if (final?.deleted) return fail(410,'Wurde im Backend geloescht');
  return json({ok:true,existing:!!row});
}

// ---------- Verwaltung (Web) ----------

async function revokeDevices(env,field,value) {
  // field is a fixed internal constant, never request input.
  if (!['id','email'].includes(field)) throw Error('Invalid selector');
  await env.DB.batch([
    env.DB.prepare(`UPDATE homedrop_config SET rotation_required=1,rotation_epoch=rotation_epoch+1 WHERE EXISTS (SELECT 1 FROM devices WHERE ${field}=? AND revoked=0 AND homedrop_allowed=1)`).bind(value),
    env.DB.prepare(`UPDATE devices SET revoked=1,homedrop_allowed=0 WHERE ${field}=?`).bind(value)
  ]);
}
async function listTemplates(db) {
  const {results}=await db.prepare(
    'SELECT t.*, (SELECT count(*) FROM scan_template_votes v WHERE v.template_id=t.id) AS votes '+
    'FROM scan_templates t ORDER BY t.issuer,t.kind,t.updated_at DESC'
  ).all();
  return json({templates:results.map(t=>({...t,active:t.status==='enabled'||(t.status==='auto'&&t.votes>=3)}))},
    200,{'cache-control':'private, no-store'});
}

async function deviceTemplates(request,env,write) {
  const dev=await authDevice(request,env,true);
  if(!dev)return fail(401,'Gerät nicht gekoppelt');
  const p=dev.permissions;
  if(!dev.approved || p.testMode || dev.testModeQuarantine || !p.canView ||
      !p.visibleForms.includes('wareneingang') || (write && !p.canFill))return fail(403,'Keine Berechtigung');
  if(!write)return listTemplates(env.DB);
  const data=await readJson(request,2048);
  const {issuer,kind,supplier,prefix,digits,number_hash}=data||{};
  if(![issuer,kind,supplier,prefix,number_hash].every(v=>typeof v==='string') ||
      !/^(?:ATU[0-9]{8}|[a-z0-9-]{2,50}\.[a-z]{2,12})$/.test(issuer) ||
      !['RN','LS'].includes(kind) || supplier!==supplier.trim() || !/^[\p{L}0-9 &.'’/-]{2,96}$/u.test(supplier) ||
      !/^[A-Z]{1,8}-?$/.test(prefix) || !Number.isInteger(digits) || digits<3 || digits>16 ||
      !/^[a-f0-9]{64}$/.test(number_hash))return fail(400,'Ungültige Vorlage');
  const id=await sha256Hex([issuer,kind,supplier.toLowerCase(),prefix,digits].join('|'));
  if(data.id!==undefined && data.id!==id)return fail(400,'Vorlagen-ID ungültig');
  const db=env.DB,now=Date.now();
  // One transaction: a retry cannot add a second vote or revive a tombstone.
  await db.batch([
    db.prepare('INSERT OR IGNORE INTO scan_templates(id,issuer,kind,supplier,prefix,digits,created_at,updated_at) '+
      'SELECT ?,?,?,?,?,?,?,? WHERE NOT EXISTS (SELECT 1 FROM scan_template_votes WHERE number_hash=?)')
      .bind(id,issuer,kind,supplier,prefix,digits,now,now,number_hash),
    db.prepare('INSERT OR IGNORE INTO scan_template_votes(number_hash,template_id,device_id,created_at) '+
      "SELECT ?,id,?,? FROM scan_templates WHERE id=? AND status!='deleted'").bind(number_hash,dev.id,now,id),
    db.prepare('UPDATE scan_templates SET updated_at=max(updated_at+1,?) WHERE id=? AND changes()=1').bind(now,id)
  ]);
  return json({ok:true,id});
}

async function changeTemplate(request,db,id) {
  const {status,updated_at}=await readJson(request,512)||{};
  if(!['enabled','disabled','deleted','reset'].includes(status))return fail(400,'Status ungültig');
  const current=await db.prepare('SELECT status,updated_at FROM scan_templates WHERE id=?').bind(id).first();
  if(!current)return fail(404,'Vorlage fehlt');
  if(current.status==='deleted' || (updated_at!==undefined && updated_at!==current.updated_at))
    return fail(409,'Vorlage geändert · 请刷新页面');
  const ops=[db.prepare("UPDATE scan_templates SET status=?,updated_at=max(updated_at+1,?) WHERE id=? AND updated_at=? AND status!='deleted'")
    .bind(status==='reset'?'auto':status,Date.now(),id,current.updated_at)];
  if(status==='reset')ops.push(db.prepare('DELETE FROM scan_template_votes WHERE template_id=? AND changes()=1').bind(id));
  const [result]=await db.batch(ops);
  return result.meta.changes ? json({ok:true}) : fail(409,'Vorlage geändert · 请刷新页面');
}

async function adminRoutes(request, env, url, path, method) {
  await requireAdmin(request, env);
  let m;

  if(path==='/api/admin/templates' && method==='GET')return listTemplates(env.DB);
  if(method==='POST' && (m=path.match(/^\/api\/admin\/templates\/([a-f0-9]{64})\/status$/)))
    return changeTemplate(request,env.DB,m[1]);
  if (path === '/api/admin/me') return json({ ok: true });
  if (path.startsWith('/api/admin/homedrop/')) return adminHomeDrop(request, env, path, method);

  if (path === '/api/admin/emails' && method === 'GET') {
    const rows = (await env.DB.prepare(
      `SELECT a.email, a.active, a.created_at, a.can_view, a.can_fill, a.can_edit, a.can_manage_forms, a.test_mode, a.visible_forms, COUNT(d.id) AS device_count
       FROM authorized_emails a LEFT JOIN devices d ON d.email = a.email
       GROUP BY a.email ORDER BY a.created_at DESC`,
    ).all()).results;
    return json({ emails: rows });
  }
  if (path === '/api/admin/emails' && method === 'POST') {
    const body = await readJson(request, 10_000);
    const email = cleanEmail(body.email);
    if (!email || email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) return fail(400, 'E-Mail-Adresse ungueltig');
    const existing = await env.DB.prepare('SELECT email FROM authorized_emails WHERE email = ?').bind(email).first();
    if (existing) return fail(409, 'E-Mail-Adresse ist bereits vorhanden');
    await env.DB.prepare('INSERT INTO authorized_emails (email, active, created_at) VALUES (?, 1, ?)')
      .bind(email, Date.now()).run();
    return json({ ok: true });
  }
  if ((m = path.match(/^\/api\/admin\/emails\/(.+)\/permissions$/)) && method === 'POST') {
    const email = decodeURIComponent(m[1]).trim();
    const body = await readJson(request, 20_000);
    const forms = Array.isArray(body.visibleForms) ? [...new Set(body.visibleForms.filter((x) => FORMS.includes(x)))] : [];
    const current = await env.DB.prepare('SELECT test_mode,can_view,can_fill,can_edit,visible_forms FROM authorized_emails WHERE email = ?').bind(email).first();
    if (!current) return fail(404, 'E-Mail-Adresse nicht gefunden');
    const nextTestMode = body.testMode ? 1 : 0;
    if (current.test_mode === 1 && nextTestMode === 0 && body.confirmEmail !== email) return fail(403, 'Zum Beenden des Testmodus muss die E-Mail-Adresse exakt eingegeben werden');
    const lost = (current.can_view && !body.canView) || (current.can_fill && !body.canFill) ||
      (current.can_edit && !body.canEdit) || JSON.parse(current.visible_forms||'[]').some(form=>!forms.includes(form)) ||
      (current.test_mode !== 1 && nextTestMode === 1);
    const statements=[env.DB.prepare('UPDATE authorized_emails SET can_view = ?, can_fill = ?, can_edit = ?, can_manage_forms = ?, visible_forms = ?, test_mode = ? WHERE email = ?')
      .bind(body.canView ? 1 : 0, body.canFill ? 1 : 0, body.canEdit ? 1 : 0, body.canManageForms ? 1 : 0, JSON.stringify(forms), nextTestMode, email)];
    if (nextTestMode === 1) statements.push(env.DB.prepare('UPDATE devices SET test_mode_quarantine=1 WHERE email=?').bind(email));
    if (lost) {
      statements.push(env.DB.prepare('UPDATE homedrop_config SET rotation_required=1,rotation_epoch=rotation_epoch+1 WHERE EXISTS (SELECT 1 FROM devices WHERE email=? AND revoked=0 AND homedrop_allowed=1)').bind(email));
      statements.push(env.DB.prepare('UPDATE devices SET homedrop_allowed=0 WHERE email=?').bind(email));
    }
    await env.DB.batch(statements);
    return json({ ok: true });
  }
  if ((m = path.match(/^\/api\/admin\/emails\/(.+)\/status$/)) && method === 'POST') {
    const email = decodeURIComponent(m[1]).trim();
    const body = await readJson(request, 10_000);
    const active = body.active ? 1 : 0;
    await env.DB.prepare('UPDATE authorized_emails SET active = ? WHERE email = ?').bind(active, email).run();
    if (!active) await revokeDevices(env,'email',email);
    return json({ ok: true });
  }
  if ((m = path.match(/^\/api\/admin\/emails\/(.+)$/)) && method === 'DELETE') {
    const email = decodeURIComponent(m[1]).trim();
    await revokeDevices(env,'email',email);
    await env.DB.prepare('DELETE FROM authorized_emails WHERE email = ?').bind(email).run();
    return json({ ok: true });
  }


  if (path === '/api/admin/devices' && method === 'GET') {
    const rows = (await env.DB.prepare('SELECT id, name, email, created_at, last_seen, revoked, approved, homedrop_allowed FROM devices ORDER BY created_at DESC').all()).results;
    return json({ devices: rows });
  }
  if ((m = path.match(/^\/api\/admin\/devices\/([0-9a-f-]{36})\/approve$/)) && method === 'POST') {
    const res=await env.DB.prepare('UPDATE devices SET approved=1 WHERE id=? AND revoked=0 AND EXISTS (SELECT 1 FROM authorized_emails a WHERE a.email=devices.email AND a.active=1)').bind(m[1]).run();
    return res.meta.changes ? json({ok:true}) : fail(404,'Gerät nicht verfügbar');
  }
  if ((m = path.match(/^\/api\/admin\/devices\/([0-9a-f-]{36})\/revoke$/)) && method === 'POST') {
    await revokeDevices(env,'id',m[1]);
    return json({ ok: true });
  }

  if (path === '/api/admin/entries/delete-all' && method === 'POST') {
    const body = await readJson(request, 10_000);
    if (body.confirmText !== 'ALLE EINTRÄGE LÖSCHEN') return fail(403, 'Bestätigungstext stimmt nicht');
    const rows = (await env.DB.prepare('SELECT id,sig_hash,sig_version FROM entries WHERE deleted = 0').all()).results;
    const now = Date.now(); const base = now * 1000;
    const stmts = rows.map((r, i) => env.DB.prepare('UPDATE entries SET deleted = 1, updated_at = ?, srv_ts = ?, device = NULL WHERE id = ?').bind(now + i, base + i, r.id));
    await runBatches(env, stmts);
    for (const r of rows) await removeSignature(env,r.id,r);
    return json({ ok: true, deleted: rows.length });
  }

  if (path === '/api/admin/entries' && method === 'GET') {
    const form = url.searchParams.get('form');
    const email = url.searchParams.get('email');
    const from = Number(url.searchParams.get('from')) || 0;
    const to = Number(url.searchParams.get('to')) || 9_999_999_999_999;
    const limit = Math.max(1, Math.min(Number(url.searchParams.get('limit')) || 300, 1000));
    const binds = [from, to];
    let sql = 'SELECT e.id, e.form, e.t, e.name, e.v, e.updated_at, e.deleted, e.has_sig, e.sig_hash FROM entries e WHERE e.deleted = 0 AND e.t >= ? AND e.t < ?';
    if (form && FORMS.includes(form)) { sql += ' AND e.form = ?'; binds.push(form); }
    if (email) { sql += ' AND e.device IN (SELECT id FROM devices WHERE email = ?)'; binds.push(email); }
    sql += ' ORDER BY e.t DESC, e.id LIMIT ?'; binds.push(limit+1);
    const rows = (await env.DB.prepare(sql).bind(...binds).all()).results;
    return json({ entries: rows.slice(0,limit).map(entryOut), hasMore:rows.length>limit });
  }

  if ((m = path.match(/^\/api\/admin\/entries\/([0-9a-f-]{36})$/i))) {
    const id = m[1].toLowerCase();
    const row = await env.DB.prepare('SELECT * FROM entries WHERE id = ?').bind(id).first();
    if (!row) return fail(404, 'Eintrag nicht gefunden');
    const base = Date.now() * 1000;
    const newUpdated = Math.max(Date.now(), row.updated_at + 1);
    if (method === 'DELETE') {
      await env.DB.prepare('UPDATE entries SET deleted = 1, updated_at = ?, srv_ts = ?, device = NULL WHERE id = ?')
        .bind(newUpdated, base, id).run();
      await removeSignature(env,id,row);
      return json({ ok: true });
    }
    if (method === 'PUT') {
      const body = await readJson(request, 200_000);
      const v = cleanStringMap(body.v, 400, 4000);
      const old = JSON.parse(row.v);
      v._origSigner = old._origSigner || row.name;
      v._editedAt = String(Date.now());
      await env.DB.prepare('UPDATE entries SET v = ?, name = ?, updated_at = ?, srv_ts = ?, device = NULL WHERE id = ?')
        .bind(JSON.stringify(v), String(body.name ?? row.name).slice(0, 200), newUpdated, base, id).run();
      return json({ ok: true });
    }
    return fail(405, 'Methode nicht erlaubt');
  }

  if (path === '/api/admin/items' && method === 'GET') {
    const list = url.searchParams.get('list');
    const withDeleted = url.searchParams.get('all') === '1';
    const useList = !!list && LISTS.includes(list);
    const sql = 'SELECT list_key, id, name, attrs, active, deleted, updated_at, srv_ts FROM items WHERE 1 = 1'
      + (withDeleted ? '' : ' AND deleted = 0') + (useList ? ' AND list_key = ?' : '') + ' ORDER BY rowid';
    const stmt = env.DB.prepare(sql);
    const rows = (await (useList ? stmt.bind(list) : stmt).all()).results;
    return json({ items: rows.map(itemOut) });
  }

  if ((m = path.match(/^\/api\/admin\/items\/([a-z]+)(?:\/([A-Za-z0-9_-]{1,40}))?$/))) {
    const list = m[1];
    if (!LISTS.includes(list)) return fail(404, 'Liste unbekannt');
    const base = Date.now() * 1000;
    if (method === 'POST' && !m[2]) {
      const body = await readJson(request, 50_000);
      const id = list.slice(0, 3) + randomHex(4);
      const it = sanitizeItem({ ...body, list, id, updatedAt: Date.now(), deleted: false });
      if (!it) return fail(400, 'Ungueltige Daten');
      await upsertItemStmt(env, it, base, null).run();
      return json({ ok: true, id });
    }
    if (m[2]) {
      const id = m[2];
      const row = await env.DB.prepare('SELECT updated_at FROM items WHERE list_key = ? AND id = ?').bind(list, id).first();
      if (!row) return fail(404, 'Eintrag nicht gefunden');
      const upd = Math.max(Date.now(), row.updated_at + 1);
      if (method === 'PUT') {
        const body = await readJson(request, 50_000);
        const it = sanitizeItem({ ...body, list, id, updatedAt: upd, deleted: false });
        if (!it) return fail(400, 'Ungueltige Daten');
        await upsertItemStmt(env, it, base, null).run();
        return json({ ok: true });
      }
      if (method === 'DELETE') {
        const cur = await env.DB.prepare('SELECT name, attrs FROM items WHERE list_key = ? AND id = ?').bind(list, id).first();
        const attrs = JSON.parse(cur.attrs);
        attrs.deleted = '1';
        const it = sanitizeItem({ list, id, name: cur.name, attrs, active: false, deleted: true, updatedAt: upd });
        await upsertItemStmt(env, it, base, null).run();
        return json({ ok: true });
      }
    }
    return fail(405, 'Methode nicht erlaubt');
  }

  if (path === '/api/admin/archive' && method === 'GET') {
    const rows = (await env.DB.prepare('SELECT name, size, uploaded_at FROM archive WHERE deleted = 0 ORDER BY name DESC').all()).results;
    return json({ files: rows });
  }
  if ((m = path.match(/^\/api\/admin\/archive\/([^/]+)$/))) {
    const name = decodeURIComponent(m[1]);
    if (!ARCHIVE_RE.test(name)) return fail(400, 'Dateiname ungueltig');
    if (method === 'GET') {
      const obj = await env.FILES.get(`archive/${name}`);
      if (!obj) return fail(404, 'Datei nicht gefunden');
      return new Response(obj.body, {
        headers: { 'content-type': 'application/pdf', 'content-disposition': `inline; filename="${name}"`, 'cache-control': 'private, no-store' },
      });
    }
    if (method === 'DELETE') {
      await env.FILES.delete(`archive/${name}`);
      await env.DB.prepare(
        `INSERT INTO archive (name, size, uploaded_at, deleted, deleted_at) VALUES (?, 0, ?, 1, ?)
         ON CONFLICT(name) DO UPDATE SET deleted = 1, deleted_at = excluded.deleted_at`,
      ).bind(name, Date.now(), Date.now()).run();
      return json({ ok: true });
    }
  }

  return fail(404, 'Nicht gefunden');
}

// ---------- Einstieg ----------

async function handleApi(request, env, url) {
  const path = url.pathname;
  const method = request.method;
  let m;

  if (path === '/api/health') return json({ ok: true });
  if (path === '/api/login' && method === 'POST') return login(request, env);
  if (path === '/api/logout' && method === 'POST') return logout(request,env);
  if (path === '/api/activate' && method === 'POST') return activateDevice(request, env);

  if(path==='/api/templates' && method==='GET')return deviceTemplates(request,env,false);
  if(path==='/api/templates/confirm' && method==='POST')return deviceTemplates(request,env,true);
  if (path === '/api/activation' && method === 'GET') {
    const dev=await authDevice(request,env,true);
    if(!dev) return fail(401,'Gerät nicht gekoppelt');
    return json({deviceId:dev.id,pendingApproval:!dev.approved,permissions:dev.permissions});
  }
  if (path.startsWith('/api/homedrop/')) {
    const dev = await authDevice(request, env,true);
    if (!dev) return fail(401, 'Geraet nicht gekoppelt');
    if(!dev.approved) return json({error:'Gerät wartet auf Freigabe',reason:'pending_approval'},403);
    return mobileHomeDrop(request, env, dev, path, method);
  }

  if (path === '/api/sync' && method === 'POST') {
    const dev = await authDevice(request, env,true);
    if (!dev) return fail(401, 'Geraet nicht gekoppelt');
    if(!dev.approved) return json({error:'Gerät wartet auf Freigabe',reason:'pending_approval'},403);
    return sync(request, env, dev);
  }

  if ((m = path.match(/^\/api\/sig\/([0-9a-f-]{36})$/i))) {
    const id = m[1].toLowerCase();
    if (method === 'PUT') {
      const dev = await authDevice(request, env);
      if (!dev) return fail(401, 'Geraet nicht gekoppelt');
      if (dev.permissions.testMode || dev.testModeQuarantine) return fail(403, 'Testmodus: Dateien werden nicht ins zentrale System hochgeladen');
      if (!dev.permissions.canFill && !dev.permissions.canEdit) return fail(403, 'Keine Berechtigung zum Schreiben');
      return putSignature(request, env, id, dev);
    }
    if (method === 'GET') {
      const dev = await authDevice(request, env);
      const ok = dev || (await hasSession(request, env));
      if (!ok) return fail(401, 'Nicht angemeldet');
      if (dev && (dev.permissions.testMode || dev.testModeQuarantine)) return fail(403, 'Testmodus: zentrale Dateien sind isoliert');
      if (dev && !dev.permissions.canExport) return fail(403, 'Keine Leseberechtigung');
      if (!(await signatureRecord(env,id,dev))) return fail(404, "Eintrag nicht gefunden");
      return getSignature(env, id);
    }
  }

  if ((m = path.match(/^\/api\/archive\/([^/]+)$/)) && method === 'POST') {
    const dev = await authDevice(request, env);
    if (!dev) return fail(401, 'Geraet nicht gekoppelt');
    if (dev.permissions.testMode || dev.testModeQuarantine) return fail(403, 'Testmodus: PDF-Archiv-Upload ist deaktiviert');
    if (!dev.permissions.canExport) return fail(403, 'Keine Berechtigung zum Exportieren');
    return uploadArchive(request, env, decodeURIComponent(m[1]));
  }

  if (path.startsWith('/api/admin/')) return adminRoutes(request, env, url, path, method);

  return fail(404, 'Nicht gefunden');
}

export default {
  async scheduled(controller, env) { await cleanHomeDropLogs(env); await env.DB.prepare('DELETE FROM admin_sessions WHERE expires_at<=?').bind(Date.now()).run(); await env.DB.prepare('DELETE FROM throttle WHERE ts<?').bind(Date.now()-86400000).run(); },
  async fetch(request, env) {
    const url = new URL(request.url);
    if (!url.pathname.startsWith('/api/')) return env.ASSETS.fetch(request);
    if(url.protocol!=='https:') return fail(403,'HTTPS erforderlich');
    try {
      return await handleApi(request, env, url);
    } catch (e) {
      if (e instanceof HttpError) return fail(e.status, e.message);
      console.error(e);
      return fail(500, 'Serverfehler');
    }
  },
};
