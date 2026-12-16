-- Seconds of audio each user sent to OpenAI, per allowance period.
-- key: sub:<transactionId> | sub:<originalTransactionId> | sandbox:<originalTransactionId> | free:<appTransactionId> | free:device:<X-Vikey-Install>
-- period: p (one renewal period) | YYYY-MM (calendar month, UTC) | lifetime
CREATE TABLE IF NOT EXISTS usage (key TEXT NOT NULL, period TEXT NOT NULL, seconds REAL NOT NULL DEFAULT 0, updated_at TEXT NOT NULL, PRIMARY KEY (key, period));
