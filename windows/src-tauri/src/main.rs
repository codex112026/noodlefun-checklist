#![cfg_attr(target_os="windows", windows_subsystem = "windows")]

mod net;
mod archive;
mod safety;
mod delivery;
mod history;
mod history_db;
mod receiver;
mod sender;
mod shellmenu;

use receiver::{Receiver, ReceiverSnapshot};
use sender::{Sender, SenderSnapshot};
use std::{sync::{Arc, Mutex}, time::Duration};

mod desktop;

use tauri_plugin_notification::NotificationExt;
use tauri_plugin_updater::UpdaterExt;
use tauri::{
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    Emitter, Manager, WindowEvent,
};

pub(crate) static IDENTITY_COMMIT: std::sync::Mutex<()> = std::sync::Mutex::new(());

static IDENTITY_EPOCH: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

#[tauri::command]
fn save_device_token(token: String) -> Result<(), String> {
    let _guard = IDENTITY_COMMIT.lock().map_err(|e| e.to_string())?;
    IDENTITY_EPOCH.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
    let entry = keyring::Entry::new("HomeDrop", "device-token").map_err(|e| e.to_string())?;
    let result = if token.is_empty() {
        entry.delete_credential().or_else(|e| {
            if matches!(e, keyring::Error::NoEntry) { Ok(()) } else { Err(e) }
        }).map_err(|e| e.to_string())
    } else {
        entry.set_password(&token).map_err(|e| e.to_string())
    };
    IDENTITY_EPOCH.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
    result
}

#[tauri::command]
fn get_device_token() -> Result<String, String> {
    let entry = keyring::Entry::new("HomeDrop", "device-token").map_err(|e| e.to_string())?;
    match entry.get_password() {
        Ok(value) => Ok(value),
        Err(keyring::Error::NoEntry) => Ok(String::new()),
        Err(error) => Err(error.to_string()),
    }
}

#[tauri::command]
fn receiver_state(rx: tauri::State<'_, Arc<Receiver>>) -> ReceiverSnapshot {
    let _guard = IDENTITY_COMMIT.lock().unwrap_or_else(|e| e.into_inner());
    rx.snapshot_for(&device_token())
}

static QUITTING:std::sync::atomic::AtomicBool=std::sync::atomic::AtomicBool::new(false);
static BEAT:Mutex<()>=Mutex::new(());
fn presence(rx:&Receiver,mode:&str){
    let Ok(_serial)=BEAT.lock()else{return;};
    if mode=="online"&&QUITTING.load(std::sync::atomic::Ordering::SeqCst){return;}
    let token=device_token();
    let server=rx.server();
    if token.is_empty()||!server.starts_with("https://"){return;}
    let agent=ureq::AgentBuilder::new().redirects(0).timeout(Duration::from_secs(if mode=="offline"{2}else{7})).build();
    let _=agent.post(&format!("{}/api/v1/devices/heartbeat",server.trim_end_matches('/')))
        .set("Authorization",&format!("Bearer {token}")).send_json(serde_json::json!({"platform":"windows","presence":mode}));
}
fn quit(app:&tauri::AppHandle){
    if QUITTING.swap(true,std::sync::atomic::Ordering::SeqCst){return;}
    let a=app.clone();
    std::thread::spawn(move||{presence(a.state::<Arc<Receiver>>().inner(),"offline");a.exit(0);});
}
fn start_heartbeat_loop(rx:Arc<Receiver>){
    std::thread::spawn(move||{
        let mut last=None;
        while !QUITTING.load(std::sync::atomic::Ordering::SeqCst){
            let epoch=IDENTITY_EPOCH.load(std::sync::atomic::Ordering::SeqCst);
            if last!=Some(epoch)||!rx.server().is_empty(){presence(&rx,"online");}
            last=Some(epoch);
            for _ in 0..25{
                std::thread::sleep(Duration::from_secs(1));
                if epoch!=IDENTITY_EPOCH.load(std::sync::atomic::Ordering::SeqCst){break;}
            }
        }
    });
}

fn device_token() -> String {
    keyring::Entry::new("HomeDrop", "device-token")
        .ok()
        .and_then(|e| e.get_password().ok())
        .unwrap_or_default()
}

