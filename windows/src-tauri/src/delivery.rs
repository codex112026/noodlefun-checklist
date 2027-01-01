//! Server R5 dedicated delivery. All paths originate at the local picker.
//! A separate, identity-scoped journal survives a lost receipt response.
use crate::{history, receiver::publish_unique, safety};
use serde::{Deserialize, Serialize};
use std::{
    collections::BTreeMap,
    fs::{self, File},
    io::{self, Read, Write},
    path::{Path, PathBuf},
    time::Duration,
};
type Result<T> = std::result::Result<T, String>;
fn err(e: impl std::fmt::Display) -> String {
    e.to_string()
}
fn api_error(e: ureq::Error) -> String {
    match e {
        ureq::Error::Status(n, _) => format!("专属接收 HTTP {n}"),
        _ => "专属接收网络不可用".into(),
    }
}
#[derive(Clone, Deserialize, Serialize, Debug)]
#[serde(rename_all = "PascalCase")]
struct Job {
    #[serde(rename = "ID")]
    id: String,
    role: String,
    name: String,
    folder: String,
    target: String,
    state: String,
    #[serde(rename = "SHA256")]
    digest: String,
    size: u64,
    attempt: u64,
    created: String,
    task: String,
    #[serde(default)]
    category: String,
}
impl Job {
    fn valid(&self, id: &str) -> bool {
        self.id.len() == 32
            && self.id.bytes().all(|b| b.is_ascii_hexdigit())
            && self.target == id
            && !id.is_empty()
            && self.attempt > 0
            && self.size > 0
            && !self.task.is_empty()
            && history::valid_owner_key(&self.digest)
            && matches!(self.state.as_str(), "waiting" | "retry" | "downloading")
            && safety::clean_component(&self.name)
            && (self.folder.is_empty()
                || (self.folder.split('/').count() <= 3
                    && self.folder.split('/').all(safety::clean_component)))
            && (self.category.is_empty() || app_id(&self.role).is_some() && identifier(&self.category))
            && match self.role.as_str() {
                "backup" => {
                    self.folder.is_empty() && self.name.ends_with(".enc") && self.task == self.id
                }
                _ => app_id(&self.role).is_some(),
            }
    }
    fn matches(&self, j: &Job) -> bool {
        self.id == j.id
            && self.attempt == j.attempt
            && self.digest == j.digest
            && self.role == j.role
            && self.target == j.target
            && self.size == j.size
            && self.folder == j.folder
            && self.category == j.category
            && self.name == j.name
    }
}
pub type AppRoots = BTreeMap<String,String>;
fn identifier(s:&str)->bool {
    s.len()<=48 && s.as_bytes().first().is_some_and(|b| b.is_ascii_lowercase()) &&
    s.bytes().all(|b|b.is_ascii_lowercase()||b.is_ascii_digit()||matches!(b,b'_'|b'-'))
}
pub fn app_id(role:&str)->Option<&str> {
    if role=="checklist" {return Some("checklist")}
    role.strip_prefix("app:").filter(|s|identifier(s)&&*s!="backup"&&*s!="checklist")
}
pub fn valid_root_key(key:&str)->bool {
    let (role,cat)=key.split_once('#').unwrap_or((key,""));
    app_id(role).is_some() && (cat.is_empty()||identifier(cat)) && key!="checklist" && !key.ends_with('#')
}
#[derive(Clone,Deserialize,Serialize,Debug)]
pub struct AppGrant {pub id:String,pub name:String}
impl AppGrant {
    pub fn role(&self)->String {if self.id=="checklist"{"checklist".into()}else{format!("app:{}",self.id)}}
}
fn chosen_root<'a>(roots:&'a [String;3],apps:&'a AppRoots,job:&Job)->Option<&'a str>{
    if job.role=="backup" {return Some(&roots[2])}
    app_id(&job.role)?;
    if !job.category.is_empty() {
        if let Some(p)=apps.get(&format!("{}#{}",job.role,job.category)).filter(|p|!p.is_empty()){return Some(p)}
    }
    if job.role=="checklist" {return Some(&roots[1])}
    apps.get(&job.role).map(String::as_str)
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Grants {
    checklist: bool,
    backup: bool,
    backup_keep: usize,
    jobs: Vec<Job>,
    #[serde(default)]
    applications: Vec<AppGrant>,
}
impl Grants {
    fn allows(&self, j: &Job) -> bool {
        match j.role.as_str() {
            "checklist" => self.checklist,
            "backup" => self.backup,
            _ => self.applications.iter().any(|a|a.role()==j.role),
        }
    }
    fn app_list(&self)->Vec<AppGrant>{
        let mut apps=self.applications.clone();
        if self.checklist&&!apps.iter().any(|a|a.id=="checklist"){apps.push(AppGrant{id:"checklist".into(),name:"Checklist 单据".into()})}
        apps
    }
}
#[derive(Clone, Serialize, Deserialize)]
struct Entry {
    job: Job,
    root: PathBuf,
    path: PathBuf,
    key: String,
    proof: Vec<u8>,
    confirmed: bool,
    #[serde(default)]
    rotated: bool,
    updated: u64,
}
#[derive(Clone, Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct State {
    pub checklist: bool,
    pub applications:Vec<AppGrant>,
    pub backup: bool,
    pub backup_keep: usize,
    pub error: Option<String>,
    pub items: Vec<serde_json::Value>,
    pub pending: usize,
}
#[cfg(windows)]
fn protect(data: &[u8], encrypt: bool) -> Result<Vec<u8>> {
    use windows::Win32::{
        Foundation::{LocalFree, HLOCAL},
        Security::Cryptography::*,
    };
    let input = CRYPT_INTEGER_BLOB {
        cbData: data.len() as u32,
        pbData: data.as_ptr() as *mut _,
    };
    let mut out = CRYPT_INTEGER_BLOB::default();
    unsafe {
        if encrypt {
            CryptProtectData(&input, None, None, None, None, 1, &mut out)
        } else {
            CryptUnprotectData(&input, None, None, None, None, 1, &mut out)
        }
        .map_err(|_| "Windows 无法保护本地回执")?;
        if out.cbData == 0 || out.pbData.is_null() {
            return Err("无效回执".into());
        }
        let bytes = std::slice::from_raw_parts(out.pbData, out.cbData as usize).to_vec();
        let _ = LocalFree(Some(HLOCAL(out.pbData.cast())));
        Ok(bytes)
    }
}
#[cfg(all(not(windows), test))]
fn protect(data: &[u8], _: bool) -> Result<Vec<u8>> {
    Ok(data.to_vec())
}
#[cfg(all(not(windows), not(test)))]
fn protect(_: &[u8], _: bool) -> Result<Vec<u8>> {
    Err("需要 Windows 凭据保护".into())
}

