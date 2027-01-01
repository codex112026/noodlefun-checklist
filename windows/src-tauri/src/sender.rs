//! HomeDrop sender: uploads local files through the server's resumable chunk API
//! (`/api/v1/uploads`), survives network drops by resuming from the byte the server has,
//! and keeps a small history that also shows what happened to each file afterwards
//! (waiting / received / expired / removed).
//!
//! This module has no dependency on Tauri so it can be tested on its own.

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const MAX_ATTEMPTS: u32 = 10;

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SendRecord {
    pub id: u64,
    #[serde(skip)]
    owner: String,
    pub name: String,
    pub size: u64,
    pub sent: u64,
    /// "uploading" | "waiting" | "delivered" | "expired" | "removed" | "error"
    pub status: String,
    pub error: Option<String>,
    pub updated_at: u64,
    /// "device" or "web"
    pub target: String,
    pub target_device_id: String,
    pub pickup: bool,
    pub pickup_code: Option<String>,
    pub can_retry: bool,
    #[serde(skip)]
    pub server_id: Option<String>,
    #[serde(skip)]
    pub path: String,
    #[serde(skip)]
    pub upload_id: Option<String>,
    #[serde(skip)]
    owned_archive: bool,
    #[serde(skip)] digest: String,
    #[serde(skip)] file_id: String,
    #[serde(default)] pub peer: String,
    #[serde(default)] pub created_at:u64,
}

// Disk-only metadata; the public snapshot still excludes server_id.
#[derive(Serialize, Deserialize)]
struct StoredSendRecord {
    #[serde(flatten)]
    record: SendRecord,
    #[serde(default, rename = "serverId")]
    server_id: Option<String>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    pending:Option<Pending>,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SenderSnapshot {
    pub items: Vec<SendRecord>,
}

#[derive(Default)]
struct Inner {
    records: Vec<SendRecord>,
    next_id: u64,
    history_path: Option<PathBuf>,
}

#[derive(Default)]
pub struct Sender {
    inner: Mutex<Inner>,
}

pub(crate) fn owner_key(server: &str, token: &str) -> String {
    let mut hash = Sha256::new();
    hash.update(server.trim().trim_end_matches('/').as_bytes());
    hash.update([0u8]);
    hash.update(token.as_bytes());
    hex(&hash.finalize())
}

fn now_secs() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{:02x}", b)).collect()
}

// ------------------------------------------------------------------ HTTP helpers

enum HttpErr {
    /// The server answered with an error status; body is the parsed JSON (or Null).
    Status(u16, Value),
    /// Connection problems; worth retrying.
    Transport(String),
}

// Only fixed stage names and elapsed milliseconds. No credentials, paths or responses.
pub(crate) fn metric(stage:&'static str, ms:u128) {
    use std::io::Write;
    static LOG:std::sync::OnceLock<Option<Mutex<File>>> = std::sync::OnceLock::new();
    if let Some(log)=LOG.get_or_init(|| {
        if std::env::var("HOMEDROP_DIAGNOSTICS").ok().as_deref()!=Some("1") {return None}
        let dir=PathBuf::from(std::env::var_os("LOCALAPPDATA")?);
        File::options().create(true).append(true).open(dir.join("HomeDrop-diagnostic.log")).ok().map(Mutex::new)
    }) {
        if let Ok(mut f)=log.lock() {
            if f.metadata().is_ok_and(|m|m.len()<512*1024) {let _=writeln!(f,"{stage} {ms}ms");}
        }
    }
}

fn agent() -> ureq::Agent {
    // ureq pools sockets per origin. Bearer credentials remain per request.
    static POOL:std::sync::OnceLock<ureq::Agent>=std::sync::OnceLock::new();
    POOL.get_or_init(||ureq::AgentBuilder::new().redirects(0)
        .timeout_connect(Duration::from_secs(15))
        .timeout_read(Duration::from_secs(600))
        .timeout_write(Duration::from_secs(120))
        .build()).clone()
}

fn finish(r: Result<ureq::Response, ureq::Error>) -> Result<Value, HttpErr> {
    match r {
        Ok(resp) => Ok(resp.into_json::<Value>().unwrap_or(Value::Null)),
        Err(ureq::Error::Status(code, resp)) => Err(HttpErr::Status(code, resp.into_json::<Value>().unwrap_or(Value::Null))),
        Err(ureq::Error::Transport(t)) => Err(HttpErr::Transport(t.to_string())),
    }
}

fn friendly(code: u16, body: &Value) -> String {
    match code {
        409 => "尚未链接接收设备".to_string(),
        401 | 403 => "设备凭证无效，请重新注册本机设备".to_string(),
        507 => body
            .get("error")
            .and_then(|v| v.as_str())
            .unwrap_or("服务器存储空间已满，请稍后再试")
            .to_string(),
        413 => "文件超过服务器允许的大小".to_string(),
        422 => "服务器校验文件失败，请重新发送".to_string(),
        _ => format!("服务器返回 {}", code),
    }
}

