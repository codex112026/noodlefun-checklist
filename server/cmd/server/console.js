"use strict";
const $=id=>document.getElementById(id), txt=(id,v)=>$(id).textContent=v;
const on=(id,fn)=>$(id).onclick=fn;
function node(type,v,cls=""){const n=document.createElement(type);n.className=cls;if(v!=null)n.textContent=v;return n}
function button(label,fn,cls){let b=node('button',label,cls);b.onclick=fn;return b}
// Clipboard APIs may be absent or denied even on HTTPS. Keep an accessible manual path.
async function copyField(field,status){
 field.focus();field.select();field.setSelectionRange?.(0,field.value.length)
 try{if(typeof navigator.clipboard?.writeText!=='function')throw Error('clipboard unavailable')
 await navigator.clipboard.writeText(field.value);status.textContent='已复制，请妥善保管。'}
 catch{status.textContent='已选中全部内容，请按 Ctrl+C 或长按选择「复制」。'}
}
function httpsRequired(){notice('此操作涉及敏感凭证，必须使用 HTTPS 管理后台。请打开外网 HTTPS 地址后重试。')}
function notice(s){txt('toast',s);$('toast').style.display='block';clearTimeout(notice.timer);notice.timer=setTimeout(()=>$('toast').style.display='none',5000)}
function ask(title,body,fn){
 txt('ok','确认');txt('mt',title);$('mb').replaceChildren(body);$('ok').disabled=false;
 on('ok',async()=>{const invalid=$('mb').querySelector(':invalid');if(invalid){invalid.reportValidity?.();return}if(!$('ok').disabled){ $('ok').disabled=true;try{await fn();$('modal').close()}catch(e){alert(e.message)}finally{$('ok').disabled=false}}});$('modal').showModal()
}
on('cancel',()=>$('modal').close());
// Only the active dialog's single-line input submits on Enter; IME composition,
// multiline inputs, disabled confirmation and Escape retain normal behavior.
$('modal').addEventListener('keydown',e=>{
 if(e.key==='Enter'&&!e.isComposing&&e.keyCode!==229&&e.target instanceof HTMLInputElement&&!['checkbox','radio','button','submit','file'].includes(e.target.type)&&!$('ok').disabled){e.preventDefault();$('ok').click()}
});
function submit(path,fields={}){
 const form=node('form');form.method='post';form.action='/admin/'+path;
 for(const [name,value] of Object.entries({...fields,csrf:data.CSRF})){const i=node('input');i.type='hidden';i.name=name;i.value=value;form.append(i)}
 document.body.append(form);form.submit();form.remove()
}
async function request(path,body){
 const r=await fetch('/admin/'+path,{redirect:'error',cache:'no-store',method:body?'POST':'GET',body,headers:{'X-CSRF-Token':data.CSRF}});
 if(!r.ok)throw Error((await r.text()).slice(0,200)||'请求失败');return r.json()
}
on('exit',()=>submit('logout'));function menu(open){
 $('nav').classList.toggle('open',open)
 $('navshade').classList.toggle('open',open)
 $('menuToggle').setAttribute('aria-expanded',String(open))
 $('menuToggle').setAttribute('aria-label',open?'关闭菜单':'打开菜单')
}
on('menuToggle',()=>menu(!$('nav').classList.contains('open')))
on('navshade',()=>menu(false))
document.addEventListener('keydown',e=>{if(e.key==='Escape'&&$('nav').classList.contains('open')){menu(false);$('menuToggle').focus()}})
matchMedia('(max-width:750px)').addEventListener('change',()=>menu(false))
$('nav').addEventListener('focusout',e=>{if(e.relatedTarget&&!$('nav').contains(e.relatedTarget)&&e.relatedTarget!==$('menuToggle'))menu(false)})

const pages=[...document.querySelectorAll('section')];
for(const p of pages)$('nav').append(button(p.querySelector('h2').textContent,()=>{menu(false);location.hash=p.id}))
$('nav').append(button('退出登录',()=>submit('logout'),'mobile-logout'))
function show(){menu(false);const id=pages.find(p=>'#'+p.id===location.hash)?.id||'overview';
 pages.forEach((p,i)=>{const a=p.id===id;p.classList.toggle('active',a);$('nav').children[i].classList.toggle('active',a);if(a)txt('crumb',p.querySelector('h2').textContent)})
 if(id==='files')files();window.scrollTo(0,0)}
