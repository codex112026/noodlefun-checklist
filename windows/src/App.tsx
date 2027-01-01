import { recordShortcut } from "./shortcut";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { invoke } from "@tauri-apps/api/core";
import { open } from "@tauri-apps/plugin-dialog";
import { load } from "@tauri-apps/plugin-store";
import { listen } from "@tauri-apps/api/event";
import { getVersion } from "@tauri-apps/api/app";
import { getCurrentWebview } from "@tauri-apps/api/webview";
import { businessAllowed, verifiedRegistry, routeVerified, revalidateTargets, type RegistryDevice } from "./sendPolicy";
import { deniedIdentity, directoryLabel, directoryState, identityLabel, initializationReady, readEvidence, serverDenied, type Evidence, type IdentityState } from "./initialization";

const SETTINGS_FILE = "settings.json";
const DEFAULT_SERVER = "https://drop.lotus-vienna.com";

import {TransferView,when,type Item} from "./TransferView"
type Page="home"|"devices"|"transfer"|"settings"
type Integration={context:boolean;key:string;webKey:string;hotkeys:boolean;normal:string;web:string;dropEnabled:boolean;error?:string|null}
type AppGrant={id:string;name:string}
type AppRoots=Record<string,string>
const EMPTY_APP_ROOTS:AppRoots={}
const roleOf=(id:string)=>id==="checklist"?"checklist":"app:"+id
const categoryValid=(id:string)=>/^[a-z][a-z0-9_-]{0,47}$/.test(id)
type Grants={applications:AppGrant[];checklist:boolean;backup:boolean;backupKeep:number;items:TransferRecord[];pending:number;error?:string}
const locked:Grants={applications:[],checklist:false,backup:false,backupKeep:0,items:[],pending:0}
type Incoming={serial:number;paths:string[];intent:string;targets:string[]}
type Selection={data:Incoming;peers:RegistryDevice[];ids:string[];owner:string}
const spaces=['普通文件','Checklist 单据','Server 备份'],directoryKeys=['receiveDirectory','checklistDirectory','backupDirectory']
const pages:Record<Page,string>={home:'首页',devices:'设备',transfer:'传输',settings:'设置'}
function Modal({children,close}:{children:ReactNode;close:()=>void}){
 const ref=useRef<HTMLDialogElement>(null)
 useEffect(()=>{const d=ref.current!;d.showModal();return()=>d.close()},[])
 return <dialog ref={ref} onCancel={e=>{e.preventDefault();close()}}>{children}</dialog>
}
function Toggle({title,on,toggle}:{title:string;on:boolean;toggle:(v:boolean)=>void}){
 return <label className="row line">{title}<span className="spacer"/><input type="checkbox" checked={on} onChange={e=>toggle(e.currentTarget.checked)}/></label>
}
function AllSwitch({ids,selected,change,disabled=false}:{ids:string[];selected:string[];change:(ids:string[])=>void;disabled?:boolean}){
 const all=ids.length>0&&ids.every(id=>selected.includes(id))
 return <label className="all-switch">全选<input type="checkbox" role="switch" aria-label="全选" disabled={disabled||!ids.length} checked={all} onChange={e=>change(e.currentTarget.checked?ids:[])}/><span aria-hidden="true"/></label>
}
function NavIcon({page}:{page:Page}){
 const paths={home:"M3 10 12 3l9 7v11h-6v-8H9v8H3z",devices:"M3 5h13v11H3z M9 16v4 M5 20h8 M19 9h3v11h-3z",transfer:"M3 7h17m-4-4 4 4-4 4M21 17H4m4-4-4 4 4 4",settings:"M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z M12 2v3m0 14v3M2 12h3m14 0h3M5 5l2 2m10 10 2 2M19 5l-2 2M7 17l-2 2"}
 return <svg className="nav-icon" width="21" height="21" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={paths[page]}/></svg>
}
type TransferRecord = {
  role?:string; id: string; name: string; size: number; sender: string;
  status: "downloading" | "committing" | "done" | "error";
  received: number; path?: string | null; error?: string | null; updatedAt: number;
};
type ReceiverSnapshot = { running:boolean;checkedAt:number; items: TransferRecord[]; error?: string | null; usingLan?: boolean };

type DeviceInfo = { name: string; deviceId: string };
type Identity = { name: string; deviceId: string; paired: boolean; pendingApproval?: boolean; peer?: DeviceInfo | null };
type RegisteredDevice=RegistryDevice
type SendRecord = {
  peer?:string;createdAt?:number;id: number; name: string; size: number; sent: number;
  status: "uploading" | "waiting" | "delivered" | "expired" | "removed" | "error";
  error?: string | null; updatedAt: number;
  target: "device" | "web"; pickupCode?: string | null; canRetry: boolean;
};
type SenderSnapshot = { items: SendRecord[] };


function formatCode(code: string) {
  return code.length === 8 ? `${code.slice(0, 4)}-${code.slice(4)}` : code;
}

function describeSend(r: SendRecord) {
  switch (r.status) {
    case "uploading": {
      const pct = r.size > 0 ? Math.min(100, Math.floor((r.sent / r.size) * 100)) : 0;
      return `上传中 ${pct}%（${formatSize(r.sent)} / ${formatSize(r.size)}），网络中断会自动续传`;
    }
    case "waiting": return r.target === "web" ? "已上传，等待对方在网页上取件" : "已上传，等待对方设备接收";
    case "delivered": return r.target === "web" ? "已被取走" : "对方已接收";
    case "expired": return "已过期：对方一直没有接收，文件已从服务器删除";
    case "removed": return "已被管理员从服务器移除";
    default: return `失败：${r.error ?? "未知错误"}`;
  }
}

function formatSize(n: number) {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  if (n < 1024 * 1024 * 1024) return `${(n / 1024 / 1024).toFixed(1)} MB`;
  return `${(n / 1024 / 1024 / 1024).toFixed(2)} GB`;
}

function describeRecord(r: TransferRecord) {
  if (r.status === "downloading") {
    const pct = r.size > 0 ? Math.min(100, Math.floor((r.received / r.size) * 100)) : 0;
    return `接收中 ${pct}%（${formatSize(r.received)} / ${formatSize(r.size)}）`;
  }
  if (r.status === "committing") return "正在安全保存并确认接收，请勿移动文件";
  if (r.status === "error") return `失败：${r.error ?? "未知错误"}，将自动重试`;
  return r.error ? `已保存到 ${r.path ?? ""}（${r.error}）` : `已保存到 ${r.path ?? ""}`;
}

function historyStatusLabel(status: string) {
  const labels: Record<string, string> = {uploading:"上传中",waiting:"等待接收",pending:"等待接收",downloading:"接收中",committing:"正在保存",done:"已接收",completed:"已完成",delivered:"已送达",expired:"已过期",removed:"已移除",error:"失败"};
  return labels[status] ?? status;
}

