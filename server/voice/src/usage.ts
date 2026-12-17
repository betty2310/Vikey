// Seconds of audio per (key, period) in D1, and the holds of open sessions. See migrations/.
//
// A session may only forward audio it has reserved (its hold). Holds are granted in the same statement that checks
// the allowance (used + every hold <= limit), so concurrent sessions on one key can't together go past it. On close
// the session's real seconds move from its hold into usage in one transaction.

/** What a reservation answer says. */
export interface HoldState {
  /** Seconds this session may forward in total (its hold, 0 if refused). */
  granted: number;
  /** Seconds used or held by everything else on this key and period. */
  used: number;
}

export interface UsageStore {
  /** Seconds used so far, open sessions' holds included (0 if none). */
  get(key: string, period: string): Promise<number>;
  /** Creates the hold of session `id` with up to `seconds`, as far as the allowance has room. granted 0 = no room
   *  (then no hold is left behind). */
  open(id: string, key: string, period: string, limit: number, seconds: number): Promise<HoldState>;
  /** Raises the hold of session `id` to `target` seconds in total, or as far as the allowance has room. Never
   *  lowers it. Repeating it gives the same result. A hold that's gone stays gone (granted 0). */
  extend(id: string, key: string, period: string, limit: number, target: number): Promise<HoldState>;
  /** Charges `seconds` (all the session forwarded) to usage and deletes the hold, in one transaction. Repeating it
   *  after it went through does nothing, so a retry can't count twice. */
  settle(id: string, seconds: number): Promise<void>;
}

/** Used + held by everything on ?2/?3 except hold ?1. */
const OTHERS =
  "COALESCE((SELECT seconds FROM usage WHERE key = ?2 AND period = ?3), 0)" +
  " + COALESCE((SELECT SUM(o.seconds) FROM holds o WHERE o.key = ?2 AND o.period = ?3 AND o.id <> ?1), 0)";

export class D1UsageStore implements UsageStore {
  constructor(private db: D1Database) {}

  async get(key: string, period: string): Promise<number> {
    const v = await this.db
      .prepare(
        "SELECT COALESCE((SELECT seconds FROM usage WHERE key = ?1 AND period = ?2), 0)" +
          " + COALESCE((SELECT SUM(seconds) FROM holds WHERE key = ?1 AND period = ?2), 0) AS seconds",
      )
      .bind(key, period)
      .first<number>("seconds");
    return v ?? 0;
  }

  async open(id: string, key: string, period: string, limit: number, seconds: number): Promise<HoldState> {
    const [others, inserted] = await this.db.batch<{ used?: number; seconds?: number }>([
      this.db.prepare(`SELECT ${OTHERS} AS used`).bind(id, key, period),
      this.db
        .prepare(
          `INSERT INTO holds (id, key, period, seconds, created_at) SELECT ?1, ?2, ?3, MIN(?5, ?4 - used), ?6 ` +
            `FROM (SELECT ${OTHERS} AS used) WHERE ?4 - used > 0 RETURNING seconds`,
        )
        .bind(id, key, period, limit, seconds, new Date().toISOString()),
    ]);
    return { granted: inserted.results[0]?.seconds ?? 0, used: others.results[0]?.used ?? 0 };
  }

  async extend(id: string, key: string, period: string, limit: number, target: number): Promise<HoldState> {
    const [updated, others] = await this.db.batch<{ used?: number; seconds?: number }>([
      this.db
        .prepare(`UPDATE holds SET seconds = MAX(seconds, MIN(?5, ?4 - (${OTHERS}))) WHERE id = ?1 RETURNING seconds`)
        .bind(id, key, period, limit, target),
      this.db.prepare(`SELECT ${OTHERS} AS used`).bind(id, key, period),
    ]);
    return { granted: updated.results[0]?.seconds ?? 0, used: others.results[0]?.used ?? 0 };
  }

  async settle(id: string, seconds: number): Promise<void> {
    await this.db.batch([
      this.db
        .prepare(
          "INSERT INTO usage (key, period, seconds, updated_at) SELECT key, period, ?2, ?3 FROM holds WHERE id = ?1 AND ?2 > 0 " +
            "ON CONFLICT (key, period) DO UPDATE SET seconds = seconds + excluded.seconds, updated_at = excluded.updated_at",
        )
        .bind(id, seconds, new Date().toISOString()),
      this.db.prepare("DELETE FROM holds WHERE id = ?1").bind(id),
    ]);
  }

  /** Adds `seconds` straight to usage and returns the new total (tests, and the local relay's /__fill). */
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
