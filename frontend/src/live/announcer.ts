import type { LiveAlert } from '../api/types';

/**
 * Turns new alerts into screen-reader announcements without flooding: at most one announcement per
 * interval, summarising everything that arrived since the last one. During a burst a user hears
 * "12 new alerts. Latest: …" once instead of twelve interruptions.
 */
export class AlertAnnouncer {
  private pending: LiveAlert[] = [];
  private lastSpokenAt = Number.NEGATIVE_INFINITY;
  private timer: ReturnType<typeof setTimeout> | null = null;

  constructor(
    private readonly say: (text: string) => void,
    private readonly describe: (alert: LiveAlert) => string,
    private readonly intervalMs = 10_000,
    private readonly now: () => number = Date.now,
  ) {}

  add(alerts: readonly LiveAlert[]): void {
    if (alerts.length === 0) {
      return;
    }
    this.pending.push(...alerts);
    const wait = this.lastSpokenAt + this.intervalMs - this.now();
    if (wait <= 0) {
      this.flush();
    } else if (this.timer === null) {
      this.timer = setTimeout(() => this.flush(), wait);
    }
  }

  dispose(): void {
    if (this.timer !== null) {
      clearTimeout(this.timer);
      this.timer = null;
    }
    this.pending = [];
  }

  private flush(): void {
    this.timer = null;
    const alerts = this.pending;
    this.pending = [];
    const latest = alerts[alerts.length - 1];
    if (latest === undefined) {
      return;
    }
    this.lastSpokenAt = this.now();
    this.say(
      alerts.length === 1
        ? `New alert: ${this.describe(latest)}.`
        : `${alerts.length} new alerts. Latest: ${this.describe(latest)}.`,
    );
  }
}