// The server exposes the same transfer ID and content digest on idempotent finish.
fn verified_receipt(v:&Value,id:&str,digest:&str,size:u64,web:bool)->Option<&'static str> {
    if v.get("id").and_then(Value::as_str)!=Some(id)
        || v.get("size").and_then(Value::as_u64)!=Some(size)
        || v.get("sha256").and_then(Value::as_str)!=Some(digest) {return None;}
    match v.get("status").and_then(Value::as_str)? {
        "pending" if !web || v.get("pickupCode").and_then(Value::as_str).is_some_and(|s|!s.is_empty()) => Some("waiting"),
        "completed"=>Some("delivered"), "expired"=>Some("expired"), "removed"=>Some("removed"),
        _=>None,
    }
}

/// Keeps a running SHA-256 of the file in order, catching up or restarting when the upload position jumps.
struct HashTracker {
    hasher: Sha256,
    upto: u64,
}

impl HashTracker {
    fn new() -> Self {
        HashTracker { hasher: Sha256::new(), upto: 0 }
    }

    fn catch_up(&mut self, file: &mut File, target: u64) -> std::io::Result<()> {
        if self.upto > target {
            self.hasher = Sha256::new();
            self.upto = 0;
        }
        if self.upto < target {
            file.seek(SeekFrom::Start(self.upto))?;
            let mut buf = vec![0u8; 1 << 20];
            while self.upto < target {
                let want = std::cmp::min(buf.len() as u64, target - self.upto) as usize;
                let n = file.read(&mut buf[..want])?;
                if n == 0 {
                    return Err(std::io::Error::new(std::io::ErrorKind::UnexpectedEof, "文件在发送过程中被修改"));
                }
                self.hasher.update(&buf[..n]);
                self.upto += n as u64;
            }
        }
        Ok(())
    }

    fn feed(&mut self, data: &[u8]) {
        self.hasher.update(data);
        self.upto += data.len() as u64;
    }

    fn digest(&self) -> String {
        hex(&self.hasher.clone().finalize())
    }
}

#[derive(Clone,Deserialize,Serialize)]
struct Pending {
    path: String, upload: Option<String>, owned: bool, digest: String, file_id: String
}

#[derive(Clone,Deserialize)]
#[serde(rename_all="camelCase")]
pub struct Peer {pub device_id:String, pub name:String, pub linked:bool, pub is_self:bool}

pub fn registry(server:&str,token:&str,self_id:&str,targets:&[String],intent:&str)->Result<(String,Vec<Peer>),String>{
    let start=std::time::Instant::now();
    let http=agent();
    let identity=finish(http.get(&format!("{}/api/v1/devices/me",server.trim_end_matches('/'))).set("Authorization",&format!("Bearer {token}")).call()).map_err(|_|"设备身份未获授权")?;
    if self_id.is_empty() || identity["deviceId"].as_str()!=Some(self_id) || identity["pendingApproval"].as_bool()==Some(true) { return Err("设备尚未完成注册授权".into()); }
    metric("identity-http",start.elapsed().as_millis());
    let start=std::time::Instant::now();
    let state=finish(http.get(&format!("{}/api/v1/devices",server.trim_end_matches('/'))).set("Authorization",&format!("Bearer {token}")).call()).map_err(|_|"无法核实发送授权，本次未发送")?;
    metric("devices-http",start.elapsed().as_millis());
    if !state["items"].as_array().is_some_and(|items| items.iter().all(|d|
        d["platform"].is_string() && d["online"].is_boolean())) {
        return Err("无效的设备清单".into());
    }
    let list:Vec<Peer>=serde_json::from_value(state["items"].clone()).map_err(|_|"无效的设备清单")?;
    let mut ids=std::collections::HashSet::new();
    if list.iter().any(|d| d.device_id.is_empty() || d.is_self!=(d.device_id==self_id) || !ids.insert(&d.device_id)) {return Err("设备清单与当前身份不符".into());}
    let me=list.iter().find(|d|d.is_self).ok_or("当前设备未获授权")?;
    let eligible=list.iter().filter(|d|d.linked&&!d.is_self).collect::<Vec<_>>();
    if intent=="web" || (intent=="auto"&&eligible.is_empty()){
        if !targets.is_empty(){return Err("发送目标已变化".into());}
        return Ok((me.name.clone(),Vec::new()));
    }
    if targets.is_empty() || !matches!(intent,"auto"|"selected") || (intent=="auto"&&eligible.len()!=1){return Err("发送链接已变化，请重新选择".into());}
    let mut selected=Vec::new();
    let mut seen=std::collections::HashSet::new();
    for id in targets{
        if !seen.insert(id){return Err("重复的接收设备".into());}
        selected.push((*eligible.iter().find(|p|&p.device_id==id).ok_or("发送链接已撤销")?).clone());
    }
    Ok((me.name.clone(),selected))
}

impl Sender {
    pub fn new() -> Arc<Sender> {
        Arc::new(Sender::default())
    }

