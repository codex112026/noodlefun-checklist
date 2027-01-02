'use strict';

const FORMS = [
  { id: 'kuehl', de: 'Kühltemperaturkontrolle', zh: '冷藏温度检查' },
  { id: 'wareneingang', de: 'Wareneingangskontrolle', zh: '进货验收检查' },
  { id: 'reinigung', de: 'Reinigungs- und Desinfektionsplan', zh: '清洁与消毒计划' },
  { id: 'getraenke', de: 'Getränke-Tagesprotokoll', zh: '饮料记录' },
  { id: 'schaedlinge', de: 'Schädlingsmonitoring – Kontrollblatt', zh: '虫害检查表' },
  { id: 'massnahme', de: 'Schädlingsmonitoring – Maßnahmenblatt', zh: '虫害措施表' },
  { id: 'notlicht', de: 'Sicherheitsbeleuchtung – Monatsprüfung', zh: '出口标志灯 每月检查' },
  { id: 'notlicht_jahr', de: 'Sicherheitsbeleuchtung – Jahresprüfung', zh: '出口标志灯 年度检查' },
];
const FORM_BY_ID = Object.fromEntries(FORMS.map((f) => [f.id, f]));

const FREQ = [
  ['täglich', 'täglich · 每天'], ['wöchentlich', 'wöchentlich · 每周'], ['monatlich', 'monatlich · 每月'],
  ['bei Bedarf', 'bei Bedarf · 按需'], ['', 'noch offen · 待定'],
];
const LIST_SPECS = {
  wareneingang: {
    de: 'Wareneingangskontrolle · 进货验收', nameLabel: 'Prüfpunkt',
    fields: [
      { k: 'zh', label: 'Chinesisch · 中文名称' },
      { k: 'criteria', label: 'Prüfkriterium · 检查标准', multiline: true },
      { k: 'action', label: 'Maßnahme bei Abweichung · 异常处理', multiline: true },
    ],
  },
  schaedlinge: {
    de: 'Schädlingsmonitoring · 虫害监测', nameLabel: 'Kontrollpunkt',
    fields: [
      { k: 'zh', label: 'Chinesisch · 中文名称' },
      { k: 'location', label: 'Kontrollbereich · 检查区域' },
      { k: 'criteria', label: 'Prüfkriterium · 检查标准', multiline: true },
      { k: 'action', label: 'Maßnahme bei Befall · 发现虫害时的措施', multiline: true },
    ],
  },
  cleaning: {
    de: 'Reinigungsplan · 清洁计划', nameLabel: 'Reinigungsobjekt',
    fields: [
      { k: 'zh', label: 'Chinesisch · 中文名称' },
      { k: 'freq', label: 'Häufigkeit · 频率', choices: FREQ },
      { k: 'how', label: 'Wie (Methode) · 方法', multiline: true },
      { k: 'agent', label: 'Reinigungsmittel · 清洁剂' },
      { k: 'contact', label: 'Einwirkzeit / Dosierung · 作用时间/用量' },
    ],
  },
  drinks: { de: 'Getränke · 饮料', nameLabel: 'Name', fields: [] },
  devices: {
    de: 'Kühl-/Tiefkühlgeräte · 冰箱/冷冻柜', nameLabel: 'Name',
    fields: [
      { k: 'min', label: 'Mindest-Temperatur °C · 最低' },
      { k: 'max', label: 'Höchst-Temperatur °C · 最高' },
      { k: 'default', label: 'Standardtemperatur °C · 默认' },
    ],
  },
  lights: {
    de: 'Ausgangsleuchten · 出口标志灯', nameLabel: 'Name / Standort',
    fields: [{ k: 'pos', label: 'Beschreibung · 备注' }],
  },
};

const $ = (s, el = document) => el.querySelector(s);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const pad = (n) => String(n).padStart(2, '0');
const fmtDT = (ms) => { const d = new Date(ms); return `${pad(d.getDate())}.${pad(d.getMonth() + 1)}.${d.getFullYear()} ${pad(d.getHours())}:${pad(d.getMinutes())}`; };
const fmtD = (ms) => fmtDT(ms).slice(0, 10);
const isoDate = (s) => (/^\d{4}-\d{2}-\d{2}$/.test(s) ? `${s.slice(8, 10)}.${s.slice(5, 7)}.${s.slice(0, 4)}` : s || '');
const yn = (c) => (c === 'ja' ? 'Ja' : c === 'nein' ? 'Nein' : '–');

const state = { items: {}, tab: 'entries' };

async function api(path, opts = {}) {
  const res = await fetch(path, {
    method: opts.method || 'GET',
    headers: { 'content-type': 'application/json', 'x-requested-with': 'nf', ...(opts.hdVersion!=null?{'x-homedrop-version':String(opts.hdVersion)}:{}) },
    body: opts.body ? JSON.stringify(opts.body) : undefined,
    credentials: 'same-origin',
  });
  if (res.status === 401 && path !== '/api/login') { showLogin(); throw new Error('Nicht angemeldet'); }
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(data.error || `HTTP ${res.status}`);
  return data;
}

function showLogin() { $('#app').hidden = true; $('#login').hidden = false; }
function showApp() { $('#login').hidden = true; $('#app').hidden = false; }

// ---------- Beschreibung eines Eintrags (wie in der App) ----------

function nameOf(list, id) {
  const it = (state.items[list] || []).find((x) => x.id === id);
  return it ? it.name : id;
}

