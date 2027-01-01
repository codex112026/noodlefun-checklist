//! Windows path, file identity and ownership checks shared by transfer workers.
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File, Metadata},
    io::{self, Read},
    path::{Component, Path, PathBuf},
};

pub fn link(m: &Metadata) -> bool {
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        m.file_attributes() & 0x400 != 0
    }
    #[cfg(not(windows))]
    {
        m.file_type().is_symlink()
    }
}

pub fn checked(path: &Path) -> io::Result<PathBuf> {
    if !path.is_absolute() || path.components().any(|c| matches!(c, Component::ParentDir)) {
        return Err(io::Error::other("请使用完整的本地路径"));
    }
    for p in path.ancestors() {
        let meta = fs::symlink_metadata(p)?;
        if link(&meta) {
            return Err(io::Error::other("不允许符号链接、联接或重解析点"));
        }
    }
    fs::canonicalize(path)
}
pub fn clean_component(s: &str) -> bool {
    !s.is_empty()
        && s != "."
        && s != ".."
        && !s.ends_with([' ', '.'])
        && !s
            .chars()
            .any(|c| c.is_control() || r#"<>:"/\|?*"#.contains(c))
        && crate::receiver::sanitize_name(s) == s
        && !matches!(
            s.split('.')
                .next()
                .unwrap_or("")
                .trim_end()
                .to_uppercase()
                .as_str(),
            "NUL"
                | "PRN"
                | "CON"
                | "AUX"
                | "CONOUT$"
                | "CONIN$"
                | "COM¹"
                | "COM²"
                | "COM³"
                | "LPT¹"
                | "LPT²"
                | "LPT³"
        )
}
pub fn directory(p: &Path) -> Result<PathBuf, String> {
    let d = checked(p).map_err(|e| format!("目录不可用 · {e}"))?;
    if !d.is_dir() {
        return Err("请选择现有文件夹".into());
    }
    Ok(d)
}
// An unplugged dedicated drive must not disable the normal folder. Check both raw
// and resolved paths. Selection and every actual use still validate the chosen root.
fn distinct(paths: &[PathBuf]) -> Result<(), String> {
    let mut existing: Vec<PathBuf> = Vec::new();
    for p in paths {
        let key = PathBuf::from(p.to_string_lossy().to_lowercase());
        if existing
            .iter()
            .any(|other| key.starts_with(other) || other.starts_with(&key))
        {
            return Err("接收目录不能重复或彼此嵌套".into());
        }
        existing.push(key);
    }
    Ok(())
}
pub fn validate_dirs(paths: &[String]) -> Result<(), String> {
    let raw: Vec<_> = paths
        .iter()
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .collect();
    distinct(&raw)?;
    let mut existing = Vec::new();
    for (i, p) in paths.iter().enumerate().filter(|(_, s)| !s.is_empty()) {
        let path = Path::new(p);
        if i != 0 && !path.try_exists().unwrap_or(false) {
            continue;
        }
        existing.push(directory(path)?);
    }
    distinct(&existing)
}
#[test]
fn unavailable_dedicated_root_is_isolated_but_cannot_be_used_or_nested() {
    let base = std::env::temp_dir().join(format!("hd-unmounted-{}", std::process::id()));
    let normal = base.join("normal");
    let other = base.join("external");
    fs::create_dir_all(&normal).unwrap();
    let roots = [
        normal.display().to_string(),
        other.display().to_string(),
        String::new(),
    ];
    assert!(validate_dirs(&roots).is_ok());
    assert!(writable(&roots[1]).is_err());
    assert!(
        validate_dirs(&[roots[0].clone(), normal.join("child").display().to_string()]).is_err()
    );
    assert!(!other.exists());
    fs::remove_dir(&normal).unwrap();
    fs::remove_dir(&base).unwrap();
}
pub fn fingerprint(file: &File) -> io::Result<String> {
    #[cfg(windows)]
    {
        use std::os::windows::io::AsRawHandle;
        #[link(name = "kernel32")]
        extern "system" {
            fn GetFileInformationByHandle(h: *mut std::ffi::c_void, info: *mut u32) -> i32;
        }
        // BY_HANDLE_FILE_INFORMATION consists of 13 DWORDs.
        let mut info = [0u32; 13];
        if unsafe { GetFileInformationByHandle(file.as_raw_handle(), info.as_mut_ptr()) } == 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(format!(
            "{}-{}-{}-{}-{}",
            info[7], info[11], info[12], info[1], info[2]
        ))
    }
    #[cfg(not(windows))]
    {
        use std::os::unix::fs::MetadataExt;
        let m = file.metadata()?;
        Ok(format!("{}-{}", m.dev(), m.ino()))
    }
}
pub fn hash_file(path: &Path) -> io::Result<(String, String, u64)> {
    let path = checked(path)?;
    let mut f = File::open(path)?;
    if !f.metadata()?.is_file() {
        return Err(io::Error::other("请选择普通文件"));
    }
    let mut h = Sha256::new();
    let mut buf = [0u8; 65536];
    let mut size = 0;
    loop {
        let n = f.read(&mut buf)?;
        if n == 0 {
            break;
        }
        size += n as u64;
        h.update(&buf[..n]);
    }
    Ok((format!("{:x}", h.finalize()), fingerprint(&f)?, size))
}
pub fn verified(path: &Path, digest: &str, key: &str, size: u64) -> bool {
    hash_file(path).is_ok_and(|(h, k, s)| h == digest && k == key && s == size)
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn traversal_and_reserved_names() {
        for n in [
            "", ".", "..", "../x", "a\\b", "A:x", "COM1.pdf", "lpt²", "NUL .x", "file.",
        ] {
            assert!(!clean_component(n), "{n}");
        }
        assert!(clean_component("2026-12-29_账单.pdf"));
    }
    #[test]
    fn nested_directories_and_duplicates() {
        let a = std::env::temp_dir();
        let b = a.join(format!("hd-sub-{}", std::process::id()));
        fs::create_dir_all(&b).unwrap();
        let paths = [a.display().to_string(), b.display().to_string()];
        assert!(validate_dirs(&paths).is_err());
        assert!(validate_dirs(&[paths[1].clone(), paths[1].clone()]).is_err());
        fs::remove_dir(&b).unwrap();
    }
}
pub fn remove_managed(path: &Path, key: &str, digest: &str, size: u64) -> io::Result<()> {
    let _ = checked(path)?;
    #[cfg(windows)]
    {
        use std::os::windows::{fs::OpenOptionsExt, io::AsRawHandle};
        use windows::Win32::{
            Foundation::HANDLE,
            Storage::FileSystem::{
                FileDispositionInfo, SetFileInformationByHandle, FILE_DISPOSITION_INFO,
            },
        };
        let f = fs::OpenOptions::new()
            .access_mode(0x80000000 | 0x10000)
            .share_mode(1)
            .custom_flags(0x00200000)
            .open(path)?;
        if fingerprint(&f)? != key || !verified(path, digest, key, size) {
            return Err(io::Error::other("备份已被替换"));
        }
        let info = FILE_DISPOSITION_INFO {
            DeleteFile: true.into(),
        };
        unsafe {
            SetFileInformationByHandle(
                HANDLE(f.as_raw_handle()),
                FileDispositionInfo,
                (&info as *const FILE_DISPOSITION_INFO).cast(),
                std::mem::size_of_val(&info) as u32,
            )
        }
        .map_err(io::Error::other)
    }
    #[cfg(not(windows))]
    {
        if !verified(path, digest, key, size) {
            return Err(io::Error::other("文件已变化"));
        }
        fs::remove_file(path)
    }
}

/// Probe write and cleanup using a fresh, exclusively created sibling, never a user file.
pub fn writable(value: &str) -> Result<(), String> {
    use std::io::Write;
    if value.is_empty() {
        return Err("请先选择普通文件接收目录".into());
    }
    let path = directory(Path::new(value))?;
    let probe = path.join(format!(
        ".homedrop-{:x}-{:x}.probe",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos()
    ));
    let mut f = File::options()
        .write(true)
        .create_new(true)
        .open(&probe)
        .map_err(|_| "接收目录不可写，请重新选择")?;
    let ok = f.write_all(b"R5").and_then(|_| f.sync_data());
    drop(f);
    fs::remove_file(probe)
        .and(ok)
        .map_err(|_| "接收目录写入或清理失败，请检查权限".into())
}
pub fn tray_title(names: &[String]) -> String {
    if names.is_empty() {
        return "HomeDrop · 未关联设备".into();
    }
    let clean = names
        .iter()
        .map(|n| n.chars().filter(|c| !c.is_control()).collect::<String>())
        .collect::<Vec<_>>();
    let full = format!("HomeDrop · {}", clean.join("、"));
    if full.encode_utf16().count() <= 127 {
        return full;
    }
    let tail = format!("… · 共 {} 台", names.len());
    let mut room = 127 - tail.encode_utf16().count();
    let mut text = String::new();
    for c in full.chars() {
        if c.len_utf16() > room {
            break;
        }
        room -= c.len_utf16();
        text.push(c)
    }
    text + &tail
}
#[test]
fn tray_counts_unicode_without_splitting() {
    assert!(tray_title(&[]).contains("未关联设备"));
    assert!(tray_title(&["手机（离线）".into()]).contains("离线"));
    let text = tray_title(&vec!["💻小电脑（省电待机）".into(); 30]);
    assert!(text.encode_utf16().count() <= 127 && text.ends_with("共 30 台"));
}
#[test]
fn missing_is_not_recreated_by_probe() {
    let p = std::env::temp_dir().join(format!("hd-check-{}", std::process::id()));
    assert!(writable("").is_err());
    assert!(writable(p.to_str().unwrap()).is_err());
    fs::create_dir(&p).unwrap();
    writable(p.to_str().unwrap()).unwrap();
    assert_eq!(p.read_dir().unwrap().count(), 0);
    fs::remove_dir(p).unwrap();
}
