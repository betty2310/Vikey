// Seconds of audio per (key, period) in D1. See migrations/0001_usage.sql.

export interface UsageStore {
  /** Seconds used so far (0 if none). */
  get(key: string, period: string): Promise<number>;
  /** Adds `seconds` atomically and returns the new total (which includes other sessions' writes). */
  add(key: string, period: string, seconds: number): Promise<number>;
}

export class D1UsageStore implements UsageStore {
  constructor(private db: D1Database) {}

  async get(key: string, period: string): Promise<number> {
    const v = await this.db
      .prepare("SELECT seconds FROM usage WHERE key = ?1 AND period = ?2")
      .bind(key, period)
      .first<number>("seconds");
    return v ?? 0;
  }

  async add(key: string, period: string, seconds: number): Promise<number> {
    const v = await this.db
      .prepare(
        "INSERT INTO usage (key, period, seconds, updated_at) VALUES (?1, ?2, ?3, ?4) " +
          "ON CONFLICT (key, period) DO UPDATE SET seconds = seconds + ?3, updated_at = ?4 RETURNING seconds",
      )
      .bind(key, period, seconds, new Date().toISOString())
      .first<number>("seconds");
    return v ?? seconds;
  }
}