function describe(e) {
  const v = e.v; const out = [];
  const ids = (list, prefix) => {
    const all = (state.items[list] || []).map((x) => x.id);
    const used = Object.keys(v).filter((k) => k.startsWith(prefix)).map((k) => k.slice(prefix.length));
    return [...new Set([...all, ...used])].filter((id) => Object.prototype.hasOwnProperty.call(v, prefix + id));
  };
  switch (e.form) {
    case 'kuehl':
      for (const id of ids('devices', 't.')) {
        out.push(`${v['n.' + id] || nameOf('devices', id)}: ${v['t.' + id]} °C${v['s.' + id] ? ` (Soll ${v['s.' + id]})` : ''}${v['x.' + id] === '1' ? '  ⚠ Abweichung' : ''}`);
      }
      if (v.note) out.push('Abweichung / Maßnahme: ' + v.note);
      break;
    case 'wareneingang': {
      out.push('Lieferant: ' + (v.supplier || '') + (v.docnr ? ' · Rn./Ls.-Nr.: ' + v.docnr : ''));
      if(v.docdate)out.push('Rechnungsdatum · 发票日期: '+v.docdate);
      if(v.docref)out.push('Lieferschein-Nr. · 关联送货单号: '+v.docref);
      const n = parseInt(v.lines || '0', 10);
      for (let i = 0; i < n; i++) {
        out.push(`${[v[`l${i}.ware`], v[`l${i}.menge`]].filter(Boolean).join(', ')}${v[`l${i}.ware`] || v[`l${i}.menge`] ? ' · ' : ''}Verpackung ${yn(v[`l${i}.pack`])} · Frische ${yn(v[`l${i}.fresh`])} · Kennzeichnung ${yn(v[`l${i}.label`])} · Temp. OK ${yn(v[`l${i}.tempok`])} · Temp ${v[`l${i}.temp`] || '–'} · ${({ angenommen: 'Angenommen', teilweise: 'Teilweise angenommen', abgelehnt: 'Zurückgewiesen' })[v[`l${i}.accept`]] || '–'}`);
        if (v[`l${i}.note`]) out.push('   Abweichung / Maßnahme: ' + v[`l${i}.note`]);
      }
      break;
    }
    case 'reinigung': {
      const done = (state.items.cleaning || []).filter((x) => v['c.' + x.id] === '1').map((x) => x.name);
      out.push(`Erledigt (${done.length}):`); done.forEach((d) => out.push('• ' + d));
      if (v.note) out.push('Bemerkung: ' + v.note);
      break;
    }
    case 'getraenke':
      out.push(({ tag: 'Tagesverbrauch (nur Mitarbeiter + Gratisgetränke)', eingang: 'Wareneingang', bestand: 'Monatsendbestand' })[v.mode] || v.mode || '');
      for (const d of state.items.drinks || []) if (v['d.' + d.id]) out.push(`${d.name}: ${v['d.' + d.id]}`);
      break;
    case 'schaedlinge':
      for (const k of Object.keys(v).filter((x) => x.startsWith('p.')).sort()) {
        const id = k.slice(2);
        out.push(`${id}: ${v[k] === 'ok' ? 'In Ordnung' : v[k] === 'auffaellig' ? 'AUFFÄLLIG' : v[k]}${v['pm.' + id] ? ' – ' + v['pm.' + id] : ''}`);
      }
      if (v.note) out.push('Weitere Feststellungen: ' + v.note);
      break;
    case 'massnahme':
      out.push('Kontrollpunkt: ' + (v.point || '–'), 'Feststellung: ' + (v.befund || ''), 'Sofortmaßnahme: ' + (v.sofort || ''));
      if (v.weitere) out.push('Weitere Maßnahmen: ' + v.weitere);
      if (v.nachkontrolle) out.push('Nachkontrolle am: ' + v.nachkontrolle);
      out.push('Status: ' + (v.status === 'erledigt' ? 'Erledigt' : 'Weitere Kontrolle erforderlich'));
      break;
    case 'notlicht':
      for (const id of ids('lights', 's.')) {
        const bad = ['s', 'a', 'b'].some((p) => v[`${p}.${id}`] === 'nein');
        out.push(`${v['n.' + id] || nameOf('lights', id)}: Sicht ${yn(v['s.' + id])} · Anzeige ${yn(v['a.' + id])} · Batteriebetrieb ${yn(v['b.' + id])}${bad ? '  ⚠ Mangel' : ''}`);
      }
      if (v.note) out.push('Mangel / Maßnahme: ' + v.note);
      break;
    case 'notlicht_jahr':
      out.push('Prüfdatum: ' + isoDate(v.datum), 'Durchgeführt von: ' + (v.firma || 'Eigenprüfung (Betrieb)'));
      if (v.von) out.push(`Stromkreis abgeschaltet von ${v.von} bis ${v.bis || ''} Uhr (${v.dauer || ''} Minuten)`);
      if (v.geladen) out.push('Vorher ≥ 24 h am Netz geladen: ' + yn(v.geladen));
      for (const id of Object.keys(v).filter((k) => k.startsWith('k.')).map((k) => k.slice(2))) {
        out.push(`${v['n.' + id] || nameOf('lights', id)}: brennt am Ende ${yn(v['k.' + id])}`);
      }
      out.push('Mindestleuchtdauer 1 h erreicht: ' + yn(v.kapazitaet), 'Ergebnis: ' + (v.ergebnis === 'maengel' ? 'Mängel festgestellt' : 'ohne Mängel'));
      if (v.mangel) out.push('Mängel / Maßnahmen: ' + v.mangel);
      if (v.bem) out.push('Bemerkung: ' + v.bem);
      if (v.befundnr) out.push('Prüfbefund-Nr.: ' + v.befundnr);
      out.push('Nächste Prüfung bis: ' + isoDate(v.faellig));
      break;
    default: break;
  }
  return out;
}

function hasIssue(e) {
  const v = e.v;
  switch (e.form) {
    case 'kuehl': return 'note' in v;
    case 'wareneingang': return Object.keys(v).some((k) => k.endsWith('.note'));
    case 'schaedlinge': return Object.values(v).includes('auffaellig');
    case 'massnahme': return true;
    case 'notlicht': return 'note' in v || Object.entries(v).some(([k, x]) => x === 'nein' && /^[sab]\./.test(k));
    case 'notlicht_jahr': return v.kapazitaet === 'nein' || v.ergebnis === 'maengel';
    default: return false;
  }
}

// ---------- Tabs ----------

async function loadItems() {
  const { items } = await api('/api/admin/items?all=1');
  state.items = {};
  for (const it of items) (state.items[it.list] ||= []).push(it);
}

