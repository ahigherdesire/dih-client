-- Public Schematic Library (worker/schematics.js). Files are in R2 (binding SCHEMATICS); these are the rows.
-- 0003 belongs to the Macro Library.

CREATE TABLE schematics (
  id           TEXT PRIMARY KEY,            -- 12 random [a-z0-9]
  name         TEXT NOT NULL,               -- 3-32 chars
  name_lc      TEXT NOT NULL,               -- lower-case name, for search
  description  TEXT NOT NULL,               -- 20-500 chars
  categories   TEXT NOT NULL,               -- ',Base,Farm,' so LIKE '%,Base,%' matches one
  author_did   TEXT NOT NULL,               -- Discord id from the signed ID token, never typed by the user
  author_name  TEXT NOT NULL,               -- Discord name at upload time
  author_role  TEXT NOT NULL DEFAULT 'user',
  format       TEXT NOT NULL,               -- litematic | schem | nbt, read from the file's tags
  file_name    TEXT NOT NULL,
  file_size    INTEGER NOT NULL,
  file_sha256  TEXT NOT NULL,
  size_x       INTEGER NOT NULL,
  size_y       INTEGER NOT NULL,
  size_z       INTEGER NOT NULL,
  block_count  INTEGER NOT NULL DEFAULT 0,
  block_types  INTEGER NOT NULL DEFAULT 0,
  has_thumb    INTEGER NOT NULL DEFAULT 0,
  stars        INTEGER NOT NULL DEFAULT 0,
  downloads    INTEGER NOT NULL DEFAULT 0,
  reports      INTEGER NOT NULL DEFAULT 0,
  hidden       INTEGER NOT NULL DEFAULT 0,  -- 1 once HIDE_AFTER_REPORTS people reported it
  created_at   INTEGER NOT NULL,            -- ms
  deleted_at   INTEGER                      -- kept so deleting does not refund the upload limit
);
CREATE INDEX schematics_by_stars ON schematics (deleted_at, hidden, stars DESC);
CREATE INDEX schematics_by_downloads ON schematics (deleted_at, hidden, downloads DESC);
CREATE INDEX schematics_by_new ON schematics (deleted_at, hidden, created_at DESC);
CREATE INDEX schematics_by_author ON schematics (author_did, created_at);
CREATE INDEX schematics_by_sha ON schematics (file_sha256);

CREATE TABLE schematic_stars (
  schematic_id TEXT NOT NULL,
  did          TEXT NOT NULL,
  created_at   INTEGER NOT NULL,
  PRIMARY KEY (schematic_id, did)
);
CREATE INDEX schematic_stars_by_did ON schematic_stars (did, created_at);

CREATE TABLE schematic_reports (
  schematic_id TEXT NOT NULL,
  did          TEXT NOT NULL,
  reason       TEXT NOT NULL,
  detail       TEXT NOT NULL DEFAULT '',
  created_at   INTEGER NOT NULL,
  PRIMARY KEY (schematic_id, did)
);
CREATE INDEX schematic_reports_by_did ON schematic_reports (did, created_at);

-- one download count per person, schematic and day; keys are HMACs under meta.salt like `seen`
CREATE TABLE schematic_seen (
  key TEXT PRIMARY KEY,
  day TEXT NOT NULL
);
CREATE INDEX schematic_seen_day ON schematic_seen (day);

-- signed write requests are single use
CREATE TABLE schematic_nonces (
  nonce TEXT PRIMARY KEY,
  exp   INTEGER NOT NULL
);
