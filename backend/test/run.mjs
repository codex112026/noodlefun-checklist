// Lokaler Test des Workers mit SQLite (D1-Ersatz) und einem Speicher-R2.
import { DatabaseSync } from 'node:sqlite';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import worker from '../src/index.js';

function makeD1() {
  const db = new DatabaseSync(':memory:');
  db.exec(readFileSync(new URL('../migrations/0001_init.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0002_email_activation.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0003_email_permissions.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0004_email_form_settings_permission.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0005_email_test_mode.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0006_device_test_quarantine.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0007_homedrop.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0008_device_security.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0009_signature_owner.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0010_homedrop_security_events.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0011_signature_version.sql', import.meta.url), 'utf8'));
  db.exec(readFileSync(new URL('../migrations/0012_scan_templates.sql', import.meta.url), 'utf8'));
  db.exec("UPDATE authorized_emails SET can_manage_forms = 1 WHERE email = 'Shuhui@example.com'");
  const wrap = (sql) => {
    const stmt = db.prepare(sql);
    const mk = (args) => ({
      bind: (...a) => mk(a.map((x) => (x === undefined ? null : x))),
      first: async () => stmt.get(...args) ?? null,
      all: async () => ({ results: stmt.all(...args) }),
      run: async () => ({ meta: { changes: stmt.run(...args).changes } }),
      _run: () => stmt.run(...args),
    });
    return mk([]);
  };
  return {
    prepare: wrap,
    async batch(list) {
      db.exec('BEGIN');
      try {
        const results=list.map(s=>({meta:{changes:s._run().changes}}));
        db.exec('COMMIT');
        return results;
      } catch (e) {
        db.exec('ROLLBACK');
        throw e;
      }
      return [];
    },
  };
}

function makeR2() {
  const m = new Map();
  return {
    m,
    async put(k, body, options) { if(options?.onlyIf?.etagDoesNotMatch==="*" && m.has(k))return null; m.set(k, body instanceof ArrayBuffer ? body : await new Response(body).arrayBuffer()); return {key:k}; },
    async get(k) { return m.has(k) ? { body: new Response(m.get(k)).body } : null; },
    async delete(k) { m.delete(k); },
  };
}

const env = {
  DB: makeD1(),
  FILES: makeR2(),
  ASSETS: { fetch: async () => new Response('static') },
  ADMIN_PASSWORD: 'geheim-123',
  SESSION_SECRET: 'x'.repeat(40),
};

const call = (method, path, { body, headers = {}, raw } = {}) =>
  worker.fetch(new Request('https://t.example' + path, {
    method,
    headers: { ...(body && !raw ? { 'content-type': 'application/json' } : {}), ...headers },
    body: raw ?? (body ? JSON.stringify(body) : undefined),
  }), env);
const j = async (r) => r.json();

let cookie = '';
const admin = (method, path, body) => call(method, path, { body, headers: { cookie, 'x-requested-with': 'nf' } });
const dev = (token, method, path, body, raw) =>
  call(method, path, { body, raw, headers: { authorization: 'Bearer ' + token } });

async function approve(a) {
  assert.equal(a.pendingApproval,true);
  assert.equal((await dev(a.token,'POST','/api/sync',{})).status,403);
  assert.equal((await j(await dev(a.token,'GET','/api/activation'))).pendingApproval,true);
  assert.equal((await call('POST','/api/admin/devices/'+a.deviceId+'/approve')).status,401);
  assert.equal((await admin('POST','/api/admin/devices/'+a.deviceId+'/approve')).status,200);
  const state=await j(await dev(a.token,'GET','/api/activation'));
  assert.equal(state.pendingApproval,false);
  return {...a,permissions:state.permissions};
}
let passed = 0;
const ok = (name, fn) => fn().then(() => { passed++; console.log('  ✓', name); });

await ok('static fallback', async () => {
  const r = await call('GET', '/index.html');
  assert.equal(await r.text(), 'static');
});

await ok('login: falsches Passwort -> 401, richtiges -> Cookie', async () => {
  let r = await call('POST', '/api/login', { body: { password: 'nope' } });
  assert.equal(r.status, 401);
  r = await call('POST', '/api/login', { body: { password: 'geheim-123' } });
  assert.equal(r.status, 200);
  cookie = r.headers.get('set-cookie').split(';')[0];
  assert.match(cookie, /^nf_session=[0-9a-f]{64}$/);
});

await ok('admin ohne Cookie -> 401; mit Cookie ok; ohne x-requested-with POST -> 403', async () => {
  assert.equal((await call('GET', '/api/admin/me')).status, 401);
  assert.equal((await admin('GET', '/api/admin/me')).status, 200);
  const r = await call('POST', '/api/admin/emails', { headers: { cookie } });
  assert.equal(r.status, 403);
  assert.equal((await call('POST', '/api/pair', { body: { code: 'ABCDEFGH' } })).status, 404);
});

await ok('login-Sperre nach 10 Fehlversuchen', async () => {
  for (let i = 0; i < 10; i++) await call('POST', '/api/login', { body: { password: 'x' + i } });
  const r = await call('POST', '/api/login', { body: { password: 'geheim-123' } });
  assert.equal(r.status, 429);
  await env.DB.prepare('DELETE FROM throttle').run();
});

