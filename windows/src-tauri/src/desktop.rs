use crate::{delivery, device_token, receiver::Receiver, safety, sender::Sender, IDENTITY_EPOCH};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use std::{
    path::Path,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc, Mutex, OnceLock,
    },
    time::{Duration, Instant},
};
use tauri::{Emitter, Manager};
use windows::{
    core::Interface,
    Win32::{
        Foundation::*,
        System::{Com::*, DataExchange::*, Memory::*, Variant::VARIANT},
        UI::{Accessibility::*, Input::KeyboardAndMouse::*, Shell::*, WindowsAndMessaging::*},
    },
};
#[derive(Clone, Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct Incoming {
    serial: u64,
    paths: Vec<String>,
    intent: String,
    targets: Vec<String>,
}
struct Request {
    data: Incoming,
    at: Instant,
    combine: bool,
    owner: String,
}
static QUEUE: Mutex<std::collections::VecDeque<Request>> =
    Mutex::new(std::collections::VecDeque::new());
static SERIAL: AtomicU64 = AtomicU64::new(0);
static AUTO: AtomicBool = AtomicBool::new(false);
static OBJECT_DRAG: AtomicBool = AtomicBool::new(false);
static DRAG: AtomicBool = AtomicBool::new(false);
static HOOK: OnceLock<mpsc::Sender<KeysMessage>> = OnceLock::new();
static HOTKEY_ERROR: Mutex<Option<String>> = Mutex::new(None);
pub fn show(app: &tauri::AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}
fn push(
    app: &tauri::AppHandle,
    paths: Vec<String>,
    intent: &str,
    targets: Vec<String>,
    combine: bool,
) -> bool {
    if paths.is_empty() {
        return false;
    }
    // Explorer may start HomeDrop before the webview has restored its settings.
    // Queue only against the existing credential + configured server, then let
    // the authenticated initialization gate dispatch the exact request.
    let token = device_token();
    let configured = ctx().lock().unwrap().server.clone();
    let server = if configured.is_empty() {
        crate::saved_value(app,"serverUrl").and_then(|v|v.as_str().map(str::to_owned)).unwrap_or_else(||"https://drop.lotus-vienna.com".into())
    } else { configured };
    if token.is_empty() || !server.starts_with("https://") {
        show(app); crate::toast(app,"HomeDrop 未发送","请先完成注册和 HTTPS 连接配置，再重试"); return false;
    }
    let owner = crate::sender::owner_key(&server,&token);
    if let Err(e)=require_normal() {
        show(app); crate::toast(app,"HomeDrop 等待初始化",&format!("{}。待身份和目录验证后处理发送请求。",e));
    }
    let mut q = QUEUE.lock().unwrap();
    if let Some(last) = q.back_mut().filter(|v| {
        combine
            && v.combine
            && v.owner == owner
            && v.data.intent == intent
            && v.at.elapsed() < Duration::from_millis(450)
    }) {
        for p in paths {
            if !last.data.paths.contains(&p) {
                last.data.paths.push(p);
            }
        }
        last.at = Instant::now();
    } else {
        let serial = SERIAL.fetch_add(1, Ordering::Relaxed) + 1;
        q.push_back(Request {
            data: Incoming {
                serial,
                paths,
                intent: intent.into(),
                targets,
            },
            at: Instant::now(),
            combine,
            owner,
        });
        crate::toast(app,"HomeDrop","已接收发送请求，正在核实接收设备");
    }
    drop(q);
    let _ = app.emit_to("main", "send-intent", ());
    true
}
pub fn cli(app: &tauri::AppHandle, args: &[String]) -> bool {
    let Some(i) = args.iter().position(|v| v == "--send" || v == "--pickup") else {
        return false;
    };
    let mut paths = Vec::new();
    for a in &args[i + 1..] {
        if a.starts_with("--") {
            break;
        }
        if !Path::new(a).is_absolute() || !Path::new(a).exists() {
            continue;
        }
        if !paths.contains(a) {
            paths.push(a.clone());
        }
    }
    if paths.is_empty() {
        return false;
    }
    push(
        app,
        paths,
        if args[i] == "--pickup" { "web" } else { "auto" },
        vec![],
        true,
    );
    true
}
#[tauri::command]
pub fn next_intent(app: tauri::AppHandle, finished: Option<u64>) -> Option<Incoming> {
    let mut q = QUEUE.lock().unwrap();
    if let Some(id) = finished {
        if q.front().is_some_and(|r| r.data.serial == id) {
            q.pop_front();
        }
    }
    if require_normal().is_err() { return None; }
    let owner=ctx().lock().unwrap().owner.clone();
    while q.front().is_some_and(|r|r.owner!=owner) {
        q.pop_front(); crate::toast(&app,"HomeDrop 未发送","设备身份或服务器已变化，请重新选择文件发送");
    }
    let r = q.front_mut()?;
    if r.combine && r.at.elapsed() < Duration::from_millis(460) {
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(500));
            let _ = app.emit_to("main", "send-intent", ());
        });
        return None;
    }
    crate::sender::metric("intent-queue",r.at.elapsed().as_millis());
    r.combine = false;
    Some(r.data.clone())
}
#[tauri::command]
pub fn reveal_main(app: tauri::AppHandle) {
    show(&app);
}