    pub fn load_history(&self, path: PathBuf) -> Result<(), String> {
        let mut g = self.inner.lock().unwrap();
        match crate::history_db::read_snapshot(&path) {
            Ok(raw) => {
                let groups: std::collections::HashMap<String, Vec<StoredSendRecord>> = serde_json::from_slice(&raw).map_err(|e| e.to_string())?;
                for (owner, records) in groups {
                    for stored in records {
                        let mut r = stored.record;
                        r.server_id = stored.server_id;
                        if let Some(job)=stored.pending {
                            if !matches!(r.status.as_str(),"uploading"|"error") || !crate::history::valid_owner_key(&job.digest){return Err("发送队列损坏".into());}
                            if job.owned && Path::new(&job.path).parent()!=path.parent().and_then(|d|crate::safety::checked(&d.join("outgoing")).ok()).as_deref(){
                                return Err("归档越出临时目录".into());
                            }
                            r.path=job.path;r.upload_id=job.upload;r.owned_archive=job.owned;r.digest=job.digest;r.file_id=job.file_id;
                            r.status="error".into();r.error=Some("上次传输未完成，可继续发送".into());
                        } else if !matches!(r.status.as_str(), "waiting" | "delivered" | "expired" | "removed") { continue; }
                        r.owner = owner.clone();
                        r.can_retry = !r.path.is_empty();
                        r.pickup_code = None;
                        g.next_id = g.next_id.max(r.id);
                        g.records.push(r);
                    }
                }
                g.records.sort_by_key(|r| std::cmp::Reverse(r.updated_at));
            }
            Err(e) => return Err(e.to_string()),
        }
        let live=g.records.iter().filter(|r|r.owned_archive).map(|r|PathBuf::from(&r.path)).collect();
        if let Some(d)=path.parent(){crate::archive::sweep(&d.join("outgoing"),&live);}
        g.history_path = Some(path);
        Ok(())
    }

    fn persist_history(g: &Inner) -> Result<(), String> {
        let path = g.history_path.as_ref().ok_or("历史存储尚未初始化")?;
        crate::history_db::write_snapshot(path, &Self::history_value(g)?)
    }

    fn history_value(g: &Inner) -> Result<serde_json::Value, String> {
        let mut groups = std::collections::BTreeMap::<String, Vec<StoredSendRecord>>::new();
        for r in &g.records {
            let pending=if matches!(r.status.as_str(),"uploading"|"error") && !r.path.is_empty() {
                Some(Pending{path:r.path.clone(),upload:r.upload_id.clone(),owned:r.owned_archive,digest:r.digest.clone(),file_id:r.file_id.clone()})
            }else if matches!(r.status.as_str(),"waiting"|"delivered"|"expired"|"removed"){None}else{continue};
            let mut safe = r.clone();
            safe.pickup_code = None;
            safe.can_retry = false;
            safe.error = None;
            groups.entry(r.owner.clone()).or_default().push(StoredSendRecord { record: safe, server_id: r.server_id.clone(),pending });
        }
        serde_json::to_value(groups).map_err(|e| e.to_string())
    }

    // Copy only server-backed history, never upload paths or retry credentials.
    pub(crate) fn stage_history(&self, sources: &[String], new: &str, commit: impl FnOnce(serde_json::Value) -> Result<(), String>) -> Result<(), String> {
        let mut g = self.inner.lock().unwrap();
        if g.history_path.is_none() { return Err("历史存储尚未初始化".into()); }
        let previous = g.records.clone();
        let mut next = g.next_id;
        let mut copies = Vec::new();
        for old in sources {
        for r in &g.records {
            if &r.owner != old || !matches!(r.status.as_str(), "waiting" | "delivered" | "expired" | "removed") { continue; }
            // Without a server transfer ID, legacy records cannot be safely deduplicated.
            let Some(server_id) = r.server_id.as_ref().filter(|id| !id.is_empty()) else { continue; };
            if g.records.iter().chain(copies.iter()).any(|n: &SendRecord| n.owner == new && n.server_id.as_ref() == Some(server_id)) { continue; }
            next += 1;
            let mut copy = r.clone();
            copy.id = next; copy.owner = new.into(); copy.path.clear(); copy.owned_archive = false; copy.upload_id = None; copy.pickup_code = None; copy.can_retry = false;
            copies.push(copy);
        }
        }
        g.records.extend(copies);
        if let Err(e) = Self::history_value(&g).and_then(commit) { g.records = previous; return Err(e); }
        g.next_id = next;
        Ok(())
    }

    pub fn clear_finished(&self, server: &str, token: &str) -> Result<(), String> {
        if token.is_empty() || server.trim().is_empty() { return Err("设备尚未连接".into()); }
        let owner = owner_key(server, token);
        let mut g = self.inner.lock().unwrap();
        let previous = g.records.clone();
        g.records.retain(|r| r.owner != owner || !matches!(r.status.as_str(), "delivered" | "expired" | "removed"));
        if let Err(e) = Self::persist_history(&g) { g.records = previous; return Err(e); }
        Ok(())
    }

    pub fn snapshot(&self) -> SenderSnapshot {
        SenderSnapshot { items: self.inner.lock().unwrap().records.clone() }
    }

    pub fn snapshot_for(&self, server: &str, token: &str) -> SenderSnapshot {
        let owner = owner_key(server, token);
        SenderSnapshot { items: self.inner.lock().unwrap().records.iter().filter(|r| !token.is_empty() && r.owner == owner).cloned().collect() }
    }