function stats(id,obj){$(id).replaceChildren(...Object.entries(obj).map(([label,count])=>{let c=node('div',label,'card');c.append(node('b',count));return c}))}
stats('overviewStats',{'待取件':data.AwaitingPickup,'已取件':data.Collected,'待接收':data.Pending,'已送达':data.Completed,'已过期':data.Expired,'已移除':data.Removed})
function table(id,rows,actions){
 if(!rows?.length){txt(id,'暂无符合条件的传输');return}
 const files=id==='filetable';
 const t=node('table'),h=node('tr');for(const text of ['文件名',...(files?['发送','接收']:['来源','发送 → 接收']),'状态',...(files?['留存/期限']:['日期','内容 / 期限']),...(actions?['操作']:[])])h.append(node('th',text));const body=node('tbody');t.createTHead().append(h);t.append(body)
 for(const x of rows){let r=node('tr');body.append(r);let name=node('td',x.Name);const source=[x.Source,x.Kind].filter(Boolean).join(' · ')
 const ext=files && /^.+\.([^.]+)$/u.exec(x.Name||'')
 const meta=files?[x.Size,ext?ext[1].toUpperCase():'其他',(x.Created||'').slice(2,16)]:[x.Size,x.Type]
 name.append(node('br'),node('small',meta.filter(Boolean).join(' · ')));r.append(name)
 const parties=files?[x.Kind==='应用文件'?'—':(x.Sender||'—'),x.Kind==='网页取件'?'网页取件':(x.Recipient||'—')]:[source,x.Sender+' → '+x.Recipient]
 for(const v of [...parties,x.StatusZh])r.append(node('td',v))
 const until=x.RetainUntil==='—'?x.Expires:x.RetainUntil
 if(files){
   const cell=node('td'),kept=x.Payload==='有文件'
   if(kept||x.Payload==='无文件')cell.append(node('span',kept?'是':'否',kept?'kept':'removed'), ' · '+(kept?until:'已删除'))
   else cell.textContent=x.Payload||'—'
   r.append(cell)
 }else r.append(node('td',x.Created),node('td',x.Payload+(until==='—'?'':' · '+until)))
 if(actions){let a=node('td');r.append(a);let p='transfers/'+encodeURIComponent(x.ID)
 if(x.Downloadable)a.append(button('下载',()=>location.assign('/admin/'+p+'/download')))
 if(x.Deletable)a.append(button(x.Status==='removed'?'删除记录':'删除',()=>ask('确认删除',x.Name+' · '+(x.Status==='removed'?'永久删除历史记录':'将删除内容，保留历史。此操作不可撤销。'),()=>submit(p+'/delete',{confirm:'yes',mode:x.Status==='removed'?'record':'payload'})),'danger'))
 }
 Array.from(r.children).forEach((cell,i)=>cell.dataset.label=h.children[i].textContent)
 }$(id).replaceChildren(t)
}
table('recent',data.Rows,false)
const filters=['q','status','kind','source','deviceq','from','to'];let page=1,seq=0;
async function files(){updateFileFilterUI();let n=++seq;const params=new URLSearchParams({page})
 filters.forEach(k=>params.set(k,$(k).value))
 try{const d=await request('files?'+params);if(n!==seq)return;page=d.page;txt('count','共 '+d.total+' 条');txt('pageinfo',page+' / '+d.pages);$('prev').disabled=page===1;$('next').disabled=page>=d.pages;table('filetable',d.rows,true)}
 catch(e){if(n===seq){txt('count',e.message);txt('filetable','')}}}