#[derive(Clone, Default)]
struct Context {
    roots: [String; 3],
    app_roots: delivery::AppRoots,
    device: String,
    server: String,
    owner: String,
    grants: delivery::State,
}
static CURRENT: OnceLock<Mutex<Context>> = OnceLock::new();
fn ctx() -> &'static Mutex<Context> {
    CURRENT.get_or_init(|| Mutex::new(Context::default()))
}
#[tauri::command]
pub fn configure_receiver(
    app: tauri::AppHandle,
    rx: tauri::State<'_, Arc<Receiver>>,
    server: String,
    roots: [String; 3],
    app_roots: Option<delivery::AppRoots>,
    lan: String,
    device: String,
) -> Result<(), String> {
    let server = server.trim().trim_end_matches('/').to_string();
    let app_roots=app_roots.unwrap_or_default();
    if app_roots.keys().any(|k|!delivery::valid_root_key(k)){return Err("应用接收目录配置无效".into())}
    if !server.starts_with("https://") || !crate::net::is_allowed(&server) || (!lan.is_empty() && !crate::net::is_allowed(&lan)) {
        return Err("服务器地址无效".into());
    }
    let guard = crate::IDENTITY_COMMIT.lock().map_err(|e| e.to_string())?;
    let token = device_token();
    let owner = crate::sender::owner_key(&server, &token);
    let mut c = ctx().lock().unwrap();
    let registered = !device.is_empty() && !token.is_empty();
    let changed = c.owner != owner || c.device != device || c.roots != roots || c.app_roots!=app_roots || c.server != server;
    if changed {
        IDENTITY_EPOCH.fetch_add(1, Ordering::SeqCst);
        *c = Context {
            roots: roots.clone(),
            app_roots:app_roots.clone(),
            device,
            server: server.clone(),
            owner,
            grants: Default::default(),
        };
    }
    drop(c);
    // Invalid legacy settings stop reception while leaving the credentials and UI available for repair.
    let mut all=roots.to_vec();all.extend(app_roots.values().cloned());
    let valid = safety::validate_dirs(&all).and_then(|_| safety::writable(&roots[0]));
    rx.configure(&server, if valid.is_ok() && registered { &roots[0] } else { "" }, &lan);
    drop(guard);
    update_tray(&app);
    valid
}
#[tauri::command]
pub fn validate_directories(roots: [String; 3], index: usize) -> Result<(), String> {
    if index > 2 || !authorized(index) {
        return Err("当前未获对应的目录授权".into());
    }
    let mut all=roots.to_vec();all.extend(ctx().lock().unwrap().app_roots.values().cloned());
    safety::validate_dirs(&all)?;
    safety::writable(&roots[index])
}
fn require_normal() -> Result<(), String> {
    let c = ctx().lock().unwrap().clone();
    if c.device.is_empty() || device_token().is_empty() || c.owner != crate::sender::owner_key(&c.server, &device_token()) { return Err("请先完成设备注册和授权".into()); }
    let roots = c.roots;
    safety::validate_dirs(&roots)?;
    safety::writable(&roots[0])
}
#[tauri::command]
pub fn default_directory(app: tauri::AppHandle) -> Result<String, String> {
    let c = ctx().lock().unwrap().clone();
    if !c.roots[0].is_empty()
        || !(c.grants.backup || c.grants.checklist || !c.grants.applications.is_empty())
        || c.owner != crate::sender::owner_key(&c.server, &device_token())
    {
        return Err("无法自动设置，请手动选择普通文件目录".into());
    }
    let user = app.path().download_dir().map_err(|e| e.to_string())?;
    let parent = safety::directory(&user)?;
    let dest = parent.join("HomeDrop").join("Files");
    let mut prospective = c.roots.clone();
    prospective[0] = user
        .join("HomeDrop")
        .join("Files")
        .to_string_lossy()
        .into_owned();
    for root in prospective.iter().skip(1).chain(c.app_roots.values()).filter(|s| !s.is_empty()) {
        let target = std::path::PathBuf::from(root.to_lowercase());
        let key = std::path::PathBuf::from(prospective[0].to_lowercase());
        if key.starts_with(&target) || target.starts_with(&key) {
            return Err("默认目录与专属目录冲突，请手动选择".into());
        }
    }
    for p in [dest.parent().unwrap(), dest.as_path()] {
        if !p.try_exists().map_err(|e| e.to_string())? {
            std::fs::create_dir(p).map_err(|e| e.to_string())?;
        }
        safety::directory(p)?;
    }
    let mut all=prospective.to_vec();all.extend(c.app_roots.values().cloned());safety::validate_dirs(&all)?;
    let path = prospective[0].clone();
    safety::writable(&path)?;
    Ok(path)
}
fn authorized(index: usize) -> bool {
    let c = ctx().lock().unwrap();
    index == 0
        || (c.owner == crate::sender::owner_key(&c.server, &device_token())
            && match index {
                1 => c.grants.checklist,
                2 => c.grants.backup,
                _ => false,
            })
}
fn authorized_app(c:&Context,key:&str)->bool{
    let role=key.split('#').next().unwrap_or("");
    delivery::valid_root_key(key)&&c.owner==crate::sender::owner_key(&c.server,&device_token())&&c.grants.applications.iter().any(|a|a.role()==role)
}
#[tauri::command]
pub fn validate_application_directory(roots:[String;3],app_roots:delivery::AppRoots,key:String)->Result<(),String>{
    let c=ctx().lock().unwrap();
    if !authorized_app(&c,&key)||app_roots.keys().any(|k|!delivery::valid_root_key(k)){return Err("应用目录未授权".into())}
    let mut all=roots.to_vec();all.extend(app_roots.values().cloned());safety::validate_dirs(&all)?;
    safety::writable(app_roots.get(&key).ok_or("目录未配置")?)
}
#[tauri::command]
pub fn open_application_directory(key:String)->Result<(),String>{
    let c=ctx().lock().unwrap();
    if !authorized_app(&c,&key){return Err("应用目录未授权".into())}
    let path=c.app_roots.get(&key).ok_or("目录未配置")?;
    safety::directory(Path::new(path))?;
    explorer(path,false)
}
fn tray_folder(index: usize) -> Option<String> {
    if !authorized(index) {
        return None;
    }
    let p = ctx().lock().ok()?.roots.get(index)?.clone();
    if p.is_empty() || safety::directory(Path::new(&p)).is_err() {
        None
    } else {
        Some(p)
    }
}
#[tauri::command]
pub fn open_directory(index: usize) -> Result<(), String> {
    let p = tray_folder(index).ok_or("目录未授权或不可用")?;
    explorer(&p, false)
}
fn explorer(path: &str, select: bool) -> Result<(), String> {
    let p = Path::new(path);
    if !p.is_absolute() || !p.exists() {
        return Err("文件或目录已不存在".into());
    }
    let mut cmd = std::process::Command::new("explorer.exe");
    if select {
        cmd.arg("/select,");
    }
    cmd.arg(path).spawn().map(|_| ()).map_err(|e| e.to_string())
}
#[tauri::command]
pub fn locate_file(app: tauri::AppHandle, path: String) -> Result<(), String> {
    let token = device_token();
    let valid = app
        .state::<Arc<Receiver>>()
        .snapshot_for(&token)
        .items
        .iter()
        .any(|r| r.path.as_deref() == Some(&path))
        || dedicated_state().items.iter().any(|r| r["path"] == path);
    if !valid || !Path::new(&path).is_file() {
        return Err("未找到本机已保存文件".into());
    }
    explorer(&path, true)
}
pub struct Folders(pub Vec<tauri::menu::MenuItem<tauri::Wry>>);
fn update_tray(app: &tauri::AppHandle) {
    if let Some(menu) = app.try_state::<Folders>() {
        for (i, m) in menu.0.iter().enumerate() {
            let _ = m.set_enabled(tray_folder(i).is_some());
        }
    }
}
#[tauri::command]
pub fn dedicated_state() -> delivery::State {
    let c = ctx().lock().unwrap();
    if c.owner == crate::sender::owner_key(&c.server, &device_token()) {
        c.grants.clone()
    } else {
        Default::default()
    }
}
pub fn start_roles(app: tauri::AppHandle) {
    std::thread::spawn(move || loop {
        let epoch = IDENTITY_EPOCH.load(Ordering::SeqCst);
        let state = ctx().lock().unwrap().clone();
        let token = device_token();
        if !state.device.is_empty()
            && !token.is_empty()
            && state.owner == crate::sender::owner_key(&state.server, &token)
        {
            let current = || IDENTITY_EPOCH.load(Ordering::SeqCst) == epoch;
            if let Ok(data) = app.path().app_data_dir() {
                let rx=app.state::<Arc<Receiver>>();
                let endpoint=rx.effective_server();
                let result = delivery::cycle_apps_routed(
                    &state.server,
                    &endpoint,
                    &token,
                    &state.device,
                    &state.roots,
                    &state.app_roots,
                    &data,
                    &current,
                    &|name, path| received(&app, name, path),
                );
                let mut c = ctx().lock().unwrap();
                if current() && c.owner == state.owner {
                    c.grants = result.unwrap_or_else(|e| delivery::State {
                        error: Some(e),
                        items: c.grants.items.clone(),
                        ..Default::default()
                    });
                }
                drop(c);
                update_tray(&app);
                let _ = app.emit_to("main", "roles-changed", ());
            }
        }
        for _ in 0..120 {
            if IDENTITY_EPOCH.load(Ordering::SeqCst) != epoch {
                break;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
    });
}
pub fn received(app: &tauri::AppHandle, name: &str, path: &str) {
    if !crate::saved_value(app, "notify")
        .and_then(|v| v.as_bool())
        .unwrap_or(true)
    {
        return;
    }
    let path = path.to_string();
    let label = if crate::saved_value(app, "notifyName")
        .and_then(|v| v.as_bool())
        .unwrap_or(true)
    {
        name
    } else {
        "文件已保存并校验"
    };
    let toast = tauri_winrt_notification::Toast::new("com.lotus.homedrop.windows")
        .title("HomeDrop 已收到文件")
        .text1(label)
        .text2("点击在资源管理器中定位")
        .on_activated(move |_| {
            let _ = explorer(&path, true);
            Ok(())
        });
    if toast.show().is_err() {
        crate::toast(app, "HomeDrop 已收到文件", label);
    }
}
#[tauri::command]
pub fn test_notification(app: tauri::AppHandle) -> Result<(), String> {
    use tauri_plugin_notification::NotificationExt;
    app.notification()
        .builder()
        .title("HomeDrop")
        .body("Windows 通知测试")
        .show()
        .map_err(|e| e.to_string())
}
fn clipboard(app: &tauri::AppHandle, text: &str) -> Result<(), String> {
    let hwnd = app
        .get_webview_window("main")
        .and_then(|w| w.hwnd().ok())
        .ok_or("主窗口不可用")?;
    let text = text.encode_utf16().chain(Some(0)).collect::<Vec<_>>();
    unsafe {
        let mem = GlobalAlloc(GMEM_MOVEABLE, text.len() * 2).map_err(|e| e.to_string())?;
        let ptr = GlobalLock(mem);
        if ptr.is_null() {
            let _ = GlobalFree(Some(mem));
            return Err("无法分配剪贴板".into());
        }
        std::ptr::copy_nonoverlapping(text.as_ptr(), ptr.cast(), text.len());
        let _ = GlobalUnlock(mem);
        let result = OpenClipboard(Some(HWND(hwnd.0))).and_then(|_| {
            let r = EmptyClipboard().and_then(|_| SetClipboardData(13, Some(HANDLE(mem.0))));
            let _ = CloseClipboard();
            r
        });
        if result.is_err() {
            let _ = GlobalFree(Some(mem));
            return Err("剪贴板正忙".into());
        }
    }
    Ok(())
}
#[tauri::command]
pub fn copy_text(app: tauri::AppHandle, text: String) -> Result<(), String> {
    clipboard(&app, &text)
}
fn after_send(app: &tauri::AppHandle, tx: &Sender, scope: &str, token: &str, id: u64) {
    if token != device_token() || scope != app.state::<Arc<Receiver>>().server() {
        return;
    }
    let Some(r) = tx
        .snapshot_for(scope, token)
        .items
        .into_iter()
        .find(|r| r.id == id)
    else {
        return;
    };
    if r.target == "web" && r.status == "waiting" {
        if let Some(code) = r
            .pickup_code
            .filter(|s| s.len() == 4 && s.bytes().all(|b| b.is_ascii_digit()))
        {
            let text = format!("HomeDrop 取件链接：{scope}/p/{code}\n取件码：{code}");
            let msg = if clipboard(app, &text).is_ok() {
                "取件信息已复制到剪贴板"
            } else {
                "取件已生成，剪贴板不可用，请在传输记录中复制"
            };
            let _ = app.emit_to("main", "send-message", msg);
            crate::toast(app, "HomeDrop 网页取件", msg);
        }
    } else if r.status == "error" {
        crate::toast(app, "HomeDrop 发送失败", "请在传输页查看或重试");
    } else if r.status == "waiting" {
        crate::toast(app, "HomeDrop 已上传", "正在等待接收设备保存");
    }
}
#[tauri::command]
pub async fn send_files(
    app: tauri::AppHandle,
    server: String,
    paths: Vec<String>,
    device: String,
    targets: Vec<String>,
    intent: String,
) -> Result<(), String> {
    tauri::async_runtime::spawn_blocking(move || {
        require_normal()?;
        let tx = app.state::<Arc<Sender>>().inner().clone();
        let rx = app.state::<Arc<Receiver>>().inner().clone();
        let epoch = IDENTITY_EPOCH.load(Ordering::SeqCst);
        let token = device_token();
        if token.is_empty() || server != rx.server() || device.is_empty() {
            return Err("设备身份未就绪".to_string());
        }
        let (sender, peers) = crate::sender::registry(&rx.effective_server(), &token, &device, &targets, &intent)?;
        let t = unsafe { windows::Win32::System::SystemInformation::GetLocalTime() };
        let date = format!("{:02}.{:02}.{:02}", t.wYear % 100, t.wMonth, t.wDay);
        if IDENTITY_EPOCH.load(Ordering::SeqCst) != epoch {
            return Err("身份已变化".into());
        }
        let ids = tx.enqueue(&server, &token, &paths, &sender, &peers, &date)?;
        let _ = app.emit("sender-changed", ());
        std::thread::spawn(move || {
            for id in ids {
                tx.start_routed(
                    id,
                    &server,
                    &|force|{if force{rx.resolver().invalidate();}rx.effective_server()},
                    &token,
                    &|| {
                        let _ = app.emit("sender-changed", ());
                    },
                    &|| {
                        IDENTITY_EPOCH.load(Ordering::SeqCst) == epoch
                            && rx.server() == server
                            && device_token() == token
                    },
                );
                after_send(&app, &tx, &server, &token, id);
            }
        });
        Ok(())
    })
    .await
    .map_err(|e| e.to_string())?
}
#[tauri::command]
pub fn abandon_send(app: tauri::AppHandle, id: u64) -> Result<(), String> {
    let s = app.state::<Arc<Receiver>>().server();
    app.state::<Arc<Sender>>()
        .abandon(&s, &device_token(), id)?;
    let _ = app.emit("sender-changed", ());
    Ok(())
}
#[tauri::command]
pub fn retry_send(app: tauri::AppHandle, id: u64, device: String) -> Result<(), String> {
    require_normal()?;
    let tx = app.state::<Arc<Sender>>().inner().clone();
    let rx = app.state::<Arc<Receiver>>().inner().clone();
    let epoch = IDENTITY_EPOCH.load(Ordering::SeqCst);
    let scope = rx.server();
    let token = device_token();
    let r = tx
        .snapshot_for(&scope, &token)
        .items
        .into_iter()
        .find(|r| r.id == id && r.can_retry)
        .ok_or("任务不可重试")?;
    std::thread::spawn(move || {
        let mode = if r.target == "web" { "web" } else { "selected" };
        let targets = if mode == "web" {
            vec![]
        } else {
            vec![r.target_device_id]
        };
        if let Err(e) = crate::sender::registry(&rx.effective_server(), &token, &device, &targets, mode) {
            let _ = app.emit_to("main", "send-message", e);
            return;
        }
        tx.retry_routed(
            id,
            &scope,
            &|force|{if force{rx.resolver().invalidate();}rx.effective_server()},
            &token,
            &|| {
                let _ = app.emit("sender-changed", ());
            },
            &|| {
                IDENTITY_EPOCH.load(Ordering::SeqCst) == epoch
                    && rx.server() == scope
                    && device_token() == token
            },
        );
        after_send(&app, &tx, &scope, &token, id);
    });
    Ok(())
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Integration {
    pub context: bool,
    pub key: String,
    pub web_key: String,
    pub hotkeys: bool,
    pub normal: String,
    pub web: String,
    pub drop_enabled: bool,
    #[serde(default)]
    pub error: Option<String>,
}
fn integration_path(app: &tauri::AppHandle) -> Result<std::path::PathBuf, String> {
    Ok(app
        .path()
        .app_data_dir()
        .map_err(|e| e.to_string())?
        .join("desktop-r5.json"))
}
#[tauri::command]
pub fn get_integration(app: tauri::AppHandle) -> Integration {
    let (context, key, web_key) = crate::shellmenu::status();
    let mut state: Integration = integration_path(&app)
        .ok()
        .and_then(|p| std::fs::read(p).ok())
        .and_then(|v| serde_json::from_slice(&v).ok())
        .unwrap_or_else(|| Integration {
            context,
            key,
            web_key,
            hotkeys: true,
            normal: "Ctrl+Alt+H".into(),
            web: "Ctrl+Alt+W".into(),
            drop_enabled: true,
            error: None,
        });
    state.error = HOTKEY_ERROR.lock().unwrap().clone();
    state
}
#[derive(Clone, Copy, PartialEq, Eq)]
struct Combo(u32, u32);
fn combo(s: &str) -> Result<Combo, String> {
    let s = s.to_ascii_uppercase();
    let mut parts = s.split('+').map(str::trim).collect::<Vec<_>>();
    let key = parts
        .pop()
        .filter(|v| v.len() == 1 && v.as_bytes()[0].is_ascii_alphanumeric())
        .ok_or("快捷键需要字母或数字")?;
    let mut mods = 0;
    for part in parts {
        let bit = match part {
            "CTRL" => 2,
            "ALT" => 1,
            "SHIFT" => 4,
            "WIN" => 8,
            _ => return Err("支持 Ctrl、Alt、Shift、Win 组合".into()),
        };
        if mods & bit != 0 {
            return Err("快捷键修饰键重复".into());
        }
        mods |= bit;
    }
    if mods & 11 == 0 {
        return Err("至少使用一个 Ctrl、Alt 或 Win 修饰键".into());
    }
    Ok(Combo(mods, key.as_bytes()[0] as u32))
}
type KeysMessage = (Vec<Option<Combo>>, mpsc::Sender<Result<(), String>>);
static RECORDING: AtomicBool = AtomicBool::new(false);

#[tauri::command]
pub fn record_hotkey(app: tauri::AppHandle, enabled: bool) -> Result<(), String> {
    if RECORDING.swap(enabled, Ordering::SeqCst)==enabled {return Ok(())}
    let mut saved=get_integration(app);
    if enabled { saved.hotkeys=false; }
    let result=configure_keys(&saved);
    if result.is_err() { RECORDING.store(false,Ordering::SeqCst); }
    result
}

fn configure_keys(s: &Integration) -> Result<(), String> {
    let keys = if s.hotkeys {
        let parse=|v:&str| if v.trim().is_empty(){Ok(None)}else{combo(v).map(Some)};
        let a=parse(&s.normal)?;
        let b=parse(&s.web)?;
        if a.is_some() && a==b {
            return Err("普通发送和网页取件的快捷键不能相同".into());
        }
        // Keep the 501/502 slots stable when just one shortcut is cleared.
        vec![a,b]
    } else {
        vec![]
    };
    let (tx, rx) = mpsc::channel();
    HOOK.get()
        .ok_or("Windows 热键线程未启动")?
        .send((keys, tx))
        .map_err(|_| "Windows 热键线程已停止")?;
    rx.recv_timeout(Duration::from_secs(5))
        .map_err(|_| "注册热键超时")?
}
#[tauri::command]
pub async fn set_integration(app: tauri::AppHandle, mut value: Integration) -> Result<(), String> {
    tauri::async_runtime::spawn_blocking(move || {
        let prev = get_integration(app.clone());
        value.error = None;
        configure_keys(&value)?;
        let result = crate::shellmenu::configure(value.context, &value.key, &value.web_key)
            .and_then(|_| crate::history::write_json(&integration_path(&app)?, &value));
        if let Err(e) = result {
            let _ = configure_keys(&prev);
            let _ = crate::shellmenu::configure(prev.context, &prev.key, &prev.web_key);
            return Err(e);
        }
        *HOTKEY_ERROR.lock().unwrap() = None;
        AUTO.store(value.drop_enabled, Ordering::SeqCst);
        Ok(())
    })
    .await
    .map_err(|e| e.to_string())?
}
unsafe fn shell_paths() -> windows::core::Result<Vec<String>> {
    selection_paths(false)
}
unsafe fn selection_paths(desktop:bool) -> windows::core::Result<Vec<String>> {
    let foreground = GetForegroundWindow();
    let windows: IShellWindows = CoCreateInstance(&ShellWindows, None, CLSCTX_ALL)?;
    let mut class = [0u16; 80];
    let len = GetClassNameW(foreground, &mut class);
    let name = String::from_utf16_lossy(&class[..len.max(0) as usize]);
    let mut candidates = Vec::new();
    if desktop || matches!(name.as_str(), "Progman" | "WorkerW") {
        let mut hwnd = 0;
        let desktop = windows.FindWindowSW(
            &VARIANT::from(0i32),
            &VARIANT::default(),
            SWC_DESKTOP,
            &mut hwnd,
            SWFO_NEEDDISPATCH,
        )?;
        candidates.push(desktop.cast::<IWebBrowserApp>()?);
    } else if matches!(name.as_str(), "CabinetWClass" | "ExploreWClass") {
        for index in 0..windows.Count()? {
            let Ok(item) = windows.Item(&VARIANT::from(index)) else {
                continue;
            };
            let Ok(browser) = item.cast::<IWebBrowserApp>() else {
                continue;
            };
            if browser.HWND().is_ok_and(|h| h.0 == foreground.0 as isize) {
                // Windows 11 can have multiple tabs sharing one Explorer HWND.
                let Ok(provider) = item.cast::<IServiceProvider>() else {
                    continue;
                };
                let Ok(shell) = provider.QueryService::<IShellBrowser>(&SID_STopLevelBrowser)
                else {
                    continue;
                };
                let Ok(view) = shell.QueryActiveShellView() else {
                    continue;
                };
                if view
                    .GetWindow()
                    .is_ok_and(|window| IsWindowVisible(window).as_bool())
                {
                    candidates.push(browser);
                }
            }
        }
    }
    if candidates.len() != 1 || (!desktop && GetForegroundWindow() != foreground) {
        return Ok(vec![]);
    }
    let view = candidates[0].Document()?.cast::<IShellFolderViewDual>()?;
    let selection = view.SelectedItems()?;
    let mut paths = Vec::new();
    for index in 0..selection.Count()? {
        let item = selection.Item(&VARIANT::from(index))?;
        let path = item.Path()?.to_string();
        if item.IsFileSystem()?.0 == 0
            || !Path::new(&path).is_absolute()
            || !Path::new(&path).exists()
        {
            return Ok(vec![]);
        }
        paths.push(path);
    }
    if !desktop && GetForegroundWindow() != foreground {
        paths.clear();
    }
    Ok(paths)
}
unsafe extern "system" fn drag_hook(
    _: HWINEVENTHOOK,
    event: u32,
    _: HWND,
    _: i32,
    _: i32,
    _: u32,
    _: u32,
) {
    if event == EVENT_OBJECT_DRAGSTART {
        OBJECT_DRAG.store(true, Ordering::SeqCst);
        return;
    }
    let start = event == EVENT_SYSTEM_DRAGDROPSTART;
    if start || matches!(event, EVENT_SYSTEM_DRAGDROPEND | EVENT_OBJECT_DRAGCANCEL | EVENT_OBJECT_DRAGCOMPLETE) {
        OBJECT_DRAG.store(false, Ordering::SeqCst);
        DRAG.store(start, Ordering::SeqCst);
    }
}
fn register(keys: &[Option<Combo>]) -> Result<(), String> {
    for (i, k) in keys.iter().enumerate() {
        let Some(k)=k else {continue};
        if unsafe {
            RegisterHotKey(
                None,
                501 + i as i32,
                HOT_KEY_MODIFIERS(k.0 | MOD_NOREPEAT.0),
                k.1,
            )
        }
        .is_err()
        {
            for j in 0..i {
                let _ = unsafe { UnregisterHotKey(None, 501 + j as i32) };
            }
            return Err(format!(
                "{}快捷键被其他程序占用或由系统保留，请更换组合",
                if i == 0 {
                    "普通发送"
                } else {
                    "网页取件"
                }
            ));
        }
    }
    Ok(())
}
pub fn start_system(app: tauri::AppHandle) {
    let (tx, rx) = mpsc::channel::<KeysMessage>();
    let _ = HOOK.set(tx);
    let state = get_integration(app.clone());
    AUTO.store(state.drop_enabled, Ordering::SeqCst);
    let handle = app.clone();
    std::thread::spawn(move || unsafe {
        let com = CoInitializeEx(None, COINIT_APARTMENTTHREADED).is_ok();
        let _events = SetWinEventHook(
            EVENT_SYSTEM_DRAGDROPSTART,
            EVENT_SYSTEM_DRAGDROPEND,
            None,
            Some(drag_hook),
            0,
            0,
            WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS,
        );
        let object_events = SetWinEventHook(
            EVENT_OBJECT_DRAGSTART, EVENT_OBJECT_DRAGCOMPLETE, None, Some(drag_hook),
            0, 0, WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS,
        );
        if _events.is_invalid() || object_events.is_invalid() {
            crate::toast(&handle, "HomeDrop", "部分拖放监听不可用，仍可使用右键菜单发送");
        }
        let mut active = Vec::new();
        loop {
            if let Ok((keys, reply)) = rx.try_recv() {
                for i in 0..active.len() {
                    let _ = UnregisterHotKey(None, 501 + i as i32);
                }
                // Discard pending messages from the previous registration before rearming.
                let mut stale=MSG::default();
                while PeekMessageW(&mut stale,None,WM_HOTKEY,WM_HOTKEY,PM_REMOVE).as_bool() {}
                let outcome = register(&keys);
                if outcome.is_ok() {
                    active = keys;
                } else if register(&active).is_err() {
                    active.clear();
                }
                let _ = reply.send(outcome);
            }
            let mut msg = MSG::default();
            while PeekMessageW(&mut msg, None, 0, 0, PM_REMOVE).as_bool() {
                if msg.message == WM_HOTKEY && matches!(msg.wParam.0, 501 | 502) {
                    if RECORDING.load(Ordering::SeqCst) {continue;}
                    if let Some(paths) = com
                        .then(|| shell_paths().ok())
                        .flatten()
                        .filter(|p| !p.is_empty())
                    {
                        push(
                            &handle,
                            paths,
                            if msg.wParam.0 == 502 { "web" } else { "auto" },
                            vec![],
                            false,
                        );
                    } else {
                        crate::toast(
                            &handle,
                            "HomeDrop",
                            "请在当前资源管理器窗口中选择本地文件或文件夹",
                        );
                    }
                } else {
                    let _ = TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }
            }
            std::thread::sleep(Duration::from_millis(45));
        }
    });
    let configured = configure_keys(&state)
        .and_then(|_| crate::shellmenu::configure(state.context, &state.key, &state.web_key));
    if let Err(e) = configured {
        *HOTKEY_ERROR.lock().unwrap() = Some(e.clone());
        crate::toast(&app, "HomeDrop 快捷设置", &e);
    }
    start_overlay(app);
}
#[derive(Clone, Serialize, Deserialize)]
pub struct DropPeer {
    id: String,
    name: String,
    online: bool,
    #[serde(default)]
    standby: bool,
}
mod native_drop;
static ENTERED: AtomicBool = AtomicBool::new(false);
fn diagnostic(stage:&'static str) { crate::sender::metric(stage,0); }
pub fn detach_target() { native_drop::detach(); }
static OVERLAY_LOADED: AtomicBool = AtomicBool::new(false);
static DROP_READY: AtomicBool = AtomicBool::new(false);
static PEERS: Mutex<Vec<DropPeer>> = Mutex::new(Vec::new());
#[tauri::command]
pub fn set_drop_peers(app: tauri::AppHandle, peers: Vec<DropPeer>, linked: Vec<String>, enabled: bool) {
    *PEERS.lock().unwrap() = peers;
    DROP_READY.store(enabled,Ordering::SeqCst);
    if !enabled { grid().lock().unwrap().ready=false; if let Some(w)=app.get_webview_window("quick-drop"){hide_overlay(&w);} }
    if let Some(tray) = app.tray_by_id("homedrop") {
        let _ = tray.set_tooltip(Some(safety::tray_title(&linked)));
    }
}
#[derive(Default)]
struct Grid {
    peers: Vec<DropPeer>,
    cols: usize,
    rows: usize,
    offset: usize,
    last_scroll: Option<Instant>,
    ready: bool,
}
static GRID: OnceLock<Mutex<Grid>> = OnceLock::new();
fn grid() -> &'static Mutex<Grid> {
    GRID.get_or_init(|| Mutex::new(Grid::default()))
}
fn redraw(w: &tauri::WebviewWindow, g: &Grid) {
    let data = serde_json::json!({"devices":g.peers,"cols":g.cols,"rows":g.rows,"offset":g.offset});
    let _ = w.eval(format!("window.drawTargets && window.drawTargets({data})"));
}
fn hide_overlay(w:&tauri::WebviewWindow) {
    let view=w.clone();
    let _=w.run_on_main_thread(move || {
        native_drop::hide();
        let _=view.hide();
    });
}
fn show_overlay(app: &tauri::AppHandle) -> bool {
    if !OVERLAY_LOADED.load(Ordering::SeqCst) {return false;}
    let Some(w) = app.get_webview_window("quick-drop") else {
        return false;
    };
    let mut p = POINT::default();
    if unsafe { GetCursorPos(&mut p) }.is_err() {
        return false;
    }
    let Ok(Some(m)) = w.monitor_from_point(p.x as f64, p.y as f64) else {
        return false;
    };
    let scale = m.scale_factor();
    let area = m.work_area();
    let peers = PEERS.lock().unwrap().clone();
    let n = peers.len() + 1 + usize::from(peers.len() > 1);
    let rows = (((area.size.height as f64 / scale - 135.) / 54.).floor() as usize)
        .max(2)
        .min(n);
    let cols = n
        .div_ceil(rows)
        .min(3)
        .min(((area.size.width as f64 / scale - 32.) / 220.) as usize)
        .max(1);
    let height = 68 + 54 * rows;
    let x = area.position.x + area.size.width as i32 - ((cols*220+36) as f64 * scale) as i32;
    let y = area.position.y + area.size.height as i32 - ((height + 16) as f64 * scale) as i32;
    let _ = w.set_position(tauri::PhysicalPosition::new(x, y));
    let _ = w.set_size(tauri::LogicalSize::new(
        (cols * 220 + 20) as f64,
        height as f64,
    ));
    let mut g = grid().lock().unwrap();
    *g = Grid {
        peers,
        cols,
        rows,
        ready: true,
        ..Grid::default()
    };
    redraw(&w, &g);
    drop(g);
    ENTERED.store(false,Ordering::SeqCst);
    let view=w.clone();
    w.run_on_main_thread(move || {
        if !grid().lock().unwrap().ready || !DROP_READY.load(Ordering::SeqCst) {return}
        if view.show().is_err() {diagnostic("overlay-show-failed");return}
        if let Err((stage,e,host))=unsafe {native_drop::attach(&view)} {
            native_drop::detach();
            diagnostic(if e.code()==E_ACCESSDENIED {"ole-access-denied"} else {"ole-registration-failed"});
            let fallback=host.map(|v|format!(" / host 0x{v:08X}")).unwrap_or_default();
            let level=if unsafe {IsUserAnAdmin()}.as_bool() {"提升权限"} else {"普通权限"};
            crate::toast(view.app_handle(),"HomeDrop",&format!("原生拖放目标不可用 · {} · {} · {} 0x{:08X}{fallback}。请用普通权限运行或使用右键菜单",env!("CARGO_PKG_VERSION"),level,stage,e.code().0 as u32));
        }
    }).is_ok()
}
pub fn overlay_event(app: &tauri::AppHandle, event: &tauri::DragDropEvent) {
    match event {
        tauri::DragDropEvent::Enter {position,..} | tauri::DragDropEvent::Over {position} => {
            ENTERED.store(true,Ordering::SeqCst);
            dispatch_drop(app,position.x,position.y,None);
        }
        tauri::DragDropEvent::Drop {paths,position} => { dispatch_drop(app,position.x,position.y,Some(paths)); }
        tauri::DragDropEvent::Leave => clear_highlight(app),
        _=>()
    }
}
fn clear_highlight(app:&tauri::AppHandle) {
    if let Some(w)=app.get_webview_window("quick-drop"){let _=w.eval("window.highlightTarget && window.highlightTarget(-1)");}
}
fn dispatch_drop(app:&tauri::AppHandle,x:f64,y:f64,files:Option<&[std::path::PathBuf]>)->bool {
    let Some(w)=app.get_webview_window("quick-drop") else {return false};
    let mut g=grid().lock().unwrap();
    if !g.ready || !DROP_READY.load(Ordering::SeqCst) || !AUTO.load(Ordering::SeqCst) || unsafe {GetAsyncKeyState(27)}<0 {
        return false
    }
    let scale = w.scale_factor().unwrap_or(1.);
    let n = g.peers.len() + 1 + usize::from(g.peers.len() > 1);
    let hit=|g:&Grid,x:f64,y:f64|->Option<usize>{
        let x=x/scale-10.;let y=y/scale-38.;
        if x<0.||y<0. {return None;}
        let col=(x/220.) as usize;let row=(y/54.) as usize;
        let index=g.offset+col*g.rows+row;
        (col<g.cols&&row<g.rows&&index<n&&x%220.>=4.&&x%220.<216.&&y%54.>=3.&&y%54.<51.).then_some(index)
    };
    if files.is_none() {
            let logical_y = y / scale;
            if n > g.rows * g.cols
                && (logical_y < 38. || logical_y > 38. + 54. * g.rows as f64)
                && g.last_scroll
                    .is_none_or(|t| t.elapsed() > Duration::from_millis(650))
            {
                let capacity = g.rows * g.cols;
                if logical_y < 38. {
                    g.offset = g.offset.saturating_sub(capacity);
                } else if g.offset + capacity < n {
                    g.offset += capacity;
                }
                g.last_scroll = Some(Instant::now());
                redraw(&w, &g);
            }
            let index=hit(&g,x,y).map(|i|i as i64).unwrap_or(-1);
            let _=w.eval(format!("window.highlightTarget && window.highlightTarget({index})"));
            return index>=0;
    }
    let paths=files.unwrap();
    let mut accepted=false;
    if let Some(index)=hit(&g,x,y) {
                let files = paths
                    .iter()
                    .map(|p| p.to_str().map(str::to_owned))
                    .collect::<Option<Vec<_>>>();
                let targets = if index == n - 1 {
                    vec![]
                } else if index == g.peers.len() {
                    g.peers.iter().map(|p| p.id.clone()).collect()
                } else {
                    vec![g.peers[index].id.clone()]
                };
                if let Some(files) = files.filter(|v| !v.is_empty() && paths.iter().all(|p| p.is_absolute() && (p.is_file() || p.is_dir()))) {
                    accepted=push(
                        app,
                        files,
                        if index == n - 1 { "web" } else { "selected" },
                        targets,
                        false,
                    );
                } else { crate::toast(app,"HomeDrop 未发送","文件路径无法读取，请通过发送窗口重新选择"); }
        diagnostic(if accepted {"handoff-ok"} else {"handoff-failed"});
    } else { diagnostic("target-miss"); }
    g.ready=false;
    drop(g);
    hide_overlay(&w);
    accepted
}
fn start_overlay(app: tauri::AppHandle) {
    let overlay = tauri::WebviewWindowBuilder::new(
        &app,
        "quick-drop",
        tauri::WebviewUrl::App("quick-drop.html".into()),
    )
    .title("HomeDrop")
    .resizable(false)
    .decorations(false)
    .always_on_top(true)
    .skip_taskbar(true)
    .transparent(false)
    .focusable(true)
    .focused(false)
    .visible(false)
    .drag_and_drop(true)
    .on_page_load(|_,payload|{ if payload.event()==tauri::webview::PageLoadEvent::Finished {OVERLAY_LOADED.store(true,Ordering::SeqCst);} })
    .build();
    if overlay.is_err() {
        crate::toast(&app, "HomeDrop", "拖放窗口创建失败，请重启或使用右键菜单");
        return;
    }
    std::thread::spawn(move || {
        let com = unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED).is_ok() };
        let mut checked_image = None;
        let mut retries=0u8;
        let mut desktop=false;
        let mut pressed=false;
        let mut armed=false;
        let mut next=Instant::now();
        let mut deadline=Instant::now();
        let mut warned = false;
        let mut shown = false;
        let mut escape = false;
        loop {
            let down = unsafe { GetAsyncKeyState(1) } < 0;
            if down && !pressed && AUTO.load(Ordering::Relaxed) && DROP_READY.load(Ordering::Relaxed) {
                desktop=unsafe {
                    let mut pt=POINT::default();
                    let mut name=[0u16;80];
                    GetCursorPos(&mut pt).is_ok() && {
                        let root=GetAncestor(WindowFromPoint(pt),GA_ROOT);
                        let len=GetClassNameW(root,&mut name).max(0) as usize;
                        matches!(String::from_utf16_lossy(&name[..len]).as_str(),"Progman"|"WorkerW")
                    }
                };
            }
            pressed=down;
            if !down {
                escape = false;
            }
            if unsafe { GetAsyncKeyState(27) } < 0 {
                escape = true;
            }
            if !DROP_READY.load(Ordering::SeqCst) || !AUTO.load(Ordering::SeqCst) || escape || !down {
                retries=0;
                armed=false;
                OBJECT_DRAG.store(false, Ordering::SeqCst);
                if shown {
                    if !ENTERED.load(Ordering::SeqCst) {diagnostic("no-native-enter")}
                    if escape || !AUTO.load(Ordering::SeqCst) || !DROP_READY.load(Ordering::SeqCst) {grid().lock().unwrap().ready=false;}
                    DRAG.store(false, Ordering::SeqCst);
                    // Allow an in-flight OLE Drop to finish. A completed handoff needs no grace period.
                    for _ in 0..11 {
                        if !grid().lock().unwrap().ready || unsafe {GetAsyncKeyState(1)}<0 {break}
                        std::thread::sleep(Duration::from_millis(15));
                    }
                    pressed=false;
                    clear_highlight(&app);
                    if let Some(w) = app.get_webview_window("quick-drop") {
                        hide_overlay(&w);
                    }
                    grid().lock().unwrap().ready = false;
                    shown = false;
                    checked_image = None;
                    continue;
                }
                checked_image = None;
                DRAG.store(false, Ordering::SeqCst);
            } else if !shown {
                // Some Explorer builds expose a shell drag image without WinEvents.
                // A fresh signal arms at most six probes, never a mouse-motion heuristic.
                if com && !DRAG.load(Ordering::SeqCst) {
                    unsafe {
                        let image = FindWindowW(windows::core::w!("SysDragImage"), None)
                            .ok().filter(|hwnd| IsWindowVisible(*hwnd).as_bool());
                        let object = OBJECT_DRAG.load(Ordering::SeqCst);
                        let fresh = image.is_some() && image != checked_image;
                        checked_image = image;
                        if !armed && (object || fresh) {
                            armed=true;

                            deadline=Instant::now()+Duration::from_millis(650);
                            retries=6;
                            next=Instant::now();
                        }
                        if retries>0 && Instant::now()<=deadline && Instant::now()>=next && (object || image.is_some()) {
                            retries-=1;
                            next=Instant::now()+Duration::from_millis(70);
                            if selection_paths(desktop).is_ok_and(|paths| !paths.is_empty())
                            && (OBJECT_DRAG.load(Ordering::SeqCst) || image.is_some_and(|hwnd| IsWindowVisible(hwnd).as_bool()))
                            && GetAsyncKeyState(1) < 0 && GetAsyncKeyState(27) >= 0 {
                                DRAG.store(true, Ordering::SeqCst);
                            } else if retries==0 { diagnostic("selection-not-ready"); }
                        }
                    }
                }
                if DRAG.load(Ordering::SeqCst) && DROP_READY.load(Ordering::SeqCst) && AUTO.load(Ordering::SeqCst) {
                    shown = show_overlay(&app);
                    if !shown && !warned {
                        diagnostic("overlay-not-ready");
                        warned = true;
                        crate::toast(&app, "HomeDrop", "拖放窗口尚未就绪，请重试或使用右键菜单");
                    }
                }
            }
            std::thread::sleep(Duration::from_millis(if AUTO.load(Ordering::Relaxed) {
                40
            } else {
                400
            }));
        }
    });
}