    #[cfg(test)]
    fn add(&self,owner:&str,name:&str,size:u64,path:&str,target:&str,device_id:&str,pickup:bool)->u64 {
        Self::insert(&mut self.inner.lock().unwrap(),owner,name,size,path,target,device_id,pickup)
    }

    fn insert(g:&mut Inner, owner: &str, name: &str, size: u64, path: &str, target: &str, device_id: &str, pickup: bool) -> u64 {
        g.next_id += 1;
        let id = g.next_id;
        g.records.insert(
            0,
            SendRecord {
                id,
                owner: owner.to_string(),
                name: name.to_string(),
                size,
                sent: 0,
                status: "uploading".into(),
                error: None,
                updated_at: now_secs(),
                target: target.to_string(),
                target_device_id: device_id.to_string(),
                pickup,
                pickup_code: None,
                can_retry: false,
                server_id: None,
                path: path.to_string(),
                upload_id: None,
                owned_archive: false, digest:String::new(), file_id:String::new(),peer:String::new(),created_at:now_secs(),
            },
        );
        id
    }

    fn update(&self, id: u64, f: impl FnOnce(&mut SendRecord)) {
        let mut g = self.inner.lock().unwrap();
        if let Some(r) = g.records.iter_mut().find(|r| r.id == id) {
            f(r);
            r.updated_at = now_secs();
        }
        if g.records.iter().any(|r| r.id == id && matches!(r.status.as_str(), "waiting" | "delivered" | "expired" | "removed")) { if let Err(e) = Self::persist_history(&g) { eprintln!("send history save failed: {}", e); } }
    }

    fn get(&self, id: u64) -> Option<SendRecord> {
        self.inner.lock().unwrap().records.iter().find(|r| r.id == id).cloned()
    }

    fn fail(&self, id: u64, msg: String, notify: &dyn Fn()) {
        self.update(id, |r| {
            r.status = "error".into();
            r.error = Some(msg);
            r.can_retry = !r.path.is_empty();
        });
        notify();
    }

    pub fn enqueue(&self,scope:&str,token:&str,paths:&[String],sender:&str,peers:&[Peer],date:&str)->Result<Vec<u64>,String>{
        let directory=self.inner.lock().unwrap().history_path.as_ref().and_then(|p|p.parent()).ok_or("历史存储不可用")?.join("outgoing");
        let roots:Vec<PathBuf>=paths.iter().map(PathBuf::from).collect();
        let first=roots.first().ok_or("请选择要发送的文件")?;
        let packed=roots.len()>1||first.is_dir();
        let timer=std::time::Instant::now();
        let file=if packed{crate::archive::pack(&roots,&directory)}else{crate::safety::checked(first)}.map_err(|e|format!("无法准备文件 · {e}"))?;
        metric("prepare-archive",timer.elapsed().as_millis());
        let result=(||->Result<Vec<u64>,String>{
            let path=file.to_str().ok_or("文件路径编码无效")?;
            let timer=std::time::Instant::now();
            let (digest,file_id,size)=crate::safety::hash_file(&file).map_err(|e|e.to_string())?;
            metric("initial-sha256",timer.elapsed().as_millis());
            let owner=owner_key(scope,token);
            let mut g=self.inner.lock().unwrap();
            let previous=g.next_id;
            let mut ids=Vec::new();
            for i in 0..peers.len().max(1){
                let peer=peers.get(i);
                let name=if packed{crate::archive::name(sender,peer.map(|p|p.name.as_str()),date)}else{file.file_name().unwrap().to_string_lossy().to_string()};
                let id=Self::insert(&mut g,&owner,&name,size,path,if peer.is_some(){"device"}else{"web"},peer.map(|p|p.device_id.as_str()).unwrap_or(""),peer.is_none());
                let r=&mut g.records[0];r.owned_archive=packed;r.digest=digest.clone();r.file_id=file_id.clone();
                r.peer=peer.map(|p|p.name.clone()).unwrap_or_else(||"网页取件".into());
                ids.push(id);
            }
            if let Err(e)=Self::persist_history(&g){g.records.retain(|r|r.id<=previous);g.next_id=previous;return Err(e);}
            Ok(ids)
        })();
        if packed&&result.is_err(){if let Some(parent)=file.parent(){crate::archive::release(&file,parent);}}
        result
    }