async function viewEntries() {
  const now = new Date();
  const month = `${now.getFullYear()}-${pad(now.getMonth() + 1)}`;
  $('#view').innerHTML = `
    <h2>Einträge · 记录</h2>
    <div class="actions"><button class="danger" id="deleteAllEntries">Alle Einträge löschen · 删除全部记录（管理员）</button></div>
    <p class="muted">仅管理员可执行。操作会影响中央数据库中的全部检查记录，并同步到设备。</p>
    <div class="bar">
      <div><label>Formular · 表格</label>
        <select id="fForm"><option value="">Alle · 全部</option>${FORMS.map((f) => `<option value="${f.id}">${esc(f.de)} · ${esc(f.zh)}</option>`).join('')}</select></div>
      <div><label>Monat · 月份</label><input type="month" id="fMonth" value="${month}"></div>
      <button class="primary" id="fLoad">Laden · 加载</button>
    </div>
    <div id="entriesOut" class="muted">…</div>`;
  const load = async () => {
    await loadItems();
    const [y, m] = $('#fMonth').value.split('-').map(Number);
    const from = new Date(y, m - 1, 1).getTime(); const to = new Date(y, m, 1).getTime();
    const form = $('#fForm').value;
    const { entries, hasMore } = await api(`/api/admin/entries?from=${from}&to=${to}&limit=1000${form ? '&form=' + form : ''}`);
    if (!entries.length) { $('#entriesOut').innerHTML = 'Keine Einträge. · 没有记录。'; return; }
    $('#entriesOut').innerHTML = `<div class="record-stats"><div><small>Einträge · 记录</small><strong>${entries.length}${hasMore?'+':''}</strong></div><div><small>Ohne Auffälligkeit · 无异常</small><strong>${entries.filter(e=>!hasIssue(e)).length}</strong></div><div><small>Auffällig · 异常</small><strong>${entries.filter(hasIssue).length}</strong></div></div>` + (hasMore ? '<p class="warn">Mehr als 1000 Einträge · 超过 1000 条，请缩小筛选范围。</p>' : '') + `<table><thead><tr><th>Datum · 日期</th><th>Formular · 表格</th><th>Name · 姓名</th><th>Status · 状态</th></tr></thead><tbody>${
      entries.map((e) => `<tr class="row" data-id="${e.id}"><td>${fmtDT(e.t)}</td><td>${esc(FORM_BY_ID[e.form]?.de || e.form)}</td><td>${esc(e.name)}${e.v._editedAt ? ' <span class="muted">(geändert)</span>' : ''}</td><td>${hasIssue(e) ? '<span class="status-pill is-off">Auffällig · 异常</span>' : '<span class="status-pill is-active">OK · 无异常</span>'}</td></tr>`).join('')
    }</tbody></table>`;
    const byId = Object.fromEntries(entries.map((e) => [e.id, e]));
    document.querySelectorAll('#entriesOut tr.row').forEach((tr) => tr.addEventListener('click', () => {
      const next = tr.nextElementSibling;
      if (next && next.classList.contains('detail')) { next.remove(); return; }
      const e = byId[tr.dataset.id];
      const d = document.createElement('tr'); d.className = 'detail';
      d.innerHTML = `<td colspan="4"><ul class="lines">${describe(e).map((l) => `<li>${esc(l)}</li>`).join('')}</ul>
        ${e.hasSig ? `<img class="sig" src="/api/sig/${e.id}" alt="Unterschrift">` : ''}
        <div class="actions"><button class="danger" data-del="${e.id}">Löschen · 删除</button></div></td>`;
      tr.after(d);
      d.querySelector('[data-del]').addEventListener('click', async () => {
        if (!confirm('Eintrag wirklich löschen? · 确定删除这条记录？\n(wird auch auf den Geräten gelöscht · 设备上也会删除)')) return;
        await api('/api/admin/entries/' + e.id, { method: 'DELETE' });
        load();
      });
    }));
  };
  $('#deleteAllEntries').addEventListener('click', async () => {
    const typed = prompt('危险操作：删除中央数据库全部检查记录。请输入：ALLE EINTRÄGE LÖSCHEN');
    if (typed !== 'ALLE EINTRÄGE LÖSCHEN') { if (typed !== null) alert('确认文字不一致，未执行删除。'); return; }
    if (!confirm('最后确认：将删除中央数据库中的全部检查记录，并同步到设备。此操作不可轻易撤销。')) return;
    try { const r = await api('/api/admin/entries/delete-all', { method: 'POST', body: { confirmText: typed } }); alert(`已标记删除 ${r.deleted} 条记录。`); load(); }
    catch (e) { alert(e.message); }
  });
  $('#fLoad').addEventListener('click', () => load().catch((e) => { $('#entriesOut').innerHTML = `<span class="err">${esc(e.message)}</span>`; }));
  load().catch((e) => { $('#entriesOut').innerHTML = `<span class="err">${esc(e.message)}</span>`; });
}

async function viewLists() {
  await loadItems();
  const cur = state.currentList || 'cleaning';
  const spec = LIST_SPECS[cur];
  const rows = (state.items[cur] || []).filter((x) => !x.deleted);
  $('#view').innerHTML = `
    <h2>Listen · 列表</h2>
    <div class="bar">
      <div><label>Liste · 列表</label>
        <select id="lSel">${Object.entries(LIST_SPECS).map(([k, s]) => `<option value="${k}" ${k === cur ? 'selected' : ''}>${esc(s.de)}</option>`).join('')}</select></div>
      <button class="primary" id="lNew">+ Neu · 新增</button>
    </div>
    <p class="muted">Löschen entfernt den Eintrag aus App und Formularen; bisherige Aufzeichnungen und PDFs bleiben erhalten. · 删除后该项从app和表格中消失，已有记录和PDF不受影响。</p>
    <table><thead><tr><th>${esc(spec.nameLabel)}</th>${spec.fields.map((f) => `<th>${esc(f.label.split(' · ')[0])}</th>`).join('')}<th>Aktiv</th><th></th></tr></thead><tbody>${
      rows.map((it) => `<tr><td>${esc(it.name)}</td>${spec.fields.map((f) => `<td>${esc(it.attrs[f.k] || '')}</td>`).join('')}<td><span class="status-pill ${it.active?'is-active':'is-off'}">${it.active ? 'ja' : 'nein'}</span></td>
        <td><button class="ghost" data-edit="${it.id}">Bearbeiten</button> <button class="danger" data-del="${it.id}">Löschen</button></td></tr>`).join('') || `<tr><td colspan="${spec.fields.length + 3}" class="muted">Noch keine Einträge – sie erscheinen nach der ersten Synchronisierung der App. · 还没有数据，手机首次同步后会出现。</td></tr>`
    }</tbody></table>`;
  $('#lSel').addEventListener('change', (e) => { state.currentList = e.target.value; viewLists(); });
  $('#lNew').addEventListener('click', () => editItem(cur, null));
  document.querySelectorAll('[data-edit]').forEach((b) => b.addEventListener('click', () => editItem(cur, rows.find((x) => x.id === b.dataset.edit))));
  document.querySelectorAll('#view [data-del]').forEach((b) => b.addEventListener('click', async () => {
    const it = rows.find((x) => x.id === b.dataset.del);
    if (!confirm(`„${it.name}“ löschen? · 删除“${it.name}”？`)) return;
    await api(`/api/admin/items/${cur}/${it.id}`, { method: 'DELETE' });
    viewLists();
  }));
}