fn toast(app: &tauri::AppHandle, title: &str, body: &str) {
    let _ = app.notification().builder().title(title).body(body).show();
}

/// A value the front end saved in settings.json (the plugin-store file).
fn saved_value(app: &tauri::AppHandle, key: &str) -> Option<serde_json::Value> {
    let path = app.path().app_data_dir().ok()?.join("settings.json");
    let text = std::fs::read_to_string(path).ok()?;
    serde_json::from_str::<serde_json::Value>(&text).ok()?.get(key).cloned()
}

fn auto_update_enabled(app: &tauri::AppHandle) -> bool {
    saved_value(app, "autoUpdate").and_then(|v| v.as_bool()).unwrap_or(true)
}

#[derive(serde::Serialize)]
struct UpdateInfo {
    version: String,
    notes: Option<String>,
}

/// The updater talks to *your* server (which mirrors the private GitHub release), signed in with the device token.
fn build_updater(app: &tauri::AppHandle, server: &str) -> Result<tauri_plugin_updater::Updater, String> {
    let token = device_token();
    if token.is_empty() {
        return Err("设备身份尚未注册，无法检查更新".to_string());
    }
    if server.trim().trim_end_matches('/')!=app.state::<Arc<Receiver>>().server()||!server.starts_with("https://"){return Err("更新需要已连接的 HTTPS 服务器".into());}
    let url = format!(
        "{}/api/v1/updates/windows?current_version={{{{current_version}}}}",
        server.trim().trim_end_matches('/')
    );
    let url: tauri::Url = url.parse().map_err(|e| format!("服务器地址无效：{}", e))?;
    app.updater_builder()
        .endpoints(vec![url])
        .map_err(|e| e.to_string())?
        .header("Authorization", format!("Bearer {}", token))
        .map_err(|e| e.to_string())?
        .build()
        .map_err(|e| e.to_string())
}

/// Checks for a newer version; with `install` it also downloads, verifies the signature, installs and restarts.
async fn run_update(app: &tauri::AppHandle, server: &str, install: bool) -> Result<Option<UpdateInfo>, String> {
    let updater = build_updater(app, server)?;
    let update = match updater.check().await.map_err(|e| e.to_string())? {
        Some(u) => u,
        None => return Ok(None),
    };
    let info = UpdateInfo { version: update.version.clone(), notes: update.body.clone() };
    if install {
        toast(app, "HomeDrop 正在更新", &format!("发现新版本 {}，安装完成后会自动重启。", info.version));
        update.download_and_install(|_, _| {}, || {}).await.map_err(|e| e.to_string())?;
        app.restart();
    }
    Ok(Some(info))
}

#[tauri::command]
async fn check_update(app: tauri::AppHandle, server: String) -> Result<Option<UpdateInfo>, String> {
    run_update(&app, &server, false).await
}

#[tauri::command]
async fn install_update(app: tauri::AppHandle, server: String) -> Result<(), String> {
    run_update(&app, &server, true).await.map(|_| ())
}

// The mapping contains only hashes; identity is verified by the native client.
static HISTORY_BIND_LOCK: Mutex<()> = Mutex::new(());

// A durable marker prevents clearing partially inherited history before a retry.
fn pending_history_path(app: &tauri::AppHandle, owner: &str) -> Result<std::path::PathBuf, String> {
    Ok(app.path().app_data_dir().map_err(|e| e.to_string())?.join(format!("history-pending-{}.json", owner)))
}