    pub fn abandon(&self,scope:&str,token:&str,id:u64)->Result<(),String>{
        let mut g=self.inner.lock().unwrap();
        let owner=owner_key(scope,token);
        let i=g.records.iter().position(|r|r.owner==owner&&r.id==id&&r.status=="error").ok_or("只能移除已停止的本机任务")?;
        let old=g.records.remove(i);
        if let Err(e)=Self::persist_history(&g){g.records.insert(i,old);return Err(e);}
        Self::release_unused(&g,&old);
        Ok(())
    }
    fn release_unused(g:&Inner,rec:&SendRecord){
        if !rec.owned_archive||g.records.iter().any(|r|r.path==rec.path&&matches!(r.status.as_str(),"uploading"|"error")){return;}
        if let Some(stage)=g.history_path.as_ref().and_then(|p|p.parent()).and_then(|p|crate::safety::checked(&p.join("outgoing")).ok()){
            let p=Path::new(&rec.path);
            if crate::safety::verified(p,&rec.digest,&rec.file_id,rec.size){crate::archive::release(p,&stage);}
        }
    }
    pub fn start(&self,id:u64,scope:&str,server:&str,token:&str,notify:&dyn Fn(),active:&dyn Fn()->bool) {
        if self.get(id).is_some_and(|r|r.status=="uploading"&&r.owner==owner_key(scope,token)){
            self.run_upload(id,&|_|server.to_string(),token,notify,active)
        }
    }
    pub fn start_routed(&self,id:u64,scope:&str,route:&dyn Fn(bool)->String,token:&str,notify:&dyn Fn(),active:&dyn Fn()->bool) {
        if self.get(id).is_some_and(|r|r.status=="uploading"&&r.owner==owner_key(scope,token)){
            self.run_upload(id,route,token,notify,active)
        }
    }
    /// Continue a failed upload from where the server left off.
    pub fn retry(&self, id: u64, scope_server: &str, server: &str, token: &str, notify: &dyn Fn(), active: &dyn Fn() -> bool) {
        self.retry_routed(id,scope_server,&|_|server.to_string(),token,notify,active);
    }
    pub fn retry_routed(&self,id:u64,scope_server:&str,route:&dyn Fn(bool)->String,token:&str,notify:&dyn Fn(),active:&dyn Fn()->bool){
        if !active() {return;}
        {
            let mut g = self.inner.lock().unwrap();
            let Some(r) = g.records.iter_mut().find(|r| r.id == id) else { return; };
            if r.owner != owner_key(scope_server, token) || token.is_empty() || r.status != "error" || !r.can_retry || r.path.is_empty() { return; }
            r.status = "uploading".into();
            r.error = None;
            r.can_retry = false;
        }
        notify();
        self.run_upload(id, route, token, notify, active);
    }