let tokA, tokB, tokC, idA, idB;
await ok('E-Mail-Aktivierung: exakt, case-sensitiv, trimmt äußere Leerzeichen', async () => {
  assert.equal((await admin('POST', '/api/admin/emails', { email: 'Shuhui@example.com' })).status, 200);
  await env.DB.prepare('UPDATE authorized_emails SET can_manage_forms = 1 WHERE email = ?').bind('Shuhui@example.com').run();
  assert.equal((await admin('POST', '/api/admin/emails', { email: 'Shuhui@example.com' })).status, 409);
  assert.equal((await call('POST', '/api/activate', { body: { email: 'shuhui@example.com', name: 'Falsches Case' } })).status, 403);
  const aRes = await call('POST', '/api/activate', { body: { email: ' Shuhui@example.com ', name: 'Tablet' } });
  assert.equal(aRes.status, 200);
  const a = await approve(await j(aRes));
  tokA = a.token; idA = a.deviceId;
  assert.match(tokA, /^[0-9a-f]{64}$/);
  const b = await approve(await j(await call('POST', '/api/activate', { body: { email: 'Shuhui@example.com', name: 'Handy' } })));
  tokB = b.token; idB = b.deviceId;
  assert.equal((await admin('POST', '/api/admin/emails', { email: 'employee@example.com' })).status, 200);
  const c = await approve(await j(await call('POST', '/api/activate', { body: { email: 'employee@example.com', name: 'Mitarbeiter' } })));
  tokC = c.token;
});

await ok('Testmodus blockiert zentrale Daten und verlangt exakte E-Mail zum Beenden', async () => {
  const email = 'testmode@example.com';
  assert.equal((await admin('POST', '/api/admin/emails', { email })).status, 200);
  let r = await admin('POST', `/api/admin/emails/${encodeURIComponent(email)}/permissions`, {
    canView: true, canFill: true, canEdit: true, canManageForms: true,
    visibleForms: ['kuehl', 'reinigung'], testMode: true,
  });
  assert.equal(r.status, 200);
  const activated = await approve(await j(await call('POST', '/api/activate', { body: { email, name: 'Testgeraet' } })));
  assert.equal(activated.permissions.testMode, true);
  const token = activated.token;
  const config = await j(await admin('POST', '/api/admin/items/drinks', { name: 'Testmodus central config', attrs: {}, active: true }));
  const before = await env.DB.prepare('SELECT COUNT(*) AS n FROM entries WHERE deleted = 0').first();
  const pushed = await dev(token, 'POST', '/api/sync', { since: 0, entries: [{ id: '33333333-3333-4333-8333-333333333333', form: 'kuehl', t: 1700000000000, name: 'Test', v: {}, updatedAt: 999, deleted: false }], items: [{ list: 'cleaning', id: 'testitem', name: 'Test', attrs: {}, updatedAt: 999 }] });
  assert.equal(pushed.status, 200);
  const payload = await j(pushed);
  assert.equal(payload.testMode, true);
  assert.equal(payload.entries.length, 0);
  assert.ok(payload.items.some(it => it.name === 'Testmodus central config'));
  assert.ok(!payload.items.some(it => it.id === 'testitem'));
  assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM items WHERE id = ?').bind('testitem').first()).n, 0);
  const changed = await j(await admin('POST', '/api/admin/items/drinks', { name: 'Updated central config', attrs: {}, active: true }));
  const refresh = await j(await dev(token, 'POST', '/api/sync', { since: Number.MAX_SAFE_INTEGER }));
  assert.ok(refresh.items.some(it => it.name === 'Updated central config'));
  assert.equal(refresh.entries.length, 0);
  await env.DB.prepare("DELETE FROM items WHERE name IN (?, ?)").bind("Testmodus central config", "Updated central config").run();

  const sigId = '55555555-5555-4555-8555-555555555555';
  assert.equal((await dev(token, 'PUT', '/api/sig/' + sigId, null, new Uint8Array(120).fill(1).buffer)).status, 403);
  assert.equal((await dev(token, 'POST', '/api/archive/2026-12_test_report.pdf', null, new TextEncoder().encode('%PDF-test').buffer)).status, 403);
  const after = await env.DB.prepare('SELECT COUNT(*) AS n FROM entries WHERE deleted = 0').first();
  assert.equal(after.n, before.n, 'Testdaten duerfen nicht in die zentrale DB gelangen');
  r = await admin('POST', `/api/admin/emails/${encodeURIComponent(email)}/permissions`, {
    canView: true, canFill: true, canEdit: true, canManageForms: true,
    visibleForms: ['kuehl', 'reinigung'], testMode: false, confirmEmail: 'Testmode@example.com',
  });
  assert.equal(r.status, 403);
  r = await admin('POST', `/api/admin/emails/${encodeURIComponent(email)}/permissions`, {
    canView: true, canFill: true, canEdit: true, canManageForms: true,
    visibleForms: ['kuehl', 'reinigung'], testMode: false, confirmEmail: email,
  });
  assert.equal(r.status, 200);
  const quarantined = await j(await dev(token, 'POST', '/api/sync', { since: 0, entries: [{ id: '44444444-4444-4444-8444-444444444444', form: 'kuehl', t: 1700000000000, name: 'Test', v: {}, updatedAt: 1000, deleted: false }] }));
  assert.equal(quarantined.testDataQuarantined, true);
  const afterExit = await env.DB.prepare('SELECT COUNT(*) AS n FROM entries WHERE id = ?').bind('44444444-4444-4444-8444-444444444444').first();
  assert.equal(afterExit.n, 0, 'Nach Testmodus-Ende wird jeder normale Sync quarantiniert');
  const stillQuarantined = await j(await dev(token, 'POST', '/api/sync', { since: 0, entries: [{ id: '66666666-6666-4666-8666-666666666666', form: 'kuehl', t: 1700000000000, name: 'Batch 2', v: {}, updatedAt: 1001, deleted: false }] }));
  assert.equal(stillQuarantined.testDataQuarantined, true, 'Quarantaene bleibt ueber weitere Batches hinweg aktiv');
  const payloadAck = await j(await dev(token, 'POST', '/api/sync', { since: 0, completeTestQuarantine: true, entries: [{ id: '77777777-7777-4777-8777-777777777777', form: 'kuehl', t: 1700000000000, name: 'Unzulaessig', v: {}, updatedAt: 1002, deleted: false }] }));
  assert.equal(payloadAck.testDataQuarantined, true, 'Ack mit Payload darf Quarantaene nicht aufheben');
  const released = await j(await dev(token, 'POST', '/api/sync', { since: 0, completeTestQuarantine: true }));
  assert.equal(released.testQuarantineReleased, true, 'Leeres explizites Ack gibt das Geraet frei');
  const afterAck = await env.DB.prepare('SELECT COUNT(*) AS n FROM entries WHERE id IN (?, ?, ?)').bind('66666666-6666-4666-8666-666666666666', '77777777-7777-4777-8777-777777777777', '44444444-4444-4444-8444-444444444444').first();
  assert.equal(afterAck.n, 0, 'Kein Testdatensatz gelangt waehrend der Quarantaene in die zentrale DB');
});

