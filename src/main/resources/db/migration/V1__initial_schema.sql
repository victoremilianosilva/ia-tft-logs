CREATE TABLE matches (
    match_id TEXT PRIMARY KEY NOT NULL,
    first_received_at TEXT NOT NULL,
    last_received_at TEXT NOT NULL,
    event_count INTEGER NOT NULL DEFAULT 0 CHECK (event_count >= 0)
);

CREATE TABLE match_players (
    match_id TEXT NOT NULL,
    player_id TEXT NOT NULL,
    seat INTEGER,
    first_seen_at TEXT NOT NULL,
    last_seen_at TEXT NOT NULL,
    PRIMARY KEY (match_id, player_id),
    FOREIGN KEY (match_id) REFERENCES matches(match_id) ON DELETE CASCADE
);

CREATE TABLE ingested_events (
    event_id TEXT PRIMARY KEY NOT NULL,
    match_id TEXT NOT NULL,
    schema_version TEXT NOT NULL,
    event_type TEXT NOT NULL,
    occurred_at TEXT,
    received_at TEXT NOT NULL,
    producer_name TEXT,
    producer_version TEXT,
    session_id TEXT,
    engine_instance_id TEXT,
    engine_match_id TEXT,
    player_id TEXT,
    seat INTEGER,
    global_sequence INTEGER,
    player_sequence INTEGER,
    decision_sequence INTEGER,
    raw_json TEXT NOT NULL,
    raw_sha256 TEXT NOT NULL,
    FOREIGN KEY (match_id) REFERENCES matches(match_id)
);

CREATE TABLE player_events (
    event_id TEXT PRIMARY KEY NOT NULL,
    match_id TEXT NOT NULL,
    player_id TEXT NOT NULL,
    player_sequence INTEGER,
    event_type TEXT NOT NULL,
    occurred_at TEXT,
    received_at TEXT NOT NULL,
    FOREIGN KEY (event_id) REFERENCES ingested_events(event_id) ON DELETE CASCADE,
    FOREIGN KEY (match_id, player_id) REFERENCES match_players(match_id, player_id)
);

CREATE TABLE session_events (
    event_id TEXT PRIMARY KEY NOT NULL,
    match_id TEXT NOT NULL,
    session_id TEXT,
    global_sequence INTEGER,
    event_type TEXT NOT NULL,
    occurred_at TEXT,
    received_at TEXT NOT NULL,
    FOREIGN KEY (event_id) REFERENCES ingested_events(event_id) ON DELETE CASCADE,
    FOREIGN KEY (match_id) REFERENCES matches(match_id)
);

CREATE TABLE decision_contexts (
    event_id TEXT PRIMARY KEY NOT NULL,
    match_id TEXT NOT NULL,
    player_id TEXT,
    decision_sequence INTEGER,
    strategy TEXT,
    raw_context_json TEXT NOT NULL,
    FOREIGN KEY (event_id) REFERENCES ingested_events(event_id) ON DELETE CASCADE,
    FOREIGN KEY (match_id) REFERENCES matches(match_id)
);

CREATE TABLE diagnostics (
    event_id TEXT PRIMARY KEY NOT NULL,
    match_id TEXT NOT NULL,
    player_id TEXT,
    diagnostic_type TEXT NOT NULL,
    received_at TEXT NOT NULL,
    raw_json TEXT NOT NULL,
    FOREIGN KEY (event_id) REFERENCES ingested_events(event_id) ON DELETE CASCADE,
    FOREIGN KEY (match_id) REFERENCES matches(match_id)
);

CREATE TABLE match_integrity (
    match_id TEXT PRIMARY KEY NOT NULL,
    status TEXT NOT NULL DEFAULT 'open'
        CHECK (status IN ('open', 'finalization_pending', 'complete', 'incomplete', 'conflict')),
    manifest_json TEXT,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (match_id) REFERENCES matches(match_id) ON DELETE CASCADE
);

CREATE INDEX idx_ingested_events_match_received
    ON ingested_events(match_id, received_at, event_id);
CREATE INDEX idx_ingested_events_match_global_sequence
    ON ingested_events(match_id, global_sequence, event_id);
CREATE INDEX idx_ingested_events_match_occurred
    ON ingested_events(match_id, occurred_at, event_id);
CREATE INDEX idx_ingested_events_player_sequence
    ON ingested_events(match_id, player_id, player_sequence, event_id);
CREATE INDEX idx_ingested_events_decision_sequence
    ON ingested_events(match_id, player_id, decision_sequence, event_id);
CREATE INDEX idx_ingested_events_type
    ON ingested_events(match_id, event_type, received_at);
CREATE INDEX idx_player_events_player_sequence
    ON player_events(match_id, player_id, player_sequence, event_id);
CREATE INDEX idx_session_events_session_sequence
    ON session_events(match_id, session_id, global_sequence, event_id);
CREATE INDEX idx_decision_contexts_player_sequence
    ON decision_contexts(match_id, player_id, decision_sequence, event_id);
CREATE INDEX idx_diagnostics_match_received
    ON diagnostics(match_id, received_at, event_id);