    fn run_upload(&self, id: u64, route: &dyn Fn(bool)->String, token: &str, notify: &dyn Fn(), active: &dyn Fn() -> bool) {
        macro_rules! check_active { () => { if !active() {
            self.update(id, |r| { r.status = "error".into(); r.error = Some("设备身份已切换，旧发送任务已停止".into()); r.can_retry = true; });
            notify();
            return;
        } }; }
        check_active!();
        let rec = match self.get(id) {
            Some(r) => r,
            None => return,
        };
        let mut base = route(false).trim().trim_end_matches('/').to_string();
        check_active!();
        let auth = format!("Bearer {}", token);
        let agent = agent();

        let timer=std::time::Instant::now();
        if !crate::safety::verified(Path::new(&rec.path),&rec.digest,&rec.file_id,rec.size){
            return self.fail(id,"文件已移动或内容已变化，未继续传输".into(),notify);
        }
        metric("verify-source",timer.elapsed().as_millis());
        let mut file = match File::open(&rec.path) {
            Ok(f) => f,
            Err(e) => return self.fail(id, format!("无法打开文件：{}", e), notify),
        };
        let size = match file.metadata() {
            Ok(m) => m.len(),
            Err(e) => return self.fail(id, format!("无法读取文件：{}", e), notify),
        };

        // 1. open (or reopen) the upload session
        let timer=std::time::Instant::now();
        let mut upload_id = rec.upload_id.clone();
        let mut chunk: u64 = 8 << 20;
        let mut offset: u64 = 0;
        if let Some(uid) = &upload_id {
            match finish(agent.get(&format!("{}/api/v1/uploads/{}", base, uid)).set("Authorization", &auth).call()) {
                Ok(v) => {
                    offset = v.get("received").and_then(|x| x.as_u64()).unwrap_or(0);
                    chunk = v.get("chunkSize").and_then(|x| x.as_u64()).unwrap_or(chunk);
                }
                // GET does not expose a finished upload. Retrying finish with the same
                // ID resolves a lost receipt without creating a duplicate transfer.
                // If finish also returns 404, keep the old task for explicit review.
                Err(HttpErr::Status(404, _)) => offset = size,
                Err(HttpErr::Status(c, b)) => return self.fail(id, friendly(c, &b), notify),
                Err(HttpErr::Transport(t)) => return self.fail(id, format!("网络错误：{}", t), notify),
            }
        }
        check_active!();
        if upload_id.is_none() {
            let body = if rec.target == "device" { json!({ "name": rec.name, "size": size, "target": rec.target, "deviceId": rec.target_device_id, "pickup": rec.pickup }) } else { json!({ "name": rec.name, "size": size, "target": rec.target, "pickup": rec.pickup }) };
            match finish(agent.post(&format!("{}/api/v1/uploads", base)).set("Authorization", &auth).send_json(body)) {
                Ok(v) => {
                    upload_id = v.get("id").and_then(|x| x.as_str()).map(|s| s.to_string());
                    chunk = v.get("chunkSize").and_then(|x| x.as_u64()).unwrap_or(chunk);
                    offset = 0;
                }
                Err(HttpErr::Status(c, b)) => return self.fail(id, friendly(c, &b), notify),
                Err(HttpErr::Transport(t)) => return self.fail(id, format!("网络错误：{}", t), notify),
            }
        }
        metric("open-session",timer.elapsed().as_millis());
        let uid = match upload_id {
            Some(u) if u.len()==32 && u.bytes().all(|c|c.is_ascii_hexdigit()) => u,
            _ => return self.fail(id, "服务器没有返回上传编号".into(), notify),
        };
        self.update(id, |r| {
            r.upload_id = Some(uid.clone());
            r.sent = offset;
        });
        notify();

        if chunk==0||offset>size{return self.fail(id,"服务器返回无效分块位置".into(),notify);}
        chunk=chunk.min(16<<20);
        let flushed={let g=self.inner.lock().unwrap();Self::persist_history(&g)};
        if flushed.is_err(){return self.fail(id,"保存续传编号失败，已停止发送".into(),notify);}
        // 2. send chunks, resuming from whatever the server has after any failure
        let mut tracker = HashTracker::new();
        let mut attempts: u32 = 0;
        let mut buf: Vec<u8> = Vec::new();
        let total_upload=std::time::Instant::now();
        while offset < size {
            check_active!();
            base = route(false);
            check_active!();
            let timer=std::time::Instant::now();
            let len = std::cmp::min(chunk, size - offset) as usize;
            if let Err(e) = tracker.catch_up(&mut file, offset) {
                return self.fail(id, format!("读取文件失败：{}", e), notify);
            }
            buf.resize(len, 0);
            if let Err(e) = file.seek(SeekFrom::Start(offset)).and_then(|_| file.read_exact(&mut buf)) {
                return self.fail(id, format!("读取文件失败：{}", e), notify);
            }
            check_active!();
            metric("read-chunk",timer.elapsed().as_millis());
            let timer=std::time::Instant::now();
            let result = finish(
                agent
                    .put(&format!("{}/api/v1/uploads/{}?offset={}", base, uid, offset))
                    .set("Authorization", &auth)
                    .set("Content-Type", "application/octet-stream")
                    .send_bytes(&buf),
            );
            metric("chunk-http",timer.elapsed().as_millis());
            match result {
                Ok(v) => {
                    tracker.feed(&buf);
                    offset = v.get("received").and_then(|x| x.as_u64()).unwrap_or(offset + len as u64);
                    attempts = 0;
                    self.update(id, |r| r.sent = offset);
                    notify();
                }
                Err(HttpErr::Status(409, v)) => {
                    // The server is at a different position than we thought: continue from there.
                    offset = v.get("received").and_then(|x| x.as_u64()).unwrap_or(0);
                }
                Err(HttpErr::Status(404, _)) => {
                    return self.fail(id, "原上传会话不可用，请继续发送以核对服务器历史，不自动重发".into(), notify);
                }
                Err(HttpErr::Status(c, b)) if c < 500 => return self.fail(id, friendly(c, &b), notify),
                Err(e) => {
                    attempts += 1;
                    let why = match e {
                        HttpErr::Transport(t) => format!("网络错误：{}", t),
                        HttpErr::Status(c, _) => format!("服务器返回 {}", c),
                    };
                    if attempts > MAX_ATTEMPTS {
                        let pct = if size > 0 { offset * 100 / size } else { 0 };
                        return self.fail(id, format!("网络中断（已上传 {}%），可点“继续发送”接着传。{}", pct, why), notify);
                    }
                    let wait = std::cmp::min(2u64.pow(attempts.min(5)), 30);
                    std::thread::sleep(Duration::from_secs(wait));
                    check_active!();
                    base = route(true);
                    check_active!();
                    // Ask the server where it really is before trying again.
                    if let Ok(v) = finish(agent.get(&format!("{}/api/v1/uploads/{}", base, uid)).set("Authorization", &auth).call()) {
                        offset = v.get("received").and_then(|x| x.as_u64()).unwrap_or(offset);
                    }
                }
            }
        }

        // 3. finish: the server verifies size and checksum, then publishes the transfer
        if let Err(e) = tracker.catch_up(&mut file, size) {
            return self.fail(id, format!("读取文件失败：{}", e), notify);
        }
        metric("upload-including-retries",total_upload.elapsed().as_millis());
        let digest = tracker.digest();
        if digest!=rec.digest{return self.fail(id,"传输期间文件内容已改变，请重新选择".into(),notify);}
        let mut finish_attempts: u32 = 0;
        loop {
            check_active!();
            base=route(finish_attempts>0);
            check_active!();
            let timer=std::time::Instant::now();
            let r = finish(
                agent
                    .post(&format!("{}/api/v1/uploads/{}/finish", base, uid))
                    .set("Authorization", &auth)
                    .send_json(json!({ "sha256": digest })),
            );
            metric("finish-http",timer.elapsed().as_millis());
            match r {
                Ok(v) => {
                    let code = v.get("pickupCode").and_then(|x| x.as_str()).filter(|s|!s.is_empty()).map(str::to_string);
                    let Some(receipt_status) = verified_receipt(&v, &uid, &digest, size, rec.target=="web") else {
                        return self.fail(id,"服务器完成回执不完整，保留文件以供重试".into(),notify);
                    };
                    // Do not remove a generated archive until the server-backed record has
                    // been durably stored. A failed disk write preserves the upload ID.
                    let saved = {
                        let mut g = self.inner.lock().unwrap();
                        let Some(i) = g.records.iter().position(|r|r.id==id) else {return;};
                        let previous = g.records[i].clone();
                        let r = &mut g.records[i];
                        r.sent = r.size;
                        r.status = receipt_status.into();
                        r.server_id = Some(uid.clone());
                        r.pickup_code = code;
                        r.upload_id = None;
                        r.can_retry = false;
                        r.updated_at = now_secs();
                        match Self::persist_history(&g) {
                            Ok(()) => true,
                            Err(_) => {g.records[i] = previous; false}
                        }
                    };
                    if !saved {return self.fail(id,"服务器已完成上传，但本地历史保存失败，请重试确认".into(),notify);}
                    // Never infer archive ownership from user filename or global temp path.
                    drop(file);
                    Self::release_unused(&self.inner.lock().unwrap(),&rec);
                    notify();
                    return;
                }
                Err(HttpErr::Status(404, _)) => {
                    let history = finish(agent.get(&format!("{}/api/v1/transfers/{}/known",base,uid)).set("Authorization",&auth).call());
                    let confirmed_absent = history.ok().and_then(|v|v.get("known").and_then(|x|x.as_bool()))==Some(false);
                    if !confirmed_absent {return self.fail(id,"无法确认原任务是否已经送达，请核对历史；已保留发送编号".into(),notify);}
                    let saved={let mut g=self.inner.lock().unwrap();let Some(i)=g.records.iter().position(|r|r.id==id) else{return;};let previous=g.records[i].clone();g.records[i].upload_id=None;g.records[i].sent=0;g.records[i].status="error".into();g.records[i].can_retry=true;g.records[i].error=Some("原上传会话已过期，文件已保留，请核对历史后手动继续发送".into());match Self::persist_history(&g){Ok(())=>true,Err(_)=>{g.records[i]=previous;false}}};
                    if !saved{return self.fail(id,"无法保存会话重置，原编号已保留".into(),notify);}
                    notify();return;
                }
                Err(HttpErr::Status(422, _)) => {
                    self.update(id, |r| r.upload_id = None);
                    return self.fail(id, "服务器校验文件失败，请重新发送".into(), notify);
                }
                Err(HttpErr::Status(c, b)) if c < 500 => return self.fail(id, friendly(c, &b), notify),
                Err(_) => {
                    finish_attempts += 1;
                    if finish_attempts > MAX_ATTEMPTS {
                        return self.fail(id, "上传已完成，但确认时网络中断，可点“继续发送”重试".into(), notify);
                    }
                    std::thread::sleep(Duration::from_secs(std::cmp::min(2u64.pow(finish_attempts.min(5)), 30)));
                }
            }
        }
    }

