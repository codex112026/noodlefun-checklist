//! Per-user Explorer verbs, for both files and directories.
use std::io;
use winreg::{enums::*, RegKey};
const DEFAULT_KEY: &str = "H";
fn path(kind: &str, web: bool) -> String {
    format!(
        r"Software\Classes\{}\shell\HomeDrop{}",
        kind,
        if web { "Pickup" } else { "" }
    )
}
pub fn status() -> (bool, String, String) {
    let root = RegKey::predef(HKEY_CURRENT_USER);
    let read = |web| {
        root.open_subkey(path("*", web))
            .and_then(|k| k.get_value::<String, _>("HomeDropKey"))
            .ok()
    };
    let normal = read(false);
    (
        normal.is_some(),
        normal.unwrap_or_else(|| DEFAULT_KEY.into()),
        read(true).unwrap_or_else(|| "W".into()),
    )
}
pub fn configure(enabled: bool, normal: &str, web: &str) -> Result<(), String> {
    let keys = [normal.to_ascii_uppercase(), web.to_ascii_uppercase()];
    if enabled
        && (keys[0] == keys[1]
            || keys
                .iter()
                .any(|k| k.len() != 1 || !k.as_bytes()[0].is_ascii_alphanumeric()))
    {
        return Err("右键访问键应为两个不同的英文字母或数字".into());
    }
    let root = RegKey::predef(HKEY_CURRENT_USER);
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    for kind in ["*", "Directory"] {
        for (i, key) in keys.iter().enumerate() {
            let name = path(kind, i == 1);
            if !enabled {
                if let Err(e) = root.delete_subkey_all(name) {
                    if e.kind() != io::ErrorKind::NotFound {
                        return Err(e.to_string());
                    }
                }
                continue;
            }
            let (action, label) = if i == 0 {
                ("--send", "通过 HomeDrop 发送")
            } else {
                ("--pickup", "HomeDrop 网页取件")
            };
            let (verb, _) = root.create_subkey(name).map_err(|e| e.to_string())?;
            let set = |k: &str, v: &str| verb.set_value(k, &v).map_err(|e| e.to_string());
            set("", &format!("{label}(&{key})"))?;
            set("HomeDropKey", key)?;
            set("Icon", &format!("\"{}\",0", exe.display()))?;
            set("MultiSelectModel", "Player")?;
            let (command, _) = verb.create_subkey("command").map_err(|e| e.to_string())?;
            command
                .set_value("", &format!("\"{}\" {} \"%1\" %*", exe.display(), action))
                .map_err(|e| e.to_string())?;
        }
    }
    Ok(())
}
