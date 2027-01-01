//! HomeDrop receiver: polls the server inbox, downloads pending transfers into the
//! configured fixed directory, verifies SHA-256, never overwrites an existing file,
//! and then confirms completion to the server.
//!
//! This module has no dependency on Tauri so it can be tested on its own.

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs::{self, File, OpenOptions};
use std::io::{ErrorKind, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const RETRY_AFTER_ERROR: Duration = Duration::from_secs(30);
const MAX_DOWNLOAD_ATTEMPTS: u32 = 6;

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferRecord {
    pub id: String,
    pub name: String,
    pub size: u64,
    pub sender: String,
    /// "downloading" | "done" | "error"
    pub status: String,
    pub received: u64,
    pub path: Option<String>,
    pub error: Option<String>,
    pub updated_at: u64,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReceiverSnapshot {
    pub running:bool,
    pub checked_at:u64,
    pub items: Vec<TransferRecord>,
    pub error: Option<String>,
    /// True while the local-network address of the server is in use.
    pub using_lan: bool,
}

#[derive(Deserialize)]
struct InboxItem {
    id: String,
    name: String,
    size: u64,
    sha256: String,
    #[serde(default, rename = "senderName")]
    sender_name: String,
}

#[derive(Deserialize)]
struct Inbox {
    #[serde(default)]
    items: Vec<InboxItem>,
}

#[derive(Default)]
struct Inner {
    server: String,
    dir: String,
    records: Vec<TransferRecord>,
    owner: String,
    archived: HashMap<String, Vec<TransferRecord>>,
    history_path: Option<PathBuf>,
    /// Files already saved locally whose completion has not yet been confirmed to the server.
    saved: HashMap<String, (PathBuf, String)>,
    retry_after: HashMap<String, Instant>,
    last_error: Option<String>,
    running:bool,
    checked_at:u64,
    lan: String,
    using_lan: bool,
}

#[derive(Default)]
pub struct Receiver {
    inner: Mutex<Inner>,
    resolver: crate::net::Resolver,
}

fn history_owner(server: &str, token: &str) -> String {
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

/// Make a server-supplied file name safe to use on Windows.
pub fn sanitize_name(name: &str) -> String {
    let mut s: String = name
        .chars()
        .map(|c| if c.is_control() || "<>:\"/\\|?*".contains(c) { '_' } else { c })
        .collect();
    s = s.trim_matches(|c| c == ' ' || c == '.').to_string();
    if s.is_empty() {
        s = "file".to_string();
    }
    if s.chars().count() > 180 {
        let ext = Path::new(&s).extension().and_then(|e| e.to_str()).map(|e| e.to_string());
        let mut cut: String = s.chars().take(150).collect();
        if let Some(e) = ext {
            if e.chars().count() <= 20 {
                cut.push('.');
                cut.push_str(&e);
            }
        }
        s = cut;
    }
    let stem = s.split('.').next().unwrap_or("").to_ascii_uppercase();
    let reserved = matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        || (stem.len() == 4
            && (stem.starts_with("COM") || stem.starts_with("LPT"))
            && stem.as_bytes()[3].is_ascii_digit()
            && stem.as_bytes()[3] != b'0');
    if reserved {
        s = format!("_{}", s);
    }
    s
}

/// Atomically create an empty placeholder with a name that does not exist yet
/// ("a.txt", "a (1).txt", "a (2).txt", ...). Never touches an existing file.
pub fn reserve_unique(dir: &Path, name: &str) -> std::io::Result<PathBuf> {
    let p = Path::new(name);
    let stem = p.file_stem().and_then(|s| s.to_str()).unwrap_or("file").to_string();
    let ext = p.extension().and_then(|s| s.to_str()).map(|e| format!(".{}", e)).unwrap_or_default();
    for i in 0..10000u32 {
        let candidate = if i == 0 { name.to_string() } else { format!("{} ({}){}", stem, i, ext) };
        let path = dir.join(&candidate);
        match OpenOptions::new().write(true).create_new(true).open(&path) {
            Ok(_) => return Ok(path),
            Err(e) if e.kind() == ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        }
    }
    Err(std::io::Error::new(ErrorKind::AlreadyExists, "too many files with the same name"))
}

// MoveFileW fails if the destination exists, including on FAT/exFAT.
#[cfg(windows)]
fn publish_no_replace(part: &Path, target: &Path) -> std::io::Result<()> {
    use std::os::windows::ffi::OsStrExt;
    #[link(name = "kernel32")]
    extern "system" { fn MoveFileW(from: *const u16, to: *const u16) -> i32; }
    let from: Vec<u16> = part.as_os_str().encode_wide().chain(Some(0)).collect();
    let to: Vec<u16> = target.as_os_str().encode_wide().chain(Some(0)).collect();
    if unsafe { MoveFileW(from.as_ptr(), to.as_ptr()) } != 0 { Ok(()) }
    else { Err(std::io::Error::last_os_error()) }
}
#[cfg(not(windows))]
fn publish_no_replace(part: &Path, target: &Path) -> std::io::Result<()> {
    fs::hard_link(part, target)
}

/// Publish without overwriting an existing file or creating an empty placeholder.
pub(crate) fn publish_unique(dir: &Path, name: &str, part: &Path,
    mut journal: impl FnMut(&Path) -> std::io::Result<()>) -> std::io::Result<PathBuf> {
    let p = Path::new(name);
    let stem = p.file_stem().and_then(|s| s.to_str()).unwrap_or("file");
    let ext = p.extension().and_then(|s| s.to_str()).map(|e| format!(".{}", e)).unwrap_or_default();
    for i in 0..10000u32 {
        let candidate = dir.join(if i == 0 { name.to_string() } else { format!("{} ({}){}", stem, i, ext) });
        if candidate.try_exists()? { continue; }
        journal(&candidate)?;
        match publish_no_replace(part, &candidate) {
            Ok(()) => return Ok(candidate),
            Err(e) if e.kind() == ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        }
    }
    Err(std::io::Error::new(ErrorKind::AlreadyExists, "too many files with the same name"))
}

/// Reuse a saved file only when its current contents match the server payload.
fn verified_saved(path: &Path, item: &InboxItem) -> Option<String> {
    let mut file = File::open(path).ok()?;
    if file.metadata().ok()?.len() != item.size { return None; }
    let mut hash = Sha256::new();
    let mut buf = [0u8; 65536];
    loop {
        let n = file.read(&mut buf).ok()?;
        if n == 0 { break; }
        hash.update(&buf[..n]);
    }
    let sha = hex(&hash.finalize());
    if sha.eq_ignore_ascii_case(&item.sha256) { Some(sha) } else { None }
}

fn auth(token: &str) -> String {
    format!("Bearer {}", token)
}

fn agent() -> ureq::Agent {
    ureq::AgentBuilder::new().redirects(0)
        .timeout_connect(Duration::from_secs(10))
        .timeout_read(Duration::from_secs(70))
        .timeout_write(Duration::from_secs(30))
        .build()
}

fn describe(e: &ureq::Error) -> String {
    match e {
        ureq::Error::Status(code, resp) => {
            let body = resp.status_text().to_string();
            format!("HTTP {} {}", code, body)
        }
        ureq::Error::Transport(t) => format!("网络错误：{}", t),
    }
}

impl Receiver {
    pub fn new() -> Arc<Receiver> {
        Arc::new(Receiver::default())
    }

    pub fn load_history(&self, path: PathBuf) -> Result<(), String> {
        let mut g = self.inner.lock().unwrap();
        match crate::history_db::read_snapshot(&path) {
            Ok(raw) => { g.archived = serde_json::from_slice(&raw).map_err(|e| e.to_string())?; }
            Err(e) => return Err(e.to_string()),
        }
        g.history_path = Some(path);
        Ok(())
    }

    fn persist_history(g: &Inner) -> Result<(), String> {
        let path = g.history_path.as_ref().ok_or("历史存储尚未初始化")?;
        crate::history_db::write_snapshot(path, &Self::history_value(g)?)
    }

    fn history_value(g: &Inner) -> Result<serde_json::Value, String> {
        let mut histories = g.archived.clone();
        if !g.owner.is_empty() { histories.insert(g.owner.clone(), g.records.clone()); }
        // In-flight records are not resumable from this history alone.
        for records in histories.values_mut() { records.retain(|r| r.status == "done" || r.status == "committing"); }
        serde_json::to_value(histories).map_err(|e| e.to_string())
    }

    pub(crate) fn stage_history(&self, sources: &[String], new: &str, commit: impl FnOnce(serde_json::Value) -> Result<(), String>) -> Result<(), String> {
        let mut g = self.inner.lock().unwrap();
        if g.history_path.is_none() { return Err("历史存储尚未初始化".into()); }
        let previous = g.records.clone();
        let archived = g.archived.clone();
        for old in sources {
        let source = if &g.owner == old { g.records.clone() } else { g.archived.get(old).cloned().unwrap_or_default() };
        let dest = if g.owner == new { &mut g.records } else { g.archived.entry(new.into()).or_default() };
        for r in source.into_iter().filter(|r| r.status == "done" && r.error.is_none()) {
            if !dest.iter().any(|n| n.id == r.id) { dest.push(r); }
        }
        }
        if let Err(e) = Self::history_value(&g).and_then(commit) { g.records = previous; g.archived = archived; return Err(e); }
        Ok(())
    }

    pub fn clear_finished(&self, token: &str) -> Result<(), String> {
        let mut g = self.inner.lock().unwrap();
        if token.is_empty() || g.server.is_empty() || g.history_path.is_none() { return Err("历史存储尚未初始化或设备未连接".into()); }
        let owner = history_owner(&g.server, token);
        let previous = g.records.clone();
        let archived = g.archived.clone();
        if g.owner == owner {
            let pending = g.saved.keys().cloned().collect::<std::collections::HashSet<_>>();
            g.records.retain(|r| r.status != "done" || r.error.is_some() || pending.contains(&r.id));
        } else if let Some(records) = g.archived.get_mut(&owner) {
            records.retain(|r| r.status != "done" || r.error.is_some());
        }
        if let Err(e) = Self::persist_history(&g) { g.records = previous; g.archived = archived; return Err(e); }
        Ok(())
    }

    pub fn configure(&self, server: &str, dir: &str, lan: &str) {
        let mut g = self.inner.lock().unwrap();
        g.server = server.trim().trim_end_matches('/').to_string();
        g.dir = dir.trim().to_string();
        g.lan = lan.trim().trim_end_matches('/').to_string();
    }

    pub fn resolver(&self) -> &crate::net::Resolver {
        &self.resolver
    }

    /// The address to use right now: the server's local-network address when it answers, otherwise the public one.
    /// Blocking (short probes, cached). Empty until the front end has handed over the server address.
    pub fn effective_server(&self) -> String {
        let (wan, lan) = {
            let g = self.inner.lock().unwrap();
            (g.server.clone(), g.lan.clone())
        };
        if wan.is_empty() {
            return wan;
        }
        let r = self.resolver.resolve(&wan, &lan);
        self.inner.lock().unwrap().using_lan = r.is_lan;
        r.base
    }

    /// The server URL the UI configured (empty until the front end has loaded its settings).
    pub fn server(&self) -> String {
        self.inner.lock().unwrap().server.clone()
    }

    pub fn snapshot(&self) -> ReceiverSnapshot {
        let g = self.inner.lock().unwrap();
        ReceiverSnapshot { running:g.running, checked_at:g.checked_at, items: g.records.clone(), error: g.last_error.clone(), using_lan: g.using_lan }
    }

    pub fn snapshot_for(&self, token: &str) -> ReceiverSnapshot {
        let g = self.inner.lock().unwrap();
        let owner = history_owner(&g.server, token);
        let current = !token.is_empty() && owner == g.owner;
        ReceiverSnapshot {
            running:current && g.running && !g.dir.is_empty(),
            checked_at:if current{g.checked_at}else{0},
            items: if token.is_empty() { Vec::new() } else if current { g.records.clone() } else { g.archived.get(&owner).cloned().unwrap_or_default() },
            error: if current { g.last_error.clone() } else { None },
            using_lan: current && g.using_lan,
        }
    }

    // Only the single background poller changes the active record scope.
    fn activate(g: &mut Inner, owner: String) {
        if g.owner == owner { return; }
        let previous = std::mem::replace(&mut g.owner, owner);
        let records = std::mem::take(&mut g.records);
        if !previous.is_empty() { g.archived.insert(previous, records); }
        let active = g.owner.clone();
        g.records = g.archived.remove(&active).unwrap_or_default();
        g.saved.clear();
        g.retry_after.clear();
        g.last_error = None;
        g.checked_at = 0;
    }

    fn set_error(&self, msg: Option<String>) {
        self.inner.lock().unwrap().last_error = msg;
    }

    fn upsert(&self, rec: TransferRecord) {
        let mut g = self.inner.lock().unwrap();
        if let Some(existing) = g.records.iter_mut().find(|r| r.id == rec.id) {
            *existing = rec;
        } else {
            g.records.insert(0, rec);
        }
        if let Err(e) = Self::persist_history(&g) { g.last_error = Some(format!("历史保存失败：{}", e)); }
    }

    /// One poll cycle: fetch the inbox and process every pending transfer.
    ///
    /// With `wait_secs` > 0 the server holds the inbox request open until something arrives (long poll): one quiet
    /// connection instead of asking every few seconds. Returns false if the server could not be reached.
    pub fn poll_once(&self, token: &str, notify: &dyn Fn(), saved: &dyn Fn(&str, &str), wait_secs: u64, valid: &dyn Fn() -> bool) -> bool {
        if !valid() { return false; }
        let (configured, dir, lan, owner) = {
            let mut g = self.inner.lock().unwrap();
            let owner = history_owner(&g.server, token);
            Self::activate(&mut g, owner.clone());
            (g.server.clone(), g.dir.clone(), g.lan.clone(), owner)
        };
        if configured.is_empty() {
            return false;
        }
        if dir.is_empty() {
            self.set_error(Some("尚未选择接收目录，文件不会自动接收".into()));
            notify();
            return false;
        }
        let resolved = self.resolver.resolve(&configured, &lan);
        if !valid() { return false; }
        let server = resolved.base;
        self.inner.lock().unwrap().using_lan = resolved.is_lan;
        let dir_path = PathBuf::from(&dir);
        if let Err(e) = crate::safety::writable(&dir) {
            self.set_error(Some(format!("无法使用接收目录：{}", e)));
            notify();
            return false;
        }

        let agent = agent();
        if crate::safety::writable(&dir).is_err() { self.set_error(Some("普通接收目录不可写".into())); notify(); return false; }
        let identity = agent.get(&format!("{}/api/v1/devices/me", server)).set("Authorization", &auth(token)).call().ok().and_then(|r| r.into_json::<serde_json::Value>().ok());
        if !identity.as_ref().is_some_and(|v| v["deviceId"].as_str().is_some_and(|id| !id.is_empty()) && v["pendingApproval"].as_bool()!=Some(true)) || !valid() { self.set_error(Some("设备身份未获授权或暂不可验证".into())); notify(); return false; }
        let query = if wait_secs > 0 { format!("?wait={}", wait_secs) } else { String::new() };
        self.inner.lock().unwrap().checked_at=now_secs();
        let inbox = match agent
            .get(&format!("{}/api/v1/transfers{}", server, query))
            .set("Authorization", &auth(token))
            .call()
        {
            Ok(r) => match r.into_json::<Inbox>() {
                Ok(i) => i,
                Err(e) => {
                    self.set_error(Some(format!("收件箱响应无法解析：{}", e)));
                    notify();
                    return false;
                }
            },
            Err(ureq::Error::Status(401, _)) | Err(ureq::Error::Status(403, _)) => {
                self.set_error(Some("设备凭证无效，请重新配对".into()));
                notify();
                return false;
            }
            Err(e) => {
                // The local address may have stopped answering (left the home network): choose again next time.
                self.resolver.invalidate();
                self.set_error(Some(format!("无法读取收件箱：{}", describe(&e))));
                notify();
                return false;
            }
        };
        if !valid() { return false; }
        let had_error = self.inner.lock().unwrap().last_error.is_some();
        self.set_error(None);
        if had_error {
            notify();
        }

        clean_stale_parts(&dir_path, &inbox.items, &owner);

        for item in inbox.items {
            if !valid() { return false; }
            {
                let g = self.inner.lock().unwrap();
                if let Some(t) = g.retry_after.get(&item.id) {
                    if Instant::now() < *t {
                        continue;
                    }
                }
            }
            self.handle_item(&agent, &server, token, &dir_path, &item, notify, saved, valid);
        }
        true
    }

    fn record_for(&self, item: &InboxItem, status: &str, received: u64, path: Option<String>, error: Option<String>) -> TransferRecord {
        TransferRecord {
            id: item.id.clone(),
            name: item.name.clone(),
            size: item.size,
            sender: item.sender_name.clone(),
            status: status.to_string(),
            received,
            path,
            error,
            updated_at: now_secs(),
        }
    }

    fn fail(&self, item: &InboxItem, msg: String, notify: &dyn Fn()) {
        self.inner.lock().unwrap().retry_after.insert(item.id.clone(), Instant::now() + RETRY_AFTER_ERROR);
        self.upsert(self.record_for(item, "error", 0, None, Some(msg)));
        notify();
    }

    fn confirm(&self, agent: &ureq::Agent, server: &str, token: &str, id: &str, sha: &str) -> Result<(), String> {
        agent
            .post(&format!("{}/api/v1/transfers/{}/complete", server, id))
            .set("Authorization", &auth(token))
            .send_json(serde_json::json!({ "sha256": sha }))
            .map(|_| ())
            .map_err(|e| describe(&e))
    }

    #[allow(clippy::too_many_arguments)]
    fn handle_item(&self, agent: &ureq::Agent, server: &str, token: &str, dir: &Path, item: &InboxItem, notify: &dyn Fn(), saved: &dyn Fn(&str, &str), valid: &dyn Fn() -> bool) {
        if !valid() { return; }
        let part = dir.join(format!(".homedrop-{}-{}.part", self.inner.lock().unwrap().owner, item.id));
        // Already saved locally earlier, only the confirmation to the server is missing.
        let candidate = {
            let g = self.inner.lock().unwrap();
            g.saved.get(&item.id).map(|(p, _)| p.clone()).or_else(|| {
                g.records.iter().find(|r| r.id == item.id && (r.status == "done" || r.status == "committing"))
                    .and_then(|r| r.path.as_ref()).map(PathBuf::from)
            })
        };
        let previously_saved = candidate.and_then(|path| verified_saved(&path, item).map(|sha| (path, sha)));
        if !valid() { return; }
        if previously_saved.is_none() {
            self.inner.lock().unwrap().saved.remove(&item.id);
        }
        if let Some((path, sha)) = previously_saved {
            if !valid() { return; }
            // A crash after linking may leave the original partial file.
            let _ = fs::remove_file(&part);
            let result = self.confirm(agent, server, token, &item.id, &sha);
            if !valid() { return; }
            match result {
                Ok(()) => {
                    self.inner.lock().unwrap().saved.remove(&item.id);
                    self.upsert(self.record_for(item, "done", item.size, Some(path.display().to_string()), None));
                }
                Err(e) => {
                    self.inner.lock().unwrap().retry_after.insert(item.id.clone(), Instant::now() + RETRY_AFTER_ERROR);
                    self.upsert(self.record_for(item, "done", item.size, Some(path.display().to_string()), Some(format!("已保存，向服务器确认失败，稍后重试：{}", e))));
                }
            }
            notify();
            return;
        }

        let resumed = part.metadata().map(|m| m.len() > 0).unwrap_or(false);
        self.upsert(self.record_for(item, "downloading", 0, None, None));
        notify();

        let sha = match self.download(agent, server, token, item, &part, notify, valid) {
            Ok(sha) => sha,
            Err((msg, keep_partial)) => {
                if !keep_partial {
                    let _ = fs::remove_file(&part);
                }
                if valid() { self.fail(item, msg, notify); }
                return;
            }
        };
        let _ = resumed;
        if !valid() { return; }

        // Serialize the local commit with credential and server changes. Never hold
        // this guard across network requests or UI callbacks.
        let commit_guard = crate::IDENTITY_COMMIT.lock().unwrap();
        if !valid() { return; }
        let safe = sanitize_name(&item.name);
        // Journal each candidate before publishing the verified payload
        // without replacing any existing destination.
        let target = match publish_unique(dir, &safe, &part, |target| {
            let mut g = self.inner.lock().unwrap();
            let previous = g.records.clone();
            let record = self.record_for(item, "committing", item.size,
                Some(target.display().to_string()), Some("等待完成本地保存".into()));
            g.records.retain(|r| r.id != item.id);
            g.records.insert(0, record);
            let result = if g.history_path.is_none() {
                Err("接收历史存储尚未初始化".into())
            } else { Self::persist_history(&g) };
            if result.is_err() { g.records = previous; }
            result.map_err(|e| std::io::Error::new(ErrorKind::Other, e))
        }) {
            Ok(p) => p,
            Err(e) => {
                drop(commit_guard);
                self.fail(item, format!("安全保存文件失败，已保留下载数据：{}", e), notify);
                return;
            }
        };
        if verified_saved(&target,item).as_deref()!=Some(&sha) {
            drop(commit_guard);
            self.fail(item,"落盘文件复核失败，尚未确认接收".into(),notify);
            return;
        }
        let _ = fs::remove_file(&part);
        let shown = target.display().to_string();
        self.inner.lock().unwrap().saved.insert(item.id.clone(), (target.clone(), sha.clone()));
        self.upsert(self.record_for(item, "done", item.size, Some(shown.clone()), Some("已保存，等待服务器确认".into())));
        drop(commit_guard);
        if !valid() { return; }
        saved(&item.name, &shown);

        if !valid() { return; }
            let result = self.confirm(agent, server, token, &item.id, &sha);
            if !valid() { return; }
            match result {
            Ok(()) => {
                self.inner.lock().unwrap().saved.remove(&item.id);
                self.upsert(self.record_for(item, "done", item.size, Some(shown), None));
            }
            Err(e) => {
                self.inner.lock().unwrap().retry_after.insert(item.id.clone(), Instant::now() + RETRY_AFTER_ERROR);
                self.upsert(self.record_for(item, "done", item.size, Some(shown), Some(format!("已保存，向服务器确认失败，稍后重试：{}", e))));
            }
        }
        notify();
    }

    /// Download into `part`, resuming a previous partial download when possible.
    /// Err = (message, keep_partial_file). Network trouble keeps the partial file so the next attempt continues.
    fn download(&self, agent: &ureq::Agent, server: &str, token: &str, item: &InboxItem, part: &Path, notify: &dyn Fn(), valid: &dyn Fn() -> bool) -> Result<String, (String, bool)> {
        let mut attempts = 0u32;
        loop {
            if !valid() { return Err(("设备身份已变化".into(), true)); }
            match self.download_once(agent, server, token, item, part, notify, valid) {
                Ok(sha) => return Ok(sha),
                Err(DlErr::Fatal(m)) => return Err((m, false)),
                Err(DlErr::Transient(m)) => {
                    if !valid() { return Err(("设备身份已变化".into(), true)); }
                    attempts += 1;
                    if attempts > MAX_DOWNLOAD_ATTEMPTS {
                        return Err((format!("网络中断，稍后会自动接着下载：{}", m), true));
                    }
                    std::thread::sleep(Duration::from_secs(std::cmp::min(1u64 << attempts.min(5), 30)));
                }
            }
        }
    }

    fn download_once(&self, agent: &ureq::Agent, server: &str, token: &str, item: &InboxItem, part: &Path, notify: &dyn Fn(), valid: &dyn Fn() -> bool) -> Result<String, DlErr> {
        if !valid() { return Err(DlErr::Transient("设备身份已变化".into())); }
        let mut existing = part.metadata().map(|m| m.len()).unwrap_or(0);
        if existing > item.size {
            let _ = fs::remove_file(part);
            existing = 0;
        }
        let mut hasher = Sha256::new();
        if existing > 0 {
            // Re-hash what we already have so the final checksum covers the whole file.
            let ok = (|| -> std::io::Result<()> {
                let mut f = File::open(part)?;
                let mut buf = vec![0u8; 1 << 20];
                loop {
                    let n = f.read(&mut buf)?;
                    if n == 0 {
                        return Ok(());
                    }
                    hasher.update(&buf[..n]);
                }
            })();
            if ok.is_err() {
                let _ = fs::remove_file(part);
                hasher = Sha256::new();
                existing = 0;
            }
        }

        if !valid() { return Err(DlErr::Transient("设备身份已变化".into())); }
        let url = format!("{}/api/v1/transfers/{}/download", server, item.id);
        let mut req = agent.get(&url).set("Authorization", &auth(token));
        if existing > 0 {
            req = req.set("Range", &format!("bytes={}-", existing));
        }
        let resp = match req.call() {
            Ok(r) => r,
            Err(ureq::Error::Status(404, _)) | Err(ureq::Error::Status(410, _)) => {
                return Err(DlErr::Fatal("文件已不在服务器上（可能已过期）".into()))
            }
            Err(ureq::Error::Status(401, _)) | Err(ureq::Error::Status(403, _)) => return Err(DlErr::Fatal("设备凭证无效，请重新配对".into())),
            Err(ureq::Error::Status(416, _)) => {
                let _ = fs::remove_file(part);
                return Err(DlErr::Transient("续传位置无效，重新下载".into()));
            }
            Err(e) => return Err(DlErr::Transient(describe(&e))),
        };

        let mut received: u64;
        let mut file = if existing > 0 && resp.status() == 206 {
            received = existing;
            OpenOptions::new().append(true).open(part).map_err(|e| DlErr::Fatal(format!("无法写入临时文件：{}", e)))?
        } else {
            // Server ignored Range (or nothing to resume): start from the beginning.
            hasher = Sha256::new();
            received = 0;
            File::create(part).map_err(|e| DlErr::Fatal(format!("无法创建临时文件：{}", e)))?
        };

        let mut reader = resp.into_reader();
        let mut buf = vec![0u8; 256 * 1024];
        let mut last_emit = Instant::now();
        loop {
            if !valid() { return Err(DlErr::Transient("设备身份已变化".into())); }
            let n = reader.read(&mut buf).map_err(|e| DlErr::Transient(format!("下载中断：{}", e)))?;
            if n == 0 {
                break;
            }
            if !valid() { return Err(DlErr::Transient("设备身份已变化".into())); }
            file.write_all(&buf[..n]).map_err(|e| DlErr::Fatal(format!("写入失败：{}", e)))?;
            hasher.update(&buf[..n]);
            received += n as u64;
            if last_emit.elapsed() >= Duration::from_millis(300) {
                last_emit = Instant::now();
                self.upsert(self.record_for(item, "downloading", received, None, None));
                notify();
            }
        }
        file.flush().map_err(|e| DlErr::Fatal(format!("写入失败：{}", e)))?;
        file.sync_all().map_err(|e| DlErr::Fatal(format!("写入失败：{}", e)))?;
        drop(file);
        if received < item.size {
            return Err(DlErr::Transient(format!("只收到 {} / {} 字节", received, item.size)));
        }
        if received > item.size {
            return Err(DlErr::Fatal(format!("文件大小不一致（收到 {}，应为 {}）", received, item.size)));
        }
        let sha = hex(&hasher.finalize());
        if !sha.eq_ignore_ascii_case(&item.sha256) {
            return Err(DlErr::Fatal("SHA-256 校验失败，已丢弃".into()));
        }
        Ok(sha)
    }
}

enum DlErr {
    Transient(String),
    Fatal(String),
}

/// Remove leftover partial downloads whose transfer is gone from the inbox (expired or removed).
fn clean_stale_parts(dir: &Path, inbox: &[InboxItem], owner: &str) {
    let prefix = format!(".homedrop-{}-", owner);
    let entries = match fs::read_dir(dir) {
        Ok(e) => e,
        Err(_) => return,
    };
    for e in entries.flatten() {
        let name = e.file_name().to_string_lossy().to_string();
        if let Some(id) = name.strip_prefix(prefix.as_str()).and_then(|n| n.strip_suffix(".part")) {
            if inbox.iter().any(|i| i.id == id) {
                continue;
            }
            let old = e
                .metadata()
                .and_then(|m| m.modified())
                .map(|t| t.elapsed().map(|d| d > Duration::from_secs(24 * 3600)).unwrap_or(false))
                .unwrap_or(false);
            if old {
                let _ = fs::remove_file(e.path());
            }
        }
    }
}

/// Run the polling loop on a background thread. `token` is called every cycle so a
/// changed or removed credential takes effect without restarting. `saved(name, path)` fires
/// once for every file that has been completely received and stored.
pub fn spawn_loop<T, N, S, E>(rx: Arc<Receiver>, token: T, epoch: E, notify: N, saved: S, interval: Duration)
where
    T: Fn() -> Option<String> + Send + 'static,
    E: Fn() -> u64 + Send + 'static,
    N: Fn() + Send + Sync + 'static,
    S: Fn(&str, &str) + Send + Sync + 'static,
{
    std::thread::spawn(move || {
        struct Worker(Arc<Receiver>);
        impl Drop for Worker {
            fn drop(&mut self){
                let mut g=self.0.inner.lock().unwrap_or_else(|e|e.into_inner());
                g.running=false;
                g.last_error=Some("后台接收线程已停止，请重新启动".into());
            }
        }
        let _worker=Worker(rx.clone());
        rx.inner.lock().unwrap().running=true;
        let mut failures: u32 = 0;
        loop {
            let mut ok = false;
            let start_epoch = epoch();
            if let Some(t) = token() {
                if !t.is_empty() {
                    // One request held open for up to 50 s: the server answers the moment a file arrives.
                    let scope = rx.server();
                    ok = rx.poll_once(&t, &notify, &saved, 50, &|| epoch() == start_epoch && rx.server() == scope && token().as_deref() == Some(t.as_str()));
                }
            }
            failures = if ok { 0 } else { failures + 1 };
            // Success: ask again at once (the waiting already happened on the server).
            // Failure or not configured yet: pause, growing up to 30 s, so an idle PC stays idle.
            if !ok {
                let pause = std::cmp::min(interval.as_secs().max(1) * (1u64 << std::cmp::min(failures - 1, 3)), 30);
                for _ in 0..pause { if epoch()!=start_epoch {break;} std::thread::sleep(Duration::from_secs(1)); }
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cancelled_poll_does_not_activate_identity() {
        let rx = Receiver::default();
        rx.configure("https://example.invalid", "", "");
        assert!(!rx.poll_once("old", &|| panic!("unexpected notification"), &|_, _| panic!("unexpected save"), 0, &|| false));
        assert!(rx.inner.lock().unwrap().owner.is_empty());
    }

    #[test]
    fn saved_file_requires_matching_contents() {
        let path = std::env::temp_dir().join(format!("hd-saved-{}-{}", std::process::id(), now_secs()));
        fs::write(&path, b"abc").unwrap();
        let item = InboxItem { id: "test".into(), name: "file".into(), size: 3,
            sha256: hex(&Sha256::digest(b"abc")), sender_name: "peer".into() };
        assert_eq!(verified_saved(&path, &item), Some(item.sha256.clone()));
        fs::write(&path, b"xyz").unwrap();
        assert!(verified_saved(&path, &item).is_none());
        fs::remove_file(&path).unwrap();
        assert!(verified_saved(&path, &item).is_none());
    }

    #[test]
    fn sanitizes_windows_names() {
        assert_eq!(sanitize_name("a:b*c?.txt"), "a_b_c_.txt");
        assert_eq!(sanitize_name("CON.txt"), "_CON.txt");
        assert_eq!(sanitize_name("com1"), "_com1");
        assert_eq!(sanitize_name("COM0.txt"), "COM0.txt");
        assert_eq!(sanitize_name("..."), "file");
        assert_eq!(sanitize_name("名字 含空格.jpg"), "名字 含空格.jpg");
        assert_eq!(sanitize_name("trail. "), "trail");
    }

    #[test]
    fn publish_preserves_racing_destination_and_journals_first() {
        let d = std::env::temp_dir().join(format!("hd-publish-{}", std::process::id()));
        fs::create_dir_all(&d).unwrap();
        let part = d.join("payload.part");
        fs::write(&part, b"payload").unwrap();
        let mut calls = 0;
        let result = publish_unique(&d, "file.txt", &part, |path| {
            calls += 1;
            if calls == 1 { fs::write(path, b"existing")?; }
            Ok(())
        }).unwrap();
        assert_eq!(calls, 2);
        assert_eq!(fs::read(d.join("file.txt")).unwrap(), b"existing");
        assert_eq!(fs::read(result).unwrap(), b"payload");
        fs::remove_dir_all(d).unwrap();
    }

    #[test]
    fn never_overwrites() {
        let d = std::env::temp_dir().join(format!("hd-test-{}", now_secs() * 1000 + std::process::id() as u64));
        fs::create_dir_all(&d).unwrap();
        fs::write(d.join("a.txt"), b"old").unwrap();
        let p = reserve_unique(&d, "a.txt").unwrap();
        assert_eq!(p.file_name().unwrap(), "a (1).txt");
        let p2 = reserve_unique(&d, "a.txt").unwrap();
        assert_eq!(p2.file_name().unwrap(), "a (2).txt");
        assert_eq!(fs::read(d.join("a.txt")).unwrap(), b"old");
        let _ = fs::remove_dir_all(&d);
    }
}

#[cfg(test)]
mod receiver_scope_tests {
    use super::*;
    #[test]
    fn staged_receive_rolls_back_on_commit_failure() {
        let rx = Receiver::default();
        let old = history_owner("https://one.example", "old");
        let new = history_owner("https://one.example", "new");
        {
            let mut g = rx.inner.lock().unwrap();
            g.history_path = Some(PathBuf::from("unused.json"));
            g.archived.insert(old.clone(), vec![TransferRecord { id: "one".into(), name: "file".into(), size: 1, sender: "peer".into(), status: "done".into(), received: 1, path: None, error: None, updated_at: 1 }]);
        }
        assert!(rx.stage_history(&[old.clone()], &new, |_| Err("injected failure".into())).is_err());
        let g = rx.inner.lock().unwrap();
        assert!(!g.archived.contains_key(&new));
        assert_eq!(g.archived[&old].len(), 1);
    }
    #[test]
    fn scopes_hide_other_credentials_and_restore_records() {
        let rx = Receiver::default();
        rx.configure("https://one.example", "", "");
        let owner = history_owner("https://one.example", "old");
        Receiver::activate(&mut rx.inner.lock().unwrap(), owner);
        rx.upsert(TransferRecord { id: "one".into(), name: "file".into(), size: 1, sender: "peer".into(), status: "done".into(), received: 1, path: None, error: None, updated_at: 1 });
        assert_eq!(rx.snapshot_for("old").items.len(), 1);
        assert!(rx.snapshot_for("new").items.is_empty());
        assert!(rx.snapshot_for("").items.is_empty());
        Receiver::activate(&mut rx.inner.lock().unwrap(), history_owner("https://one.example", "new"));
        assert_eq!(rx.snapshot_for("old").items.len(), 1);
        rx.configure("https://two.example", "", "");
        assert!(rx.snapshot_for("old").items.is_empty());
    }
}