for(const k of filters)$(k).oninput=()=>{page=1;files()}
on('prev',()=>{page--;files()});on('next',()=>{page++;files()});
const from=$('from'),to=$('to'),dateAnchor=data.Today
function before(n){return new Date(Date.parse(dateAnchor+'T00:00:00Z')-86400000*n).toISOString().slice(0,10)}
const dateOptions=[['all','全部时间','',''],['today','今天',dateAnchor,dateAnchor],['yesterday','昨天',before(1),before(1)],['week','最近7天',before(6),dateAnchor],['month30','最近30天',before(29),dateAnchor],['thismonth','本月',dateAnchor.slice(0,8)+'01',dateAnchor],['custom','自定义','','']];
let appliedDateMode='all',draftDateMode='all',draftStart='',draftEnd='';
const dateDialog=$('dateDialog');
function toggleFileFilters(){let shown=$('fileExtra').hidden;$('fileExtra').hidden=!shown;$('moreFilter').setAttribute('aria-expanded',String(shown));$('moreFilter').querySelector('.filter-arrow').textContent=shown?'⌃':'⌄'}
function describeRange(a,b){if(!a&&!b)return '全部时间';if(a===b)return a;if(a&&b)return a+' 至 '+b;return a?'自 '+a:'截至 '+b}
function updateFileFilterUI(){let keys=['status','kind','source','deviceq'];let active=keys.filter(k=>$(k).value.trim());let total=active.length+Number(!!(from.value||to.value));$('filterCount').hidden=!total;$('filterCount').textContent=total;const label=dateOptions.find(x=>x[0]===appliedDateMode)?.[1];$('dateFilterLabel').textContent=appliedDateMode==='custom'?describeRange(from.value,to.value):(label||'全部时间');$('dateFilterButton').classList.toggle('is-filtered',!!(from.value||to.value));$('dateFilterButton').title=describeRange(from.value,to.value);$('resetFileFilters').disabled=!filters.some(k=>$(k).value);let wrap=$('filterSummary');wrap.replaceChildren();let names={status:'状态',kind:'类型',source:'来源',deviceq:'设备'};for(let k of active){let chip=document.createElement('button');chip.className='filter-chip';chip.type='button';chip.setAttribute('aria-label','移除'+names[k]+'筛选');let label=document.createElement('span');label.textContent=names[k]+'：'+$(k).value;let close=document.createElement('b');close.textContent='×';close.setAttribute('aria-hidden','true');chip.append(label,close);chip.onclick=()=>{$(k).value='';page=1;files()};wrap.append(chip)}if(from.value||to.value){let chip=document.createElement('button');chip.className='filter-chip';chip.type='button';chip.textContent='时间：'+$('dateFilterLabel').textContent+' ×';chip.setAttribute('aria-label','移除时间筛选');chip.onclick=()=>{from.value='';to.value='';appliedDateMode='all';page=1;files()};wrap.append(chip)}wrap.hidden=!total}
function openDateFilter(){draftDateMode=appliedDateMode;draftStart=from.value;draftEnd=to.value;drawDateDraft();dateDialog.showModal()}
function selectDatePreset(mode){draftDateMode=mode;let option=dateOptions.find(x=>x[0]===mode);if(mode!=='custom'){draftStart=option[2];draftEnd=option[3]}drawDateDraft()}
function drawDateDraft(){$('datePresets').replaceChildren(...dateOptions.map(([id,label])=>{
 const b=button(label,()=>selectDatePreset(id),draftDateMode===id?'selected':'')
 b.setAttribute('aria-pressed',String(draftDateMode===id))
 return b
}));$('dateCustom').hidden=draftDateMode!=='custom';$('draftFrom').value=draftStart;$('draftTo').value=draftEnd;updateDateDraftPreview()}
function editDateDraft(){draftStart=$('draftFrom').value;draftEnd=$('draftTo').value;updateDateDraftPreview()}
function updateDateDraftPreview(){const invalid=!!(draftStart&&draftEnd&&draftStart>draftEnd);$('dateDraftLabel').textContent='所选范围：'+describeRange(draftStart,draftEnd);$('dateError').textContent=invalid?'开始日期不能晚于结束日期。':'';$('applyDateButton').disabled=invalid}
function applyDateFilter(){if(draftStart&&draftEnd&&draftStart>draftEnd)return;from.value=draftStart;to.value=draftEnd;appliedDateMode=!draftStart&&!draftEnd?'all':draftDateMode;page=1;files();dateDialog.close()}
on('moreFilter',toggleFileFilters)
on('resetFileFilters',()=>{filters.forEach(k=>$(k).value='');appliedDateMode='all';page=1;files()})
on('dateFilterButton',openDateFilter)
on('applyDateButton',applyDateFilter)
$('draftFrom').oninput=$('draftTo').oninput=editDateDraft
dateDialog.querySelectorAll('.date-close,.date-actions button:not(.primary)').forEach(b=>b.onclick=()=>dateDialog.close())
dateDialog.addEventListener('click',e=>{if(e.target===dateDialog){const r=dateDialog.getBoundingClientRect();if(e.clientY<r.top||e.clientX<r.left||e.clientY>r.bottom||e.clientX>r.right)dateDialog.close()}})