function editItem(list, item) {
  const spec = LIST_SPECS[list];
  const dlg = $('#dlg');
  dlg.innerHTML = `<form method="dialog" id="itemForm">
    <h3>${item ? 'Bearbeiten · 编辑' : 'Neu · 新增'}</h3>
    <label>${esc(spec.nameLabel)}</label><input id="iName" value="${esc(item?.name || '')}" required>
    ${spec.fields.map((f) => `<label>${esc(f.label)}</label>${
      f.choices ? `<select data-k="${f.k}">${f.choices.map(([v, l]) => `<option value="${esc(v)}" ${(item?.attrs[f.k] || '') === v ? 'selected' : ''}>${esc(l)}</option>`).join('')}</select>`
        : f.multiline ? `<textarea data-k="${f.k}" rows="3">${esc(item?.attrs[f.k] || '')}</textarea>`
          : `<input data-k="${f.k}" value="${esc(item?.attrs[f.k] || '')}">`}`).join('')}
    <label><input type="checkbox" id="iActive" style="width:auto" ${item?.active === false ? '' : 'checked'}> Aktiv · 启用</label>
    <p id="iErr" class="err"></p>
    <div class="actions"><button type="button" class="ghost" id="iCancel">Abbrechen</button><button class="primary" type="submit">Speichern · 保存</button></div>
  </form>`;
  dlg.showModal();
  $('#iCancel').addEventListener('click', () => dlg.close());
  $('#itemForm').addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const attrs = { ...(item?.attrs || {}) };
    dlg.querySelectorAll('[data-k]').forEach((el) => { attrs[el.dataset.k] = el.value.trim(); });
    delete attrs.deleted;
    const body = { name: $('#iName').value.trim(), attrs, active: $('#iActive').checked };
    try {
      if (item) await api(`/api/admin/items/${list}/${item.id}`, { method: 'PUT', body });
      else await api(`/api/admin/items/${list}`, { method: 'POST', body });
      dlg.close();
      viewLists();
    } catch (e) { $('#iErr').textContent = e.message; }
  });
}

function archiveTitle(name) {
  const m = name.match(/^(\d{4})-(\d{2})_(.+)\.pdf$/);
  if (!m) return name;
  const months = ['Jänner', 'Februar', 'März', 'April', 'Mai', 'Juni', 'Juli', 'August', 'September', 'Oktober', 'November', 'Dezember'];
  const f = FORM_BY_ID[m[3]];
  return `${months[Number(m[2]) - 1]} ${m[1]} – ${f ? f.de : m[3]}`;
}

async function viewExport() {
  const { emails } = await api('/api/admin/emails');
  const now = new Date();
  const fromDefault = `${now.getFullYear()}-${pad(now.getMonth()+1)}-01`;
  const toDefault = `${now.getFullYear()}-${pad(now.getMonth()+1)}-${pad(now.getDate())}`;
  $('#view').innerHTML = `
    <h2>PDF-Export · PDF导出中心</h2>
    <p class="muted">管理员可跨越设备权限导出记录。可按邮箱、表格和日期筛选；导出后可保存 PDF 或打印。· 管理员可以导出所有邮箱的数据，不受员工设备权限限制。</p>
    <div class="card">
      <div class="bar"><div><label>E-Mail · 邮箱</label><select id="xEmail"><option value="">Alle E-Mails · 全部邮箱</option>${emails.map(e=>`<option value="${esc(e.email)}">${esc(e.email)}</option>`).join('')}</select></div>
      <div><label>Formular · 表格</label><select id="xForm"><option value="">Alle Formulare · 全部表格</option>${FORMS.map(f=>`<option value="${f.id}">${esc(f.de)} · ${esc(f.zh)}</option>`).join('')}</select></div>
      <div><label>Von · 开始日期</label><input id="xFrom" type="date" value="${fromDefault}"></div><div><label>Bis · 结束日期</label><input id="xTo" type="date" value="${toDefault}"></div>
      <button class="primary" id="xPreview">Vorschau · 预览记录</button></div><div id="xOut" class="muted">Bitte Filter wählen und Vorschau laden. · 请选择条件并加载预览。</div>
    </div>`;
  $('#xPreview').addEventListener('click', async () => {
    const from = new Date($('#xFrom').value+'T00:00:00').getTime();
    const toDate = new Date($('#xTo').value+'T00:00:00'); toDate.setDate(toDate.getDate()+1);
    if (!Number.isFinite(from) || !$('#xTo').value || toDate.getTime() <= from) { $('#xOut').innerHTML='<span class="err">Bitte einen gültigen Zeitraum wählen. · 日期范围无效。</span>'; return; }
    const q = new URLSearchParams({from:String(from),to:String(toDate.getTime()),limit:'1000'});
    if ($('#xEmail').value) q.set('email',$('#xEmail').value);
    if ($('#xForm').value) q.set('form',$('#xForm').value);
    $('#xOut').textContent='Laden…';
    try {
      await loadItems(); const {entries,hasMore}=await api('/api/admin/entries?'+q.toString());
      if(hasMore){state.exportEntries=[];$('#xOut').textContent='Mehr als 1000 Einträge; Zeitraum eingrenzen. · 超过 1000 条，禁止不完整导出，请缩小日期范围。';return;}
      state.exportEntries=entries;
      $('#xOut').innerHTML=`<div class="bar"><strong>${entries.length} Einträge · 条记录</strong><button class="primary" id="xPdf" ${entries.length?'':'disabled'}>PDF speichern / Drucken · 导出PDF</button></div>`+
        (entries.length?`<table><thead><tr><th>Datum</th><th>Formular</th><th>Name</th></tr></thead><tbody>${entries.map(e=>`<tr><td>${fmtDT(e.t)}</td><td>${esc(FORM_BY_ID[e.form]?.de||e.form)}</td><td>${esc(e.name)}</td></tr>`).join('')}</tbody></table>`:'Keine Einträge im Zeitraum. · 此日期范围没有记录。');
      $('#xPdf')?.addEventListener('click',()=>printEntries(state.exportEntries));
    } catch(e) { $('#xOut').innerHTML=`<span class="err">${esc(e.message)}</span>`; }
  });
}