    /// Ask the server what happened to files we sent; returns true if anything changed.
    pub fn refresh_status(&self, scope_server: &str, server: &str, token: &str) -> bool {
        let base = server.trim().trim_end_matches('/');
        let v = match finish(agent().get(&format!("{}/api/v1/transfers/sent", base)).set("Authorization", &format!("Bearer {}", token)).call()) {
            Ok(v) => v,
            Err(_) => return false,
        };
        let items = match v.get("items").and_then(|x| x.as_array()) {
            Some(i) => i,
            None => return false,
        };
        let mut changed = false;
        let mut g = self.inner.lock().unwrap();
        let owner = owner_key(scope_server, token);
        for rec in g.records.iter_mut().filter(|r| r.owner == owner) {
            let sid = match &rec.server_id {
                Some(s) => s.clone(),
                None => continue,
            };
            if let Some(item) = items.iter().find(|i| i.get("id").and_then(|x| x.as_str()) == Some(sid.as_str())) {
                let mapped = match item.get("status").and_then(|x| x.as_str()) {
                    Some("pending") => "waiting",
                    Some("completed") => "delivered",
                    Some("expired") => "expired",
                    Some("removed") => "removed",
                    _ => continue,
                };
                if rec.status != mapped {
                    rec.status = mapped.to_string();
                    rec.updated_at = now_secs();
                    changed = true;
                }
            }
        }
        if changed { if let Err(e) = Self::persist_history(&g) { eprintln!("send history save failed: {}", e); } }
        changed
    }
}

/// Parses `--send <path>...` as written by the Explorer context-menu entry (`HomeDrop.exe --send "%1"`).
/// `args[0]` is the program itself. Paths end at the next `--flag`.
pub fn parse_send_args(args: &[String]) -> Vec<String> {
    let mut paths = Vec::new();
    let mut collecting = false;
    for a in args.iter().skip(1) {
        if a == "--send" {
            collecting = true;
        } else if a.starts_with("--") {
            collecting = false;
        } else if collecting && !a.trim().is_empty() {
            paths.push(a.clone());
        }
    }
    paths
}

#[cfg(test)]
mod tests {
    use super::*;

