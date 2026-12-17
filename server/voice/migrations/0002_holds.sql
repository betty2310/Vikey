-- Seconds reserved by open sessions, one row per WebSocket session. A session forwards audio only up to its hold,
-- and grows it in small steps (LIMITS.holdSeconds) while the allowance has room: used + every hold <= limit, checked in
-- the same statement that grows it. On close the session's real seconds move into usage and its row is deleted, in one
-- transaction (so a retry can't count them twice). A row left behind (the Worker died before that write) keeps
-- counting in full, so forwarded audio is never under-counted.
CREATE TABLE IF NOT EXISTS holds (id TEXT PRIMARY KEY, key TEXT NOT NULL, period TEXT NOT NULL, seconds REAL NOT NULL, created_at TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS holds_key_period ON holds (key, period);

-- Last subscription status Apple's App Store Server API gave for a transaction (Get All Subscription Statuses):
-- 1 active, 2 expired, 3 billing retry, 4 grace period, 5 revoked. checked_at in ms since the epoch.
CREATE TABLE IF NOT EXISTS apple_status (transaction_id TEXT PRIMARY KEY, status INTEGER NOT NULL, checked_at INTEGER NOT NULL);
