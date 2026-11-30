-- One row holding the latest snapshot of everything on the phone (phase 1: the phone is the source of truth).
CREATE TABLE IF NOT EXISTS snapshot (
  id         INTEGER PRIMARY KEY CHECK (id = 1),
  json       TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
