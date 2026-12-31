CREATE TABLE IF NOT EXISTS homedrop_security_events (
  id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, kind TEXT NOT NULL,
  old_origin TEXT NOT NULL, old_app TEXT NOT NULL, new_origin TEXT NOT NULL, new_app TEXT NOT NULL,
  prior_status INTEGER NOT NULL, verified INTEGER NOT NULL
);