fn now() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}
struct Ledger {
    path: PathBuf,
    entries: Vec<Entry>,
}
impl Ledger {
    fn open(root: &Path, server: &str, device: &str) -> Result<Self> {
        let key = crate::sender::owner_key(server, &format!("delivery:{device}"));
        let path = root.join(format!("receipts-{key}.json"));
        let entries: Vec<Entry> = match fs::read(&path) {
            Ok(raw) => serde_json::from_slice(&raw).map_err(|_| "回执日志损坏，已停止专属接收")?,
            Err(e) if e.kind() == io::ErrorKind::NotFound => vec![],
            Err(e) => return Err(err(e)),
        };
        if entries
            .iter()
            .any(|e| !e.job.valid(device) || !e.path.starts_with(&e.root))
        {
            return Err("回执日志身份或路径不符".into());
        }
        Ok(Self { path, entries })
    }
    fn save(&self) -> Result<()> {
        history::write_json(&self.path, &self.entries)
    }
    fn publish(
        &mut self,
        job: &Job,
        root: &Path,
        dir: &Path,
        part: &Path,
        receipt: &str,
    ) -> Result<usize> {
        let (digest, key, size) = safety::hash_file(part).map_err(err)?;
        if digest != job.digest || size != job.size {
            return Err("内容校验失败，未发送成功回执".into());
        }
        let proof = protect(receipt.as_bytes(), true)?;
        let index = self.entries.len();
        let path = publish_unique(dir, &job.name, part, |dest| {
            self.entries.truncate(index);
            self.entries.push(Entry {
                job: job.clone(),
                root: root.to_owned(),
                path: dest.to_owned(),
                key: key.clone(),
                proof: proof.clone(),
                confirmed: false,
                rotated: false,
                updated: now(),
            });
            self.save().map_err(io::Error::other)
        })
        .map_err(err)?;
        if !safety::verified(&path, &job.digest, &key, size) {
            return Err("保存后重新校验失败，未确认".into());
        }
        Ok(index)
    }
    fn rotate(&mut self, root: &Path, keep: usize) -> Result<()> {
        if !(1..=100).contains(&keep) {
            return Ok(());
        }
        let mut valid: Vec<_> = self
            .entries
            .iter()
            .enumerate()
            .filter(|(_, r)| {
                r.job.role == "backup"
                    && r.confirmed
                    && !r.rotated
                    && r.root == root
                    && r.path.parent() == Some(root)
            })
            .map(|(i, _)| i)
            .collect();
        valid.sort_by_key(|i| std::cmp::Reverse((self.entries[*i].job.created.clone(), *i)));
        // A missing or replaced file is neither a deletion candidate nor a retained good backup.
        let mut retained = 0;
        for i in valid {
            let r = &self.entries[i];
            if !safety::verified(&r.path, &r.job.digest, &r.key, r.job.size) {
                continue;
            }
            if retained < keep {
                retained += 1;
                continue;
            }
            safety::remove_managed(&r.path, &r.key, &r.job.digest, r.job.size).map_err(err)?;
            self.entries[i].rotated = true;
            self.save()?;
        }
        Ok(())
    }
    fn visible(&self) -> Vec<serde_json::Value> {
        self.entries.iter().filter(|r|!r.rotated).rev().map(|r|serde_json::json!({
            "id":format!("{}-{}",r.job.id,r.job.attempt),"name":r.job.name,"size":r.job.size,"role":r.job.role,
            "path":r.path,"updatedAt":r.updated,"sender":app_id(&r.job.role).unwrap_or("HomeDrop Server"),
            "status":if r.confirmed{"done"}else{"committing"}
        })).collect()
    }
}
struct Part(PathBuf);
impl Drop for Part {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}
fn subdir(root: &Path, folder: &str) -> Result<PathBuf> {
    let mut d = root.to_owned();
    for p in folder.split('/').filter(|_| !folder.is_empty()) {
        if !safety::clean_component(p) {
            return Err("非法子目录".into());
        }
        d.push(p);
        if let Err(e) = fs::create_dir(&d) {
            if e.kind() != io::ErrorKind::AlreadyExists {
                return Err(err(e));
            }
        }
        d = safety::directory(&d)?;
        if !d.starts_with(root) {
            return Err("子目录超出接收目录".into());
        }
    }
    Ok(d)
}

