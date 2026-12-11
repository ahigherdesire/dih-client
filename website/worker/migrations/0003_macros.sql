-- Public Macro Library. A macro is the client's shareable NBT (gzip, base64), already stripped of addon steps,
-- Java sources and file paths by the client; the Worker re-checks the step types before storing it.
CREATE TABLE macros (
  id          TEXT PRIMARY KEY,           -- 10 random base32 chars
  name        TEXT NOT NULL,
  description TEXT NOT NULL DEFAULT '',
  tags        TEXT NOT NULL DEFAULT '',   -- comma separated, from the fixed category list
  author_id   TEXT NOT NULL,              -- Discord id from the signed DIH identity token
  author_name TEXT NOT NULL,
  author_role TEXT NOT NULL DEFAULT 'user',
  steps       INTEGER NOT NULL,
  step_types  TEXT NOT NULL DEFAULT '',   -- distinct step types, comma separated, for the safety summary
  size        INTEGER NOT NULL,           -- payload bytes (gzip)
  sha256      TEXT NOT NULL,
  payload     TEXT NOT NULL,              -- base64 gzip NBT
  minecraft   TEXT NOT NULL DEFAULT '',
  stars       INTEGER NOT NULL DEFAULT 0,
  downloads   INTEGER NOT NULL DEFAULT 0,
  reports     INTEGER NOT NULL DEFAULT 0,
  hidden      INTEGER NOT NULL DEFAULT 0, -- 1 once enough distinct people report it, or a moderator removes it
  created     INTEGER NOT NULL,           -- unix ms
  updated     INTEGER NOT NULL
);
CREATE INDEX macros_stars ON macros (hidden, stars DESC);
CREATE INDEX macros_downloads ON macros (hidden, downloads DESC);
CREATE INDEX macros_created ON macros (hidden, created DESC);
CREATE INDEX macros_author ON macros (author_id, created DESC);
CREATE UNIQUE INDEX macros_author_sha ON macros (author_id, sha256);

-- One row per (macro, person) star; person is the Discord id.
CREATE TABLE macro_stars (
  macro_id TEXT NOT NULL,
  user_id  TEXT NOT NULL,
  PRIMARY KEY (macro_id, user_id)
);
CREATE INDEX macro_stars_user ON macro_stars (user_id);

-- One report per (macro, person).
CREATE TABLE macro_reports (
  macro_id TEXT NOT NULL,
  user_id  TEXT NOT NULL,
  reason   TEXT NOT NULL DEFAULT '',
  created  INTEGER NOT NULL,
  PRIMARY KEY (macro_id, user_id)
);

-- Downloads count once per visitor, macro and day (HMAC key, like the jar counter's `seen`).
CREATE TABLE macro_seen (
  key TEXT PRIMARY KEY,
  day TEXT NOT NULL
);
CREATE INDEX macro_seen_day ON macro_seen (day);
