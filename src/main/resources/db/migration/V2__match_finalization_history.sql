CREATE TABLE match_finalization_history (
    history_id INTEGER PRIMARY KEY AUTOINCREMENT,
    match_id TEXT NOT NULL,
    action TEXT NOT NULL CHECK (action IN ('finalization', 'late_event', 'reopen')),
    status TEXT NOT NULL CHECK (status IN ('open', 'finalization_pending', 'complete', 'incomplete', 'conflict')),
    manifest_json TEXT,
    result_json TEXT NOT NULL,
    created_at TEXT NOT NULL,
    FOREIGN KEY (match_id) REFERENCES matches(match_id) ON DELETE CASCADE
);

CREATE INDEX idx_match_finalization_history_match_id
    ON match_finalization_history(match_id, history_id DESC);