function printEntries(entries) {
  const title='NOODLE FUN – Checklistenbericht';
  const blocks=entries.map(e=>`<article><h2>${esc(FORM_BY_ID[e.form]?.de||e.form)}</h2><p><b>Datum:</b> ${esc(fmtDT(e.t))} &nbsp; <b>Name:</b> ${esc(e.name)}</p><ul>${describe(e).map(x=>`<li>${esc(x)}</li>`).join('')}</ul></article>`).join('');
  const w=window.open('','_blank'); if(!w){alert('Bitte Pop-ups für diese Seite erlauben.');return;}
  w.document.write(`<!doctype html><html lang="de"><head><meta charset="utf-8"><title>${title}</title><style>@page{size:A4;margin:16mm}body{font:12px Arial,sans-serif;color:#111}h1{font-size:20px;border-bottom:2px solid #222;padding-bottom:8px}h2{font-size:15px;margin-bottom:5px}article{break-inside:avoid;border-bottom:1px solid #bbb;padding:8px 0}p{font-size:11px}li{margin:3px 0}.meta{color:#555;font-size:10px}@media print{button{display:none}}</style></head><body><h1>${title}</h1><p class="meta">Erstellt: ${esc(fmtDT(Date.now()))} · ${entries.length} Einträge</p>${blocks}<script>window.onload=()=>window.print()<\/script></body></html>`);
  w.document.close();
}

async function viewArchive() {
  const { files } = await api('/api/admin/archive');
  $('#view').innerHTML = `
    <h2>PDF-Archiv · PDF归档</h2>
    <p class="muted">Monatsberichte werden von den Geräten nach Monatsende hochgeladen. Hier können sie gelöscht werden – am Gerät geht das nicht. · 月度报告由设备在月底后上传；只有在这里才能删除，手机上不能删除。</p>
    <table><thead><tr><th>Bericht · 报告</th><th>Größe</th><th>Hochgeladen</th><th></th></tr></thead><tbody>${
      files.map((f) => `<tr><td>${esc(archiveTitle(f.name))}</td><td>${Math.round(f.size / 1024)} KB</td><td>${fmtDT(f.uploaded_at)}</td>
        <td><a href="/api/admin/archive/${encodeURIComponent(f.name)}" target="_blank" rel="noopener"><button class="ghost">Öffnen · 打开</button></a>
        <button class="danger" data-del="${esc(f.name)}">Löschen · 删除</button></td></tr>`).join('') || '<tr><td colspan="4" class="muted">Noch keine Berichte. · 暂无。</td></tr>'
    }</tbody></table>`;
  document.querySelectorAll('#view [data-del]').forEach((b) => b.addEventListener('click', async () => {
    if (!confirm('PDF wirklich löschen? Es wird auch von den Geräten entfernt. · 确定删除？设备上的副本也会被删除。')) return;
    await api('/api/admin/archive/' + encodeURIComponent(b.dataset.del), { method: 'DELETE' });
    viewArchive();
  }));
}

async function viewEmails() {
  const { emails } = await api('/api/admin/emails');
  $('#view').innerHTML = `
    <section class="page-heading"><div><h2>E-Mail-Freigabe · 邮箱授权</h2><p class="muted">邮箱授权、设备数量与权限统一管理。相同邮箱下的所有设备共享权限。</p></div><span class="count-pill">${emails.length} E-Mail(s)</span></section>
    <section class="card add-email-card">
      <div class="section-title"><strong>授权新邮箱 · Neue Freigabe</strong></div>
      <div class="add-email-row"><input id="emailNew" type="email" placeholder="name@example.com" aria-label="E-Mail-Adresse"><button class="primary" id="emailAdd">Hinzufügen · 添加</button></div>
      <p class="muted">App 输入邮箱必须与这里完全一致，区分大小写，自动去除前后空格。</p>
    </section>
    <div class="email-list">${emails.map((e) => { const forms = JSON.parse(e.visible_forms || '[]'); return `
      <section class="email-card" data-test-mode="${e.test_mode ? 1 : 0}">
        <div class="email-card-head"><div class="email-identity"><strong>${esc(e.email)}</strong><span class="muted">${e.device_count} 台设备</span></div><span class="status-pill ${e.active ? 'is-active' : 'is-off'}">${e.active ? 'Aktiv · 已启用' : 'Deaktiviert · 已停用'}</span></div>
        <div class="email-actions">${e.active ? `<button class="danger" data-email-off="${encodeURIComponent(e.email)}">Deaktivieren · 停用</button>` : `<button class="ghost" data-email-on="${encodeURIComponent(e.email)}">Aktivieren · 启用</button>`}<button class="danger" data-email-del="${encodeURIComponent(e.email)}">Löschen · 删除</button></div>
        <div class="permissions-panel"><div class="section-title"><strong>权限设置 · Berechtigungen</strong><span class="muted">同邮箱设备统一生效</span></div>
          <div class="permission-grid">
            <label class="permission-option"><input type="checkbox" data-perm="can_view" ${e.can_view ? 'checked' : ''}><span><b>查看表格</b><small>Lesen / Anzeigen</small></span></label>
            <label class="permission-option"><input type="checkbox" data-perm="can_fill" ${e.can_fill ? 'checked' : ''}><span><b>填写新记录</b><small>Neue Einträge</small></span></label>
            <label class="permission-option"><input type="checkbox" data-perm="can_edit" ${e.can_edit ? 'checked' : ''}><span><b>修改已有记录</b><small>Einträge bearbeiten</small></span></label>
            <label class="permission-option"><input type="checkbox" data-perm="can_manage_forms" ${e.can_manage_forms ? 'checked' : ''}><span><b>本表设置</b><small>Formular-Einstellungen · 管理本表项目及设置</small></span></label>
            <label class="permission-option test-mode-option"><input type="checkbox" data-test-mode ${e.test_mode ? 'checked' : ''}><span><b>测试阶段 · Testmodus</b><small>该邮箱所有设备只在本地测试，不读写中央共享数据</small></span></label>
          </div>
          <p class="permission-note">有查看权限时，默认允许 PDF 导出、发送和保存到本地。</p>
          <div class="form-permissions"><div class="section-title"><strong>可见表格 · Sichtbare Formulare</strong><span class="muted">勾选允许显示的表格</span></div><div class="form-grid">${FORMS.map(f => `<label class="form-option"><input type="checkbox" data-form="${f.id}" ${forms.includes(f.id) ? 'checked' : ''}><span>${esc(f.de)}<small>${esc(f.zh)}</small></span></label>`).join('')}</div></div>
          <div class="save-row"><button class="primary" data-save-perms="${encodeURIComponent(e.email)}">保存权限 · Rechte speichern</button></div>
        </div>
      </section>`; }).join('') || '<div class="empty-state">Noch keine freigegebenen E-Mail-Adressen. · 暂无授权邮箱。</div>'}</div>`;
  const addEmail=async()=>{const button=$('#emailAdd');const email=$('#emailNew').value.trim();if(!email||button.disabled)return;
    button.disabled=true;try{await api('/api/admin/emails',{method:'POST',body:{email}});await viewEmails()}catch(e){alert(e.message)}finally{button.disabled=false}};
  $('#emailAdd').addEventListener('click',addEmail);
  $('#emailNew').addEventListener('keydown',e=>{if(e.key==='Enter'){e.preventDefault();addEmail()}});
  document.querySelectorAll('[data-email-off],[data-email-on]').forEach((b) => b.addEventListener('click', async () => {
    const email = decodeURIComponent(b.dataset.emailOff || b.dataset.emailOn); const active = !!b.dataset.emailOn;
    if (!active && !confirm('E-Mail deaktivieren? Zugehörige Geräte verlieren sofort die Synchronisierung. · 停用邮箱？关联设备将立即失去同步权限。')) return;
    await api(`/api/admin/emails/${encodeURIComponent(email)}/status`, { method: 'POST', body: { active } }); viewEmails();
  }));
  document.querySelectorAll('[data-email-del]').forEach((b) => b.addEventListener('click', async () => {
    const email = decodeURIComponent(b.dataset.emailDel); if (!confirm(`E-Mail ${email} löschen? Zugehörige Geräte werden gesperrt. · 确定删除并停用关联设备？`)) return;
    await api(`/api/admin/emails/${encodeURIComponent(email)}`, { method: 'DELETE' }); viewEmails();
  }));
  document.querySelectorAll('[data-test-mode]').forEach((cb) => cb.addEventListener('change', () => {
    const card = cb.closest('.email-card');
    const email = card.querySelector('.email-identity strong').textContent.trim();
    if (!cb.checked && card.dataset.testMode === '1') {
      const typed = prompt(`结束测试阶段需要完整输入邮箱地址：\n${email}`);
      if (typed !== email) {
        cb.checked = true;
        card.dataset.confirmEmail = '';
        alert('邮箱不完全一致，测试阶段保持开启。· E-Mail stimmt nicht exakt überein.');
        return;
      }
      card.dataset.confirmEmail = typed;
    } else if (cb.checked) {
      card.dataset.confirmEmail = '';
    }
  }));
  document.querySelectorAll('[data-save-perms]').forEach((b) => b.addEventListener('click', async () => {
    const card = b.closest('.email-card');
    const canView = !!card.querySelector('[data-perm="can_view"]').checked;
    const canFill = !!card.querySelector('[data-perm="can_fill"]').checked;
    const canEdit = !!card.querySelector('[data-perm="can_edit"]').checked;
    const canManageForms = !!card.querySelector('[data-perm="can_manage_forms"]').checked;
    const testMode = !!card.querySelector('[data-test-mode]').checked;
    const confirmEmail = card.dataset.confirmEmail || '';
    const visibleForms = [...card.querySelectorAll('[data-form]:checked')].map(x => x.dataset.form);
    b.disabled = true; b.textContent = 'Speichern… · 保存中';
    try { await api(`/api/admin/emails/${b.dataset.savePerms}/permissions`, { method: 'POST', body: { canView, canFill, canEdit, canManageForms, visibleForms, testMode, confirmEmail } }); viewEmails(); }
    catch (e) { b.disabled = false; b.textContent = '保存权限 · Rechte speichern'; alert(e.message); }
  }));
}