    fn v(items: &[&str]) -> Vec<String> {
        items.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn rejects_incomplete_and_wrong_receipts() {
        let v=json!({"id":"one","size":12,"sha256":"abc","status":"pending"});
        assert_eq!(verified_receipt(&v,"one","abc",12,false),Some("waiting"));
        assert_eq!(verified_receipt(&v,"one","abc",12,true),None);
        assert_eq!(verified_receipt(&v,"two","abc",12,false),None);
        assert_eq!(verified_receipt(&v,"one","other",12,false),None);
        let v=json!({"id":"one","size":12,"sha256":"abc","status":"completed"});
        assert_eq!(verified_receipt(&v,"one","abc",12,true),Some("delivered"));
    }

    #[test]
    fn folder_archive_is_exclusive_and_keeps_source() {
        let dir = std::env::temp_dir().join(format!("hd-archive-test-{}-{}",std::process::id(),SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos()));
        let folder=dir.join("original");
        let staging=dir.join("outgoing");
        std::fs::create_dir_all(&folder).unwrap();
        let original=folder.join("homedrop-test.zip");
        std::fs::write(&original,b"original data").unwrap();
        let a=crate::archive::pack(&[folder.clone()],&staging).unwrap();
        let b=crate::archive::pack(&[folder.clone()],&staging).unwrap();
        assert_ne!(a,b);
        let archive=zip::ZipArchive::new(File::open(&a).unwrap()).unwrap();
        assert_eq!(archive.len(),2);
        drop(archive);
        std::fs::remove_file(a).unwrap();
        assert_eq!(std::fs::read(&original).unwrap(),b"original data");
        assert!(b.is_file());
        assert!(crate::archive::pack(&[folder.clone()],&folder.join("outgoing")).is_err());
        assert!(!folder.join("outgoing").exists());
        std::fs::remove_dir_all(dir).unwrap();
    }
    #[test]
    fn queue_restart_reuses_archive_until_last_reference() {
        let dir=std::env::temp_dir().join(format!("hd-queue-{}",std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path=dir.join("send-history.json");
        let a=dir.join("one");let b=dir.join("two");
        std::fs::write(&a,"1").unwrap();std::fs::write(&b,"2").unwrap();
        let tx=Sender::default();tx.load_history(path.clone()).unwrap();
        let peers=["A","B"].map(|v|Peer{device_id:v.into(),name:v.into(),linked:true,is_self:false});
        let ids=tx.enqueue("server","original",&[a.display().to_string(),b.display().to_string()],"Me",&peers,"26.12.29").unwrap();
        let archive=PathBuf::from(tx.get(ids[0]).unwrap().path);
        assert_eq!(tx.get(ids[1]).unwrap().path,archive.to_string_lossy());
        let next=Sender::default();next.load_history(path).unwrap();
        assert_eq!(next.snapshot_for("server","other").items.len(),0);
        assert!(next.abandon("server","other",ids[0]).is_err());
        next.abandon("server","original",ids[0]).unwrap();assert!(archive.exists());
        next.abandon("server","original",ids[1]).unwrap();assert!(!archive.exists());
        assert!(a.exists()&&b.exists());
        std::fs::remove_dir_all(dir).unwrap();
    }
    #[test]
    fn parses_explorer_arguments() {
        assert_eq!(parse_send_args(&v(&["HomeDrop.exe", "--send", r"C:\Users\me\a b.txt"])), v(&[r"C:\Users\me\a b.txt"]));
        assert_eq!(parse_send_args(&v(&["HomeDrop.exe", "--minimized", "--send", "a.txt", "b.txt", "--other", "c.txt"])), v(&["a.txt", "b.txt"]));
        assert!(parse_send_args(&v(&["HomeDrop.exe"])).is_empty());
        assert!(parse_send_args(&v(&["HomeDrop.exe", "--minimized"])).is_empty());
        assert!(parse_send_args(&v(&["HomeDrop.exe", "--send"])).is_empty());
        assert!(parse_send_args(&v(&["HomeDrop.exe", "stray.txt"])).is_empty());
    }
}

#[cfg(test)]
mod history_scope_tests {
    use super::*;
    #[test]
    fn staged_send_rolls_back_on_commit_failure() {
        let sender = Sender::default();
        let old = owner_key("https://one.example", "old");
        let new = owner_key("https://one.example", "new");
        sender.add(&old, "test.txt", 1, "", "web", "", true);
        let next_id = {
            let mut g = sender.inner.lock().unwrap();
            g.history_path = Some(PathBuf::from("unused.json"));
            g.records[0].status = "delivered".into();
            g.records[0].server_id = Some("one".into());
            g.next_id
        };
        assert!(sender.stage_history(&[old], &new, |_| Err("injected failure".into())).is_err());
        let g = sender.inner.lock().unwrap();
        assert_eq!(g.records.len(), 1);
        assert_eq!(g.next_id, next_id);
    }
    #[test]
    fn history_scope_separates_servers_and_credentials() {
        let sender = Sender::default();
        let owner = owner_key("https://one.example/", "old");
        sender.add(&owner, "test.txt", 1, "", "web", "", true);
        assert_eq!(sender.snapshot_for("https://one.example", "old").items.len(), 1);
        assert!(sender.snapshot_for("https://two.example", "old").items.is_empty());
        assert!(sender.snapshot_for("https://one.example", "new").items.is_empty());
        assert!(sender.snapshot_for("https://one.example", "").items.is_empty());
    }
}