// Keep blur, the next focus, and Save ordered even when IPC takes more than one frame.
let keyChange=Promise.resolve()
function changeKeys(task:()=>Promise<void>,failed:(e:unknown)=>void){
  keyChange=keyChange.then(task).catch(failed)
}
function ShortcutField({title,value,other,save,failed}:{title:string,value:string,other:string,save:(v:string)=>void,failed:(e:unknown)=>void}){
  const [active,setActive]=useState(false)
  const [error,setError]=useState('')
  const recording=useRef(false)
  function stop(){
    if(!recording.current)return
    recording.current=false
    changeKeys(()=>invoke<void>('record_hotkey',{enabled:false}),failed)
  }
  function close(){stop();setActive(false)}
  function openRecorder(){
    if(recording.current)return
    recording.current=true
    setError('')
    changeKeys(async()=>{
      await invoke<void>('record_hotkey',{enabled:true})
      if(recording.current)setActive(true)
    },err=>{stop();failed(err)})
  }
  useEffect(()=>{
    function blur(){if(recording.current)close()}
    window.addEventListener('blur',blur)
    return ()=>{window.removeEventListener('blur',blur);stop()}
  },[])
  return <>
    <div className="row line" style={{paddingBlock:12}}>{title}<span className="spacer"/>
      <button type="button" aria-haspopup="dialog" aria-label={title} style={{minWidth:160}} onClick={openRecorder}>{value||'未设置'}</button>
    </div>
    {active&&<Modal close={close}><div style={{padding:12,minWidth:300}} onKeyDownCapture={e=>{
      if(e.key==='Tab')return
      e.preventDefault();e.stopPropagation()
      const result=recordShortcut(e.nativeEvent,other)
      if(result.error){setError(result.error);return}
      if(result.value!==undefined)save(result.value)
      if(result.cancel||result.value!==undefined)close()
    }}>
      <h2>{title}</h2><p>请按下快捷键</p>
      <small>Esc 取消 · Backspace 或 Delete 清除</small>
      {error&&<p role="alert">{error}</p>}
      <div style={{marginTop:20}}><button type="button" onClick={close}>取消</button></div>
    </div></Modal>}
  </>
}