await ok('sync ohne Token -> 401', async () => {
  assert.equal((await call('POST', '/api/sync', { body: {} })).status, 401);
  assert.equal((await dev('0'.repeat(64), 'POST', '/api/sync', {})).status, 401);
});

const E1 = '11111111-1111-4111-8111-111111111111';
const E2 = '22222222-2222-4222-8222-222222222222';
const entry = (id, over = {}) => ({ id, form: 'kuehl', t: 1_700_000_000_000, name: 'Anna', v: { 't.k1': '3' }, updatedAt: 1000, deleted: false, ...over });

let cursorB = 0;
await ok('邮箱不同的设备仍共享全店记录和列表', async () => {
  let r = await dev(tokA, 'POST', '/api/sync', {
    since: 0,
    entries: [entry(E1), entry(E2, { form: 'reinigung', v: { 'c.r1': '1' } }), { id: 'bad', form: 'x' }],
    items: [
      { list: 'cleaning', id: 'r1', name: 'Arbeitsflächen', attrs: { freq: 'täglich' }, active: true, deleted: false, updatedAt: 5 },
      { list: 'nope', id: 'z', name: 'x', updatedAt: 1 },
    ],
  });
  let a = await j(r);
  assert.equal(a.entries.length, 0, 'eigene Daten kommen nicht zurueck');
  r = await dev(tokC, 'POST', '/api/sync', { since: 0 });
  const b = await j(r);
  assert.equal(b.workspaceId, 'noodlefun');
  assert.equal(b.entries.length, 2);
  assert.equal(b.items.length, 1);
  assert.equal(b.items[0].attrs.freq, 'täglich');
  assert.equal(b.more, false);
  cursorB = b.cursor;
});

await ok('N1/N6 identical retries and stale list/entry receipts', async()=>{
  const item={list:'cleaning',id:'r1',name:'Arbeitsflächen',attrs:{freq:'täglich'},active:true,deleted:false,updatedAt:5};
  for(let n=0;n<2;n++){
    const r=await j(await dev(tokC,'POST','/api/sync',{entries:[entry(E1)],items:[item]}));
    assert.deepEqual(r.rejectedEntries,[]);
    assert.deepEqual(r.rejectedItems,[]);
  }
  const r=await j(await dev(tokA,'POST','/api/sync',{entries:[entry(E1,{updatedAt:1})],items:[{...item,name:'old',updatedAt:2}]}));
  assert.equal(r.rejectedEntries[0].server.updatedAt,1000);
  assert.equal(r.rejectedItems[0].server.name,item.name);
});

await ok('LWW: aelteres updatedAt wird ignoriert, neueres gewinnt', async () => {
  await dev(tokA, 'POST', '/api/sync', { since: 0, entries: [entry(E1, { updatedAt: 500, name: 'Alt' })] });
  await dev(tokA, 'POST', '/api/sync', { since: 0, entries: [entry(E1, { updatedAt: 2000, name: 'Neu', v: { 't.k1': '4', note: 'x' } })] });
  const b = await j(await dev(tokB, 'POST', '/api/sync', { since: cursorB - 10_000_000 }));
  const e = b.entries.find((x) => x.id === E1);
  assert.equal(e.name, 'Neu');
  assert.equal(e.v.note, 'x');
});

