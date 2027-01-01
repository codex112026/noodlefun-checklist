//! Transactional snapshot storage. Legacy files are read-only import sources.
//! Live snapshot persistence and atomic identity migration.
use rusqlite::{params, Connection, OptionalExtension, TransactionBehavior};
use serde_json::Value;
use std::{fs, path::Path};

const NAMES: [&str; 3] = ["send-history.json", "receive-history.json", "history-identities.json"];

pub struct HistoryDb(Connection);

impl HistoryDb {
    pub fn open(dir: &Path) -> Result<Self, String> {
        fs::create_dir_all(dir).map_err(|e| e.to_string())?;
        let mut conn = Connection::open(dir.join("history.sqlite3")).map_err(|e| e.to_string())?;
        conn.busy_timeout(std::time::Duration::from_secs(5)).map_err(|e| e.to_string())?;
        conn.execute_batch("PRAGMA synchronous=FULL; CREATE TABLE IF NOT EXISTS snapshots (name TEXT PRIMARY KEY, payload TEXT NOT NULL); CREATE TABLE IF NOT EXISTS metadata (name TEXT PRIMARY KEY, value TEXT NOT NULL);").map_err(|e| e.to_string())?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate).map_err(|e| e.to_string())?;
        let imported: Option<String> = tx.query_row("SELECT value FROM metadata WHERE name='legacy_import'", [], |r| r.get(0)).optional().map_err(|e| e.to_string())?;
        match imported.as_deref() {
            Some("1") => (),
            Some(_) => return Err("未知历史数据库版本".into()),
            None => {
                for name in NAMES {
                    let path = dir.join(name);
                    let raw = match fs::symlink_metadata(&path) {
                        Ok(m) if m.is_file() => fs::read(&path).map_err(|e| e.to_string())?,
                        Ok(_) => return Err(format!("历史来源不是普通文件: {name}")),
                        Err(e) if e.kind() == std::io::ErrorKind::NotFound => b"{}".to_vec(),
                        Err(e) => return Err(e.to_string()),
                    };
                    let value: Value = serde_json::from_slice(&raw).map_err(|e| e.to_string())?;
                    validate(name, &value)?;
                    tx.execute("INSERT INTO snapshots(name,payload) VALUES (?1,?2)", params![name, value.to_string()]).map_err(|e| e.to_string())?;
                }
                tx.execute("INSERT INTO metadata VALUES ('legacy_import','1')", []).map_err(|e| e.to_string())?;
            }
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(Self(conn))
    }

    pub fn read_all(&mut self) -> Result<[Value; 3], String> {
        let tx = self.0.transaction().map_err(|e| e.to_string())?;
        let mut values = Vec::new();
        for name in NAMES {
            let raw: String = tx.query_row("SELECT payload FROM snapshots WHERE name=?1", [name], |r| r.get(0)).map_err(|e| e.to_string())?;
            let value = serde_json::from_str(&raw).map_err(|e| e.to_string())?;
            validate(name, &value)?;
            values.push(value);
        }
        tx.commit().map_err(|e| e.to_string())?;
        values.try_into().map_err(|_| "历史快照数量无效".into())
    }

    // Compare-and-swap prevents a stale snapshot from overwriting newer history.
    pub fn replace_all(&mut self, expected: &[Value; 3], next: &[Value; 3]) -> Result<(), String> {
        let tx = self.0.transaction_with_behavior(TransactionBehavior::Immediate).map_err(|e| e.to_string())?;
        for (i, name) in NAMES.iter().enumerate() {
            validate(name, &next[i])?;
            let raw: String = tx.query_row("SELECT payload FROM snapshots WHERE name=?1", [name], |r| r.get(0)).map_err(|e| e.to_string())?;
            let current: Value = serde_json::from_str(&raw).map_err(|e| e.to_string())?;
            if current != expected[i] { return Err("历史已变化，请重新读取".into()); }
            tx.execute("UPDATE snapshots SET payload=?2 WHERE name=?1", params![name, next[i].to_string()]).map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())
    }
}

fn validate(name: &str, value: &Value) -> Result<(), String> {
    let map = value.as_object().ok_or("历史快照必须是对象")?;
    let mut owners = std::collections::BTreeSet::new();
    for (key, val) in map {
        if !crate::history::valid_owner_key(key) { return Err("历史身份键无效".into()); }
        if name == NAMES[2] {
            let owner = val.as_str().ok_or("历史身份映射无效")?;
            if !crate::history::valid_owner_key(owner) || !owners.insert(owner) { return Err("历史身份映射冲突".into()); }
        } else if !val.is_array() { return Err("历史记录必须是数组".into()); }
    }
    Ok(())
}

// Each normal history update touches only its own snapshot, never the other
// history or identity mapping. Legacy files remain unchanged after import.
pub fn read_snapshot(path: &Path) -> Result<Vec<u8>, String> {
    let (dir, name) = snapshot_location(path)?;
    let db = HistoryDb::open(dir)?;
    let raw: String = db.0.query_row("SELECT payload FROM snapshots WHERE name=?1", [name], |r| r.get(0)).map_err(|e| e.to_string())?;
    let value: Value = serde_json::from_str(&raw).map_err(|e| e.to_string())?;
    validate(name, &value)?;
    Ok(raw.into_bytes())
}

pub fn write_snapshot(path: &Path, data: &impl serde::Serialize) -> Result<(), String> {
    let (dir, name) = snapshot_location(path)?;
    let value = serde_json::to_value(data).map_err(|e| e.to_string())?;
    validate(name, &value)?;
    let mut db = HistoryDb::open(dir)?;
    let tx = db.0.transaction_with_behavior(TransactionBehavior::Immediate).map_err(|e| e.to_string())?;
    let count = tx.execute("UPDATE snapshots SET payload=?2 WHERE name=?1", params![name, value.to_string()]).map_err(|e| e.to_string())?;
    if count != 1 { return Err("历史快照缺失".into()); }
    tx.commit().map_err(|e| e.to_string())
}

fn snapshot_location(path: &Path) -> Result<(&Path, &str), String> {
    let dir = path.parent().ok_or("历史目录无效")?;
    let name = path.file_name().and_then(|n| n.to_str()).ok_or("历史文件名无效")?;
    if !NAMES.contains(&name) { return Err("未知历史快照".into()); }
    Ok((dir, name))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn import_update_and_stale_transaction() {
        let dir = std::env::temp_dir().join(format!("homedrop-db-test-{}-{}", std::process::id(), std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join(NAMES[0]);
        let owner = "a".repeat(64);
        let mut initial = serde_json::Map::new();
        initial.insert(owner.clone(), serde_json::json!([]));
        let legacy = Value::Object(initial);
        fs::write(&path, legacy.to_string()).unwrap();
        let mut db = HistoryDb::open(&dir).unwrap();
        let before = db.read_all().unwrap();
        assert_eq!(before[0], legacy);
        let mut next = before.clone();
        next[0] = serde_json::json!({});
        write_snapshot(&path, &next[0]).unwrap();
        assert!(db.replace_all(&before, &before).is_err());
        assert_eq!(db.read_all().unwrap(), next);
        assert_eq!(fs::read_to_string(&path).unwrap(), legacy.to_string());
        let mut invalid = next.clone();
        invalid[0] = legacy;
        invalid[2] = serde_json::json!({"invalid": "invalid"});
        assert!(db.replace_all(&next, &invalid).is_err());
        assert_eq!(db.read_all().unwrap(), next);
        drop(db);
        fs::remove_dir_all(dir).unwrap();
    }
}