export default function App() {
  const [page,setPage] = useState<Page>("home");
  const [base, setBase] = useState(DEFAULT_SERVER);
  const [name, setName] = useState("Windows PC");
  const [token, setToken] = useState("");
  const [status, setStatus] = useState("正在读取设备身份…");
  const [autoStart, setAutoStart] = useState(false);
  const [settingsReady, setSettingsReady] = useState(false);
  const [busy, setBusy] = useState(false);
  const [recoveryToken, setRecoveryToken] = useState("");
  const [lanUrl, setLanUrl] = useState("");
  const [actualConnection,setActualConnection]=useState<{base:string;isLan:boolean;origin:string;local:string}|null>(null)
  const connection=actualConnection?.origin===base&&actualConnection.local===lanUrl?actualConnection:null
  const connectionLabel=connection?(connection.isLan?'内网':'外网'):'未连接'

  const [appVersion, setAppVersion] = useState("");
  const [autoUpdate, setAutoUpdate] = useState(true);
  const [updateInfo, setUpdateInfo] = useState<{ version: string; notes?: string | null } | null>(null);
  const [updateMsg, setUpdateMsg] = useState("");
  const [updateBusy, setUpdateBusy] = useState(false);
  const [me, setMe] = useState<Identity | null>(null);
  const [devices, setDevices] = useState<RegisteredDevice[]>([]);
  const [devicesLoading, setDevicesLoading] = useState(false);
  const [devicesError, setDevicesError] = useState<string | null>(null);
  const [devicesUpdatedAt, setDevicesUpdatedAt] = useState<number | null>(null);
  const [deviceActionBusy, setDeviceActionBusy] = useState(false);

  const [roots,setRoots]=useState(['','',''])
  const [appScopes,setAppScopes]=useState<Record<string,AppRoots>>({})
  const [categoryDraft,setCategoryDraft]=useState<Record<string,string>>({})
  const [prefs,setPrefs]=useState({silent:true,hideClose:true,notify:true,notifyName:true})
  const [integration,setIntegration]=useState<Integration|null>(null)
  const [grants,setGrants]=useState<Grants>(locked)
  const [chosen,setChosen]=useState<string[]>([]),[results,setResults]=useState<string[]>([])
  const [selection,setSelection]=useState<Selection|null>(null)
  const [sending,setSending]=useState(false),[tip,setTip]=useState('')
  const [theme,mode]=useState(()=>{try{const m=JSON.parse(localStorage.getItem('hd-theme-23')||'{}').mode;return ['light','dark','system'].includes(m)?m:'system'}catch{return 'system'}})
  const [connected,setConnected]=useState(false)
  const [authState,setAuthState]=useState<IdentityState>("checking")
  const [serverReachable,setServerReachable]=useState<boolean|null>(null)
  const proof=useRef<{scope:string; value:Evidence|null}>({scope:"",value:null})
  const [lastId,setLastId]=useState("")
  // A non-secret hash scopes remembered evidence to the exact server/credential. It never grants access.
  async function evidenceScope(server:string,auth:string){
    if(!auth)return ""
    try{
      const data=await crypto.subtle.digest("SHA-256",new TextEncoder().encode(server+"\0"+auth))
      return "hd-identity-r5-"+Array.from(new Uint8Array(data),v=>v.toString(16).padStart(2,"0")).join("")
    }catch{return ""}
  }
  function rememberEvidence(scope:string,value:Evidence){
    proof.current={scope,value};setLastId(value.id)
    if(scope)try{localStorage.setItem(scope,JSON.stringify(value))}catch{}
  }
  const [draft,setDraft]=useState(DEFAULT_SERVER)
  const [draftLan,setDraftLan]=useState('')
  const lanWarning=draft.startsWith('https://')&&draftLan.trim().startsWith('http://')?'HTTP 内网地址仅保存为参考，不传输设备 Token。请配置可信 HTTPS 内网地址，否则使用外网。':'';
  const [folderOK,setFolderOK]=useState(false)
  const [folderIssue,setFolderIssue]=useState('正在检查普通文件接收目录')
  const autoFolder=useRef(false),manualFolder=useRef(false)
  const [configured,setConfigured]=useState(false)
  const [removed,hide]=useState<string[]>([])
  const [recovery,showRecovery]=useState(false)
  const [health,setHealth]=useState('')
  const [active,setActive]=useState(false)
  const [lastChecked,setChecked]=useState(0)
  const [error,setError]=useState('')
  const [renameDraft,editName]=useState<string|null>(null)
  const [renameError,showRenameError]=useState('')
  const [dialogError,showDialogError]=useState('')
  const [inbox,setInbox]=useState<TransferRecord[]>([])
  const [jobs,setJobs]=useState<SendRecord[]>([])
  const identity=useRef({token,base,lanUrl,id:me?.deviceId})
  identity.current={token,base,lanUrl,id:me?.deviceId}
  const connectedUser=authState==="authorized"&&!!token&&!!me?.deviceId&&!me.pendingApproval
  const dirState=directoryState(configured,roots[0],folderOK)
  const businessReady=initializationReady(authState,dirState)&&businessAllowed(folderOK,connectedUser,connected)
  const businessRef=useRef(businessReady)
  businessRef.current=businessReady
  
  const allowed=[true,grants.checklist,grants.backup]
  const others=devices.filter(d=>!d.isSelf)
  useEffect(()=>{setChosen(prev=>prev.filter(id=>devices.some(d=>!d.isSelf&&d.deviceId===id)))},[devices])
  const refreshRef=useRef<()=>void>(()=>{})
  const pendingRef=useRef(false)
  const failed=(e:unknown)=>setTip(String(e))
  const statusText=businessReady?'正常使用':identityLabel[authState]
  const serverKey=base+'|'+(me?.deviceId??'')
  const appRoots=connectedUser?(appScopes[serverKey]??EMPTY_APP_ROOTS):EMPTY_APP_ROOTS
  const historyKey='homeDrop.hidden.r5.'+serverKey
  function go(p:Page){setPage(businessReady?p:"settings");window.scrollTo(0,0)}
  function showPaths(){go('settings');requestAnimationFrame(()=>document.getElementById('directories')?.scrollIntoView())}
  function action(cmd:string,args?:Record<string,unknown>){return invoke(cmd,args).catch(failed)}
  async function storeValues(values:Record<string,unknown>){
    const store=await load(SETTINGS_FILE,{autoSave:false,defaults:{}})
    for(const [k,v] of Object.entries(values))await store.set(k,v)
    await store.save()
  }
  async function preference(key:keyof typeof prefs,v:boolean){try{await storeValues({[key]:v});setPrefs(p=>({...p,[key]:v}))}catch(e){failed(e)}}
  useEffect(()=>{
    const mq=matchMedia('(prefers-color-scheme: dark)')
    const update=()=>document.documentElement.dataset.dark=String(theme==='dark'||(theme==='system'&&mq.matches))
    update();mq.addEventListener('change',update)
    localStorage.setItem('hd-theme-23',JSON.stringify({mode:theme}))
    return ()=>mq.removeEventListener('change',update)
  },[theme])
  useEffect(()=>{if(!tip)return;const t=setTimeout(()=>setTip(''),6500);return()=>clearTimeout(t)},[tip])
  useEffect(()=>{try{hide(JSON.parse(localStorage.getItem(historyKey)||'[]'))}catch{hide([])}},[historyKey])
  async function fetchJson(url:string,auth:string,init:RequestInit={}){
    const start=Date.now()
    const routed=url.startsWith(base+'/api/')
    const route=async(force:boolean,failed?:string)=>routed?await invoke<string>('resolve_endpoint',{server:base,lan:lanUrl,force,failed})+url.slice(base.length):url
    const send=(address:string)=>{if(!address.startsWith('https://'))throw new Error('设备 API 必须使用可信 HTTPS');return fetch(address,{...init,cache:'no-store',redirect:'error',signal:AbortSignal.timeout(15000),headers:{...(auth?{Authorization:'Bearer '+auth}:{}),Accept:'application/json',...init.headers}})}
    const endpoint=await route(false)
    let response:Response
    try{response=await send(endpoint)}catch(e){
      if(routed && (!init.method||init.method==='GET') && Date.now()-start<25000){
        const previous=endpoint.slice(0,endpoint.length-url.slice(base.length).length)
        const next=await route(true,previous!==base?previous:undefined);if(next===endpoint)throw e;response=await send(next)
      }else{if(routed)void invoke('resolve_endpoint',{server:base,lan:lanUrl,force:true}).catch(()=>{});throw e}
    }
    if(!response.ok){
      if(response.status===409)throw new Error('设备名称重复或状态已改变，请检查后再试')
      if(response.status===401||response.status===403){
        let body:unknown=null;try{body=await response.json()}catch{}
        if(serverDenied(response.status,body)){const e=new Error('设备凭证未获服务器认可');e.name='DeviceAuthorizationError';throw e}
      }
      throw new Error('Server HTTP '+response.status)
    }
    return response.status===204?{}:response.json()
  }
  async function validateIdentity(server:string,auth:string){
    const v=await fetchJson(server+'/api/v1/devices/me',auth)
    if(!v.deviceId||!v.name)throw new Error('无法核实设备身份')
    return v as Identity
  }
  const lock=useRef(false)
  useEffect(()=>{
    let stopped=false
    async function init(){
      const s=await load(SETTINGS_FILE,{autoSave:false,defaults:{}})
      const saved=await s.entries<unknown>()
      const raw=Object.fromEntries(saved)
      const str=(k:string)=>typeof raw[k]==='string'?(raw[k] as string).trim():''
      const url=(str('serverUrl')||DEFAULT_SERVER).replace(/\/+$/,'')
      const a=await invoke<string>('get_device_token')
      if(stopped)return
      setBase(url);setDraft(url);setToken(a);setName(str('deviceName')||'Windows PC')
      setDraftLan(str('lanUrl'));setLanUrl(str('lanUrl'))
      setAutoStart(raw.autoStart===true);setAutoUpdate(raw.autoUpdate!==false)
      setPrefs({silent:raw.silent!==false,hideClose:raw.hideClose!==false,notify:raw.notify!==false,notifyName:raw.notifyName!==false})
      setRoots([str('receiveDirectory'),str('checklistDirectory'),str('backupDirectory')])
      if(raw.applicationDirectoryScopes&&typeof raw.applicationDirectoryScopes==='object'&&!Array.isArray(raw.applicationDirectoryScopes))setAppScopes(raw.applicationDirectoryScopes as Record<string,AppRoots>)
      setSettingsReady(true)
      setAuthState(a?'checking':'unregistered');setStatus(a?'正在验证设备身份':'请注册本机或恢复已有设备');if(!a)void invoke('reveal_main')
      void invoke<Integration>('get_integration').then(setIntegration).catch(failed)
      void getVersion().then(setAppVersion)
    }
    init().catch(e=>{if(!stopped){setStatus('读取凭证或设置失败，请重新启动');failed(e)}})
    return()=>{stopped=true}
  },[])
  useEffect(()=>{
    if(!settingsReady)return
    let disposed=false
    setConfigured(false);setFolderOK(false)
    invoke('configure_receiver',{server:base,roots,appRoots,lan:lanUrl,device:connectedUser?me?.deviceId:''})
      .then(()=>{if(!disposed){setConfigured(true);setFolderOK(true);setFolderIssue("")}}).catch(e=>{if(!disposed){setFolderIssue(String(e));setConfigured(true);void invoke("reveal_main")}})
    return()=>{disposed=true}
  },[settingsReady,token,base,roots,appRoots,lanUrl,me?.deviceId,connectedUser])
  useEffect(()=>{
    if(!configured||!connectedUser||roots[0]||!(grants.checklist||grants.backup||grants.applications.length)||autoFolder.current||manualFolder.current)return
    autoFolder.current=true
    const saved=identity.current
    invoke<string>('default_directory').then(async path=>{
      if(manualFolder.current||identity.current.token!==saved.token||identity.current.id!==saved.id)return
      await storeValues({receiveDirectory:path})
      setRoots(prev=>prev[0]?prev:[path,prev[1],prev[2]])
      setTip('已设置普通接收目录 · '+path)
    }).catch(failed)
  },[configured,connectedUser,roots,grants.checklist,grants.backup,grants.applications.length])
  useEffect(()=>{
    if(!configured||!roots[0])return
    let cancelled=false
    const check=()=>invoke('validate_directories',{roots,index:0}).then(()=>{if(!cancelled&&!folderOK)setRoots([...roots])}).catch(e=>{if(!cancelled){setFolderIssue(String(e));setFolderOK(false)}})
    const t=setInterval(check,60000)
    window.addEventListener('focus',check)
    return()=>{cancelled=true;window.removeEventListener('focus',check);clearInterval(t)}
  },[roots,configured,folderOK])
  async function registry(){
    if(!token||!me?.deviceId||me.pendingApproval)throw new Error('请先连接并批准本机')
    const data=await fetchJson(base+'/api/v1/devices',token)
    const list=verifiedRegistry(data.items,me.deviceId)
    if(identity.current.token!==token||identity.current.base!==base)throw new Error('设备身份已变化')
    setDevices(list);setDevicesUpdatedAt(Date.now());setDevicesError(null)
    return list
  }
  async function refresh(){
    if(!settingsReady||lock.current)return
    lock.current=true;setDevicesLoading(true)
    const current=()=>identity.current.token===token&&identity.current.base===base&&identity.current.lanUrl===lanUrl
    let scope=""
    try{
      // Native TLS request reports the actual connected socket (rather than the configured URL
      // or a receiver snapshot which may be stale or only reflect an attempted route).
      async function confirmed(auth:string){
        const r=await invoke<{base:string,isLan:boolean,code:number,body:any}>('check_connection',{server:base,lan:lanUrl,token:auth})
        if(!current())throw new Error('连接配置已变化')
        const valid=r.code>=200&&r.code<300&&(auth?r.body?.deviceId&&r.body?.name:r.body?.instanceId)
        const denied=!!auth&&serverDenied(r.code,r.body)
        if(valid||denied)setActualConnection({base:r.base,isLan:r.isLan,origin:base,local:lanUrl})
        if(denied){const e=new Error('设备凭证未获服务器认可');e.name='DeviceAuthorizationError';throw e}
        if(!valid)throw new Error('服务器响应无效或暂不可用')
        return r.body
      }
      if(!token){
        const h=await confirmed('')
        if(current()){setServerReachable(true);setAuthState("unregistered");setConnected(false);setHealth(h.version||"")}
        return
      }
      scope=await evidenceScope(base,token)
      if(!current())return
      if(proof.current.scope!==scope){
        let value:Evidence|null=null
        if(scope)try{value=readEvidence(localStorage.getItem(scope))}catch{}
        proof.current={scope,value}
        setLastId(value?.id||"")
      }
      const id=await confirmed(token) as Identity
      if(!current())return
      setServerReachable(true)
      if(proof.current.value?.id && proof.current.value.id!==id.deviceId){
        setAuthState("mismatch");setConnected(false);setDevices([]);setGrants(locked)
        setStatus(identityLabel.mismatch);void invoke('reveal_main');return
      }
      rememberEvidence(scope,{proof:id.pendingApproval?"pending":"authorized",id:id.deviceId})
      setMe(id);setName(id.name)
      const phase=id.pendingApproval?"pending":"authorized"
      setAuthState(phase);setConnected(!id.pendingApproval);setStatus(identityLabel[phase])
      if(id.pendingApproval){setDevices([]);setGrants(locked);void invoke('reveal_main');return}
      // List failure is not proof of withdrawal. Only devices/me decides identity.
      try{
        const data=await fetchJson(base+'/api/v1/devices',token)
        const list=verifiedRegistry(data.items,id.deviceId)
        if(current()){setDevices(list);setDevicesUpdatedAt(Date.now());setDevicesError(null)}
      }catch(e){if(current()){setDevices([]);setDevicesError(String(e))}}
    }catch(e){
      if(current()){
        setConnected(false);setDevices([]);setGrants(locked)
        if(!token){setAuthState("unregistered");setServerReachable(false);setStatus(identityLabel.unreachable)}
        else if(e instanceof Error&&e.name==="DeviceAuthorizationError"){
          const phase=deniedIdentity(proof.current.value?.proof||"unknown")
          setServerReachable(true);setAuthState(phase);setStatus(identityLabel[phase])
        }else{setServerReachable(false);setAuthState("unreachable");setStatus(identityLabel.unreachable)}
        if(!(e instanceof Error&&e.name==="DeviceAuthorizationError"))setActualConnection(null)
        setDevicesError(String(e))
      }
    }finally{lock.current=false;setDevicesLoading(false)}
  }
  useEffect(()=>{
    if(!settingsReady)return
    void refresh()
    const timer=setInterval(()=>void refresh(),10000)
    const focus=()=>void refresh()
    window.addEventListener('focus',focus)
    return()=>{clearInterval(timer);window.removeEventListener('focus',focus)}
  },[base,lanUrl,token,settingsReady])
  useEffect(()=>{
    if(!configured||!connectedUser)return
    if(base.startsWith('https://'))void invoke('bind_history_identity',{server:base,token}).catch(()=>setTip('设备历史恢复未完成，请检查连接后重试'))
    fetchJson(base+'/api/v1/health','').then(v=>setHealth(v.version||'')).catch(()=>{})
  },[configured,base,token,me?.deviceId,connectedUser])
  useEffect(()=>{
    const peers=connected?others.filter(d=>d.linked).map(d=>({id:d.deviceId,name:d.name,online:d.online,standby:d.presence==="standby"})):[]
    const linked=others.filter(d=>d.linked||d.linkedToMe).map(d=>d.name+'（'+(!connected?'状态未知':d.online?'在线':d.presence==='standby'?'省电待机':'离线')+'）');void invoke('set_drop_peers',{peers:businessReady?peers:[],linked,enabled:businessReady}).catch(failed)
  },[devices,connected,folderOK,businessReady])
  useEffect(()=>{
    let stop=false
    setJobs([]);setInbox([]);setGrants(locked)
    if(!configured||!token)return
    const snapshots=async()=>{
      const [rx,tx,g]=await Promise.all([invoke<ReceiverSnapshot>('receiver_state'),invoke<SenderSnapshot>('sender_state'),invoke<Grants>('dedicated_state')])
      if(stop)return
      setInbox(rx.items);setJobs(tx.items);setGrants(g)
      setError(rx.error||g.error||'');setActive(rx.running&&!rx.error);setChecked(rx.checkedAt*1000)
    }
    const update=()=>void snapshots().catch(e=>{if(!stop){setActive(false);setError(String(e))}})
    update()
    const t=setInterval(update,5000)
    const subs=['sender-changed','receiver-changed','roles-changed'].map(s=>listen(s,update))
    return()=>{stop=true;clearInterval(t);subs.forEach(p=>void p.then(f=>f()))}
  },[configured,base,token,connectedUser,roots])
  async function saveAddress(){
    const next=draft.trim().replace(/\/+$/,'')
    const url=new URL(next)
    if(url.protocol!=='https:'||url.username||url.password||url.search||url.hash)throw new Error('请填写不含用户名、参数或密码的 HTTPS 服务地址')
    if(token&&next!==base)throw new Error('先移除本机凭证才能切换服务器，避免把身份发送给其他服务')
    const local=draftLan.trim().replace(/\/+$/,'')
    if(local){
      const u=new URL(local)
      if(!['https:','http:'].includes(u.protocol)||!u.hostname||u.username||u.password||u.search||u.hash||local.includes('\\'))throw new Error('局域网地址格式无效')
      const host=u.hostname.toLowerCase(),parts=host.split('.'),[a,b]=parts.map(Number)
      const privateIP=parts.length===4&&parts.every(v=>/^\d+$/.test(v)&&Number(v)<=255)&&(a===10||a===127||a===192&&b===168||a===169&&b===254||a===172&&b>=16&&b<=31)
      if(u.protocol==='http:'&&!privateIP&&!/\.(local|lan|home\.arpa)$/.test(host)&&!(!host.includes('.')&&!host.includes(':')))throw new Error('HTTP 地址必须是局域网地址')
    }
    await storeValues({serverUrl:next,lanUrl:local,deviceName:name.trim()})
    if(next!==base||local!==lanUrl){setActualConnection(null);setServerReachable(null);setConnected(false)}
    setBase(next);setLanUrl(local)
    if(next===base&&local===lanUrl)await refresh()
    else if(next!==base)await fetchJson(next+'/api/v1/health','')
    setTip(local.startsWith('http://')?'HTTP 内网地址已保存；等待可信 HTTPS 内网入口':'设置已保存')
    return next
  }
  async function identify(recover:boolean){
    if(busy||!settingsReady||!name.trim())return
    if(!recover&&token)return
    setBusy(true)
    try{
      const url=await saveAddress()
      let credential=recoveryToken.trim()
      let verified:Evidence|null=null
      if(recover){
        if(!/^[a-f0-9]{64}$/.test(credential))throw new Error('恢复凭证格式无效')
        const identity=await validateIdentity(url,credential)
        if(identity.pendingApproval||((lastId||me?.deviceId)&&identity.deviceId!==(lastId||me?.deviceId)))throw new Error('凭证不属于原设备，未覆盖本机身份')
        if(token&&!confirm('已核实设备 '+identity.name+' · '+identity.deviceId+'，替换本机旧凭证？'))return
        verified={proof:'authorized',id:identity.deviceId}
      }else{
        const data=await fetchJson(url+'/api/v1/devices/register','',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({name:name.trim(),platform:'windows'})})
        credential=data.token
        if(!credential||!data.deviceId)throw new Error('未收到设备凭证')
        verified={proof:data.pendingApproval?'pending':'authorized',id:data.deviceId}
      }
      await invoke('save_device_token',{token:credential})
      const scope=await evidenceScope(url,credential)
      if(verified)rememberEvidence(scope,verified)
      setConnected(false);setAuthState(verified?.proof==="pending"?"pending":"checking");setServerReachable(true)
      setMe(null);setToken(credential);setRecoveryToken('');showRecovery(false)
      setTip(recover?'身份恢复成功':'注册请求已提交')
    }catch(e){failed(e)}finally{setBusy(false)}
  }
  async function rename(){
    const n=renameDraft?.trim();if(!n)return
    await fetchJson(base+'/api/v1/devices/me',token,{method:'PATCH',headers:{'Content-Type':'application/json'},body:JSON.stringify({name:n})})
    setName(n);await storeValues({deviceName:n});await refresh();editName(null);setTip('设备名称已更新')
  }
  async function unlinkLocal(){
    if(!confirm('清除此电脑保存的凭证？服务器中的设备和历史会保留。再次使用需要管理员提供恢复凭证。'))return
    await invoke('save_device_token',{token:''});setToken('');setMe(null);setDevices([]);setConnected(false);setAuthState('unregistered');proof.current={scope:'',value:null};setLastId('');setStatus('已移除本机凭证')
  }
  async function links(ids:string[],enable:boolean){
    if(deviceActionBusy||!ids.length||!businessReady)return
    if(!enable&&!confirm('解除所选发送链接？已排队的文件会保留。'))return
    setDeviceActionBusy(true)
    const failedIds:string[]=[],out:string[]=[]
    try{
      for(const id of ids){
        const d=others.find(d=>d.deviceId===id)
        if(!d||token!==identity.current.token)break
        try{
          if(d.linked!==enable){
            await fetchJson(base+'/api/v1/devices/'+encodeURIComponent(id)+'/link',token,{method:enable?'POST':'DELETE'})
          }
          out.push(d.name+' · '+(enable?'已链接':'已解除'))
        }catch(e){failedIds.push(id);out.push(d.name+' · 失败 '+String(e))}
      }
      setChosen(failedIds);setResults(out);await registry()
    }catch(e){failed(e)}finally{setDeviceActionBusy(false)}
  }
  async function chooseRoot(i:number){
    const path=await open({directory:true,multiple:false,title:'选择'+spaces[i]+'接收目录'})
    if(typeof path!=='string')return
    const proposed=roots.map((x,j)=>i===j?path:x)
    await invoke('validate_directories',{roots:proposed,index:i})
    if(i===0)manualFolder.current=true
    await storeValues({[directoryKeys[i]]:path});setRoots(proposed);setTip('接收目录已保存')
  }
  async function chooseAppRoot(role:string,title:string,category=""){
    if(!connectedUser||!grants.applications.some(a=>roleOf(a.id)===role))throw new Error("应用目录未授权")
    if(role==="checklist"&&!category){await chooseRoot(1);return}
    if(category&&!categoryValid(category))throw new Error("分类标识无效")
    const key=role+(category?"#"+category:""), before=identity.current
    const path=await open({directory:true,multiple:false,title:"选择 "+title+" 接收目录"})
    if(typeof path!=="string")return
    if(identity.current.token!==before.token||identity.current.id!==before.id||identity.current.base!==before.base)throw new Error("设备身份已变化")
    const proposed={...appRoots,[key]:path}
    await invoke("validate_application_directory",{roots,appRoots:proposed,key})
    if(identity.current.token!==before.token||identity.current.id!==before.id||identity.current.base!==before.base)throw new Error("设备身份已变化")
    const next={...appScopes,[serverKey]:proposed}
    await storeValues({applicationDirectoryScopes:next});setAppScopes(next);setTip("接收目录已保存")
  }
  useEffect(()=>{
    if(!businessReady&&selection&&!sending){setSelection(null);pendingRef.current=false;showDialogError("")}
  },[businessReady,selection,sending])
  const process=useRef<(data:Incoming)=>Promise<void>>(async()=>{})
  const drain=useRef<(id?:number)=>void>(()=>{})
  const busyQueue=useRef(false)
  drain.current=(id?:number)=>{
    if((id===undefined&&(!configured||!businessReady))||busyQueue.current||pendingRef.current)return
    busyQueue.current=true
    invoke<Incoming|null>('next_intent',{finished:id??null}).then(data=>{busyQueue.current=false;if(data)void process.current(data)}).catch(e=>{busyQueue.current=false;failed(e)})
  }
  function finish(data:Incoming){
    pendingRef.current=false;setSending(false);setSelection(null);showDialogError('')
    if(data.serial)drain.current(data.serial);else drain.current()
  }
  async function dispatch(data:Incoming,selected:string[],intent:string){
    if(!businessRef.current||!token||!me||me.pendingApproval||identity.current.base!==base||identity.current.token!==token||identity.current.id!==me.deviceId)throw Error('身份变化，请重新发送')
    await invoke('send_files',{server:base,paths:data.paths,device:me.deviceId,targets:selected,intent})
    setTip('已加入发送队列，请在传输页查看进度');finish(data)
  }
  process.current=async data=>{
    if(!businessReady){go("settings");setTip("请先设置普通文件目录并完成设备注册授权");return}
    if(pendingRef.current){setTip('请先完成当前发送请求');return}
    pendingRef.current=true;setSending(true)
    try{
      // Explicit destinations are checked by send_files against a fresh authenticated
      // registry before enqueue. Automatic routing still needs a list before dispatch.
      if(data.intent==='selected'||data.intent==='web'){
        await dispatch(data,data.targets,data.intent)
        return
      }
      const list=await registry()
      const route=routeVerified(list,me!.deviceId)
      if(route.kind==='choose'){
        await invoke('reveal_main');setSelection({data,peers:route.devices,ids:[],owner:serverKey});setSending(false)
      }else await dispatch(data,route.kind==='web'?[]:[route.device.deviceId],data.intent)
    }catch(e){void invoke('reveal_main');failed(e);finish(data)}
  }
  async function confirmSelection(){
    if(!selection||sending||!businessRef.current)return
    setSending(true)
    try{
      if(selection.owner!==serverKey||!me)throw Error('身份变化，已停止发送')
      revalidateTargets(await registry(),me.deviceId,selection.ids)
      await dispatch(selection.data,selection.ids,'selected')
    }catch(e){showDialogError(String(e));setSending(false)}
  }
  useEffect(()=>{
    let done=false
    const subs=[listen('send-intent',()=>drain.current()),listen<string>('send-message',e=>setTip(e.payload)),getCurrentWebview().onDragDropEvent(e=>{
      if(!done&&e.payload.type==='drop')void process.current({serial:0,paths:e.payload.paths,intent:'auto',targets:[]})
    })]
    void Promise.all(subs).then(()=>{if(!done)drain.current()})
    return()=>{done=true;subs.forEach(s=>void s.then(f=>f()))}
  },[])
  useEffect(()=>{if(configured&&connectedUser)drain.current()},[configured,connectedUser,folderOK,connected])
  async function pick(folder:boolean,web:boolean){
    const paths=await open({directory:folder,multiple:true})
    if(paths)await process.current({serial:0,paths:Array.isArray(paths)?paths:[paths],intent:web?'web':'auto',targets:[]})
  }
  function copy(code:string){
    invoke('copy_text',{text:'HomeDrop 取件链接：'+base+'/p/'+code+'\n取件码：'+code}).then(()=>setTip('取件信息已复制')).catch(failed)
  }
  async function update(install=false){
    setUpdateBusy(true)
    try{
      if(install){if(confirm('安装已签名的新版本并重新启动？'))await invoke('install_update',{server:base});return}
      const info=await invoke<{version:string;notes?:string}>('check_update',{server:base});setUpdateInfo(info)
      setUpdateMsg(info?'发现新版本 '+info.version:'已是最新版本')
    }catch(e){setUpdateMsg(String(e))}finally{setUpdateBusy(false)}
  }

  const records:Item[]=[
   ...jobs.map(r=>({key:'s'+r.id+'-'+r.createdAt,name:r.name,size:r.size,category:'普通文件',direction:'发送',peer:r.peer||(r.target==='web'?'网页取件':'定向设备'),state:historyStatusLabel(r.status),time:(r.createdAt||r.updatedAt)*1000,detail:describeSend(r),complete:['delivered','expired','removed'].includes(r.status),
      action:<>{r.pickupCode&&!['expired','removed'].includes(r.status)&&<button onClick={()=>copy(r.pickupCode!)}>复制取件信息 · {formatCode(r.pickupCode)}</button>}{r.status==='error'&&r.canRetry&&<><button onClick={()=>action('retry_send',{id:r.id,device:me?.deviceId})}>重试</button><button onClick={()=>confirm('放弃该任务并释放无其他引用的临时压缩包？原文件保留。')&&action('abandon_send',{id:r.id})}>放弃</button></>}</>})),
   ...[...inbox,...grants.items].map(r=>({key:(r.role||'r')+r.id,name:r.name,size:r.size,category:r.role==='backup'?'Server 备份':r.role==='checklist'||r.role?.startsWith('app:')?'应用文件':'普通文件',direction:'接收',peer:r.sender,state:historyStatusLabel(r.status),time:r.updatedAt*1000,detail:describeRecord(r),complete:r.status==='done',
     action:r.path&&r.status==='done'?<button onClick={()=>action('locate_file',{path:r.path})}>定位文件</button>:null}))
  ].filter(r=>!removed.includes(r.key)).sort((a,b)=>b.time-a.time)
  function remove(keys:string[]){
    if(!keys.length||!confirm('从本机列表移除 '+keys.length+' 条已结束记录？文件、回执和服务器历史会保留。'))return
    const next=Array.from(new Set([...removed,...keys]));localStorage.setItem(historyKey,JSON.stringify(next));hide(next)
  }
  async function clearHistory(kind:string){
    if(!confirm('清空本机已结束的'+(kind==='sent'?'发送':'普通接收')+'记录？不会删除文件、服务器记录或专属回执。'))return
    const data=await invoke<any>('clear_'+kind+'_history',{server:base,token})
    if(kind==='sent')setJobs(data.items);else setInbox(data.items)
  }
  const ledger=<details className="card"><summary>本机记录管理</summary>
   <div className="row line">{['sent','received'].map((k,i)=><button key={k} onClick={()=>clearHistory(k).catch(failed)}>清空已结束的{['发送','普通接收'][i]}记录</button>)}</div></details>
  const directories=(edit:boolean)=><div id={edit?'directories':undefined} className="card wide"><div className="row"><h2>接收空间</h2><span className="spacer"/>{!edit&&<button onClick={showPaths}>设置目录</button>}</div>
   {[0,2].map(i=><div key={i} className="row line"><div className="grow"><h3>{spaces[i]}{i===2&&allowed[i]?' · 保留 '+grants.backupKeep+' 份':''}</h3><div className="path">{roots[i]||'尚未设置'}</div></div>
   {!allowed[i]?<span className="pill">未授权 · 已锁定</span>:<>{edit&&<button onClick={()=>chooseRoot(i).catch(failed)}>选择目录</button>}<button disabled={!roots[i]} onClick={()=>action('open_directory',{index:i})}>打开目录</button></>}</div>)}
   {grants.applications.map(a=>{const role=roleOf(a.id),path=role==="checklist"?roots[1]:appRoots[role];return <div key={role} className="line"><div className="row"><div className="grow"><h3>{a.name}</h3><div className="path">{path||"尚未设置"}</div></div>{edit&&<button onClick={()=>chooseAppRoot(role,a.name).catch(failed)}>选择目录</button>}<button disabled={!path} onClick={()=>role==="checklist"?action("open_directory",{index:1}):action("open_application_directory",{key:role})}>打开目录</button></div>
   {Object.entries(appRoots).filter(([k])=>k.startsWith(role+"#")).map(([k,p])=><div key={k} className="row line"><div className="grow"><small>{k.split("#")[1]}</small><div className="path">{p}</div></div>{edit&&<button onClick={()=>chooseAppRoot(role,a.name,k.split("#")[1]).catch(failed)}>选择目录</button>}<button onClick={()=>action("open_application_directory",{key:k})}>打开目录</button></div>)}
   {edit&&<div className="row"><input aria-label={a.name+" 分类标识"} placeholder="分类标识（如 ls、rn）" value={categoryDraft[role]||""} onChange={e=>setCategoryDraft({...categoryDraft,[role]:e.target.value})}/><button disabled={!categoryValid(categoryDraft[role]||"")} onClick={()=>chooseAppRoot(role,a.name,categoryDraft[role]).catch(failed)}>添加分类目录</button></div>}</div>})}
   </div>
  const background=!connectedUser?'已停止':!folderOK?'等待目录':error||!connected?'异常':!configured||!active?'启动中':'运行中'
  const pending=jobs.filter(r=>['uploading','waiting','error'].includes(r.status)).length+inbox.filter(r=>r.status!=='done').length+grants.pending
  const touch=(ids:string[],id:string)=>ids.includes(id)?ids.filter(i=>i!==id):[...ids,id]
  const presence=(d:RegistryDevice)=>!connected?'状态未知':d.online?'在线':d.presence==='standby'?'省电待机':'离线'
  const appearance=<div className="card wide"><h2>外观</h2><div className="tabs">{['system','light','dark'].map((k,i)=><button key={k} className={theme===k?'active':''} onClick={()=>mode(k)}>{['跟随 Windows 系统','浅色','深色'][i]}</button>)}</div></div>
  return <><aside><div className="brand"><span className="logo">D</span>HomeDrop</div><small>LOTUS · Windows R5</small>
    <nav>{(Object.keys(pages) as Page[]).map(p=><button disabled={!businessReady&&p!=="settings"} className={p===page?'active':''} key={p} onClick={()=>go(p)}><NavIcon page={p}/>{pages[p]}</button>)}</nav>
    <div className="bottom"><span className={'pill '+(connected?'green':'orange')}>● {statusText}</span>
    <p title={error} aria-live="polite">后台接收 · {background}</p><small>{lastChecked?'最近检查 '+new Date(lastChecked).toLocaleTimeString('zh-CN',{hour12:false}):'等待连接'}</small></div></aside>
    <main><header><h1>{businessReady?pages[page]:"完成 HomeDrop 初始化"}</h1><div className="connection-indicator" role="status"><span className={'pill '+(connection?'green':'orange')}>● {connectionLabel}</span><small className="path">{connection?.base||'—'}</small></div></header>
    {!businessReady&&<div className="grid setup" aria-label="初始化设置">
      <div className="card wide"><h2>设备注册</h2><p role="status">{identityLabel[authState]}</p>
      {(lastId||me?.deviceId)&&<small>稳定设备 ID · {lastId||me?.deviceId}</small>}
      {authState==="notApproved"&&<p className="muted">上次为待审批；服务器未区分拒绝申请和凭证失效，请联系管理员核实。</p>}
      <label className="row line">设备名称<input className="grow" value={name} disabled={!!token} onChange={e=>setName(e.target.value)}/>{!token&&<button className="primary" disabled={busy||!settingsReady||!name.trim()} onClick={()=>identify(false)}>注册</button>}</label>
      <label className="row line">服务器<input className="grow" type="url" value={draft} onChange={e=>setDraft(e.target.value)}/></label>
      <label className="row line">局域网地址<input className="grow" value={draftLan} placeholder="http://192.168.100.1:8789（或可信 HTTPS）" onChange={e=>setDraftLan(e.target.value)}/></label>
      {lanWarning&&<p className="muted">{lanWarning}</p>}
      <div className="row line"><button disabled={busy||!settingsReady} onClick={()=>saveAddress().catch(failed)}>保存并连接</button><button disabled={devicesLoading||busy} onClick={()=>void refresh()}>刷新授权状态</button><button onClick={()=>showRecovery(true)}>恢复身份</button>{token&&<button onClick={()=>unlinkLocal().catch(failed)}>移除本机凭证</button>}</div></div>
      <div className="card wide"><h2>普通文件接收目录</h2><p role="status">{directoryLabel[dirState]}</p>
      {roots[0]&&<p className="path">{roots[0]}</p>}
      {dirState==="unavailable"&&folderIssue&&<p className="muted">{folderIssue}</p>}
      <div className="row"><button className="primary" disabled={!settingsReady} onClick={()=>chooseRoot(0).catch(failed)}>{folderOK?"更换目录":"选择接收目录"}</button><button disabled={!settingsReady} onClick={()=>setRoots([...roots])}>重新检查</button></div></div>
      <p className="muted wide">两项设置可以分别完成。设备授权和目录均有效后，将自动启用文件传输。</p>
      {error&&<p role="alert" className="problem wide">{error}</p>}
      {appearance}
    </div>}
    {businessReady&&error&&<div className="card problem">{error}</div>}
    <div id="content">
    {businessReady&&page==='home'&&<div className="grid"><div className="card hero wide"><small>我的设备 · Windows</small><h1>{me?.name||name}</h1>
    <div className="row"><span>{me?.deviceId||statusText} · {connection?.base||'未连接'}</span></div><small>Windows {appVersion} {health&&' · Server '+health}</small></div>
    {['在线 / 其他设备','待处理任务','我 → 对方','对方 → 我'].map((t,i)=><div className="card" key={t}><small>{t}</small><h1>{[connected?others.filter(d=>d.online).length+' / '+others.length:'—',pending,others.filter(d=>d.linked).length,others.filter(d=>d.linkedToMe).length][i]}</h1></div>)}
    {directories(false)}
    <div className="card wide"><div className="row"><h2>最近活动</h2><span className="spacer"/><button onClick={()=>go('transfer')}>全部记录</button></div>
    {!records.length&&<p className="muted">暂无传输记录</p>}{records.slice(0,3).map(r=><div className="row line" key={r.key}><span className="grow">{r.direction} · {r.name}</span><small>{r.state} · {when(r.time)}</small></div>)}</div></div>}
    {businessReady&&page==='devices'&&<><div className="card"><div className="row"><AllSwitch ids={others.map(d=>d.deviceId)} selected={chosen} change={setChosen}/>已选 {chosen.length} 台<span className="spacer"/><button disabled={devicesLoading} onClick={()=>void refresh()}>刷新</button></div>
    <p className="muted">{devicesError||(!connectedUser?status:devicesUpdatedAt?'更新于 '+when(devicesUpdatedAt):'正在加载')}</p>
    <div className="row">{[true,false].map(v=><button key={String(v)} disabled={!chosen.length||!connected||deviceActionBusy} onClick={()=>links(chosen,v)}>{v?'批量建立发送链接':'批量解除发送链接'}</button>)}</div>
    {results.map((r,i)=><p key={i}>{r}</p>)}</div>
    {others.map(d=><div className="card" key={d.deviceId}><label className="row"><input type="checkbox" checked={chosen.includes(d.deviceId)} onChange={()=>setChosen(touch(chosen,d.deviceId))}/><b>{d.name}</b><small>{d.platform} · {d.deviceId}</small><span className={'pill '+(connected&&d.online?'green':'')}>{presence(d)}</span></label>
    <div className="row line">{[d.linked,d.linkedToMe].map((on,i)=><span className={'pill '+(on?'green':'')} key={i}>{i?'对方 → 我':'我 → 对方'}　● {on?'已链接':'未链接'}</span>)}<span className="spacer"/><button disabled={!connected||deviceActionBusy} onClick={()=>links([d.deviceId],!d.linked)}>{d.linked?'解除':'建立'}发送链接</button></div></div>)}
    {connected&&!others.length&&<div className="card">暂无其他设备</div>}</>}
    {businessReady&&page==='transfer'&&<TransferView records={records} ledger={ledger} remove={remove}/>}
    {businessReady&&page==='settings'&&<div className="grid"><div className="card wide"><h2>设备与服务器</h2><p>{status}　{me?.deviceId}</p>
    <label className="row line">设备名称<input className="grow" value={name} disabled={!!token} onChange={e=>setName(e.target.value)}/>{token?<button disabled={!connected} onClick={()=>{editName(me?.name||name);showRenameError('')}}>改名</button>:<button disabled={busy||!settingsReady||!name.trim()} onClick={()=>identify(false)}>注册</button>}</label>
    <label className="row line">服务器<input className="grow" type="url" value={draft} onChange={e=>setDraft(e.target.value)}/></label>
    <label className="row line">局域网地址<input className="grow" value={draftLan} placeholder="http://192.168.100.1:8789（或可信 HTTPS）" onChange={e=>setDraftLan(e.target.value)}/></label>
      {lanWarning&&<p className="muted">{lanWarning}</p>}
    <div className="row line"><button className="primary" onClick={()=>saveAddress().catch(failed)}>保存并连接</button><button onClick={()=>showRecovery(true)}>恢复身份</button>{token&&<button onClick={()=>unlinkLocal().catch(failed)}>移除本机凭证</button>}</div></div>
    {directories(true)}{appearance}
    <div className="card"><h2>启动与托盘</h2><Toggle title="开机自动启动" on={autoStart} toggle={v=>invoke('set_autostart',{enabled:v}).then(()=>storeValues({autoStart:v})).then(()=>setAutoStart(v)).catch(failed)}/>
    <Toggle title="启动时隐藏到托盘" on={prefs.silent} toggle={v=>preference('silent',v)}/><Toggle title="关闭窗口时隐藏到托盘" on={prefs.hideClose} toggle={v=>preference('hideClose',v)}/></div>
    <div className="card"><h2>通知</h2><Toggle title="接收完成通知" on={prefs.notify} toggle={v=>preference('notify',v)}/><Toggle title="显示文件名" on={prefs.notifyName} toggle={v=>preference('notifyName',v)}/><button onClick={()=>action('test_notification')}>测试通知</button></div>
    {integration&&<div className="card wide"><h2>Windows 集成</h2>{integration.error&&<p>{integration.error}</p>}
    <Toggle title="文件和文件夹右键菜单" on={integration.context} toggle={v=>setIntegration({...integration,context:v})}/>
    <Toggle title="资源管理器全局快捷键" on={integration.hotkeys} toggle={v=>setIntegration({...integration,hotkeys:v})}/>
    {(['key','webKey'] as const).map((k,i)=><label className="row line" key={k}>{['发送访问键','网页取件访问键'][i]}<span className="spacer"/><input maxLength={1} value={integration[k]} onChange={e=>setIntegration({...integration,[k]:e.target.value})}/></label>)}
    {(['normal','web'] as const).map(k=><ShortcutField key={k} title={k==='normal'?'发送快捷键':'网页取件快捷键'} value={integration[k]} other={integration[k==='normal'?'web':'normal']} save={v=>setIntegration({...integration,[k]:v})} failed={failed}/>)}
    <Toggle title="拖动时显示右下角拖入框" on={integration.dropEnabled} toggle={v=>setIntegration({...integration,dropEnabled:v})}/>
    <div className="row line" style={{gap:12,paddingBlock:16,flexWrap:'wrap'}}>
      <button type="button" onClick={()=>setIntegration({...integration,normal:'Ctrl+Alt+H',web:'Ctrl+Alt+W'})}>恢复默认快捷键</button>
      <button className="primary" onClick={()=>changeKeys(()=>invoke('set_integration',{value:integration}).then(()=>invoke<Integration>('get_integration')).then(v=>{setIntegration(v);setTip('集成设置已应用')}),failed)}>应用集成设置</button></div>
    </div>}
    <div className="card wide"><h2>客户端更新 · {appVersion}</h2><Toggle title="自动检查更新" on={autoUpdate} toggle={v=>storeValues({autoUpdate:v}).then(()=>setAutoUpdate(v)).catch(failed)}/>
    <div className="row line"><button disabled={updateBusy} onClick={()=>update()}>检查更新</button>{updateInfo&&<button disabled={updateBusy} onClick={()=>update(true)}>安装 {updateInfo.version}</button>}{updateMsg}</div>{updateInfo?.notes&&<p>{updateInfo.notes}</p>}</div></div>}
    </div></main>
    {tip&&<button className="r5notice" role="status" onClick={()=>setTip('')}>{tip}</button>}
    {renameDraft!==null&&<Modal close={()=>editName(null)}><h2>修改设备名称</h2><input aria-label="新名称" autoFocus maxLength={60} value={renameDraft} onChange={e=>editName(e.target.value)}/><div className="row line"><button onClick={()=>editName(null)}>取消</button><button className="primary" disabled={!renameDraft.trim()} onClick={()=>rename().catch(e=>showRenameError(String(e)))}>保存名称</button></div>{renameError&&<p>{renameError}</p>}</Modal>}
    {recovery&&<Modal close={()=>{showRecovery(false);setRecoveryToken('')}}><h2>恢复原设备身份</h2><p>仅输入此服务器管理员为原设备轮换的新凭证。</p><input type="password" autoComplete="off" value={recoveryToken} onChange={e=>setRecoveryToken(e.target.value)} aria-label="新凭证"/><div className="row line"><button onClick={()=>{showRecovery(false);setRecoveryToken('')}}>取消</button><button className="primary" disabled={busy||!recoveryToken} onClick={()=>identify(true)}>验证并恢复</button></div>{tip&&<p>{tip}</p>}</Modal>}
    {selection&&<Modal close={()=>{if(!sending)finish(selection.data)}}><h2>选择接收设备</h2><p>已选 {selection.data.paths.length} 项 · {selection.ids.length} 台设备</p>
    <div className="row"><AllSwitch ids={selection.peers.map(d=>d.deviceId)} selected={selection.ids} disabled={sending} change={ids=>setSelection({...selection,ids})}/></div>
    <div className="chooser">{selection.peers.map(d=><label className="line row" key={d.deviceId}><input disabled={sending} type="checkbox" checked={selection.ids.includes(d.deviceId)} onChange={()=>setSelection({...selection,ids:touch(selection.ids,d.deviceId)})}/>{d.name} · {presence(d)}</label>)}</div>
    {dialogError&&<p>{dialogError}</p>}<div className="row line"><button disabled={sending} onClick={()=>finish(selection.data)}>取消</button><button className="primary" disabled={sending||!selection.ids.length} onClick={confirmSelection}>{sending?'处理中…':'开始发送'}</button></div></Modal>}

  </>
}