await ok('Loeschen (Tombstone) wird verteilt', async () => {
  await dev(tokB, 'POST', '/api/sync', { since: 0, entries: [entry(E2, { form: 'reinigung', updatedAt: 3000, deleted: true })] });
  const a = await j(await dev(tokA, 'POST', '/api/sync', { since: 0 }));
  const e = a.entries.find((x) => x.id === E2);
  assert.equal(e.deleted, true);
});

await ok('Unterschrift hochladen/abrufen (Geraet und Admin)', async () => {
  const png = new Uint8Array(120).fill(7);
  let r = await dev(tokA, 'PUT', '/api/sig/' + E1, null, png.buffer);
  assert.equal(r.status, 200);
  r = await dev(tokB, 'GET', '/api/sig/' + E1);
  assert.equal(r.status, 200);
  assert.equal((await r.arrayBuffer()).byteLength, 120);
  r = await call('GET', '/api/sig/' + E1, { headers: { cookie } });
  assert.equal(r.status, 200);
  assert.equal((await call('GET', '/api/sig/' + E1)).status, 401);
  const list = await j(await admin('GET', '/api/admin/entries?form=kuehl'));
  assert.equal(list.entries[0].hasSig, true);
});

await ok('N2/N5 versioned retry and stale signature protection',async()=>{
  const id=crypto.randomUUID();
  await dev(tokA,'POST','/api/sync',{entries:[entry(id)]});
  const put=async(version,n)=>{
    const raw=new Uint8Array(120).fill(n);
    const hash=Buffer.from(await crypto.subtle.digest('SHA-256',raw)).toString('hex');
    return (await call('PUT','/api/sig/'+id,{raw,headers:{authorization:'Bearer '+tokA,'X-Entry-Version':String(version),'X-Signature-SHA256':hash}})).status;
  };
  assert.equal(await put(1000,1),200);
  assert.equal(await put(1000,1),200);
  assert.equal(await put(1000,2),409);
  const remote=async()=> (await j(await dev(tokB,'POST','/api/sync',{since:0}))).entries.find(e=>e.id===id);
  const first=(await remote()).sigHash;
  assert.match(first,/^[0-9a-f]{64}$/);
  // Simulate an existing R3 hash-only key.
  const key=`sig/${id}/1000-${first}.png`;
  const legacy=`sig/${id}/${first}.png`;
  env.FILES.m.set(legacy,env.FILES.m.get(key));
  env.FILES.m.delete(key);
  assert.equal((await dev(tokB,'GET','/api/sig/'+id)).status,200);
  await dev(tokA,'POST','/api/sync',{entries:[entry(id,{updatedAt:2000})]});
  const interim=await remote();
  assert.equal(interim.updatedAt,2000);
  assert.equal(interim.sigHash,first);
  assert.equal(await put(2000,3),200);
  const after=await remote();
  assert.equal(after.updatedAt,interim.updatedAt);
  assert.notEqual(after.sigHash,first);
  assert.equal(env.FILES.m.has(legacy),false);
  assert.equal(await put(1000,1),409);
  assert.equal(new Uint8Array(await (await dev(tokA,'GET','/api/sig/'+id)).arrayBuffer())[0],3);
  assert.equal((await admin("DELETE","/api/admin/entries/"+id)).status,200);
  assert.equal([...env.FILES.m.keys()].some(k=>k.startsWith('sig/'+id+'/')),false);
});

await ok('Admin: Eintrag bearbeiten und loeschen -> Handy bekommt Aenderung', async () => {
  const before = await j(await dev(tokA, 'POST', '/api/sync', { since: 0 }));
  let r = await admin('PUT', '/api/admin/entries/' + E1, { v: { 't.k1': '2,5' }, name: 'Anna' });
  assert.equal(r.status, 200);
  const a = await j(await dev(tokA, 'POST', '/api/sync', { since: before.cursor - 10_000_000 }));
  const e = a.entries.find((x) => x.id === E1);
  assert.equal(e.v['t.k1'], '2,5');
  assert.equal(e.v._origSigner, 'Neu');
  assert.ok(Number(e.v._editedAt) > 0);
  r = await admin('DELETE', '/api/admin/entries/' + E1);
  assert.equal(r.status, 200);
  const a2 = await j(await dev(tokA, 'POST', '/api/sync', { since: 0 }));
  assert.equal(a2.entries.find((x) => x.id === E1).deleted, true);
  assert.equal((await j(await admin('GET', '/api/admin/entries'))).entries.length, 0);
});

await ok('Admin: Listen anlegen, aendern, loeschen -> Handy', async () => {
  let r = await admin('POST', '/api/admin/items/drinks', { name: 'Cola Zero 0.33 L', attrs: {}, active: true });
  assert.equal(r.status, 200);
  const { id } = await j(r);
  r = await admin('PUT', `/api/admin/items/drinks/${id}`, { name: 'Cola Zero 0.5 L', attrs: {}, active: true });
  assert.equal(r.status, 200);
  let a = await j(await dev(tokA, 'POST', '/api/sync', { since: 0 }));
  assert.equal(a.items.find((x) => x.id === id).name, 'Cola Zero 0.5 L');
  r = await admin('DELETE', `/api/admin/items/drinks/${id}`);
  assert.equal(r.status, 200);
  a = await j(await dev(tokA, 'POST', '/api/sync', { since: 0 }));
  const it = a.items.find((x) => x.id === id);
  assert.equal(it.deleted, true);
  assert.equal(it.attrs.deleted, '1');
  const list = await j(await admin('GET', '/api/admin/items?list=drinks'));
  assert.equal(list.items.find((x) => x.id === id), undefined);
});

