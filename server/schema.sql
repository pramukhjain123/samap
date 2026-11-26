CREATE TABLE IF NOT EXISTS jobs (
  id        TEXT PRIMARY KEY,
  created   INTEGER NOT NULL,
  updated   INTEGER NOT NULL,
  filename  TEXT NOT NULL,
  mime      TEXT NOT NULL,
  size      INTEGER NOT NULL,
  options   TEXT NOT NULL,
  state     TEXT NOT NULL,          -- queued | claimed | printing | done | failed | canceled
  message   TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS jobs_state_created ON jobs(state, created);

CREATE TABLE IF NOT EXISTS device (
  id            INTEGER PRIMARY KEY CHECK (id = 1),
  last_seen     INTEGER NOT NULL,
  printer       TEXT NOT NULL DEFAULT '',
  printer_state TEXT NOT NULL DEFAULT '',
  reasons       TEXT NOT NULL DEFAULT '',
  app           TEXT NOT NULL DEFAULT ''
);
