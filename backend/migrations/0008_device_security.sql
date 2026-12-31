-- Preserve previously enrolled, non-revoked identities; new devices require approval.
ALTER TABLE devices ADD COLUMN approved INTEGER NOT NULL DEFAULT 0;
UPDATE devices SET approved = 1 WHERE revoked = 0;
ALTER TABLE homedrop_config ADD COLUMN rotation_required INTEGER NOT NULL DEFAULT 0;
ALTER TABLE homedrop_config ADD COLUMN rotation_epoch INTEGER NOT NULL DEFAULT 0;
CREATE TABLE admin_sessions (id_hash TEXT PRIMARY KEY, expires_at INTEGER NOT NULL);
CREATE INDEX admin_sessions_expiry ON admin_sessions(expires_at);
