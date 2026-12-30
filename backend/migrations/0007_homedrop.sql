ALTER TABLE devices ADD COLUMN homedrop_allowed INTEGER NOT NULL DEFAULT 0;
CREATE TABLE homedrop_config (
  singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
  base_url TEXT NOT NULL, application_id TEXT NOT NULL,
  token_cipher TEXT NOT NULL, token_iv TEXT NOT NULL,
  naming TEXT NOT NULL, keep_days INTEGER NOT NULL, updated_at INTEGER NOT NULL
);
CREATE TABLE homedrop_upload_logs (
  device TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, time INTEGER NOT NULL,
  result TEXT NOT NULL, reason TEXT NOT NULL, received_at INTEGER NOT NULL,
  PRIMARY KEY(device, id)
);
CREATE INDEX homedrop_log_age ON homedrop_upload_logs(received_at);