async function viewDevices() {
  const { devices } = await api('/api/admin/devices');
  $('#view').innerHTML = `
    <h2>Geräte · 设备</h2>
    <p class="muted">Neue Geräte erst nach Prüfung der Geräte-ID freigeben. · 核对设备 ID 后批准新设备。</p>
    <table><thead><tr><th>Gerät · 设备</th><th>E-Mail</th><th>Aktiviert</th><th>Zuletzt aktiv</th><th>Status</th><th></th></tr></thead><tbody>${
      devices.map((d) => `<tr><td>${esc(d.name)}<br><small class="muted">${esc(d.id)}</small></td><td>${esc(d.email || '–')}</td><td>${fmtDT(d.created_at)}</td><td>${d.last_seen ? fmtDT(d.last_seen) : '–'}</td><td><span class="status-pill ${d.revoked?'is-off':d.approved?'is-active':'is-pending'}">${d.revoked?'gesperrt · 已停用':d.approved?'aktiv · 已批准':'Wartet · 待批准'}</span></td><td>${d.revoked ? '' : !d.approved ? `<button data-approve="${esc(d.id)}">Freigeben · 批准</button> <button class="danger" data-rev="${esc(d.id)}">Ablehnen · 拒绝</button>` : `<button data-hd="${esc(d.id)}" data-allowed="${d.homedrop_allowed ? 0 : 1}">${d.homedrop_allowed ? "HomeDrop entziehen · 撤销接入" : "HomeDrop erlauben · 允许接入"}</button> <button class="danger" data-rev="${d.id}">Sperren · 停用</button>`}</td></tr>`).join('') || '<tr><td colspan="6" class="muted">Noch keine Geräte. · 暂无设备。</td></tr>'
    }</tbody></table>`;
  document.querySelectorAll('[data-approve]').forEach(b=>b.onclick=async()=>{
    if(!confirm('Geräte-ID am tatsächlichen Handy prüfen. · 确认本人手机上的设备 ID 后批准？'))return;
    try{await api('/api/admin/devices/'+b.dataset.approve+'/approve',{method:'POST'});viewDevices()}catch(e){alert(e.message)}
  });
  document.querySelectorAll('[data-hd]').forEach(b=>b.onclick=async()=>{
    const allowed=b.dataset.allowed==='1';
    if(!confirm(allowed?'Geräte-ID am Handy prüfen und HomeDrop freigeben? · 核对手机设备 ID 后授权？':'HomeDrop-Zugriff sperren? HomeDrop-Token danach zwingend rotieren. · 撤销接入后必须在 HomeDrop 轮换 Token。'))return;
    try{await api('/api/admin/homedrop/devices/'+b.dataset.hd,{method:'PUT',body:{allowed}});viewDevices()}catch(e){alert(e.message)}
  });
  document.querySelectorAll('[data-rev]').forEach((b) => b.addEventListener('click', async () => {
    if (!confirm('Gerät sperren? Es kann dann nicht mehr synchronisieren. · 停用该设备？之后它无法再同步。')) return;
    if(b.disabled)return;b.disabled=true;try{await api(`/api/admin/devices/${b.dataset.rev}/revoke`, { method: 'POST' });await viewDevices()}catch(e){alert(e.message)}finally{b.disabled=false}
  }));
}