const devices=data.Devices||[]
function deviceCounts(){
 const counts={'设备总数':devices.length,'在线':0,'省电待机':0,'离线':0,'待审批':0}
 devices.forEach(d=>{const key=d.PendingApproval?'待审批':d.Status;counts[key]=(counts[key]||0)+1})
 stats('deviceStats',counts)
}
deviceCounts()
async function pollDevices(){
 if(document.hidden||!$('devices').classList.contains('active')||pollDevices.busy||$('modal').open)return
 pollDevices.busy=true
 try{
  const fresh=await request('devices/presence')
  for(const d of devices){
   const row=fresh.find(v=>v.ShortID===d.ShortID)
   if(row)Object.assign(d,{Status:row.Status,Online:row.Online,LastSeen:row.LastSeen,PendingApproval:row.PendingApproval})
   else Object.assign(d,{Status:'已移除',Online:false,PendingApproval:false})
  }
 }catch{for(const d of devices){d.Status='状态未知';d.Online=false}}
 finally{pollDevices.busy=false;deviceCounts();renderDevices()}
}
setInterval(pollDevices,10000)
document.addEventListener('visibilitychange',pollDevices)
function renderDevices(){
 txt('devlist','')
 for(const d of devices){const status=d.PendingApproval?'待审批':d.Status
 if(($('ds').value&&$('ds').value!==status)||!(d.Name+' '+d.ShortID).toLowerCase().includes($('dq').value.trim().toLowerCase()))continue
 const box=node('div',null,'card'),h=node('h3',d.Name+' ');h.append(node('small',d.Platform+' · '+d.ShortID+' '),node('span',status,d.Online?'green':'amber'));box.append(h)
 if(d.DuplicateName)box.append(node('p','历史重名，请核对 ID 并在设备上改名','amber'))
 for(const line of ['注册 '+d.RegisteredAt+' · 最后活动 '+d.LastSeen,'发送链接 '+d.PairedWith,'被链接 '+d.LinkedBy])box.append(node('p',line))
 const device=d.ShortID
 function action(label,path,fields={},danger=false){box.append(button(label,()=>ask(label,d.Name+' · '+device+'。操作将变更设备权限，请确认设备名称和 ID。',()=>submit('devices/'+path,{device,...fields})),danger?'danger':''))}
 if(d.PendingApproval){action('批准','approval',{decision:'approve'});action('拒绝','approval',{decision:'reject'},true)}
 else{box.append(button('在线恢复身份',()=>{if(!data.SecureTransport){httpsRequired();return}if(typeof globalThis.crypto?.getRandomValues!=='function'){notice('当前浏览器无法安全生成请求标识，请使用支持 Web Crypto 的 HTTPS 浏览器。');return}const operation=Array.from(crypto.getRandomValues(new Uint8Array(16)),b=>b.toString(16).padStart(2,'0')).join('');const p=node('div',d.Name+' · '+device+'。旧凭证立即失效。仅通过 HTTPS 操作，请再次输入管理员密码。'),pwd=node('input');pwd.type='password';pwd.required=true;pwd.autocomplete='current-password';p.append(pwd);ask('在线恢复身份',p,()=>submit('devices/recover',{device,password:pwd.value,confirm:'yes',operation}))}))
 box.append(button('注销设备',()=>ask('确认删除设备？',d.Name+' · '+device+'。注销将删除设备，立即撤销凭证、链接及接收角色。再次使用必须重新注册。待送达文件保留，不会自动交给新设备。建议先完成传输。',()=>submit('devices/revoke',{device,confirm:'yes'})),'danger'))
 const detail=node('details');detail.append(node('summary','停机恢复命令'),node('code','/app/homedrop-server recover-device '+device+' --server-stopped'),node('p','先备份并停服。输出仅写入权限受限文件，不要记录凭证。'));box.append(detail)}
 $('devlist').append(box)}
 if(!$('devlist').children.length)txt('devlist','暂无匹配设备')
}
$('dq').oninput=$('ds').onchange=renderDevices;renderDevices()
window.onhashchange=show;show();if(data.Flash)notice(data.Flash)
for(const [platform,id] of [['Android','apkfiles'],['Windows','winfiles']]){
 $(id).onchange=()=>txt(id+'names',Array.from($(id).files,x=>x.name).join(' · ')||'尚未选择文件')
 on('verify'+platform,async()=>{
 const form=new FormData();for(const f of $(id).files)form.append('files',f)
 const path='updates/import/'+platform.toLowerCase()
 try{txt('importresult','正在验证…');const r=await request(path,form)
 const desc=platform+' '+r.version+' · SHA-256 '+r.sha256;txt('importresult','验证通过 '+desc)
 ask('确认发布',node('code',desc),async()=>{await request(path+'?publish='+r.batch,new URLSearchParams());location.reload()})
 }catch(e){txt('importresult',e.message)}})
}
$('sync').disabled=!data.GitHubOK;on('sync',()=>submit('updates/sync'))
async function health(){
 try{const d=await request('maintenance'),c=d.config
 txt('health','运行中 · '+c.version+' · 已用 '+d.used+' · 上传 '+d.uploads+' · 待收 '+d.pending+(d.capacityWarning?' · 可用配额不足 10%，请检查存储':'')+(d.durabilityRisk?' · 目录同步失败，已暂停清理':''))
 txt('settings','有效值（默认值）\n在线窗口 '+c.onlineSeconds+' 秒（55）\n待收 / 记录 '+c.pendingHours+' / '+c.recordHours+' 小时（336 / 720）\n取件 / 下载后 '+c.pickupHours+' / '+c.afterDownloadHours+' 小时（24 / 24）\n总额 / 分块 '+c.maxBytes+' / '+c.chunkBytes+' 字节（20 GiB / 8 MiB）\n设备审批 '+(c.approval?'开启':'关闭')+'（关闭）')
 }catch(e){txt('health','服务状态不可用')}}
