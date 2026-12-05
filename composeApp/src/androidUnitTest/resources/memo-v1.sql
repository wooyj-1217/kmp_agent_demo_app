CREATE TABLE local_note (
 id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, body TEXT NOT NULL,
 remote_revision INTEGER NOT NULL, deleted INTEGER NOT NULL, updated_at TEXT NOT NULL,
 conflict_of TEXT, local_version INTEGER NOT NULL, dirty INTEGER NOT NULL, server_snapshot TEXT
);
CREATE TABLE pending_mutation (
 op_id TEXT NOT NULL PRIMARY KEY, note_id TEXT NOT NULL REFERENCES local_note(id),
 base_revision INTEGER NOT NULL, action TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL,
 local_version INTEGER NOT NULL, sequence_number INTEGER NOT NULL UNIQUE, attempted INTEGER NOT NULL
);
CREATE TABLE sync_meta (
 singleton INTEGER NOT NULL PRIMARY KEY CHECK (singleton = 1), cursor INTEGER NOT NULL,
 next_sequence INTEGER NOT NULL
);
INSERT INTO sync_meta VALUES (1, 4, 2);
INSERT INTO local_note VALUES (
 '00000000-0000-4000-8000-000000000001', '로컬 초안', 'dirty 본문 👋', 4, 0,
 '2026-11-18T00:00:00Z', NULL, 7, 1,
 '{"id":"00000000-0000-4000-8000-000000000001","title":"서버","body":"원문","revision":4,"deleted":false,"updatedAt":"2026-11-18T00:00:00Z","conflictOf":null}'
);
INSERT INTO pending_mutation VALUES (
 '00000000-0000-4000-8000-000000000002', '00000000-0000-4000-8000-000000000001',
 4, 'UPSERT', '로컬 초안', 'dirty 본문 👋', 7, 1, 1
);
PRAGMA user_version=1;