async function viewHomeDrop(){
  const cfg=await api('/api/admin/homedrop/config');
  const logs=await api('/api/admin/homedrop/logs');
  if(state.tab!=='homedrop')return;
  $('#view').innerHTML=`<h2>HomeDrop · 文档传输</h2>
  <form id="hdConfig" class="card">
   <label>Server (HTTPS)<input id="hdBase" type="url" required value="${esc(cfg.baseUrl)}" placeholder="https://drop.example.com"></label>
   <label>Application ID<input id="hdApp" required value="${esc(cfg.applicationId)}"></label>
   <label>API Token<input id="hdToken" type="password" autocomplete="new-password" placeholder="${cfg.tokenConfigured?'Gespeichert · 已配置':'Token'}"></label>
   ${cfg.rotationRequired?'<p id="hdRotation" class="warn">Token zuerst in HomeDrop rotieren und hier speichern. · 请先在 HomeDrop 轮换凭证，再保存新凭证；授权设备将自动同步。</p>':''}
   <div id="hdMigration" hidden><label><input id="hdConfirmMigration" type="checkbox" style="width:auto;min-height:0"> Altes Token widerrufen / 已确认旧凭证撤销，或旧服务已停用</label><label>Admin-Passwort · 管理员密码<input id="hdMigrationPassword" type="password" autocomplete="current-password"></label><p class="warn">Bei nicht erreichbarem Altserver ist die Sperre nicht technisch überprüfbar. · 旧服务不可达时无法由系统验证，需管理员确认。</p></div>
   <p class="muted">Nur bei Änderung eingeben; Geräte unter Geräte freigeben. · 修改时才输入；在设备页授权手机。</p>
   <div class="bar"><label>Datum · 日期<select id="hdDate"><option>yy-MM-dd</option><option>yyyy-MM-dd</option><option>dd-MM-yy</option></select></label>
   <label>Trennzeichen · 分隔符<select id="hdSep"><option>_</option><option>-</option></select></label>
   <label>Reihenfolge · 顺序<select id="hdOrder"><option value="date-supplier-type">Datum – Lieferant – Beleg</option><option value="supplier-date-type">Lieferant – Datum – Beleg</option><option value="supplier-type-date">Lieferant – Beleg – Datum</option></select></label>
   <label>PDF lokal behalten · 本地保留<select id="hdKeep"><option value="0">Unbegrenzt · 永久</option><option value="30">30 Tage</option><option value="90">90 Tage</option><option value="365">365 Tage</option></select></label></div>
   <p id="hdPreview"></p><div class="actions"><button type="submit" class="primary">Speichern · 保存</button><button type="button" class="ghost" id="hdTest">Verbindung testen · 测试连接</button></div><p id="hdMessage" role="status"></p>
  </form><h3>Upload-Protokoll · 上传日志</h3><p class="muted">30 Tage · ${logs.lastSync?'Zuletzt synchronisiert: '+fmtDT(logs.lastSync):'Noch keine Daten · 暂无记录'}</p>
  <div style="overflow:auto"><table><thead><tr><th>Datei · 文件</th><th>Zeit · 时间</th><th>Status</th><th>Grund · 原因</th></tr></thead><tbody>${logs.logs.map(l=>`<tr><td>${esc(l.name)}</td><td>${fmtDT(l.time)}</td><td>${l.result==='uploaded'?'Server-Zwischenspeicher · 服务器已暂存':'Fehler · 失败'}</td><td>${esc(l.reason||'–')}</td></tr>`).join('')||'<tr><td colspan="4">Keine Einträge · 暂无记录</td></tr>'}</tbody></table></div>`;
  $('#hdDate').value=cfg.naming.date;$('#hdSep').value=cfg.naming.separator;$('#hdOrder').value=cfg.naming.order;
  if(![0,30,90,365].includes(cfg.keepDays)){const o=document.createElement('option');o.value=String(cfg.keepDays);o.textContent=cfg.keepDays+' Tage';$('#hdKeep').append(o)}
  $('#hdKeep').value=String(cfg.keepDays);
  const naming=()=>({date:$('#hdDate').value,separator:$('#hdSep').value,order:$('#hdOrder').value});
  const preview=()=>{const n=naming();const d=new Date();const date=n.date==='dd-MM-yy'?`${pad(d.getDate())}-${pad(d.getMonth()+1)}-${String(d.getFullYear()).slice(-2)}`:`${n.date==='yy-MM-dd'?String(d.getFullYear()).slice(-2):d.getFullYear()}-${pad(d.getMonth()+1)}-${pad(d.getDate())}`;$('#hdPreview').textContent=n.order.split('-').map(x=>({date,supplier:'METRO',type:'LS-123456'})[x]).join(n.separator)+'.pdf'};
  ['hdDate','hdSep','hdOrder'].forEach(id=>$('#'+id).onchange=preview);preview();
  const form=$('#hdConfig'), msg=$('#hdMessage');
  const base=()=>$('#hdBase').value.trim().replace(/\/+$/,'');
  const app=()=>$('#hdApp').value.trim();
  const migration=()=>{
    const moving=cfg.tokenConfigured&&(base()!==cfg.baseUrl||app()!==cfg.applicationId);
    $('#hdMigration').hidden=!moving;
    return moving;
  };
  form.oninput=()=>{migration();msg.textContent=''};
  migration();
  async function run(action){
    if(form.inert)return;
    form.inert=true;
    try{await action()}catch(err){msg.textContent=err.message}
    finally{form.inert=false}
  }
  form.onsubmit=e=>{
    e.preventDefault();
    run(async()=>{
      const moving=migration();
      const body={baseUrl:base(),applicationId:app(),token:$('#hdToken').value,naming:naming(),
        keepDays:Number($('#hdKeep').value),migrationConfirmed:moving&&$('#hdConfirmMigration').checked,
        adminPassword:moving?$('#hdMigrationPassword').value:''};
      const saved=await api('/api/admin/homedrop/config',{method:'PUT',body});
      if(saved.ok!==true)throw Error('Speichern nicht bestätigt · 保存未确认');
      if(!form.isConnected)return;
      cfg.baseUrl=$('#hdBase').value=new URL(body.baseUrl).origin;
      cfg.applicationId=$('#hdApp').value=body.applicationId;
      cfg.updatedAt=saved.updatedAt;
      cfg.tokenConfigured=true;
      $('#hdToken').value=$('#hdMigrationPassword').value='';
      $('#hdConfirmMigration').checked=false;
      $('#hdRotation')?.remove();
      migration();
      msg.textContent='Gespeichert · 已保存';
    });
  };
  $('#hdTest').onclick=()=>run(async()=>{
    if(!cfg.tokenConfigured||migration()||$('#hdToken').value.trim()){
      msg.textContent='Zuerst speichern · 请先保存连接配置';
      return;
    }
    msg.textContent='Prüfe… · 检测中';
    const result=await api('/api/admin/homedrop/test',{method:'POST',hdVersion:cfg.updatedAt});
    if(result.ok!==true)throw Error('Ungültige Antwort · 后台响应无效');
    msg.textContent='Verbindung OK · 连接正常';
  });
}

