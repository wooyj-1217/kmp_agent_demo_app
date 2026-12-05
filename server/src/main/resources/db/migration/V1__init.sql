CREATE TABLE workspace_state (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  revision BIGINT NOT NULL CHECK (revision >= 0)
);
INSERT INTO workspace_state(id, revision) VALUES (1, 0);

CREATE TABLE memo_note (
  id UUID PRIMARY KEY,
  title TEXT NOT NULL,
  body TEXT NOT NULL,
  revision BIGINT NOT NULL UNIQUE CHECK (revision > 0),
  deleted BOOLEAN NOT NULL,
  updated_at TEXT NOT NULL,
  conflict_of UUID
);
CREATE INDEX memo_note_revision ON memo_note(revision);
CREATE INDEX memo_note_conflict ON memo_note(conflict_of);

CREATE TABLE mutation_receipt (
  op_id UUID PRIMARY KEY,
  payload_hash TEXT NOT NULL,
  result_json TEXT NOT NULL
);
