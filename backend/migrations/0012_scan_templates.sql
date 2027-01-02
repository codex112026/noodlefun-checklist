CREATE TABLE scan_templates (
  id TEXT PRIMARY KEY NOT NULL,
  issuer TEXT NOT NULL,
  kind TEXT NOT NULL CHECK(kind IN ('RN','LS')),
  supplier TEXT NOT NULL,
  prefix TEXT NOT NULL,
  digits INTEGER NOT NULL CHECK(digits BETWEEN 3 AND 16),
  status TEXT NOT NULL DEFAULT 'auto' CHECK(status IN ('auto','enabled','disabled','deleted')),
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE TABLE scan_template_votes (
  number_hash TEXT PRIMARY KEY NOT NULL,
  template_id TEXT NOT NULL REFERENCES scan_templates(id),
  device_id TEXT NOT NULL,
  created_at INTEGER NOT NULL
);
CREATE INDEX scan_votes_by_template ON scan_template_votes(template_id);