fn ensure_history_clear_ready(app: &tauri::AppHandle, server: &str, token: &str) -> Result<(), String> {
    let path = pending_history_path(app, &sender::owner_key(server, token))?;
    match std::fs::symlink_metadata(path) {
        Ok(_) => Err("历史恢复尚未完成，请重新连接设备后再清空历史".into()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e.to_string()),
    }
}
#[tauri::command]
async fn resolve_endpoint(app:tauri::AppHandle, server:String, lan:String, force:bool, failed:Option<String>)->Result<String,String>{
    if !server.starts_with("https://") || !net::is_allowed(&server) {return Err("设备连接必须使用可信 HTTPS".into());}
    tauri::async_runtime::spawn_blocking(move || {
        let rx=app.state::<Arc<Receiver>>();
        if let Some(previous)=failed {return Ok(rx.resolver().fallback(&server,&lan,&previous).base);}
        if force {rx.resolver().invalidate();}
        Ok(rx.resolver().resolve(&server,&lan).base)
    }).await.map_err(|e|e.to_string())?
}
#[tauri::command]
async fn check_connection(app:tauri::AppHandle, server:String, lan:String, token:String)->Result<net::ConnectionRead,String>{
    if !server.starts_with("https://") { return Err("设备连接必须使用可信 HTTPS".into()); }
    tauri::async_runtime::spawn_blocking(move || {
        app.state::<Arc<Receiver>>().resolver().verify(&server,&lan,(!token.is_empty()).then_some(token.as_str()))
    }).await.map_err(|e|e.to_string())?
}
#[tauri::command]
async fn bind_history_identity(app: tauri::AppHandle, server: String, token: String) -> Result<(), String> {
    tauri::async_runtime::spawn_blocking(move || {
        let _guard = HISTORY_BIND_LOCK.lock().map_err(|e| e.to_string())?;
        let server = server.trim().trim_end_matches('/');
        if token.is_empty() || token != device_token() || server != app.state::<Arc<Receiver>>().server() || !server.starts_with("https://") { return Err("历史身份验证需要有效 HTTPS 凭证".into()); }
        let agent = ureq::AgentBuilder::new().redirects(0).timeout(Duration::from_secs(10)).build();
        let identity: serde_json::Value = agent.get(&format!("{}/api/v1/devices/me", app.state::<Arc<Receiver>>().effective_server())).set("Authorization", &format!("Bearer {}", token)).call().map_err(|e| e.to_string())?.into_json().map_err(|e| e.to_string())?;
        let id = identity["deviceId"].as_str().filter(|v| !v.is_empty()).ok_or("设备身份无效")?;
        // Recheck under the same guard used by credential and server changes.
        let _identity_guard = IDENTITY_COMMIT.lock().map_err(|e| e.to_string())?;
        if identity["pendingApproval"].as_bool() == Some(true) || token != device_token() || server != app.state::<Arc<Receiver>>().server() { return Err("设备身份已变化或尚未批准".into()); }
        let key = sender::owner_key(server, &format!("stable-device:{}", id));
        let owner = sender::owner_key(server, &token);
        let path = app.path().app_data_dir().map_err(|e| e.to_string())?.join("history-identities.json");
        let mut map: std::collections::BTreeMap<String, String> = serde_json::from_slice(&history_db::read_snapshot(&path)?).map_err(|e| e.to_string())?;
        let original_map = serde_json::to_value(&map).map_err(|e| e.to_string())?;
        // A credential owner must never be associated with two stable identities.
        history::validate_identity_map(&map, &key, &owner)?;
        let dir = path.parent().ok_or("历史目录无效")?;
        let interrupted = history::pending_owners(dir, &key)?;
        // A pending marker cannot override an existing mapping to another device.
        for old in &interrupted {
            history::validate_identity_map(&map, &key, old)?;
        }
        let mut sources = interrupted.clone();
        if let Some(old) = map.get(&key) {
            if !history::valid_owner_key(old) { return Err("历史身份映射无效".into()); }
            sources.push(old.clone());
        }
        sources.sort();
        sources.dedup();
        sources.retain(|old| old != &owner);
        let pending = pending_history_path(&app, &owner)?;
        history::ensure_pending_identity(&pending, &key)?;
        // Even when the current owner is already mapped, older markers may
        // still need retirement after an interrupted cleanup. Keep a durable
        // guard until that cleanup finishes.
        history::write_json(&pending, &key)?;
        // Persist every source before copying; a later mapping replacement must
        // not erase the only evidence of an interrupted source migration.
        for old in &sources {
            let marker = pending_history_path(&app, old)?;
            history::ensure_pending_identity(&marker, &key)?;
            history::write_json(&marker, &key)?;
        }
        map.insert(key, owner.clone());
        let next_map = serde_json::to_value(&map).map_err(|e| e.to_string())?;
        // Lock order: identity -> sender -> receiver -> database. Neither
        // staged in-memory history is published if the transaction fails.
        app.state::<Arc<Sender>>().stage_history(&sources, &owner, |send| {
            app.state::<Arc<Receiver>>().stage_history(&sources, &owner, |receive| {
                let mut db = history_db::HistoryDb::open(dir)?;
                let expected = db.read_all()?;
                if expected[2] != original_map { return Err("历史身份映射已变化".into()); }
                db.replace_all(&expected, &[send, receive, next_map])
            })
        })?;
        // Keep the current marker until all older markers have been retired.
        for old in sources.iter().chain(std::iter::once(&owner)) {
            match std::fs::remove_file(pending_history_path(&app, old)?) {
                Ok(()) => (),
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
                Err(e) => return Err(e.to_string()),
            }
        }
        Ok(())
    }).await.map_err(|e| e.to_string())?
}

