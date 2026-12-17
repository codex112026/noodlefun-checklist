-- E-Mail-Freigabe ersetzt die bisherige Einmal-Kopplung per Code.
ALTER TABLE devices ADD COLUMN email TEXT;
CREATE TABLE authorized_emails (
  email TEXT PRIMARY KEY COLLATE BINARY,
  active INTEGER NOT NULL DEFAULT 1,
  created_at INTEGER NOT NULL
);
CREATE INDEX idx_devices_email ON devices(email);

DROP TABLE IF EXISTS pair_codes;