await ok('Archiv: hochladen, Admin sieht/loescht, Geraet bekommt 410 + Loeschliste', async () => {
  const pdf = new TextEncoder().encode('%PDF-1.4\n' + 'x'.repeat(400)).buffer;
  const name = '2026-11_kuehl.pdf';
  let r = await dev(tokA, 'POST', '/api/archive/' + name, null, pdf);
  assert.equal(r.status, 200);
  r = await dev(tokA, 'POST', '/api/archive/' + name, null, pdf);
  assert.equal((await j(r)).existing, true);
  assert.equal((await dev(tokA, 'POST', '/api/archive/..%2Fevil.pdf', null, pdf)).status, 400);
  assert.equal((await dev(tokA, 'POST', '/api/archive/2026-11_x.pdf', null, new Uint8Array(300).buffer)).status, 400);
  let list = await j(await admin('GET', '/api/admin/archive'));
  assert.equal(list.files.length, 1);
  r = await admin('GET', '/api/admin/archive/' + name);
  assert.equal(r.headers.get('content-type'), 'application/pdf');
  r = await admin('DELETE', '/api/admin/archive/' + name);
  assert.equal(r.status, 200);
  assert.equal((await dev(tokA, 'POST', '/api/archive/' + name, null, pdf)).status, 410);
  const s = await j(await dev(tokA, 'POST', '/api/sync', { since: 0 }));
  assert.deepEqual(s.deletedArchive, [name]);
  list = await j(await admin('GET', '/api/admin/archive'));
  assert.equal(list.files.length, 0);
});

await ok('Geraet sperren -> 401', async () => {
  assert.equal((await dev(tokB, 'POST', '/api/sync', { since: 0 })).status, 200);
  assert.equal((await admin('POST', `/api/admin/devices/${idB}/revoke`)).status, 200);
  assert.equal((await dev(tokB, 'POST', '/api/sync', { since: 0 })).status, 401);
  const d = await j(await admin('GET', '/api/admin/devices'));
  assert.equal(d.devices.length, 4);
});

await ok('E-Mail deaktivieren sperrt alle zugehörigen Geräte sofort', async () => {
  assert.equal((await admin('POST', '/api/admin/emails/Shuhui%40example.com/status', { active: false })).status, 200);
  assert.equal((await dev(tokA, 'POST', '/api/sync', { since: 0 })).status, 401);
  assert.equal((await call('POST', '/api/activate', { body: { email: 'Shuhui@example.com', name: 'New' } })).status, 403);
  const emails = await j(await admin('GET', '/api/admin/emails'));
  assert.equal(emails.emails.find((x) => x.email === 'Shuhui@example.com').active, 0);
});

await ok('Paginierung: mehr als 500 Zeilen', async () => {
  await admin('POST', '/api/admin/emails/Shuhui%40example.com/status', { active: true });
  const fresh = await approve(await j(await call('POST', '/api/activate', { body: { email: 'Shuhui@example.com', name: 'fresh' } })));
  tokA = fresh.token;
  const many = [];
  for (let i = 0; i < 500; i++) many.push(entry(`aaaaaaaa-0000-4000-8000-${String(i).padStart(12, '0')}`, { updatedAt: 10 + i }));
  const p = await approve(await j(await call('POST', '/api/activate', { body: { email: 'Shuhui@example.com', name: 'C' } })));
  await dev(p.token, 'POST', '/api/sync', { since: 0, entries: many });
  const many2 = [];
  for (let i = 500; i < 700; i++) many2.push(entry(`aaaaaaaa-0000-4000-8000-${String(i).padStart(12, '0')}`, { updatedAt: 10 + i }));
  await dev(p.token, 'POST', '/api/sync', { since: 0, entries: many2 });
  let since = 0, got = new Set(), rounds = 0, more = true;
  while (more && rounds++ < 10) {
    const r = await j(await dev(tokA, 'POST', '/api/sync', { since }));
    r.entries.forEach((e) => got.add(e.id));
    more = r.more;
    since = r.cursor;
  }
  for (let i = 0; i < 700; i++) assert.ok(got.has(`aaaaaaaa-0000-4000-8000-${String(i).padStart(12, '0')}`), 'fehlt ' + i);
});

await ok('Admin kann alle zentralen Eintraege nur mit exaktem Bestaetigungstext loeschen', async () => {
  let r = await admin('POST', '/api/admin/entries/delete-all', { confirmText: 'DELETE ALL' });
  assert.equal(r.status, 403);
  r = await admin('POST', '/api/admin/entries/delete-all', { confirmText: 'ALLE EINTRÄGE LÖSCHEN' });
  assert.equal(r.status, 200);
  const active = await env.DB.prepare('SELECT COUNT(*) AS n FROM entries WHERE deleted = 0').first();
  assert.equal(active.n, 0);
});