#[tauri::command]
fn clear_sent_history(app: tauri::AppHandle, tx: tauri::State<'_, Arc<Sender>>, rx: tauri::State<'_, Arc<Receiver>>, token: String, server: String) -> Result<SenderSnapshot, String> {
    let _identity_guard = IDENTITY_COMMIT.lock().map_err(|e| e.to_string())?;
    if token.is_empty() || token != device_token() || server.trim().trim_end_matches('/') != rx.server() { return Err("设备身份已变化".into()); }
    ensure_history_clear_ready(&app, &server, &token)?;
    tx.clear_finished(&server, &token)?;
    Ok(tx.snapshot_for(&server, &token))
}

#[tauri::command]
fn clear_received_history(app: tauri::AppHandle, rx: tauri::State<'_, Arc<Receiver>>, token: String, server: String) -> Result<ReceiverSnapshot, String> {
    let _identity_guard = IDENTITY_COMMIT.lock().map_err(|e| e.to_string())?;
    if token.is_empty() || token != device_token() || server.trim().trim_end_matches('/') != rx.server() { return Err("设备身份已变化".into()); }
    ensure_history_clear_ready(&app, &server, &token)?;
    rx.clear_finished(&token)?;
    Ok(rx.snapshot_for(&token))
}

#[tauri::command]
fn sender_state(tx: tauri::State<'_, Arc<Sender>>, rx: tauri::State<'_, Arc<Receiver>>) -> SenderSnapshot {
    let _guard = IDENTITY_COMMIT.lock().unwrap_or_else(|e| e.into_inner());
    tx.snapshot_for(&rx.server(), &device_token())
}

#[tauri::command]
fn set_autostart(enabled: bool) -> Result<(), String> {
    use winreg::enums::*;
    use winreg::RegKey;
    let hkcu = RegKey::predef(HKEY_CURRENT_USER);
    let (key, _) = hkcu.create_subkey(r"Software\Microsoft\Windows\CurrentVersion\Run")
        .map_err(|e| e.to_string())?;
    if enabled {
        let exe = std::env::current_exe().map_err(|e| e.to_string())?;
        let command = format!("\"{}\" --minimized", exe.display());
        key.set_value("HomeDrop", &command).map_err(|e| e.to_string())
    } else {
        match key.delete_value("HomeDrop") {
            Ok(()) => Ok(()),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
            Err(e) => Err(e.to_string()),
        }
    }
}