on('export',()=>location.assign('/admin/config'))
on('clean',async()=>{try{const {preview:p}=await request('maintenance');ask('清理预览',p.count+' 个文件 · '+p.size+'，到期历史 '+p.records+' 条。待收及留存期内内容受保护。',async()=>{await request('cleanup',new URLSearchParams({confirm:'yes',revision:p.revision}));location.reload()})}catch(e){notice(e.message)}})
on('helpRestore',()=>notice('完整恢复必须停机。验证后切换目录，保留原数据供回滚。'))
on('restartHelp',()=>notice('请先等待活动任务结束，备份数据，再由部署端重启并核对健康状态。'))
function logPath(){return 'logs?'+new URLSearchParams({from:$('logFrom').value,to:$('logTo').value,level:$('level').value==='全部'?'':$('level').value})}
const logDialog=$('logDialog')
let logRequest
function canFilterLogs(){
 const from=$('logFrom'),to=$('logTo')
 return from.validity.valid && to.validity.valid && (!from.value||!to.value||from.value<=to.value)
}
async function loadLogs(){
 if(!logDialog.open)return
 logRequest?.abort()
 $('logDownload').disabled=true
 txt('logs','')
 if(!canFilterLogs()){
   txt('logCount','日期范围无效')
   txt('logs','请选择有效日期，开始日期不能晚于结束日期。')
   return
 }
 const controller=new AbortController()
 logRequest=controller
 txt('logCount','正在读取…')
 try{
   const r=await fetch('/admin/'+logPath(),{cache:'no-store',redirect:'error',signal:controller.signal})
   if(!r.ok||!r.headers.get('content-type')?.startsWith('text/plain'))throw Error()
   const body=await r.text()
   if(controller.signal.aborted||!logDialog.open)return
   const count=body.match(/^\d{4}-\d{2}-\d{2} /gm)?.length||0
   txt('logCount','共 '+count+' 条')
   txt('logs',body)
   $('logs').scrollTop=0
   $('logDownload').disabled=!count
 }catch{
   if(controller.signal.aborted||!logDialog.open)return
   txt('logCount','读取失败')
   txt('logs','日志暂不可用，请检查登录状态或在部署端查看。')
 }
}
on('openLogs',()=>{logDialog.showModal();loadLogs()})
on('closeLogs',()=>logDialog.close())
logDialog.addEventListener('close',()=>{
 logRequest?.abort()
 txt('logs','')
 txt('logCount','')
 $('logDownload').disabled=true
})
logDialog.addEventListener('click',e=>{
 if(e.target!==logDialog)return
 const b=logDialog.getBoundingClientRect()
 if(e.clientX<b.left||e.clientX>b.right||e.clientY<b.top||e.clientY>b.bottom)logDialog.close()
})
for(const k of ['logFrom','logTo','level'])$(k).oninput=loadLogs
on('logRefresh',loadLogs)
on('logReset',()=>{$('logFrom').value='';$('logTo').value='';$('level').selectedIndex=0;loadLogs()})
on('logDownload',()=>{if(canFilterLogs()&&!$('logDownload').disabled)location.assign('/admin/'+logPath()+'&download=1')})
function maintenance(){
 if(location.hash==='#maintenance')health()
 else if(logDialog.open)logDialog.close()
}
window.addEventListener('hashchange',maintenance);maintenance()
let revision
function choices(id,target){
 const select=$(id);select.replaceChildren(new Option('未绑定',''))
 for(const d of devices)if(!d.PendingApproval)select.add(new Option(d.Name+' · '+d.ShortID,d.ShortID))
 select.value=target
}
function showCredential(secret){
 const d=node('dialog',null,'credential-dialog'),title=node('h3','应用凭证 · 仅显示一次'),v=node('textarea'),status=node('p','请安全保存凭证。关闭后不能再次查看。','copy-status'),actions=node('div',null,'dialog-actions')
 v.value=secret;v.readOnly=true;v.rows=3;v.autocomplete='off';v.spellcheck=false;v.setAttribute('aria-label','应用凭证');status.setAttribute('role','status')
 actions.append(button('复制',()=>copyField(v,status)),button('完成',()=>d.close(),'primary'))
 d.append(title,v,status,actions)
 d.addEventListener('close',()=>{v.value='';d.remove();location.reload()});document.body.append(d);d.showModal()
}
async function saveApp(action,values){
 const r=await request('integration',new URLSearchParams({action,confirm:'yes',revision,...values}))
 revision=r.revision
 if(r.credential)showCredential(r.credential);else location.reload()
}
function change(action,title,values={},reauth=false){
 if(reauth&&!data.SecureTransport){httpsRequired();return}
 const body=node('div',title),pwd=node('input');pwd.type='password';pwd.placeholder='管理员密码';pwd.autocomplete='current-password'
 if(reauth){pwd.required=true;const label=node('label','管理员密码');label.className='app-target';label.append(pwd);body.append(label)}
 let idInput=null
 if(action==='delete'){const idLabel=node('label','输入完整 Application ID 确认：'+values.app);idInput=node('input');idInput.required=true;idInput.autocomplete='off';idLabel.className='app-target';idLabel.append(idInput);body.append(idLabel)}
 ask('确认操作',body,async()=>{if(idInput&&idInput.value!==values.app)throw Error('应用 ID 不一致');try{await saveApp(action,{...values,password:pwd.value,...(idInput?{confirmID:idInput.value}:{})})}finally{pwd.value=''}})
}
function editApplication(app){
 const body=node('div',null,'app-edit');
 const field=(title,value)=>{const label=node('label',title),input=node('input');input.value=value;input.required=true;label.append(input);body.append(label);return input}
 const id=field('Application ID',app?.id||'');id.pattern='[a-z][a-z0-9_-]{0,47}';id.readOnly=!!app
 const name=field('应用名称',app?.name||'');name.maxLength=100
 const keep=field('保留天数（0 = 永久）',String(app?.keepDays??30));keep.type='number';keep.min='0';keep.max='3650';keep.step='1'
 const label=node('label','启用','check-label'),enabled=node('input');enabled.type='checkbox';enabled.checked=app?.enabled??true;label.append(enabled);body.append(label)
 ask(app?'编辑应用':'添加应用',body,()=>saveApp(app?'edit':'add',{app:id.value,name:name.value,keepDays:keep.value,enabled:String(enabled.checked)}))
}
on('addApp',()=>editApplication(null))
async function integration(){
 const d=await request('integration');revision=d.revision
 $('apps').replaceChildren()
 for(const a of d.applications){
  const c=node('div',null,'card app-card'),title=node('h3',a.name),target=node('select'),label=node('label','接收设备','app-target'),actions=node('div',null,'app-actions')
  target.setAttribute('aria-label','接收设备');target.add(new Option('未绑定',''))
  for(const dev of devices)if(!dev.PendingApproval)target.add(new Option(dev.Name+' · '+dev.ShortID,dev.ShortID))
  target.value=a.target||''
  label.append(target)
  c.append(title,node('small',a.id+' · '+(a.enabled?'已启用':'已停用')+' · '+(a.hasCredential?'凭证已配置':'未配置凭证')),node('p',a.keepDays?'确认后保留 '+a.keepDays+' 天':'永久保留'),label,actions)
  actions.append(button('保存绑定',()=>change('bind','未领取任务转移，在途暂停核对。',{app:a.id,device:target.value})),
   button('编辑',()=>editApplication(a)),
   button(a.hasCredential?'轮换凭证':'生成凭证',()=>change('rotate','旧凭证立即失效，新凭证仅显示一次。',{app:a.id},true)),
   button('撤销凭证',()=>change('revoke','撤销后应用无法上传和查询，已保存文件不删除。',{app:a.id},true),'danger'),
   button('删除应用',()=>change('delete','撤销凭证、解除绑定并移除应用。已确认文件及历史记录保留；存在未确认任务时禁止删除。',{app:a.id},true),'danger'))
  $('apps').append(c)
  if(![...$('source').options].some(o=>o.value===a.name))$('source').add(new Option(a.name))
 }
 if(!d.applications.length)$('apps').append(node('p','尚未添加应用'))
 $('appReview').hidden=!d.jobs.length
 $('review').replaceChildren()
 for(const j of d.jobs){
  const el=node('div',null,'app-review-row'),actions=node('div',null,'app-actions');el.append(node('span',j.Name+' · '+j.Target),actions)
  actions.append(button('核对后转移',()=>change('redispatch','已核对原设备确实没有保存文件，按当前绑定重投？',{id:j.ID,checked:'not-saved'})))
  actions.append(button('恢复原设备回执',()=>change('reconcile','需重新绑定原设备，仅允许它重新确认。',{id:j.ID})))
  $('review').append(el)
 }
}
integration().catch(()=>notice('应用接入配置读取失败，请刷新'))
let planRevision
function week(){$('week').hidden=false;$('week').style.display=$('bcycle').value==='每周'?'flex':'none'}
$('bcycle').onchange=week
async function backup(){
 const d=await request('backup'),p=d.plan
 choices('btarget',d.device);planRevision=d.revision;$('ben').checked=p.Enabled
 $('bcycle').value=!p.Clock||p.Weekday<0?'每天':'每周';$('day').value=Math.max(0,p.Weekday);week()
 $('btime').value=p.Clock||'03:00';$('bkeep').value=p.Keep||7;$('zone').value=p.Zone||'Europe/Vienna'
 keyStatus(d.keyID)
 txt('bsummary',(p.Enabled?'下次运行 '+new Date(p.Next).toLocaleString():'计划未启用')+' · '+(p.Last||'暂无执行结果')+(p.Failures?' · 重试 '+new Date(p.Retry).toLocaleString():''))
 txt('bjob',d.jobs.length?'':'暂无备份任务')
 for(const j of d.jobs.sort((a,b)=>b.Created.localeCompare(a.Created))){
 const row=node('details');row.append(node('summary',j.Name+' · '+({delivered:'已确认',waiting:'等待设备',downloading:'下载中',review:'须在集成页核对',retry:'等待重试'}[j.State])),node('p','接收设备 '+j.Target),node('code','SHA-256 '+j.SHA256));$('bjob').append(row)}
}
on('saveBackup',()=>{const v={enabled:$('ben').checked,day:$('bcycle').value==='每天'?-1:$('day').value,clock:$('btime').value,zone:$('zone').value,keep:$('bkeep').value,device:$('btarget').value,revision:planRevision,confirm:'yes'}
 ask('保存计划','授权所选设备接收加密备份。更换目标会暂停在途任务。',async()=>{await request('backup',new URLSearchParams(v));location.reload()})})