await ok('HomeDrop: approved devices share encrypted config; new/revoked/test device denied', async () => {
  const email='homedrop-test@example.com';
  await admin('POST','/api/admin/emails',{email});
  await admin('POST','/api/admin/emails/'+email+'/permissions',{canView:true,canFill:true,visibleForms:['wareneingang']});
  const A=await approve(await j(await call('POST','/api/activate',{body:{email,name:'HD A'}})));
  const B=await approve(await j(await call('POST','/api/activate',{body:{email,name:'HD B'}})));
  const config={baseUrl:'https://homedrop.example.com',applicationId:'checklist',token:'hd_'+'a'.repeat(64),naming:{date:'yy-MM-dd',separator:'_',order:'date-supplier-type'},keepDays:0};
  assert.equal((await admin('PUT','/api/admin/homedrop/config',{...config,token:''})).status,400);
  for(const token of ['hd_'+'a'.repeat(63),'hd_'+'a'.repeat(65),'HD_'+'a'.repeat(64),'hd_'+'g'.repeat(64)]) {
    assert.equal((await admin('PUT','/api/admin/homedrop/config',{...config,token})).status,400);
  }
  assert.equal((await admin('PUT','/api/admin/homedrop/config',config)).status,200);
  assert.equal((await admin('PUT','/api/admin/homedrop/config',{...config,token:''})).status,200);
  const adminConfig=await j(await admin('GET','/api/admin/homedrop/config'));
  assert.equal(adminConfig.token,undefined);
  assert.equal(adminConfig.tokenConfigured,true);
  const realFetch=globalThis.fetch;
  try {
    globalThis.fetch=async (url, opts)=>{
      assert.equal(url,config.baseUrl+'/api/v1/apps/checklist/health');
      assert.equal(opts.headers.authorization,'Bearer '+config.token);
      assert.equal(opts.redirect,'manual');
      return new Response(JSON.stringify({applicationId:'checklist',available:true}),{status:200});
    };
    assert.equal((await admin('POST','/api/admin/homedrop/test')).status,200);
    globalThis.fetch=async()=>new Response(JSON.stringify({applicationId:'wrong',available:true}),{status:200});
    assert.equal((await admin('POST','/api/admin/homedrop/test')).status,502);
  } finally { globalThis.fetch=realFetch; }

  const dbConfig=await env.DB.prepare('SELECT * FROM homedrop_config').first();
  assert.ok(!JSON.stringify(dbConfig).includes(config.token));
  assert.equal((await dev(A.token,'GET','/api/homedrop/config')).status,403);
  assert.equal((await admin('PUT','/api/admin/homedrop/devices/'+A.deviceId,{allowed:true})).status,200);
  assert.equal((await admin('PUT','/api/admin/homedrop/devices/'+B.deviceId,{allowed:true})).status,200);
  for(const d of [A,B]) assert.equal((await j(await dev(d.token,'GET','/api/homedrop/config'))).token,config.token);
  const imposter=await j(await call('POST','/api/activate',{body:{email,name:'HD A'}}));
  assert.equal((await dev(imposter.token,'GET','/api/homedrop/config')).status,403);
  assert.equal((await dev(imposter.token,'POST','/api/sync',{})).status,403);
  assert.equal((await admin('PUT','/api/admin/homedrop/devices/'+imposter.deviceId,{allowed:true})).status,404);
  assert.equal((await admin('PUT','/api/admin/homedrop/config',{...config,baseUrl:'https://changed.example.com',token:''})).status,400);
  assert.equal((await admin('PUT','/api/admin/homedrop/config',{...config,baseUrl:'http://homedrop.example.com'})).status,400);
  const legacy={...config,token:'c'.repeat(64)};
  assert.equal((await admin('PUT','/api/admin/homedrop/config',legacy)).status,200);
  assert.equal((await j(await dev(B.token,'GET','/api/homedrop/config'))).token,legacy.token);
  const renewed={...config,token:'hd_'+'b'.repeat(64)};
  assert.equal((await admin('PUT','/api/admin/homedrop/config',renewed)).status,200);
  assert.equal((await j(await dev(B.token,'GET','/api/homedrop/config'))).token,renewed.token);
  const log={id:crypto.randomUUID(),name:'26-12-30_METRO_LS-123.pdf',time:Date.now(),result:'uploaded',reason:''};
  for(let i=0;i<2;i++)assert.equal((await dev(A.token,'POST','/api/homedrop/logs',{logs:[log]})).status,200);
  assert.equal((await j(await admin('GET','/api/admin/homedrop/logs'))).logs.length,1);
  assert.equal((await dev(A.token,'POST','/api/homedrop/logs',{logs:[{...log,id:crypto.randomUUID(),reason:renewed.token}]})).status,400);
  const old=Date.now()-31*86400000;
  await env.DB.prepare('INSERT INTO homedrop_upload_logs(device,id,name,time,result,reason,received_at) VALUES(?,?,?,?,?,?,?)').bind(A.deviceId,crypto.randomUUID(),log.name,old,'failed','network',old).run();
  await worker.scheduled({},env);
  assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM homedrop_upload_logs').first()).n,1);
  await admin('POST','/api/admin/devices/'+A.deviceId+'/revoke');
  assert.equal((await dev(A.token,'GET','/api/homedrop/config')).status,401);
  assert.equal((await j(await admin('GET','/api/admin/homedrop/config'))).rotationRequired,true);
  assert.equal((await dev(B.token,'GET','/api/homedrop/config')).status,403);
  assert.equal((await admin('PUT','/api/admin/homedrop/config',renewed)).status,409);
  const rotated={...config,token:'hd_'+'d'.repeat(64)};
  try {
    globalThis.fetch=async()=>new Response(JSON.stringify({applicationId:'checklist',available:true}),{status:200});
    assert.equal((await admin('PUT','/api/admin/homedrop/config',rotated)).status,409);
    globalThis.fetch=async(url,opts)=>new Response(JSON.stringify({applicationId:'checklist',available:true}),{status:opts.headers.authorization==='Bearer '+rotated.token?200:401});
    assert.equal((await admin('PUT','/api/admin/homedrop/config',rotated)).status,200);
  } finally {globalThis.fetch=realFetch}
  assert.equal((await j(await dev(B.token,'GET','/api/homedrop/config'))).token,rotated.token);
  await admin('POST','/api/admin/emails/'+email+'/permissions',{canView:true,canFill:true,visibleForms:['wareneingang'],testMode:true});
  assert.equal((await dev(B.token,'GET','/api/homedrop/config')).status,403);
});