async function viewTemplates(){
  const {templates}=await api('/api/admin/templates');
  if(state.tab!=='templates')return;
  const suppliers=new Map(), formats=new Map();
  function add(map,key,value){
    if(!map.has(key))map.set(key,new Set());
    map.get(key).add(value);
  }
  for(const t of templates.filter(t=>!['deleted','disabled'].includes(t.status))){
    add(suppliers,t.issuer,t.supplier.toLowerCase());
    add(formats,t.issuer+'|'+t.kind,t.prefix+'|'+t.digits);
  }
  const labels={enabled:'Aktiv · 已启用',disabled:'Inaktiv · 已停用',deleted:'Gelöscht · 已删除',auto:'Automatisch · 自动'};
  const actions={enabled:'Aktivieren · 启用',disabled:'Deaktivieren · 停用',reset:'Zurücksetzen · 重置',deleted:'Löschen · 删除'};
  const rows=templates.map((t,i)=>{
    const conflict=!['deleted','disabled'].includes(t.status) &&
      (suppliers.get(t.issuer)?.size>1 || formats.get(t.issuer+'|'+t.kind)?.size>1);
    const buttons=t.status==='deleted'?'':Object.entries(actions).filter(([k])=>k!==t.status)
      .map(([k,label])=>'<button class="'+(k==='deleted'?'danger':'ghost')+'" data-index="'+esc(i)+'" data-status="'+esc(k)+'">'+esc(label)+'</button>').join(' ');
    const badge=t.active?'is-active':t.status==='auto'?'is-pending':'is-off';
    return '<tr><td>'+esc(t.supplier)+(conflict?'<br><span class="status-pill is-off">Konflikt · 冲突</span>':'')+
      '</td><td>'+esc(t.issuer)+'</td><td>'+esc(t.kind)+'</td><td>'+esc(t.prefix)+'</td><td>'+esc(t.digits)+
      '</td><td>'+esc(t.votes)+'</td><td><span class="status-pill '+badge+'">'+esc(labels[t.status])+
      (t.status==='auto'?(t.active?' ✓':' · 待确认'):'')+'</span></td><td>'+esc(fmtDT(t.updated_at))+'</td><td>'+buttons+'</td></tr>';
  });
  $('#view').innerHTML='<h2>Vorlagen · 学习模板</h2>'+
    '<p class="muted">Automatisch ab 3 verschiedenen Belegnummern. · 自动规则需 3 个不同单号。停用后可重新启用，删除后保留标记。</p>'+
    '<table id="templates"><thead><tr><th>Lieferant · 供应商</th><th>Kennung · 标识</th><th>RN/LS</th><th>Präfix · 前缀</th>'+
    '<th>Stellen · 位数</th><th>Bestätigungen · 确认次数</th><th>Status · 状态</th><th>Aktualisiert · 更新时间</th><th>Aktionen · 操作</th></tr></thead>'+
    '<tbody>'+(rows.join('')||'<tr><td colspan="9" class="muted">Keine Vorlagen · 暂无模板</td></tr>')+'</tbody></table>';
  const grid=$('#templates');
  grid.onclick=async event=>{
    const button=event.target.closest('button[data-status]');
    if(!button || grid.inert)return;
    const t=templates[Number(button.dataset.index)],status=button.dataset.status;
    if(status==='reset' && !confirm(t.supplier+' · '+t.kind+'\nAlle Stimmen löschen und auf Automatik zurücksetzen? · 确认清除全部投票并恢复自动学习？'))return;
    if(status==='deleted' && !confirm(t.supplier+' · '+t.kind+'\nDauerhaft sperren? · 确认删除并永久阻止相同规则重新启用？'))return;
    grid.inert=true;
    try{
      const result=await api('/api/admin/templates/'+encodeURIComponent(t.id)+'/status',{method:'POST',body:{status,updated_at:t.updated_at}});
      if(result.ok!==true)throw Error('Keine Bestätigung · 操作未确认');
      if(grid.isConnected)await viewTemplates();
    }catch(e){alert(e.message)}finally{grid.inert=false}
  };
}

const VIEWS = { templates:viewTemplates, entries: viewEntries, lists: viewLists, archive: viewArchive, export: viewExport, emails: viewEmails, devices: viewDevices, homedrop: viewHomeDrop };

function openTab(tab) {
  state.tab = tab;
  document.querySelectorAll('#tabs button').forEach((b) => b.classList.toggle('active', b.dataset.tab === tab));
  Promise.resolve(VIEWS[tab]()).catch((e) => { $('#view').innerHTML = `<p class="err">${esc(e.message)}</p>`; });
}

document.querySelectorAll('#tabs button').forEach((b) => b.addEventListener('click', () => openTab(b.dataset.tab)));
$('#logout').addEventListener('click', async () => { await api('/api/logout', { method: 'POST' }).catch(() => {}); showLogin(); });
$('#loginForm').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  $('#loginErr').textContent = '';
  try {
    await api('/api/login', { method: 'POST', body: { password: $('#pw').value } });
    $('#pw').value = '';
    showApp();
    openTab('entries');
  } catch (e) { $('#loginErr').textContent = e.message; }
});

api('/api/admin/me').then(() => { showApp(); openTab('entries'); }).catch(() => showLogin());

// Design theme only; all existing API operations above remain real.
const themeToggle=$('#themeToggle');
function theme(dark){document.body.classList.toggle('dark',dark);themeToggle.setAttribute('aria-pressed',String(dark));try{localStorage.setItem('nf-admin-theme',dark?'dark':'light')}catch{}}
try{const saved=localStorage.getItem('nf-admin-theme');if(saved===null){document.body.classList.toggle('dark',matchMedia('(prefers-color-scheme: dark)').matches);themeToggle.setAttribute('aria-pressed',String(document.body.classList.contains('dark')));matchMedia('(prefers-color-scheme: dark)').addEventListener('change',e=>{if(localStorage.getItem('nf-admin-theme')===null){document.body.classList.toggle('dark',e.matches);themeToggle.setAttribute('aria-pressed',String(e.matches))}})}else theme(saved==='dark')}catch{theme(false)}
themeToggle.addEventListener('click',()=>theme(!document.body.classList.contains('dark')));