on('runBackup',()=>ask('立即备份','按已保存的接收设备生成加密快照，等待设备回执。',async()=>{await request('backup',new URLSearchParams({action:'run',confirm:'yes'}));await backup()}))
on('refresh',()=>backup().catch(e=>notice(e.message)))
$('restorefile').onchange=()=>txt('restorename',$('restorefile').files[0]?.name||'尚未选择文件')
on('check',async()=>{const f=$('restorefile').files[0];if(!f)return notice('请先选择加密备份')
 try{const h=await request('backup/preview',f.slice(0,16384));txt('restorestatus',h.version+' · 格式 '+h.format+' · '+h.created+' · '+(h.sameKey?'公钥匹配':'公钥未匹配')+' · '+h.status)}catch(e){txt('restorestatus',e.message)}})
on('steps',()=>ask('停机恢复说明','停止所有进程 → 保存当前数据 → 核实独立摘要和离线私钥 → verify-backup 隔离验证 → restore 切换 → 检查身份、链接与任务 → 必要时 rollback。此页不执行恢复。',()=>{}))
backup().catch(e=>notice(e.message))

function keyStatus(id){
 txt('keyState',id?'公钥已配置':'未配置有效备份公钥')
 $('keyState').className=id?'green':'amber'
 txt('keyID',id?'公钥指纹 SHA-256 '+id:'未配置，请先离线生成密钥')
}
function guide(title,steps){
 const container=node('div',null,'key-guide'),ol=node('ol')
 for(const step of steps)ol.append(node('li',step))
 container.append(ol)
 ask(title,container,()=>{})
 if(title==='生成备份密钥'){
    const label=node('label'), check=node('input')
    check.type='checkbox';check.id='keyConfirm'
    label.append(check,' 我已了解，丢失私钥将无法解密对应备份。')
    container.append(label)
    txt('ok','查看配置步骤')
    $('ok').disabled=true
    check.onchange=()=>$('ok').disabled=!check.checked
    on('ok',()=>{if(check.checked){$('modal').close();$('installKey').click()}})
 }else{
    txt('ok','检查公钥状态')
    on('ok',()=>{$('modal').close();$('verifyKey').click()})
 }
}
on('generateKey',()=>guide('生成备份密钥',[
 '在可信的离线电脑上运行交付包里的 backup-keygen 工具。网页不会接触私钥。',
 '执行 ./backup-keygen homedrop-keys（Windows 使用 .\\backup-keygen.exe homedrop-keys）。目标目录必须尚不存在。',
 '将 backup-private.pem 离线保存在加密介质，另存安全副本。保留工具显示的 SHA-256 公钥指纹。',
 '只将 backup-public.pem 交给部署端。旧备份仍需原私钥，请勿覆盖。'
]))
on('installKey',()=>guide('配置备份公钥',[
 '只复制 backup-public.pem 到 Compose 目录的 keys 子目录。不要将整个密钥目录复制到服务器。',
 '确认只读挂载 ./keys 到 /app/keys，且服务可读 backup-public.pem。自定义部署请核对 HOMEDROP_BACKUP_PUBLIC_KEY。',
 '点击检查公钥，与离线工具的 SHA-256 指纹逐位比对。启用计划前先验证一份备份能离线恢复。'
]))
on('verifyKey',async()=>{
 try{const d=await request('backup');keyStatus(d.keyID);notice(d.keyID?'已重新读取，请与离线指纹核对':'未找到有效 RSA 公钥')}
 catch(e){$('keyState').className='amber';txt('keyState','公钥检查失败');txt('keyID','');notice(e.message)}
})