await ok('atomic activation limits and HTTPS-only API', async()=>{
  const results=await Promise.all(Array.from({length:25},(_,i)=>call('POST','/api/activate',{headers:{'cf-connecting-ip':'198.51.100.1'},body:{email:'homedrop-test@example.com',name:'pending'+i}})));
  assert.equal(results.filter(r=>r.status===200).length,20);
  assert.equal(results.filter(r=>r.status===429).length,5);
  assert.equal((await worker.fetch(new Request('http://t.example/api/activate',{method:'POST'}),env)).status,403);
});
await ok('Object permissions, immutable form and rejected IDs',async()=>{
  const email='sig-review@example.com';
  await admin('POST','/api/admin/emails',{email});
  await admin('POST','/api/admin/emails/'+email+'/permissions',{canView:true,canFill:true,canEdit:false,visibleForms:['kuehl']});
  const a=await approve(await j(await call('POST','/api/activate',{body:{email,name:'Signature A'}})));
  const b=await approve(await j(await call('POST','/api/activate',{body:{email,name:'Signature B'}})));
  const id='12345678-1234-4234-8234-123456789012';
  const png=new Uint8Array(120).fill(7).buffer;
  assert.equal((await dev(a.token,'PUT','/api/sig/'+id,null,png)).status,404);
  const rec=await j(await dev(a.token,'POST','/api/sync',{entries:[entry(id),entry('12345678-1234-4234-8234-123456789013',{form:'reinigung'})]}));
  assert.equal(rec.rejectedEntries.length,1);
  assert.equal((await dev(b.token,'PUT','/api/sig/'+id,null,png)).status,403);
  assert.equal((await dev(a.token,'PUT','/api/sig/'+id,null,png)).status,200);
  assert.equal((await dev(a.token,'PUT','/api/sig/'+id,null,png)).status,403);
  const denied=await j(await dev(b.token,'POST','/api/sync',{entries:[entry(id,{updatedAt:99999}),entry(id,{form:'reinigung'})]}));
  assert.equal(denied.rejectedEntries.length,2);
  await admin('POST','/api/admin/emails/'+email+'/permissions',{canView:true,canFill:true,visibleForms:['reinigung']});
  assert.equal((await dev(a.token,'GET','/api/sig/'+id)).status,404);
});
await ok('Archive filename collision rejects different bytes',async()=>{
  const name='2026-12_review_collision.pdf';
  const a=new TextEncoder().encode('%PDF-'+ 'a'.repeat(240)).buffer;
  const b=new TextEncoder().encode('%PDF-'+ 'b'.repeat(240)).buffer;
  const email='archive-review@example.com';
  await admin('POST','/api/admin/emails',{email});
  await admin('POST','/api/admin/emails/'+email+'/permissions',{canView:true,visibleForms:['kuehl']});
  const d=await approve(await j(await call('POST','/api/activate',{body:{email,name:'Archive tester'}})));
  assert.equal((await dev(d.token,'POST','/api/archive/'+name,null,a)).status,200);
  assert.equal((await dev(d.token,'POST','/api/archive/'+name,null,a)).status,200);
  assert.equal((await dev(d.token,'POST','/api/archive/'+name,null,b)).status,409);
  assert.deepEqual(new Uint8Array(env.FILES.m.get('archive/'+name)),new Uint8Array(a));
});
await ok('Admin records report truncation',async()=>{
  const rows=await j(await admin('GET','/api/admin/entries?limit=1'));
  assert.equal(typeof rows.hasMore,'boolean');
  assert.ok(rows.entries.length<=1);
});