struct Session<'a> {
    agent: ureq::Agent,
    base: &'a str,
    token: &'a str,
    device: &'a str,
    roots: &'a [String; 3],
    app_roots: &'a AppRoots,
    current: &'a dyn Fn() -> bool,
}
impl Session<'_> {
    fn auth(&self, req: ureq::Request) -> Result<ureq::Request> {
        if !(self.current)() {
            return Err("接收身份或目录已改变".into());
        }
        Ok(req.set("Authorization", &format!("Bearer {}", self.token)))
    }
    fn grants(&self) -> Result<Grants> {
        let g: Grants = self
            .auth(self.agent.get(&format!("{}/api/v1/delivery?applications=1", self.base)))?
            .call()
            .map_err(api_error)?
            .into_json()
            .map_err(|_| "授权清单格式无效")?;
        if g.applications.iter().any(|a|!identifier(&a.id)||a.id=="backup"||a.name.trim().is_empty())||g.jobs.iter().any(|j| !j.valid(self.device) || !g.allows(j)) {
            return Err("收到无效任务，已暂停专属接收".into());
        }
        Ok(g)
    }
    fn root(&self, j: &Job) -> Result<PathBuf> {
        let p=chosen_root(self.roots,self.app_roots,j).unwrap_or("");
        if p.is_empty() {
            return Err(format!("请设置 {} 接收目录", j.role));
        }
        let mut all=self.roots.to_vec();all.extend(self.app_roots.values().cloned());safety::validate_dirs(&all)?;
        safety::directory(Path::new(p))
    }
    fn download(&self, ledger: &mut Ledger, job: &Job) -> Result<usize> {
        let root = self.root(job)?;
        let dir = subdir(&root, &job.folder)?;
        let dest = dir.join(format!(
            ".hd-{}-{}-{}.part",
            job.id,
            job.attempt,
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let mut output = File::create_new(&dest).map_err(err)?;
        let part = Part(dest);
        let response = self
            .auth(
                self.agent
                    .get(&format!("{}/api/v1/delivery/{}/file", self.base, job.id)),
            )?
            .set("X-Destination-Ready", "true")
            .call()
            .map_err(api_error)?;
        let receipt = response
            .header("X-Receipt")
            .filter(|s| s.len() == 48 && s.bytes().all(|b| b.is_ascii_hexdigit()))
            .ok_or("下载回执无效")?
            .to_owned();
        if response.status() != 200 || response.header("X-Content-SHA256") != Some(&job.digest) {
            return Err("服务器摘要与任务不符".into());
        }
        let mut reader = response.into_reader().take(job.size.saturating_add(1));
        let mut buf = [0u8; 65536];
        let mut actual = 0;
        loop {
            let n = reader.read(&mut buf).map_err(err)?;
            if n == 0 {
                break;
            }
            if !(self.current)() {
                return Err("目录或身份已变化".into());
            }
            output.write_all(&buf[..n]).map_err(err)?;
            actual += n as u64;
        }
        if actual != job.size {
            return Err("文件长度校验失败".into());
        }
        output.sync_all().map_err(err)?;
        drop(output);
        let refreshed = self.grants()?;
        if !refreshed.allows(job)
            || !refreshed
                .jobs
                .iter()
                .any(|j| job.matches(j) && j.state == "downloading")
        {
            return Err("任务已撤回或正在核对".into());
        }
        let _guard = crate::IDENTITY_COMMIT.lock().map_err(err)?;
        if !(self.current)() || self.root(job)? != root {
            return Err("接收授权已变化".into());
        }
        ledger.publish(job, &root, &dir, &part.0, &receipt)
    }
    fn confirm(&self, ledger: &mut Ledger, i: usize) -> Result<()> {
        let r = &ledger.entries[i];
        if r.confirmed || r.rotated {
            return Ok(());
        }
        let root = self.root(&r.job)?;
        if r.root != root || !safety::verified(&r.path, &r.job.digest, &r.key, r.job.size) {
            return Err("本地保存内容已变化，未确认".into());
        }
        let receipt =
            String::from_utf8(protect(&r.proof, false)?).map_err(|_| "无法读取本地回执")?;
        let reply: serde_json::Value = self
            .auth(self.agent.post(&format!(
                "{}/api/v1/delivery/{}/receipt",
                self.base, r.job.id
            )))?
            .send_json(
                serde_json::json!({"receipt":receipt,"sha256":r.job.digest,"result":"saved"}),
            )
            .map_err(api_error)?
            .into_json()
            .map_err(err)?;
        if reply["state"] != "delivered" {
            return Err("等待服务器确认".into());
        }
        let r = &mut ledger.entries[i];
        r.confirmed = true;
        r.updated = now();
        r.proof.clear();
        ledger.save()
    }
}
pub fn cycle(
    base: &str,
    token: &str,
    device: &str,
    roots: &[String; 3],
    data: &Path,
    current: &dyn Fn() -> bool,
    saved: &dyn Fn(&str, &str),
) -> Result<State> {
    cycle_routed(base,base,token,device,roots,data,current,saved)
}
/// Local ledger remains bound to the canonical server, not the selected network route.
pub fn cycle_routed(
    scope:&str, base:&str, token:&str, device:&str, roots:&[String;3], data:&Path,
    current:&dyn Fn()->bool, saved:&dyn Fn(&str,&str)
)->Result<State>{
    cycle_apps_routed(scope,base,token,device,roots,&AppRoots::new(),data,current,saved)
}
pub fn cycle_apps_routed(scope:&str,base:&str,token:&str,device:&str,roots:&[String;3],app_roots:&AppRoots,data:&Path,current:&dyn Fn()->bool,saved:&dyn Fn(&str,&str))->Result<State>{
    if !base.starts_with("https://") || device.is_empty() || token.is_empty() {
        return Err("专属接收需要有效的 HTTPS 设备身份".into());
    }
    let sess = Session {
        agent: ureq::AgentBuilder::new()
            .redirects(0)
            .timeout_connect(Duration::from_secs(8))
            .timeout_read(Duration::from_secs(60))
            .timeout_write(Duration::from_secs(15))
            .build(),
        base,
        token,
        device,
        roots,
        app_roots,
        current,
    };
    let identity: serde_json::Value = sess.auth(sess.agent.get(&format!("{}/api/v1/devices/me", base)))?.call().map_err(api_error)?.into_json().map_err(|_| "设备身份响应无效")?;
    if identity["deviceId"].as_str()!=Some(device) || identity["pendingApproval"].as_bool()==Some(true) || !current() { return Err("设备尚未完成注册授权".into()); }
    let g = sess.grants()?;
    let mut ledger = Ledger::open(data, scope, device)?;
    if let Err(e) = safety::validate_dirs(roots).and_then(|_| safety::writable(&roots[0])) {
        return Ok(State {
            checklist: g.checklist,
            applications:g.app_list(),
            backup: g.backup,
            backup_keep: g.backup_keep,
            error: Some(e),
            items: ledger.visible(),
            pending: g.jobs.len(),
        });
    }
    let mut error = None;
    // A previous ACK may have succeeded but its HTTP response was lost. Resubmit
    // the same receipt even when the server no longer lists the job.
    let mut pending = Vec::new();
    for (i, e) in ledger.entries.iter().enumerate() {
        if !e.confirmed
            && g.allows(&e.job)
            && !g
                .jobs
                .iter()
                .any(|j| j.id == e.job.id && !j.matches(&e.job))
            && e.path.is_file()
        {
            pending.push(i);
        }
    }
    for j in &g.jobs {
        if pending.iter().any(|i| ledger.entries[*i].job.matches(j)) {
            continue;
        }
        if ledger
            .entries
            .iter()
            .any(|e| e.confirmed && e.job.matches(j))
        {
            continue;
        }
        match sess.download(&mut ledger, j) {
            Ok(i) => pending.push(i),
            Err(e) => error = Some(e),
        }
    }
    let count = pending.len();
    let mut finished = 0;
    for i in pending {
        if !current() {
            return Err("身份已变化".into());
        }
        if let Err(e) = sess.confirm(&mut ledger, i) {
            error = Some(e);
            continue;
        }
        finished += 1;
        let entry = &ledger.entries[i];
        if current() {
            saved(&entry.job.name, &entry.path.to_string_lossy());
        }
        if entry.job.role == "backup" {
            let root = entry.root.clone();
            match sess.grants() {
                Ok(next) if next.backup && current() => {
                    if let Err(e) = ledger.rotate(&root, next.backup_keep) {
                        error = Some(e)
                    }
                }
                _ => error = Some("保留全部备份，等待重新确认授权".into()),
            }
        }
    }
    Ok(State {
        checklist: g.checklist,
        applications:g.app_list(),
        backup: g.backup,
        backup_keep: g.backup_keep,
        error,
        items: ledger.visible(),
        pending: count.max(g.jobs.len()).saturating_sub(finished),
    })
}
#[cfg(test)]
mod tests {
    use super::*;
    fn job() -> Job {
        Job {
            id: "a".repeat(32),
            role: "backup".into(),
            task: "a".repeat(32),
            category:String::new(),
            name: "backup.enc".into(),
            folder: String::new(),
            target: "A".into(),
            state: "waiting".into(),
            attempt: 1,
            created: "2026".into(),
            digest: "0".repeat(64),
            size: 5,
        }
    }
    #[test]
    fn application_category_paths_never_fall_back_to_normal() {
        let mut j=job();j.role="app:future".into();j.category="ls".into();j.name="bill.pdf".into();
        assert!(j.valid("A"));
        let roots=["normal".into(),"checklist".into(),"backup".into()];
        let mut apps=AppRoots::new();assert_eq!(chosen_root(&roots,&apps,&j),None);
        apps.insert("app:future".into(),"app".into());assert_eq!(chosen_root(&roots,&apps,&j),Some("app"));
        apps.insert("app:future#ls".into(),"category".into());assert_eq!(chosen_root(&roots,&apps,&j),Some("category"));
        j.role="checklist".into();assert_eq!(chosen_root(&roots,&apps,&j),Some("checklist"));
        assert!(!valid_root_key("app:future#../x"));
    }

    #[test]
    fn check_contract() {
        let mut j = job();
        assert!(j.valid("A"));
        assert!(!j.valid("B"));
        j.folder = "../".into();
        assert!(!j.valid("A"));
        j.role = "checklist".into();
        j.name = "a.pdf".into();
        j.folder = "2026/12".into();
        assert!(j.valid("A"));
        j.state = "review".into();
        assert!(!j.valid("A"));
    }
    #[test]
    fn verified_publication_and_rotation() {
        let d = std::env::temp_dir().join(format!("hd-rotate-{}", std::process::id()));
        fs::create_dir_all(&d).unwrap();
        let d = safety::directory(&d).unwrap();
        let mut ledger = Ledger::open(&d, "https://localhost", "A").unwrap();
        let user = d.join("backup.enc");
        fs::write(&user, b"unrelated").unwrap();
        for n in 0..4 {
            let part = d.join(format!("tmp-{n}"));
            fs::write(&part, b"owned").unwrap();
            let mut j = job();
            j.created = format!("2026-{n}");
            j.digest = safety::hash_file(&part).unwrap().0;
            let i = ledger.publish(&j, &d, &d, &part, "test").unwrap();
            let _ = fs::remove_file(part);
            ledger.entries[i].confirmed = n != 2;
        }
        ledger.save().unwrap();
        let mut ledger = Ledger::open(&d, "https://localhost", "A").unwrap();
        fs::write(&ledger.entries[1].path, b"other").unwrap();
        ledger.rotate(&d, 1).unwrap();
        assert!(!ledger.entries[0].path.exists());
        for i in 1..4 {
            assert!(ledger.entries[i].path.exists());
        }
        assert_eq!(fs::read(user).unwrap(), b"unrelated");
        assert!(Ledger::open(&d, "https://localhost", "B")
            .unwrap()
            .entries
            .is_empty());
        fs::remove_dir_all(d).unwrap();
    }
}
