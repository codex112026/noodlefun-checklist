// Documents never traverse this Worker. It distributes a scoped credential and
// receives bounded status metadata only. Approval is independent of email activation.
const encoder = new TextEncoder();
const DAY = 86400000;
const idPattern = /^[a-z][a-z0-9_-]{0,47}$/;
const uuidPattern = /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/i;
const reasons = new Set(['', 'network', 'unavailable', 'auth', 'conflict', 'storage', 'invalid', 'receipt', 'local_file']);
const json = (body, status = 200) => new Response(JSON.stringify(body), {status, headers: {'content-type':'application/json; charset=utf-8','cache-control':'no-store'}});
const error = (status, message) => json({error:message}, status);
const defaultNaming = {date:'yy-MM-dd', separator:'_', order:'date-supplier-type'};
const hex = b => [...new Uint8Array(b)].map(x => x.toString(16).padStart(2,'0')).join('');
const bytes = s => new Uint8Array(s.match(/../g).map(x => parseInt(x,16)));

function normalizeBase(input) {
  const u = new URL(String(input || ''));
  // Cloudflare Worker uses the configured public HTTPS origin only.
  if (u.protocol !== 'https:' || u.username || u.password || u.search || u.hash || !/^\/*$/.test(u.pathname) ||
      !/^[a-z0-9.-]+$/.test(u.hostname) || !u.hostname.includes('.') || /^\d+(?:\.\d+){3}$/.test(u.hostname) ||
      /\.(localhost|local|internal|lan|home|invalid|test)$/.test(u.hostname)) throw Error('HTTPS origin required');
  return u.origin;
}
async function secretKey(env) {
  if (!env.SESSION_SECRET || env.SESSION_SECRET.length < 32) throw Error('Secret missing');
  const material = await crypto.subtle.importKey('raw', encoder.encode(env.SESSION_SECRET), 'HKDF', false, ['deriveKey']);
  return crypto.subtle.deriveKey({name:'HKDF', hash:'SHA-256', salt:encoder.encode('NF-HomeDrop-v1'), info:encoder.encode('config encryption only')}, material, {name:'AES-GCM',length:256}, false, ['encrypt','decrypt']);
}
const aad = (base, app) => encoder.encode(JSON.stringify([base, app]));
async function seal(env, token, base, app) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const result = await crypto.subtle.encrypt({name:'AES-GCM',iv,additionalData:aad(base,app)}, await secretKey(env), encoder.encode(token));
  return {cipher:hex(result), iv:hex(iv)};
}
async function open(env, row) {
  return new TextDecoder().decode(await crypto.subtle.decrypt({name:'AES-GCM',iv:bytes(row.token_iv),additionalData:aad(row.base_url,row.application_id)}, await secretKey(env), bytes(row.token_cipher)));
}
const getConfig = env => env.DB.prepare('SELECT * FROM homedrop_config WHERE singleton = 1').first();
function visible(row) {
  return row ? {baseUrl:row.base_url, applicationId:row.application_id, tokenConfigured:true, rotationRequired:!!row.rotation_required, naming:JSON.parse(row.naming), keepDays:row.keep_days, updatedAt:row.updated_at} :
    {baseUrl:'',applicationId:'',tokenConfigured:false,naming:defaultNaming,keepDays:0,updatedAt:0};
}
async function parseBody(request, limit=32000) {
  if (!request.headers.get('content-type')?.toLowerCase().startsWith('application/json')) throw Error('JSON required');
  const size=Number(request.headers.get('content-length'));
  if (size > limit) throw Error('Too large');
  if (!request.body) throw Error('JSON required');
  const reader=request.body.getReader(), chunks=[];
  let sizeRead=0;
  try {
    while(true){const {done,value}=await reader.read();if(done)break;
      sizeRead+=value.byteLength;if(sizeRead>limit){await reader.cancel();throw Error('Too large')}chunks.push(value)}
  } finally {reader.releaseLock()}
  const bytes=new Uint8Array(sizeRead);let offset=0;
  for(const part of chunks){bytes.set(part,offset);offset+=part.byteLength}
  return JSON.parse(new TextDecoder().decode(bytes));
}
function options(b) {
  const naming = b.naming || {};
  if (!['yy-MM-dd','yyyy-MM-dd','dd-MM-yy'].includes(naming.date) || !['_','-'].includes(naming.separator) ||
      !['date-supplier-type','supplier-date-type','supplier-type-date'].includes(naming.order)) throw Error('Invalid naming');
  const days = Number(b.keepDays);
  if (!Number.isInteger(days) || days < 0 || days > 3650) throw Error('Invalid retention');
  return {naming:{date:naming.date,separator:naming.separator,order:naming.order},days};
}
function health(row, token, signal) {
  const base = normalizeBase(row.base_url);
  return fetch(base+'/api/v1/apps/'+row.application_id+'/health', {
    headers:{authorization:'Bearer '+token, accept:'application/json'},
    redirect:'manual', cache:'no-store', signal
  });
}
async function testConnection(env, row) {
  if (!row) return error(400,'HomeDrop nicht konfiguriert · 请先保存配置');
  let token;
  try {
    normalizeBase(row.base_url);
    if (!idPattern.test(row.application_id)) throw Error();
    token = await open(env,row);
  } catch { return error(400,'Konfiguration oder Schlüssel ungültig · 配置无效或凭证无法解密'); }
  const signal = AbortSignal.timeout(10000);
  try {
    const res = await health(row,token,signal);
    const status = res.status;
    // Never forward the application credential to a redirect destination.
    if ([301,302,303,307,308].includes(status))
      return error(502,'Weiterleitung abgelehnt · 已拒绝重定向，请检查服务地址 HTTP '+status);
    if ([401,403].includes(status)) return error(502,'Zugriff verweigert · 应用或凭证被拒绝 HTTP '+status);
    if ([525,526].includes(status)) return error(502,'TLS-Fehler · TLS 连接失败 HTTP '+status);
    if (status===530) return error(502,'Netzwerk/DNS · 网络或域名解析失败 HTTP 530');
    if (status!==200) return error(502,(status>=500?'Serverfehler · 服务端错误':'HomeDrop-Anfrage abgelehnt · 请求被拒绝，请检查地址和接口')+' HTTP '+status);
    const body = JSON.parse(await res.text());
    if (body?.applicationId!==row.application_id || body.available!==true)
      return error(502,'HomeDrop: Antwort ungültig · 应用不匹配或不可用');
    return json({ok:true});
  } catch (e) {
    if (signal.aborted || e.name==='TimeoutError') return error(504,'Zeitüberschreitung · 连接超时');
    if (e instanceof SyntaxError) return error(502,'Ungültige Antwort · 服务端响应不是有效 JSON');
    return error(502,'Netzwerk/DNS/TLS · 网络、域名解析或 TLS 连接失败');
  }
}

export async function adminHomeDrop(request, env, path, method) {
  if (new URL(request.url).protocol !== 'https:') return error(403,'HTTPS erforderlich');
  if (path === '/api/admin/homedrop/config' && method === 'GET') return json(visible(await getConfig(env)));
  if (path === '/api/admin/homedrop/config' && method === 'PUT') {
    try {
      const body=await parseBody(request), current=await getConfig(env);
      const base=normalizeBase(body.baseUrl), app=String(body.applicationId||'').trim();
      if (!idPattern.test(app)) return error(400,'Application ID ungültig');
      const {naming,days}=options(body);
      let token=String(body.token||'').trim();
      if (!token && current && current.base_url === base && current.application_id === app) {
        token=await open(env,current);
      }
      // HomeDrop issues hd_ + 64 hex; preserve legacy raw hex without stripping either credential.
      if (!/^(?:hd_)?[a-f0-9]{64}$/.test(token)) return error(400,'HomeDrop-Token fehlt oder Format ungültig · 凭证缺失或格式无效');
      const moving=!!current&&(base!==current.base_url||app!==current.application_id);
      let migrationAudit=null;
      if(current?.rotation_required || moving) {
        const oldToken=await open(env,current);
        if(!body.token || token===oldToken) return error(409,'Neues HomeDrop-Token erforderlich · 必须提供新凭证');
        const candidate={...current,base_url:base,application_id:app};
        const sealedCandidate=await seal(env,token,base,app);
        candidate.token_cipher=sealedCandidate.cipher;candidate.token_iv=sealedCandidate.iv;
        const check=await testConnection(env,candidate);
        if(!check.ok) return error(409,(await check.json()).error);
        if(moving){
          const given=new Uint8Array(await crypto.subtle.digest('SHA-256',encoder.encode(String(body.adminPassword||''))));
          const expected=new Uint8Array(await crypto.subtle.digest('SHA-256',encoder.encode(env.ADMIN_PASSWORD||'')));
          let difference=0;for(let i=0;i<given.length;i++)difference|=given[i]^expected[i];
          if(!env.ADMIN_PASSWORD || difference || body.migrationConfirmed!==true)return error(403,'Admin-Passwort und Bestätigung der alten Sperre erforderlich · 确认旧服务已撤销凭证并重新输入管理员密码');
        }
        let prior=null;
        try{prior=await health(current,oldToken,AbortSignal.timeout(10000))}catch{}
        if(prior?.status===200)return error(409,'Altes Token noch gültig · 旧凭证仍有效');
        if(![401,403].includes(prior?.status) && !moving)return error(409,'Sperre nicht bestätigt · 无法确认旧凭证已撤销');
        if(moving)migrationAudit={prior:prior?.status??0,verified:[401,403].includes(prior?.status)};
      }
      const sealed=await seal(env,token,base,app);
      const now=Date.now();
      const statement=env.DB.prepare(`INSERT INTO homedrop_config(singleton,base_url,application_id,token_cipher,token_iv,naming,keep_days,updated_at)
        VALUES(1,?,?,?,?,?,?,?) ON CONFLICT(singleton) DO UPDATE SET base_url=excluded.base_url, application_id=excluded.application_id,
        token_cipher=excluded.token_cipher, token_iv=excluded.token_iv, naming=excluded.naming, keep_days=excluded.keep_days, updated_at=excluded.updated_at,rotation_required=0 WHERE homedrop_config.rotation_epoch=?`)
        .bind(base,app,sealed.cipher,sealed.iv,JSON.stringify(naming),days,now,current?.rotation_epoch||0);
      const saved=migrationAudit?(await env.DB.batch([statement,env.DB.prepare("INSERT INTO homedrop_security_events(time,kind,old_origin,old_app,new_origin,new_app,prior_status,verified) SELECT ?,?,?,?,?,?,?,? WHERE changes()=1").bind(now,"destination_migration",current.base_url,current.application_id,base,app,migrationAudit.prior,migrationAudit.verified?1:0)]))[0]:await statement.run();
      if(!saved.meta.changes) return error(409,"Zugriff geändert · 授权已变化，请重试");
      return json({ok:true,updatedAt:now});
    } catch { return error(400,'Konfiguration ungültig; Token bei Schlüsselwechsel erneut eingeben'); }
  }
  if (path === '/api/admin/homedrop/test' && method === 'POST') {
    const row=await getConfig(env);
    if(row?.rotation_required) return error(409,'Token wechseln · 请先轮换并保存新凭证');
    const changed=()=>error(409,'Konfiguration geändert · 配置已变化，请刷新页面');
    const version=request.headers.get('x-homedrop-version');
    if(version!==null && version!==String(row?.updated_at??0)) return changed();
    const result=await testConnection(env,row);
    if(result.ok){
      const latest=await getConfig(env);
      if(latest?.rotation_required || latest?.token_cipher!==row.token_cipher) return changed();
    }
    return result;
  }
  if (path === '/api/admin/homedrop/logs' && method === 'GET') {
    const rows=(await env.DB.prepare('SELECT name,time,result,reason,received_at FROM homedrop_upload_logs WHERE received_at >= ? ORDER BY received_at DESC LIMIT 500').bind(Date.now()-30*DAY).all()).results;
    return json({logs:rows,lastSync:rows[0]?.received_at||0});
  }
  const m=path.match(/^\/api\/admin\/homedrop\/devices\/([a-f0-9-]{36})$/i);
  if (m && uuidPattern.test(m[1]) && method === 'PUT') {
    let b; try {b=await parseBody(request,1000)} catch {return error(400,'Ungültige Anfrage')}
    if (typeof b.allowed !== 'boolean') return error(400,'Nötige Bestätigung fehlt');
    const stmts=[];
    if(!b.allowed) stmts.push(env.DB.prepare('UPDATE homedrop_config SET rotation_required=1,rotation_epoch=rotation_epoch+1 WHERE EXISTS (SELECT 1 FROM devices WHERE id=? AND homedrop_allowed=1 AND revoked=0)').bind(m[1]));
    stmts.push(env.DB.prepare('UPDATE devices SET homedrop_allowed=? WHERE id=? AND revoked=0 AND approved=1').bind(b.allowed?1:0,m[1]));
    const results=await env.DB.batch(stmts), res=results[results.length-1];
    return res.meta.changes ? json({ok:true}) : error(404,'Gerät nicht gefunden');
  }
  return error(404,'Nicht gefunden');
}
export async function mobileHomeDrop(request,env,dev,path,method) {
  if (new URL(request.url).protocol !== 'https:') return error(403,'HTTPS erforderlich');
  if (dev.permissions.testMode || dev.testModeQuarantine) return json({error:'Testdaten isoliert',reason:'test_isolation'},403);
  if (!dev.permissions.canView || !dev.permissions.canFill ||
      !dev.permissions.visibleForms.includes('wareneingang')) return error(403,'Keine Berechtigung');
  const allowed=await env.DB.prepare('SELECT homedrop_allowed FROM devices WHERE id=? AND revoked=0').bind(dev.id).first();
  if (!allowed?.homedrop_allowed) return json({error:'HomeDrop-Freigabe fehlt',deviceId:dev.id},403);
  if (path === '/api/homedrop/config' && method === 'GET') {
    const row=await getConfig(env);
    if(row?.rotation_required) return json({error:"HomeDrop-Token muss rotiert werden",reason:"rotation_required"},403);
    if (!row) return json({configured:false,deviceId:dev.id,naming:defaultNaming,keepDays:0});
    try {return json({...visible(row),configured:true,deviceId:dev.id,token:await open(env,row)})}
    catch {return error(503,'HomeDrop-Zugang muss neu konfiguriert werden')}
  }
  if (path === '/api/homedrop/logs' && method === 'POST') {
    let data; try {data=await parseBody(request)} catch {return error(400,'Ungültige Anfrage')}
    if (!Array.isArray(data.logs) || data.logs.length > 40) return error(400,'Ungültige Protokolle');
    const now=Date.now(), stmts=[];
    for (const l of data.logs) {
      if (!l || !uuidPattern.test(String(l.id||'')) || typeof l.name !== 'string' || l.name.length>240 ||
          /[\x00-\x1f\x7f/\\]/.test(l.name) || !l.name.toLowerCase().endsWith('.pdf') ||
          !['uploaded','failed'].includes(l.result) || !reasons.has(l.reason) ||
          !Number.isSafeInteger(l.time) || l.time < 0 || l.time > now+DAY) return error(400,'Ungültiger Protokolleintrag');
      if (l.time >= now-30*DAY) stmts.push(env.DB.prepare('INSERT OR IGNORE INTO homedrop_upload_logs(device,id,name,time,result,reason,received_at) VALUES(?,?,?,?,?,?,?)').bind(dev.id,l.id,l.name,l.time,l.result,l.reason,now));
    }
    if(stmts.length) await env.DB.batch(stmts);
    return json({ok:true});
  }
  return error(404,'Nicht gefunden');
}
export async function cleanHomeDropLogs(env, now=Date.now()) {
  await env.DB.prepare('DELETE FROM homedrop_upload_logs WHERE received_at < ? OR time < ?').bind(now-30*DAY,now-30*DAY).run();
}