await ok('Permission reduction rotates token; migration checks new token and administrator',async()=>{
  const email='migration-review@example.com';
  await admin('POST','/api/admin/emails',{email});
  await admin('POST','/api/admin/emails/'+email+'/permissions',{canView:true,canFill:true,visibleForms:['wareneingang']});
  const d=await approve(await j(await call('POST','/api/activate',{body:{email,name:'Migration tester'}})));
  const current=await env.DB.prepare('SELECT * FROM homedrop_config').first();
  // Clear a previous test's rotation requirement with a verifiably revoked old token.
  const real=globalThis.fetch;
  globalThis.fetch=async (url,opts)=>new Response(JSON.stringify({applicationId:'checklist',available:true}),{status:opts.headers.authorization==='Bearer hd_'+ 'f'.repeat(64)?200:401});
  const oldConfig={baseUrl:current.base_url,applicationId:current.application_id,token:'hd_'+'f'.repeat(64),naming:{date:'yy-MM-dd',separator:'_',order:'date-supplier-type'},keepDays:0};
  try{
    assert.equal((await admin('PUT','/api/admin/homedrop/config',oldConfig)).status,200);
    assert.equal((await admin('PUT','/api/admin/homedrop/devices/'+d.deviceId,{allowed:true})).status,200);
    await admin('POST','/api/admin/emails/'+email+'/permissions',{canView:true,canFill:false,visibleForms:['wareneingang']});
    assert.equal((await env.DB.prepare("SELECT rotation_required FROM homedrop_config").first()).rotation_required,1);
    assert.equal((await dev(d.token,'GET','/api/homedrop/config')).status,403);
    const migration={...oldConfig,baseUrl:'https://new-homedrop.example.com',token:'hd_'+'e'.repeat(64)};
    globalThis.fetch=async(url)=>url.startsWith(migration.baseUrl)?new Response(JSON.stringify({applicationId:'checklist',available:true}),{status:200}):new Response('{}',{status:401});
    assert.equal((await admin('PUT','/api/admin/homedrop/config',migration)).status,403);
    assert.equal((await admin('PUT','/api/admin/homedrop/config',{...migration,migrationConfirmed:true,adminPassword:'wrong'})).status,403);
    assert.equal((await admin('PUT','/api/admin/homedrop/config',{...migration,migrationConfirmed:true,adminPassword:env.ADMIN_PASSWORD})).status,200);
    assert.equal((await env.DB.prepare("SELECT verified FROM homedrop_security_events ORDER BY id DESC LIMIT 1").first()).verified,1);
  }finally{globalThis.fetch=real}
});

await ok('Scan templates: device access, unique votes, status and quarantine',async()=>{
  const email='scan-rules@example.com';
  await admin('POST','/api/admin/emails',{email});
  const permissions={canView:true,canFill:true,visibleForms:['wareneingang']};
  const set=async changes=>assert.equal((await admin('POST','/api/admin/emails/'+email+'/permissions',
    {...permissions,...changes})).status,200);
  await set({});
  const activate=async name=>j(await call('POST','/api/activate',{headers:{'cf-connecting-ip':'192.0.2.218'},body:{email,name}}));
  const pending=await activate('Scanner A');
  const get=d=>dev(d.token,'GET','/api/templates');
  const vote=(d,n)=>dev(d.token,'POST','/api/templates/confirm',{
    issuer:'handel.example',kind:'RN',supplier:'Handel KG',prefix:'AB',digits:5,number_hash:n.repeat(64)
  });
  assert.equal((await get(pending)).status,403);
  const a=await approve(pending), b=await approve(await activate('Scanner B'));
  const first=await j(await vote(a,'1'));
  assert.equal(first.ok,true);
  const row=async()=> (await j(await get(b))).templates.find(t=>t.id===first.id);
  const change=async status=>assert.equal((await admin('POST','/api/admin/templates/'+first.id+'/status',{status})).status,200);
  assert.equal((await vote(b,'1')).status,200);
  assert.equal((await row()).votes,1);
  await vote(a,'2');
  assert.equal((await row()).active,false);
  await vote(a,'3');
  assert.equal((await row()).active,true);
  await change('disabled');
  await vote(b,'4');
  assert.equal((await row()).active,false);
  assert.equal((await row()).status,'disabled');
  await change('reset');
  assert.equal((await row()).votes,0);
  assert.equal((await row()).status,'auto');
  await change('enabled');
  assert.equal((await row()).active,true);
  await change('deleted');
  await vote(a,'5');
  assert.equal((await row()).status,'deleted');
  assert.equal((await row()).votes,0);
  assert.equal((await call('GET','/api/admin/templates')).status,401);
  await set({canFill:false});
  assert.equal((await get(a)).status,200);
  assert.equal((await vote(a,'6')).status,403);
  for(const mode of [{visibleForms:[]},{canView:false},{testMode:true},{testMode:false,confirmEmail:email}]){
    await set(mode);
    assert.equal((await get(a)).status,403);
    assert.equal((await vote(b,'7')).status,403);
  }
});

await ok('logout loescht Cookie', async () => {
  const r = await call('POST', '/api/logout',{headers:{cookie}});
  assert.equal((await admin('GET','/api/admin/me')).status,401);
  assert.match(r.headers.get('set-cookie'), /Max-Age=0/);
});

console.log(`\n${passed} Tests bestanden`);