function storageBytes(n){if(!Number.isFinite(n))return '—';const units=['B','KB','MB','GB','TB','PB'];let i=0;while(n>=1024&&i<units.length-1){n/=1024;i++}return n.toFixed(i?1:0)+' '+units[i]}
async function pollStorage(){
 if(document.hidden)return;
 try{
  const v=await request('storage');txt('storageAvailable',v.known?storageBytes(v.available):'无法读取');txt('storageLimit',v.limit?'上限 '+storageBytes(v.limit):v.known?'无配额 · '+storageBytes(v.effectiveCapacity):'无配额 · 磁盘限制');txt('storageUse',v.known?v.percent+'%':'—')
  if(v.known)$('storageBar').value=v.percent;else $('storageBar').removeAttribute('value');
  $('storageBar').title='已用 / 已预留 '+storageBytes(v.used)+(v.known?' · 有效容量 '+storageBytes(v.effectiveCapacity):'');
  $('storageBar').closest('.storage-nav').classList.toggle('low',v.warning);
  $('storageWarning').hidden=v.known&&!v.warning;txt('storageWarning',v.warning?'存储空间不足':v.known?'':'磁盘可用空间未知');
 }catch(e){txt('storageAvailable','无法读取');txt('storageUse','—');$('storageBar').removeAttribute('value');$('storageWarning').hidden=false;txt('storageWarning','容量读取失败')}
}
pollStorage();setInterval(pollStorage,15000);document.addEventListener('visibilitychange',()=>{if(!document.hidden)pollStorage()});