fn main() {
    let rx = Receiver::new();
    let rx_loop = rx.clone();
    tauri::Builder::default()
        // Must be the first plugin: a second launch (right-click "send", or a double click on the
        // shortcut) forwards its arguments to the copy that is already running and exits.
        .plugin(tauri_plugin_single_instance::init(|app, args, _cwd| {
            if !desktop::cli(app, &args) && !args.iter().any(|a|a=="--minimized") {
                if let Some(window) = app.get_webview_window("main") {
                    let _ = window.show();
                    let _ = window.unminimize();
                    let _ = window.set_focus();
                }
            }
        }))
        .manage(rx)
        .manage(Sender::new())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_notification::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_store::Builder::default().build())
        .invoke_handler(tauri::generate_handler![resolve_endpoint,check_connection,bind_history_identity, save_device_token, get_device_token, set_autostart, desktop::configure_receiver, receiver_state, clear_sent_history, clear_received_history,
        desktop::send_files, desktop::retry_send, desktop::abandon_send, sender_state, desktop::next_intent,desktop::reveal_main,
        desktop::get_integration,desktop::record_hotkey,desktop::set_integration,desktop::set_drop_peers,desktop::test_notification,
        desktop::default_directory,desktop::validate_directories,desktop::validate_application_directory,desktop::open_application_directory,desktop::dedicated_state,desktop::open_directory,desktop::locate_file,
        desktop::copy_text,check_update, install_update])
        .setup(move |app| {
            if let Ok(dir) = app.path().app_data_dir() {
                if let Err(e) = app.state::<Arc<Sender>>().load_history(dir.join("send-history.json")) {
                    eprintln!("send history load failed: {}", e);
                }
                if let Err(e) = app.state::<Arc<Receiver>>().load_history(dir.join("receive-history.json")) {
                    eprintln!("receive history load failed: {}", e);
                }
            }
            if let (Ok(dir), Some(window)) = (app.path().app_data_dir(), app.get_webview_window("main")) {
                if let Ok(raw) = std::fs::read_to_string(dir.join("window-geometry.json")) {
                    if let Ok((x,y,w,h)) = serde_json::from_str::<(i32,i32,u32,u32)>(&raw) {
                        if let Ok(monitors) = window.available_monitors() {
                            if let Some(m) = monitors.iter().find(|m| {
                                let p=m.position(); let s=m.size();
                                x>=p.x && y>=p.y && (x as i64)<p.x as i64+s.width as i64-100 && (y as i64)<p.y as i64+s.height as i64-100
                            }) {
                                let _ = window.set_size(tauri::PhysicalSize::new(w.max(560).min(m.size().width),h.max(560).min(m.size().height)));
                                let _ = window.set_position(tauri::PhysicalPosition::new(x,y));
                            }
                        }
                    }
                }
            }
            let open = MenuItem::with_id(app, "open", "打开 HomeDrop", true, None::<&str>)?;
            let quit = MenuItem::with_id(app, "quit", "退出 HomeDrop", true, None::<&str>)?;
            let normal=MenuItem::with_id(app,"folder0","打开普通文件目录",false,None::<&str>)?;
            let checklist=MenuItem::with_id(app,"folder1","打开 Checklist 目录",false,None::<&str>)?;
            let backup=MenuItem::with_id(app,"folder2","打开 Server 备份目录",false,None::<&str>)?;
            let sep1=tauri::menu::PredefinedMenuItem::separator(app)?;
            let sep2=tauri::menu::PredefinedMenuItem::separator(app)?;
            let menu=Menu::with_items(app,&[&open,&sep1,&normal,&checklist,&backup,&sep2,&quit])?;
            app.manage(desktop::Folders(vec![normal,checklist,backup]));
            let icon = app.default_window_icon().cloned()
                .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::NotFound, "Default window icon is missing"))?;
            TrayIconBuilder::with_id("homedrop")
                .icon(icon)
                .tooltip("HomeDrop · 未关联设备")
                .show_menu_on_left_click(false)
                .menu(&menu)
                .on_menu_event(move |app, event| match event.id().as_ref() {
                    "open" => {
                        if let Some(window) = app.get_webview_window("main") {
                            let _ = window.show();
                            let _ = window.unminimize();
                            let _ = window.set_focus();
                        }
                    }
                    "folder0" => {let _=desktop::open_directory(0);}
                    "folder1" => {let _=desktop::open_directory(1);}
                    "folder2" => {let _=desktop::open_directory(2);}
                    "quit" => crate::quit(app),
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event {
                        if let Some(window) = tray.app_handle().get_webview_window("main") {
                            let _ = window.show();
                            let _ = window.unminimize();
                            let _ = window.set_focus();
                        }
                    }
                })
                .build(app)?;

            desktop::start_system(app.handle().clone());
            desktop::start_roles(app.handle().clone());

            // Remember which server the local-network address belongs to (survives restarts, even offline).
            if let Ok(dir) = app.path().app_data_dir() {
                let _ = std::fs::create_dir_all(&dir);
                rx_loop.resolver().set_persist_path(dir.join("lan.json"));
            }

            // Presence heartbeat: keeps the registered device online while HomeDrop is resident in the tray.
            start_heartbeat_loop(rx_loop.clone());

            // Background receiver: keeps running while the window is hidden in the tray.
            let handle = app.handle().clone();
            let notify_app = app.handle().clone();
            receiver::spawn_loop(
                rx_loop.clone(),
                || {
                    let t = device_token();
                    if t.is_empty() { None } else { Some(t) }
                },
                || IDENTITY_EPOCH.load(std::sync::atomic::Ordering::SeqCst),
                move || { let _ = handle.emit("receiver-changed", ()); },
                move |name: &str, path: &str| {
                    desktop::received(&notify_app,name,path);
                },
                Duration::from_secs(5),
            );

            // Look for a new version now and then, and install it only while nothing is being transferred.
            let upd_app = app.handle().clone();
            let upd_rx = rx_loop.clone();
            let upd_tx = app.state::<Arc<Sender>>().inner().clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_secs(90));
                loop {
                    if auto_update_enabled(&upd_app) {
                        let server = upd_rx.server();
                        let busy = upd_tx.snapshot().items.iter().any(|r| r.status == "uploading")
                            || upd_rx.snapshot().items.iter().any(|r| r.status == "downloading");
                        if !server.is_empty() && !busy && !device_token().is_empty() {
                            let app2 = upd_app.clone();
                            let _ = tauri::async_runtime::block_on(async move { run_update(&app2, &server, true).await });
                        }
                    }
                    std::thread::sleep(Duration::from_secs(6 * 3600));
                }
            });

            // Every 10 s ask the server what happened to the files we sent (received / expired ...).
            let status_app = app.handle().clone();
            let status_tx = app.state::<Arc<Sender>>().inner().clone();
            let status_rx = rx_loop.clone();
            std::thread::spawn(move || loop {
                std::thread::sleep(Duration::from_secs(10));
                let token = device_token();
                let server = status_rx.effective_server();
                if !token.is_empty() && !server.is_empty() && status_tx.refresh_status(&status_rx.server(), &server, &token) {
                    let _ = status_app.emit("sender-changed", ());
                }
            });

            let cli_args:Vec<String>=std::env::args().collect();
            let sending=desktop::cli(app.handle(),&cli_args);
            let silent=saved_value(app.handle(),"silent").and_then(|v|v.as_bool()).unwrap_or(true);
            if !sending&&(!silent||!cli_args.iter().any(|arg|arg=="--minimized")){desktop::show(app.handle());}
            Ok(())
        })
        .on_window_event(|window, event| {
            if window.label()=="quick-drop"{
                if matches!(event,WindowEvent::Destroyed){desktop::detach_target();}
                if let WindowEvent::DragDrop(event)=event{desktop::overlay_event(window.app_handle(),event);}
                return;
            }
            if window.label() == "main" && matches!(event, WindowEvent::Moved(_) | WindowEvent::Resized(_) | WindowEvent::CloseRequested { .. }) {
                if !window.is_minimized().unwrap_or(true) && !window.is_maximized().unwrap_or(true) {
                    if let (Ok(dir),Ok(p),Ok(s)) = (window.app_handle().path().app_data_dir(),window.outer_position(),window.inner_size()) {
                        if s.width>=560 && s.height>=560 {
                            let _=std::fs::create_dir_all(&dir);
                            if let Ok(raw)=serde_json::to_string(&(p.x,p.y,s.width,s.height)) {
                                let _=std::fs::write(dir.join("window-geometry.json"),raw);
                            }
                        }
                    }
                }
            }
            if let WindowEvent::CloseRequested { api, .. } = event {
                if !saved_value(window.app_handle(),"hideClose").and_then(|v|v.as_bool()).unwrap_or(true){
                    api.prevent_close();crate::quit(window.app_handle());return;
                }
                api.prevent_close();
                let _ = window.hide();
            }
        })
        .run(tauri::generate_context!())
        .expect("error while running HomeDrop");
}
