use crate::safety::{checked, clean_component, fingerprint, link};
use std::{
    collections::HashSet,
    fs::{self, File},
    io::{self, Write},
    path::{Path, PathBuf},
    sync::atomic::{AtomicU64, Ordering},
};
use zip::write::FileOptions;
static SEQ: AtomicU64 = AtomicU64::new(0);

pub fn name(from: &str, to: Option<&str>, date: &str) -> String {
    let clean = |s: &str| crate::receiver::sanitize_name(&s.chars().take(48).collect::<String>());
    let suffix = to
        .map(|n| format!("→{}", clean(n)))
        .unwrap_or_else(|| "_网页取件".into());
    format!("{}{}_{}.zip", clean(from), suffix, date)
}
fn unique(root: &Path, used: &mut HashSet<String>) -> io::Result<String> {
    let part = root
        .file_name()
        .and_then(|v| v.to_str())
        .filter(|v| clean_component(v))
        .ok_or_else(|| io::Error::other("无效文件名或磁盘根目录"))?;
    let stem = root.file_stem().and_then(|s| s.to_str()).unwrap_or(part);
    let ext = root
        .extension()
        .and_then(|s| s.to_str())
        .map(|e| format!(".{e}"))
        .unwrap_or_default();
    for n in 0..10000 {
        let key = if n == 0 {
            part.to_string()
        } else {
            format!("{stem} ({n}){ext}")
        };
        if used.insert(key.to_lowercase()) {
            return Ok(key);
        }
    }
    Err(io::Error::other("同名文件过多"))
}
// Each owned archive has a separate file-identity marker. A filename alone is never authority to remove a file.
pub fn release(path: &Path, staging: &Path) -> bool {
    if path.parent() != Some(staging)
        || !path
            .file_name()
            .and_then(|x| x.to_str())
            .is_some_and(|s| s.starts_with("batch-") && s.ends_with(".zip"))
        || checked(staging).is_err()
    {
        return false;
    }
    let marker = path.with_extension("owner");
    if checked(&marker).is_err() {
        return false;
    }
    let Ok(owner) = fs::read_to_string(&marker) else {
        return false;
    };
    if checked(path).is_err()
        || !File::open(path)
            .and_then(|f| fingerprint(&f))
            .is_ok_and(|k| k == owner)
    {
        return false;
    }
    if fs::remove_file(path).is_err() {
        return false;
    }
    let _ = fs::remove_file(marker);
    true
}
pub fn sweep(staging: &Path, live: &HashSet<PathBuf>) {
    let Ok(dir) = checked(staging) else {
        return;
    };
    let Ok(entries) = fs::read_dir(&dir) else {
        return;
    };
    for e in entries.flatten() {
        let path = e.path();
        if path.extension().is_some_and(|x| x == "owner") {
            let zip = path.with_extension("zip");
            if !live.contains(&zip) {
                release(&zip, &dir);
            }
        }
    }
}
pub fn pack(paths: &[PathBuf], stage: &Path) -> io::Result<PathBuf> {
    if paths.is_empty() {
        return Err(io::Error::other("文件为空"));
    }
    let roots = paths
        .iter()
        .map(|p| checked(p))
        .collect::<Result<Vec<_>, _>>()?;
    let stage = checked(
        stage
            .parent()
            .ok_or_else(|| io::Error::other("临时目录不可用"))?,
    )?
    .join("outgoing");
    if roots
        .iter()
        .any(|p| stage.starts_with(p) || p.starts_with(&stage))
    {
        return Err(io::Error::other("不能打包应用临时目录"));
    }
    fs::create_dir_all(&stage)?;
    let stage = checked(&stage)?;
    let (out, mut file) = loop {
        let n = SEQ.fetch_add(1, Ordering::Relaxed);
        let id = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos();
        let path = stage.join(format!("batch-{id}-{n}.zip"));
        match File::create_new(&path) {
            Ok(f) => break (path, f),
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        }
    };
    let marker = out.with_extension("owner");
    let write_marker = || -> io::Result<()> {
        let mut m = File::create_new(&marker)?;
        m.write_all(fingerprint(&file)?.as_bytes())?;
        m.sync_all()
    };
    if let Err(e) = write_marker() {
        drop(file);
        let _ = fs::remove_file(&out);
        return Err(e);
    }
    let result = (|| -> io::Result<()> {
        let mut zip = zip::ZipWriter::new(&mut file);
        let opts = FileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated)
            .large_file(true);
        let mut used = HashSet::new();
        let mut names = HashSet::new();
        for root in &roots {
            let top = unique(root, &mut used)?;
            for e in walkdir::WalkDir::new(root)
                .follow_links(false)
                .follow_root_links(false)
            {
                let e = e.map_err(io::Error::other)?;
                let p = e.path();
                let meta = fs::symlink_metadata(p)?;
                if link(&meta) || (!meta.is_dir() && !meta.is_file()) {
                    return Err(io::Error::other("目录包含链接、重解析点或特殊文件"));
                }
                let mut name = top.clone();
                for v in p.strip_prefix(root).map_err(io::Error::other)?.iter() {
                    let v = v
                        .to_str()
                        .filter(|s| clean_component(s))
                        .ok_or_else(|| io::Error::other("ZIP 路径非法"))?;
                    name.push('/');
                    name.push_str(v);
                }
                if !names.insert(name.to_lowercase()) {
                    return Err(io::Error::other("ZIP 内文件名冲突"));
                }
                if meta.is_dir() {
                    zip.add_directory(format!("{name}/"), opts)?;
                } else {
                    let mut input = File::open(checked(p)?)?;
                    zip.start_file(name, opts)?;
                    if io::copy(&mut input, &mut zip)? != meta.len() {
                        return Err(io::Error::other("压缩过程中原文件已变化"));
                    }
                }
            }
        }
        zip.finish()?.flush()?;
        Ok(())
    })()
    .and_then(|_| file.sync_all());
    drop(file);
    if let Err(e) = result {
        release(&out, &stage);
        return Err(e);
    }
    Ok(out)
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn packed_paths_and_orphans() {
        let r = std::env::temp_dir().join(format!("hd-multi-{}", std::process::id()));
        for d in ["one", "two", "state"] {
            fs::create_dir_all(r.join(d)).unwrap();
        }
        let a = r.join("one/a.txt");
        let b = r.join("two/a.txt");
        fs::write(&a, "1").unwrap();
        fs::write(&b, "2").unwrap();
        let stage = r.join("state/outgoing");
        let p = pack(&[a.clone(), b.clone(), r.join("one")], &stage).unwrap();
        let mut z = zip::ZipArchive::new(File::open(&p).unwrap()).unwrap();
        for n in ["a.txt", "a (1).txt", "one/a.txt"] {
            assert!(z.by_name(n).is_ok());
        }
        drop(z);
        let original = stage.join("batch-user.zip");
        fs::write(&original, "user").unwrap();
        sweep(&stage, &HashSet::from([p.clone()]));
        assert!(p.exists());
        sweep(&stage, &HashSet::new());
        assert!(!p.exists() && a.exists() && b.exists() && original.exists());
        fs::remove_dir_all(r).unwrap();
    }
    #[test]
    fn date_and_web_names() {
        assert_eq!(
            name("发送方", Some("接收方"), "26.12.29"),
            "发送方→接收方_26.12.29.zip"
        );
        assert_eq!(name("Kang", None, "26.12.29"), "Kang_网页取件_26.12.29.zip");
    }
}
