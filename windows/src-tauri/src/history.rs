use std::{fs, io::Write, path::Path, sync::atomic::{AtomicU64, Ordering}};
use serde::Serialize;

static NEXT_TEMP: AtomicU64 = AtomicU64::new(0);

// A failed serialization or replacement must leave the previous snapshot intact.
pub fn write_json(path: &Path, value: &impl Serialize) -> Result<(), String> {
    if let Some(parent) = path.parent() { fs::create_dir_all(parent).map_err(|e| e.to_string())?; }
    let (tmp, mut file) = loop {
        let n = NEXT_TEMP.fetch_add(1, Ordering::Relaxed);
        let tmp = path.with_extension(format!("tmp-{}-{}", std::process::id(), n));
        match fs::OpenOptions::new().write(true).create_new(true).open(&tmp) {
            Ok(file) => break (tmp, file),
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e.to_string()),
        }
    };
    let result = (|| -> Result<(), Box<dyn std::error::Error>> {
        serde_json::to_writer(&mut file, value)?;
        file.flush()?;
        file.sync_all()?;
        Ok(())
    })();
    drop(file);
    let result = result.and_then(|_| { fs::rename(&tmp, path)?; Ok(()) });
    if result.is_err() { let _ = fs::remove_file(&tmp); }
    result.map_err(|e| e.to_string())
}

pub fn valid_owner_key(key: &str) -> bool {
    key.len() == 64 && key.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

// Reject corrupt or conflicting mappings before any history is copied.
pub fn validate_identity_map(map: &std::collections::BTreeMap<String, String>, stable: &str, owner: &str) -> Result<(), String> {
    if !valid_owner_key(stable) || !valid_owner_key(owner) { return Err("历史设备身份无效".into()); }
    let mut seen = std::collections::BTreeSet::new();
    for (key, value) in map {
        if !valid_owner_key(key) || !valid_owner_key(value) || !seen.insert(value) {
            return Err("历史身份映射损坏或冲突".into());
        }
        if value == owner && key != stable { return Err("历史凭证归属冲突".into()); }
    }
    Ok(())
}

// Never overwrite a pending marker belonging to another stable identity.
pub fn ensure_pending_identity(path: &Path, stable_key: &str) -> Result<(), String> {
    if !valid_owner_key(stable_key) { return Err("历史设备身份无效".into()); }
    match fs::symlink_metadata(path) {
        Ok(meta) if !meta.is_file() => return Err("历史迁移标记不是普通文件".into()),
        Ok(_) => (),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(()),
        Err(e) => return Err(e.to_string()),
    }
    match fs::read(path) {
        Ok(raw) => {
            let existing: String = serde_json::from_slice(&raw).map_err(|e| e.to_string())?;
            if existing != stable_key { return Err("历史迁移身份冲突，请保留原始历史".into()); }
            Ok(())
        }
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e.to_string()),
    }
}

// Find interrupted migrations for this verified stable identity only.
pub fn pending_owners(dir: &Path, stable_key: &str) -> Result<Vec<String>, String> {
    if !valid_owner_key(stable_key) { return Err("历史设备身份无效".into()); }
    let mut owners = Vec::new();
    let entries = match fs::read_dir(dir) {
        Ok(entries) => entries,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(owners),
        Err(e) => return Err(e.to_string()),
    };
    for entry in entries {
        let entry = entry.map_err(|e| e.to_string())?;
        let name = entry.file_name();
        let Some(name) = name.to_str() else { continue; };
        let Some(owner) = name.strip_prefix("history-pending-").and_then(|n| n.strip_suffix(".json")) else { continue; };
        if !valid_owner_key(owner) { continue; }
        if !entry.file_type().map_err(|e| e.to_string())?.is_file() { return Err("历史迁移标记不是普通文件".into()); }
        let key: String = serde_json::from_slice(&fs::read(entry.path()).map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
        if !valid_owner_key(&key) { return Err("历史迁移标记无效，请保留原始历史并检查存储".into()); }
        if key == stable_key { owners.push(owner.to_owned()); }
    }
    owners.sort();
    Ok(owners)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn identity_map_rejects_conflicting_owners() {
        let a = "a".repeat(64);
        let b = "b".repeat(64);
        let c = "c".repeat(64);
        let mut map = std::collections::BTreeMap::new();
        map.insert(a.clone(), c.clone());
        assert!(validate_identity_map(&map, &a, &c).is_ok());
        assert!(validate_identity_map(&map, &b, &c).is_err());
        map.insert(b.clone(), c.clone());
        assert!(validate_identity_map(&map, &a, &c).is_err());
    }
    #[test]
    fn pending_owners_are_scoped_to_stable_identity() {
        let dir = std::env::temp_dir().join(format!("homedrop-pending-test-{}-{}", std::process::id(), NEXT_TEMP.fetch_add(1, Ordering::Relaxed)));
        let a = "a".repeat(64);
        let b = "b".repeat(64);
        write_json(&dir.join(format!("history-pending-{}.json", a)), &"c".repeat(64)).unwrap();
        write_json(&dir.join(format!("history-pending-{}.json", b)), &"d".repeat(64)).unwrap();
        let marker = dir.join(format!("history-pending-{}.json", a));
        assert!(ensure_pending_identity(&marker, &"c".repeat(64)).is_ok());
        assert!(ensure_pending_identity(&marker, &"d".repeat(64)).is_err());
        assert_eq!(pending_owners(&dir, &"c".repeat(64)).unwrap(), vec![a]);
        assert!(pending_owners(&dir, &"e".repeat(64)).unwrap().is_empty());
        assert!(pending_owners(&dir, "invalid").is_err());
        write_json(&dir.join(format!("history-pending-{}.json", b)), &"invalid").unwrap();
        assert!(pending_owners(&dir, &"c".repeat(64)).is_err());
        fs::remove_file(dir.join(format!("history-pending-{}.json", b))).unwrap();
        let invalid = dir.join(format!("history-pending-{}.json", b));
        fs::create_dir(&invalid).unwrap();
        assert!(ensure_pending_identity(&invalid, &"c".repeat(64)).is_err());
        assert!(pending_owners(&dir, &"c".repeat(64)).is_err());
        fs::remove_dir_all(dir).unwrap();
    }
    #[test]
    fn replacement_and_failed_serialization_preserve_snapshot() {
        struct Bad;
        impl Serialize for Bad {
            fn serialize<S: serde::Serializer>(&self, _: S) -> Result<S::Ok, S::Error> {
                Err(serde::ser::Error::custom("intentional failure"))
            }
        }
        let dir = std::env::temp_dir().join(format!("homedrop-history-test-{}-{}", std::process::id(), NEXT_TEMP.fetch_add(1, Ordering::Relaxed)));
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("history.json");
        write_json(&path, &vec![1]).unwrap();
        write_json(&path, &vec![2]).unwrap();
        assert!(write_json(&path, &Bad).is_err());
        assert_eq!(fs::read_to_string(&path).unwrap(), "[2]");
        assert_eq!(fs::read_dir(&dir).unwrap().count(), 1);
        fs::remove_dir_all(dir).unwrap();
    }
}
